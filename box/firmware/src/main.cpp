// Daughter box for the IAW 1.6M: ESP32 glue around the protocol engine in lib/m16box.
//
//   UART2   <->  L9637D  <->  K-line on the bike's 3-pin diagnostic plug
//   I2C      ->  ADS1115  <-  two wideband controllers' 0 to 5 V outputs (logged, never sent to the ECU)
//   UART1    ->  RS-232 driver  ->  AiM logger, in AiM's PROT_UART format
//   Bluetooth LE  <->  the 16M Diag app
//   Wifi access point with one web page, for a phone with no app.
//
// A new box takes no commands. Its owner joins its wifi with the default password, is shown a setup
// page, and chooses a six-digit code. That code is then the Bluetooth passkey, and the wifi
// password is "16m-" and the code. Holding BOOT for five seconds puts the box back as new.
//
// The ECU conversation runs in its own task on the second core and never waits for anything else:
// frames for the phone and readings for the page go through queues and are dropped, and counted,
// if a queue is full. Wiring is in box/docs/hardware.md, the Bluetooth link in box/docs/link.md.
#include <Arduino.h>
#include <NimBLEDevice.h>
#include <Preferences.h>
#include <Update.h>
#include <WiFi.h>
#include <Wire.h>

#include "driver/uart.h"
#include "esp_mac.h"
#include "esp_ota_ops.h"
#include "esp_system.h"
#include "esp_timer.h"

#include "m16_aim.h"
#include "m16_bench.h"
#include "m16_box.h"
#include "m16_setup.h"
#include "m16_text.h"
#include "m16_update.h"

extern const char pageStart[] asm("_binary_web_index_html_start");
extern const char pageEnd[] asm("_binary_web_index_html_end");
extern const char setupStart[] asm("_binary_web_setup_html_start");
extern const char setupEnd[] asm("_binary_web_setup_html_end");
extern const char updateStart[] asm("_binary_web_update_html_start");
extern const char updateEnd[] asm("_binary_web_update_html_end");

// Arduino would otherwise call a new image good the moment it starts. Ours has to bring its wifi
// page up and stay up first (webTask), or the bootloader goes back to the old one.
extern "C" bool verifyRollbackLater() { return true; }

namespace {

#define FW_MAJOR_ 0
#define FW_MINOR_ 5
#define TEXT_(x) #x
#define TEXT(x) TEXT_(x)
constexpr uint8_t FW_MAJOR = FW_MAJOR_, FW_MINOR = FW_MINOR_;
// How an update is recognised as this box's firmware: m16_update.h looks for it in the file. It
// is also where the version shown comes from, so it is always linked in.
const char FW_MARKER[] = "16M-BOX-FIRMWARE:" TEXT(FW_MAJOR_) "." TEXT(FW_MINOR_) ";";
constexpr uint32_t SETTLED_MS = 15000;    // a new image that has run this long with its page up is kept

// ---- pins (ESP32-DevKitC, WROOM-32E)
constexpr int PIN_K_TX = 17;      // to L9637D pin 4 (TX)
constexpr int PIN_K_RX = 16;      // from L9637D pin 1 (RX)
constexpr int PIN_SDA = 21;       // ADS1115
constexpr int PIN_SCL = 22;
constexpr int PIN_AIM_TX = 25;    // to the RS-232 driver's logic input
constexpr int PIN_LED = 27;       // status LED to ground through 1 k
constexpr int PIN_BUTTON = 0;     // the board's BOOT button
constexpr uart_port_t K_UART = UART_NUM_2;
constexpr uart_port_t AIM_UART = UART_NUM_1;

const char* SERVICE_UUID = "e4d29d50-f45e-4ff9-a9b4-48d164aeaef1";
const char* STREAM_UUID = "e873a841-807e-4e93-8097-3bfb1b59e83a";
const char* COMMAND_UUID = "a08bc70a-4678-4907-ae5f-c47f1f97246d";

struct Frame {
    uint8_t len;
    uint8_t data[m16::frame::MAX_LEN];
};

QueueHandle_t toPhone, fromPhone, toPage;
volatile uint8_t droppedFrames = 0;
volatile bool phoneConnected = false;
volatile bool pageWatched = false;
volatile bool wifiOn = false;
volatile bool updating = false;   // taking in new firmware: no commands to the ECU meanwhile
volatile bool onTrial = false;    // new firmware that has not proved itself yet
bool configured = false;          // the owner has chosen the code. Fixed for the life of a boot: setup ends in a restart.
uint32_t boxCode = 0;
volatile m16::State shownState = m16::State::Boot;
NimBLECharacteristic* stream = nullptr;
char boxName[20];

portMUX_TYPE latestLock = portMUX_INITIALIZER_UNLOCKED;
m16::Snapshot latestSnapshot;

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

// ------------------------------------------------------- the wideband ADC

// ADS1115 at 3.3 V, address 48h (ADDR to ground). Each controller's output and its own ground go
// to a differential pair through matched two-to-one dividers, so 0 to 5 V arrives as 0 to 2.5 V
// and a difference between the controller's ground and the box's cancels.
struct Wideband : m16::Analog {
    static constexpr uint8_t ADDRESS = 0x48;
    // start a conversion | input pair | +-4.096 V | single shot | 475 a second | comparator off
    static constexpr uint16_t CONFIG[2] = {0x83C3 /* AIN0 - AIN1 */, 0xB3C3 /* AIN2 - AIN3 */};
    volatile int16_t mv[2] = {0, 0};
    volatile uint32_t atMs[2] = {0, 0};

