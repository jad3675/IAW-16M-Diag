// Run with: node docs/test/chip.test.js
// Uses a made-up image with tables in the right places. No real chip data in here.
const assert = require('assert');
const C = require('../chip.js');
const L = require('../log.js');

function fakeImage(size, shift, withLookup = true) {
  const img = new Uint8Array(size).fill(0xFF);
  const base = 0x10000 - size;
  const put = (addr, v) => { img[addr - base] = v & 0xFF; };
  const putWord = (addr, v) => { put(addr, v >> 8); put(addr + 1, v); };
  for (let i = 0; i < 16; i++) {
    putWord(0xF0BE + shift + 2 * i, (9000 - 500 * i) * 4);                    // 9000 rpm down to 1500
    putWord(0xF07E + shift + 2 * i, Math.floor((75 - 4.5 * i) * 409.6));
  }
  for (let r = 0; r < 16; r++) for (let c = 0; c < 16; c++) {
    put(0xF15E + shift + r * 16 + c, 200 - 10 * r - c);                       // falls with rpm row and throttle column
    put(0xF49D + shift + r * 16 + c, 2 * (40 - r));
  }
  put(0xF25E + shift, 32);                                                    // scale factor
  for (let i = 0; i < 256; i++) put(0xF25F + shift + i, 128);                 // vertical offset: none
  put(0xF25F + shift, 138);                                                   // except ten counts more at top rpm, wide open
  for (let i = 0; i < 16; i++) {
    put(0xF11E + shift + i, 12 * i);                                          // water temperature breakpoints
    put(0xF38F + shift + i, i < 10 ? 208 - 8 * i : 128);                      // warm-up trim, fading out
    putWord(0xF8D1 + 2 * i, i < 15 ? 4000 - 250 * i : 0);                     // start countdown breakpoints
    for (let c = 0; c < 16; c++) put(0xF8F1 + i * 16 + c, Math.max(32, 96 - 4 * i - 6 * c));
  }
  if (withLookup) for (let i = 0; i < 256; i++) putWord(0xC100 + 2 * i, i * 130);
  for (let i = 0; i < 64; i++) put(0x9000 + i, 0);                            // real firmware always has zero bytes
  return img;
}

for (const [size, shift] of [[0x10000, 0], [0x10000, 3], [0x8000, -2]]) {
  const t = C.parse(fakeImage(size, shift), 'test.bin');
  assert(t, 'image should parse at shift ' + shift);
  assert.strictEqual(t.rpm[0], 1500);
  assert.strictEqual(t.rpm[15], 9000);
  assert(Math.abs(t.deg[0] - 7.5) < 0.01 && Math.abs(t.deg[15] - 75) < 0.01);
  assert.strictEqual(t.fuel[15 * 16 + 15], 200);            // top rpm, wide open: first stored byte
  assert.strictEqual(t.fuel[0], 200 - 150 - 15);            // lowest rpm, closed: last stored byte
  assert.strictEqual(t.fuel[0 * 16 + 15], 200 - 15);
  assert.strictEqual(t.spark[3 * 16 + 15], 40);
  assert.strictEqual(t.spark[3 * 16 + 0], 25);
  assert.strictEqual(t.lookup[200], 130 * 200);
  assert.strictEqual(t.checksumOk, false);
}

