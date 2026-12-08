// The page: opens a log, then draws the traces, the road map and the fuel map grid, all tied to
// one cursor. Reading and arithmetic live in log.js.
(function () {
  'use strict';
  const Log = window.M16Log;
  const $ = (id) => document.getElementById(id);

  const TRACES = [
    { key: 'rpm', label: 'Engine speed', unit: 'rpm', digits: 0, min: 0, max: 11000, redFrom: 10300 },
    { key: 'tps_deg', label: 'Throttle', unit: '°', digits: 1, min: 0, max: 80 },
    { key: 'inj_ms', label: 'Injector time', unit: 'ms', digits: 2, min: 0 },
    { key: 'advance_deg', label: 'Spark advance', unit: '°', digits: 1, min: 0 },
    { key: 'gps_kmh', label: 'Road speed', unit: 'km/h', digits: 0, min: 0 },
  ];
  const MAP_CHANNELS = [
    { key: 'gps_kmh', label: 'Road speed', unit: 'km/h', digits: 0 },
    { key: 'rpm', label: 'Engine speed', unit: 'rpm', digits: 0 },
    { key: 'tps_deg', label: 'Throttle', unit: '°', digits: 0 },
  ];
  const GRID_MODES = [
    { key: 'seconds', label: 'Time', unit: 's', digits: 1, note: 'square-root scale, so briefly visited cells still show' },
    { key: 'meanInj', label: 'Injector time', unit: 'ms', digits: 2, note: 'average while in the cell' },
    { key: 'meanAdv', label: 'Spark advance', unit: '°', digits: 1, note: 'average while in the cell' },
  ];

  const GRID_VIEWS = [
    { label: 'Flat', hint: 'Across: engine speed in thousands of rpm. Up: throttle opening in degrees. The ringed cell is where the cursor is.' },
    { label: '3D', hint: 'Height and colour both show the value. Only cells this ride visited are drawn. Drag to turn it, double-click to put it back. The red needle is where the cursor is.' },
  ];

  // One hue, light to dark, for "how much". Reversed on the dark surface so more is still more ink.
  const RAMP_LIGHT = ['#c3d8f0', '#9dbee5', '#6f9fd6', '#467fc3', '#2a62a8', '#17488a', '#0c3168'];
  const RAMP_DARK = ['#27507e', '#2f659f', '#3a7bbb', '#5593d0', '#7baee0', '#a6c8ec', '#d6e6f7'];
  // The road map is always drawn on light tiles, so its ramp starts further up to stay visible.
  const RAMP_MAP = ['#9cc3ee', '#6fa3df', '#4a84cc', '#2f68b3', '#1c4e95', '#0e3774', '#062552'];

  const state = {
    log: null, name: '', sample: false,
    summary: null, cells: null, track: [],
    t0: 0, t1: 1, cursor: 0, pinned: false,
    grid: '916', gridMode: 0, gridView: 0, mapChannel: 0,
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
  const num = (v, d) => (v === v && v !== undefined ? v.toFixed(d) : 'none');

  // ------------------------------------------------------------------ loading

  function showError(msg) {
    const e = $('error');
    e.textContent = msg;
    e.hidden = false;
    $('empty').hidden = false;
    $('loaded').hidden = true;
  }

  function open(text, name, sample) {
    const log = Log.parse(text);
    if (!log) {
      showError(name + ' is not a 16M Diag log. A log starts with a line of column names that includes time_s and rpm.');
      return;
    }
    state.log = log; state.name = name; state.sample = !!sample;
    state.summary = Log.summary(log);
    state.track = Log.track(log);
    state.t0 = log.t[0]; state.t1 = log.t[log.n - 1];
    if (state.t1 <= state.t0) state.t1 = state.t0 + 1;
    state.cursor = 0; state.pinned = false;
    $('error').hidden = true;
    $('empty').hidden = true;
    $('loaded').hidden = false;
    $('simNote').hidden = !sample;
    $('fileName').textContent = name;
    fillSummary();
    recomputeCells();
    buildMap();
    drawAll();
  }

  function openFile(file) {
    const reader = new FileReader();
    reader.onload = () => open(String(reader.result), file.name, false);
    reader.onerror = () => showError('Could not read ' + file.name + '.');
    reader.readAsText(file);
  }

  function fillSummary() {
    const s = state.summary;
    $('sumLength').textContent = clock(s.duration);
    $('sumRunning').textContent = clock(s.running);
    $('sumRows').textContent = s.rows + ', ' + s.rate.toFixed(1) + ' a second';
    $('sumRpm').textContent = num(s.rpm.max, 0) + ' rpm';
    $('sumKmh').textContent = s.kmh.count ? num(s.kmh.max, 0) + ' km/h' : 'no GPS in this log';
    $('sumWater').textContent = s.water.count ? num(s.water.min, 0) + ' to ' + num(s.water.max, 0) + ' °C' : 'none';
    $('sumBattery').textContent = s.battery.count ? num(s.battery.min, 1) + ' to ' + num(s.battery.max, 1) + ' V' : 'none';
  }

  function recomputeCells() {
    state.cells = Log.cells(state.log, Log.GRIDS[state.grid]);
    fillCellTable();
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
        g.fillText(v.toFixed(hi - lo < 20 ? 1 : 0), PAD.left - 8, Math.min(top + panelH - 7, Math.max(top + 7, y)));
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
      g.restore();
      // name of the trace, top left, in text colour
      g.fillStyle = css.ink; g.textAlign = 'left';
      g.font = '500 13px Barlow, system-ui, sans-serif';
      const name = tr.label + ', ' + tr.unit;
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
    const grid = Log.GRIDS[state.grid];
    const items = [['Time', clock(log.t[i]) + ' <small>' + (log.t[i] % 1).toFixed(2).slice(1) + '</small>']];
    for (const tr of activeTraces()) items.push([tr.label, num(c[tr.key][i], tr.digits) + ' <small>' + tr.unit + '</small>']);
    if (c.rpm_per_kmh && c.rpm_per_kmh[i] === c.rpm_per_kmh[i]) items.push(['Engine speed per km/h', num(c.rpm_per_kmh[i], 1)]);
    if (c.water_c) items.push(['Water', num(c.water_c[i], 0) + ' <small>°C</small>']);
    if (c.battery_v) items.push(['Battery', num(c.battery_v[i], 2) + ' <small>V</small>']);
    const cell = state.cells.cellOf[i];
    items.push(['Map cell', cell < 0 ? 'engine stopped' : grid.rpm[cell % 16] + ' <small>rpm</small> ' + grid.deg[cell >> 4] + '<small>°</small>']);
    $('readout').innerHTML = items.map(([k, v]) => '<div><dt>' + k + '</dt><dd>' + v + '</dd></div>').join('');
  }

  function setCursor(i, pin) {
    state.cursor = Math.max(0, Math.min(state.log.n - 1, i));
    if (pin !== undefined) state.pinned = pin;
    drawTimeline(); drawReadout(); drawGrid(); moveMarker();
  }

  function clampView(t0, t1) {
    const a = state.log.t[0], b = Math.max(a + 1, state.log.t[state.log.n - 1]);
    let span = Math.max(2, Math.min(b - a, t1 - t0));
    if (t0 < a) t0 = a;
    if (t0 + span > b) t0 = b - span;
    state.t0 = t0; state.t1 = t0 + span;
  }

  function wireTimeline() {
    const cv = $('timeline');
    let drag = null;
    cv.addEventListener('pointerdown', (e) => {
      cv.setPointerCapture(e.pointerId);
      drag = { x: e.offsetX, t0: state.t0, t1: state.t1, moved: false };
    });
    cv.addEventListener('pointermove', (e) => {
      if (!state.log) return;
      if (drag) {
        const dx = e.offsetX - drag.x;
        if (Math.abs(dx) > 4) drag.moved = true;
        if (drag.moved) {
          const dt = (dx / (cv.clientWidth - PAD.left - PAD.right)) * (drag.t1 - drag.t0);
          clampView(drag.t0 - dt, drag.t1 - dt);
          drawTimeline();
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
      }
      drag = null;
    });
    cv.addEventListener('wheel', (e) => {
      if (!state.log) return;
      e.preventDefault();
      const t = tOf(e.offsetX, cv.clientWidth);
      const k = e.deltaY > 0 ? 1.25 : 0.8;
      clampView(t - (t - state.t0) * k, t + (state.t1 - t) * k);
      drawTimeline();
    }, { passive: false });
    cv.addEventListener('dblclick', () => {
      if (!state.log) return;
      state.t0 = state.log.t[0]; state.t1 = Math.max(state.t0 + 1, state.log.t[state.log.n - 1]);
      drawTimeline();
    });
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
    const mode = GRID_MODES[state.gridMode];
    const a = state.cells[mode.key];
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
    return { mode, a, lo: mode.key === 'seconds' ? 0 : lo, hi, frac };
  }

  function drawGrid() {
    if (!state.cells) return;
    const solid = state.gridView === 1;
    $('grid').hidden = solid; $('surface').hidden = !solid;
    $('gridHint').textContent = GRID_VIEWS[state.gridView].hint;
    const sc = solid ? drawSurface() : drawFlat();
    $('gridLegend').innerHTML = '<span>' + num(sc.lo, sc.mode.digits) + '</span><span class="bar" style="background:linear-gradient(90deg,' +
      ramp().join(',') + ')"></span><span>' + num(sc.hi, sc.mode.digits) + ' ' + sc.mode.unit + '</span><span>(' + sc.mode.note + ')</span>';
  }

  function drawFlat() {
    const { g, w, h } = setupCanvas($('grid'));
    const { cw, ch } = gridGeometry(w, h);
    const grid = Log.GRIDS[state.grid];
    const sc = gridScale();
    const r = ramp();
    for (let t = 0; t < 16; t++) for (let rp = 0; rp < 16; rp++) {
      const v = sc.a[t * 16 + rp];
      const has = v === v && !(sc.mode.key === 'seconds' && v <= 0);
      g.fillStyle = has ? rampAt(r, Math.min(0.999, sc.frac(v))) : css.emptyCell;
      // 2px of surface between cells
      g.fillRect(GP.left + rp * cw + 1, GP.top + (15 - t) * ch + 1, cw - 2, ch - 2);
    }
    g.font = '12px Barlow, system-ui, sans-serif'; g.fillStyle = css.ink2; g.textBaseline = 'middle';
    g.textAlign = 'right';
    for (let t = 0; t < 16; t++) g.fillText(String(grid.deg[t]), GP.left - 6, GP.top + (15 - t) * ch + ch / 2);
    g.textAlign = 'center';
    for (let rp = 0; rp < 16; rp += 2) g.fillText((grid.rpm[rp] / 1000).toFixed(grid.rpm[rp] % 1000 ? 1 : 0), GP.left + rp * cw + cw / 2, h - GP.bottom + 12);
    // where the cursor is: a yellow ring with a dark edge, readable on any cell colour
    const cell = state.cells.cellOf[state.cursor];
    if (cell >= 0) {
      const x = GP.left + (cell % 16) * cw, y = GP.top + (15 - (cell >> 4)) * ch;
      g.lineWidth = 4.5; g.strokeStyle = css.ink; g.strokeRect(x + 0.5, y + 0.5, cw - 1, ch - 1);
      g.lineWidth = 2.5; g.strokeStyle = css.mark; g.strokeRect(x + 0.5, y + 0.5, cw - 1, ch - 1);
    }
    return sc;
  }

  function cellTip(k) {
    const grid = Log.GRIDS[state.grid], c = state.cells;
    return '<b>' + grid.rpm[k % 16] + ' rpm, ' + grid.deg[k >> 4] + '° throttle</b><br>' + (c.count[k]
      ? num(c.seconds[k], 1) + ' s here, ' + num((100 * c.seconds[k]) / (c.total || 1), 1) + '% of the ride<br>injector ' +
        num(c.meanInj[k], 2) + ' ms, advance ' + num(c.meanAdv[k], 1) + '°'
      : 'not visited in this log');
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
    const grid = Log.GRIDS[state.grid], sc = gridScale(), r = ramp();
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
      g.fillText(String(grid.deg[i]), p.x, p.y);
    }
    g.fillStyle = css.ink;
    let p = out(0, yEdge, 0, yEdge, 36); g.fillText('rpm × 1000', p.x, p.y);
    p = out(xEdge, 0, xEdge, 0, 50); g.fillText('throttle, °', p.x, p.y);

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
  }

  function fillCellTable() {
    const c = state.cells, grid = Log.GRIDS[state.grid];
    const order = Array.from({ length: 256 }, (_, k) => k).filter((k) => c.count[k]).sort((a, b) => c.seconds[b] - c.seconds[a]).slice(0, 12);
    $('cellTable').tBodies[0].innerHTML = order.map((k) =>
      '<tr><td>' + grid.rpm[k % 16] + ' rpm</td><td>' + grid.deg[k >> 4] + '°</td><td>' + num(c.seconds[k], 1) + ' s</td><td>' +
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

  function drawAll() {
    if (!state.log) return;
    readCss();
    drawTimeline(); drawReadout(); drawGrid();
  }

  function init() {
    readCss();
    $('openBtn').addEventListener('click', () => $('fileInput').click());
    $('fileInput').addEventListener('change', (e) => { if (e.target.files[0]) openFile(e.target.files[0]); e.target.value = ''; });
    $('sampleBtn').addEventListener('click', () => {
      fetch('sample-ride.csv').then((r) => { if (!r.ok) throw new Error(String(r.status)); return r.text(); })
        .then((text) => open(text, 'sample-ride.csv', true))
        .catch(() => showError('Could not fetch the sample ride. If you opened this page straight from a folder, use Open a log instead.'));
    });
    window.addEventListener('dragover', (e) => { e.preventDefault(); document.body.classList.add('dragging'); });
    window.addEventListener('dragleave', (e) => { if (!e.relatedTarget) document.body.classList.remove('dragging'); });
    window.addEventListener('drop', (e) => {
      e.preventDefault(); document.body.classList.remove('dragging');
      const f = e.dataTransfer && e.dataTransfer.files[0];
      if (f) openFile(f);
    });
    chips($('mapChips'), MAP_CHANNELS, () => state.mapChannel, (i) => { state.mapChannel = i; drawTrack(); });
    chips($('gridChips'), GRID_MODES, () => state.gridMode, (i) => { state.gridMode = i; drawGrid(); });
    chips($('viewChips'), GRID_VIEWS, () => state.gridView, (i) => { state.gridView = i; $('tip').hidden = true; drawGrid(); });
    wireSurface();
    $('gridSelect').addEventListener('change', (e) => { state.grid = e.target.value; if (state.log) { recomputeCells(); drawGrid(); drawReadout(); } });
    wireTimeline(); wireGrid();
    new ResizeObserver(() => drawAll()).observe(document.body);
    window.matchMedia('(prefers-color-scheme: dark)').addEventListener('change', drawAll);
    if (document.fonts && document.fonts.ready) document.fonts.ready.then(drawAll);
    // ?sample in the address opens the sample ride straight away
    if (new URLSearchParams(location.search).has('sample')) $('sampleBtn').click();
  }

  // exposed so the page can be driven from a test
  window.M16Viewer = { state, open, setCursor };
  init();
})();
