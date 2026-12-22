// The box firmware's protocol engine built for a desk instead of an ESP32.
//
//   m16box-host --selftest          checks the line guard and fuzzes the engine against a small
//                                   built-in ECU in simulated time. No other program needed.
//   m16box-host --scale             prints the scaling tables, for checking against the app's.
//   m16box-host [--boot=warm] [--analog] [--tell] [--not-set-up]
//                                   runs the engine in real time with its serial port and its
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

#include "m16_aim.h"
#include "m16_bench.h"
#include "m16_box.h"
#include "m16_setup.h"
#include "m16_update.h"
#include "m16_text.h"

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
    bool locked = false;            // as a box whose owner has not chosen its code yet
    bool setUp() override { return !locked; }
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

/** Wideband voltages from the other end of the pipe. */
struct PipeAnalog : Analog {
    uint8_t read(int16_t mv[2]) override {
        uint8_t m = 'A';
        out(&m, 1);
        uint8_t r[5];
        in(r, 5);
        mv[0] = int16_t(r[1] | r[2] << 8);
        mv[1] = int16_t(r[3] | r[4] << 8);
        return r[0];
    }
};

struct MemoryStore : Store {
    Cal kept[2];
    bool load(Cal cal[2]) override { cal[0] = kept[0]; cal[1] = kept[1]; return true; }
    void save(const Cal cal[2]) override { kept[0] = cal[0]; kept[1] = cal[1]; }
};

/** Also passes on, as text, what the wifi page and the AiM logger would be sent for each sample. */
struct TellingLink : PipeLink {
    void latest(const Snapshot& s) override {
        char buf[160];
        size_t n = text::line(s, buf, sizeof buf);
        uint8_t m[2] = {'T', uint8_t(n)};
        out(m, 2);
        out(buf, n);
        // one second of the AiM stream for this snapshot
        uint8_t pk[5], count = 0, all[100 * 5];
        for (uint8_t t = 0; t < 100; t++) if (aim::tick(t, s, pk)) { std::memcpy(all + 5 * count, pk, 5); count++; }
        uint8_t h[2] = {'M', count};
        out(h, 2);
        out(all, size_t(count) * 5);
    }
};

int bridge(Box::BootKind boot, bool analog, bool tell, bool locked) {
    PipePort port;
    PipeLink plain;
    TellingLink telling;
    PipeLink& link = tell ? static_cast<PipeLink&>(telling) : plain;
    link.locked = locked;
    PipeAnalog wideband;
    MemoryStore store;
    Box box(port, link, boot, 0, 2, analog ? &wideband : nullptr, &store);
    while (!link.quit) box.step();
    return box.refused() == 0 ? 0 : 3;
}

