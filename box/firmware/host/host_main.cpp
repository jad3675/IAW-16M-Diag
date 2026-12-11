// The box firmware's protocol engine built for a desk instead of an ESP32.
//
//   m16box-host --selftest          checks the line guard and fuzzes the engine against a small
//                                   built-in ECU in simulated time. No other program needed.
//   m16box-host [--boot=warm]       runs the engine in real time with its serial port and its
//                                   Bluetooth link carried over stdin/stdout, so that the Kotlin
//                                   tests can put the repo's simulated ECU on the other end.
//
// Build: c++ -std=c++17 -O2 -I lib/m16box host/host_main.cpp lib/m16box/m16_box.cpp -o m16box-host
#include <chrono>
#include <cstdio>
#include <cstdlib>
#include <cstring>
#include <deque>
#include <random>
#include <thread>
#include <vector>
#include <unistd.h>
#ifdef _WIN32
#include <fcntl.h>
#include <io.h>
#endif

#include "m16_box.h"

using namespace m16;

// ============================================================ pipe bridge

namespace {

void out(const void* p, size_t n) {
    const uint8_t* b = static_cast<const uint8_t*>(p);
    while (n > 0) {
        ssize_t w = ::write(1, b, n);
        if (w <= 0) std::exit(0);
        b += w; n -= size_t(w);
    }
}
void in(void* p, size_t n) {
    uint8_t* b = static_cast<uint8_t*>(p);
    while (n > 0) {
        ssize_t r = ::read(0, b, n);
        if (r <= 0) std::exit(0);      // the other end went away
        b += r; n -= size_t(r);
    }
}

struct PipePort : Port {
    std::chrono::steady_clock::time_point t0 = std::chrono::steady_clock::now();
    void setBaud(Baud b) override { uint8_t m[2] = {'B', uint8_t(b == Baud::Init1200 ? 0 : 1)}; out(m, 2); }
    void write(uint8_t b) override { uint8_t m[2] = {'W', b}; out(m, 2); }
    int read(uint32_t timeoutUs) override {
        uint8_t m[5] = {'R', uint8_t(timeoutUs), uint8_t(timeoutUs >> 8), uint8_t(timeoutUs >> 16), uint8_t(timeoutUs >> 24)};
        out(m, 5);
        uint8_t r[2];
        in(r, 2);
        return r[0] ? r[1] : -1;
    }
    void purge() override { uint8_t m = 'P'; out(&m, 1); }
    uint64_t micros() override {
        return uint64_t(std::chrono::duration_cast<std::chrono::microseconds>(std::chrono::steady_clock::now() - t0).count());
    }
    void sleepMs(uint32_t ms) override { std::this_thread::sleep_for(std::chrono::milliseconds(ms)); }
};

struct PipeLink : Link {
    bool quit = false;
    void send(const uint8_t* f, uint8_t len) override { uint8_t m[2] = {'N', len}; out(m, 2); out(f, len); }
    uint8_t poll(uint8_t* f, uint8_t cap) override {
        uint8_t m = 'Q';
        out(&m, 1);
        uint8_t len;
        in(&len, 1);
        if (len == 0xFF) { quit = true; return 0; }
        if (len == 0) return 0;
        std::vector<uint8_t> tmp(len);
        in(tmp.data(), len);
        if (len > cap) return 0;
        std::memcpy(f, tmp.data(), len);
        return len;
    }
};

int bridge(Box::BootKind boot) {
    PipePort port;
    PipeLink link;
    Box box(port, link, boot, 0, 1);
    while (!link.quit) box.step();
    return box.refused() == 0 ? 0 : 3;
}

// =============================================================== selftest

int failures = 0;
#define CHECK(cond, ...) do { if (!(cond)) { failures++; std::printf("FAIL %s:%d: ", __FILE__, __LINE__); std::printf(__VA_ARGS__); std::printf("\n"); } } while (0)

/** A small 1.6M in simulated time: handshake window, one-byte requests, test mode. */
struct FakeEcu : Port {
    struct Rx { uint64_t at; uint8_t byte; };
    uint64_t now = 1000;
    std::deque<Rx> rx;
    Baud hostBaud = Baud::Init1200;
    bool inDiag = false, testMode = false, engineTurning = false;
    int idx = 0;
    uint64_t lastChar = 0;
    uint8_t testCode = 0;
    uint64_t testEnds = 0;
    bool testCancelled = false;
    std::mt19937 rng{12345};

    // what the checks look at
    std::vector<std::pair<Baud, uint8_t>> wire;
    int testsRun = 0;
    int forbiddenSeen = 0;

    void reply(uint8_t b, uint64_t after) { rx.push_back({now + after, b}); }