    uint8_t read(int16_t out[2]) override {
        uint32_t now = millis();
        uint8_t valid = 0;
        for (int ch = 0; ch < 2; ch++) {
            out[ch] = mv[ch];
            if (atMs[ch] != 0 && now - atMs[ch] < 150) valid |= uint8_t(1 << ch);
        }
        return valid;
    }

    static bool writeConfig(uint16_t v) {
        Wire.beginTransmission(ADDRESS);
        Wire.write(0x01);
        Wire.write(uint8_t(v >> 8));
        Wire.write(uint8_t(v));
        return Wire.endTransmission() == 0;
    }
    static bool readRegister(uint8_t reg, uint16_t& v) {
        Wire.beginTransmission(ADDRESS);
        Wire.write(reg);
        if (Wire.endTransmission() != 0) return false;
        if (Wire.requestFrom(ADDRESS, uint8_t(2)) != 2) return false;
        v = uint16_t(Wire.read() << 8);
        v |= uint16_t(Wire.read());
        return true;
    }

    void run() {
        Wire.begin(PIN_SDA, PIN_SCL, 400000);
        bool said = false;
        for (;;) {
            bool ok = true;
            for (int ch = 0; ch < 2 && ok; ch++) {
                ok = writeConfig(CONFIG[ch]);
                if (!ok) break;
                vTaskDelay(pdMS_TO_TICKS(3));                    // a conversion takes 2.1 ms, 10% either way
                uint16_t cfg = 0;
                for (int tries = 0; tries < 4 && ok && !(cfg & 0x8000); tries++) {
                    ok = readRegister(0x01, cfg);                // top bit set: finished
                    if (ok && !(cfg & 0x8000)) vTaskDelay(1);
                }
                uint16_t raw = 0;
                ok = ok && (cfg & 0x8000) && readRegister(0x00, raw);
                if (ok) {
                    // 125 uV a count at the pin, twice that at the controller: a quarter of a millivolt
                    mv[ch] = int16_t(int16_t(raw) / 4);
                    atMs[ch] = millis() | 1;
                }
            }
            if (ok != said) {
                said = ok;
                Serial.println(ok ? "Wideband ADC found" : "No wideband ADC answering: wideband columns will be empty");
            }
            if (!ok) vTaskDelay(pdMS_TO_TICKS(1000));
        }
    }
};
constexpr uint16_t Wideband::CONFIG[2];

struct CalStore : m16::Store {
    bool load(m16::Cal cal[2]) override {
        Preferences p;
        p.begin("m16box", true);
        bool ok = p.getBytes("cal", cal, 2 * sizeof(m16::Cal)) == 2 * sizeof(m16::Cal);
        p.end();
        if (!ok) { cal[0] = m16::Cal(); cal[1] = m16::Cal(); }
        return ok;
    }
    void save(const m16::Cal cal[2]) override {
        Preferences p;
        p.begin("m16box", false);
        p.putBytes("cal", cal, 2 * sizeof(m16::Cal));
        p.end();
    }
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
        if (xQueueReceive(fromPhone, &f, 0) != pdTRUE || f.len > cap || updating) return 0;
        memcpy(frame, f.data, f.len);
        return f.len;
    }
    uint8_t dropped() override {
        uint8_t d = droppedFrames;
        droppedFrames = 0;
        return d;
    }
    bool setUp() override { return configured; }
    void latest(const m16::Snapshot& s) override {
        portENTER_CRITICAL(&latestLock);
        latestSnapshot = s;
        portEXIT_CRITICAL(&latestLock);
        if (pageWatched && s.polling) xQueueSend(toPage, &s, 0);     // full: the page misses a sample
    }
};