/** The scaling tables, for checking against the app's. */
int dumpScale() {
    for (int raw = 0; raw < 256; raw++)
        std::printf("B %d %u %u %d %u %u %u %u\n", raw, unsigned(scale::throttleWords(uint8_t(raw))),
                    unsigned(scale::throttleTenthsDeg(uint8_t(raw))), int(scale::tempC(uint8_t(raw))),
                    unsigned(scale::batteryMv(uint8_t(raw))), unsigned(scale::baroMmHg(uint8_t(raw))),
                    unsigned(scale::advanceTenths(uint8_t(raw))), 0u);
    for (unsigned w = 229; w < 65536; w += 97) std::printf("W %u %u %u\n", w, unsigned(scale::rpm(uint16_t(w))), unsigned(scale::injectorUs(uint16_t(w))));
    std::printf("W 65535 %u %u\n", unsigned(scale::rpm(0xFFFF)), unsigned(scale::injectorUs(0xFFFF)));
    std::printf("W 0 %u 0\n", unsigned(scale::rpm(0)));
    return 0;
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
            case 6:                          // a calibration, sometimes well formed
                f[0] = frame::SET_CAL; f[1] = uint8_t(rng() % 3);
                len = uint8_t(rng() % 4 ? 10 : 2 + rng() % 12);
                for (uint8_t i = 2; i < len; i++) f[i] = uint8_t(rng());
                break;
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
    if (b >= 0x01 && b <= 0x4F) return true;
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
        int expect = m == LineGuard::Mode::Init ? 3 : m == LineGuard::Mode::Diag ? 0x4F + 1 : m == LineGuard::Mode::TestArmed ? 7 + 1 : 1;
        CHECK(allowed == expect, "mode %d allows %d bytes, expected %d", int(m), allowed, expect);
    }
    for (int b = 0x80; b <= 0x8F; b++) {
        bool listed = b == 0x80 || b == 0x81 || b == 0x82 || b == 0x83 || b == 0x84 || b == 0x86 || b == 0x87;
        CHECK(LineGuard::isTest(uint8_t(b)) == listed, "test list wrong for %02X", b);
    }

    // 2. the AiM stream. 1003 rpm is the worked example in circulation: 01 A3 03 EB 92.
    {
        uint8_t pk[5];
        aim::packet(1, 1003, pk);
        CHECK(pk[0] == 0x01 && pk[1] == 0xA3 && pk[2] == 0x03 && pk[3] == 0xEB && pk[4] == 0x92, "AiM packet %02X %02X %02X %02X %02X", pk[0], pk[1], pk[2], pk[3], pk[4]);
        Snapshot s;
        int n = 0;
        for (uint8_t t = 0; t < 100; t++) if (aim::tick(t, s, pk)) n++;
        CHECK(n == 0, "%d AiM packets with no ECU", n);
        s.polling = true; s.revWord = 15000; s.tps = 100; s.water = 135; s.air = 78; s.battery = 222;
        int per[256] = {0};
        for (uint8_t t = 0; t < 100; t++) if (aim::tick(t, s, pk)) {
            per[pk[0]]++;
            CHECK(pk[1] == 0xA3 && pk[4] == uint8_t(pk[0] + pk[1] + pk[2] + pk[3]), "AiM framing");
            unsigned v = unsigned(pk[2] << 8 | pk[3]);
            if (pk[0] == aim::CH_RPM) CHECK(v == 1000, "rpm %u", v);
            if (pk[0] == aim::CH_WATER) CHECK(v == 1800, "water %u (80 C is 1800)", v);
            if (pk[0] == aim::CH_AIR) CHECK(v == 1230, "air %u (23 C is 1230)", v);
            if (pk[0] == aim::CH_BATTERY) CHECK(v == 1387, "battery %u (13.875 V is 1387)", v);
            if (pk[0] == aim::CH_THROTTLE) CHECK(v == 169, "throttle %u (16.9 degrees is 169)", v);
        }
        CHECK(per[aim::CH_RPM] == 10 && per[aim::CH_THROTTLE] == 10 && per[aim::CH_BATTERY] == 5 && per[aim::CH_WATER] == 2 &&
              per[aim::CH_AIR] == 2 && per[aim::CH_LAMBDA] == 0, "AiM rates %d %d %d %d %d %d", per[1], per[45], per[33], per[17], per[97], per[105]);
        Cal c; c.mv1 = 500; c.lambda1 = 683; c.mv2 = 4500; c.lambda2 = 1365;
        CHECK(c.lambda1000(2500) == 1024, "calibration midpoint %u", unsigned(c.lambda1000(2500)));
        CHECK(Cal().lambda1000(2500) == 0, "no calibration should give no lambda");
        s.analogValid = 1; s.lambda1000[0] = c.lambda1000(2500);
        int lam = 0;
        for (uint8_t t = 0; t < 100; t++) if (aim::tick(t, s, pk) && pk[0] == aim::CH_LAMBDA) { lam++; CHECK((pk[2] << 8 | pk[3]) == 1024, "lambda"); }
        CHECK(lam == 10, "%d lambda packets a second", lam);
        char line[160];
        s.injWord = 1150; s.advance = 32; s.baro = 234; s.fgstat = 0x06; s.stampUs = 12345678; s.mv[0] = 2500;
        size_t len = text::line(s, line, sizeof line);
        CHECK(len && !std::strcmp(line, "12.345,1000,100,16.9,2.300,16.0,80,23,760,13.87,06,1.024,,2.500,"), "page line: %s", line);
    }

    // 3. what the setup page may send
    {
        char code[7], name[setup::NAME_LIMIT + 1];
        CHECK(setup::parse("code=482915&name=My+916", code, name) && !std::strcmp(code, "482915") && !std::strcmp(name, "My 916"), "plain setup");
        CHECK(setup::parse("name=Red%20one&code=907214", code, name) && !std::strcmp(name, "Red one"), "fields in either order, percent-encoded");
        CHECK(setup::parse("code=482915", code, name) && name[0] == 0, "the name is optional");
        const char* bad[] = {"", "code=", "code=12345", "code=1234567", "code=12a456", "code=111111", "code=123456", "code=654321",
                             "name=x", "code=482915&name=%3Cscript%3E", "code=482915&name=waytoolongforanetworknameXX", "code=482915&name=+x",
                             "code=482915&name=a%2", "code=482915&name=a%zz", "xcode=482915"};
        for (const char* q : bad) CHECK(!setup::parse(q, code, name), "setup accepted \"%s\"", q);
        CHECK(setup::validCode("135790") && setup::validCode("000001") && !setup::validCode("012345") && !setup::validCode("987654"), "codes");
        CHECK(strlen(setup::DEFAULT_WIFI_PASSWORD) >= 8, "the default wifi password is too short for WPA2");
    }
    // 3b. the bench test's exercise of the line
    {
        struct Wire : Port {
            int fault = 0; std::deque<uint8_t> q; int n = 0; bool harmful = false; Baud baud = Baud::Init1200;
            void setBaud(Baud b) override { baud = b; }
            void write(uint8_t b) override {
                harmful = harmful || !LineGuard::allowed(baud == Baud::Init1200 ? LineGuard::Mode::Init : LineGuard::Mode::Diag, b);
                n++;
                if (fault == 1) return;                       // dead
                if (fault == 2 && n % 50 == 0) b ^= 4;        // a bad bit now and then
                if (fault == 3) b = 0;                        // stuck low
                q.push_back(b);
            }
            int read(uint32_t) override { if (q.empty()) return -1; int b = q.front(); q.pop_front(); return b; }
            void purge() override { q.clear(); }
            uint64_t micros() override { return 0; }
            void sleepMs(uint32_t) override {}
        };
        for (Baud b : {Baud::Init1200, Baud::Diag7812}) for (int fault = 0; fault < 4; fault++) {
            Wire w; w.fault = fault;
            auto e = bench::echo(w, b);
            bool should = fault == 0 || (fault == 2 && b == Baud::Init1200);     // too few bytes there to meet the bad one
            CHECK(e.good() == should && !w.harmful, "bench echo, fault %d", fault);
        }
    }
    // 4. new firmware by wifi: a good file goes in whole, anything else leaves the box as it was
    {
        struct In {
            const std::vector<uint8_t>& d; size_t at, chunk;
            int read(uint8_t* b, size_t cap) {
                size_t n = d.size() - at; if (n > cap) n = cap; if (n > chunk) n = chunk;
                if (n) std::memcpy(b, d.data() + at, n);
                at += n; return int(n);
            }
        };
        struct Flash {
            std::vector<uint8_t> got; bool beginOk = true, writeOk = true, finishOk = true; int begun = 0, finished = 0, abandoned = 0;
            bool begin(uint32_t) { begun++; return beginOk; }
            bool write(uint8_t* p, size_t n) { got.insert(got.end(), p, p + n); return writeOk; }
            bool finish() { finished++; return finishOk; }
            void abandon() { abandoned++; }
        };
        uint8_t buf[4096];
        const uint32_t room = 1966080, size = 150000;
        auto image = [&](const char* mark, size_t at) { std::vector<uint8_t> v(size, 0x31); v[0] = 0xE9; std::memcpy(&v[at], mark, strlen(mark)); return v; };
        for (size_t chunk : {size_t(1), size_t(7), size_t(1436), size_t(4096)})
            for (size_t at : {size_t(1), size_t(4090), size_t(size - 21)}) {
                auto v = image("16M-BOX-FIRMWARE:0.4;", at);
                In in{v, 0, chunk}; Flash f;
                auto r = update::receive(in, f, size, room, buf, sizeof buf);
                CHECK(r.ok && !std::strcmp(r.version, "0.4") && f.got == v && f.finished == 1 && f.abandoned == 0, "good file, chunk %u at %u", unsigned(chunk), unsigned(at));
            }
        auto refused = [&](std::vector<uint8_t> v, uint32_t said, Flash f, const char* what) {
            In in{v, 0, 4096};
            auto r = update::receive(in, f, said, room, buf, sizeof buf);
            CHECK(!r.ok && r.why && r.why[0], "accepted: %s", what);
            CHECK(f.abandoned == (f.begun && f.beginOk && !f.finished ? 1 : 0), "slot left open: %s", what);
            return f.finished;
        };
        auto good = image("16M-BOX-FIRMWARE:0.4;", 5000);
        CHECK(!refused(good, size + 1, Flash(), "cut short"), "a short upload was finished");
        CHECK(!refused(image("some other project", 5000), size, Flash(), "another project"), "a foreign image was finished");
        for (const char* m : {"16M-BOX-FIRMWARE:", "16M-BOX-FIRMWARE:0;", "16M-BOX-FIRMWARE:0.;", "16M-BOX-FIRMWARE:.4;", "16M-BOX-FIRMWARE:0.4.1;", "16M-BOX-FIRMWARE:0.4x"})
            CHECK(!refused(image(m, 5000), size, Flash(), m), "bad marker %s was finished", m);
        auto text = good; text[0] = '<';
        CHECK(!refused(text, size, Flash(), "not an image"), "not an image");
        CHECK(!refused(good, 0, Flash(), "no length") && !refused(good, room + 1, Flash(), "too big"), "sizes");
        Flash f; f.beginOk = false; CHECK(!refused(good, size, f, "slot will not open"), "begin");
        f = Flash(); f.writeOk = false; CHECK(!refused(good, size, f, "write fails"), "write");
        f = Flash(); f.finishOk = false; CHECK(refused(good, size, f, "checksum wrong") == 1, "finish");

        update::Head h;
        h.line("Host: 192.168.4.1"); h.line("content-LENGTH:  1260625"); h.line("X-16M-Update: 1"); h.line("Expect: 100-continue");
        CHECK(h.length == 1260625 && h.asked && h.expects, "headers");
        update::Head e; e.line("Content-Length: -5"); e.line("X-16M-Update: 10");
        CHECK(e.length == 0 && !e.asked && !e.expects, "bad headers");
        Snapshot s;
        CHECK(!update::refusal(true, false, s) && update::refusal(false, false, s) && update::refusal(true, true, s), "refusals");
        s.polling = true; CHECK(!update::refusal(true, false, s), "engine stopped");
        s.fgstat = FGSTAT_ENGINE_TURNING; CHECK(update::refusal(true, false, s), "engine turning");
        s.polling = false; CHECK(!update::refusal(true, false, s), "a stale reading should not block");
    }
    // and a box that has not been set up takes no test and no calibration, even from a phone that asks properly
    {
        struct Locked : Link {
            std::deque<std::vector<uint8_t>> in;
            int notSetUp = 0, tests = 0, cals = 0, flagged = 0, samples = 0;
            bool setUp() override { return false; }
            void send(const uint8_t* f, uint8_t) override {
                if (f[0] == frame::NAK && f[3] == uint8_t(NakReason::NotSetUp)) notSetUp++;
                if (f[0] == frame::TEST) tests++;
                if (f[0] == frame::CAL && (f[1] | f[2])) cals++;
                if (f[0] == frame::STATUS && (f[2] & status_flag::NOT_SET_UP)) flagged++;
                if (f[0] == frame::SAMPLE) samples++;
            }
            uint8_t poll(uint8_t* f, uint8_t) override {
                if (in.empty()) return 0;
                std::memcpy(f, in.front().data(), in.front().size());
                uint8_t n = uint8_t(in.front().size());
                in.pop_front();
                return n;
            }
        } link;
        FakeEcu ecu;
        Box box(ecu, link, Box::BootKind::PowerOn, 0, 3);
        for (int i = 0; i < 200 && !box.connected(); i++) box.step();
        link.in.push_back({frame::RUN_TEST, 0x84});
        link.in.push_back({frame::RUN_TEST, 0x80});
        link.in.push_back({frame::SET_CAL, 0, 0xF4, 0x01, 0x44, 0x02, 0x94, 0x11, 0xCC, 0x04});
        link.in.push_back({frame::READ_VARS, 9, 0x0A});
        for (int i = 0; i < 50; i++) box.step();
        CHECK(link.notSetUp == 3 && link.tests == 0 && link.cals == 0, "a box not set up: %d refusals, %d tests, %d calibrations", link.notSetUp, link.tests, link.cals);
        CHECK(link.flagged > 0 && link.samples > 40, "it should still say so and still send samples (%d, %d)", link.flagged, link.samples);
        bool sawAA = false;
        for (auto& w : ecu.wire) if (w.first == Baud::Diag7812 && w.second == 0xAA) sawAA = true;
        CHECK(!sawAA && ecu.testsRun == 0, "test mode was asked for by a box that is not set up");
    }

    // 4. the engine against the built-in ECU, with a phone sending anything it likes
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
    bool analog = false, tell = false, locked = false;
    for (int i = 1; i < argc; i++) {
        if (!std::strcmp(argv[i], "--selftest")) return selftest();
        if (!std::strcmp(argv[i], "--scale")) return dumpScale();
        if (!std::strcmp(argv[i], "--boot=warm")) boot = Box::BootKind::Warm;
        if (!std::strcmp(argv[i], "--analog")) analog = true;       // wideband voltages come from the other end of the pipe
        if (!std::strcmp(argv[i], "--tell")) tell = true;           // also send the wifi page's line and the AiM packets
        if (!std::strcmp(argv[i], "--not-set-up")) locked = true;   // a box straight out of the bag
    }
#ifdef _WIN32
    _setmode(0, _O_BINARY);
    _setmode(1, _O_BINARY);
#endif
    return bridge(boot, analog, tell, locked);
}
