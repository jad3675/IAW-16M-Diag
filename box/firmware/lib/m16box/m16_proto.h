// Shared constants for the daughter box: ECU request codes, the bytes the box may put on the
// diagnostic line, and the frames it exchanges with a phone. The link is described in
// box/docs/link.md; the Kotlin side of it is core/src/main/kotlin/m16/core/BoxLink.kt.
#pragma once
#include <stdint.h>

namespace m16 {

// ---- ECU request codes (see core/.../Model.kt, which stays the authority on what they mean)
namespace var {
constexpr uint8_t REV_MSB = 0x01, REV_LSB = 0x02, INJ_MSB = 0x03, INJ_LSB = 0x04;
constexpr uint8_t ADVANCE = 0x05, BARO = 0x06, AIR_TEMP = 0x07, WATER_TEMP = 0x08;
constexpr uint8_t TPS = 0x09, BATTERY = 0x0A, TPS_TRIM = 0x0F, FGSTAT = 0x13;
// 31h..4Fh answer only on a chip carrying the diagnostic extension; a stock chip stays silent,
// and the phone only asks for them after finding the extension's mark.
constexpr uint8_t FIRST = 0x01, LAST = 0x4F;
}  // namespace var

constexpr uint8_t FGSTAT_ENGINE_TURNING = 0x02;

constexpr uint8_t TEST_ENTER = 0xAA;   // also the second handshake byte
constexpr uint8_t TEST_LEAVE = 0xFF;   // cancels a running test, leaves test mode afterwards
constexpr uint8_t TEST_PASSED = 0xFF, TEST_FAILED = 0xEE;

// The actuator tests the Ducati firmware implements, with how long each may take. This table is
// also the allow-list: a test code that is not in it is never sent. 8Eh and 8Fh are refused twice
// over, here by absence and in LineGuard by name.
struct TestDef { uint8_t code; uint32_t timeoutMs; };
constexpr TestDef TESTS[] = {
    {0x80, 40000},  // fuel pump
    {0x81, 20000},  // horizontal injector
    {0x82, 20000},  // coil 1
    {0x83, 20000},  // coil 2
    {0x84, 10000},  // clear stored faults
    {0x86, 10000},  // tachometer
    {0x87, 20000},  // vertical injector
};

// ---- timing
constexpr uint32_t INIT_GAP_MS = 108;          // the ECU accepts about 85..131 ms between handshake bytes
constexpr uint32_t ECU_TICK_US = 4096;         // the ECU sends each reply from its real time interrupt
constexpr uint32_t REPLY_TIMEOUT_US = 100000;
constexpr uint32_t ECHO_TIMEOUT_US = 10000;

// ---- frames, box to phone. Every frame fits the 20 bytes an unnegotiated BLE link carries.
namespace frame {
constexpr uint8_t SAMPLE = 0x01, STATUS = 0x02, VARS = 0x03, TEST = 0x04, STATS = 0x05, NAK = 0x06;
constexpr uint8_t WIDEBAND = 0x07;   // wideband voltages for the SAMPLE with the same sequence number
constexpr uint8_t CAL = 0x08;      // the wideband calibration the box holds
// phone to box
constexpr uint8_t HELLO = 0x10, READ_VARS = 0x11, RUN_TEST = 0x12, CANCEL_TEST = 0x13, SET_CAL = 0x14;
constexpr uint8_t MAX_LEN = 20;
constexpr uint8_t PROTOCOL_VERSION = 1;
constexpr uint8_t VARS_PER_FRAME = 8;
constexpr uint8_t VARS_PER_REQUEST = 16;
constexpr uint8_t VARS_MORE = 0x80;            // set in the count byte when another VARS frame follows
constexpr uint8_t TAG_SWEEP = 0x00;            // the sweep the box sends by itself on connecting
}  // namespace frame

enum class State : uint8_t {
    Boot = 0,
    Listening = 1,      // at 1200 baud, waiting for the ECU's power-on announcement
    Handshake = 2,
    Polling = 3,
    Test = 4,
    Lost = 5,           // the ECU stopped answering; trying to get it back
    LineFault = 6,      // the box cannot hear its own bytes: no 12 V at the line driver, or the line is held
};

namespace status_flag {
constexpr uint8_t WAKE_SEEN = 0x01, WAKE_CHECKSUM_BAD = 0x02, HEARS_ITSELF = 0x04, WARM_BOOT = 0x08;
constexpr uint8_t NOT_SET_UP = 0x10;   // the owner has not chosen the box's code yet: it takes no commands
}

namespace sample_flag {
constexpr uint8_t REV_REREAD = 0x01, INJ_REREAD = 0x02, RETRIED = 0x04;
}

enum class TestPhase : uint8_t {
    Running = 1, Passed = 2, Failed = 3, Cancelled = 4,
    Refused = 5,        // no AAh back from the ECU
    NotAcked = 6,       // test code not echoed
    TimedOut = 7,
    EngineTurning = 8,  // the box did not ask: the ECU ignores test mode while the engine turns
};

enum class NakReason : uint8_t { NotAllowed = 1, Busy = 2, NoEcu = 3, Malformed = 4, NotSetUp = 5 };

}  // namespace m16
