// Reading and summarising a 16M Diag log. No drawing and no page access in here, so it can be
// tested with plain Node as well as loaded by the viewer.
(function (root) {
  'use strict';

  const SIZE = 16;

  // Fuel map breakpoints: the phone app's own Ducati 1.6M grids, copied from MapGrid.kt, which has them from
  // chip images. docs/test/log.test.js checks that the two agree. Throttle is in the ECU's unit, 1/409.6 degree.
  const degrees = (words) => words.map((w) => w / 409.6);
  const GRIDS = {
    '916': {
      rpm: [1000, 1500, 2000, 2500, 3000, 3500, 4000, 4500, 5000, 5500, 6000, 7000, 8000, 9000, 10000, 10500],
      deg: degrees([450, 818, 1063, 1309, 1841, 2659, 3886, 5113, 7158, 8794, 10839, 12066, 13497, 17383, 23518, 32311]),
    },
    '748': {
      rpm: [1000, 1500, 2000, 2500, 3000, 3500, 4000, 4500, 5000, 6000, 7000, 8000, 9000, 10000, 11000, 11500],
      deg: degrees([491, 818, 1063, 1309, 1841, 2659, 3886, 5113, 7158, 8794, 10634, 12066, 13497, 17383, 23518, 32311]),
    },
    '996': {
      rpm: [1000, 1500, 2000, 2750, 3500, 4500, 5000, 5500, 5750, 6250, 6750, 7500, 7800, 8250, 8600, 10300],
      deg: degrees([654, 941, 1350, 1881, 2536, 3763, 4908, 6340, 8180, 10225, 12270, 15133, 18405, 22495, 27812, 33538]),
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
    // Wideband lambda, from logs made through the daughter box. Counted apart: not every row has it.
    const lam = [new Float64Array(SIZE * SIZE), new Float64Array(SIZE * SIZE)];
    const lamCount = [new Int32Array(SIZE * SIZE), new Int32Array(SIZE * SIZE)];
    const lamCol = [c.lambda_1, c.lambda_2];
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
      for (let k = 0; k < 2; k++) {
        if (lamCol[k] && lamCol[k][i] === lamCol[k][i]) { lam[k][cell] += lamCol[k][i]; lamCount[k][cell]++; }
      }
      if (i > 0) {
        const dt = log.t[i] - log.t[i - 1];
        if (dt > 0 && dt < 1) seconds[cell] += dt;      // a longer gap is a dropout, not riding
      }
    }
    const meanInj = new Float64Array(SIZE * SIZE).fill(NaN);
    const meanAdv = new Float64Array(SIZE * SIZE).fill(NaN);
    const meanLambda = [new Float64Array(SIZE * SIZE).fill(NaN), new Float64Array(SIZE * SIZE).fill(NaN)];
    let total = 0;
    for (let k = 0; k < SIZE * SIZE; k++) {
      total += seconds[k];
      if (count[k]) { meanInj[k] = inj[k] / count[k]; meanAdv[k] = adv[k] / count[k]; }
      for (let w = 0; w < 2; w++) if (lamCount[w][k]) meanLambda[w][k] = lam[w][k] / lamCount[w][k];
    }
    // Which wideband channels the log carries at all.
    const hasLambda = [0, 1].map((w) => lamCount[w].some((n) => n > 0));
    return { seconds, count, meanInj, meanAdv, meanLambda1: meanLambda[0], meanLambda2: meanLambda[1], lambdaCount: lamCount, hasLambda, cellOf, total };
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

  /** Height in the standard atmosphere for a pressure in mmHg. Only differences of it are used. */
  const heightM = (mmHg) => 44330.8 * (1 - Math.pow(mmHg / 760, 0.190263));

  /**
   * Height above the start and road gradient, from the phone's barometer. Null when the log has no
   * phone pressure (the phone had no barometer, or the log predates the column). Height is relative
   * because the weather moves absolute pressure by more than most hills do. Gradient needs road
   * speed as well and is left empty where the bike is stopped or the GPS has nothing.
   */
  function terrain(log) {
    const p = log.cols.phone_baro_mmhg;
    if (!p || range(p).count < 2) return null;
    const n = log.n, t = log.t;
    // smooth with a 3 s time constant, forwards then backwards so the result does not lag
    const sm = new Float64Array(n).fill(NaN);
    const pass = (from, to, step) => {
      let y = NaN, last = NaN;
      for (let i = from; i !== to; i += step) {
        const v = sm[i] === sm[i] ? sm[i] : p[i];
        if (v !== v) { if (y === y) sm[i] = y; continue; }
        if (y !== y) y = v;
        else { const dt = Math.abs(t[i] - last); y += (v - y) * (1 - Math.exp(-Math.min(dt, 10) / 3)); }
        last = t[i]; sm[i] = y;
      }
    };
    pass(0, n, 1); pass(n - 1, -1, -1);
    let first = NaN;
    for (let i = 0; i < n && first !== first; i++) first = sm[i];
    const h0 = heightM(first);
    const height = new Float64Array(n).fill(NaN);
    for (let i = 0; i < n; i++) if (sm[i] === sm[i]) height[i] = heightM(sm[i]) - h0;

    const grade = new Float64Array(n).fill(NaN);
    const kmh = log.cols.gps_kmh;
    if (kmh) {
      const dist = new Float64Array(n);
      for (let i = 1; i < n; i++) {
        const dt = t[i] - t[i - 1], v = kmh[i];
        dist[i] = dist[i - 1] + (v === v && dt > 0 && dt < 2 ? (v / 3.6) * dt : 0);
      }
      // rise over about 40 m of road either side of each sample
      let a = 0, b = 0;
      for (let i = 0; i < n; i++) {
        while (a < i && dist[i] - dist[a + 1] >= 40) a++;
        if (b < i) b = i;
        while (b < n - 1 && dist[b] - dist[i] < 40) b++;
        const run = dist[b] - dist[a];
        if (run >= 40 && kmh[i] >= 10 && height[a] === height[a] && height[b] === height[b]) grade[i] = (height[b] - height[a]) / run * 100;
      }
    }
    return { height, grade };
  }

  /**
   * The ECU's barometer against the phone's, over the samples where the bike was standing or slow
   * (a phone in the airflow reads high). Null if the log lacks either reading.
   */
  function baro(log) {
    const e = log.cols.baro_mmhg, p = log.cols.phone_baro_mmhg, kmh = log.cols.gps_kmh;
    if (!e || !p) return null;
    let se = 0, sp = 0, count = 0;
    for (let i = 0; i < log.n; i++) {
      if (e[i] !== e[i] || p[i] !== p[i]) continue;
      if (kmh && kmh[i] > 30) continue;
      se += e[i]; sp += p[i]; count++;
    }
    if (!count) return null;
    return { ecu: se / count, phone: sp / count, diff: (se - sp) / count, count };
  }

  const api = { SIZE, GRIDS, nearest, throttleDeg, parse, indexAt, range, summary, cells, track, terrain, baro, heightM };
  root.M16Log = api;
  if (typeof module !== 'undefined' && module.exports) module.exports = api;
})(typeof window !== 'undefined' ? window : globalThis);
