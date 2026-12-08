// Reading and summarising a 16M Diag log. No drawing and no page access in here, so it can be
// tested with plain Node as well as loaded by the viewer.
(function (root) {
  'use strict';

  const SIZE = 16;

  // Fuel map breakpoints, the same three grids the phone app carries.
  const GRIDS = {
    '916': {
      rpm: [1000, 1500, 2000, 2500, 3000, 3500, 4000, 4500, 5000, 5500, 6000, 7000, 7800, 8600, 9500, 10500],
      deg: [1.1, 2.0, 2.6, 3.2, 4.5, 6.5, 9.5, 12.5, 17.5, 21.5, 26.5, 29.5, 33.0, 42.4, 57.4, 78.9],
    },
    '748': {
      rpm: [1000, 1500, 2000, 2500, 3000, 3500, 4000, 4500, 5000, 6000, 7000, 8000, 9000, 10000, 11000, 11500],
      deg: [1.2, 2.0, 2.6, 3.2, 4.5, 6.5, 9.5, 12.5, 17.5, 21.5, 26.0, 29.5, 33.0, 42.4, 57.4, 78.9],
    },
    '996': {
      rpm: [1000, 1300, 1700, 2000, 2300, 2700, 3000, 3600, 4200, 5000, 6000, 7000, 8000, 8600, 9400, 10300],
      deg: [1.6, 2.2, 2.6, 3.2, 4.5, 6.5, 9.5, 12.5, 17.5, 21.5, 26.5, 29.5, 33.0, 42.4, 57.4, 81.9],
    },
  };

  /** The ECU's own throttle table: raw 8-bit sensor reading to degrees of opening. */
  function throttleDeg(raw) {
    if (raw <= 8) return 0;
    if (raw <= 171) return Math.round((raw - 8) * 75.36) / 409.6;
    return (12575 + (raw - 172) * 288) / 409.6;
  }

  function nearest(axis, v) {
    let best = 0;
    for (let i = 1; i < axis.length; i++) if (Math.abs(axis[i] - v) < Math.abs(axis[best] - v)) best = i;
    return best;
  }

  /**
   * Turns the CSV text into one typed array per column. Empty fields become NaN. Returns null if
   * the text is not a 16M Diag log (no time or engine speed column).
   */
  function parse(text) {
    const lines = text.split(/\r?\n/).filter((l) => l.length > 0);
    if (lines.length < 2) return null;
    const names = lines[0].split(',').map((s) => s.trim());
    if (!names.includes('time_s') || !names.includes('rpm')) return null;
    const n = lines.length - 1;
    const cols = {};
    for (const name of names) cols[name] = new Float64Array(n).fill(NaN);
    let kept = 0;
    for (let r = 1; r < lines.length; r++) {
      const f = lines[r].split(',');
      const t = parseFloat(f[names.indexOf('time_s')]);
      if (!isFinite(t)) continue;                     // a torn last line from a recording cut short
      for (let c = 0; c < names.length; c++) {
        const name = names[c];
        const raw = f[c];
        if (raw === undefined || raw === '') continue;
        cols[name][kept] = name === 'fgstat_hex' ? parseInt(raw, 16) : parseFloat(raw);
      }
      kept++;
    }
    if (kept === 0) return null;
    for (const name of names) cols[name] = cols[name].subarray(0, kept);
    return { n: kept, names, cols, t: cols.time_s };
  }

  /** Index of the last sample at or before time t. */
  function indexAt(log, t) {
    let lo = 0, hi = log.n - 1;
    while (lo < hi) {
      const mid = (lo + hi + 1) >> 1;
      if (log.t[mid] <= t) lo = mid; else hi = mid - 1;
    }
    return lo;
  }

  function range(a) {
    let min = Infinity, max = -Infinity, sum = 0, count = 0;
    for (let i = 0; i < a.length; i++) {
      const v = a[i];
      if (v !== v) continue;
      if (v < min) min = v;
      if (v > max) max = v;
      sum += v; count++;
    }
    return count ? { min, max, mean: sum / count, count } : { min: NaN, max: NaN, mean: NaN, count: 0 };
  }

  function summary(log) {
    const c = log.cols;
    const duration = log.t[log.n - 1] - log.t[0];
    let running = 0;
    for (let i = 1; i < log.n; i++) {
      const dt = log.t[i] - log.t[i - 1];
      if (c.rpm[i] > 0 && dt > 0 && dt < 1) running += dt;
    }
    let fixes = 0;
    if (c.gps_lat) for (let i = 0; i < log.n; i++) if (c.gps_lat[i] === c.gps_lat[i]) fixes++;
    return {
      rows: log.n,
      duration,
      running,
      rate: duration > 0 ? (log.n - 1) / duration : 0,
      rpm: range(c.rpm),
      kmh: c.gps_kmh ? range(c.gps_kmh) : range(new Float64Array(0)),
      water: c.water_c ? range(c.water_c) : range(new Float64Array(0)),
      battery: c.battery_v ? range(c.battery_v) : range(new Float64Array(0)),
      hasGps: fixes > 1,
    };
  }

  /**
   * Sorts every running sample into a map cell on the chosen grid. Cells come from engine speed
   * and throttle angle, not from the cell columns in the file, so a log reads the same whichever
   * grid the phone was set to when it was recorded.
   */
  function cells(log, grid) {
    const c = log.cols;
    const seconds = new Float64Array(SIZE * SIZE);
    const count = new Int32Array(SIZE * SIZE);
    const inj = new Float64Array(SIZE * SIZE);
    const adv = new Float64Array(SIZE * SIZE);
    const cellOf = new Int16Array(log.n).fill(-1);
    for (let i = 0; i < log.n; i++) {
      if (!(c.rpm[i] > 0)) continue;
      // The raw sensor reading gives the exact angle the ECU used. The degrees column is the same
      // thing rounded to a tenth for reading, which can tip a borderline sample into the next cell.
      let deg = NaN;
      if (c.tps_raw && c.tps_raw[i] === c.tps_raw[i]) {
        // a chip image brings its own throttle table
        deg = grid.lookup ? grid.lookup[Math.max(0, Math.min(255, Math.round(c.tps_raw[i])))] / 409.6 : throttleDeg(c.tps_raw[i]);
      }
      if (deg !== deg) deg = c.tps_deg ? c.tps_deg[i] : NaN;
      if (deg !== deg) continue;
      const cell = nearest(grid.deg, deg) * SIZE + nearest(grid.rpm, c.rpm[i]);
      cellOf[i] = cell;
      count[cell]++;
      if (c.inj_ms && c.inj_ms[i] === c.inj_ms[i]) inj[cell] += c.inj_ms[i];
      if (c.advance_deg && c.advance_deg[i] === c.advance_deg[i]) adv[cell] += c.advance_deg[i];
      if (i > 0) {
        const dt = log.t[i] - log.t[i - 1];
        if (dt > 0 && dt < 1) seconds[cell] += dt;      // a longer gap is a dropout, not riding
      }
    }
    const meanInj = new Float64Array(SIZE * SIZE).fill(NaN);
    const meanAdv = new Float64Array(SIZE * SIZE).fill(NaN);
    let total = 0;
    for (let k = 0; k < SIZE * SIZE; k++) {
      total += seconds[k];
      if (count[k]) { meanInj[k] = inj[k] / count[k]; meanAdv[k] = adv[k] / count[k]; }
    }
    return { seconds, count, meanInj, meanAdv, cellOf, total };
  }

  /** GPS positions with the row each came from. Rows repeating the previous fix are skipped. */
  function track(log) {
    const c = log.cols;
    const out = [];
    if (!c.gps_lat || !c.gps_lon) return out;
    let lastLat = NaN, lastLon = NaN;
    for (let i = 0; i < log.n; i++) {
      const lat = c.gps_lat[i], lon = c.gps_lon[i];
      if (lat !== lat || lon !== lon) continue;
      if (lat === lastLat && lon === lastLon) continue;
      out.push({ i, lat, lon });
      lastLat = lat; lastLon = lon;
    }
    return out;
  }

  const api = { SIZE, GRIDS, nearest, throttleDeg, parse, indexAt, range, summary, cells, track };
  root.M16Log = api;
  if (typeof module !== 'undefined' && module.exports) module.exports = api;
})(typeof window !== 'undefined' ? window : globalThis);
