// The daughter box's side of the conversation with an IAW 1.6M: catch the key-on announcement,
// handshake, poll in step with the ECU, and pass finished samples to a phone. A port of the
// app's Ecu16M.kt and LivePoller, with the same timings, written against Port and Link so that
// it runs unchanged on the ESP32 and against the simulated ECU on a desk.
#pragma once
#include <stdint.h>
#include "m16_guard.h"
#include "m16_port.h"
#include "m16_proto.h"

namespace m16 {

class Box {
public:
    /** Warm: the box restarted by itself, so the ECU may still be in diagnostic mode. */
    enum class BootKind : uint8_t { PowerOn, Warm };

    /** [analog] and [store] are optional: without them the box is an ECU reader and nothing more. */
    Box(Port& port, Link& link, BootKind boot, uint8_t fwMajor, uint8_t fwMinor,
        Analog* analog = nullptr, Store* store = nullptr);

    /** One unit of work: a connection attempt, or one sample and at most one command. Call for ever. */
    void step();

    State state() const { return state_; }
    bool connected() const { return connected_; }
    /** Bytes the guard refused to send. Anything but zero is a bug in this file. */
    uint32_t refused() const { return refused_; }

private:
    Port& port_;
    Link& link_;
    const BootKind boot_;
    const uint8_t fwMajor_, fwMinor_;
    Analog* const analog_;
    Store* const store_;
    Cal cal_[2];
    Snapshot snap_;

    State state_ = State::Boot;
    LineGuard::Mode mode_ = LineGuard::Mode::Init;
    bool connected_ = false;
    bool firstCycle_ = true;
    bool hearsItself_ = false;
    bool wakeSeen_ = false, wakeChecksumBad_ = false;
    uint8_t wake_[6] = {0, 0, 0, 0, 0, 0};
    uint8_t connects_ = 0;
    uint32_t refused_ = 0;
    uint64_t lastStatusUs_ = 0;

    // polling
    uint16_t seq_ = 0;
    uint8_t slot_ = 0;
    uint8_t sampleFlags_ = 0;
    uint64_t lastReplyUs_ = 0;

    // request timing, reported every so often
    uint16_t timed_ = 0, samples_ = 0;
    uint32_t periodSumUs_ = 0, periodMaxUs_ = 0;
    uint8_t timeouts_ = 0, rereads_ = 0;

    // line
    bool put(uint8_t b);
    bool putWithEcho(uint8_t b);
    bool request(uint8_t code, uint8_t& value);
    bool readVar(uint8_t code, uint8_t& value);
    bool readWordStable(uint8_t msb, uint8_t lsb, uint16_t& word, uint8_t rereadFlag);
    int sendForReply(uint8_t b, uint32_t timeoutMs);
    void sleepUntil(uint64_t us);

    // connecting
    void connectCycle();
    bool listen(uint32_t ms, bool purgeFirst);
    bool handshake();
    bool probeDiag();
    bool believable();
    void entered();
    void lost();
    void idle(uint32_t ms);

    // connected
    bool sample();
    bool sweep();
    void serviceCommand();
    void serviceIdle();
    void readVars(const uint8_t* cmd, uint8_t len);
    void runTest(uint8_t code);

    // frames
    void setState(State s);
    void sendStatus();
    void heartbeat();
    void sendVars(uint8_t tag, const uint8_t* codes, const uint8_t* values, uint8_t n);
    void sendTest(uint8_t code, TestPhase phase, int reply);
    void sendNak(uint8_t cmd, uint8_t arg, NakReason why);
    void sendStats();
    void sendCal();
    void setCal(const uint8_t* cmd, uint8_t len);
    void note(uint8_t code, uint8_t value);
};

}  // namespace m16
