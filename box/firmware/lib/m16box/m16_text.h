// One sample as a line of text, for the wifi page. The columns are the ones of the app's CSV log
// that the box can fill in by itself, in the same units, so a log saved from the page opens in
// the log viewer.
#pragma once
#include <stdint.h>
#include <stdio.h>
#include "m16_scale.h"

namespace m16 {
namespace text {

constexpr const char* COLUMNS =
    "time_s,rpm,tps_raw,tps_deg,inj_ms,advance_deg,water_c,air_c,baro_mmhg,battery_v,fgstat_hex,lambda_1,lambda_2,wb1_v,wb2_v";

/** Writes the line without a line ending and returns its length, or 0 if it does not fit. */
inline size_t line(const Snapshot& s, char* out, size_t cap) {
    uint32_t ms = uint32_t(s.stampUs / 1000);
    uint32_t injUs = scale::injectorUs(s.injWord);
    uint16_t deg = scale::throttleTenthsDeg(s.tps), adv = scale::advanceTenths(s.advance);
    uint16_t batt = uint16_t(scale::batteryMv(s.battery) / 10);
    int n = snprintf(out, cap, "%u.%03u,%u,%u,%u.%u,%u.%03u,%u.%u,%d,%d,%u,%u.%02u,%02X,",
                     unsigned(ms / 1000), unsigned(ms % 1000), unsigned(scale::rpm(s.revWord)), unsigned(s.tps),
                     unsigned(deg / 10), unsigned(deg % 10), unsigned(injUs / 1000), unsigned(injUs % 1000),
                     unsigned(adv / 10), unsigned(adv % 10), int(scale::tempC(s.water)), int(scale::tempC(s.air)),
                     unsigned(scale::baroMmHg(s.baro)), unsigned(batt / 100), unsigned(batt % 100), unsigned(s.fgstat));
    if (n < 0 || size_t(n) >= cap) return 0;
    size_t len = size_t(n);
    // lambda 1, lambda 2, volts 1, volts 2: empty where there is no reading
    for (int field = 0; field < 4; field++) {
        int ch = field % 2;
        bool have = (s.analogValid >> ch) & 1;
        int m = 0;
        if (field < 2) {
            if (have && s.lambda1000[ch]) m = snprintf(out + len, cap - len, "%u.%03u", unsigned(s.lambda1000[ch] / 1000), unsigned(s.lambda1000[ch] % 1000));
        } else if (have) {
            int mv = s.mv[ch];
            m = snprintf(out + len, cap - len, "%s%d.%03d", mv < 0 ? "-" : "", (mv < 0 ? -mv : mv) / 1000, (mv < 0 ? -mv : mv) % 1000);
        }
        if (m < 0 || len + size_t(m) + 2 > cap) return 0;
        len += size_t(m);
        if (field < 3) out[len++] = ',';
    }
    out[len] = 0;
    return len;
}

}  // namespace text
}  // namespace m16