// scale, vertical offset, warm-up and start enrichment
{
  const c = C.parse(fakeImage(0x10000, 3), 'x.bin');
  assert.strictEqual(c.scale, 32);
  assert(Math.abs(c.fuelMs[15 * 16 + 15] - 200 * 32 * 0.002) < 1e-9);
  assert(!c.vertIsFullMap);
  assert(Math.abs(c.vertMs[15 * 16 + 15] - 10 * 32 * 0.002) < 1e-9 && c.vertMs[0] === 0);
  assert.strictEqual(c.tempC[0], -55); assert.strictEqual(c.tempC[10], 65);
  assert(Math.abs(c.warmup[0] - 208 / 128) < 1e-9 && c.warmup[12] === 1);
  assert.strictEqual(c.start.counts[0], 4000); assert.strictEqual(c.start.counts[15], 0);
  assert.strictEqual(c.start.table[0][0], 3); assert.strictEqual(c.start.table[15][15], 1);
  // a complete second fuel map where the offset table sits is shown as its difference from the main map
  const full = fakeImage(0x10000, 0);
  for (let i = 0; i < 256; i++) full[0xF25F + i] = full[0xF15E + i];
  full[0xF25F + 5] += 4;
  const f = C.parse(full, 'full.bin');
  assert(f.vertIsFullMap && Math.abs(Math.max(...f.vertMs) - 4 * 32 * 0.002) < 1e-9 && Math.min(...f.vertMs) === 0);
  assert.strictEqual(C.diff(c, c).vertChanged, 0);
}
// the 748R family keeps its spark map 224 bytes further on
{
  const r = fakeImage(0x10000, 0);
  const spark = r.slice(0xF49D, 0xF59D);
  for (let i = 0; i < 256; i++) r[0xF49D + i] = 200;
  for (let i = 0; i < 256; i++) r[0xF57D + i] = spark[i];
  const c = C.parse(r, '748r.bin');
  assert(c.spark && c.spark[3 * 16 + 15] === 40);
}

// a table at the right address that does not behave like one is left out
const odd = fakeImage(0x10000, 0);
for (let i = 0; i < 256; i++) odd[0xF49D + i] = i >= 224 ? 120 : 30;        // most advance at the lowest rpm
const o = C.parse(odd, 'odd.bin');
assert(o.fuel && o.spark === null);
// no lookup in the image: the sensor's usual characteristic stands in
assert.deepStrictEqual(Array.from(C.parse(fakeImage(0x10000, 0, false), 'x.bin').lookup), Array.from(C.defaultLookup()));

// a checksum that agrees is reported as agreeing
const summed = fakeImage(0x10000, 0);
summed[0xFFAE] = 0; summed[0xFFAF] = 0; summed[0xFFB0] = 0; summed[0xFFB1] = 0;
let s = 0;
for (let a = 0x8000; a < 0x10000; a += 2) s = (s + ((summed[a] << 8) | summed[a + 1])) & 0xFFFF;
// writing the word changes the sum by the word itself, so only a sum of zero can be stored as is
summed[0xFFB0] = ((0x10000 - s) & 0xFFFF) >> 8; summed[0xFFB1] = (0x10000 - s) & 0xFF;
s = 0;
for (let a = 0x8000; a < 0x10000; a += 2) s = (s + ((summed[a] << 8) | summed[a + 1])) & 0xFFFF;
assert.strictEqual(s, 0);
assert.strictEqual(C.parse(summed, 'sum.bin').checksumOk, true);

// damaged and foreign files
assert(C.problem(new Uint8Array(0x8000).fill(0xFF)).includes('blank'));
assert(C.problem(new Uint8Array(1000)).includes('1000 bytes'));
const mangled = fakeImage(0x10000, 0).map((b) => (b === 0 ? 0x20 : b));
assert(C.problem(mangled).includes('no zero bytes'));
assert.strictEqual(C.parse(mangled, 'mangled.bin'), null);
assert.strictEqual(C.parse(new Uint8Array(0x10000).map((_, i) => i % 7), 'noise.bin'), null);
assert.strictEqual(C.parse(fakeImage(0x10000, 40), 'far.bin'), null);

// interpolation
const chip = C.parse(fakeImage(0x10000, 0), 'test.bin');
assert.strictEqual(C.position(chip.rpm, 1750), 0.5);
assert.strictEqual(C.position(chip.rpm, 100), 0);
assert.strictEqual(C.position(chip.rpm, 20000), 15);
assert(Math.abs(C.bilinear(chip.spark, 0.5, 3) - 25.5) < 1e-9);

