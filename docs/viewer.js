// The page: opens a log, then draws the traces, the road map and the fuel map grid, all tied to
// one cursor. Reading and arithmetic live in log.js.
(function () {
  'use strict';
  const Log = window.M16Log, Chip = window.M16Chip, Gear = window.M16Gear;
  const $ = (id) => document.getElementById(id);

  // Road speed and temperature can be shown either way. Logs are always metric; only the display changes.
  const UNITS = [{ key: 'metric', label: 'km/h, °C' }, { key: 'imperial', label: 'mph, °F' }];
  const MPH_PER_KMH = 0.621371;
  const U = {
    imperial: false,
    get speed() { return this.imperial ? 'mph' : 'km/h'; },
    get temp() { return this.imperial ? '°F' : '°C'; },
    kmh(v) { return this.imperial ? v * MPH_PER_KMH : v; },
    get height() { return this.imperial ? 'ft' : 'm'; },
    metres(v) { return this.imperial ? v * 3.28084 : v; },
    degC(v) { return this.imperial ? v * 9 / 5 + 32 : v; },
  };

  const TRACES = [
    { key: 'rpm', label: 'Engine speed', unit: 'rpm', digits: 0, min: 0, max: 11000, redFrom: 10300 },
    { key: 'tps_deg', label: 'Throttle', unit: '°', digits: 1, min: 0, max: 80 },
    // ghost: what a chip's own code makes of the same ride, once it has been run through (see replayRide)
    { key: 'inj_ms', label: 'Injector time', unit: 'ms', digits: 2, min: 0, ghost: 'inj_pred' },
    { key: 'advance_deg', label: 'Spark advance', unit: '°', digits: 1, min: 0, ghost: 'adv_pred' },
    // only in logs from a chip that streams: no stock request returns the vertical cylinder's time
    { key: 'inj_vert_ms', label: 'Injector time, vertical', unit: 'ms', digits: 2, min: 0 },
    // only in logs made through a daughter box with a wideband controller on it
    { key: 'lambda_1', label: 'Lambda 1', unit: 'λ', digits: 2 },
    { key: 'lambda_2', label: 'Lambda 2', unit: 'λ', digits: 2 },
    { key: 'speed_shown', label: 'Road speed', get unit() { return U.speed; }, digits: 0, min: 0 },
    // worked out here from engine speed and road speed, whatever the log's own gear column says
    { key: 'gear_shown', label: 'Gear', unit: '', digits: 0, min: 0, max: 6 },
    // only in logs from a chip with the coil readout (diagnostic extension); read every couple of seconds
    { key: 'coil1_dwell_ms', label: 'Coil 1 dwell', unit: 'ms', digits: 2, min: 0 },
    { key: 'coil2_dwell_ms', label: 'Coil 2 dwell', unit: 'ms', digits: 2, min: 0 },
    // only in logs from a phone with a barometer
    { key: 'height_shown', label: 'Height above start', get unit() { return U.height; }, digits: 0 },
  ];
  const MAP_CHANNELS = [
    { key: 'speed_shown', label: 'Road speed', get unit() { return U.speed; }, digits: 0 },
    { key: 'rpm', label: 'Engine speed', unit: 'rpm', digits: 0 },
    { key: 'tps_deg', label: 'Throttle', unit: '°', digits: 0 },
  ];
  // What the grid can show, by where the numbers come from: the ride, the chip, or one against the other.
  const RIDE = 0, CHIP = 1, AGAINST = 2, PAIR = 3, EDITS = 4;
  const SOURCES = ['Ride', 'Chip', 'Ride against chip', 'Chip against chip', 'Your changes'];
  // which stored table each chip view edits, and the nudges on offer
  const EDITABLE = {
    fuelMs: { table: 'fuel', steps: [{ label: '−5%', percent: -5 }, { label: '−1%', percent: -1 }, { label: '+1%', percent: 1 }, { label: '+5%', percent: 5 }] },
    spark: { table: 'spark', steps: [{ label: '−1°', counts: -2 }, { label: '−0.5°', counts: -1 }, { label: '+0.5°', counts: 1 }, { label: '+1°', counts: 2 }] },
    vertMs: { table: 'vert', steps: [{ label: '−1 step', counts: -1 }, { label: '+1 step', counts: 1 }] },
  };
  const BANDS = [{ key: 'all', label: 'All' }, { key: 'cold', label: 'Cold' }, { key: 'warm', label: 'Warm' }];
  const GRID_MODES = [
    [
      { key: 'seconds', label: 'Time', unit: 's', digits: 1, note: 'square-root scale, so briefly visited cells still show' },
      { key: 'meanInj', label: 'Injector time', unit: 'ms', digits: 2, note: 'average while in the cell' },
      { key: 'meanAdv', label: 'Spark advance', unit: '°', digits: 1, note: 'average while in the cell' },
      { key: 'meanLambda1', label: 'Lambda 1', unit: 'λ', digits: 2, note: 'average wideband reading while in the cell; below 1 is rich' },
      { key: 'meanLambda2', label: 'Lambda 2', unit: 'λ', digits: 2, note: 'average wideband reading while in the cell; below 1 is rich' },
    ],
    [
      { key: 'fuelMs', label: 'Fuel table', unit: 'ms', digits: 2, note: 'injector time from the table alone, before any trim' },
      { key: 'spark', label: 'Spark table', unit: '°', digits: 1, note: 'degrees before top dead centre' },
      { key: 'vertMs', label: 'Vertical offset', unit: 'ms', digits: 2, diverging: true, note: 'vertical cylinder\'s fuel over or under the horizontal\'s' },
    ],
    [
      { key: 'fuelPct', label: 'Fuel', unit: '%', digits: 1, diverging: true, note: 'injector time over or under the table\'s share' },
      { key: 'sparkDiff', label: 'Spark', unit: '°', digits: 1, diverging: true, note: 'logged advance minus the table' },
    ],
    [
      { key: 'fuelPct', label: 'Fuel', unit: '%', digits: 1, diverging: true, note: 'second chip over or under the first' },
      { key: 'sparkDiff', label: 'Spark', unit: '°', digits: 1, diverging: true, note: 'second chip minus the first' },
      { key: 'vertDiff', label: 'Vertical offset', unit: 'ms', digits: 2, diverging: true, note: 'second chip minus the first' },
    ],
    [
      { key: 'fuelPct', label: 'Fuel', unit: '%', digits: 1, diverging: true, note: 'edited over or under the image as opened' },
      { key: 'sparkDiff', label: 'Spark', unit: '°', digits: 1, diverging: true, note: 'edited minus the image as opened' },
      { key: 'vertDiff', label: 'Vertical offset', unit: 'ms', digits: 2, diverging: true, note: 'edited minus the image as opened' },
    ],
  ];

  const GRID_VIEWS = [
    { label: 'Flat', hint: 'Across: engine speed in thousands of rpm. Up: throttle opening in degrees. The ringed cell is where the cursor is.' },
    { label: '3D', hint: 'Height and colour both show the value. Only cells this ride visited are drawn. Drag to turn it, double-click to put it back. The red needle is where the cursor is.' },
  ];

  // One hue, light to dark, for "how much". Reversed on the dark surface so more is still more ink.
  const RAMP_LIGHT = ['#c3d8f0', '#9dbee5', '#6f9fd6', '#467fc3', '#2a62a8', '#17488a', '#0c3168'];
  const RAMP_DARK = ['#27507e', '#2f659f', '#3a7bbb', '#5593d0', '#7baee0', '#a6c8ec', '#d6e6f7'];
  // For "over or under": two hues either side of a neutral grey. Orange, not red, which is the cursor's.
  const DIV_LIGHT = ['#17488a', '#467fc3', '#9dbee5', '#c6c9ce', '#f0b999', '#d9763f', '#a8440f'];
  const DIV_DARK = ['#8fbcea', '#4a86c6', '#2c558a', '#4b4f58', '#8a4f2c', '#c9713a', '#f3ad7f'];
  // The road map is always drawn on light tiles, so its ramp starts further up to stay visible.
  const RAMP_MAP = ['#9cc3ee', '#6fa3df', '#4a84cc', '#2f68b3', '#1c4e95', '#0e3774', '#062552'];

  const state = {
    log: null, name: '',
    summary: null, cells: null, track: [],
    t0: 0, t1: 1, cursor: 0, pinned: false,
    grid: '916', source: RIDE, gridMode: 0, gridView: 0, mapChannel: 0,
    chip: null, chipGrid: null, cmp: null, cmpAny: null, band: 0,
    chipB: null, pair: null, sel: null,
    // editing the first chip: the image as opened, what has been overwritten since, the cells picked on the grid
    orig: null, undo: [], edits: null, picked: new Set(), dirty: false,
  };
  let css = {};
  let map = null, mapLayers = null, mapMarker = null;

  function readCss() {
    const s = getComputedStyle(document.documentElement);
    const v = (n) => s.getPropertyValue(n).trim();
    css = {
      face: v('--face'), ink: v('--ink'), ink2: v('--ink-2'), rule: v('--rule'), needle: v('--needle'),
      mark: v('--mark'), gridLine: v('--grid-line'), emptyCell: v('--empty-cell'), redzone: v('--redzone'),
      dark: window.matchMedia('(prefers-color-scheme: dark)').matches,
    };
  }
  const ramp = () => (css.dark ? RAMP_DARK : RAMP_LIGHT);
  const rampAt = (r, f) => r[Math.max(0, Math.min(r.length - 1, Math.floor(f * r.length)))];

  function clock(t) {
    const s = Math.max(0, t);
    const m = Math.floor(s / 60);
    return m + ':' + String(Math.floor(s - m * 60)).padStart(2, '0');
  }
  const ORDINALS = ['1st', '2nd', '3rd', '4th', '5th', '6th'];
  const num = (v, d) => (v === v && v !== undefined ? v.toFixed(d) : 'none');

  // ------------------------------------------------------------------ loading

  function showError(msg) {
    const e = $('error');
    e.textContent = msg;
    e.hidden = false;
    $('empty').hidden = false;
    $('loaded').hidden = true;
  }

  function open(text, name) {
    const log = Log.parse(text);
    if (!log) {
      showError(name + ' is not a 16M Diag log. A log starts with a line of column names that includes time_s and rpm.');
      return;
    }
    state.log = log; state.name = name;
    state.summary = Log.summary(log);
    state.track = Log.track(log);
    state.terrain = Log.terrain(log);
    state.baro = Log.baro(log);
    state.gears = Gear.analyse(log);
    log.cols.gear_shown = state.gears ? state.gears.gear : undefined;
    state.t0 = log.t[0]; state.t1 = log.t[log.n - 1];
    if (state.t1 <= state.t0) state.t1 = state.t0 + 1;
    state.cursor = 0; state.pinned = false;
    $('error').hidden = true;
    $('empty').hidden = true;
    $('loaded').hidden = false;
    deriveShown();
    fillSummary();
    recomputeCells();
    state.band = 0; state.sel = null; $('wholeBtn').hidden = true;
    recomputeCells();
    if (state.chip) { state.source = sourcesOnOffer().includes(AGAINST) ? AGAINST : RIDE; state.gridMode = 0; }
    showFiles();
    refreshGridControls();
    buildMap();
    drawAll();
  }

  function openFile(file) {
    const reader = new FileReader();
    reader.onload = () => open(String(reader.result), file.name);
    reader.onerror = () => showError('Could not read ' + file.name + '.');
    reader.readAsText(file);
  }

  function fillSummary() {
    const s = state.summary;
    $('sumLength').textContent = clock(s.duration);
    $('sumRunning').textContent = clock(s.running);
    $('sumRows').textContent = s.rows + ', ' + s.rate.toFixed(1) + ' a second';
    $('sumRpm').textContent = num(s.rpm.max, 0) + ' rpm';
    $('sumKmh').textContent = s.kmh.count ? num(U.kmh(s.kmh.max), 0) + ' ' + U.speed : 'no GPS in this log';
    $('sumWater').textContent = s.water.count ? num(U.degC(s.water.min), 0) + ' to ' + num(U.degC(s.water.max), 0) + ' ' + U.temp : 'none';
    $('sumBattery').textContent = s.battery.count ? num(s.battery.min, 1) + ' to ' + num(s.battery.max, 1) + ' V' : 'none';
    // Road speed per 1000 rpm is how riders talk about gearing, so that is what is shown.
    const gr = state.gears && state.gears.ratios.length ? state.gears : null;
    $('sumGearRow').hidden = !gr;
    $('sumGear').textContent = !gr ? '' : gr.ratios.map((r, i) => ORDINALS[i] + ' ' + num(U.kmh(1000 / r), 1)).join(', ') +
      ' ' + U.speed + ' per 1000 rpm, from engine speed against GPS speed' +
      (gr.lag >= 0.2 ? ' (GPS ' + num(gr.lag, 1) + ' s behind)' : '') +
      (gr.ratios.length < 6 ? '. Numbered from the lowest gear this ride used' : '');
    const b = state.baro;
    $('sumBaroRow').hidden = !b;      // only logs from a phone with a barometer have anything to say here
    $('sumBaro').textContent = !b ? ''
      : Math.abs(b.diff) <= 12 ? 'ECU agrees with the phone, ' + num(b.phone, 0) + ' mmHg'
      : 'ECU reads ' + num(Math.abs(b.diff), 0) + ' mmHg ' + (b.diff < 0 ? 'below' : 'above') + ' the phone (' + num(b.ecu, 0) + ' against ' + num(b.phone, 0) + ')';
  }

  const NO_LOG = { n: 0, t: new Float64Array(0), cols: { rpm: new Float64Array(0) } };
  const activeGrid = () => (state.grid === 'chip' && state.chipGrid ? state.chipGrid : Log.GRIDS[state.grid]);
  const degLabel = (v) => String(+v.toFixed(1));

  /** The road speed column in whichever unit is showing. */
  function deriveShown() {
    if (!state.log) return;
    const src = state.log.cols.gps_kmh;
    state.log.cols.speed_shown = src ? src.map((v) => U.kmh(v)) : undefined;
    state.log.cols.height_shown = state.terrain ? state.terrain.height.map((v) => U.metres(v)) : undefined;
  }

  function setUnits(imperial) {
    // the two temperatures typed into "Run this chip" are in the units on show, so they change with them
    const typed = ['runWater', 'runAir'].map((id) => fromShownTemp(parseFloat($(id).value)));
    U.imperial = imperial;
    ['runWater', 'runAir'].forEach((id, k) => { if (typed[k] === typed[k]) $(id).value = Math.round(U.degC(typed[k])); });
    try { localStorage.setItem('m16-units', imperial ? 'imperial' : 'metric'); } catch (e) { /* private browsing: not remembered, still works */ }
    if (!state.log && !state.chip) return;
    deriveShown();
    if (state.log) { fillSummary(); drawTrack(); }
    refreshGridControls();
    refreshRun();
    drawAll();
  }

  function recomputeCells() {
    state.cells = Log.cells(state.log || NO_LOG, activeGrid());
    state.cmp = state.log && state.chip ? Chip.compare(state.log, state.chip, BANDS[state.band].key) : null;
    // whether there is anything to compare at all, whichever temperature band is showing
    state.cmpAny = state.cmp && state.band ? Chip.compare(state.log, state.chip, 'all') : state.cmp;
    state.pair = state.chip && state.chipB ? Chip.diff(state.chip, state.chipB) : null;
    state.edits = state.chip && state.orig ? Chip.diff(state.orig, state.chip) : null;
    fillCellTable();
    refreshRun();
  }

  // ------------------------------------------------------------------ chip image

  function chipError(msg) {
    if ($('loaded').hidden) { showError(msg); return; }
    $('chipError').textContent = msg; $('chipError').hidden = false;
  }

  function openChip(bytes, name) {
    const why = Chip.problem(bytes);
    const chip = why ? null : Chip.parse(bytes, name);
    if (!chip) {
      chipError(name + ' cannot be used as a chip image: ' + (why || 'the fuel map breakpoints are not where 1.6M firmware keeps them') + '.');
      return;
    }
    // the first image opened is the one everything is measured from; the next is set against it
    const second = !!state.chip;
    if (second) state.chipB = chip; else { forgetEdits(); setFirstChip(chip); }
    $('error').hidden = true; $('chipError').hidden = true;
    $('empty').hidden = true; $('loaded').hidden = false;
    recomputeCells();
    const offer = sourcesOnOffer();
    state.source = second && offer.includes(PAIR) ? PAIR : offer.includes(AGAINST) ? AGAINST : CHIP;
    state.gridMode = 0;
    showFiles();
    refreshGridControls();
    readCss();
    if (state.log) { drawTimeline(); drawReadout(); }
    drawGrid();
  }

  function openChipFile(file) {
    const reader = new FileReader();
    reader.onload = () => openChip(new Uint8Array(reader.result), file.name);
    reader.onerror = () => chipError('Could not read ' + file.name + '.');
    reader.readAsArrayBuffer(file);
  }

  function forgetEdits() { state.orig = null; state.undo = []; state.edits = null; state.picked = new Set(); state.dirty = false; }

  function setFirstChip(chip) {
    state.chip = chip;
    state.chipGrid = { rpm: chip.rpm, deg: chip.deg, lookup: chip.lookup };
    state.grid = 'chip';
  }

  function afterChipChange() {
    $('chipError').hidden = true;
    recomputeCells(); showFiles(); refreshGridControls(); drawAll();
  }

  function closeChip() {
    forgetEdits();
    if (state.chipB) { setFirstChip(state.chipB); state.chipB = null; afterChipChange(); return; }
    state.chip = null; state.chipGrid = null; state.cmp = null; state.cmpAny = null; state.pair = null;
    state.grid = '916'; state.source = RIDE; state.gridMode = 0;
    if (!state.log) { $('chipError').hidden = true; $('loaded').hidden = true; $('empty').hidden = false; showFiles(); return; }
    afterChipChange();
  }

  function closeSecondChip() { state.chipB = null; afterChipChange(); }

  function swapChips() {
    const first = state.chip;
    forgetEdits();
    setFirstChip(state.chipB); state.chipB = first;
    afterChipChange();
  }

  function showFiles() {
    const names = [state.log ? state.name : null, state.chip ? state.chip.name : null, state.chipB ? state.chipB.name : null].filter(Boolean);
    $('chipBtn').textContent = state.chip ? 'Open a second chip image' : 'Open a chip image';
    $('fileName').textContent = names.length ? names.join(' with ') : 'No log open';
    $('loaded').classList.toggle('chiponly', !state.log && !!state.chip);
  }

  const anyValue = (set, key) => !!set && set[key].some((v) => v === v);
  const modesOnOffer = (src) => GRID_MODES[src].filter((m) =>
    src === CHIP ? !!state.chip[m.key] : src === AGAINST ? anyValue(state.cmpAny, m.key) : src === PAIR ? anyValue(state.pair, m.key)
      : src === EDITS ? !!state.edits && state.edits[{ fuelPct: 'fuelChanged', sparkDiff: 'sparkChanged', vertDiff: 'vertChanged' }[m.key]] > 0
      // lambda only where the log has a wideband in it
      : m.key === 'meanLambda1' || m.key === 'meanLambda2' ? anyValue(state.cells, m.key) : true);
  const valuesFor = (key) =>
    (state.source === CHIP ? state.chip : state.source === AGAINST ? state.cmp : state.source === PAIR ? state.pair : state.source === EDITS ? state.edits : state.cells)[key];
  function sourcesOnOffer() {
    const out = [];
    if (state.log) out.push(RIDE);
    if (state.chip && modesOnOffer(CHIP).length) out.push(CHIP);
    if (state.log && state.chip && modesOnOffer(AGAINST).length) out.push(AGAINST);
    if (state.chip && state.chipB && modesOnOffer(PAIR).length) out.push(PAIR);
    if (state.chip && state.orig && modesOnOffer(EDITS).length) out.push(EDITS);
    return out;
  }

  /** Rebuilds the grid panel's switches for whatever is open now. */
  function refreshGridControls() {
    const offer = sourcesOnOffer();
    if (!offer.includes(state.source)) { state.source = offer[0] === undefined ? RIDE : offer[0]; state.gridMode = 0; }
    const box = $('sourceChips');
    box.hidden = offer.length < 2;
    chips(box, offer.map((id) => ({ label: SOURCES[id] })), () => offer.indexOf(state.source), (i) => {
      state.source = offer[i]; state.gridMode = 0;
      // the chip's tables only make sense on the chip's own breakpoints
      if (state.source !== RIDE && state.grid !== 'chip') { state.grid = 'chip'; recomputeCells(); if (state.log) drawReadout(); }
      refreshGridControls(); drawGrid();
    });
    const modes = offer.length ? modesOnOffer(state.source) : [];
    if (state.gridMode >= modes.length) state.gridMode = 0;
    chips($('gridChips'), modes, () => state.gridMode, (i) => { state.gridMode = i; drawGrid(); });
    const bands = $('bandChips');
    bands.hidden = !(state.source === AGAINST && state.log.cols.water_c);
    if (bands.hidden && state.band) { state.band = 0; recomputeCells(); }
    chips(bands, BANDS, () => state.band, (i) => { state.band = i; recomputeCells(); drawGrid(); });

    const sel = $('gridSelect');
    [...sel.options].filter((o) => o.value === 'chip').forEach((o) => o.remove());
    if (state.chip) sel.add(new Option('from ' + state.chip.name, 'chip'), 0);
    sel.value = state.grid;
    fillTempTables();
    $('chipDrop').hidden = !state.chip;
    $('chipDrop').textContent = state.chipB ? 'Close the first chip' : 'Close the chip image';
    $('chipSwap').hidden = $('chipBDrop').hidden = !state.chipB;
    const line = $('chipLine');
    line.hidden = !state.chip;
    if (state.chip) {
      const about = (c) => {
        const found = [c.fuel ? 'fuel' : null, c.spark ? 'spark' : null].filter(Boolean);
        return c.name + ': ' + c.size / 1024 + 'K image, ' +
          (found.length ? found.join(' and ') + ' table' + (found.length > 1 ? 's' : '') + ' read' : 'breakpoints read, but no table passed the sanity check') +
          (c.shift ? ', layout shifted ' + (c.shift > 0 ? '+' : '') + c.shift + ' bytes from the 996 firmware' : '') +
          '. Its checksum ' + (c === state.chip && state.orig ? 'as opened ' : '') + ((c === state.chip && state.orig ? state.orig : c).checksumOk ? 'agrees with its contents.' : 'does not agree with its contents, which is usual for an edited chip and a warning sign for a stock one.');
      };
      line.textContent = state.chipB
        ? 'First chip, which the grid and the ride are measured against. ' + about(state.chip) + ' Second chip. ' + about(state.chipB)
        : about(state.chip);
    }
  }

  // ------------------------------------------------------------------ traces

  const PAD = { left: 58, right: 12, top: 4, bottom: 26, gap: 12 };

  function activeTraces() {
    return TRACES.filter((tr) => state.log.cols[tr.key] && Log.range(state.log.cols[tr.key]).count > 0);
  }

  function setupCanvas(canvas) {
    const dpr = window.devicePixelRatio || 1;
    const w = canvas.clientWidth, h = canvas.clientHeight;
    if (canvas.width !== Math.round(w * dpr) || canvas.height !== Math.round(h * dpr)) {
      canvas.width = Math.round(w * dpr);
      canvas.height = Math.round(h * dpr);
    }
    const g = canvas.getContext('2d');
    g.setTransform(dpr, 0, 0, dpr, 0, 0);
    g.clearRect(0, 0, w, h);
    return { g, w, h };
  }

  const xOf = (t, w) => PAD.left + ((t - state.t0) / (state.t1 - state.t0)) * (w - PAD.left - PAD.right);
  const tOf = (x, w) => state.t0 + ((x - PAD.left) / (w - PAD.left - PAD.right)) * (state.t1 - state.t0);

  function niceStep(span, target) {
    const steps = [0.5, 1, 2, 5, 10, 15, 30, 60, 120, 300, 600];
    for (const s of steps) if (span / s <= target) return s;
    return 1200;
  }

  function drawTimeline() {
    const log = state.log;
    const { g, w, h } = setupCanvas($('timeline'));
    const traces = activeTraces();
    const plotW = w - PAD.left - PAD.right;
    const panelH = (h - PAD.top - PAD.bottom - PAD.gap * (traces.length - 1)) / traces.length;
    const i0 = Log.indexAt(log, state.t0), i1 = Math.min(log.n - 1, Log.indexAt(log, state.t1) + 1);
    g.font = '13px Barlow, system-ui, sans-serif';
    g.textBaseline = 'middle';

    traces.forEach((tr, k) => {
      const top = PAD.top + k * (panelH + PAD.gap);
      const a = log.cols[tr.key];
      const r = Log.range(a);
      const ghosts = tr.ghost ? [log.cols[tr.ghost], log.cols[tr.ghost + '_b']].filter(Boolean) : [];
      for (const gh of ghosts) { const gr = Log.range(gh); if (gr.count) { r.min = Math.min(r.min, gr.min); r.max = Math.max(r.max, gr.max); } }
      const lo = tr.min !== undefined ? tr.min : r.min;
      let hi = tr.max !== undefined ? tr.max : r.max;
      if (!(hi > lo)) hi = lo + 1;
      if (tr.max === undefined) hi = lo + (hi - lo) * 1.08;
      const yOf = (v) => top + panelH - ((v - lo) / (hi - lo)) * panelH;
      tr._yOf = yOf; tr._top = top;

      // the red zone, as on the tachometer face
      if (tr.redFrom !== undefined && tr.redFrom < hi) {
        g.fillStyle = css.redzone;
        g.fillRect(PAD.left, top, plotW, yOf(tr.redFrom) - top);
      }
      // quiet horizontal rules and their values
      g.strokeStyle = css.gridLine; g.lineWidth = 1; g.fillStyle = css.ink2; g.textAlign = 'right';
      for (const f of [0, 0.5, 1]) {
        const v = lo + (hi - lo) * f;
        const y = Math.round(yOf(v)) + 0.5;
        g.beginPath(); g.moveTo(PAD.left, y); g.lineTo(w - PAD.right, y); g.stroke();
        g.fillText(v.toFixed(hi - lo < 20 && tr.digits > 0 ? 1 : 0), PAD.left - 8, Math.min(top + panelH - 7, Math.max(top + 7, y)));
      }
      // the trace, reduced to one min-max stroke per pixel so long rides stay honest and fast
      g.save();
      g.beginPath(); g.rect(PAD.left, top - 1, plotW, panelH + 2); g.clip();
      g.strokeStyle = css.ink; g.lineWidth = 1.6; g.lineJoin = 'round';
      g.beginPath();
      let started = false, col = -1, cmin = 0, cmax = 0, clast = 0;
      const flush = () => {
        if (col < 0) return;
        const x = PAD.left + col + 0.5;
        if (!started) { g.moveTo(x, yOf(cmin)); started = true; } else g.lineTo(x, yOf(cmin));
        if (cmax !== cmin) g.lineTo(x, yOf(cmax));
        g.lineTo(x, yOf(clast));
      };
      for (let i = i0; i <= i1; i++) {
        const v = a[i];
        if (v !== v) { flush(); col = -1; started = false; continue; }
        const c = Math.floor(xOf(log.t[i], w) - PAD.left);
        if (c !== col) { flush(); col = c; cmin = cmax = v; } else { if (v < cmin) cmin = v; if (v > cmax) cmax = v; }
        clast = v;
      }
      flush();
      g.stroke();
      // a chip's prediction over the top, in the needle's colour; a second chip's as a broken line
      ghosts.forEach((gh, gi) => {
        g.strokeStyle = css.needle; g.lineWidth = 1.2; g.globalAlpha = 0.9; g.setLineDash(gi ? [5, 4] : []);
        g.beginPath();
        let pen = false;
        for (let i = i0; i <= i1; i++) {
          const v = gh[i];
          if (v !== v) { pen = false; continue; }
          const x = xOf(log.t[i], w), y = yOf(v);
          if (pen) g.lineTo(x, y); else { g.moveTo(x, y); pen = true; }
        }
        g.stroke(); g.setLineDash([]); g.globalAlpha = 1;
      });
      g.restore();
      // name of the trace, top left, in text colour
      g.fillStyle = css.ink; g.textAlign = 'left';
      g.font = '500 13px Barlow, system-ui, sans-serif';
      const name = tr.label + (tr.unit ? ', ' + tr.unit : '') + (ghosts.length ? '   (red: the chip\'s own code)' : '');
      const tw = g.measureText(name).width;
      g.fillStyle = css.face; g.globalAlpha = 0.85; g.fillRect(PAD.left + 4, top + 2, tw + 8, 18); g.globalAlpha = 1;
      g.fillStyle = css.ink; g.fillText(name, PAD.left + 8, top + 11);
      g.font = '13px Barlow, system-ui, sans-serif';
    });

    // time axis
    const step = niceStep(state.t1 - state.t0, plotW / 90);
    g.fillStyle = css.ink2; g.textAlign = 'center'; g.strokeStyle = css.rule;
    for (let t = Math.ceil(state.t0 / step) * step; t <= state.t1 + 1e-9; t += step) {
      const x = Math.round(xOf(t, w)) + 0.5;
      g.beginPath(); g.moveTo(x, h - PAD.bottom); g.lineTo(x, h - PAD.bottom + 5); g.stroke();
      g.fillText(step < 1 ? t.toFixed(1) + ' s' : clock(t), x, h - PAD.bottom + 15);
    }

    // the cursor: one red needle through every panel, with a ringed dot on each trace
    const tc = log.t[state.cursor];
    if (tc >= state.t0 && tc <= state.t1) {
      const x = xOf(tc, w);
      g.strokeStyle = css.needle; g.lineWidth = state.pinned ? 2 : 1.25;
      g.beginPath(); g.moveTo(x, PAD.top); g.lineTo(x, h - PAD.bottom); g.stroke();
      traces.forEach((tr) => {
        const v = log.cols[tr.key][state.cursor];
        if (v !== v) return;
        g.beginPath(); g.arc(x, tr._yOf(v), 5.5, 0, Math.PI * 2); g.fillStyle = css.face; g.fill();
        g.beginPath(); g.arc(x, tr._yOf(v), 3.5, 0, Math.PI * 2); g.fillStyle = css.needle; g.fill();
      });
    }
  }

  function drawReadout() {
    const log = state.log, i = state.cursor, c = log.cols;
    const grid = activeGrid();
    const items = [['Time', clock(log.t[i]) + ' <small>' + (log.t[i] % 1).toFixed(2).slice(1) + '</small>']];
    for (const tr of activeTraces()) {
      items.push([tr.label, tr.key === 'gear_shown' && c[tr.key][i] !== c[tr.key][i] ? '–' : num(c[tr.key][i], tr.digits) + ' <small>' + tr.unit + '</small>']);
      const gh = tr.ghost && c[tr.ghost], ghB = tr.ghost && c[tr.ghost + '_b'];
      if (gh && gh[i] === gh[i]) items.push([tr.label + ', chip\'s code', num(gh[i], tr.digits) + ' <small>' + tr.unit + '</small>' + (ghB && ghB[i] === ghB[i] ? ' <small>and</small> ' + num(ghB[i], tr.digits) : '')]);
    }
    if (c.rpm_per_kmh && c.rpm_per_kmh[i] === c.rpm_per_kmh[i]) items.push(['Engine speed per ' + U.speed, num(c.rpm_per_kmh[i] / U.kmh(1), 1)]);
    if (c.water_c) items.push(['Water', num(U.degC(c.water_c[i]), 0) + ' <small>' + U.temp + '</small>']);
    if (c.air_c && c.air_c[i] === c.air_c[i]) items.push(['Air', num(U.degC(c.air_c[i]), 0) + ' <small>' + U.temp + '</small>']);
    if (c.battery_v) items.push(['Battery', num(c.battery_v[i], 2) + ' <small>V</small>']);
    if (state.terrain && state.terrain.grade[i] === state.terrain.grade[i]) items.push(['Gradient', (state.terrain.grade[i] > 0 ? '+' : '') + num(state.terrain.grade[i], 1) + ' <small>%</small>']);
    if (c.baro_mmhg && c.baro_mmhg[i] === c.baro_mmhg[i]) items.push(['Barometer', num(c.baro_mmhg[i], 0) + (c.phone_baro_mmhg && c.phone_baro_mmhg[i] === c.phone_baro_mmhg[i] ? ' <small>ECU,</small> ' + num(c.phone_baro_mmhg[i], 0) + ' <small>phone, mmHg</small>' : ' <small>mmHg</small>')]);
    const cell = state.cells.cellOf[i];
    items.push(['Map cell', cell < 0 ? 'engine stopped' : grid.rpm[cell % 16] + ' <small>rpm</small> ' + degLabel(grid.deg[cell >> 4]) + '<small>°</small>']);
    $('readout').innerHTML = items.map(([k, v]) => '<div><dt>' + k + '</dt><dd>' + v + '</dd></div>').join('');
  }

  function setCursor(i, pin) {
    state.cursor = Math.max(0, Math.min(state.log.n - 1, i));
    if (pin !== undefined) state.pinned = pin;
    drawTimeline(); drawReadout(); drawGrid(); moveMarker();
  }

  function clampView(t0, t1) {
    const a = state.log.t[0], b = Math.max(a + 1, state.log.t[state.log.n - 1]);
    let span = Math.max(1, Math.min(b - a, t1 - t0));
    if (t0 < a) t0 = a;
    if (t0 + span > b) t0 = b - span;
    state.t0 = t0; state.t1 = t0 + span;
  }

  function wireTimeline() {
    const cv = $('timeline');
    let drag = null;
    const plotX = (x) => Math.max(PAD.left, Math.min(cv.clientWidth - PAD.right, x));
    // the stretch being dragged out, drawn over the traces
    const drawSelection = () => {
      if (!state.sel) return;
      const g = cv.getContext('2d'), a = Math.min(state.sel.x0, state.sel.x1), b = Math.max(state.sel.x0, state.sel.x1);
      const top = PAD.top, bottom = cv.clientHeight - PAD.bottom;
      g.save();
      g.globalAlpha = 0.14; g.fillStyle = css.ink; g.fillRect(a, top, b - a, bottom - top);
      g.globalAlpha = 1; g.strokeStyle = css.ink; g.lineWidth = 1;
      g.beginPath(); g.moveTo(a + 0.5, top); g.lineTo(a + 0.5, bottom); g.moveTo(b - 0.5, top); g.lineTo(b - 0.5, bottom); g.stroke();
      g.font = '500 12px Barlow, system-ui, sans-serif'; g.fillStyle = css.ink; g.textBaseline = 'top'; g.textAlign = 'center';
      const secs = Math.abs(tOf(b, cv.clientWidth) - tOf(a, cv.clientWidth));
      if (b - a > 44) g.fillText(secs < 60 ? secs.toFixed(1) + ' s' : clock(secs), (a + b) / 2, top + 4);
      g.restore();
    };
    const showWhole = () => { $('wholeBtn').hidden = !state.log || (state.t0 <= state.log.t[0] + 1e-6 && state.t1 >= state.log.t[state.log.n - 1] - 1e-6); };
    const wholeRide = () => {
      if (!state.log) return;
      state.t0 = state.log.t[0]; state.t1 = Math.max(state.t0 + 1, state.log.t[state.log.n - 1]);
      drawTimeline(); showWhole();
    };
    $('wholeBtn').addEventListener('click', wholeRide);
    cv.addEventListener('pointerdown', (e) => {
      if (!state.log) return;
      cv.setPointerCapture(e.pointerId);
      // shift, or any button but the main one, slides the view; a plain drag marks out a stretch to zoom into
      drag = { x: e.offsetX, t0: state.t0, t1: state.t1, moved: false, slide: e.shiftKey || e.button !== 0 };
    });
    cv.addEventListener('pointermove', (e) => {
      if (!state.log) return;
      if (drag) {
        const dx = e.offsetX - drag.x;
        if (Math.abs(dx) > 4) drag.moved = true;
        if (drag.moved && drag.slide) {
          const dt = (dx / (cv.clientWidth - PAD.left - PAD.right)) * (drag.t1 - drag.t0);
          clampView(drag.t0 - dt, drag.t1 - dt);
          drawTimeline();
        } else if (drag.moved) {
          state.sel = { x0: plotX(drag.x), x1: plotX(e.offsetX) };
          drawTimeline(); drawSelection();
        }
      } else if (!state.pinned) {
        setCursor(Log.indexAt(state.log, tOf(e.offsetX, cv.clientWidth)));
      }
    });
    cv.addEventListener('pointerup', (e) => {
      if (drag && !drag.moved && state.log) {
        const i = Log.indexAt(state.log, tOf(e.offsetX, cv.clientWidth));
        // a click holds the cursor where it is; a second click lets it follow the pointer again
        setCursor(i, !state.pinned);
      } else if (drag && state.sel) {
        const a = tOf(Math.min(state.sel.x0, state.sel.x1), cv.clientWidth), b = tOf(Math.max(state.sel.x0, state.sel.x1), cv.clientWidth);
        state.sel = null;
        if (b - a > 0) clampView(a, b);
        drawTimeline();
      }
      drag = null; showWhole();
    });
    cv.addEventListener('pointercancel', () => { drag = null; state.sel = null; drawTimeline(); });
    window.addEventListener('keydown', (e) => { if (e.key === 'Escape' && drag) { drag = null; state.sel = null; drawTimeline(); } });
    cv.addEventListener('wheel', (e) => {
      if (!state.log) return;
      e.preventDefault();
      const t = tOf(e.offsetX, cv.clientWidth);
      const k = e.deltaY > 0 ? 1.25 : 0.8;
      clampView(t - (t - state.t0) * k, t + (state.t1 - t) * k);
      drawTimeline(); showWhole();
    }, { passive: false });
    cv.addEventListener('dblclick', wholeRide);
    cv.addEventListener('keydown', (e) => {
      if (!state.log || (e.key !== 'ArrowLeft' && e.key !== 'ArrowRight')) return;
      e.preventDefault();
      const step = (e.shiftKey ? 15 : 1) * (e.key === 'ArrowLeft' ? -1 : 1);
      const i = Math.max(0, Math.min(state.log.n - 1, state.cursor + step));
      const t = state.log.t[i], span = state.t1 - state.t0;
      if (t < state.t0) clampView(t, t + span);
      if (t > state.t1) clampView(t - span, t);
      setCursor(i, true);
    });
  }

  // ------------------------------------------------------------------ road map

  function buildMap() {
    const box = $('map');
    if (map) { map.remove(); map = null; }
    box.innerHTML = '';
    if (state.track.length < 2) {
      box.innerHTML = '<p class="nogps">This log has no GPS positions, so there is no road to draw. ' +
        'Allow location when the app asks and the next recording will have them.</p>';
      $('mapLegend').innerHTML = ''; $('mapHint').hidden = true;
      return;
    }
    $('mapHint').hidden = false;
    map = L.map(box, { zoomSnap: 0.25 });
    L.tileLayer('https://tile.openstreetmap.org/{z}/{x}/{y}.png', {
      maxZoom: 19, attribution: '&copy; <a href="https://www.openstreetmap.org/copyright">OpenStreetMap</a> contributors',
    }).addTo(map);
    mapLayers = L.layerGroup().addTo(map);
    const pts = state.track.map((p) => [p.lat, p.lon]);
    map.fitBounds(L.latLngBounds(pts).pad(0.08));
    map.on('click', (e) => {
      // nearest recorded position to where the map was clicked
      const k = Math.cos((e.latlng.lat * Math.PI) / 180);
      let best = 0, bd = Infinity;
      for (let j = 0; j < state.track.length; j++) {
        const p = state.track[j];
        const d = (p.lat - e.latlng.lat) ** 2 + ((p.lon - e.latlng.lng) * k) ** 2;
        if (d < bd) { bd = d; best = j; }
      }
      const i = state.track[best].i;
      const span = state.t1 - state.t0, t = state.log.t[i];
      if (t < state.t0 || t > state.t1) clampView(t - span / 2, t + span / 2);
      setCursor(i, true);
    });
    drawTrack();
  }

  function drawTrack() {
    if (!map) return;
    const ch = MAP_CHANNELS[state.mapChannel];
    const a = state.log.cols[ch.key];
    const r = Log.range(a);
    const lo = ch.key === 'rpm' ? Math.min(1000, r.min) : 0;
    const hi = r.max > lo ? r.max : lo + 1;
    mapLayers.clearLayers();
    mapMarker = null;
    const all = state.track.map((p) => [p.lat, p.lon]);
    // a pale casing under the colour keeps the track readable on any tile
    L.polyline(all, { color: '#ffffff', weight: 8, opacity: 0.9, interactive: false }).addTo(mapLayers);
    const bucket = (p) => {
      const v = a[p.i];
      return v === v ? Math.max(0, Math.min(RAMP_MAP.length - 1, Math.floor(((v - lo) / (hi - lo)) * RAMP_MAP.length))) : 0;
    };
    let run = [], b = bucket(state.track[0]);
    const flush = () => { if (run.length > 1) L.polyline(run, { color: RAMP_MAP[b], weight: 4.5, opacity: 1, interactive: false, lineCap: 'round' }).addTo(mapLayers); };
    for (const p of state.track) {
      run.push([p.lat, p.lon]);
      const pb = bucket(p);
      if (pb !== b) { flush(); run = [[p.lat, p.lon]]; b = pb; }
    }
    flush();
    $('mapLegend').innerHTML = '<span>' + num(lo, ch.digits) + '</span><span class="bar" style="background:linear-gradient(90deg,' +
      RAMP_MAP.join(',') + ')"></span><span>' + num(hi, ch.digits) + ' ' + ch.unit + '</span>';
    moveMarker();
  }

  function moveMarker() {
    if (!map || !state.track.length) return;
    // the last GPS position at or before the cursor
    let lo = 0, hi = state.track.length - 1;
    while (lo < hi) { const m = (lo + hi + 1) >> 1; if (state.track[m].i <= state.cursor) lo = m; else hi = m - 1; }
    const p = state.track[lo];
    if (!mapMarker) {
      mapMarker = L.circleMarker([p.lat, p.lon], { radius: 7, color: '#ffffff', weight: 2.5, fillColor: '#d2201f', fillOpacity: 1, interactive: false }).addTo(mapLayers);
    } else mapMarker.setLatLng([p.lat, p.lon]);
  }

  // ------------------------------------------------------------------ grid

  const GP = { left: 40, right: 4, top: 4, bottom: 24 };

  function gridGeometry(w, h) {
    return { cw: (w - GP.left - GP.right) / 16, ch: (h - GP.top - GP.bottom) / 16 };
  }

  function gridScale() {
    const mode = modesOnOffer(state.source)[state.gridMode];
    const a = valuesFor(mode.key);
    if (mode.diverging) {
      let m = 0;
      for (let k = 0; k < a.length; k++) if (a[k] === a[k] && Math.abs(a[k]) > m) m = Math.abs(a[k]);
      if (!(m > 0)) m = 1;
      return { mode, a, lo: -m, hi: m, frac: (v) => (v + m) / (2 * m), ramp: css.dark ? DIV_DARK : DIV_LIGHT };
    }
    let lo = Infinity, hi = -Infinity;
    for (let k = 0; k < a.length; k++) {
      const v = a[k];
      if (v !== v || (mode.key === 'seconds' && v <= 0)) continue;
      if (v < lo) lo = v; if (v > hi) hi = v;
    }
    if (!(hi > lo)) { if (hi === -Infinity) { lo = 0; hi = 1; } else lo = Math.min(lo, hi - 1e-6); }
    const frac = (v) => {
      if (mode.key === 'seconds') return Math.sqrt(Math.max(0, v) / hi);
      return (v - lo) / (hi - lo);
    };
    return { mode, a, lo: mode.key === 'seconds' ? 0 : lo, hi, frac, ramp: ramp() };
  }

  function drawGrid() {
    if (!state.cells || !(state.log || state.chip)) return;
    const solid = state.gridView === 1;
    $('grid').hidden = solid; $('surface').hidden = !solid;
    $('gridHint').textContent = GRID_VIEWS[state.gridView].hint.replace('Only cells this ride visited are drawn. ', state.source === CHIP || state.source === PAIR || state.source === EDITS ? '' : 'Only cells this ride visited are drawn. ')
      .replace(/ The (ringed cell|red needle) is where the cursor is\./, state.log ? '$&' : '');
    writeGridNote();
    refreshEditBar();
    const sc = solid ? drawSurface() : drawFlat();
    $('gridLegend').innerHTML = '<span>' + num(sc.lo, sc.mode.digits) + '</span><span class="bar" style="background:linear-gradient(90deg,' +
      sc.ramp.join(',') + ')"></span><span>' + num(sc.hi, sc.mode.digits) + ' ' + sc.mode.unit + '</span><span>(' + sc.mode.note +
      ((state.source === CHIP || state.source === PAIR || state.source === EDITS) && state.log ? '; dots mark the cells this ride used' : '') + ')</span>';
  }

  function drawFlat() {
    const { g, w, h } = setupCanvas($('grid'));
    const { cw, ch } = gridGeometry(w, h);
    const grid = activeGrid();
    const sc = gridScale();
    const r = sc.ramp;
    for (let t = 0; t < 16; t++) for (let rp = 0; rp < 16; rp++) {
      const v = sc.a[t * 16 + rp];
      const has = v === v && !(sc.mode.key === 'seconds' && v <= 0);
      g.fillStyle = has ? rampAt(r, Math.min(0.999, sc.frac(v))) : css.emptyCell;
      // 2px of surface between cells
      g.fillRect(GP.left + rp * cw + 1, GP.top + (15 - t) * ch + 1, cw - 2, ch - 2);
    }
    g.font = '12px Barlow, system-ui, sans-serif'; g.fillStyle = css.ink2; g.textBaseline = 'middle';
    g.textAlign = 'right';
    for (let t = 0; t < 16; t++) g.fillText(degLabel(grid.deg[t]), GP.left - 6, GP.top + (15 - t) * ch + ch / 2);
    g.textAlign = 'center';
    for (let rp = 0; rp < 16; rp += 2) g.fillText((grid.rpm[rp] / 1000).toFixed(grid.rpm[rp] % 1000 ? 1 : 0), GP.left + rp * cw + cw / 2, h - GP.bottom + 12);
    drawPicked(g, cw, ch);
    if (state.source === CHIP || state.source === PAIR || state.source === EDITS) usedDots(g, (k) => ({ x: GP.left + (k % 16) * cw + cw / 2, y: GP.top + (15 - (k >> 4)) * ch + ch / 2 }));
    // where the cursor is: a yellow ring with a dark edge, readable on any cell colour
    const cell = state.cells.cellOf[state.cursor];
    if (cell >= 0) {
      const x = GP.left + (cell % 16) * cw, y = GP.top + (15 - (cell >> 4)) * ch;
      g.lineWidth = 4.5; g.strokeStyle = css.ink; g.strokeRect(x + 0.5, y + 0.5, cw - 1, ch - 1);
      g.lineWidth = 2.5; g.strokeStyle = css.mark; g.strokeRect(x + 0.5, y + 0.5, cw - 1, ch - 1);
    }
    return sc;
  }

  /** A dot on every cell the ride spent time in, for reading a chip table against where you actually ride. */
  function usedDots(g, where) {
    if (!state.log) return;
    for (let k = 0; k < 256; k++) {
      if (!state.cells.count[k]) continue;
      const p = where(k);
      if (!p) continue;
      g.beginPath(); g.arc(p.x, p.y, 2.6, 0, 6.2832);
      g.fillStyle = css.ink; g.fill();
      g.lineWidth = 1; g.strokeStyle = css.face; g.stroke();
    }
  }

  const signed = (v, d) => (v === v ? (v > 0 ? '+' : '') + v.toFixed(d) : 'too few samples');

  function cellTip(k) {
    const grid = activeGrid(), c = state.cells, chip = state.grid === 'chip' ? state.chip : null, lines = [];
    if (state.log) {
      lines.push(c.count[k]
        ? num(c.seconds[k], 1) + ' s here, ' + num((100 * c.seconds[k]) / (c.total || 1), 1) + '% of the ride<br>injector ' +
          num(c.meanInj[k], 2) + ' ms, advance ' + num(c.meanAdv[k], 1) + '°'
        : 'not visited in this log');
    }
    if (chip && (chip.fuel || chip.spark)) {
      lines.push((state.pair ? 'first chip: ' : 'table: ') + [chip.fuel ? 'fuel ' + chip.fuel[k] + (chip.fuelMs ? ' (' + num(chip.fuelMs[k], 2) + ' ms)' : '') : null,
        chip.spark ? 'spark ' + num(chip.spark[k], 1) + '°' : null, chip.vertMs ? 'vertical ' + signed(chip.vertMs[k], 2) + ' ms' : null].filter(Boolean).join(', '));
    }
    if (chip && state.orig && state.edits) {
      const e = state.edits, bits = [e.fuelB && Math.abs(e.fuelDelta[k]) >= 0.5 ? 'fuel was ' + state.orig.raw.fuel[k] : null,
        e.sparkB && Math.abs(e.sparkDiff[k]) >= 0.25 ? 'spark was ' + num(state.orig.spark[k], 1) + '°' : null,
        Math.abs(e.vertDiff[k]) >= 0.005 ? 'vertical was ' + signed(state.orig.vertMs[k], 2) + ' ms' : null].filter(Boolean);
      if (bits.length) lines.push('as opened: ' + bits.join(', '));
    }
    if (chip && state.pair) {
      const p = state.pair, b = state.chipB;
      lines.push('second chip: ' + [p.fuelB ? 'fuel ' + num(p.fuelB[k], p.sameAxes ? 0 : 1) : null, p.sparkB ? 'spark ' + num(p.sparkB[k], 1) + '°' : null].filter(Boolean).join(', '));
      lines.push('change: ' + [p.fuelB ? 'fuel ' + signed(p.fuelPct[k], 1) + '%' : null, p.sparkB ? 'spark ' + signed(p.sparkDiff[k], 1) + '°' : null].filter(Boolean).join(', '));
    }
    if (chip && state.cmp && c.count[k]) {
      const fp = state.cmp.fuelPct[k], sd = state.cmp.sparkDiff[k];
      lines.push('ride against the ' + (state.pair ? 'first chip' : 'table') + (state.band ? ', ' + BANDS[state.band].key : '') + ': fuel ' + signed(fp, 1) + (fp === fp ? '%' : '') + ', spark ' + signed(sd, 1) + (sd === sd ? '°' : ''));
    }
    return '<b>' + grid.rpm[k % 16] + ' rpm, ' + degLabel(grid.deg[k >> 4]) + '° throttle</b><br>' + lines.join('<br>');
  }

  /** The chip's two temperature tables, which have no place on an rpm and throttle grid. */
  function fillTempTables() {
    const box = $('tempDetails'), a = state.chip, b = state.chipB;
    box.hidden = !(a && a.tempC && (a.warmup || a.start));
    if (box.hidden) return;
    const cols = a.start ? [0, 2, 4, 6, 8] : [];
    const both = (x, y, d) => (y === undefined || y === null || Math.abs(x - y) < 0.005 ? '×' + x.toFixed(d) : '×' + x.toFixed(d) + ' → ×' + y.toFixed(d));
    $('tempHead').innerHTML = '<th scope="col">Water</th>' + (a.warmup ? '<th scope="col">Warm-up</th>' : '') +
      cols.map((c, i) => '<th scope="col">' + (i ? 'Start, ' + a.start.counts[c] + ' left' : 'Start, at first') + '</th>').join('');
    $('tempBody').innerHTML = a.tempC.map((t, r) => (t < -35 ? '' : '<tr><td>' + Math.round(U.degC(t)) + ' ' + U.temp + '</td>' +
      (a.warmup ? '<td>' + both(a.warmup[r], b && b.warmup ? b.warmup[r] : null, 2) + '</td>' : '') +
      cols.map((c) => '<td>' + both(a.start.table[r][c], b && b.start ? b.start.table[r][c] : null, 2) + '</td>').join('') + '</tr>')).join('');
    $('tempHint').textContent = 'Multipliers on fuel; ×1.00 is no change. ' +
      (a.start ? 'Start enrichment runs down a countdown that begins near ' + a.start.counts[0] + ' when the engine fires and drops by one each time the ECU measures engine speed, about once per crank revolution. ' : '') +
      (b ? 'Where the second chip differs, both are shown, first → second.' : '');
  }

  // ------------------------------------------------------------------ editing the chip's tables

  const editing = () => {
    if (state.source !== CHIP || !state.chip) return null;
    const mode = modesOnOffer(CHIP)[state.gridMode], e = mode && EDITABLE[mode.key];
    return e && state.chip.addr[e.table] !== null ? e : null;
  };

  function drawPicked(g, cw, ch) {
    if (!editing() || !state.picked.size) return;
    g.lineWidth = 2; g.strokeStyle = css.ink;
    state.picked.forEach((k) => g.strokeRect(GP.left + (k % 16) * cw + 2, GP.top + (15 - (k >> 4)) * ch + 2, cw - 4, ch - 4));
  }

  function applyEdit(change) {
    const e = editing();
    if (!e || !state.picked.size) return;
    const cells = [...state.picked];
    const r = Chip.edit(state.chip, e.table, cells, change);
    if (!r.undo.length) return;
    if (!state.orig) state.orig = state.chip;
    state.undo.push(r.undo);
    afterEdit(r.chip);
  }

  function afterEdit(chip) {
    const source = state.source, mode = state.gridMode;
    setFirstChip(chip);
    if (!state.undo.length) state.orig = null;
    recomputeCells();
    state.dirty = !!state.edits && state.edits.fuelChanged + state.edits.sparkChanged + state.edits.vertChanged > 0;
    refreshGridControls();
    if (sourcesOnOffer().includes(source)) { state.source = source; state.gridMode = mode; refreshGridControls(); }
    drawGrid();
  }

  function undoEdit() {
    const last = state.undo.pop();
    if (last) afterEdit(Chip.revert(state.chip, last));
  }

  /** Puts the picked cells back to what the image held when it was opened. */
  function restorePicked() {
    const e = editing();
    if (!e || !state.orig || !state.picked.size) return;
    const cells = [...state.picked];
    applyEdit({ to: cells.map((k) => state.orig.raw[e.table][k]) });
  }

  function saveEdited() {
    if (!state.chip) return;
    const first = state.orig || state.chip;
    const bytes = Chip.exportImage(state.chip, first.checksumOk);
    const a = document.createElement('a');
    a.href = URL.createObjectURL(new Blob([bytes], { type: 'application/octet-stream' }));
    a.download = state.chip.name.replace(/\.[^.]*$/, '') + '-edited.bin';
    document.body.appendChild(a); a.click(); a.remove();
    setTimeout(() => URL.revokeObjectURL(a.href), 5000);
    state.dirty = false;
    refreshEditBar();
  }

  function refreshEditBar() {
    const bar = $('editBar'), e = editing();
    $('grid').classList.toggle('editable', !!e && state.gridView === 0);
    bar.hidden = !e;
    if (!e) return;
    const n = state.picked.size, changed = state.edits ? state.edits.fuelChanged + state.edits.sparkChanged + state.edits.vertChanged : 0;
    const step = e.table === 'vert' ? ' One step is ' + (state.chip.scale * 0.002).toFixed(3) + ' ms.' : '';
    $('editCount').textContent = (state.gridView === 1 ? 'Switch to Flat to pick cells. '
      : n ? n + (n === 1 ? ' cell' : ' cells') + ' picked.' + step + ' ' : 'Drag across cells on the grid to pick them, then nudge them here.' + step + ' ') +
      (changed ? changed + (changed === 1 ? ' cell' : ' cells') + ' changed so far' + (state.dirty ? ', not downloaded yet.' : ', downloaded.') : '') +
      (changed ? ' The download ' + ((state.orig || state.chip).checksumOk ? 'has its checksum fixed.' : 'leaves the checksum alone, because this image\'s never agreed.') : '');
    // only rebuild the buttons when something about them changes; this runs on every redraw
    const sig = [e.table, n > 0, state.gridView, !!state.orig, state.undo.length > 0, changed > 0].join();
    $('editRestore').disabled = !n || !state.orig;
    $('editUndo').disabled = !state.undo.length;
    $('editSave').disabled = !changed;
    const box = $('editSteps');
    if (box.dataset.sig === sig) return;
    box.dataset.sig = sig;
    box.innerHTML = '';
    e.steps.forEach((s) => {
      const b = document.createElement('button');
      b.type = 'button'; b.className = 'quiet'; b.textContent = s.label; b.disabled = !n || state.gridView === 1;
      b.addEventListener('click', () => applyEdit(s.percent ? { percent: s.percent } : { counts: s.counts }));
      box.appendChild(b);
    });
  }

  /** Under the grid: how the comparison was made, and the cells standing furthest from the table. */
  function writeGridNote() {
    const note = $('gridNote');
    const mode = modesOnOffer(state.source)[state.gridMode];
    note.hidden = !mode || (state.source !== AGAINST && state.source !== PAIR && state.source !== EDITS && mode.key !== 'vertMs');
    if (note.hidden) return;
    const a = valuesFor(mode.key), grid = activeGrid();
    if (state.source === CHIP) {
      const flat = !a.some((v) => Math.abs(v) >= 0.005);
      note.textContent = 'The vertical cylinder gets the horizontal cylinder\'s injector time plus this, cell by cell. ' +
        (state.chip.vertIsFullMap ? 'This chip keeps a complete second fuel map for the vertical cylinder where the offset table normally sits; what is drawn is that map less the main one. ' : '') +
        (flat ? 'Every cell is zero: on this chip both cylinders get the same fuel.' : '');
      return;
    }
    const top = Array.from({ length: 256 }, (_, k) => k).filter((k) => a[k] === a[k] && a[k] !== 0).sort((x, y) => Math.abs(a[y]) - Math.abs(a[x])).slice(0, 3)
      .map((k) => signed(a[k], mode.digits) + (mode.unit === 'ms' ? ' ms' : mode.unit) + ' at ' + grid.rpm[k % 16] + ' rpm, ' + degLabel(grid.deg[k >> 4]) + '°');
    if (state.source === EDITS) {
      const p = state.edits, n = mode.key === 'fuelPct' ? p.fuelChanged : mode.key === 'sparkDiff' ? p.sparkChanged : p.vertChanged;
      note.textContent = 'What you have changed in ' + state.chip.name + ' since opening it: ' + n + ' of 256 cells. Orange is more than it was, blue is less. Biggest: ' + top.join('; ') + '.';
      return;
    }
    if (state.source === PAIR) {
      const p = state.pair, n = mode.key === 'fuelPct' ? p.fuelChanged : mode.key === 'sparkDiff' ? p.sparkChanged : p.vertChanged;
      note.textContent = state.chipB.name + ' against ' + state.chip.name + ': ' +
        (mode.key === 'fuelPct' ? 'fuel table values as a percentage over or under the first chip\'s.' : mode.key === 'sparkDiff' ? 'spark table values, second minus first, in degrees.'
          : 'the vertical cylinder\'s offset from the horizontal, second minus first, in milliseconds.') +
        ' Orange is more in the second chip, blue is less. ' +
        (n ? n + ' of 256 cells differ. Biggest: ' + top.join('; ') + '.' : 'The two tables are identical.') +
        (p.sameAxes ? '' : ' The chips have different breakpoints, so the second was read at the first chip\'s breakpoints the way the ECU reads between cells.') +
        ' The warm-up and start enrichment tables are compared under the grid; a chip can also differ in its other trims, limits and code.';
      return;
    }
    const fit = state.cmp.fit, c = state.cmp;
    const band = state.band === 1 ? 'Cold running only, water below ' + Math.round(U.degC(c.warmFrom)) + ' ' + U.temp + ' (' + c.cold + ' samples). '
      : state.band === 2 ? 'Warm running only, water at ' + Math.round(U.degC(c.warmFrom)) + ' ' + U.temp + ' or more (' + c.warm + ' samples). ' : '';
    if (!top.length) { note.textContent = band + 'Not enough of it in this log to fill a cell.'; return; }
    note.textContent = band + (mode.key === 'fuelPct'
      ? 'The table is in its own units and the log is in milliseconds, so a straight line was fitted through ' + fit.samples +
        (fit.warmOnly ? ' warm' : '') + ' samples: ' + fit.msPerCount.toFixed(4) + ' ms per table count, plus ' + fit.offsetMs.toFixed(2) +
        ' ms.' + (state.chip.scale ? ' The table alone would give ' + (state.chip.scale * 0.002).toFixed(4) + ' ms per count, so everything the ECU puts on top of it comes to a factor of ' +
          (fit.msPerCount / (state.chip.scale * 0.002)).toFixed(2) + ' over this ride.' : '') + ' The line is the same whichever temperature is showing. Each cell shows how far it sits from that line. Orange is more fuel than the table\'s share, blue is less. Warm-up, air temperature, pressure and battery corrections all land in here.'
      : 'Each sample\'s logged advance, less what the table gives at that exact engine speed and throttle, averaged per cell. Orange is more advance than the table, blue is less.') +
      ' Cells with fewer than five samples are left out. Furthest from the table: ' + top.join('; ') + '.';
  }

  function placeTip(cv, x, y, html) {
    const tip = $('tip');
    tip.innerHTML = html; tip.hidden = false;
    tip.style.left = Math.min(cv.clientWidth - tip.offsetWidth - 4, Math.max(4, x + 14)) + 'px';
    tip.style.top = Math.max(4, y - tip.offsetHeight - 10) + 'px';
  }

  // ------------------------------------------------------------------ the grid as a surface

  // Each cell is a point at its breakpoints, lifted by its value. Neighbouring visited cells are
  // joined into a skin; a visited cell with no visited neighbours stands alone on a stem. The
  // breakpoints are spaced evenly, as they are in the ECU's table, not by their rpm or degrees.
  const HOME = { yaw: -0.62, pitch: 0.52 };
  const view3d = { yaw: HOME.yaw, pitch: HOME.pitch };
  const Z_MAX = 0.55;
  let nodes3d = [];

  function drawSurface() {
    const { g, w, h } = setupCanvas($('surface'));
    const grid = activeGrid(), sc = gridScale(), r = sc.ramp;
    const cy = Math.cos(view3d.yaw), sy = Math.sin(view3d.yaw), cp = Math.cos(view3d.pitch), sp = Math.sin(view3d.pitch);
    const S = Math.min((w - 96) / 1.42, (h - 80) / 1.45);
    // sit the floor and the full height of the scale in the middle of the canvas
    const ox = w / 2, oy = h / 2 + (S * (Z_MAX * cp)) / 2;
    // d grows away from the viewer
    const proj = (x, y, z) => { const yr = x * sy + y * cy; return { x: ox + S * (x * cy - y * sy), y: oy - S * (yr * sp + z * cp), d: yr }; };
    const at = (i) => i / 15 - 0.5;
    const line = (a, b) => { g.beginPath(); g.moveTo(a.x, a.y); g.lineTo(b.x, b.y); g.stroke(); };
    const fracOf = (k) => {
      const v = sc.a[k];
      if (v !== v || (sc.mode.key === 'seconds' && v <= 0)) return NaN;
      return Math.min(1, Math.max(0, sc.frac(v)));
    };

    // the floor
    g.lineWidth = 1; g.strokeStyle = css.gridLine;
    for (let i = 0; i < 16; i++) { line(proj(at(i), -0.5, 0), proj(at(i), 0.5, 0)); line(proj(-0.5, at(i), 0), proj(0.5, at(i), 0)); }
    g.strokeStyle = css.rule;
    [[-0.5, -0.5, 0.5, -0.5], [0.5, -0.5, 0.5, 0.5], [0.5, 0.5, -0.5, 0.5], [-0.5, 0.5, -0.5, -0.5]].forEach((e) => line(proj(e[0], e[1], 0), proj(e[2], e[3], 0)));

    // a height scale standing on the far corner
    const far = [[-0.5, -0.5], [0.5, -0.5], [0.5, 0.5], [-0.5, 0.5]].sort((a, b) => proj(b[0], b[1], 0).d - proj(a[0], a[1], 0).d)[0];
    line(proj(far[0], far[1], 0), proj(far[0], far[1], Z_MAX));
    g.font = '12px Barlow, system-ui, sans-serif'; g.fillStyle = css.ink2; g.textBaseline = 'middle';
    [0, 0.5, 1].forEach((f) => {
      const p = proj(far[0], far[1], f * Z_MAX);
      const v = sc.mode.key === 'seconds' ? sc.hi * f * f : sc.lo + f * (sc.hi - sc.lo);
      line({ x: p.x - 4, y: p.y }, { x: p.x + 4, y: p.y });
      g.textAlign = 'left';
      g.fillText(num(v, sc.mode.digits) + (f === 1 ? ' ' + sc.mode.unit : ''), p.x + 8, p.y);
    });

    // breakpoints along the two near edges
    const yEdge = cy > 0 ? -0.5 : 0.5, xEdge = sy > 0 ? -0.5 : 0.5;
    // pushed outwards by a fixed distance on screen, so they stay clear at any size or angle
    const out = (x, y, dx, dy, px) => {
      const a = proj(x, y, 0), b = proj(x + dx, y + dy, 0), n = Math.hypot(b.x - a.x, b.y - a.y) || 1;
      return { x: a.x + ((b.x - a.x) / n) * px, y: a.y + ((b.y - a.y) / n) * px };
    };
    const every = S < 210 ? 5 : 3;
    g.textAlign = 'center';
    for (let i = 0; i < 16; i += every) {
      let p = out(at(i), yEdge, 0, yEdge, 16);
      g.fillText((grid.rpm[i] / 1000).toFixed(grid.rpm[i] % 1000 ? 1 : 0), p.x, p.y);
      p = out(xEdge, at(i), xEdge, 0, 20);
      g.fillText(degLabel(grid.deg[i]), p.x, p.y);
    }
    g.fillStyle = css.ink;
    let p = out(0, yEdge, 0, yEdge, 36); g.fillText('rpm × 1000', p.x, p.y);
    p = out(xEdge, 0, xEdge, 0, 50); g.fillText('throttle, °', p.x, p.y);

    if (sc.mode.diverging) {
      // where "same as the table" sits
      g.save(); g.setLineDash([4, 4]); g.strokeStyle = css.ink2;
      [[-0.5, -0.5, 0.5, -0.5], [0.5, -0.5, 0.5, 0.5], [0.5, 0.5, -0.5, 0.5], [-0.5, 0.5, -0.5, -0.5]].forEach((e) => line(proj(e[0], e[1], Z_MAX / 2), proj(e[2], e[3], Z_MAX / 2)));
      g.restore();
    }

    // the skin
    const f = new Float64Array(256), pt = new Array(256), joined = new Uint8Array(256);
    for (let k = 0; k < 256; k++) { f[k] = fracOf(k); if (f[k] === f[k]) pt[k] = proj(at(k % 16), at(k >> 4), f[k] * Z_MAX); }
    const items = [];
    for (let t = 0; t < 15; t++) for (let rp = 0; rp < 15; rp++) {
      const ks = [t * 16 + rp, t * 16 + rp + 1, (t + 1) * 16 + rp + 1, (t + 1) * 16 + rp].filter((k) => f[k] === f[k]);
      if (ks.length < 3) continue;
      let d = 0, m = 0;
      ks.forEach((k) => { joined[k] = 1; d += pt[k].d; m += f[k]; });
      items.push({ d: d / ks.length, ks, m: m / ks.length });
    }
    nodes3d = [];
    for (let k = 0; k < 256; k++) {
      if (f[k] !== f[k]) continue;
      nodes3d.push({ k, x: pt[k].x, y: pt[k].y });
      if (!joined[k]) items.push({ d: pt[k].d, k });
    }
    items.sort((a, b) => b.d - a.d);
    g.lineJoin = 'round';
    items.forEach((it) => {
      if (it.ks) {
        g.beginPath();
        it.ks.forEach((k, i) => (i ? g.lineTo(pt[k].x, pt[k].y) : g.moveTo(pt[k].x, pt[k].y)));
        g.closePath();
        g.fillStyle = rampAt(r, Math.min(0.999, it.m)); g.fill();
        g.lineWidth = 1; g.strokeStyle = css.face; g.stroke();
      } else {
        const k = it.k, foot = proj(at(k % 16), at(k >> 4), 0);
        g.lineWidth = 1; g.strokeStyle = css.ink2; line(foot, pt[k]);
        g.beginPath(); g.arc(pt[k].x, pt[k].y, 4, 0, 6.2832);
        g.fillStyle = rampAt(r, Math.min(0.999, f[k])); g.fill();
        g.lineWidth = 1.5; g.strokeStyle = css.face; g.stroke();
      }
    });

    if (state.source === CHIP || state.source === PAIR || state.source === EDITS) usedDots(g, (k) => pt[k]);

    // where the cursor is: a needle from the floor up to the surface
    const cell = state.cells.cellOf[state.cursor];
    if (cell >= 0) {
      const foot = proj(at(cell % 16), at(cell >> 4), 0);
      const top = pt[cell] || foot;
      g.lineWidth = 2; g.strokeStyle = css.needle; line(foot, top);
      g.beginPath(); g.arc(top.x, top.y, 5, 0, 6.2832);
      g.fillStyle = css.mark; g.fill();
      g.lineWidth = 1.5; g.strokeStyle = css.ink; g.stroke();
    }
    return sc;
  }

  function wireSurface() {
    const cv = $('surface');
    let from = null;
    const turn = (dyaw, dpitch) => {
      view3d.yaw += dyaw;
      view3d.pitch = Math.max(0.16, Math.min(1.2, view3d.pitch + dpitch));
      drawGrid();
    };
    cv.addEventListener('pointerdown', (e) => { from = { x: e.clientX, y: e.clientY }; cv.setPointerCapture(e.pointerId); cv.classList.add('turning'); $('tip').hidden = true; });
    cv.addEventListener('pointermove', (e) => {
      if (!state.cells) return;
      if (from) { turn((e.clientX - from.x) * 0.01, (e.clientY - from.y) * 0.008); from = { x: e.clientX, y: e.clientY }; return; }
      let best = null, bd = 18 * 18;
      nodes3d.forEach((n) => { const d = (n.x - e.offsetX) ** 2 + (n.y - e.offsetY) ** 2; if (d < bd) { bd = d; best = n; } });
      if (best) placeTip(cv, e.offsetX, e.offsetY, cellTip(best.k)); else $('tip').hidden = true;
    });
    const stop = () => { from = null; cv.classList.remove('turning'); };
    cv.addEventListener('pointerup', stop);
    cv.addEventListener('pointercancel', stop);
    cv.addEventListener('pointerleave', () => { $('tip').hidden = true; });
    cv.addEventListener('dblclick', () => { view3d.yaw = HOME.yaw; view3d.pitch = HOME.pitch; drawGrid(); });
    cv.addEventListener('keydown', (e) => {
      const step = { ArrowLeft: [-0.12, 0], ArrowRight: [0.12, 0], ArrowUp: [0, 0.08], ArrowDown: [0, -0.08] }[e.key];
      if (step) { e.preventDefault(); turn(step[0], step[1]); }
    });
  }

  function wireGrid() {
    const cv = $('grid'), tip = $('tip');
    cv.addEventListener('pointermove', (e) => {
      if (!state.cells) return;
      const { cw, ch } = gridGeometry(cv.clientWidth, cv.clientHeight);
      const rp = Math.floor((e.offsetX - GP.left) / cw), t = 15 - Math.floor((e.offsetY - GP.top) / ch);
      if (rp < 0 || rp > 15 || t < 0 || t > 15) { tip.hidden = true; return; }
      placeTip(cv, e.offsetX, e.offsetY, cellTip(t * 16 + rp));
    });
    cv.addEventListener('pointerleave', () => { tip.hidden = true; });
    // picking cells to edit: click one, or drag out a block
    const cellAt = (e) => {
      const { cw, ch } = gridGeometry(cv.clientWidth, cv.clientHeight);
      const rp = Math.max(0, Math.min(15, Math.floor((e.offsetX - GP.left) / cw))), t = Math.max(0, Math.min(15, 15 - Math.floor((e.offsetY - GP.top) / ch)));
      return { rp, t };
    };
    let from = null;
    const pick = (a, b) => {
      const set = new Set();
      for (let t = Math.min(a.t, b.t); t <= Math.max(a.t, b.t); t++) for (let rp = Math.min(a.rp, b.rp); rp <= Math.max(a.rp, b.rp); rp++) set.add(t * 16 + rp);
      state.picked = set; drawGrid();
    };
    cv.addEventListener('pointerdown', (e) => {
      if (!editing() || e.button !== 0) return;
      cv.setPointerCapture(e.pointerId);
      const c = cellAt(e);
      // a click on the only picked cell lets go of it
      if (state.picked.size === 1 && state.picked.has(c.t * 16 + c.rp)) { state.picked = new Set(); from = null; drawGrid(); return; }
      from = c; pick(c, c);
    });
    cv.addEventListener('pointermove', (e) => { if (from) pick(from, cellAt(e)); });
    cv.addEventListener('pointerup', () => { from = null; });
    cv.addEventListener('pointercancel', () => { from = null; });
  }

  function fillCellTable() {
    const c = state.cells, grid = activeGrid();
    const order = Array.from({ length: 256 }, (_, k) => k).filter((k) => c.count[k]).sort((a, b) => c.seconds[b] - c.seconds[a]).slice(0, 12);
    $('cellTable').tBodies[0].innerHTML = order.map((k) =>
      '<tr><td>' + grid.rpm[k % 16] + ' rpm</td><td>' + degLabel(grid.deg[k >> 4]) + '°</td><td>' + num(c.seconds[k], 1) + ' s</td><td>' +
      num((100 * c.seconds[k]) / (c.total || 1), 1) + '%</td><td>' + num(c.meanInj[k], 2) + ' ms</td><td>' + num(c.meanAdv[k], 1) + '°</td></tr>').join('');
  }

  // ------------------------------------------------------------------ chips and wiring

  function chips(box, items, current, onPick) {
    box.innerHTML = '';
    items.forEach((it, i) => {
      const b = document.createElement('button');
      b.type = 'button'; b.textContent = it.label; b.setAttribute('aria-pressed', String(i === current()));
      b.addEventListener('click', () => { onPick(i); [...box.children].forEach((c, j) => c.setAttribute('aria-pressed', String(j === i))); });
      box.appendChild(b);
    });
  }


  // ------------------------------------------------------------------ run this chip

  const RUN_ROWS = [
    { label: 'Injector time, horizontal cylinder', cls: 'lead', get: (r) => r.injMs, digits: 3, unit: 'ms' },
    { label: 'Injector time, vertical cylinder', cls: 'lead', get: (r) => r.injVertMs, digits: 3, unit: 'ms' },
    { label: 'Spark advance', cls: 'lead', get: (r) => r.advance, digits: 1, unit: '°' },
    { label: 'From the fuel map', cls: 'part', get: (r) => r.baseMs, digits: 3, unit: 'ms' },
    { label: 'Air pressure', cls: 'part', get: (r) => r.altitudeX, digits: 3, unit: '×' },
    { label: 'Air temperature', cls: 'part', get: (r) => r.airX, digits: 3, unit: '×' },
    { label: 'Water temperature', cls: 'part', get: (r) => r.waterX, digits: 3, unit: '×' },
    { label: 'Start enrichment and the rest', cls: 'part', get: (r) => r.restX, digits: 3, unit: '×' },
    { label: 'Injector opening time, added on top', cls: 'part', get: (r) => r.openingMs, digits: 3, unit: 'ms' },
  ];
  let runTimer = 0;

  /** The sensor calibration for a chip, worked out once per image by running its program. */
  function calibrationOf(chip) {
    if (!chip._run || chip._run.bytes !== chip.bytes) {
      const build = Ecu.identify(chip.bytes);
      chip._run = { bytes: chip.bytes, build, cal: build ? Ecu.calibrate(chip.bytes) : null };
    }
    return chip._run;
  }
  function tpsRawFor(deg) {
    let best = 0, err = Infinity;
    for (let raw = 0; raw < 256; raw++) { const e = Math.abs(Log.throttleDeg(raw) - deg); if (e < err) { err = e; best = raw; } }
    return best;
  }
  const fromShownTemp = (v) => (U.imperial ? (v - 32) * 5 / 9 : v);

  function runInputs() {
    const n = (id, d) => { const v = parseFloat($(id).value); return v === v ? v : d; };
    return {
      rpm: Math.max(0, n('runRpm', 0)), tpsRaw: tpsRawFor(Math.max(0, n('runTps', 0))),
      waterC: fromShownTemp(n('runWater', U.degC(80))), airC: fromShownTemp(n('runAir', U.degC(20))),
      baroRaw: n('runBaro', 760) / Ecu.MMHG_PER_COUNT, battery: n('runBatt', 13.5), startCount: parseInt($('runStart').value, 10) || 0,
    };
  }

  function refreshRun() {
    const panel = $('runPanel');
    if (!panel) return;
    panel.hidden = !state.chip;
    if (!state.chip) return;
    if (state.pred && (state.pred.log !== state.log || state.pred.a !== state.chip.bytes || state.pred.b !== (state.chipB ? state.chipB.bytes : null))) dropPrediction();
    const chips = [state.chip, state.chipB].filter(Boolean);
    let runs;
    try { runs = chips.map(calibrationOf); } catch (e) { runs = chips.map(() => ({ build: null, cal: null, failed: true })); }
    const known = runs.map((r) => !!r.build);
    $('runBuild').textContent = chips.map((c, k) => c.name + ': ' + (known[k] ? runs[k].build.name : 'a program this page cannot run')).join('. ') + '.';
    $('runBody').hidden = !known[0];
    if (!known[0]) {
      $('runBuild').textContent += ' It can run the two 916 program builds, which some 748 chips share. Others (the 996, the 748R, the P8) each need mapping first.';
      return;
    }
    $('runWaterUnit').textContent = U.temp; $('runAirUnit').textContent = U.temp;
    if ($('runWater').value === '') $('runWater').value = Math.round(U.degC(80));
    if ($('runAir').value === '') $('runAir').value = Math.round(U.degC(20));
    $('replayBar').hidden = !state.log;
    computeRun();
  }

  function computeRun() {
    if (!state.chip || !$('runBody') || $('runBody').hidden) return;
    const chips = [state.chip, state.chipB].filter((c) => c && calibrationOf(c).build);
    const s = runInputs();
    let results;
    try { results = chips.map((c) => Ecu.point(c.bytes, calibrationOf(c).cal, s)); } catch (e) {
      $('runRows').innerHTML = ''; $('runFoot').textContent = 'The program stopped where this page cannot follow it: ' + e.message + '.';
      return;
    }
    const two = results.length === 2;
    $('runHead').innerHTML = '<th scope="col"></th>' + chips.map((c) => '<th scope="col">' + escapeHtml(c.name) + '</th>').join('') + (two ? '<th scope="col">Difference</th>' : '');
    $('runRows').innerHTML = RUN_ROWS.map((row) => {
      const v = results.map(row.get);
      const cell = (x) => (row.unit === '×' ? '× ' + num(x, row.digits) : num(x, row.digits) + ' ' + row.unit);
      let diff = '';
      if (two) {
        const d = v[1] - v[0];
        diff = '<td>' + (Math.abs(d) < Math.pow(10, -row.digits) / 2 ? 'same'
          : (d > 0 ? '+' : '−') + num(Math.abs(d), row.digits) + (row.unit === '×' ? '' : ' ' + row.unit) +
            (row.unit === 'ms' && v[0] > 0 ? ' (' + (d > 0 ? '+' : '−') + num(Math.abs(d / v[0]) * 100, 1) + '%)' : '')) + '</td>';
      }
      return '<tr class="' + row.cls + '"><th scope="row">' + row.label + '</th>' + v.map((x) => '<td>' + cell(x) + '</td>').join('') + diff + '</tr>';
    }).join('');
    const r = results[0];
    $('runFoot').textContent = (s.rpm > 0 ? '' : 'Engine stopped: the injector figure is what the program holds ready for cranking. ') +
      'As the program read the inputs: throttle ' + num(Log.throttleDeg(r.tpsRaw), 1) + '°, water ' + num(U.degC(r.waterC), 0) + ' ' + U.temp +
      ', air ' + num(U.degC(r.airC), 0) + ' ' + U.temp + ', ' + num(r.baroRaw * Ecu.MMHG_PER_COUNT, 0) + ' mmHg, ' + num(r.battery, 1) + ' V. ' +
      'Injector time is the fuel map figure times each factor below it; the opening time is added at the injector and is not in the figure the ECU reports.';
  }
  const escapeHtml = (t) => String(t).replace(/[&<>"]/g, (ch) => ({ '&': '&amp;', '<': '&lt;', '>': '&gt;', '"': '&quot;' })[ch]);

  function dropPrediction() {
    state.pred = null;
    if (state.log) for (const k of ['inj_pred', 'adv_pred', 'inj_pred_b', 'adv_pred_b']) delete state.log.cols[k];
    if ($('replayNote')) $('replayNote').textContent = '';
  }

  /** One log row as the readings the diagnostic plug gave. Logs from before 0.9 scaled pressure at 3 mmHg a count. */
  function rowReadings(log, i) {
    const c = log.cols, v = (a, d) => (a && a[i] === a[i] ? a[i] : d);
    return {
      rpm: v(c.rpm, 0), tpsRaw: v(c.tps_raw, 16), waterC: v(c.water_c, 80), airC: v(c.air_c, 20),
      baroRaw: c.baro_raw ? v(c.baro_raw, 234) : v(c.baro_mmhg, 702) / 3, battery: v(c.battery_v, 13.5),
      screw: c.mix_screw && c.mix_screw[i] === c.mix_screw[i] ? c.mix_screw[i] : undefined,
    };
  }

  /** How far into its start enrichment the engine was when the log began: the countdown that best fits the first samples. */
  function fitStartCount(chip, log) {
    const run = calibrationOf(chip), c = log.cols, upTo = Math.min(log.n, 60);
    let best = 0, bestErr = Infinity;
    for (const count of [0, 1000, 2000, 2500, 3000, 3200, 3400, 3600, 3700, 3800, 3850, 3900, 3950, 4000]) {
      const rp = Ecu.replayer(chip.bytes, run.cal, rowReadings(log, 0), count);
      let err = 0, n = 0;
      for (let i = 0; i < upTo; i++) {
        const r = rp.row(rowReadings(log, i), i ? log.t[i] - log.t[i - 1] : 0);
        if (i > 3 && c.rpm[i] > 500 && c.inj_ms[i] > 0) { err += Math.abs(r.injMs - c.inj_ms[i]) / c.inj_ms[i]; n++; }
      }
      if (n && err / n < bestErr) { bestErr = err / n; best = count; }
    }
    return best;
  }

  function replayRide() {
    const log = state.log, chips = [state.chip, state.chipB].filter((c) => c && calibrationOf(c).build);
    if (!log || !chips.length || !log.cols.inj_ms || !log.cols.tps_raw) { $('replayNote').textContent = 'This log lacks the columns a replay needs.'; return; }
    dropPrediction();
    const btn = $('replayBtn'); btn.disabled = true;
    const startCount = fitStartCount(chips[0], log);
    const players = chips.map((c) => Ecu.replayer(c.bytes, calibrationOf(c).cal, rowReadings(log, 0), startCount));
    const inj = chips.map(() => new Float64Array(log.n).fill(NaN)), adv = chips.map(() => new Float64Array(log.n).fill(NaN));
    const token = { log, a: state.chip.bytes, b: state.chipB ? state.chipB.bytes : null };
    let i = 0;
    const chunk = () => {
      if (state.log !== token.log || state.chip.bytes !== token.a) { btn.disabled = false; return; }    // something else was opened meanwhile
      const until = Math.min(log.n, i + 400);
      try {
        for (; i < until; i++) {
          const s = rowReadings(log, i), dt = i ? log.t[i] - log.t[i - 1] : 0;
          players.forEach((p, k) => { const r = p.row(s, dt); if (s.rpm > 0) { inj[k][i] = r.injMs; adv[k][i] = r.advance; } });
        }
      } catch (e) { btn.disabled = false; $('replayNote').textContent = 'The program stopped where this page cannot follow it: ' + e.message + '.'; return; }
      if (i < log.n) { $('replayNote').textContent = 'Running the ride: ' + Math.round(i / log.n * 100) + '%'; setTimeout(chunk, 0); return; }
      log.cols.inj_pred = inj[0]; log.cols.adv_pred = adv[0];
      if (chips.length > 1) { log.cols.inj_pred_b = inj[1]; log.cols.adv_pred_b = adv[1]; }
      state.pred = token;
      // how well the first chip's code accounts for what the ECU reported
      const c = log.cols, e = [];
      let near = 0, advNear = 0, n = 0;
      for (let k = 4; k < log.n; k++) {
        if (!(c.rpm[k] > 500) || !(c.inj_ms[k] > 0) || inj[0][k] !== inj[0][k]) continue;
        const d = (inj[0][k] - c.inj_ms[k]) / c.inj_ms[k] * 100;
        e.push(d); n++; if (Math.abs(d) <= 5) near++;
        if (Math.abs(adv[0][k] - c.advance_deg[k]) <= 1.5) advNear++;
      }
      e.sort((x, y) => x - y);
      const med = e.length ? e[e.length >> 1] : NaN;
      $('replayNote').textContent = !n ? 'The engine never ran in this log, so there is nothing to compare.'
        : 'Drawn over the injector and advance traces. ' + chips[0].name + ' accounts for the ECU\'s reported injector time to within 5% in ' +
          Math.round(near / n * 100) + '% of samples (typical difference ' + (med > 0 ? '+' : '') + num(med, 1) + '%), and its advance to within 1.5° in ' +
          Math.round(advNear / n * 100) + '%. Start enrichment taken as ' + (startCount ? (4000 - startCount) + ' turns in when the log began' : 'long finished') +
          '. Expect gaps while the throttle is moving: the log reads throttle and injector time a few hundredths of a second apart. ' +
          'A steady gap means the chip in the ECU is not this one, or a sensor or the mixture screw is doing something the log does not show.' +
          (chips.length > 1 ? ' The broken line is what ' + chips[1].name + ' would have done on the same ride.' : '');
      btn.disabled = false;
      drawTimeline(); drawReadout();
    };
    $('replayNote').textContent = 'Running the ride: 0%';
    setTimeout(chunk, 0);
  }

  function drawAll() {
    readCss();
    if (!state.log) { if (state.chip) drawGrid(); return; }
    drawTimeline(); drawReadout(); drawGrid();
  }

  function init() {
    for (const id of ['runRpm', 'runTps', 'runWater', 'runAir', 'runBaro', 'runBatt', 'runStart']) {
      $(id).addEventListener('input', () => { clearTimeout(runTimer); runTimer = setTimeout(computeRun, 120); });
    }
    $('runForm').addEventListener('submit', (e) => e.preventDefault());
    $('replayBtn').addEventListener('click', replayRide);
    readCss();
    $('openBtn').addEventListener('click', () => $('fileInput').click());
    $('fileInput').addEventListener('change', (e) => { if (e.target.files[0]) openFile(e.target.files[0]); e.target.value = ''; });
    window.addEventListener('dragover', (e) => { e.preventDefault(); document.body.classList.add('dragging'); });
    window.addEventListener('dragleave', (e) => { if (!e.relatedTarget) document.body.classList.remove('dragging'); });
    window.addEventListener('drop', (e) => {
      e.preventDefault(); document.body.classList.remove('dragging');
      const f = e.dataTransfer && e.dataTransfer.files[0];
      if (!f) return;
      // a chip image is known by its size, whatever it is called
      if (!/\.csv$/i.test(f.name) && (f.size === 0x8000 || f.size === 0x10000 || /\.bin$/i.test(f.name))) openChipFile(f); else openFile(f);
    });
    chips($('mapChips'), MAP_CHANNELS, () => state.mapChannel, (i) => { state.mapChannel = i; drawTrack(); });
    // miles and Fahrenheit for a browser set to US English, unless a choice was made before
    let saved = null;
    try { saved = localStorage.getItem('m16-units'); } catch (e) { /* no storage */ }
    U.imperial = saved ? saved === 'imperial' : /^en-US$/i.test(navigator.language || '');
    chips($('unitChips'), UNITS, () => (U.imperial ? 1 : 0), (i) => setUnits(i === 1));
    $('chipBtn').addEventListener('click', () => $('chipInput').click());
    $('chipInput').addEventListener('change', (e) => { if (e.target.files[0]) openChipFile(e.target.files[0]); e.target.value = ''; });
    $('editUndo').addEventListener('click', undoEdit);
    $('editRestore').addEventListener('click', restorePicked);
    $('editSave').addEventListener('click', saveEdited);
    window.addEventListener('keydown', (e) => {
      if (/^(INPUT|SELECT|TEXTAREA)$/.test(e.target.tagName)) return;
      const ed = editing();
      if (!ed) return;
      if (e.key === 'Escape' && state.picked.size) { state.picked = new Set(); drawGrid(); }
      else if ((e.ctrlKey || e.metaKey) && e.key.toLowerCase() === 'z') { e.preventDefault(); undoEdit(); }
      else if (state.picked.size && (e.key === '+' || e.key === '=' || e.key === '-')) {
        const up = e.key !== '-', small = ed.steps[up ? ed.steps.length / 2 : ed.steps.length / 2 - 1];
        applyEdit(small.percent ? { percent: small.percent } : { counts: small.counts });
      }
    });
    window.addEventListener('beforeunload', (e) => { if (state.dirty) { e.preventDefault(); e.returnValue = ''; } });
    $('chipDrop').addEventListener('click', closeChip);
    $('chipBDrop').addEventListener('click', closeSecondChip);
    $('chipSwap').addEventListener('click', swapChips);
    chips($('viewChips'), GRID_VIEWS, () => state.gridView, (i) => { state.gridView = i; $('tip').hidden = true; drawGrid(); });
    wireSurface();
    $('gridSelect').addEventListener('change', (e) => {
      if (e.target.value !== 'chip' && !state.log) { e.target.value = 'chip'; return; }
      state.grid = e.target.value;
      if (state.grid !== 'chip' && state.source !== RIDE) { state.source = RIDE; state.gridMode = 0; }
      recomputeCells(); refreshGridControls(); drawGrid(); if (state.log) drawReadout();
    });
    wireTimeline(); wireGrid();
    new ResizeObserver(() => drawAll()).observe(document.body);
    window.matchMedia('(prefers-color-scheme: dark)').addEventListener('change', drawAll);
    if (document.fonts && document.fonts.ready) document.fonts.ready.then(drawAll);
  }

  // exposed so the page can be driven from a test
  window.M16Viewer = { state, open, openChip, setCursor, applyEdit, undoEdit };
  init();
})();