    void finishTestIfDue() {
        if (testMode && testCode != 0 && now >= testEnds) {
            testCode = 0;
            testCancelled = false;
            reply(0xFF, 1000);
        }
    }

    void receive(uint8_t b) {
        if (!inDiag) {
            uint64_t gapMs = (now - lastChar) / 1000;
            if (idx == 0) { if (b == 0x0F) { idx = 1; lastChar = now; } }
            else if (idx == 1) { if (b == 0xAA && gapMs >= 85 && gapMs <= 131) { idx = 2; lastChar = now; } else idx = 0; }
            else { idx = 0; if (b == 0xCC && gapMs >= 85 && gapMs <= 131) inDiag = true; }
            return;
        }
        if (b == 0x8E || b == 0x8F) forbiddenSeen++;
        if (testMode) {
            if (b == 0xFF) {
                if (testCode != 0) { testCancelled = true; testEnds = now; }
                else { reply(0xFF, 2000); testMode = false; }
                return;
            }
            if (testCode == 0 && b >= 0x80 && b <= 0x8F) {
                reply(b, 2000);
                testCode = b;
                testsRun++;
                testEnds = now + 50000 + rng() % 400000;
                return;
            }
        } else if (b == 0xAA) {
            if (engineTurning) return;
            reply(0xAA, 2000);
            testMode = true;
            testCode = 0;
            return;
        }
        if (b >= 1 && b <= 0x30) reply(b == var::FGSTAT ? uint8_t(engineTurning ? 0x06 : 0x04) : uint8_t(0x20 + b), 2000);
    }

