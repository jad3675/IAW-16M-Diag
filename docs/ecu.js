// The 1.6M's program run whole, on a chip image the visitor has opened: reset, then its main loop
// and periodic interrupt, with the sensors supplied by hand. Enough of the 68HC11's peripherals is
// faked for the program to do its own sums, so what comes out is what that chip's code computes.
//
// What is not modelled: time. There is no crank signal and no injection or spark scheduling.
// Engine speed is written straight into the program's memory, and the flags its crank handler
// would set are set for it. So this gives the numbers the ECU would report over the diagnostic
// plug (injector time, advance, trims), not what happens at the injector to the microsecond.
//
// It knows two program builds, both from the 916. Anything else is refused, not guessed at.
// Works in a browser (after hc11.js) and under Node.
(function (root) {
  'use strict';
  const HC11 = typeof module !== 'undefined' && module.exports ? require('./hc11.js') : root.HC11;

  /** Converter inputs, by port E pin. Read from the program: the same in both builds. */
  const PE = { o2: 0, battery: 1, tps: 2, baro: 3, water: 4, screw: 6, air: 7 };
  const TICK_STEPS = 1200;           // steps of main loop between periodic interrupts, roughly 4 ms' worth
  const MMHG_PER_COUNT = 760 / 234;  // the program's stand-in for a failed pressure sensor is 234: one standard atmosphere

  /**
   * The builds this can run. A build is recognised by a checksum over the stretch of program that
   * neither a tuner's table changes nor this project's own patches touch. RAM use is the same in both.
   */
  const BUILDS = [
    { name: '916, 272.01 program', from: 0x8460, to: 0xD630, crc: 0x6FE1A1DA },
    { name: '916, later (061) program', from: 0x8460, to: 0xD6A0, crc: 0x4B9424B4 },
  ];
  const LOOP_TOP = 0x885F;
  const RAM = { revs: 0xFE, base: 0xD8, fuel: 0xDC, hor: 0xCE, ver: 0xD2, hdur: 0xD0, vdur: 0xD4, opening: 0xCC, advance: 0xF8,
    alt: 0xE1, airTrim: 0xE0, waterTrim: 0xDF, o2: 0xDE, startCount: 0x295, fgstat: 0xC6,
    dWater: 0x24B, dAir: 0x24C, dTps: 0x23B, dBatt: 0x262, dBaro: 0x101, screw: 0x264, screwKeyOn: 0x265, screwInUse: 0x29A };
  const TURNING = [0xB4, 0x01];      // set by the crank handler while teeth are arriving
  const PICKUP_OK = [0xB6, 0x10];
  const NEW_REV = [0xB6, 0x08];      // the crank handler's "new engine speed measurement" flag

  let crcTable = null;
  function crc32(bytes, from, to) {
    if (!crcTable) {
      crcTable = new Int32Array(256);
      for (let n = 0; n < 256; n++) { let c = n; for (let k = 0; k < 8; k++) c = c & 1 ? 0xEDB88320 ^ (c >>> 1) : c >>> 1; crcTable[n] = c; }
    }
    let c = -1;
    for (let i = from; i < to; i++) c = crcTable[(c ^ bytes[i]) & 0xFF] ^ (c >>> 8);
    return (c ^ -1) >>> 0;
  }

  // The diagnostic extension changes a few bytes of the 061 build's request handling: the highest
  // request answered (8654), where the table is (8658), and from version 3 the call that hands a
  // request over (8570). Put back as stock for the check, so a patched chip is still recognised;
  // nothing the engine sees depends on them.
  const EXTENSION_BYTES = [[0x8654, 0x30, 0x4F], [0x8658, 0x83, 0xFC], [0x8659, 0xF1, 0x00],
    [0x8570, 0x86, 0xD7], [0x8571, 0x50, 0x60]];

  /** Which build a chip image carries, or null. bytes: 32K or 64K. */
  function identify(bytes) {
    if (!bytes || (bytes.length !== 0x8000 && bytes.length !== 0x10000)) return null;
    const off = bytes.length - 0x10000;         // so that ECU address a is bytes[a + off]
    for (const b of BUILDS) if (crc32(bytes, b.from + off, b.to + off) === b.crc) return b;
    if (EXTENSION_BYTES.slice(0, 3).every(([a, , ext]) => bytes[a + off] === ext)) {
      const stock = Uint8Array.from(bytes);
      for (const [a, was, ext] of EXTENSION_BYTES) if (stock[a + off] === ext) stock[a + off] = was;
      for (const b of BUILDS) if (crc32(stock, b.from + off, b.to + off) === b.crc) return b;
    }
    return null;
  }

  class Ecu extends HC11.CPU {
    constructor(image) {
      super(image);
      this.adc = [0x80, 0x80, 0x80, 0x80, 0x80, 0x80, 0x80, 0x80];   // PE0..PE7 as the converter would read them
      this.clock = 0;
      this.keyOn = true;
      this.mem.fill(0xFF, 0x0E00, 0x1000);                            // blank EEPROM: the program fills in its defaults
      this.rti = 0;
    }
    r8(a) {
      a &= 0xFFFF;
      if (a >= 0x40) return this.mem[a];
      if (a === 0x30) return 0x80 | (this.mem[0x30] & 0x3F);                    // conversion always complete
      if (a >= 0x31 && a <= 0x34) {
        const ctl = this.mem[0x30];
        const ch = (ctl & 0x10) ? (ctl & 0x0C) + (a - 0x31) : (ctl & 0x0F);    // MULT: a group of four, else one channel
        return this.adc[ch & 7];
      }
      if (a === 0x0E) return (this.clock >> 8) & 0xFF;
      if (a === 0x0F) return this.clock & 0xFF;
      if (a === 0x2E) return 0xC0;                                              // serial transmitter idle
      if (a === 0x08) return (this.mem[0x08] & 0xFE) | 0x01;                    // serial receive line idle
      if (a === 0x0A) return this.keyOn ? 0x20 : 0x00;                          // PE5: the ignition-on input
      return this.mem[a];
    }
    w8(a, v) {
      a &= 0xFFFF;
      if (a >= 0x0E00 && a < 0x1000) {
        if (this.mem[0x3B] & 0x02) this.mem[a] = (this.mem[0x3B] & 0x04) ? 0xFF : (v & 0xFF);   // EELAT: program, or erase
        return;
      }
      if ((a >= 0x0800 && a < 0x0E00) || (a >= 0x1000 && a < 0x8000)) return;   // output latches, and nothing
      super.w8(a, v);
    }
    step() { super.step(); this.clock = (this.clock + 3) & 0xFFFF; }

    /** Run from reset to the first arrival at the top of the main loop. */
    boot() {
      this.sp = 0x3FF;
      this.run(this.r16(0xFFFE), LOOP_TOP, 400000);
      this.rti = this.r16(0xFFF0);
      return this;
    }
    interrupt(vector) {
      const save = [this.a, this.b, this.x, this.y, this.sp, this.pc, this.c, this.v, this.z, this.n, this.i];
      this.push16(0x7FF0); this.push16(this.y); this.push16(this.x); this.push8(this.a); this.push8(this.b); this.push8(0xD0);
      this.pc = vector;
      let n = 0;
      while (this.pc !== 0x7FF0) { this.step(); if (++n > 50000) throw new HC11.Halt('interrupt handler did not return'); }
      [this.a, this.b, this.x, this.y, this.sp, this.pc, this.c, this.v, this.z, this.n, this.i] = save;
      return n;
    }
    /** One periodic interrupt, then one pass of the main loop. period: a new speed measurement, if given. */
    frame(period) {
      this.interrupt(this.rti);
      if (period !== undefined && period !== null) { this.w16(RAM.revs, period); this.mem[NEW_REV[0]] |= NEW_REV[1]; }
      let n = 0;
      this.step(); n++;
      while (this.pc !== LOOP_TOP) {
        this.step(); n++;
        // the program sometimes waits in its main loop for the periodic interrupt to finish a job
        // (an EEPROM write, for one), so the interrupt has to keep arriving while the loop runs
        if (n % TICK_STEPS === 0 && !this.i) this.interrupt(this.rti);
        if (n > 600000) throw new HC11.Halt('main loop did not come round');
      }
      return n;
    }
    /** Run frames with the engine turning at rpm (0 = not turning). */
    turn(rpm, frames) {
      for (let k = 0; k < (frames || 1); k++) {
        if (rpm > 0) {
          this.mem[TURNING[0]] |= TURNING[1]; this.mem[PICKUP_OK[0]] |= PICKUP_OK[1];
          this.frame(Math.max(1, Math.min(0xFFFB, Math.floor(15000000 / rpm))));
        } else this.frame();
      }
    }
    /** What the program holds now, in the units the diagnostic plug reports. */
    read() {
      const m = this.mem, w = (a) => (m[a] << 8) | m[a + 1];
      return {
        injMs: w(RAM.hdur) * 0.002, injVertMs: w(RAM.vdur) * 0.002, advance: m[RAM.advance] * 0.5,
        base: w(RAM.base), fuel: w(RAM.fuel), opening: w(RAM.opening),
        altitude: m[RAM.alt], airTrim: m[RAM.airTrim], waterTrim: m[RAM.waterTrim],
        startCount: w(RAM.startCount), fgstat: m[RAM.fgstat],
        waterC: m[RAM.dWater] - 55, airC: m[RAM.dAir] - 55, tpsRaw: m[RAM.dTps], battery: m[RAM.dBatt] / 16, baroRaw: m[RAM.dBaro],
        screw: m[RAM.screw], screwInUse: m[RAM.screwInUse] !== 0,
      };
    }
  }

  function start(image, adc, settle) {
    const c = new Ecu(image);
    if (adc) c.adc = adc.slice();
    c.boot();
    for (let k = 0; k < (settle === undefined ? 20 : settle); k++) c.frame();
    return c;
  }

  /**
   * What each diagnostic value reads for every converter value, found by running the program.
   * The temperature sensors go through the chip's own tables, so this differs between chips.
   * Takes a moment: a few million instructions.
   */
  function calibrate(image) {
    const names = ['water', 'air', 'tps', 'battery', 'baro'];
    const at = { water: RAM.dWater, air: RAM.dAir, tps: RAM.dTps, battery: RAM.dBatt, baro: RAM.dBaro };
    const out = {};
    for (const n of names) out[n] = new Int16Array(256);
    const c = start(image);
    for (let k = 0; k < 256; k++) {
      for (const n of names) c.adc[PE[n]] = k;
      let last = '', same = 0, now = '';
      for (let i = 0; i < 400; i++) {
        c.frame();
        now = names.map((n) => c.mem[at[n]]).join(',');
        same = now === last ? same + 1 : 0;
        if (same >= 24) break;                 // the battery reading is filtered and takes a while to arrive
        last = now;
      }
      for (const n of names) out[n][k] = c.mem[at[n]];
    }
    return out;
  }
  /** The converter value whose reading is nearest to want. */
  function invert(table, want) {
    let best = 0, err = Infinity;
    for (let k = 0; k < 256; k++) { const e = Math.abs(table[k] - want); if (e < err) { err = e; best = k; } }
    return best;
  }

  /**
   * Converter values for a set of readings as the diagnostic plug would report them:
   * { tpsRaw, waterC, airC, baroRaw, battery (volts), screw (optional, converter counts) }.
   */
  function adcFor(cal, s) {
    const a = [0x80, 0x80, 0x80, 0x80, 0x80, 0x80, 0x80, 0x80];
    a[PE.tps] = invert(cal.tps, s.tpsRaw);
    a[PE.water] = invert(cal.water, Math.round(s.waterC) + 55);
    a[PE.air] = invert(cal.air, Math.round(s.airC) + 55);
    a[PE.baro] = invert(cal.baro, Math.round(s.baroRaw));
    a[PE.battery] = invert(cal.battery, Math.round(s.battery * 16));
    if (s.screw !== undefined && s.screw !== null) a[PE.screw] = s.screw & 0xFF;
    return a;
  }

  /**
   * The chip's answer at one steady operating point. s as for adcFor, plus rpm and startCount
   * (revolutions of start enrichment still to run: 0 = long since started, 4000 = just fired).
   * Returns read() plus the parts of the sum: each trim as a multiplier, and what is left over.
   */
  function point(image, cal, s) {
    const c = start(image, adcFor(cal, s));
    const hold = Math.max(0, Math.min(0xFFFF, Math.round(s.startCount || 0)));
    c.turn(s.rpm, 5);
    for (let k = 0; k < 60; k++) { c.w16(RAM.startCount, hold); c.turn(s.rpm, 1); }
    const r = c.read();
    r.altitudeX = r.altitude / 128; r.airX = r.airTrim / 128; r.waterX = r.waterTrim / 128;
    const trimmed = r.base * r.altitudeX * r.airX * r.waterX;
    r.baseMs = r.base * 0.002; r.openingMs = r.opening * 0.002;
    r.restX = trimmed > 0 ? r.fuel / trimmed : 1;          // start enrichment, and anything else the sum applied
    r.turning = (r.fgstat & 0x02) !== 0;
    return r;
  }

  /**
   * Runs a recorded ride through the chip, a row at a time. Returns an object whose row(s, dt)
   * takes the readings in one log row (as for adcFor, plus rpm) and the seconds since the last
   * one, and gives back read(). Start with startCount revolutions of start enrichment still to run.
   */
  function replayer(image, cal, first, startCount) {
    const c = start(image, adcFor(cal, first));
    c.w16(RAM.startCount, Math.max(0, Math.min(0xFFFF, Math.round(startCount || 0))));
    let acc = 0;
    return {
      ecu: c,
      row(s, dt) {
        dt = Math.max(0, Math.min(1, dt || 0));
        c.adc = adcFor(cal, s);
        acc += (s.rpm > 0 ? s.rpm / 60 : 0) * dt;
        const revs = Math.floor(acc); acc -= revs;
        // The real ECU takes a periodic interrupt every 4 ms and a speed measurement every turn of
        // the crank. Running every one of those would take minutes for a long ride, so a row gets
        // at most ten turns; the start enrichment countdown is charged for the turns left out.
        const run = Math.min(revs, 10), plain = Math.max(2, Math.min(6, Math.round(dt / 0.004096) - run));
        if (revs > run) { const left = (c.mem[RAM.startCount] << 8) | c.mem[RAM.startCount + 1]; c.w16(RAM.startCount, Math.max(0, left - (revs - run))); }
        if (s.rpm <= 0) c.mem[TURNING[0]] &= ~TURNING[1];
        const total = run + plain;
        let done = 0;
        for (let k = 0; k < total; k++) {
          const want = Math.floor((k + 1) * run / total);
          if (want > done && s.rpm > 0) { c.turn(s.rpm, 1); done++; } else c.frame();
        }
        return c.read();
      },
    };
  }

  const api = { Ecu, identify, start, calibrate, invert, adcFor, point, replayer, crc32, PE, RAM, BUILDS, MMHG_PER_COUNT };
  if (typeof module !== 'undefined' && module.exports) module.exports = api; else root.Ecu = api;
})(typeof self !== 'undefined' ? self : this);
