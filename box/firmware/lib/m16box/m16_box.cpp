#include "m16_box.h"

namespace m16 {

namespace {
const uint8_t INIT_BYTES[3] = {0x0F, 0xAA, 0xCC};

// Engine speed, throttle and injector time go in every sample. One more value rides along from
// this rotation: spark advance every other sample, the slow ones taking turns in between.
// The same order as LivePoller in the app.
const uint8_t ROTATION[12] = {
    var::ADVANCE, var::WATER_TEMP, var::ADVANCE, var::BATTERY, var::ADVANCE, var::FGSTAT,
    var::ADVANCE, var::AIR_TEMP,   var::ADVANCE, var::BARO,    var::ADVANCE, var::TPS_TRIM,
};
const uint8_t SWEEP[7] = {
    var::ADVANCE, var::WATER_TEMP, var::BATTERY, var::FGSTAT, var::AIR_TEMP, var::BARO, var::TPS_TRIM,
};

constexpr uint16_t STATS_EVERY = 1000;          // requests
constexpr uint64_t HEARTBEAT_US = 2000000;
constexpr uint32_t BURST_GAP_US = 50000;        // a longer pause is not part of a burst

inline void le16(uint8_t* p, uint16_t v) { p[0] = uint8_t(v); p[1] = uint8_t(v >> 8); }
inline void le32(uint8_t* p, uint32_t v) { le16(p, uint16_t(v)); le16(p + 2, uint16_t(v >> 16)); }
inline int bitsSet(uint8_t v) { int n = 0; for (; v; v &= uint8_t(v - 1)) n++; return n; }
}  // namespace

Box::Box(Port& port, Link& link, BootKind boot, uint8_t fwMajor, uint8_t fwMinor, Analog* analog, Store* store)
    : port_(port), link_(link), boot_(boot), fwMajor_(fwMajor), fwMinor_(fwMinor), analog_(analog), store_(store) {
    if (store_) store_->load(cal_);
}

void Box::step() {
    if (!connected_) {
        connectCycle();
        return;
    }
    if (!sample()) {
        lost();
        return;
    }
    serviceCommand();
    heartbeat();
}

// ------------------------------------------------------------------- line

/** Every byte this box ever sends to the ECU passes through here. */
bool Box::put(uint8_t b) {
    if (!LineGuard::allowed(mode_, b)) {
        refused_++;
        return false;
    }
    port_.write(b);
    return true;
}

/** Sends a byte and takes its echo back off the line. False if the line did not carry it. */
bool Box::putWithEcho(uint8_t b) {
    if (!put(b)) return false;
    int e = port_.read(ECHO_TIMEOUT_US);
    return e == b;
}

/** One request, one reply. No retry. */
bool Box::request(uint8_t code, uint8_t& value) {
    if (code < var::FIRST || code > var::LAST) return false;
    if (!putWithEcho(code)) return false;
    int r = port_.read(REPLY_TIMEOUT_US);
    if (r < 0) {
        if (timeouts_ < 255) timeouts_++;
        return false;
    }
    uint64_t now = port_.micros();
    if (lastReplyUs_ != 0 && now - lastReplyUs_ < BURST_GAP_US) {
        uint32_t period = uint32_t(now - lastReplyUs_);
        periodSumUs_ += period;
        if (period > periodMaxUs_) periodMaxUs_ = period;
        if (++timed_ >= STATS_EVERY) sendStats();
    }
    lastReplyUs_ = now;
    value = uint8_t(r);
    return true;
}

bool Box::readVar(uint8_t code, uint8_t& value) {
    if (request(code, value)) return true;
    sampleFlags_ |= sample_flag::RETRIED;
    port_.sleepMs(30);
    port_.purge();
    return request(code, value);
}

/**
 * The ECU serves each half of a 16-bit value straight from RAM on separate requests, so the
 * halves can come from different moments. Reading the high byte again shows whether the value
 * moved in between; if it did, the low byte is fetched again.
 */
bool Box::readWordStable(uint8_t msb, uint8_t lsb, uint16_t& word, uint8_t rereadFlag) {
    uint8_t h1, l, h2;
    if (!readVar(msb, h1) || !readVar(lsb, l) || !readVar(msb, h2)) return false;
    if (h1 != h2) {
        if (!readVar(lsb, l)) return false;
        sampleFlags_ |= rereadFlag;
        if (rereads_ < 255) rereads_++;
    }
    word = uint16_t(uint16_t(h2) << 8 | l);
    return true;
}

/** Sends one byte, swallows its echo, and returns the ECU's own reply or -1. */
int Box::sendForReply(uint8_t b, uint32_t timeoutMs) {
    if (!putWithEcho(b)) return -1;
    return port_.read(timeoutMs * 1000);
}

void Box::sleepUntil(uint64_t us) {
    uint64_t now = port_.micros();
    if (us > now + 3000) port_.sleepMs(uint32_t((us - now - 2000) / 1000));
    while (port_.micros() < us) {}
}

// ------------------------------------------------------------- connecting

void Box::connectCycle() {
    bool first = firstCycle_;
    firstCycle_ = false;

    if (first && boot_ == BootKind::PowerOn) {
        // Box and ECU share the switched feed, so the ECU is announcing itself about now, once.
        setState(State::Listening);
        if (listen(1500, false)) idle(600);
        if (handshake()) entered();
        return;
    }

    // Any other time the ECU may still be in diagnostic mode from before.
    if (probeDiag()) {
        entered();
        return;
    }
    if (handshake()) {
        entered();
        return;
    }
    setState(hearsItself_ ? State::Listening : State::LineFault);
    if (listen(3000, true)) {
        idle(600);
        if (handshake()) entered();
    }
}

/** Waits at 1200 baud for 55h, four key bytes and a checksum. */
bool Box::listen(uint32_t ms, bool purgeFirst) {
    port_.setBaud(Baud::Init1200);
    mode_ = LineGuard::Mode::Init;
    if (purgeFirst) port_.purge();
    uint8_t buf[16];
    uint8_t n = 0;
    bool sawBad = false;
    uint64_t deadline = port_.micros() + uint64_t(ms) * 1000;
    while (port_.micros() < deadline) {
        serviceIdle();
        heartbeat();
        // Once something is arriving, wait longer for the rest of it: the six bytes can be spread out.
        int r = port_.read(n == 0 ? 100000 : 400000);
        if (r < 0) { n = 0; continue; }
        if (n == sizeof buf) {          // line noise ahead of the code: keep the newest half
            for (uint8_t i = 0; i < sizeof buf / 2; i++) buf[i] = buf[i + sizeof buf / 2];
            n = sizeof buf / 2;
        }
        buf[n++] = uint8_t(r);
        if (n < 6 || buf[n - 6] != 0x55) continue;
        const uint8_t* code = buf + n - 6;
        uint8_t sum = 0;
        for (uint8_t k = 0; k < 5; k++) sum = uint8_t(sum + code[k]);
        for (uint8_t k = 0; k < 6; k++) wake_[k] = code[k];
        wakeSeen_ = true;
        wakeChecksumBad_ = sum != code[5];
        if (!wakeChecksumBad_) return true;
        sawBad = true;                  // perhaps a stray 55h ahead of the real one: keep listening
    }
    return sawBad;
}

bool Box::handshake() {
    setState(State::Handshake);
    port_.setBaud(Baud::Init1200);
    mode_ = LineGuard::Mode::Init;
    port_.sleepMs(40);
    port_.purge();
    uint8_t heard = 0;
    uint64_t t0 = port_.micros();
    for (uint8_t i = 0; i < 3; i++) {
        sleepUntil(t0 + uint64_t(i) * INIT_GAP_MS * 1000);
        put(INIT_BYTES[i]);
        // A byte takes 8.3 ms at this speed. The ECU's own power-on bytes can be mixed in.
        uint64_t until = port_.micros() + 30000;
        while (port_.micros() < until) {
            int r = port_.read(uint32_t(until - port_.micros()));
            if (r == INIT_BYTES[i]) { heard++; break; }
        }
    }
    hearsItself_ = heard == 3;
    port_.sleepMs(150);
    port_.setBaud(Baud::Diag7812);
    mode_ = LineGuard::Mode::Diag;
    port_.sleepMs(40);
    port_.purge();
    if (!hearsItself_) return false;   // nothing reached the line, so there is nothing to probe
    lastReplyUs_ = 0;
    uint8_t a, b;
    return request(var::BATTERY, a) && request(var::WATER_TEMP, b) && believable();
}

/** Is an ECU already answering at 7812 baud? */
bool Box::probeDiag() {
    port_.setBaud(Baud::Diag7812);
    mode_ = LineGuard::Mode::Diag;
    port_.sleepMs(40);
    port_.purge();
    lastReplyUs_ = 0;
    uint8_t a, b;
    if (!request(var::BATTERY, a)) return false;
    hearsItself_ = true;
    return request(var::WATER_TEMP, b) && believable();
}

/**
 * A dead line does not read as silence: stray pulses come back as FFh, or FFh with one bit
 * knocked out, once per byte sent. A running ECU never answers everything that way.
 */
bool Box::believable() {
    static const uint8_t codes[6] = {var::BATTERY, var::WATER_TEMP, var::AIR_TEMP, var::TPS, var::BARO, var::ADVANCE};
    uint8_t noise = 0;
    for (uint8_t c : codes) {
        uint8_t v;
        if (!request(c, v)) return false;
        if (bitsSet(uint8_t(v ^ 0xFF)) <= 1) noise++;
    }
    return noise < 5;
}

void Box::entered() {
    connected_ = true;
    if (connects_ < 255) connects_++;
    slot_ = 0;
    setState(State::Polling);
    if (!sweep()) lost();
}

void Box::lost() {
    connected_ = false;
    setState(State::Lost);
}

/** A pause during which the phone still gets answers. */
void Box::idle(uint32_t ms) {
    uint64_t until = port_.micros() + uint64_t(ms) * 1000;
    while (port_.micros() < until) {
        serviceIdle();
        heartbeat();
        port_.sleepMs(20);
    }
}

// -------------------------------------------------------------- connected

/** Everything the rotation carries, once, so the phone has a whole picture from the first sample. */
bool Box::sweep() {
    uint8_t values[sizeof SWEEP];
    for (uint8_t i = 0; i < sizeof SWEEP; i++) {
        if (!readVar(SWEEP[i], values[i])) return false;
        note(SWEEP[i], values[i]);
    }
    sendVars(frame::TAG_SWEEP, SWEEP, values, sizeof SWEEP);
    return true;
}

bool Box::sample() {
    sampleFlags_ = 0;
    uint16_t rev, inj;
    uint8_t tps, extra;
    uint8_t h;
    // The first reply of the sample fixes its time.
    if (!readVar(var::REV_MSB, h)) return false;
    uint64_t stamp = lastReplyUs_;
    uint8_t l, h2;
    if (!readVar(var::REV_LSB, l) || !readVar(var::REV_MSB, h2)) return false;
    if (h != h2) {
        if (!readVar(var::REV_LSB, l)) return false;
        sampleFlags_ |= sample_flag::REV_REREAD;
        if (rereads_ < 255) rereads_++;
    }
    rev = uint16_t(uint16_t(h2) << 8 | l);
    if (!readVar(var::TPS, tps)) return false;
    if (!readWordStable(var::INJ_MSB, var::INJ_LSB, inj, sample_flag::INJ_REREAD)) return false;
    uint8_t code = ROTATION[slot_];
    slot_ = uint8_t((slot_ + 1) % sizeof ROTATION);
    if (!readVar(code, extra)) return false;

    snap_.polling = true;
    snap_.seq = seq_++;
    snap_.stampUs = stamp;
    snap_.revWord = rev;
    snap_.injWord = inj;
    snap_.tps = tps;
    note(code, extra);
    snap_.analogValid = 0;
    if (analog_) {
        // Whatever the ADC last converted, sent ahead of the sample it belongs to so the phone
        // can put the two together when the sample arrives.
        snap_.analogValid = uint8_t(analog_->read(snap_.mv) & 3);
        for (uint8_t ch = 0; ch < 2; ch++)
            snap_.lambda1000[ch] = (snap_.analogValid >> ch) & 1 ? cal_[ch].lambda1000(snap_.mv[ch]) : 0;
        uint8_t a[8];
        a[0] = frame::WIDEBAND;
        le16(a + 1, snap_.seq);
        le16(a + 3, uint16_t(snap_.mv[0]));
        le16(a + 5, uint16_t(snap_.mv[1]));
        a[7] = snap_.analogValid;
        link_.send(a, sizeof a);
    }

    uint8_t f[15];
    f[0] = frame::SAMPLE;
    le16(f + 1, snap_.seq);
    le32(f + 3, uint32_t(stamp));
    le16(f + 7, rev);
    le16(f + 9, inj);
    f[11] = tps;
    f[12] = code;
    f[13] = extra;
    f[14] = sampleFlags_;
    link_.send(f, sizeof f);
    samples_++;
    link_.latest(snap_);
    return true;
}

void Box::note(uint8_t code, uint8_t value) {
    switch (code) {
        case var::ADVANCE: snap_.advance = value; break;
        case var::WATER_TEMP: snap_.water = value; break;
        case var::AIR_TEMP: snap_.air = value; break;
        case var::BARO: snap_.baro = value; break;
        case var::BATTERY: snap_.battery = value; break;
        case var::TPS_TRIM: snap_.tpsTrim = value; break;
        case var::FGSTAT: snap_.fgstat = value; break;
        default: break;
    }
}

void Box::serviceCommand() {
    uint8_t cmd[frame::MAX_LEN];
    uint8_t len = link_.poll(cmd, sizeof cmd);
    if (len == 0) return;
    switch (cmd[0]) {
        case frame::HELLO:
            sendStatus();
            sendCal();
            break;
        case frame::SET_CAL:
            setCal(cmd, len);
            break;
        case frame::READ_VARS:
            readVars(cmd, len);
            break;
        case frame::RUN_TEST:
            if (len != 2) sendNak(cmd[0], 0, NakReason::Malformed);
            else if (!LineGuard::isTest(cmd[1])) sendNak(cmd[0], cmd[1], NakReason::NotAllowed);
            else if (!link_.setUp()) sendNak(cmd[0], cmd[1], NakReason::NotSetUp);
            else runTest(cmd[1]);
            break;
        case frame::CANCEL_TEST:
            break;                      // nothing is running
        default:
            sendNak(cmd[0], 0, NakReason::Malformed);
    }
}

/** Commands that arrive while there is no ECU to pass them to. */
void Box::serviceIdle() {
    uint8_t cmd[frame::MAX_LEN];
    uint8_t len = link_.poll(cmd, sizeof cmd);
    if (len == 0) return;
    switch (cmd[0]) {
        case frame::HELLO: sendStatus(); sendCal(); break;
        case frame::SET_CAL: setCal(cmd, len); break;
        case frame::READ_VARS: sendNak(cmd[0], len > 1 ? cmd[1] : 0, NakReason::NoEcu); break;
        case frame::RUN_TEST:
            sendNak(cmd[0], len > 1 ? cmd[1] : 0,
                    len == 2 && !LineGuard::isTest(cmd[1]) ? NakReason::NotAllowed : !link_.setUp() ? NakReason::NotSetUp : NakReason::NoEcu);
            break;
        case frame::CANCEL_TEST: break;
        default: sendNak(cmd[0], 0, NakReason::Malformed);
    }
}

void Box::readVars(const uint8_t* cmd, uint8_t len) {
    // type, tag, then 1 to 16 request codes
    if (len < 3 || len - 2 > frame::VARS_PER_REQUEST) {
        sendNak(cmd[0], len > 1 ? cmd[1] : 0, NakReason::Malformed);
        return;
    }
    uint8_t n = uint8_t(len - 2);
    for (uint8_t i = 0; i < n; i++) {
        if (cmd[2 + i] < var::FIRST || cmd[2 + i] > var::LAST) {
            sendNak(cmd[0], cmd[1], NakReason::NotAllowed);
            return;
        }
    }
    uint8_t values[frame::VARS_PER_REQUEST];
    for (uint8_t i = 0; i < n; i++) {
        if (!readVar(cmd[2 + i], values[i])) {
            sendNak(cmd[0], cmd[1], NakReason::NoEcu);
            lost();
            return;
        }
    }
    sendVars(cmd[1], cmd + 2, values, n);
}

/**
 * One actuator test, as the app runs it. The ECU refuses test mode while the engine is turning,
 * shuts its outputs down for the duration, and warm-resets when test mode is left.
 */
void Box::runTest(uint8_t code) {
    uint32_t timeoutMs = 0;
    for (const TestDef& t : TESTS) if (t.code == code) timeoutMs = t.timeoutMs;
    if (timeoutMs == 0) {               // not in the list: cannot happen past serviceCommand, and still checked
        sendNak(frame::RUN_TEST, code, NakReason::NotAllowed);
        return;
    }

    // Ask the ECU itself whether the engine is turning, now, and do not even try if it is.
    uint8_t fg;
    if (!readVar(var::FGSTAT, fg)) {
        sendNak(frame::RUN_TEST, code, NakReason::NoEcu);
        lost();
        return;
    }
    if (fg & FGSTAT_ENGINE_TURNING) {
        sendTest(code, TestPhase::EngineTurning, -1);
        return;
    }

    setState(State::Test);
    port_.purge();
    int a = sendForReply(TEST_ENTER, 600);
    if (a != TEST_ENTER) {
        sendTest(code, TestPhase::Refused, a);
        setState(State::Polling);
        return;
    }
    mode_ = LineGuard::Mode::TestArmed;
    int c = sendForReply(code, 600);
    TestPhase outcome = TestPhase::TimedOut;
    int last = c;
    if (c != code) {
        outcome = TestPhase::NotAcked;
    } else {
        mode_ = LineGuard::Mode::TestRunning;
        sendTest(code, TestPhase::Running, c);
        bool cancelSent = false;
        uint64_t deadline = port_.micros() + uint64_t(timeoutMs) * 1000;
        while (port_.micros() < deadline) {
            uint8_t cmd[frame::MAX_LEN];
            uint8_t len = link_.poll(cmd, sizeof cmd);
            if (len != 0) {
                if (cmd[0] == frame::CANCEL_TEST) {
                    if (!cancelSent) { putWithEcho(TEST_LEAVE); cancelSent = true; }
                } else if (cmd[0] == frame::HELLO) {
                    sendStatus();
                } else {
                    sendNak(cmd[0], len > 1 ? cmd[1] : 0, NakReason::Busy);
                }
            }
            heartbeat();
            int r = port_.read(150000);
            if (r < 0) continue;
            last = r;
            if (cancelSent) { outcome = TestPhase::Cancelled; break; }
            if (r == TEST_PASSED) { outcome = TestPhase::Passed; break; }
            if (r == TEST_FAILED) { outcome = TestPhase::Failed; break; }
        }
    }
    // leave test mode; the ECU warm-resets here
    mode_ = LineGuard::Mode::TestArmed;
    sendForReply(TEST_LEAVE, 600);
    mode_ = LineGuard::Mode::Diag;
    port_.sleepMs(900);
    port_.purge();
    sendTest(code, outcome, last);

    // The ECU has restarted. Find it again the same way as after any other loss.
    connected_ = false;
    if (probeDiag()) {
        connected_ = true;
        slot_ = 0;
        setState(State::Polling);
        if (!sweep()) lost();
    } else {
        setState(State::Lost);
    }
}

// ----------------------------------------------------------------- frames

void Box::setState(State s) {
    if (s == state_) return;
    state_ = s;
    sendStatus();
    if (s != State::Polling && snap_.polling) {
        snap_.polling = false;
        link_.latest(snap_);
    }
}

void Box::sendStatus() {
    uint8_t f[15];
    f[0] = frame::STATUS;
    f[1] = uint8_t(state_);
    f[2] = uint8_t((wakeSeen_ ? status_flag::WAKE_SEEN : 0) | (wakeChecksumBad_ ? status_flag::WAKE_CHECKSUM_BAD : 0) |
                   (hearsItself_ ? status_flag::HEARS_ITSELF : 0) | (boot_ == BootKind::Warm ? status_flag::WARM_BOOT : 0) |
                   (link_.setUp() ? 0 : status_flag::NOT_SET_UP));
    f[3] = frame::PROTOCOL_VERSION;
    f[4] = fwMajor_;
    f[5] = fwMinor_;
    for (uint8_t i = 0; i < 6; i++) f[6 + i] = wake_[i];
    f[12] = connects_;
    le16(f + 13, uint16_t(port_.micros() / 1000000));
    link_.send(f, sizeof f);
    lastStatusUs_ = port_.micros();
}

void Box::heartbeat() {
    if (port_.micros() - lastStatusUs_ >= HEARTBEAT_US) sendStatus();
}

void Box::sendVars(uint8_t tag, const uint8_t* codes, const uint8_t* values, uint8_t n) {
    uint8_t done = 0;
    while (done < n) {
        uint8_t k = uint8_t(n - done);
        if (k > frame::VARS_PER_FRAME) k = frame::VARS_PER_FRAME;
        uint8_t f[3 + 2 * frame::VARS_PER_FRAME];
        f[0] = frame::VARS;
        f[1] = tag;
        f[2] = uint8_t(k | (done + k < n ? frame::VARS_MORE : 0));
        for (uint8_t i = 0; i < k; i++) {
            f[3 + 2 * i] = codes[done + i];
            f[4 + 2 * i] = values[done + i];
        }
        link_.send(f, uint8_t(3 + 2 * k));
        done = uint8_t(done + k);
    }
}

void Box::sendTest(uint8_t code, TestPhase phase, int reply) {
    uint8_t f[5] = {frame::TEST, code, uint8_t(phase), uint8_t(reply < 0 ? 0 : reply), uint8_t(reply < 0 ? 0 : 1)};
    link_.send(f, sizeof f);
}

void Box::sendNak(uint8_t cmd, uint8_t arg, NakReason why) {
    uint8_t f[4] = {frame::NAK, cmd, arg, uint8_t(why)};
    link_.send(f, sizeof f);
}

void Box::sendCal() {
    uint8_t f[17];
    f[0] = frame::CAL;
    for (uint8_t ch = 0; ch < 2; ch++) {
        uint8_t* p = f + 1 + 8 * ch;
        le16(p, cal_[ch].mv1); le16(p + 2, cal_[ch].lambda1); le16(p + 4, cal_[ch].mv2); le16(p + 6, cal_[ch].lambda2);
    }
    link_.send(f, sizeof f);
}

/** type, channel, then millivolts and lambda x 1000 for each of two points. All zero clears it. */
void Box::setCal(const uint8_t* cmd, uint8_t len) {
    if (len != 10 || cmd[1] > 1) {
        sendNak(cmd[0], len > 1 ? cmd[1] : 0, NakReason::Malformed);
        return;
    }
    if (!link_.setUp()) {
        sendNak(cmd[0], cmd[1], NakReason::NotSetUp);
        return;
    }
    Cal& c = cal_[cmd[1]];
    c.mv1 = uint16_t(cmd[2] | cmd[3] << 8); c.lambda1 = uint16_t(cmd[4] | cmd[5] << 8);
    c.mv2 = uint16_t(cmd[6] | cmd[7] << 8); c.lambda2 = uint16_t(cmd[8] | cmd[9] << 8);
    if (store_) store_->save(cal_);
    sendCal();
}

void Box::sendStats() {
    uint8_t f[12];
    f[0] = frame::STATS;
    le16(f + 1, timed_);
    le16(f + 3, uint16_t(timed_ ? periodSumUs_ / timed_ : 0));
    le16(f + 5, uint16_t(periodMaxUs_ > 0xFFFF ? 0xFFFF : periodMaxUs_));
    f[7] = timeouts_;
    f[8] = rereads_;
    f[9] = link_.dropped();
    le16(f + 10, samples_);
    link_.send(f, sizeof f);
    timed_ = 0; samples_ = 0; periodSumUs_ = 0; periodMaxUs_ = 0; timeouts_ = 0; rereads_ = 0;
}

}  // namespace m16