// A log written from the table itself, plus a known extra, must come back as that extra.
const rows = ['time_s,rpm,tps_raw,tps_deg,inj_ms,advance_deg,water_c'];
let t = 0;
for (let pass = 0; pass < 12; pass++) for (let rpm = 2000; rpm <= 8500; rpm += 250) for (let raw = 30; raw <= 220; raw += 10) {
  const rp = C.position(chip.rpm, rpm), tp = C.position(chip.words, chip.lookup[raw]);
  const rich = rpm >= 5000 && rpm <= 5500 && raw >= 120 && raw <= 140 ? 1.10 : 1;     // one patch runs 10% over
  const inj = (0.03 * C.bilinear(chip.fuel, rp, tp) + 0.6) * rich;
  const adv = C.bilinear(chip.spark, rp, tp) + (rpm < 3000 ? 4 : 0);                   // 4 degrees extra low down
  rows.push([(t += 0.066).toFixed(3), rpm, raw, (chip.lookup[raw] / 409.6).toFixed(1), inj.toFixed(3), adv.toFixed(1), 85].join(','));
}
const log = L.parse(rows.join('\n'));
const cmp = C.compare(log, chip);
assert(Math.abs(cmp.fit.msPerCount - 0.03) < 0.002 && Math.abs(cmp.fit.offsetMs - 0.6) < 0.15, JSON.stringify(cmp.fit));
assert(cmp.fit.warmOnly);
const cellAt = (rpm, raw) => {
  const g = { rpm: chip.rpm, deg: chip.deg, lookup: chip.lookup };
  const one = L.parse('time_s,rpm,tps_raw\n0,' + rpm + ',' + raw + '\n1,' + rpm + ',' + raw);
  return L.cells(one, g).cellOf[0];
};
assert(cmp.fuelPct[cellAt(5000, 130)] > 6, 'the rich patch should stand out: ' + cmp.fuelPct[cellAt(5000, 130)]);
assert(Math.abs(cmp.fuelPct[cellAt(7500, 60)]) < 1.5);
assert(Math.abs(cmp.sparkDiff[cellAt(2500, 60)] - 4) < 0.2);
assert(Math.abs(cmp.sparkDiff[cellAt(7000, 60)]) < 0.2);

// Cold running, with a fifth more fuel, shows up under "cold" and stays out of "warm".
const coldRows = rows.slice();
for (let pass = 0; pass < 8; pass++) for (let rpm = 2000; rpm <= 4000; rpm += 250) {
  const raw = 60, rp = C.position(chip.rpm, rpm), tp = C.position(chip.words, chip.lookup[raw]);
  coldRows.push([(t += 0.066).toFixed(3), rpm, raw, (chip.lookup[raw] / 409.6).toFixed(1),
    ((0.03 * C.bilinear(chip.fuel, rp, tp) + 0.6) * 1.2).toFixed(3), C.bilinear(chip.spark, rp, tp).toFixed(1), 30].join(','));
}
const mixed = L.parse(coldRows.join('\n'));
const coldCmp = C.compare(mixed, chip, 'cold'), warmCmp = C.compare(mixed, chip, 'warm');
assert(coldCmp.cold > 50 && coldCmp.warm > 1000);
assert(coldCmp.fuelPct[cellAt(3500, 60)] > 15, 'cold enrichment: ' + coldCmp.fuelPct[cellAt(3500, 60)]);
assert(Math.abs(warmCmp.fuelPct[cellAt(3500, 60)]) < 1.5);
assert(coldCmp.fuelPct[cellAt(7500, 60)] !== coldCmp.fuelPct[cellAt(7500, 60)], 'never ridden cold, so nothing to show');
assert(Math.abs(coldCmp.fit.msPerCount - warmCmp.fit.msPerCount) < 1e-12, 'the line is fitted on warm running whichever band is shown');

// Chip against chip
const other = fakeImage(0x10000, 0);
other[0xF15E] = 220;                         // top rpm, wide open: 200 becomes 220
other[0xF49D + 15 * 16 + 3] = 2 * 25 + 6;    // lowest rpm, fourth throttle column from the top: 3 degrees more
const d = C.diff(chip, C.parse(other, 'other.bin'));
assert(d.sameAxes);
assert.strictEqual(d.fuelChanged, 1);
assert.strictEqual(d.sparkChanged, 1);
assert.strictEqual(d.fuelDelta[15 * 16 + 15], 20);
assert(Math.abs(d.fuelPct[15 * 16 + 15] - 10) < 1e-9);
assert.strictEqual(d.sparkDiff[12 * 16 + 0], 3);
assert.strictEqual(C.diff(chip, chip).fuelChanged + C.diff(chip, chip).sparkChanged, 0);
// different breakpoints: the second chip is read between its own
const moved = fakeImage(0x10000, 0);
for (let i = 0; i < 16; i++) { moved[0xF0BE + 2 * i] = ((9250 - 500 * i) * 4) >> 8; moved[0xF0BE + 2 * i + 1] = ((9250 - 500 * i) * 4) & 0xFF; }
const dm = C.diff(chip, C.parse(moved, 'moved.bin'));
assert(!dm.sameAxes);
assert(Math.abs(dm.sparkDiff[3 * 16 + 5] + 0.5) < 1e-9, 'half a cell along a table rising one degree a cell: ' + dm.sparkDiff[3 * 16 + 5]);

