// Daughter box for the IAW 1.6M: ESP32 glue around the protocol engine in lib/m16box.
//
//   UART2  <->  L9637D  <->  K-line on the bike's 3-pin diagnostic plug
//   Bluetooth LE  <->  the 16M Diag app
//
// The ECU conversation runs in its own task on the second core and never waits for the radio:
// frames for the phone go through a queue and are dropped, and counted, if the queue is full.
// Wiring is in box/docs/hardware.md, the Bluetooth link in box/docs/link.md.
#include <Arduino.h>
#include <NimBLEDevice.h>
#include <Preferences.h>

#include "driver/uart.h"
#include "esp_mac.h"
#include "esp_system.h"
#include "esp_timer.h"

#include "m16_box.h"

namespace {

constexpr uint8_t FW_MAJOR = 0, FW_MINOR = 1;

// ---- pins (ESP32-DevKitC, WROOM-32E)
constexpr int PIN_K_TX = 17;      // to L9637D pin 4 (TX)
constexpr int PIN_K_RX = 16;      // from L9637D pin 1 (RX)
constexpr int PIN_LED = 27;       // status LED to ground through 1 k
constexpr int PIN_BUTTON = 0;     // the board's BOOT button: hold five seconds to forget paired phones
constexpr uart_port_t K_UART = UART_NUM_2;

const char* SERVICE_UUID = "e4d29d50-f45e-4ff9-a9b4-48d164aeaef1";
const char* STREAM_UUID = "e873a841-807e-4e93-8097-3bfb1b59e83a";
const char* COMMAND_UUID = "a08bc70a-4678-4907-ae5f-c47f1f97246d";

struct Frame {
    uint8_t len;
    uint8_t data[m16::frame::MAX_LEN];
};

QueueHandle_t toPhone, fromPhone;
volatile uint8_t droppedFrames = 0;
volatile bool phoneConnected = false;
volatile m16::State shownState = m16::State::Boot;
NimBLECharacteristic* stream = nullptr;

// ------------------------------------------------------------ the K-line

struct KLine : m16::Port {
    void begin() {
        uart_config_t cfg = {};
        cfg.baud_rate = 1200;
        cfg.data_bits = UART_DATA_8_BITS;
        cfg.parity = UART_PARITY_DISABLE;
        cfg.stop_bits = UART_STOP_BITS_1;
        cfg.flow_ctrl = UART_HW_FLOWCTRL_DISABLE;
        cfg.source_clk = UART_SCLK_DEFAULT;
        ESP_ERROR_CHECK(uart_driver_install(K_UART, 256, 0, 0, nullptr, 0));
        ESP_ERROR_CHECK(uart_param_config(K_UART, &cfg));
        ESP_ERROR_CHECK(uart_set_pin(K_UART, PIN_K_TX, PIN_K_RX, UART_PIN_NO_CHANGE, UART_PIN_NO_CHANGE));
        // Hand over every byte as it arrives. The default waits for 120 of them or a pause, and a
        // pause is longer than the time there is before the ECU's next tick.
        ESP_ERROR_CHECK(uart_set_rx_full_threshold(K_UART, 1));
        ESP_ERROR_CHECK(uart_set_rx_timeout(K_UART, 1));
    }
    void setBaud(m16::Baud b) override {
        uart_wait_tx_done(K_UART, pdMS_TO_TICKS(50));
        // 7812.5 exactly is not on offer; 7812 is 64 parts in a million out.
        uart_set_baudrate(K_UART, b == m16::Baud::Init1200 ? 1200 : 7812);
    }
    void write(uint8_t b) override { uart_write_bytes(K_UART, &b, 1); }
    int read(uint32_t timeoutUs) override {
        uint8_t b;
        // One tick is a millisecond and the first one may be nearly over, hence the extra one.
        TickType_t ticks = pdMS_TO_TICKS((timeoutUs + 999) / 1000) + 1;
        return uart_read_bytes(K_UART, &b, 1, ticks) == 1 ? b : -1;
    }
    void purge() override { uart_flush_input(K_UART); }
    uint64_t micros() override { return uint64_t(esp_timer_get_time()); }
    void sleepMs(uint32_t ms) override { vTaskDelay(pdMS_TO_TICKS(ms)); }
};

// -------------------------------------------------------------- the phone

struct PhoneLink : m16::Link {
    void send(const uint8_t* frame, uint8_t len) override {
        if (frame[0] == m16::frame::STATUS) shownState = m16::State(frame[1]);
        if (len > m16::frame::MAX_LEN) return;
        Frame f;
        f.len = len;
        memcpy(f.data, frame, len);
        if (xQueueSend(toPhone, &f, 0) != pdTRUE && droppedFrames < 255) droppedFrames = droppedFrames + 1;
    }
    uint8_t poll(uint8_t* frame, uint8_t cap) override {
        Frame f;
        if (xQueueReceive(fromPhone, &f, 0) != pdTRUE || f.len > cap) return 0;
        memcpy(frame, f.data, f.len);
        return f.len;
    }
    uint8_t dropped() override {
        uint8_t d = droppedFrames;
        droppedFrames = 0;
        return d;
    }
};

struct ServerEvents : NimBLEServerCallbacks {
    void onConnect(NimBLEServer* server, NimBLEConnInfo& info) override {
        phoneConnected = true;
        // 15 to 30 ms between radio slots; the phone has the last word on this.
        server->updateConnParams(info.getConnHandle(), 12, 24, 0, 400);
        Serial.printf("Phone connected: %s\n", info.getAddress().toString().c_str());
    }
    void onDisconnect(NimBLEServer*, NimBLEConnInfo&, int reason) override {
        phoneConnected = false;
        Serial.printf("Phone disconnected (reason %d)\n", reason);
        NimBLEDevice::startAdvertising();
    }
};

struct CommandEvents : NimBLECharacteristicCallbacks {
    void onWrite(NimBLECharacteristic* c, NimBLEConnInfo&) override {
        NimBLEAttValue v = c->getValue();
        if (v.size() == 0 || v.size() > m16::frame::MAX_LEN) return;
        Frame f;
        f.len = uint8_t(v.size());
        memcpy(f.data, v.data(), f.len);
        xQueueSend(fromPhone, &f, 0);
    }
};

KLine kline;
PhoneLink phone;
ServerEvents serverEvents;
CommandEvents commandEvents;

/** Six digits, made once and kept. Printed at start-up: write it on the box. */
uint32_t passkey(bool renew) {
    Preferences prefs;
    prefs.begin("m16box", false);
    uint32_t key = renew ? 0 : prefs.getUInt("passkey", 0);
    if (key < 100000 || key > 999999) {
        key = 100000 + esp_random() % 900000;
        prefs.putUInt("passkey", key);
    }
    prefs.end();
    return key;
}

void startBluetooth() {
    uint8_t mac[6];
    esp_read_mac(mac, ESP_MAC_BT);
    char name[20];
    snprintf(name, sizeof name, "16M Box %02X%02X", mac[4], mac[5]);
    NimBLEDevice::init(name);
    // Reading the stream is open to anyone in range. Commands (variable reads, actuator tests,
    // clearing faults) need a phone that has paired with the passkey.
    NimBLEDevice::setSecurityAuth(true, true, true);
    NimBLEDevice::setSecurityIOCap(BLE_HS_IO_DISPLAY_ONLY);
    NimBLEDevice::setSecurityPasskey(passkey(false));

    NimBLEServer* server = NimBLEDevice::createServer();
    server->setCallbacks(&serverEvents);
    NimBLEService* service = server->createService(SERVICE_UUID);
    stream = service->createCharacteristic(STREAM_UUID, NIMBLE_PROPERTY::NOTIFY);
    NimBLECharacteristic* command = service->createCharacteristic(
        COMMAND_UUID, NIMBLE_PROPERTY::WRITE | NIMBLE_PROPERTY::WRITE_ENC | NIMBLE_PROPERTY::WRITE_AUTHEN);
    command->setCallbacks(&commandEvents);
    server->start();

    NimBLEAdvertising* adv = NimBLEDevice::getAdvertising();
    adv->addServiceUUID(SERVICE_UUID);
    adv->enableScanResponse(true);
    adv->setName(name);
    adv->start();
    Serial.printf("Bluetooth name \"%s\", pairing passkey %06u\n", name, unsigned(passkey(false)));
}

/** What the box is doing, for someone at the USB port with no phone. */
void describe(const Frame& f) {
    using namespace m16;
    static const char* const states[] = {"boot", "listening for the ECU", "handshake", "polling", "test", "ECU lost", "LINE FAULT: cannot hear own bytes"};
    const uint8_t* d = f.data;
    switch (d[0]) {
        case frame::STATUS:
            Serial.printf("[%5us] %s", unsigned(d[13] | d[14] << 8), d[1] < 7 ? states[d[1]] : "?");
            if (d[2] & status_flag::WAKE_SEEN)
                Serial.printf(", announcement %02X %02X %02X %02X %02X %02X%s", d[6], d[7], d[8], d[9], d[10], d[11],
                              d[2] & status_flag::WAKE_CHECKSUM_BAD ? " (bad checksum)" : "");
            Serial.printf(", ECU found %u time(s)\n", d[12]);
            break;
        case frame::STATS:
            Serial.printf("timing: %u requests, mean %u us (one ECU tick is 4096), longest %u us, %u timeouts, %u re-reads, %u frames dropped, %u samples\n",
                          unsigned(d[1] | d[2] << 8), unsigned(d[3] | d[4] << 8), unsigned(d[5] | d[6] << 8), d[7], d[8], d[9],
                          unsigned(d[10] | d[11] << 8));
            break;
        case frame::TEST:
            Serial.printf("test %02Xh: phase %u, last byte %02X\n", d[1], d[2], d[3]);
            break;
        case frame::NAK:
            Serial.printf("refused command %02Xh (argument %02Xh), reason %u\n", d[1], d[2], d[3]);
            break;
        default:
            break;
    }
}

void phoneTask(void*) {
    Frame f;
    for (;;) {
        if (xQueueReceive(toPhone, &f, pdMS_TO_TICKS(100)) != pdTRUE) continue;
        describe(f);
        if (!phoneConnected) continue;
        // The radio's buffers can be full for a moment. Try for a little while, then let it go.
        for (int tries = 0; tries < 20 && phoneConnected; tries++) {
            if (stream->notify(f.data, f.len)) break;
            vTaskDelay(1);
        }
    }
}

void ecuTask(void*) {
    // After a plain power-up the ECU is starting too and is about to announce itself. After any
    // other restart it may still be in diagnostic mode, so look for that first.
    m16::Box::BootKind boot = esp_reset_reason() == ESP_RST_POWERON ? m16::Box::BootKind::PowerOn : m16::Box::BootKind::Warm;
    static m16::Box box(kline, phone, boot, FW_MAJOR, FW_MINOR);
    for (;;) box.step();
}

}  // namespace

