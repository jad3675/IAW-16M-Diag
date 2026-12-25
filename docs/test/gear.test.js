// Run with: node docs/test/gear.test.js
const assert = require('assert');
const fs = require('fs');
const path = require('path');
const L = require('../log.js');
const G = require('../gear.js');

// A made-up ride on a known gearbox: pulls through the gears, cruising, coasting with the clutch
// in, stops. The GPS reports once a second, `lag` seconds late, with a little noise.
function ride(ratios, lag, opts) {
  const o = Object.assign({ noise: 0.4, seed: 7, top: ratios.length }, opts);
  let s = o.seed;
  const rnd = () => { s = (s * 1103515245 + 12345) & 0x7fffffff; return s / 0x7fffffff - 0.5; };
  const dt = 1 / 15, rows = [], truth = [];
  let t = 0, v = 0, gear = 1, clutch = true, rpm = 1100, lastFix = -1, fixV = NaN, fixLat = NaN;
  const hist = [];
  const step = (secs, fn) => { for (let k = 0; k < Math.round(secs / dt); k++) { fn(); tick(); } };
  function tick() {
    rpm = clutch ? Math.max(1100, rpm - 4000 * dt) : v * ratios[gear - 1];
    hist.push([t, v]);
    if (t - lastFix >= 1) {
      lastFix = t;
      let j = hist.length - 1; while (j > 0 && hist[j][0] > t - lag) j--;
      fixV = Math.max(0, hist[j][1] + rnd() * o.noise * 2); fixLat = 39 + t * 1e-5;
    }
    rows.push([t.toFixed(3), Math.round(rpm + rnd() * 30), fixV === fixV ? fixV.toFixed(1) : '', fixLat === fixLat ? fixLat.toFixed(6) : '', '-84.4']);
    truth.push(clutch || v < 1 ? 0 : gear);
    t += dt;
  }
  const pull = (to, acc) => { while (!clutch && v * ratios[gear - 1] < to) step(dt, () => { v += acc * dt; }); };
  const shift = (g) => { clutch = true; step(0.25, () => {}); gear = g; clutch = false; };
  for (let lap = 0; lap < 4; lap++) {
    clutch = true; v = 0; gear = 1; step(3, () => {});
    step(1.2, () => { v += 9 * dt; }); clutch = false;                      // slipping away from rest
    for (let g = 1; g <= o.top; g++) {
      pull(lap % 2 ? 7000 : 5200, Math.max(4, 22 - g * 3));
      step(g === o.top ? 25 : 4, () => { v += rnd() * 0.2; });           // hold it a while
      if (g < o.top) shift(g + 1);
    }
    clutch = true; step(6, () => { v = Math.max(0, v - 6 * dt); });        // coasting, clutch in
    clutch = false; for (let g = o.top - 1; g >= 2; g--) { shift(g); step(3, () => { v = Math.max(8, v - 9 * dt); }); }
    clutch = true; step(8, () => { v = Math.max(0, v - 25 * dt); });
  }
  const text = 'time_s,rpm,gps_kmh,gps_lat,gps_lon\n' + rows.map((r) => r.join(',')).join('\n');
  return { log: L.parse(text), truth };
}

// Of the time in gear: how much gets an answer, and how much of that is right. And how much of
// the time out of gear (clutch in, standing) is given a gear all the same.
function score(a, truth) {
  let said = 0, right = 0, inGear = 0, out = 0, saidOut = 0;
  for (let i = 0; i < truth.length; i++) {
    const g = a.gear[i] === a.gear[i];
    if (!truth[i]) { out++; if (g) saidOut++; continue; }
    inGear++;
    if (g) { said++; if (a.gear[i] === truth[i]) right++; }
  }
  return { right: right / said, cover: said / inGear, stray: saidOut / out };
}

const k = (1000 / 60) / 1.95;
const WIDE = [37 / 15, 30 / 17, 27 / 20, 24 / 22, 23 / 24, 24 / 28];
const real = WIDE.map((g) => 2 * g * 36 / 15 * k);

// With nothing told, every gear used is found and numbered, and the GPS delay is measured.
for (const lag of [0.2, 0.7, 1.2]) {
  const r = ride(real, lag);
  const a = G.analyse(r.log);
  assert.strictEqual(a.ratios.length, 6, 'six gears at lag ' + lag + ', found ' + a.ratios.length);
  a.ratios.forEach((x, i) => assert(Math.abs(x / real[i] - 1) < 0.015, 'gear ' + (i + 1) + ' ratio ' + x + ' against ' + real[i]));
  assert(Math.abs(a.lag - lag) <= 0.25, 'lag ' + a.lag + ' for ' + lag);
  const s = score(a, r.truth);
  assert(s.right > 0.97 && s.cover > 0.8, 'lag ' + lag + ': right ' + s.right.toFixed(3) + ', cover ' + s.cover.toFixed(3));
}

// Seeds that are 9 % out (the wrong primary drive, say) and a different rear sprocket still land
// on the right gears, because one factor is fitted to the peaks.
{
  const r = ride(real, 0.6);
  const a = G.analyse(r.log, WIDE.map((g) => (59 / 32) * g * 38 / 15 * k));
  a.ratios.forEach((x, i) => assert(Math.abs(x / real[i] - 1) < 0.015, 'seeded gear ' + (i + 1)));
  assert(score(a, r.truth).right > 0.97);
}

// A ride that never leaves the first three gears: with seeds they keep their numbers.
{
  const r = ride(real, 0.5, { top: 3 });
  const a = G.analyse(r.log, real.map((x) => x * 1.03));
  const s = score(a, r.truth);
  assert(s.right > 0.97 && s.cover > 0.8, 'three gears: right ' + s.right + ' cover ' + s.cover);
}

// Clutch in, standing still or no GPS: no answer, not a guess.
{
  const r = ride(real, 0.5);
  const s = score(G.analyse(r.log), r.truth);
  assert(s.stray < 0.2, 'a gear shown ' + s.stray.toFixed(2) + ' of the time out of gear');
  assert.strictEqual(G.analyse(L.parse('time_s,rpm\n0,1000\n1,1000\n2,1000')), null);
}

// The fixture ride: the same gears come out whichever way the seeds lean.
{
  const log = L.parse(fs.readFileSync(path.join(__dirname, 'ride-fixture.csv'), 'utf8'));
  const a = G.analyse(log, real), b = G.analyse(log, real.map((x) => x * 0.92));
  assert(a && b);
  for (let i = 0; i < 3; i++) assert(Math.abs(a.ratios[i] / b.ratios[i] - 1) < 0.01);
}
console.log('gear ok');
