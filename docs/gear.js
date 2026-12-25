// Which gear the bike was in, from engine speed and GPS road speed. The ECU has no idea: it has
// no speed input and no gear switch. In any one gear with the clutch out, rpm per km/h is a
// constant, so a ride leaves one sharp peak per gear in a histogram of that ratio.
//
// The same method as the phone app's Gear.kt, with one advantage: the whole ride is to hand, so
// how far the GPS runs behind the engine is measured instead of assumed.
(function (root) {
  'use strict';

  const LO = Math.log(10), STEP = Math.log(1.01), BINS = 400;   // 10 to 535 rpm per km/h in 1 % steps
  const MIN_KMH = 15;       // below this GPS speed is mostly noise
  const MIN_RPM = 1800;     // below this the clutch is probably in and the engine idling
  const STEADY = 0.04;      // two fixes in a row within 4 % count as one gear, clutch out
  const HOLD_S = 2.5;       // a gear is kept this long past the last fix that agreed with it
  const MAX_GEARS = 6;

  const binOf = (r) => Math.floor((Math.log(r) - LO) / STEP);

  /** A histogram of ratios, and the gears read out of it. */
  function Model(seeds) {
    this.seeds = seeds && seeds.length ? seeds.slice() : null;
    this.h = new Float64Array(BINS);
    this.total = 0;
    this.ratios = this.seeds ? this.seeds.slice() : [];
  }

  Model.prototype.add = function (r) {
    const b = binOf(r);
    if (b < 0 || b >= BINS) return;
    this.h[b]++; this.total++;
  };

  Model.prototype.mass = function (r, spread) {
    const b = binOf(r);
    let m = 0;
    for (let i = Math.max(0, b - spread); i <= Math.min(BINS - 1, b + spread); i++) m += this.h[i];
    return m;
  };

  /** The weighted centre of what lies within `spread` bins of r, or r itself if too little does. */
  Model.prototype.centre = function (r, spread, least) {
    const b = binOf(r);
    let m = 0, s = 0;
    for (let i = Math.max(0, b - spread); i <= Math.min(BINS - 1, b + spread); i++) { m += this.h[i]; s += this.h[i] * (i + 0.5); }
    return m >= least ? Math.exp(LO + STEP * s / m) : r;
  };

  Model.prototype.solve = function () {
    if (this.total < 6) return this.ratios;
    if (this.seeds) {
      // One factor covers what the seeds get wrong together: tyre size, a sprocket, the primary
      // drive. The factor that puts the most gears on a peak wins; with nothing to choose between
      // two, the one nearer to no change.
      let best = 0, bestScore = -1;
      for (let k = -32; k <= 32; k++) {
        const s = Math.exp(k * 0.005);
        let score = 0;
        // the square root, so an hour on the motorway in top does not outvote three other gears
        for (const seed of this.seeds) score += Math.sqrt(this.mass(seed * s, 2));
        score -= Math.abs(k) * 0.02;
        if (score > bestScore) { bestScore = score; best = s; }
      }
      this.ratios = this.seeds.map((seed) => this.centre(seed * best, 3, 4));
      return this.ratios;
    }
    // No seeds: every peak with enough behind it is a gear, numbered from the lowest gear up.
    const least = Math.max(4, this.total * 0.03);
    const m = new Float64Array(BINS);
    for (let i = 0; i < BINS; i++) for (let j = Math.max(0, i - 2); j <= Math.min(BINS - 1, i + 2); j++) m[i] += this.h[j];
    const found = [];
    for (let i = 0; i < BINS; i++) {
      if (m[i] < least) continue;
      let top = true;
      for (let j = Math.max(0, i - 6); j <= Math.min(BINS - 1, i + 6) && top; j++) {
        if (m[j] > m[i] || (m[j] === m[i] && j < i)) top = false;
      }
      if (top) found.push({ r: this.centre(Math.exp(LO + STEP * (i + 0.5)), 3, 1), m: m[i] });
    }
    found.sort((a, b) => b.m - a.m);
    this.ratios = found.slice(0, MAX_GEARS).map((f) => f.r).sort((a, b) => b - a);
    return this.ratios;
  };

  /** 1 for first gear and so on, or 0 if r is not close enough to any gear to say. */
  Model.prototype.classify = function (r) {
    const g = this.ratios;
    let best = -1, bestD = Infinity;
    for (let i = 0; i < g.length; i++) {
      const d = Math.abs(Math.log(r / g[i]));
      if (d < bestD) { bestD = d; best = i; }
    }
    if (best < 0) return 0;
    let tol = 0.06;
    if (best > 0) tol = Math.min(tol, 0.45 * Math.abs(Math.log(g[best - 1] / g[best])));
    if (best < g.length - 1) tol = Math.min(tol, 0.45 * Math.abs(Math.log(g[best] / g[best + 1])));
    return bestD <= tol ? best + 1 : 0;
  };

  /** Engine speed at time t, between the two samples either side of it. */
  function rpmAt(t, rpm, at) {
    let lo = 0, hi = t.length - 1;
    if (at <= t[0]) return rpm[0];
    if (at >= t[hi]) return rpm[hi];
    while (hi - lo > 1) { const mid = (lo + hi) >> 1; if (t[mid] <= at) lo = mid; else hi = mid; }
    const f = (at - t[lo]) / (t[hi] - t[lo] || 1);
    return rpm[lo] + (rpm[hi] - rpm[lo]) * f;
  }

  /** The rows where the GPS said something new. Between them the log repeats the last fix. */
  function fixes(log) {
    const c = log.cols, kmh = c.gps_kmh, lat = c.gps_lat, lon = c.gps_lon;
    const out = [];
    if (!kmh) return out;
    for (let i = 0; i < log.n; i++) {
      const v = kmh[i];
      if (v !== v) continue;
      const moved = i === 0 || kmh[i - 1] !== v ||
        (lat && lat[i] === lat[i] && (lat[i - 1] !== lat[i] || lon[i - 1] !== lon[i]));
      if (moved) out.push(i);
    }
    return out;
  }

  /**
   * How many seconds the GPS speed runs behind the engine: the delay at which the ratio histogram
   * is sharpest. Wrong by half a second, every pull through a gear smears its peak.
   */
  function lagOf(log, fx) {
    const t = log.t, rpm = log.cols.rpm, kmh = log.cols.gps_kmh;
    let best = 0, bestSharp = -1;
    for (let k = 0; k <= 20; k++) {
      const lag = k * 0.1;
      const h = new Float64Array(BINS);
      let n = 0;
      for (const i of fx) {
        if (kmh[i] < MIN_KMH) continue;
        const r = rpmAt(t, rpm, t[i] - lag);
        if (r < MIN_RPM) continue;
        const b = binOf(r / kmh[i]);
        if (b >= 0 && b < BINS) { h[b]++; n++; }
      }
      if (n < 30) return 0.3;
      let sharp = 0;
      for (let b = 1; b < BINS - 1; b++) { const m = h[b - 1] + h[b] + h[b + 1]; sharp += m * m; }
      sharp /= n * n;
      if (sharp > bestSharp * 1.01) { bestSharp = sharp; best = lag; }
    }
    return best;
  }

  /**
   * The gear at every row of a log: 1 to 6, or NaN where there is no saying (no GPS, too slow,
   * clutch in, between gears). `seeds` are expected rpm per km/h, first gear first, if known.
   * Null if the log has no road speed.
   */
  function analyse(log, seeds) {
    const fx = fixes(log);
    if (fx.length < 10) return null;
    const t = log.t, rpm = log.cols.rpm, kmh = log.cols.gps_kmh;
    const lag = lagOf(log, fx);
    const model = new Model(seeds);
    const at = [], ratio = [];
    for (const i of fx) {
      const v = kmh[i], r = rpmAt(t, rpm, t[i] - lag);
      at.push(t[i] - lag);
      ratio.push(v >= MIN_KMH && r > 0 ? r / v : NaN);
    }
    const steady = new Uint8Array(fx.length);
    for (let k = 1; k < fx.length; k++) {
      steady[k] = ratio[k] === ratio[k] && ratio[k - 1] === ratio[k - 1] && at[k] - at[k - 1] < HOLD_S &&
        Math.abs(Math.log(ratio[k] / ratio[k - 1])) < STEADY ? 1 : 0;
      if (steady[k] && rpmAt(t, rpm, at[k]) >= MIN_RPM) model.add(ratio[k]);
    }
    const ratios = model.solve();
    // With the whole ride to hand a fix can lean on the one after it as well as the one before,
    // and each row takes the fix nearest to it in time, so a gear change shows where it happened
    // and not a second or two later.
    const of = new Uint8Array(fx.length);
    for (let k = 0; k < fx.length; k++) {
      if (steady[k] || (k + 1 < fx.length && steady[k + 1])) of[k] = model.classify(ratio[k]);
    }
    const gear = new Float64Array(log.n).fill(NaN);
    const seconds = new Float64Array(ratios.length + 1);
    let k = -1;
    for (let i = 0; i < log.n; i++) {
      while (k + 1 < fx.length && at[k + 1] <= t[i]) k++;
      const before = k >= 0 ? t[i] - at[k] : Infinity, after = k + 1 < fx.length ? at[k + 1] - t[i] : Infinity;
      const near = before <= after ? k : k + 1, far = before <= after ? k + 1 : k;
      let g = 0;
      if (Math.min(before, after) <= HOLD_S / 2) g = of[near];
      // one fix that fits no gear, between two that do, is noise and not a gear change
      if (!g && ratio[near] === ratio[near] && Math.max(before, after) <= HOLD_S / 2 && far >= 0 && far < fx.length) g = of[far];
      if (g) {
        gear[i] = g;
        if (i > 0) { const dt = t[i] - t[i - 1]; if (dt > 0 && dt < 1) seconds[g] += dt; }
      }
    }
    return { gear, ratios, lag, seconds, fixes: fx.length, counted: model.total };
  }

  const api = { Model, analyse, fixes, MIN_KMH, MIN_RPM };
  root.M16Gear = api;
  if (typeof module !== 'undefined' && module.exports) module.exports = api;
})(typeof window !== 'undefined' ? window : globalThis);