// Editing
{
  const c = C.parse(summed, 'sum.bin');
  assert(c.checksumOk);
  const top = 15 * 16 + 15, low = 0;                              // top rpm wide open, and lowest rpm closed
  assert.strictEqual(C.cellOffset(c, 'fuel', top), 0xF15E);
  assert.strictEqual(C.cellOffset(c, 'fuel', low), 0xF15E + 255);
  let r = C.edit(c, 'fuel', [top, low], { percent: 5 });
  assert.strictEqual(r.chip.raw.fuel[top], 210); assert.strictEqual(r.chip.raw.fuel[low], 37);     // 200 -> 210, 35 -> 36.75 -> 37
  assert.strictEqual(c.raw.fuel[top], 200, 'the chip that was edited is untouched');
  assert.strictEqual(r.undo.length, 2);
  assert.strictEqual(C.edit(c, 'fuel', [low], { percent: 1 }).chip.raw.fuel[low], 36, 'a small percentage still moves one count');
  assert.strictEqual(C.edit(c, 'fuel', [low], { percent: -1 }).chip.raw.fuel[low], 34);
  assert.strictEqual(C.revert(r.chip, r.undo).raw.fuel[top], 200);
  const s2 = C.edit(c, 'spark', [3 * 16 + 15], { counts: 2 });
  assert.strictEqual(s2.chip.spark[3 * 16 + 15], 41);                                              // one degree more
  assert.strictEqual(C.edit(c, 'spark', [3 * 16 + 15], { counts: 500 }).chip.raw.spark[3 * 16 + 15], 130, 'held at the limit');
  const v2 = C.edit(c, 'vert', [5], { counts: -3 });
  assert(Math.abs(v2.chip.vertMs[5] + 3 * 32 * 0.002) < 1e-9);
  assert.strictEqual(C.edit(c, 'fuel', [top], { to: [123] }).chip.raw.fuel[top], 123);
  assert.strictEqual(C.edit(c, 'fuel', [top], { counts: 0 }).undo.length, 0);
  // the image written out agrees with its checksum again, and differs only in the cells and the spare word
  const out = C.exportImage(r.chip, true);
  assert(C.parse(out, 'out.bin').checksumOk);
  const changed = [];
  for (let i = 0; i < out.length; i++) if (out[i] !== summed[i]) changed.push(i);
  assert.deepStrictEqual(changed, [0xF15E, 0xF15E + 255, 0xFFB0, 0xFFB1].filter((a) => out[a] !== summed[a]));
  assert(changed.includes(0xF15E) && changed.includes(0xF15E + 255));
  // an image whose checksum never agreed is written out as edited, nothing else touched
  const loose = C.parse(fakeImage(0x10000, 0), 'loose.bin');
  const le = C.edit(loose, 'fuel', [top], { counts: 1 });
  const lo2 = C.exportImage(le.chip, false);
  assert.strictEqual(lo2[0xFFB0], 0xFF); assert.strictEqual(lo2[0xF15E], 201);
  // 32K images edit at the right place too
  const half = C.parse(fakeImage(0x8000, -2), 'half.bin');
  assert.strictEqual(C.cellOffset(half, 'fuel', top), 0xF15E - 2 - 0x8000);
  assert.strictEqual(C.edit(half, 'fuel', [top], { counts: 1 }).chip.raw.fuel[top], 201);
}

console.log('chip.js: all checks pass');