m16::Snapshot snapshotNow() {
    portENTER_CRITICAL(&latestLock);
    m16::Snapshot s = latestSnapshot;
    portEXIT_CRITICAL(&latestLock);
    return s;
}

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
Wideband wideband;
CalStore calStore;
ServerEvents serverEvents;
CommandEvents commandEvents;

void startBluetooth() {
    NimBLEDevice::init(boxName);
    // Reading the stream is open to anyone in range. Commands (variable reads, actuator tests,
    // clearing faults, calibration) need a phone that has paired with the passkey.
    NimBLEDevice::setSecurityAuth(true, true, true);
    NimBLEDevice::setSecurityIOCap(BLE_HS_IO_DISPLAY_ONLY);
    // Before setup there is no code to pair with, so the passkey is a number nobody is told.
    NimBLEDevice::setSecurityPasskey(configured ? boxCode : 100000 + esp_random() % 900000);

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
    adv->setName(boxName);
    adv->start();
    Serial.printf("Bluetooth name \"%s\"\n", boxName);
}

const char* stateWords(m16::State s) {
    static const char* const words[] = {"starting", "waiting for the ECU", "handshake", "polling", "running a test", "ECU lost", "line fault: the box cannot hear its own bytes"};
    return uint8_t(s) < 7 ? words[uint8_t(s)] : "?";
}

