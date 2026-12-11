// First-run setup: the owner picks the box's six-digit code, and a name if they like, from the
// box's own web page. Until that has been done the box shows readings and takes no commands.
// Plain functions, so the desk tests can check what the page is allowed to send.
#pragma once
#include <stddef.h>
#include <stdint.h>
#include <string.h>

namespace m16 {
namespace setup {

constexpr const char* DEFAULT_WIFI_PASSWORD = "16m-setup";   // only ever guards a box that takes no commands
constexpr size_t NAME_LIMIT = 20;

/** Six digits, not all the same and not a run: the code is also the Bluetooth passkey. */
inline bool validCode(const char* s) {
    if (strlen(s) != 6) return false;
    bool same = true, up = true, down = true;
    for (int i = 0; i < 6; i++) {
        if (s[i] < '0' || s[i] > '9') return false;
        if (i > 0) {
            if (s[i] != s[0]) same = false;
            if (s[i] != s[i - 1] + 1) up = false;
            if (s[i] != s[i - 1] - 1) down = false;
        }
    }
    return !same && !up && !down;
}

/** Empty for the default, or up to twenty letters, digits, spaces, dashes and underscores. */
inline bool validName(const char* s) {
    size_t n = strlen(s);
    if (n > NAME_LIMIT) return false;
    if (n > 0 && (s[0] == ' ' || s[n - 1] == ' ')) return false;
    for (size_t i = 0; i < n; i++) {
        char c = s[i];
        bool ok = (c >= 'a' && c <= 'z') || (c >= 'A' && c <= 'Z') || (c >= '0' && c <= '9') || c == ' ' || c == '-' || c == '_';
        if (!ok) return false;
    }
    return true;
}

inline int hexDigit(char c) {
    return c >= '0' && c <= '9' ? c - '0' : c >= 'a' && c <= 'f' ? c - 'a' + 10 : c >= 'A' && c <= 'F' ? c - 'A' + 10 : -1;
}

/** One field out of "a=1&b=two%20words": 1 if found, 0 if it is not there, -1 if it is malformed or too long for [out]. */
inline int field(const char* query, const char* key, char* out, size_t cap) {
    size_t klen = strlen(key);
    for (const char* p = query; *p;) {
        const char* end = strchr(p, '&');
        size_t len = end ? size_t(end - p) : strlen(p);
        if (len > klen && strncmp(p, key, klen) == 0 && p[klen] == '=') {
            size_t n = 0;
            for (size_t i = klen + 1; i < len; i++) {
                char c = p[i];
                if (c == '+') c = ' ';
                else if (c == '%') {
                    if (i + 2 >= len) return -1;
                    int hi = hexDigit(p[i + 1]), lo = hexDigit(p[i + 2]);
                    if (hi < 0 || lo < 0) return -1;
                    c = char(hi * 16 + lo);
                    i += 2;
                }
                if (n + 1 >= cap) return -1;
                out[n++] = c;
            }
            out[n] = 0;
            return 1;
        }
        if (!end) break;
        p = end + 1;
    }
    return 0;
}

/**
 * What the setup page sends: "code=123456&name=My%20916". Fills both and returns true only if
 * both are acceptable. A missing name is an empty one.
 */
inline bool parse(const char* query, char code[7], char name[NAME_LIMIT + 1]) {
    if (field(query, "code", code, 7) != 1) return false;
    int named = field(query, "name", name, NAME_LIMIT + 1);
    if (named < 0) return false;
    if (named == 0) name[0] = 0;
    return validCode(code) && validName(name);
}

}  // namespace setup
}  // namespace m16
