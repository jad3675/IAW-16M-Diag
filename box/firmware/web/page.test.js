// Run with: node box/firmware/web/page.test.js
// The wifi page's own arithmetic, and that a log saved from it reads in the log viewer.
const assert = require('assert');
const fs = require('fs');
const path = require('path');

const html = fs.readFileSync(path.join(__dirname, 'index.html'), 'utf8');
const script = html.slice(html.indexOf('<script>') + 8, html.lastIndexOf('</script>'));
const module_ = { exports: {} };
new Function('module', script)(module_);          // no document here, so only the testable part runs
const Box = module_.exports;
const L = require('../../../docs/log.js');

// The line the firmware's self-test checks, character for character (host_main.cpp).
const line = '12.345,1000,100,16.9,2.300,16.0,80,23,760,13.87,06,1.024,,2.500,';
const s = Box.parse(line);
assert(s, 'the firmware\'s line should parse');
assert.strictEqual(s.rpm, '1000');
assert.strictEqual(s.lambda_1, '1.024');
assert.strictEqual(s.lambda_2, '');
assert.strictEqual(Box.parse('polling'), null);
assert.strictEqual(Box.parse('1,2,3'), null);

// The firmware header names the same columns in the same order.
const header = fs.readFileSync(path.join(__dirname, '../lib/m16box/m16_text.h'), 'utf8');
const columns = /"(time_s,[a-z0-9_,]+)"/.exec(header)[1].split(',');
assert.deepStrictEqual(columns, Box.IN);

// The saved log has the app's header, read from the app's own source.
const kt = fs.readFileSync(path.join(__dirname, '../../../core/src/main/kotlin/m16/core/Logging.kt'), 'utf8');
const m = /const val HEADER = "([^"]+)" \+\s*"([^"]+)" \+\s*"([^"]+)"/.exec(kt);
assert(m, 'could not find the app\'s log header');
assert.strictEqual(Box.OUT.join(','), m[1] + m[2] + m[3]);

const later = Box.parse('12.845,3000,120,22.5,4.100,28.5,81,24,760,13.90,06,0.880,0.910,1.800,1.950');
const text = Box.csv([s, later]);
const rowsOut = text.trim().split('\n');
assert.strictEqual(rowsOut.length, 3);
assert.strictEqual(rowsOut[1].split(',').length, Box.OUT.length);
assert(rowsOut[1].startsWith('0.000,1000,100,16.9,2.300,16.0,80,23,760,13.87,06,,'));
assert(rowsOut[2].startsWith('0.500,3000,'));
assert(rowsOut[2].endsWith(',0.880,0.910,1.800,1.950,,,,,'));

// And the viewer reads it.
const log = L.parse(text);
assert(log && log.n === 2);
assert.strictEqual(log.cols.rpm[1], 3000);
assert.strictEqual(log.cols.fgstat_hex[0], 6);
assert(isNaN(log.cols.gps_kmh[0]) && isNaN(log.cols.lambda_2[0]));
assert.strictEqual(log.cols.lambda_1[0], 1.024);
assert.strictEqual(log.cols.wb2_v[1], 1.95);
const c = L.cells(log, L.GRIDS['916']);
assert(c.cellOf[0] >= 0 && c.total > 0, 'samples should land in map cells without the cell columns');

assert.strictEqual(Box.blend(null, 5, 0.25), 5);
assert.strictEqual(Box.blend(4, 8, 0.25), 5);
assert(isNaN(Box.blend(4, NaN, 0.25)));
assert.strictEqual(Box.fileName(new Date(2026, 11, 11, 8, 5)), '16m_box_20261211_0805.csv');
assert(Buffer.byteLength(html) < 12000, 'page has grown to ' + Buffer.byteLength(html) + ' bytes');
console.log('page: ok (' + Buffer.byteLength(html) + ' bytes)');

// ---- the setup page: the same answers as the box's own rules, case by case
{
  const page = fs.readFileSync(path.join(__dirname, 'setup.html'), 'utf8');
  const js = page.slice(page.indexOf('<script>') + 8, page.lastIndexOf('</script>'));
  const m2 = { exports: {} };
  new Function('module', js)(m2);
  const Setup = m2.exports;
  const { execFileSync } = require('child_process');
  for (const good of ['482915', '135790', '000001', '907214']) assert.strictEqual(Setup.codeProblem(good, good), '', good);
  for (const bad of ['', '12345', '1234567', '12a456', '111111', '123456', '654321', '012345', '987654']) assert(Setup.codeProblem(bad, bad), bad);
  assert(Setup.codeProblem('482915', '482916'), 'a mistyped repeat should be caught');
  for (const good of ['', 'My 916', 'red_one-2']) assert.strictEqual(Setup.nameProblem(good), '', good);
  for (const bad of ['<b>', ' x', 'x ', 'waytoolongforanetworkname', 'café']) assert(Setup.nameProblem(bad), bad);
  assert.strictEqual(Setup.query('482915', 'My 916'), 'code=482915&name=My%20916');
  assert.strictEqual(Setup.query('482915', ''), 'code=482915');
  assert(page.includes('16m-'), 'the page should say what the wifi password will be');
  assert(Buffer.byteLength(page) < 6000);
  console.log('setup page: ok (' + Buffer.byteLength(page) + ' bytes)');
}

// ---- the update page
{
  const page = fs.readFileSync(path.join(__dirname, 'update.html'), 'utf8');
  const js = page.slice(page.indexOf('<script>') + 8, page.lastIndexOf('</script>'));
  const m3 = { exports: {} };
  new Function('module', js)(m3);
  const Update = m3.exports;
  const image = (mark, first = 0xE9) => { const b = Buffer.alloc(150000, 0x31); b[0] = first; b.write(mark, 5000, 'latin1'); return new Uint8Array(b); };
  assert.strictEqual(Update.version(image('16M-BOX-FIRMWARE:0.4;')), '0.4');
  for (const bad of ['', '16M-BOX-FIRMWARE:', '16M-BOX-FIRMWARE:0.4x', '16M-BOX-FIRMWARE:0.4.1;']) assert.strictEqual(Update.version(image(bad)), '', bad);
  assert.strictEqual(Update.version(image('16M-BOX-FIRMWARE:0.4;', 0x3C)), '');
  const old = Update.status('0.4|app0|settled|'), trial = Update.status('0.5|app1|trial|'), fresh = Update.status('0.5|app1|settled|');
  assert.strictEqual(old.refusal, '');
  assert.strictEqual(Update.status('<html>'), null);
  assert.strictEqual(Update.outcome(null, 'app1'), '');
  assert.strictEqual(Update.outcome(trial, 'app1'), '', 'not done until it has settled');
  assert(/running 0\.5/.test(Update.outcome(fresh, 'app1')));
  assert(/went back to 0\.4/.test(Update.outcome(old, 'app1')));
  // The page, the firmware and the checker must agree on the marker.
  const mark = /MARKER = "([^"]+)"/.exec(fs.readFileSync(path.join(__dirname, '../lib/m16box/m16_update.h'), 'utf8'))[1];
  assert(js.includes("'" + mark + "'") && fs.readFileSync(path.join(__dirname, '../src/main.cpp'), 'utf8').includes('"' + mark + '" TEXT(FW_MAJOR_)'));
  const built = path.join(__dirname, '../.pio/build/box/firmware.bin');
  if (fs.existsSync(built)) { const v = Update.version(new Uint8Array(fs.readFileSync(built))); assert(v, 'the build does not carry its marker'); console.log('update page: the built firmware reads as ' + v); }
  console.log('update page: ok (' + Buffer.byteLength(page) + ' bytes)');
}
