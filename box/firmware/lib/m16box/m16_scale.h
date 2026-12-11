// What the ECU's bytes mean, for the outputs the box works out by itself (the wifi page and the
// AiM stream). The app does its own scaling from the raw bytes; core/.../Model.kt is the
// authority and BoxFirmwareTest checks this file against it, value by value.
#pragma once
#include <stdint.h>

namespace m16 {

/** Two points on a wideband controller's straight line: millivolts out, lambda times 1000. */
struct Cal {
    static constexpr int32_t SPAN_SLACK_MV = 25;
    uint16_t mv1 = 0, lambda1 = 0, mv2 = 0, lambda2 = 0;
    bool set() const { return mv1 != mv2 && (lambda1 != 0 || lambda2 != 0); }
    /**
     * Lambda times 1000, or 0 when there is no calibration or the voltage is outside the span the
     * two points cover. Controllers park their output outside it to say "not ready".
     */
    uint16_t lambda1000(int16_t mv) const {
        if (!set()) return 0;
        int32_t lo = mv1 < mv2 ? mv1 : mv2, hi = mv1 < mv2 ? mv2 : mv1;
        if (mv < lo - SPAN_SLACK_MV || mv > hi + SPAN_SLACK_MV) return 0;
        int32_t l = int32_t(lambda1) + (int32_t(mv) - int32_t(mv1)) * (int32_t(lambda2) - int32_t(lambda1)) / (int32_t(mv2) - int32_t(mv1));
        return l <= 0 || l > 65535 ? 0 : uint16_t(l);
    }
};

namespace scale {
/** Engine speed word: microseconds per quarter revolution. */
constexpr uint16_t rpm(uint16_t word) { return word == 0 || word == 0xFFFF ? 0 : uint16_t(15000000u / word > 65535u ? 65535u : 15000000u / word); }
constexpr uint32_t injectorUs(uint16_t word) { return uint32_t(word) * 2; }
constexpr uint16_t advanceTenths(uint8_t raw) { return uint16_t(raw * 5); }                    // 0.5 degree a count
constexpr int16_t tempC(uint8_t raw) { return int16_t(int16_t(raw) - 55); }
constexpr uint16_t batteryMv(uint8_t raw) { return uint16_t(uint32_t(raw) * 125 / 2); }         // 62.5 mV a count
constexpr uint16_t baroMmHg(uint8_t raw) { return uint16_t((uint32_t(raw) * 760 + 117) / 234); } // 234 counts = 760 mmHg

/**
 * Throttle opening in the firmware's unit of 1/409.6 degree: nothing below the idle stop, then
 * two straight sections. The 1.6M's stock sensor characteristic, as MapTables.defaultLookup.
 */
constexpr uint16_t throttleWords(uint8_t raw) {
    return raw <= 8 ? 0 : raw <= 171 ? uint16_t((uint32_t(raw - 8) * 7536 + 50) / 100) : uint16_t(12575 + (raw - 172) * 288);
}
constexpr uint16_t throttleTenthsDeg(uint8_t raw) { return uint16_t((uint32_t(throttleWords(raw)) * 1000 + 20480) / 40960); }
}  // namespace scale

/** The latest of everything, raw. */
struct Snapshot {
    bool polling = false;       // false: no ECU, and the ECU values below are stale
    uint16_t seq = 0;
    uint64_t stampUs = 0;       // box clock at the first reply of the sample
    uint16_t revWord = 0, injWord = 0;
    uint8_t tps = 0, advance = 0, water = 0, air = 0, baro = 0, battery = 0, tpsTrim = 0, fgstat = 0;
    uint8_t analogValid = 0;    // bit 0, bit 1: that wideband channel has a fresh reading
    int16_t mv[2] = {0, 0};
    uint16_t lambda1000[2] = {0, 0};
};

}  // namespace m16
