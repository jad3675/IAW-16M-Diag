// Run with: node docs/test/log.test.js
const assert = require('assert');
const fs = require('fs');
const path = require('path');
const L = require('../log.js');

// The viewer's grids are the app's. A ride must land in the same cells in both.
const kt = fs.readFileSync(path.join(__dirname, '../../core/src/main/kotlin/m16/core/MapGrid.kt'), 'utf8');
for (const name of Object.keys(L.GRIDS)) {
  const m = new RegExp('label = "' + name + '",\\s*rpmAxis = intArrayOf\\(([^)]+)\\),\\s*tpsAxisWords = intArrayOf\\(([^)]+)\\)').exec(kt);
  assert(m, 'the app has no grid called ' + name);
  assert.deepStrictEqual(L.GRIDS[name].rpm, m[1].split(',').map(Number), name + ' engine speed');
  assert.deepStrictEqual(L.GRIDS[name].deg.map((d) => Math.round(d * 409.6)), m[2].split(',').map(Number), name + ' throttle');
}

const log = L.parse(fs.readFileSync(path.join(__dirname, 'ride-fixture.csv'), 'utf8'));
assert(log && log.n > 5000, 'fixture ride should parse');

const s = L.summary(log);
assert(Math.abs(s.rate - 15) < 0.1, 'sample rate ' + s.rate);
assert(s.hasGps && s.kmh.max > 150 && s.rpm.max < 11000);

const c = L.cells(log, L.GRIDS['916']);
assert(Math.abs(c.total - s.running) < 0.5, 'time in cells should add up to running time');
// The file's own cell columns were worked out on the same grid from the same raw readings, so
// the viewer has to land every sample in the same cell.
let differ = 0;
for (let i = 0; i < log.n; i++) {
  if (c.cellOf[i] >= 0 && log.cols.tps_cell[i] * 16 + log.cols.rpm_cell[i] !== c.cellOf[i]) differ++;
}
assert.strictEqual(differ, 0, differ + ' cells disagree with the file');
assert.strictEqual(L.throttleDeg(8), 0);
assert(Math.abs(L.throttleDeg(16) - 1.47) < 0.01 && Math.abs(L.throttleDeg(255) - 89.06) < 0.01);

assert.strictEqual(L.indexAt(log, 0), 0);
assert.strictEqual(L.indexAt(log, 1e9), log.n - 1);
assert.strictEqual(L.indexAt(log, -5), 0);
assert(L.track(log).length > 300);

assert.strictEqual(L.nearest([1000, 1500, 2000], 1200), 0);
assert.strictEqual(L.nearest([1000, 1500, 2000], 1300), 1);
assert.strictEqual(L.nearest([1000, 1500, 2000], 9000), 2);

assert.strictEqual(L.parse(''), null);
assert.strictEqual(L.parse('a,b\n1,2'), null, 'not a log without time_s and rpm');
const torn = L.parse('time_s,rpm,tps_deg\n0.0,1000,2.0\n0.1,1100,2.1\n0.');
assert(torn.n === 2 || torn.n === 3, 'a recording cut off mid-line should still open');
const noGps = L.parse('time_s,rpm,tps_deg,inj_ms,advance_deg\n0,1000,2,1.5,10\n0.1,1010,2,1.5,10\n');
assert.strictEqual(L.track(noGps).length, 0);
assert.strictEqual(L.summary(noGps).hasGps, false);
const stopped = L.parse('time_s,rpm,tps_deg\n0,0,0\n0.1,0,0\n');
assert.strictEqual(L.cells(stopped, L.GRIDS['916']).total, 0, 'a stopped engine fills no cells');

// wideband lambda from a log made through the daughter box: averaged per cell, each channel on its own
assert.deepStrictEqual(c.hasLambda, [false, false], 'the fixture ride has no wideband');
assert(c.meanLambda1.every((v) => v !== v));
const wb = L.parse('time_s,rpm,tps_raw,inj_ms,advance_deg,lambda_1,lambda_2\n' +
  '0.0,3000,60,3.0,20,0.90,\n0.1,3000,60,3.0,20,0.94,\n0.2,3000,60,3.0,20,,\n0.3,6000,150,5.0,30,0.86,1.02\n');
const wc = L.cells(wb, L.GRIDS['916']);
assert.deepStrictEqual(wc.hasLambda, [true, true]);
const low = wc.cellOf[0], high = wc.cellOf[3];
assert(low >= 0 && high >= 0 && low !== high);
assert(Math.abs(wc.meanLambda1[low] - 0.92) < 1e-9, 'a row without a reading is left out of the mean, not counted as zero');
assert.strictEqual(wc.lambdaCount[0][low], 2);
assert(wc.meanLambda2[low] !== wc.meanLambda2[low], 'no channel 2 readings in that cell');
assert.strictEqual(wc.meanLambda2[high], 1.02);
assert.strictEqual(wc.meanLambda1[high], 0.86);

console.log('log.js: all checks pass');

// height and gradient from the phone's barometer: the fixture climbs and falls 20 m around the lap
const ter = L.terrain(log);
assert(ter, 'fixture has phone pressure');
const hr = L.range(ter.height), gr = L.range(ter.grade);
assert(hr.max > 15 && hr.max < 25 && hr.min < -15 && hr.min > -25, 'height ' + hr.min + ' to ' + hr.max);
assert(gr.count > 1000 && gr.max > 1.5 && gr.max < 4 && gr.min < -1.5 && gr.min > -4, 'gradient ' + gr.min + ' to ' + gr.max);
const br = L.baro(log);
assert(br && Math.abs(br.diff) < 2, 'fixture ECU barometer tracks the phone, diff ' + (br && br.diff));
// a log from a phone without a barometer, or from before the column existed
assert.strictEqual(L.terrain(noGps), null);
assert.strictEqual(L.baro(noGps), null);
const lowEcu = L.parse('time_s,rpm,baro_mmhg,phone_baro_mmhg\n0,0,681,737.2\n1,0,678,737.0\n2,0,681,');
assert(Math.abs(L.baro(lowEcu).diff + 57.6) < 0.1 && L.baro(lowEcu).count === 2);
assert(Math.abs(L.heightM(760)) < 1e-9 && Math.abs(L.heightM(737) - 258) < 6);