/** What the box is doing, for someone at the USB port with no phone. */
void describe(const Frame& f) {
    using namespace m16;
    const uint8_t* d = f.data;
    switch (d[0]) {
        case frame::STATUS:
            Serial.printf("[%5us] %s", unsigned(d[13] | d[14] << 8), stateWords(State(d[1])));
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
        case frame::CAL:
            for (int ch = 0; ch < 2; ch++) {
                const uint8_t* p = d + 1 + 8 * ch;
                Serial.printf("wideband %d calibration: %u mV = %u, %u mV = %u (lambda x 1000)\n", ch + 1,
                              unsigned(p[0] | p[1] << 8), unsigned(p[2] | p[3] << 8), unsigned(p[4] | p[5] << 8), unsigned(p[6] | p[7] << 8));
            }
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

// ------------------------------------------------------------- AiM output

void aimTask(void*) {
    uart_config_t cfg = {};
    cfg.baud_rate = 19200;
    cfg.data_bits = UART_DATA_8_BITS;
    cfg.parity = UART_PARITY_DISABLE;
    cfg.stop_bits = UART_STOP_BITS_1;
    cfg.flow_ctrl = UART_HW_FLOWCTRL_DISABLE;
    cfg.source_clk = UART_SCLK_DEFAULT;
    uart_driver_install(AIM_UART, 256, 0, 0, nullptr, 0);
    uart_param_config(AIM_UART, &cfg);
    uart_set_pin(AIM_UART, PIN_AIM_TX, UART_PIN_NO_CHANGE, UART_PIN_NO_CHANGE, UART_PIN_NO_CHANGE);
    TickType_t wake = xTaskGetTickCount();
    uint8_t tick = 0;
    for (;;) {
        vTaskDelayUntil(&wake, pdMS_TO_TICKS(10));
        uint8_t packet[5];
        if (m16::aim::tick(tick, snapshotNow(), packet)) uart_write_bytes(AIM_UART, packet, sizeof packet);
        tick = uint8_t((tick + 1) % 100);
    }
}

// ----------------------------------------------------------- the wifi page

void sendHtml(WiFiClient& c, const char* start, const char* end) {
    size_t len = size_t(end - start);
    while (len > 0 && start[len - 1] == 0) len--;           // the embedding adds a terminator
    c.printf("HTTP/1.1 200 OK\r\nContent-Type: text/html; charset=utf-8\r\nContent-Length: %u\r\nCache-Control: no-cache\r\nConnection: close\r\n\r\n", unsigned(len));
    c.write(reinterpret_cast<const uint8_t*>(start), len);
}

void sendText(WiFiClient& c, const char* status, const String& body) {
    c.printf("HTTP/1.1 %s\r\nContent-Type: text/html; charset=utf-8\r\nContent-Length: %u\r\nConnection: close\r\n\r\n", status, unsigned(body.length()));
    c.print(body);
}

const char* PAGE_HEAD = "<!doctype html><meta name=viewport content='width=device-width, initial-scale=1'>"
                        "<body style='font:17px sans-serif;background:#14161a;color:#e8e6e1;padding:16px;line-height:1.5'>";

/** "GET /setup?code=482915&name=My%20916 HTTP/1.1": the owner's choice from the setup page. */
void handleSetup(WiFiClient& c, const String& request) {
    if (configured) {
        sendText(c, "403 Forbidden", String(PAGE_HEAD) + "This box is already set up. To start again, hold its BOOT button for five seconds.");
        return;
    }
    int q = request.indexOf('?'), end = request.indexOf(' ', q);
    char code[7], name[m16::setup::NAME_LIMIT + 1];
    if (q < 0 || end < 0 || !m16::setup::parse(request.substring(q + 1, end).c_str(), code, name)) {
        sendText(c, "400 Bad Request", String(PAGE_HEAD) + "That code or name will not do. <a href='/' style='color:#8ab4f8'>Back</a>");
        return;
    }
    Preferences prefs;
    prefs.begin("m16box", false);
    prefs.putUInt("passkey", uint32_t(atol(code)));
    prefs.putString("name", name);
    prefs.putBool("wifi", true);
    prefs.putBool("setup", true);
    prefs.end();
    String shown = name[0] ? String(name) : String(boxName);
    sendText(c, "200 OK", String(PAGE_HEAD) + "<h2>Saved</h2>The box is restarting. Join the network <b>" + shown + "</b> with the password <b>16m-" +
                              code + "</b>, then open this address again.<p>In the 16M Diag app, tap Box and give <b>" + code + "</b> when it asks for the passkey.");
    c.flush();
    c.stop();
    Serial.println("Set up by its owner. Restarting.");
    delay(1500);
    ESP.restart();
}

// -------------------------------------------------------- new firmware, by wifi

const char* updateRefusal() { return m16::update::refusal(configured, shownState == m16::State::Test, snapshotNow()); }

/** "0.4|app0|settled|": version, slot, whether it has proved itself, and why it cannot be updated now. */
String versionLine() {
    const char* why = updateRefusal();
    String v = strchr(FW_MARKER, ':') + 1;
    v.remove(v.length() - 1);
    return v + "|" + esp_ota_get_running_partition()->label + "|" + (onTrial ? "trial" : "settled") + "|" + (why ? why : "");
}

void sendPlain(WiFiClient& c, const char* status, const String& body) {
    c.printf("HTTP/1.1 %s\r\nContent-Type: text/plain; charset=utf-8\r\nContent-Length: %u\r\nCache-Control: no-store\r\nConnection: close\r\n\r\n", status, unsigned(body.length()));
    c.print(body);
}

struct Upload {
    WiFiClient& c;
    int read(uint8_t* buf, size_t cap) {
        for (uint32_t since = millis(); millis() - since < 10000;) {
            int n = c.available();
            if (n > 0) return c.read(buf, size_t(n) < cap ? size_t(n) : cap);
            if (!c.connected()) return 0;
            vTaskDelay(1);
        }
        return 0;
    }
};

struct SpareSlot {
    bool begin(uint32_t size) { return Update.begin(size); }
    bool write(uint8_t* p, size_t n) { return Update.write(p, n) == n; }
    bool finish() { return Update.end(); }           // checks the image's own SHA-256 before switching to it
    void abandon() { Update.abort(); }
};

/** POST /update, the file as the body. Restarts into the new firmware if it is good. */
void handleUpdate(WiFiClient& c) {
    m16::update::Head head;
    char text[128];
    bool ended = false;
    for (int lines = 0; lines < 60 && !ended; lines++) {
        size_t n = c.readBytesUntil('\n', text, sizeof text - 1);     // a longer line comes in pieces, which match nothing
        while (n > 0 && text[n - 1] == '\r') n--;
        text[n] = 0;
        ended = n == 0;
        head.line(text);
    }
    if (!head.asked) { sendPlain(c, "403 Forbidden", "Use the box's update page."); return; }
    if (const char* why = updateRefusal()) { sendPlain(c, "409 Conflict", why); return; }
    const esp_partition_t* spare = esp_ota_get_next_update_partition(nullptr);
    uint8_t* buf = static_cast<uint8_t*>(malloc(4096));
    if (!spare || !buf) { free(buf); sendPlain(c, "500 Internal Server Error", "The box has no room to do that."); return; }
    if (head.expects) c.print("HTTP/1.1 100 Continue\r\n\r\n");

    Serial.printf("Update: taking in %u bytes\n", unsigned(head.length));
    updating = true;
    Upload in{c};
    SpareSlot slot;
    m16::update::Result r = m16::update::receive(in, slot, head.length, spare->size, buf, 4096);
    if (!r.ok) {
        Serial.printf("Update refused: %s (%s)\n", r.why, Update.errorString());
        // Take what is still coming for a moment, or the browser never sees the reason.
        for (uint32_t since = millis(); millis() - since < 3000 && c.connected();) {
            if (c.available() > 0) c.read(buf, 4096); else vTaskDelay(1);
        }
        sendPlain(c, "400 Bad Request", r.why);
        free(buf);
        updating = false;
        return;
    }
    free(buf);
    sendPlain(c, "200 OK", spare->label);
    c.flush();
    c.stop();
    Serial.printf("Update: version %s is in. Restarting.\n", r.version);
    delay(1000);
    ESP.restart();
}

void webTask(void*) {
    WiFiServer server(80);
    WiFiClient watchers[2];
    bool listening = false;
    uint32_t lastStatus = 0;
    for (;;) {
        if (!wifiOn) {
            if (listening) {
                for (WiFiClient& w : watchers) w.stop();
                server.end();
                WiFi.softAPdisconnect(true);
                WiFi.mode(WIFI_OFF);
                listening = false;
                pageWatched = false;
                Serial.println("Wifi page off");
            }
            vTaskDelay(pdMS_TO_TICKS(200));
            continue;
        }
        if (!listening) {
            char password[16];
            if (configured) snprintf(password, sizeof password, "16m-%06u", unsigned(boxCode));
            else snprintf(password, sizeof password, "%s", m16::setup::DEFAULT_WIFI_PASSWORD);
            WiFi.mode(WIFI_AP);
            WiFi.softAP(boxName, password);
            server.begin();
            listening = true;
            if (configured) Serial.printf("Wifi page on: join \"%s\" (password 16m- and your code) and open http://%s/\n", boxName, WiFi.softAPIP().toString().c_str());
            else Serial.printf("NOT SET UP. Join \"%s\" with password %s and open http://%s/ to choose this box's code.\n", boxName, password, WiFi.softAPIP().toString().c_str());
        }

        if (onTrial && millis() > SETTLED_MS) {
            esp_ota_mark_app_valid_cancel_rollback();
            onTrial = false;
            Serial.println("The new firmware has settled. It stays.");
        }

        WiFiClient c = server.accept();
        if (c) {
            c.setTimeout(500);                               // milliseconds
            String request = c.readStringUntil('\n');
            if (request.startsWith("GET /events")) {
                c.print("HTTP/1.1 200 OK\r\nContent-Type: text/event-stream\r\nCache-Control: no-cache\r\nConnection: keep-alive\r\n\r\nretry: 2000\n\n");
                int slot = watchers[0].connected() ? 1 : 0;
                watchers[slot].stop();                       // a third viewer takes the second one's place
                watchers[slot] = c;
                lastStatus = 0;
            } else if (request.startsWith("GET /setup?")) {
                handleSetup(c, request);
                c.stop();
            } else if (request.startsWith("GET /version")) {
                sendPlain(c, "200 OK", versionLine());
                c.stop();
            } else if (request.startsWith("GET /update ") && configured) {
                sendHtml(c, updateStart, updateEnd);
                c.stop();
            } else if (request.startsWith("POST /update ")) {
                handleUpdate(c);
                c.stop();
            } else if (request.startsWith("GET / ")) {
                if (configured) sendHtml(c, pageStart, pageEnd); else sendHtml(c, setupStart, setupEnd);
                c.stop();
            } else {
                c.print("HTTP/1.1 404 Not Found\r\nContent-Length: 0\r\nConnection: close\r\n\r\n");
                c.stop();
            }
        }

        bool watched = false;
        for (WiFiClient& w : watchers) watched = watched || w.connected();
        pageWatched = watched;

        m16::Snapshot s;
        char line[200] = "data: ";
        while (xQueueReceive(toPage, &s, 0) == pdTRUE) {
            size_t n = m16::text::line(s, line + 6, sizeof line - 8);
            if (n == 0) continue;
            line[6 + n] = '\n'; line[7 + n] = '\n';
            for (WiFiClient& w : watchers) if (w.connected()) w.write(reinterpret_cast<const uint8_t*>(line), n + 8);
        }
        if (watched && millis() - lastStatus >= 1000) {
            lastStatus = millis();
            for (WiFiClient& w : watchers) if (w.connected()) w.printf("event: status\ndata: %s\n\n", stateWords(shownState));
        }
        vTaskDelay(pdMS_TO_TICKS(5));
    }
}

// -------------------------------------------------------------- bench test
//
// For the Windows tool in box/tool, over the serial port: a board on a desk, no ECU. Each command
// is a line beginning with @, and so is each answer. "@bench on" stops the ECU conversation and
// the BOOT button's usual work. It is refused while an ECU is answering, and ends by itself two
// minutes after the last command.

enum class Job : uint8_t { None, Echo, Low, High };
volatile bool benchAsked = false, benching = false;
volatile Job job = Job::None;
volatile uint32_t benchUntil = 0, lowUntil = 0;
volatile uint8_t ledSays = 0;             // 0 as usual, 1 on, 2 off
volatile uint8_t presses = 0;
m16::bench::Echo echo1200, echo7812;

void holdLine(bool low) {
    // An idle transmitter turned upside down is a line held low, by both drivers.
    uart_set_line_inverse(K_UART, low ? UART_SIGNAL_TXD_INV : UART_SIGNAL_INV_DISABLE);
    lowUntil = low ? millis() + 20000 : 0;
}

/** The ECU task's half: it owns the line, so it does the work. */
void bench() {
    benching = true;
    while (benchAsked) {
        uint32_t now = millis();
        if (int32_t(now - benchUntil) > 0) benchAsked = false;
        if (lowUntil != 0 && int32_t(now - lowUntil) > 0) holdLine(false);
        switch (job) {
            case Job::Echo:
                holdLine(false);
                echo1200 = m16::bench::echo(kline, m16::Baud::Init1200);
                echo7812 = m16::bench::echo(kline, m16::Baud::Diag7812);
                break;
            case Job::Low: holdLine(true); break;
            case Job::High: holdLine(false); break;
            case Job::None: break;
        }
        job = Job::None;
        vTaskDelay(pdMS_TO_TICKS(5));
    }
    holdLine(false);
    vTaskDelay(pdMS_TO_TICKS(5));
    kline.purge();
    ledSays = 0;
    benching = false;
}

bool ecuAnswering() { return shownState == m16::State::Polling || shownState == m16::State::Test; }

template <class Until>
bool waitFor(uint32_t ms, Until until) {
    for (uint32_t since = millis(); millis() - since < ms; delay(5)) if (until()) return true;
    return until();
}

bool run(Job j) { job = j; return waitFor(6000, [] { return job == Job::None; }); }

void command(const char* s) {
    if (!strcmp(s, "@info")) {
        uint8_t mac[6];
        esp_read_mac(mac, ESP_MAC_WIFI_STA);
        Serial.printf("\n@info version=%u.%u slot=%s trial=%d setup=%d mac=%02X%02X%02X%02X%02X%02X flash=%u rev=%u reset=%d heap=%u state=%u name=%s\n",
                      FW_MAJOR, FW_MINOR, esp_ota_get_running_partition()->label, onTrial, configured, mac[0], mac[1], mac[2], mac[3], mac[4], mac[5],
                      unsigned(ESP.getFlashChipSize()), unsigned(ESP.getChipRevision()), int(esp_reset_reason()), unsigned(ESP.getFreeHeap()),
                      unsigned(shownState), boxName);
        return;
    }
    if (!strcmp(s, "@bench on")) {
        benchUntil = millis() + 120000;
        presses = 0;
        benchAsked = true;
        // The conversation is left at the end of its current step, a few seconds at most.
        bool in = waitFor(9000, [] { return benching || !benchAsked; }) && benching;
        if (!in) benchAsked = false;
        Serial.printf("\n@bench %s\n", in ? "on" : ecuAnswering() ? "refused an ECU is answering" : "refused busy");
        return;
    }
    if (!benching) { Serial.println("\n@error bench is off"); return; }
    benchUntil = millis() + 120000;
    if (!strcmp(s, "@bench off")) {
        benchAsked = false;
        waitFor(6000, [] { return !benching; });
        Serial.println("\n@bench off");
    } else if (!strcmp(s, "@echo")) {
        bool done = run(Job::Echo);
        Serial.printf("\n@echo done=%d a=%u/%u/%u b=%u/%u/%u\n", done, echo1200.back, echo1200.sent, echo1200.wrong, echo7812.back, echo7812.sent, echo7812.wrong);
    } else if (!strcmp(s, "@low") || !strcmp(s, "@high")) {
        run(s[1] == 'l' ? Job::Low : Job::High);
        delay(20);
        Serial.printf("\n@line hears=%d\n", gpio_get_level(gpio_num_t(PIN_K_RX)));
    } else if (!strcmp(s, "@adc")) {
        int16_t mv[2];
        uint8_t valid = wideband.read(mv);
        Serial.printf("\n@adc found=%d mv1=%d mv2=%d\n", valid == 3, mv[0], mv[1]);
    } else if (!strcmp(s, "@button")) {
        Serial.printf("\n@button down=%d presses=%u\n", digitalRead(PIN_BUTTON) == LOW, presses);
    } else if (!strcmp(s, "@led on") || !strcmp(s, "@led off")) {
        ledSays = s[6] == 'n' ? 1 : 2;
        Serial.println("\n@led ok");
    } else if (!strcmp(s, "@radio")) {
        bool ap = wifiOn && WiFi.softAPIP() != IPAddress();
        int seen = -1, best = -127;
        if (ap) {                                        // listen as well, which tries the aerial
            WiFi.mode(WIFI_AP_STA);
            seen = WiFi.scanNetworks();
            for (int i = 0; i < seen; i++) if (WiFi.RSSI(i) > best) best = WiFi.RSSI(i);
            WiFi.scanDelete();
            WiFi.mode(WIFI_AP);
        }
        Serial.printf("\n@radio wifi=%d seen=%d best=%d bluetooth=%d name=%s\n", ap, seen, best, NimBLEDevice::getAdvertising()->isAdvertising(), boxName);
    } else {
        Serial.println("\n@error unknown");
    }
}

void serialCommands() {
    static char line[24];
    static size_t n = 0;
    while (Serial.available() > 0) {
        char c = char(Serial.read());
        if (c == '\r') continue;
        if (c == '\n') {
            line[n < sizeof line ? n : 0] = 0;           // too long: nothing of ours
            n = 0;
            if (line[0] == '@') command(line);
        } else if (n < sizeof line - 1) line[n++] = c;
        else n = sizeof line;
    }
}

void widebandTask(void*) { wideband.run(); }

void ecuTask(void*) {
    // After a plain power-up the ECU is starting too and is about to announce itself. After any
    // other restart it may still be in diagnostic mode, so look for that first.
    m16::Box::BootKind boot = esp_reset_reason() == ESP_RST_POWERON ? m16::Box::BootKind::PowerOn : m16::Box::BootKind::Warm;
    static m16::Box box(kline, phone, boot, FW_MAJOR, FW_MINOR, &wideband, &calStore);
    for (;;) {
        if (benchAsked) {
            if (ecuAnswering()) benchAsked = false; else bench();
        }
        box.step();
    }
}

}  // namespace

void setup() {
    // First thing, so as little of the ECU's announcement as possible is missed.
    kline.begin();
    toPhone = xQueueCreate(128, sizeof(Frame));
    fromPhone = xQueueCreate(8, sizeof(Frame));
    toPage = xQueueCreate(32, sizeof(m16::Snapshot));
    xTaskCreatePinnedToCore(ecuTask, "ecu", 4096, nullptr, 10, nullptr, 1);

    pinMode(PIN_LED, OUTPUT);
    pinMode(PIN_BUTTON, INPUT_PULLUP);
    Serial.begin(115200);
    Serial.printf("\n16M daughter box, firmware %u.%u, link protocol %u\n", FW_MAJOR, FW_MINOR, m16::frame::PROTOCOL_VERSION);

    esp_ota_img_states_t image;
    onTrial = esp_ota_get_state_partition(esp_ota_get_running_partition(), &image) == ESP_OK && image == ESP_OTA_IMG_PENDING_VERIFY;
    if (onTrial) Serial.println("New firmware, on trial: if it stops before it has settled, the old one comes back.");

    uint8_t mac[6];
    esp_read_mac(mac, ESP_MAC_BT);
    snprintf(boxName, sizeof boxName, "16M Box %02X%02X", mac[4], mac[5]);
    Preferences prefs;
    prefs.begin("m16box", true);
    boxCode = prefs.getUInt("passkey", 0);
    configured = prefs.getBool("setup", false) && boxCode >= 1 && boxCode <= 999999;
    String named = prefs.getString("name", "");
    // A new box has its wifi on, because that is the only way in to set it up.
    // So has new firmware on trial: its page coming up is how it proves itself.
    wifiOn = !configured || onTrial || prefs.getBool("wifi", true);
    prefs.end();
    if (configured && named.length() > 0 && m16::setup::validName(named.c_str())) snprintf(boxName, sizeof boxName, "%s", named.c_str());

    startBluetooth();
    xTaskCreatePinnedToCore(phoneTask, "phone", 4096, nullptr, 2, nullptr, 0);
    xTaskCreatePinnedToCore(widebandTask, "wideband", 3072, nullptr, 3, nullptr, 0);
    xTaskCreatePinnedToCore(aimTask, "aim", 3072, nullptr, 4, nullptr, 0);
    xTaskCreatePinnedToCore(webTask, "web", 6144, nullptr, 1, nullptr, 0);
    if (!wifiOn) Serial.println("Wifi page off. A short press of BOOT turns it on.");
    if (!configured) Serial.println("This box has not been set up, so it will not run tests, clear faults or take settings.");
}

void loop() {
    serialCommands();
    // LED: steady while polling, slow blink while looking for the ECU, fast blink on a line fault.
    uint32_t now = millis();
    bool on;
    switch (shownState) {
        case m16::State::Polling: case m16::State::Test: on = true; break;
        case m16::State::LineFault: on = (now / 100) % 2; break;
        default: on = (now / 500) % 2;
    }
    if (ledSays != 0) on = ledSays == 1;
    digitalWrite(PIN_LED, on);

    // BOOT: a short press turns the wifi page on or off, and the choice is kept. Held for five
    // seconds it forgets every paired phone, the code and the name: the box is as new.
    static uint32_t heldSince = 0;
    if (benching) {                      // only counted, so a test press cannot turn the wifi off or wipe the box
        static bool was = false;
        bool down = digitalRead(PIN_BUTTON) == LOW;
        if (down && !was) presses = presses + 1;
        was = down;
        heldSince = 0;
        delay(20);
        return;
    }
    if (digitalRead(PIN_BUTTON) == LOW) {
        if (heldSince == 0) heldSince = now | 1;
        if (now - heldSince > 5000) {
            NimBLEDevice::deleteAllBonds();
            Preferences prefs;
            prefs.begin("m16box", false);
            prefs.remove("setup"); prefs.remove("passkey"); prefs.remove("name"); prefs.remove("wifi");
            prefs.end();
            Serial.println("Paired phones, code and name forgotten. Restarting as a new box.");
            delay(200);
            ESP.restart();
        }
    } else if (heldSince != 0) {
        if (now - heldSince > 50 && now - heldSince < 1500 && configured) {      // a new box keeps its wifi on
            wifiOn = !wifiOn;
            Preferences prefs;
            prefs.begin("m16box", false);
            prefs.putBool("wifi", wifiOn);
            prefs.end();
        }
        heldSince = 0;
    }
    delay(20);
}
