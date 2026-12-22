// Firmware updates over the box's own wifi: what is accepted, and taking it in. No ESP32 in here,
// so the desk tests can send it good, broken and foreign files. main.cpp supplies the connection
// and the flash.
//
// A build carries a marker, "16M-BOX-FIRMWARE:0.4;". A file without one is some other program and
// is refused. The new image goes into the spare slot and the running one is not touched, so a
// broken upload costs nothing.
#pragma once
#include <stddef.h>
#include <stdint.h>
#include <stdlib.h>
#include <string.h>
#include <strings.h>

#include "m16_proto.h"
#include "m16_scale.h"

namespace m16 {
namespace update {

constexpr const char* MARKER = "16M-BOX-FIRMWARE:";
constexpr uint32_t MIN_SIZE = 100000;          // far below any real build

/** Why the box will not update just now, or nullptr if it will. */
inline const char* refusal(bool configured, bool testRunning, const Snapshot& s) {
    if (!configured) return "Set the box up first.";
    if (testRunning) return "A test is running. Wait for it to finish.";
    if (s.polling && (s.fgstat & FGSTAT_ENGINE_TURNING)) return "The engine is running. Stop it first.";
    return nullptr;
}

/** Looks for the marker in a file that arrives in pieces, wherever the pieces happen to be cut. */
class Finder {
public:
    void feed(const uint8_t* p, size_t n) { for (size_t i = 0; i < n && !found_; i++) byte(char(p[i])); }
    bool found() const { return found_; }
    const char* version() const { return version_; }   // only once found()

private:
    void byte(char c) {
        size_t len = strlen(MARKER);
        if (at_ < len) {
            // '1' occurs only at the start of the marker, so this restart misses nothing
            at_ = c == MARKER[at_] ? at_ + 1 : c == MARKER[0] ? 1 : 0;
            n_ = 0; dots_ = 0;
            return;
        }
        if (c == ';' && dots_ == 1 && n_ >= 3 && version_[n_ - 1] != '.') { version_[n_] = 0; found_ = true; return; }
        bool ok = n_ < sizeof version_ - 1 && ((c >= '0' && c <= '9') || (c == '.' && n_ > 0 && dots_ == 0));
        if (!ok) { at_ = c == MARKER[0] ? 1 : 0; return; }
        if (c == '.') dots_++;
        version_[n_++] = c;
    }
    size_t at_ = 0, n_ = 0;
    int dots_ = 0;
    char version_[8] = {};
    bool found_ = false;
};

/** The request's headers that matter here. */
struct Head {
    uint32_t length = 0;
    bool asked = false;        // X-16M-Update: 1. Another web page cannot send this without permission the box never gives.
    bool expects = false;      // curl waits for a "100 Continue" before a body this size
    void line(const char* s) {
        if (const char* v = value(s, "content-length:")) {
            char* end;
            unsigned long n = strtoul(v, &end, 10);
            length = *v >= '0' && *v <= '9' && *end == 0 && n < 0x7FFFFFFFul ? uint32_t(n) : 0;
        } else if (const char* v = value(s, "x-16m-update:")) asked = strcmp(v, "1") == 0;
        else if (const char* v = value(s, "expect:")) expects = strncasecmp(v, "100-", 4) == 0;
    }
private:
    static const char* value(const char* s, const char* name) {
        size_t n = strlen(name);
        if (strncasecmp(s, name, n) != 0) return nullptr;
        s += n;
        while (*s == ' ' || *s == '\t') s++;
        return s;
    }
};

struct Result {
    bool ok;
    const char* why;           // when it is not
    char version[8];
};

/**
 * Takes [length] bytes from [in] into [flash].
 *   in.read(buf, cap)  bytes read; 0 or less when the sender has gone or gone quiet
 *   flash.begin(size), flash.write(buf, n), flash.finish(), flash.abandon()
 * finish() is what makes the new image the one to start, and is reached only when every byte has
 * arrived and the marker was among them.
 */
template <class In, class Flash>
Result receive(In& in, Flash& flash, uint32_t length, uint32_t room, uint8_t* buf, size_t cap) {
    Result r = {false, nullptr, {}};
    if (length < MIN_SIZE) { r.why = "That file is too small to be the box's firmware."; return r; }
    if (length > room) { r.why = "That file is too big for the box."; return r; }
    Finder finder;
    bool begun = false;
    for (uint32_t left = length; left > 0;) {
        int n = in.read(buf, left < cap ? left : cap);
        if (n <= 0) { r.why = "The upload stopped part way. Nothing has changed."; break; }
        if (!begun) {
            if (buf[0] != 0xE9) { r.why = "That is not a firmware file."; break; }
            if (!flash.begin(length)) { r.why = "The box could not open its spare slot."; break; }
            begun = true;
        }
        finder.feed(buf, size_t(n));
        if (!flash.write(buf, size_t(n))) { r.why = "The box could not write its flash."; break; }
        left -= uint32_t(n);
    }
    if (!r.why && !finder.found()) r.why = "That is firmware for something else, not for this box.";
    if (r.why) { if (begun) flash.abandon(); return r; }
    if (!flash.finish()) { r.why = "The file arrived damaged. Nothing has changed."; return r; }
    memcpy(r.version, finder.version(), sizeof r.version);
    r.ok = true;
    return r;
}

}  // namespace update
}  // namespace m16
