// Reading the fuel and spark tables out of a 1.6M chip image, and setting a log against them.
// The same rules as the phone app's ChipImage. No drawing and no page access in here.
(function (root) {
  'use strict';

  const N = 16;
  const WORDS_PER_DEGREE = 409.6;
  // Where the stock firmware keeps things. Other builds sit a few bytes either side.
  const TPS_AXIS = 0xF07E, RPM_AXIS = 0xF0BE, FUEL_MAP = 0xF15E, SPARK_MAP = 0xF49D, SHIFT_RANGE = 16;
  const SUM_FROM = 0x8000, SUM_WORD = 0xFFAE;
  const MIN_SAMPLES = 5;       // fewer than this in a cell says nothing about the cell
  const WARM_C = 70;           // below this the ECU is still adding warm-up fuel

  /** Says what is wrong with a file that cannot be a usable chip image, or null. */
  function problem(bytes) {
    if (bytes.length !== 0x8000 && bytes.length !== 0x10000) {
      return 'it is ' + bytes.length + ' bytes; a 1.6M chip image is exactly 32768 or 65536';
    }
    let zeros = 0, ffs = 0;
    for (let i = 0; i < bytes.length; i++) { if (bytes[i] === 0) zeros++; else if (bytes[i] === 0xFF) ffs++; }
    if (zeros === bytes.length || ffs === bytes.length) return 'it is blank: every byte is the same';
    // real firmware is full of zero bytes; none at all means they were turned into something else on the way
    if (zeros === 0) return 'it has no zero bytes at all, which means it was damaged by being saved or copied as text. Get it again as a binary file.';
    return null;
  }

  function defaultLookup() {
    const out = new Int32Array(256);
    for (let raw = 0; raw < 256; raw++) {
      out[raw] = raw <= 8 ? 0 : raw <= 171 ? Math.round((raw - 8) * 75.36) : 12575 + (raw - 172) * 288;
    }
    return out;
  }

  /** 256 words that start at zero, never fall, and end somewhere near full throttle. */
  function findLookup(b) {
    const word = (off) => (b[off] << 8) | b[off + 1];
    for (let off = 0; off <= b.length - 512; off++) {
      if (b[off] !== 0 || b[off + 1] !== 0) continue;
      const end = word(off + 510);
      if (end < 20000 || end > 41000 || word(off + 256) === 0) continue;
      let prev = 0, ok = true;
      for (let i = 1; i < 256; i++) { const w = word(off + 2 * i); if (w < prev) { ok = false; break; } prev = w; }
      if (!ok) continue;
      const out = new Int32Array(256);
      for (let i = 0; i < 256; i++) out[i] = word(off + 2 * i);
      return out;
    }
    return null;
  }

  // A table is only used if it behaves like one, so an unfamiliar firmware gives breakpoints
  // without values, never nonsense.
  /** More throttle means more fuel, at practically every engine speed. */
  function looksLikeFuel(m) {
    let n = 0;
    for (let r = 0; r < N; r++) if (m[(N - 1) * N + r] > m[r]) n++;
    return n >= N - 2;
  }
  /** Nothing beyond 65 degrees, and more advance at the top of the rev range than at the bottom. */
  function looksLikeSpark(m) {
    let low = 0, high = 0;
    for (let k = 0; k < N * N; k++) if (m[k] > 130) return false;
    for (let t = 0; t < N; t++) { low += m[t * N]; high += m[t * N + N - 1]; }
    return high > low;
  }

  /**
   * Breakpoints, throttle lookup and, where they pass a sanity check, the fuel and spark tables.
   * Tables are indexed [throttleCell * 16 + rpmCell], both counting upwards. Null if the file is
   * not a 1.6M image.
   */
  function parse(bytes, name) {
    if (problem(bytes)) return null;
    const base = 0x10000 - bytes.length;               // the chip sits at the top of the address space
    const u8 = (addr) => bytes[addr - base];
    const word = (addr) => (u8(addr) << 8) | u8(addr + 1);
    const falling = (addr) => {
      if (addr < base || addr + 2 * N > 0x10000) return null;
      const v = [];
      for (let i = 0; i < N; i++) v.push(word(addr + 2 * i));
      for (let i = 0; i < N - 1; i++) if (!(v[i] > v[i + 1])) return null;
      return v;
    };
    let shift = null, rpmStored = null, tpsStored = null;
    for (let s = 0; s <= SHIFT_RANGE && shift === null; s++) {
      for (const cand of s ? [s, -s] : [0]) {
        const rpm = falling(RPM_AXIS + cand), tps = falling(TPS_AXIS + cand);
        if (rpm && tps && rpm[N - 1] >= 1200 && rpm[0] <= 80000 && tps[0] <= 37000) { shift = cand; rpmStored = rpm; tpsStored = tps; break; }
      }
    }
    if (shift === null) return null;
    const table = (addr) => {
      if (addr < base || addr + N * N > 0x10000) return null;
      // stored as rows of engine speed and columns of throttle, both highest first
      const m = new Float64Array(N * N);
      for (let i = 0; i < N * N; i++) m[i] = u8(addr + (N - 1 - (i % N)) * N + (N - 1 - Math.floor(i / N)));
      return m;
    };
    const fuel = table(FUEL_MAP + shift), sparkRaw = table(SPARK_MAP + shift);
    const words = tpsStored.slice().reverse();
    let sum = 0;
    for (let a = Math.max(base, SUM_FROM); a < 0x10000; a += 2) sum = (sum + word(a)) & 0xFFFF;
    return {
      name, size: bytes.length, shift,
      rpm: rpmStored.slice().reverse().map((w) => Math.floor(w / 4)),
      words,
      deg: words.map((w) => w / WORDS_PER_DEGREE),
      lookup: findLookup(bytes) || defaultLookup(),
      fuel: fuel && looksLikeFuel(fuel) ? fuel : null,
      spark: sparkRaw && looksLikeSpark(sparkRaw) ? sparkRaw.map((v) => v / 2) : null,
      checksumOk: sum === word(SUM_WORD),
    };
  }

  /** Where v sits along the breakpoints, in cells: 3.5 is halfway between the fourth and fifth. */
  function position(axis, v) {
    if (v <= axis[0]) return 0;
    for (let i = 0; i < axis.length - 1; i++) if (v < axis[i + 1]) return i + (v - axis[i]) / (axis[i + 1] - axis[i]);
    return axis.length - 1;
  }

  /** Table value between breakpoints, weighted over the four around it the way the ECU does it. */
  function bilinear(m, rpmPos, tpsPos) {
    const r0 = Math.max(0, Math.min(N - 2, Math.floor(rpmPos))), t0 = Math.max(0, Math.min(N - 2, Math.floor(tpsPos)));
    const fr = Math.max(0, Math.min(1, rpmPos - r0)), ft = Math.max(0, Math.min(1, tpsPos - t0));
    const low = m[t0 * N + r0] * (1 - fr) + m[t0 * N + r0 + 1] * fr;
    const high = m[(t0 + 1) * N + r0] * (1 - fr) + m[(t0 + 1) * N + r0 + 1] * fr;
    return low * (1 - ft) + high * ft;
  }

  function nearest(axis, v) {
    let best = 0;
    for (let i = 1; i < axis.length; i++) if (Math.abs(axis[i] - v) < Math.abs(axis[best] - v)) best = i;
    return best;
  }

  /**
   * Sets every logged sample against the table value the ECU would have looked up at that moment.
   *
   * Spark: logged advance minus the table, in degrees, averaged per cell. What is left is whatever
   * the ECU added or took away on top of the table.
   *
   * Fuel: the table is in its own units and the log is in milliseconds, with the ECU's corrections
   * and the injector's opening delay on top, so the two cannot be subtracted. Instead a straight
   * line, milliseconds = a x table + b, is fitted through the whole ride (warm running only, when
   * there is enough of it), and each cell shows how far, in percent, it sits from that line.
   * Samples with the injectors shut are left out.
   */
  function compare(log, chip, band) {
    const c = log.cols, n = log.n;
    const inBand = new Uint8Array(n);
    let cold = 0, warmRunning = 0;
    const sparkSum = new Float64Array(N * N), sparkN = new Int32Array(N * N);
    const fuelCell = new Int32Array(n).fill(-1), fuelTable = new Float64Array(n);
    let warm = 0, usable = 0;
    for (let i = 0; i < n; i++) {
      if (!(c.rpm[i] > 0)) continue;
      let words = NaN;
      if (c.tps_raw && c.tps_raw[i] === c.tps_raw[i]) words = chip.lookup[Math.max(0, Math.min(255, Math.round(c.tps_raw[i])))];
      else if (c.tps_deg && c.tps_deg[i] === c.tps_deg[i]) words = c.tps_deg[i] * WORDS_PER_DEGREE;
      if (words !== words) continue;
      const w = c.water_c ? c.water_c[i] : NaN;
      if (w < WARM_C) cold++; else if (w >= WARM_C) warmRunning++;
      inBand[i] = band === 'cold' ? w < WARM_C : band === 'warm' ? w >= WARM_C : 1;
      const rp = position(chip.rpm, c.rpm[i]), tp = position(chip.words, words);
      const cell = nearest(chip.words, words) * N + nearest(chip.rpm, c.rpm[i]);
      if (inBand[i] && chip.spark && c.advance_deg && c.advance_deg[i] === c.advance_deg[i]) {
        sparkSum[cell] += c.advance_deg[i] - bilinear(chip.spark, rp, tp);
        sparkN[cell]++;
      }
      if (chip.fuel && c.inj_ms && c.inj_ms[i] > 0) {
        const t = bilinear(chip.fuel, rp, tp);
        if (t > 0) {
          fuelCell[i] = cell; fuelTable[i] = t; usable++;
          if (c.water_c && c.water_c[i] >= WARM_C) warm++;
        }
      }
    }
    const sparkDiff = new Float64Array(N * N).fill(NaN);
    for (let k = 0; k < N * N; k++) if (sparkN[k] >= MIN_SAMPLES) sparkDiff[k] = sparkSum[k] / sparkN[k];

    const fuelPct = new Float64Array(N * N).fill(NaN);
    let fit = null;
    if (usable >= 50) {
      const warmOnly = warm >= 200;
      let sx = 0, sy = 0, sxx = 0, sxy = 0, m = 0;
      for (let i = 0; i < n; i++) {
        if (fuelCell[i] < 0 || (warmOnly && !(c.water_c[i] >= WARM_C))) continue;
        const x = fuelTable[i], y = c.inj_ms[i];
        sx += x; sy += y; sxx += x * x; sxy += x * y; m++;
      }
      const den = m * sxx - sx * sx;
      const a = den > 0 ? (m * sxy - sx * sy) / den : NaN;
      const b = (sy - a * sx) / m;
      if (a > 0) {
        fit = { msPerCount: a, offsetMs: b, samples: m, warmOnly };
        const sum = new Float64Array(N * N), cnt = new Int32Array(N * N);
        for (let i = 0; i < n; i++) {
          if (fuelCell[i] < 0 || !inBand[i]) continue;
          const want = a * fuelTable[i] + b;
          if (!(want > 0.05)) continue;
          sum[fuelCell[i]] += (100 * (c.inj_ms[i] - want)) / want;
          cnt[fuelCell[i]]++;
        }
        for (let k = 0; k < N * N; k++) if (cnt[k] >= MIN_SAMPLES) fuelPct[k] = sum[k] / cnt[k];
      }
    }
    return { sparkDiff, fuelPct, fit, cold, warm: warmRunning, warmFrom: WARM_C };
  }

  /**
   * What the second chip has that the first does not, cell by cell on the first chip's
   * breakpoints: spark in degrees, fuel in table counts and as a percentage of the first chip's
   * value. Where the two chips have different breakpoints the second is read between its own, the
   * way the ECU would.
   */
  function diff(a, b) {
    const same = (x, y) => x.length === y.length && x.every((v, i) => v === y[i]);
    const sameAxes = same(a.rpm, b.rpm) && same(a.words, b.words);
    const at = (m, k) => (sameAxes ? m[k] : bilinear(m, position(b.rpm, a.rpm[k % N]), position(b.words, a.words[Math.floor(k / N)])));
    const fuelPct = new Float64Array(N * N).fill(NaN), fuelDelta = new Float64Array(N * N).fill(NaN);
    const sparkDiff = new Float64Array(N * N).fill(NaN);
    const fuelB = a.fuel && b.fuel ? new Float64Array(N * N) : null, sparkB = a.spark && b.spark ? new Float64Array(N * N) : null;
    let fuelChanged = 0, sparkChanged = 0;
    for (let k = 0; k < N * N; k++) {
      if (fuelB) {
        fuelB[k] = at(b.fuel, k);
        fuelDelta[k] = fuelB[k] - a.fuel[k];
        if (a.fuel[k] > 0) fuelPct[k] = (100 * fuelDelta[k]) / a.fuel[k];
        if (Math.abs(fuelDelta[k]) >= 0.5) fuelChanged++;
      }
      if (sparkB) {
        sparkB[k] = at(b.spark, k);
        sparkDiff[k] = sparkB[k] - a.spark[k];
        if (Math.abs(sparkDiff[k]) >= 0.25) sparkChanged++;
      }
    }
    return { fuelPct, fuelDelta, sparkDiff, fuelB, sparkB, sameAxes, fuelChanged, sparkChanged };
  }

  const api = { problem, parse, position, bilinear, compare, diff, defaultLookup, WORDS_PER_DEGREE };
  root.M16Chip = api;
  if (typeof module !== 'undefined' && module.exports) module.exports = api;
})(typeof window !== 'undefined' ? window : globalThis);
