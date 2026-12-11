// What the protocol engine needs from the hardware. The ESP32 build implements these over UART2
// and Bluetooth; the host build implements them over a pipe to the simulated ECU.
#pragma once
#include <stdint.h>
#include "m16_scale.h"

namespace m16 {

enum class Baud : uint8_t { Init1200, Diag7812 };

/** The diagnostic line. Half duplex on one wire, so every byte written is also read back. */
struct Port {
    virtual void setBaud(Baud b) = 0;          // waits for anything still being sent
    virtual void write(uint8_t b) = 0;
    virtual int read(uint32_t timeoutUs) = 0;  // one byte, or -1 when the time runs out
    virtual void purge() = 0;
    virtual uint64_t micros() = 0;
    virtual void sleepMs(uint32_t ms) = 0;
    virtual ~Port() {}
};

/** The way out to a phone. Sending must never hold the ECU loop up: drop the frame if there is no room. */
struct Link {
    virtual void send(const uint8_t* frame, uint8_t len) = 0;
    virtual uint8_t poll(uint8_t* frame, uint8_t cap) = 0;   // a waiting command, or 0
    virtual uint8_t dropped() { return 0; }                  // frames dropped since the last call
    /**
     * False until the owner has chosen the box's code. Until then the box reads and shows, and
     * refuses anything that changes the ECU or itself: tests, fault clearing, calibration.
     */
    virtual bool setUp() { return true; }
    /** The latest readings in one piece, for outputs that want values and not frames (wifi page, AiM). */
    virtual void latest(const Snapshot&) {}
    virtual ~Link() {}
};

/**
 * Wideband controllers' analogue outputs, logged beside the ECU's values and never sent to it.
 * Must return at once with the most recent conversion: the ECU loop cannot wait for an ADC.
 */
struct Analog {
    /** Millivolts at each controller's output. Returns a bit per channel that has a fresh reading. */
    virtual uint8_t read(int16_t mv[2]) = 0;
    virtual ~Analog() {}
};

/** Somewhere to keep the wideband calibration across power cycles. */
struct Store {
    virtual bool load(Cal cal[2]) = 0;
    virtual void save(const Cal cal[2]) = 0;
    virtual ~Store() {}
};

}  // namespace m16