void setup() {
    // First thing, so as little of the ECU's announcement as possible is missed.
    kline.begin();
    toPhone = xQueueCreate(96, sizeof(Frame));
    fromPhone = xQueueCreate(8, sizeof(Frame));
    xTaskCreatePinnedToCore(ecuTask, "ecu", 4096, nullptr, 10, nullptr, 1);

    pinMode(PIN_LED, OUTPUT);
    pinMode(PIN_BUTTON, INPUT_PULLUP);
    Serial.begin(115200);
    Serial.printf("\n16M daughter box, firmware %u.%u, link protocol %u\n", FW_MAJOR, FW_MINOR, m16::frame::PROTOCOL_VERSION);
    startBluetooth();
    xTaskCreatePinnedToCore(phoneTask, "phone", 4096, nullptr, 2, nullptr, 0);
}

void loop() {
    // LED: steady while polling, slow blink while looking for the ECU, fast blink on a line fault.
    uint32_t now = millis();
    bool on;
    switch (shownState) {
        case m16::State::Polling: case m16::State::Test: on = true; break;
        case m16::State::LineFault: on = (now / 100) % 2; break;
        default: on = (now / 500) % 2;
    }
    digitalWrite(PIN_LED, on);

    // BOOT held for five seconds: forget every paired phone and make a new passkey.
    static uint32_t heldSince = 0;
    if (digitalRead(PIN_BUTTON) == LOW) {
        if (heldSince == 0) heldSince = now;
        if (now - heldSince > 5000) {
            NimBLEDevice::deleteAllBonds();
            Serial.printf("Paired phones forgotten. New passkey %06u. Restarting.\n", unsigned(passkey(true)));
            delay(200);
            ESP.restart();
        }
    } else {
        heldSince = 0;
    }
    delay(20);
}
