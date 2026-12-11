// AiM's published serial stream for ECUs, "AIM / PROT_UART": RS-232, 19200 8N1, five-byte packets
// of channel number, A3h, value high, value low, and the sum of those four. Packets go out on
// 10 ms ticks in a pattern that repeats each second. From "AiM Sequential CAN+UART protocol",
// release 1.00.
#pragma once
#include <stdint.h>
#include "m16_scale.h"

namespace m16 {
namespace aim {

constexpr uint8_t CH_RPM = 1, CH_WATER = 17, CH_BATTERY = 33, CH_THROTTLE = 45, CH_AIR = 97, CH_LAMBDA = 105;

inline void packet(uint8_t channel, uint16_t value, uint8_t out[5]) {
    out[0] = channel;
    out[1] = 0xA3;
    out[2] = uint8_t(value >> 8);
    out[3] = uint8_t(value);
    out[4] = uint8_t(out[0] + out[1] + out[2] + out[3]);
}

/**
 * The packet for one 10 ms tick (0 to 99 through each second), or false for a tick with nothing
 * in it. Rates as AiM lists them: engine speed, throttle and lambda at 10 Hz, battery at 5,
 * temperatures at 2. Nothing is sent while there is no ECU, so the logger shows the channels as
 * lost and not as frozen. Lambda is channel 1 of the wideband and is left out until it is calibrated.
 */
inline bool tick(uint8_t t, const Snapshot& s, uint8_t out[5]) {
    if (!s.polling) return false;
    switch (t % 10) {
        case 0: packet(CH_RPM, scale::rpm(s.revWord), out); return true;
        case 1: packet(CH_THROTTLE, scale::throttleTenthsDeg(s.tps), out); return true;          // 0.1 degree
        case 2:
            if (!(s.analogValid & 1) || s.lambda1000[0] == 0) return false;
            packet(CH_LAMBDA, s.lambda1000[0], out);                                            // lambda / 1000
            return true;
        case 3:
            if (t % 20 != 3) return false;
            packet(CH_BATTERY, uint16_t(scale::batteryMv(s.battery) / 10), out);                  // 0.01 V
            return true;
        case 4:
            if (t % 50 != 4) return false;
            packet(CH_WATER, uint16_t((scale::tempC(s.water) + 100) * 10), out);                  // 0.1 C, offset 100
            return true;
        case 5:
            if (t % 50 != 5) return false;
            packet(CH_AIR, uint16_t((scale::tempC(s.air) + 100) * 10), out);
            return true;
        default: return false;
    }
}

}  // namespace aim
}  // namespace m16