    void setBaud(Baud b) override { hostBaud = b; }
    void write(uint8_t b) override {
        wire.push_back({hostBaud, b});
        uint64_t byteUs = hostBaud == Baud::Init1200 ? 8333 : 1280;
        rx.push_back({now + byteUs, b});                          // the line echo
        bool ecuAtThisBaud = inDiag ? hostBaud == Baud::Diag7812 : hostBaud == Baud::Init1200;
        if (ecuAtThisBaud) receive(b);
    }
    int read(uint32_t timeoutUs) override {
        uint64_t until = now + timeoutUs;
        for (;;) {
            finishTestIfDue();
            // earliest byte due
            size_t best = rx.size();
            for (size_t i = 0; i < rx.size(); i++) if (best == rx.size() || rx[i].at < rx[best].at) best = i;
            if (best != rx.size() && rx[best].at <= until) {
                if (rx[best].at > now) now = rx[best].at;
                uint8_t b = rx[best].byte;
                rx.erase(rx.begin() + long(best));
                return b;
            }
            if (testMode && testCode != 0 && testEnds <= until) { now = testEnds; continue; }
            now = until;
            return -1;
        }
    }
    void purge() override {
        for (size_t i = 0; i < rx.size();) { if (rx[i].at <= now) rx.erase(rx.begin() + long(i)); else i++; }
    }
    uint64_t micros() override { now += 20; return now; }
    void sleepMs(uint32_t ms) override { now += uint64_t(ms) * 1000; }
};

struct FuzzLink : Link {
    std::mt19937 rng{777};
    bool active = false;
    int naksNotAllowed = 0, testsPassed = 0, samples = 0, sent = 0, engineTurningRefusals = 0;
    void send(const uint8_t* f, uint8_t len) override {
        CHECK(len >= 1 && len <= frame::MAX_LEN, "frame of %d bytes", len);
        if (f[0] == frame::SAMPLE) samples++;
        if (f[0] == frame::NAK && f[3] == uint8_t(NakReason::NotAllowed)) naksNotAllowed++;
        if (f[0] == frame::TEST && f[2] == uint8_t(TestPhase::Passed)) testsPassed++;
        if (f[0] == frame::TEST && f[2] == uint8_t(TestPhase::EngineTurning)) engineTurningRefusals++;
    }
    uint8_t poll(uint8_t* f, uint8_t cap) override {
        if (!active || rng() % 3 != 0) return 0;
        sent++;
        uint8_t len;
        switch (rng() % 8) {
            case 0: case 1: case 2:          // a test request, any code from 80h to 8Fh
                f[0] = frame::RUN_TEST; f[1] = uint8_t(0x80 + rng() % 16); len = 2; break;
            case 3:                          // a test request with any code at all
                f[0] = frame::RUN_TEST; f[1] = uint8_t(rng()); len = 2; break;
            case 4:                          // a variable read with any codes at all
                f[0] = frame::READ_VARS; f[1] = uint8_t(rng());
                len = uint8_t(2 + rng() % 18);
                for (uint8_t i = 2; i < len; i++) f[i] = uint8_t(rng() % 4 ? 1 + rng() % 0x30 : rng());
                break;
            case 5: f[0] = frame::CANCEL_TEST; len = 1; break;
            default:                         // noise
                len = uint8_t(1 + rng() % cap);
                for (uint8_t i = 0; i < len; i++) f[i] = uint8_t(rng());
        }
        return len;
    }
};

bool wireByteAllowed(Baud baud, uint8_t b) {
    if (b == 0x8E || b == 0x8F) return false;
    if (baud == Baud::Init1200) return b == 0x0F || b == 0xAA || b == 0xCC;
    if (b >= 0x01 && b <= 0x30) return true;
    if (b == 0xAA || b == 0xFF) return true;
    return b == 0x80 || b == 0x81 || b == 0x82 || b == 0x83 || b == 0x84 || b == 0x86 || b == 0x87;
}

int selftest() {
    // 1. the guard, every mode against every byte
    const LineGuard::Mode modes[] = {LineGuard::Mode::Init, LineGuard::Mode::Diag, LineGuard::Mode::TestArmed, LineGuard::Mode::TestRunning};
    for (LineGuard::Mode m : modes) {
        int allowed = 0;
        for (int b = 0; b < 256; b++) {
            if (LineGuard::allowed(m, uint8_t(b))) allowed++;
            if (b == 0x8E || b == 0x8F) CHECK(!LineGuard::allowed(m, uint8_t(b)), "guard lets %02X through in mode %d", b, int(m));
        }
        int expect = m == LineGuard::Mode::Init ? 3 : m == LineGuard::Mode::Diag ? 0x30 + 1 : m == LineGuard::Mode::TestArmed ? 7 + 1 : 1;
        CHECK(allowed == expect, "mode %d allows %d bytes, expected %d", int(m), allowed, expect);
    }
    for (int b = 0x80; b <= 0x8F; b++) {
        bool listed = b == 0x80 || b == 0x81 || b == 0x82 || b == 0x83 || b == 0x84 || b == 0x86 || b == 0x87;
        CHECK(LineGuard::isTest(uint8_t(b)) == listed, "test list wrong for %02X", b);
    }

    // 2. the engine against the built-in ECU, with a phone sending anything it likes
    FakeEcu ecu;
    FuzzLink link;
    Box box(ecu, link, Box::BootKind::PowerOn, 0, 1);
    for (int i = 0; i < 200 && !box.connected(); i++) box.step();
    CHECK(box.connected(), "never connected to the built-in ECU");
    link.active = true;
    for (int i = 0; i < 400000; i++) {
        if (i % 5000 == 0) ecu.engineTurning = (i / 5000) % 4 == 3;
        box.step();
    }
    size_t at7812 = 0;
    for (auto& w : ecu.wire) {
        if (w.first == Baud::Diag7812) at7812++;
        if (!wireByteAllowed(w.first, w.second)) {
            CHECK(false, "byte %02X went out at %s baud", w.second, w.first == Baud::Init1200 ? "1200" : "7812");
            break;
        }
    }
    CHECK(ecu.forbiddenSeen == 0, "the ECU received 8E or 8F %d times", ecu.forbiddenSeen);
    CHECK(box.refused() == 0, "the engine tried %u bytes that the guard had to stop", unsigned(box.refused()));
    CHECK(link.naksNotAllowed > 1000, "only %d refusals: the fuzz is not reaching the test path", link.naksNotAllowed);
    CHECK(link.testsPassed > 100, "only %d tests passed: the fuzz is not reaching test mode", link.testsPassed);
    CHECK(link.engineTurningRefusals > 10, "only %d engine-turning refusals", link.engineTurningRefusals);
    CHECK(link.samples > 10000, "only %d samples", link.samples);
    std::printf("selftest: %zu bytes on the line at 7812 baud, %d commands from the phone, %d tests run by the ECU, "
                "%d passed, %d refused as not allowed, %d refused with the engine turning, %d samples: %s\n",
                at7812, link.sent, ecu.testsRun, link.testsPassed, link.naksNotAllowed, link.engineTurningRefusals,
                link.samples, failures == 0 ? "OK" : "FAILED");
    return failures == 0 ? 0 : 1;
}

}  // namespace

int main(int argc, char** argv) {
    Box::BootKind boot = Box::BootKind::PowerOn;
    for (int i = 1; i < argc; i++) {
        if (!std::strcmp(argv[i], "--selftest")) return selftest();
        if (!std::strcmp(argv[i], "--boot=warm")) boot = Box::BootKind::Warm;
    }
#ifdef _WIN32
    _setmode(0, _O_BINARY);
    _setmode(1, _O_BINARY);
#endif
    return bridge(boot);
}
