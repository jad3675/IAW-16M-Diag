// Run: node docs/test/ecu.test.js
// The emulator against the reference it was ported from, one instruction at a time. Then, only if
// ECU_IMAGE names a chip image on this machine, the whole program run on it. No chip image is kept
// in the repository, so the second half is skipped anywhere else.
const fs = require('fs'), path = require('path'), assert = require('assert');
const HC11 = require('../hc11.js'), Ecu = require('../ecu.js');

const { vectors } = JSON.parse(fs.readFileSync(path.join(__dirname, 'hc11-vectors.json'), 'utf8'));
const names = new Set();
for (const [seed, code, regs, after, changed] of vectors) {
  const mem = new Uint8Array(0x10000);
  for (let a = 0; a < 0x10000; a++) mem[a] = (a * 37 + seed * 101 + (a >> 8) * 13) & 0xFF;
  for (let k = 0; k < 5; k++) mem[0x9000 + k] = parseInt(code.substr(k * 2, 2), 16);
  const c = new HC11.CPU(mem.subarray(0x8000));
  c.mem.set(mem.subarray(0, 0x8000), 0);
  [c.a, c.b, c.x, c.y, c.sp] = regs;
  const ccr = regs[5]; c.c = ccr & 1; c.v = (ccr >> 1) & 1; c.z = (ccr >> 2) & 1; c.n = (ccr >> 3) & 1; c.i = (ccr >> 4) & 1;
  c.pc = 0x9000;
  const what = HC11.decode(c.mem, 0x9000);
  assert(what, 'undecodable: ' + code);
  names.add(what.mn);
  c.step();
  const got = [c.a, c.b, c.x, c.y, c.sp, c.pc, c.c | (c.v << 1) | (c.z << 2) | (c.n << 3) | (c.i << 4)];
  assert.deepStrictEqual(got, after, what.mn + ' ' + code + ' registers');
  const diff = [];
  for (let a = 0; a < 0x8000; a++) if (c.mem[a] !== mem[a]) diff.push([a, c.mem[a]]);
  assert.deepStrictEqual(diff, changed, what.mn + ' ' + code + ' memory');
}
assert(names.size > 120, 'only ' + names.size + ' different instructions covered');
assert.throws(() => { const c = new HC11.CPU(new Uint8Array(0x8000)); c.w8(0x9000, 1); }, HC11.Halt);
assert.strictEqual(HC11.decode(new Uint8Array(0x10000).fill(0x41), 0x9000), null);     // 41 is not an instruction

// a chip image this cannot run is refused, not guessed at
assert.strictEqual(Ecu.identify(new Uint8Array(0x8000)), null);
assert.strictEqual(Ecu.identify(new Uint8Array(1000)), null);
assert.strictEqual(Ecu.identify(null), null);
assert.strictEqual(Ecu.crc32(new TextEncoder().encode('123456789'), 0, 9), 0xCBF43926);
assert.strictEqual(Ecu.invert(Int16Array.from({ length: 256 }, (_, k) => 255 - k), 200), 55);

let whole = 'skipped (set ECU_IMAGE to a 916 chip image to run it)';
if (process.env.ECU_IMAGE) {
  const image = new Uint8Array(fs.readFileSync(process.env.ECU_IMAGE));
  const build = Ecu.identify(image);
  assert(build, 'ECU_IMAGE is not a build this can run');
  const cal = Ecu.calibrate(image);
  for (const k of ['water', 'air']) assert(cal[k][64] > cal[k][192], k + ' reads hotter as the converter value rises');
  assert.strictEqual(cal.tps[100], 100);
  const at = (o) => Ecu.point(image, cal, Object.assign({ rpm: 4000, tpsRaw: 60, waterC: 80, airC: 20, baroRaw: 234, battery: 13.5, startCount: 0 }, o));
  const p = at({});
  assert(p.turning && p.injMs > 1 && p.injMs < 12 && p.advance > 15 && p.advance < 60, JSON.stringify(p));
  assert(Math.abs(p.waterC - 80) <= 2 && Math.abs(p.airC - 20) <= 2 && p.tpsRaw === 60 && Math.abs(p.battery - 13.5) < 0.2);
  // the sum the page shows: fuel map figure times each trim gives the injector time
  assert(Math.abs(p.baseMs * p.altitudeX * p.airX * p.waterX * p.restX - p.injMs) < 0.01);
  assert(Math.abs(p.altitudeX - 1) < 0.03 && Math.abs(p.restX - 1) < 0.01);
  assert(at({ waterC: 10 }).injMs > p.injMs * 1.15, 'a cold engine gets more fuel');
  assert(at({ startCount: 4000 }).injMs > p.injMs * 1.1, 'so does one that has just fired');
  assert(at({ baroRaw: 180 }).injMs < p.injMs * 0.9, 'thin air gets less');
  assert(at({ tpsRaw: 120 }).injMs > p.injMs, 'more throttle, more fuel');
  // a steady ride replayed a row at a time lands on the same answer as the single point
  const s = { rpm: 4000, tpsRaw: 60, waterC: 80, airC: 20, baroRaw: 234, battery: 13.5 };
  const rp = Ecu.replayer(image, cal, s, 0);
  let r; for (let i = 0; i < 40; i++) r = rp.row(s, 0.07);
  assert(Math.abs(r.injMs - p.injMs) < 0.02 && Math.abs(r.advance - p.advance) <= 0.5, r.injMs + ' against ' + p.injMs);
  assert(rp.row(Object.assign({}, s, { rpm: 0 }), 0.07).fgstat !== undefined);
  whole = 'passed on ' + build.name;
}
console.log('ecu.js: ' + vectors.length + ' instruction checks pass (' + names.size + ' instructions); whole program ' + whole);
