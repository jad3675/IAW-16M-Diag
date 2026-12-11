// The one place that decides whether a byte may go out on the diagnostic line.
#pragma once
#include <stdint.h>
#include "m16_proto.h"

namespace m16 {

class LineGuard {
public:
    enum class Mode : uint8_t {
        Init,          // 1200 baud: the three handshake bytes and nothing else
        Diag,          // 7812 baud: a request code, or AAh to enter test mode
        TestArmed,     // test mode entered: one of the listed tests, or FFh to leave
        TestRunning,   // FFh to cancel
    };

    /** 8Eh and 8Fh reset the ECU on Ducati firmware. Never, in any mode, whatever the tables say. */
    static constexpr bool never(uint8_t b) { return b == 0x8E || b == 0x8F; }

    static constexpr bool isTest(uint8_t b) {
        for (const TestDef& t : TESTS) if (t.code == b) return true;
        return false;
    }

    static constexpr bool allowed(Mode m, uint8_t b) {
        if (never(b)) return false;
        switch (m) {
            case Mode::Init: return b == 0x0F || b == 0xAA || b == 0xCC;
            case Mode::Diag: return (b >= var::FIRST && b <= var::LAST) || b == TEST_ENTER;
            case Mode::TestArmed: return isTest(b) || b == TEST_LEAVE;
            case Mode::TestRunning: return b == TEST_LEAVE;
        }
        return false;
    }
};

// Checked by the compiler on every build, so a careless edit to the tables cannot ship.
static_assert(!LineGuard::allowed(LineGuard::Mode::Init, 0x8E) && !LineGuard::allowed(LineGuard::Mode::Init, 0x8F), "8E/8F");
static_assert(!LineGuard::allowed(LineGuard::Mode::Diag, 0x8E) && !LineGuard::allowed(LineGuard::Mode::Diag, 0x8F), "8E/8F");
static_assert(!LineGuard::allowed(LineGuard::Mode::TestArmed, 0x8E) && !LineGuard::allowed(LineGuard::Mode::TestArmed, 0x8F), "8E/8F");
static_assert(!LineGuard::allowed(LineGuard::Mode::TestRunning, 0x8E) && !LineGuard::allowed(LineGuard::Mode::TestRunning, 0x8F), "8E/8F");
static_assert(!LineGuard::isTest(0x8E) && !LineGuard::isTest(0x8F) && !LineGuard::isTest(0x85), "test list");

}  // namespace m16
