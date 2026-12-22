// The bench test's own exercise of the diagnostic line, for a board on a desk with no ECU: send
// bytes and check that the line carried them back. Plain C++, so the desk tests can run it
// against good, dead and noisy lines. The commands that ask for it are in main.cpp, and the
// Windows tool that sends those is in box/tool.
#pragma once
#include <stdint.h>
#include "m16_guard.h"
#include "m16_port.h"

namespace m16 {
namespace bench {

struct Echo {
    uint16_t sent = 0, back = 0, wrong = 0;    // back: returned as sent. wrong: something else returned
    bool good() const { return sent > 0 && back == sent && wrong == 0; }
};

/** Only bytes the line guard would let through anyway: if an ECU is there after all, it is asked for readings and no more. */
inline Echo echo(Port& port, Baud baud) {
    static constexpr uint8_t INIT[3] = {0x0F, 0xAA, 0xCC};
    const LineGuard::Mode mode = baud == Baud::Init1200 ? LineGuard::Mode::Init : LineGuard::Mode::Diag;
    const uint16_t count = baud == Baud::Init1200 ? 12 : 192;
    Echo e;
    port.setBaud(baud);
    port.sleepMs(20);
    port.purge();
    for (uint16_t i = 0; i < count; i++) {
        uint8_t b = baud == Baud::Init1200 ? INIT[i % 3] : uint8_t(var::FIRST + i % (var::LAST - var::FIRST + 1));
        if (!LineGuard::allowed(mode, b)) continue;
        port.write(b);
        e.sent++;
        int r = port.read(40000);
        if (r == b) e.back++;
        else if (r >= 0) e.wrong++;
        else if (e.back == 0 && e.sent >= 8) break;      // a dead line: no need to wait for all of them
    }
    port.purge();
    return e;
}

}  // namespace bench
}  // namespace m16
