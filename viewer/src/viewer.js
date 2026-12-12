// Drive Test Viewer: one drive on a map, a signal timeline per SIM, and every value for any second.
// The coverage rules come from the shared rules module (Rules), the same code the app runs, so a
// spot reads the same here, in ATAK and in the app's exports (docs/adr/0005).
'use strict';

(() => {
  const $ = (sel) => document.querySelector(sel);
  const el = (tag, attrs = {}, ...kids) => {
    const e = document.createElement(tag);
    for (const [k, v] of Object.entries(attrs)) {
      if (v == null) continue;
      if (k === 'class') e.className = v;
      else if (k === 'text') e.textContent = v;
      else if (k.startsWith('on')) e.addEventListener(k.slice(2), v);
      else e.setAttribute(k, v);
    }
    for (const k of kids) if (k != null) e.append(k);
    return e;
  };

  const state = {
    drives: [],
    open: null,        // the drive on screen (see openDrive)
    selected: -1,      // index of the selected second
    view: null,        // [startMs, endMs] shown on the timeline
    mode: 'drive',     // 'drive' (one drive) or 'hex' (hex map of the library)
  };

  // ---------------------------------------------------------------- Drive Library

  async function pickFolder() {
    if (window.showDirectoryPicker) {
      let dir;
      try { dir = await window.showDirectoryPicker({ id: 'drive-library', mode: 'read' }); } catch (_) { return; }
      await openFolder(dir);
    } else {
      $('#folder-input').click();
    }
  }

  async function openFolder(dir) {
    setBusy('Reading the Drive Library…');
    try {
      showDrives(await Library.fromDirectoryHandle(dir, (n) => setBusy(`Reading the Drive Library… ${n} drives found`)), dir.name);
    } finally { setBusy(null); }
  }

  async function addFiles(files, label) {
    setBusy('Reading drives…');
    try { showDrives(await Library.fromFiles(files, (n) => setBusy(`Reading drives… ${n} found`)), label); }
    finally { setBusy(null); }
  }

  function showDrives(drives, label) {
    const known = new Set(state.drives.map((d) => d.id));
    for (const d of drives) if (!known.has(d.id)) state.drives.push(d);
    state.drives.sort((a, b) => (b.runName > a.runName ? 1 : b.runName < a.runName ? -1 : 0));
    $('#library-name').textContent = label ? `${label}: ${state.drives.length} drive${state.drives.length === 1 ? '' : 's'}` : '';
    Quality.checkAll(state.drives, qualityChanged);
    renderDriveList();
    if (!drives.length) toast('No drives found there. A drive is a Signal Probe raw data ZIP (Share raw data in the app).');
    else if (!state.open && state.drives.length === 1 && state.mode === 'drive') openDrive(state.drives[0]);
  }

  function renderDriveList() {
    const q = $('#drive-search').value.trim().toLowerCase();
    const hideExcluded = prefs.hideExcluded;
    const list = $('#drive-list');
    list.replaceChildren();
    let hidden = 0;
    for (const d of state.drives) {
      if (q && !(d.name + ' ' + d.started + ' ' + d.path).toLowerCase().includes(q)) continue;
      const excluded = !!(d.review && d.review.excluded);
      if (excluded && hideExcluded && !(state.open && state.open.entry === d)) { hidden++; continue; }
      const mins = Math.max(1, Math.round(d.seconds / 60));
      const quality = Quality.known(d);
      const badges = el('span', { class: 'badges' });
      if (excluded) badges.append(el('span', { class: 'badge excluded', title: d.review.reason || '', text: 'Excluded' }));
      if (d.partialSavedAt !== null && d.partialSavedAt !== undefined) {
        const at = new Date(d.partialSavedAt);
        const when = isNaN(at) ? '' : ' ' + at.toLocaleString([], { month: 'short', day: 'numeric', hour: 'numeric', minute: '2-digit' });
        badges.append(el('span', { class: 'badge flag', text: 'Saved mid-drive' + when,
          title: 'An auto-save made while the phone was still recording. The drive may continue past this point: the copy saved when the driver pressed Stop replaces this file.' }));
      }
      if (quality && quality.flags.length) {
        badges.append(el('span', {
          class: 'badge flag',
          title: quality.flags.map((f) => f.title).join(', '),
          text: quality.flags.length === 1 ? quality.flags[0].title : `${quality.flags.length} quality flags`,
        }));
      } else if (!quality && Quality.isChecking(d)) badges.append(el('span', { class: 'badge checking', text: 'Checking…' }));
      const item = el('button', {
        class: 'drive' + (state.open && state.open.entry === d ? ' current' : '') + (excluded ? ' is-excluded' : ''),
        title: d.path,
        onclick: () => { if (state.mode === 'hex') setMode('drive'); openDrive(d); },
      },
      el('span', { class: 'drive-name', text: d.name }),
      el('span', { class: 'drive-meta', text: `${d.label ? d.started + ' · ' : ''}${d.estimated ? 'about ' : ''}${mins} min` }),
      badges.childNodes.length ? badges : null);
      list.append(item);
    }
    $('#hidden-count').textContent = hidden ? `(${hidden})` : '';
    $('#library-empty').hidden = state.drives.length > 0;
    $('#convert-tak').hidden = state.drives.length === 0;
  }

  // A drive's quality check finished: update its badge, and its Quality section if it is open.
  let listQueued = false;
  function qualityChanged(d) {
    if (!listQueued) { listQueued = true; requestAnimationFrame(() => { listQueued = false; renderDriveList(); }); }
    if (state.mode === 'hex') queueHexRefresh();
    if (state.open && state.open.entry === d) renderSummary();
  }

  // ---------------------------------------------------------------- Convert all drives for TAK
  // Past drives were sent to TAK as dots. This remakes every drive in the library (excluded ones left
  // out) as a TAK data package with the Coverage Line, one package per drive, all in one ZIP. Each
  // package keeps the id the phone gave it, so importing it into TAK replaces that drive's old copy.
  async function convertAllForTak() {
    const drives = state.drives.filter((d) => !(d.review && d.review.excluded));
    if (!drives.length) { toast('No drives to convert. Open your Drive Library folder first.'); return; }
    const zip = new Rules.ZipBuilder();
    const skipped = [];
    let done = 0;
    try {
      for (let i = 0; i < drives.length; i++) {
        const d = drives[i];
        setBusy(`Converting drive ${i + 1} of ${drives.length}: ${d.name}…`);
        await nextFrame();
        try {
          const [ticks, device, meta, speedTests] = await Promise.all([d.read('ticks.jsonl'), d.read('device.json'), d.read('meta.json'), d.read('speedtests.jsonl')]);
          const drive = new Rules.ViewerDrive(ticks, device, meta, d.runName);
          drive.addSpeedTests(speedTests);
          const pkg = drive.takPackage();
          if (!pkg) { skipped.push(`${d.name} (no GPS)`); continue; }
          const packed = new Uint8Array(await (await Library.compressZip(new Uint8Array(pkg.buffer, pkg.byteOffset, pkg.length))).arrayBuffer());
          zip.add(`${drive.fileBase}-TAK.zip`, new Int8Array(packed.buffer));
          done++;
        } catch (err) {
          console.error(err);
          skipped.push(d.name);
        }
      }
      if (!done) { toast('None of the drives could be converted' + (skipped.length ? `: ${skipped.join(', ')}` : '.')); return; }
      const bytes = zip.finish();
      const day = new Date().toISOString().slice(0, 10).replace(/-/g, '');
      saveBlob(new Blob([new Uint8Array(bytes.buffer, bytes.byteOffset, bytes.length)], { type: 'application/zip' }), `SignalProbe-TAK-coverage-line-${day}.zip`);
      const excluded = state.drives.length - drives.length;
      toast(`Converted ${done} drive${done === 1 ? '' : 's'} to TAK packages with the coverage line.` +
        (excluded ? ` ${excluded} excluded left out.` : '') + (skipped.length ? ` Skipped: ${skipped.join(', ')}.` : ''));
    } finally { setBusy(null); }
  }

  // ---------------------------------------------------------------- Opening a drive

  async function openDrive(entry) {
    setBusy(`Opening ${entry.name}…`);
    await nextFrame();
    try {
      const [ticks, device, meta, speedTests] = await Promise.all([entry.read('ticks.jsonl'), entry.read('device.json'), entry.read('meta.json'), entry.read('speedtests.jsonl')]);
      await nextFrame();
      const drive = new Rules.ViewerDrive(ticks, device, meta, entry.runName);
      drive.addSpeedTests(speedTests);   // app 0.12 and later; older drives have none
      const tl = JSON.parse(drive.timelineJson());
      const layers = JSON.parse(drive.layersJson());
      const icons = JSON.parse(drive.iconsJson());
      let deviceInfo = null;
      try { deviceInfo = JSON.parse(device || 'null'); } catch (_) { /* shown as unknown */ }
      state.open = buildModel(entry, drive, tl, layers, icons, deviceInfo);
      state.selected = -1;
      state.view = null;
      $('#welcome').hidden = true;
      $('#workspace').hidden = false;
      map.invalidateSize();   // the map was sized while hidden
      renderDriveList();
      drawMap();
      renderSummary();
      Quality.of(entry).then(() => qualityChanged(entry), (err) => console.warn('Quality check failed', err));
      showTab('drive');
      resizeTimeline();
    } catch (err) {
      console.error(err);
      toast(`Could not open ${entry.name}: ${err.message || err}`);
    } finally { setBusy(null); }
  }

  // Turns the rules' per-second output into what the timeline draws.
  function buildModel(entry, drive, tl, layers, icons, deviceInfo) {
    const secs = tl.seconds;
    const times = secs.map((s) => Date.parse(s.time));
    const byTime = new Map(secs.map((s, i) => [s.time, i]));
    const sims = new Map();   // sim number -> row model
    secs.forEach((s, i) => {
      for (const p of s.points) {
        if (!sims.has(p.sim)) sims.set(p.sim, { sim: p.sim, title: null, cell: new Array(secs.length).fill(null), sat: new Array(secs.length).fill(null) });
        const row = sims.get(p.sim);
        if (p.link === 'Cell') { row.cell[i] = p; if (!row.title) row.title = p.layer.replace(/ · Cell$/, ''); }
        else row.sat[i] = p;
      }
    });
    const rows = [...sims.values()].sort((a, b) => a.sim - b.sim);
    const speed = speedTests(drive, times);
    return { entry, drive, bands: tl.bands, secs, times, byTime, rows, layers, icons, deviceInfo, speed, problems: findProblems(rows, secs, times) };
  }

  // The Drive's Speed Tests, each with the recorded second it started at ("i") and the color it
  // shows on the timeline: its Standard verdict, or its own profile's for a Spot Test.
  function speedTests(drive, times) {
    const nearest = (t) => {
      let lo = 0, hi = times.length - 1;
      while (lo < hi) { const mid = (lo + hi) >> 1; if (times[mid] < t) lo = mid + 1; else hi = mid; }
      if (lo > 0 && Math.abs(times[lo - 1] - t) < Math.abs(times[lo] - t)) lo--;
      return lo;
    };
    return JSON.parse(drive.speedJson()).map((s, n) => {
      const t = Date.parse(s.time);
      const shown = s.standard || s.video;
      return Object.assign(s, { n, t, i: Number.isNaN(t) || !times.length ? -1 : nearest(t), color: s.cancelled ? '#9aa1ad' : shown ? shown.color : '#9aa1ad' });
    });
  }

  // Stretches where a SIM had no usable service: the dead zones to explain. Short recoveries
  // (under 15 s) are joined into one stretch.
  function findProblems(rows, secs, times) {
    const out = [];
    for (const row of rows) {
      let cur = null;
      const close = () => { if (cur) { out.push(cur); cur = null; } };
      for (let i = 0; i < secs.length; i++) {
        const c = row.cell[i];
        const bad = c && (c.status === 'No Service' || c.status === 'Emergency Only');
        if (bad) {
          if (cur && times[i] - times[cur.end] <= 15000) { cur.end = i; }
          else { close(); cur = { row, start: i, end: i, satSeconds: 0, emergency: 0 }; }
          if (row.sat[i]) cur.satSeconds++;
          if (c.status === 'Emergency Only') cur.emergency++;
        }
      }
      close();
    }
    for (const p of out) {
      p.durationMs = times[p.end] - times[p.start] + 1000;
      p.kind = p.satSeconds > 0 ? 'No tower service (satellite part of the time)' : p.emergency > 0 ? 'No service / emergency only' : 'No service';
    }
    return out.sort((a, b) => a.start - b.start);
  }

  // ---------------------------------------------------------------- Map

  let map, layerControl, mapLayers = [], cursor, track, baseMaps;

  /** Symbol size in pixels for a Strong SIM 1 dot at the current zoom. */
  function symbolBase(z = map.getZoom()) {
    return z >= 17 ? 22 : z >= 15 ? 16 : z >= 13 ? 11 : 8;
  }

  function initMap() {
    map = L.map('map', { preferCanvas: false, zoomControl: true });
    // A person moving or zooming the hex map stops it from re-fitting as drives finish reading.
    for (const ev of ['mousedown', 'wheel', 'touchstart', 'keydown']) map.getContainer().addEventListener(ev, () => { if (state.mode === 'hex') hexUserMoved = true; }, { passive: true });
    // U.S. Geological Survey basemaps: public, no key, and they work from a page opened as a file.
    // (OpenStreetMap's tile servers refuse pages opened from a file, by their usage policy.)
    const usgs = (service, label) => L.tileLayer(
      `https://basemap.nationalmap.gov/arcgis/rest/services/${service}/MapServer/tile/{z}/{y}/{x}`,
      { maxNativeZoom: 16, maxZoom: 19, attribution: `${label}: <a href="https://www.usgs.gov/the-national-map">USGS The National Map</a>` });
    baseMaps = { 'Topo map': usgs('USGSTopo', 'Topo'), 'Aerial imagery': usgs('USGSImageryOnly', 'Imagery') };
    baseMaps['Topo map'].addTo(map);
    map.setView([39.8, -98.6], 4);   // the lower 48 states, until a drive is open
    map.createPane('cursor').style.zIndex = 650;
  }

  function drawMap() {
    const m = state.open;
    for (const l of mapLayers) { map.removeLayer(l); }
    if (layerControl) layerControl.remove();
    if (track) map.removeLayer(track);
    mapLayers = [];
    layerControl = L.control.layers(baseMaps, null, { collapsed: false, position: 'topright' }).addTo(map);

    const path = [];
    m.secs.forEach((s) => { if (s.lat != null) path.push([s.lat, s.lon]); });
    track = L.polyline(path, { color: '#5b6472', weight: 2, opacity: 0.45, interactive: false }).addTo(map);
    layerControl.addOverlay(track, 'Route');

    // All points are painted on one canvas (pointlayer.js): one picture per point was too slow
    // for long drives. Same symbols as the exports, and each Map Layer still switches on and off.
    const images = {};
    for (const [name, b64] of Object.entries(m.icons)) {
      const img = new Image();
      img.onload = () => points && points._redraw();
      img.src = 'data:image/png;base64,' + b64;
      images[name] = img;
    }
    // Drawing order, bottom first: SIM 2's larger diamonds, then SIM 1's dots, then satellite rings
    // (hollow) on top of both.
    // Speed Test squares go on top of everything.
    const rank = (l) => (l.link === 'Speed' ? 3 : l.link === 'Satellite' ? 2 : l.slot === 0 ? 1 : 0);
    const ordered = [...m.layers.layers].sort((a, b) => rank(a) - rank(b) || a.slot - b.slot);
    const points = new PointLayer(ordered.map((layer) => ({
      points: layer.features.map((f) => ({
        lat: f.geometry.coordinates[1], lon: f.geometry.coordinates[0],
        icon: f.icon, scale: f.scale, title: f.properties.title,
        data: f.speedTest != null ? 'speed:' + f.speedTest : f.properties.time,
      })),
    })), {
      images,
      // Symbols grow as you zoom in, so a zoomed-out drive doesn't turn into a solid smear.
      sizeAt: symbolBase,
      onClick: (data) => {
        if (String(data).startsWith('speed:')) { selectSpeed(m.speed[+String(data).slice(6)], { pan: false }); return; }
        const i = m.byTime.get(data); if (i != null) select(i, { pan: false });
      },
    });
    // The Coverage Line, as in the TAK files: one colored line per stretch, shown by default. A tapped
    // stretch says what it says in ATAK and moves the timeline to its start.
    const cov = JSON.parse(m.drive.coverageLineJson());
    // Cell lines first; the thinner satellite line on top shows blue inside a black No Service stretch.
    for (const layer of [...cov.layers].sort((a, b) => (a.link === 'Satellite') - (b.link === 'Satellite'))) {
      const group = L.layerGroup(layer.stretches.map((st) => {
        const line = L.polyline(st.lonLat.map(([lon, lat]) => [lat, lon]),
          { color: st.hex, weight: layer.width, opacity: 0.95, lineCap: 'round', lineJoin: 'round', className: 'coverage-line' });
        line.bindTooltip(escapeHtml(st.name), { sticky: true });
        line.on('click', (e) => {
          L.popup().setLatLng(e.latlng).setContent(st.details.map(escapeHtml).join('<br>')).openOn(map);
          const i = st.start != null ? m.byTime.get(st.start) : null;
          if (i != null) select(i, { pan: false });
        });
        return line;
      })).addTo(map);
      mapLayers.push(group);
      layerControl.addOverlay(group, `Coverage line: ${escapeHtml(layer.title)} <span class="count">${layer.stretches.length}</span>`);
    }

    points.addTo(map);
    mapLayers.push(points);
    // The layer list keeps its export order (cell layers, then satellite, then Speed Test Layers).
    // Signal dots start hidden, behind the Coverage Line; switch a layer's dots on for every reading.
    const linkOrder = { Cell: 0, Satellite: 1, Speed: 2 };
    const listed = [...m.layers.layers].sort((a, b) => (a.link === b.link ? a.slot - b.slot : linkOrder[a.link] - linkOrder[b.link]));
    for (const layer of listed) {
      const i = ordered.indexOf(layer);
      const speed = layer.link === 'Speed';
      const toggle = points.toggleFor(i);
      if (speed) toggle.addTo(map); else points.setVisible(i, false);
      mapLayers.push(toggle);
      layerControl.addOverlay(toggle, `${speed ? '' : 'Dots: '}${escapeHtml(layer.title)} <span class="count">${layer.features.length}</span>`);
    }
    mapLayers.push(track);
    cursor = L.circleMarker([0, 0], { pane: 'cursor', radius: 13, color: '#111', weight: 3, fill: false, opacity: 0 }).addTo(map);
    mapLayers.push(cursor);
    if (path.length) map.fitBounds(L.latLngBounds(path).pad(0.05));
  }

  function moveCursor(i, pan) {
    const s = state.open.secs[i];
    if (!s || s.lat == null) { cursor.setStyle({ opacity: 0 }); return; }
    cursor.setLatLng([s.lat, s.lon]).setStyle({ opacity: 1 });
    if (pan && !map.getBounds().pad(-0.15).contains([s.lat, s.lon])) map.panTo([s.lat, s.lon]);
  }

  function fitMapTo(a, b) {
    const pts = [];
    for (let i = a; i <= b; i++) { const s = state.open.secs[i]; if (s.lat != null) pts.push([s.lat, s.lon]); }
    if (pts.length) map.fitBounds(L.latLngBounds(pts).pad(0.35), { maxZoom: 16 });
  }

  // ---------------------------------------------------------------- Timeline

  const TL = { gutter: 132, top: 6, axis: 22, strength: 84, status: 16, small: 12, gap: 12 };
  const canvas = () => $('#timeline');
  let hoverIndex = -1, drag = null;

  // Ranks for picking the worst second in a pixel column.
  const STATUS_RANK = { 'No Service': 5, 'Emergency Only': 4, 'Degraded': 3, 'In Service': 1 };

  function layoutRows() {
    const m = state.open;
    const rows = [];
    let y = TL.top;
    for (const r of m.rows) {
      rows.push({ kind: 'title', r, y }); y += 18;
      rows.push({ kind: 'strength', r, y, h: TL.strength, label: 'Signal (dBm)' }); y += TL.strength + 4;
      rows.push({ kind: 'status', r, y, h: TL.status, label: 'Service' }); y += TL.status + 4;
      if (r.sat.some(Boolean)) { rows.push({ kind: 'sat', r, y, h: TL.small, label: 'Satellite' }); y += TL.small + 4; }
      rows.push({ kind: 'stale', r, y, h: TL.small, label: 'No fresh reading' }); y += TL.small + TL.gap;
    }
    rows.push({ kind: 'data', y, h: TL.small, label: 'Data checks' }); y += TL.small + 4;
    if (state.open.speed.length) { rows.push({ kind: 'speed', y, h: TL.small, label: 'Speed tests' }); y += TL.small + 4; }
    rows.push({ kind: 'gps', y, h: TL.small, label: 'No GPS fix' }); y += TL.small + 6;
    return { rows, height: y + TL.axis };
  }

  function resizeTimeline() {
    if (!state.open) return;
    const c = canvas();
    const { height } = layoutRows();
    const w = c.parentElement.clientWidth;
    if (w < TL.gutter + 40) return;   // the timeline is hidden
    const dpr = window.devicePixelRatio || 1;
    c.style.width = w + 'px'; c.style.height = height + 'px';
    c.width = Math.round(w * dpr); c.height = Math.round(height * dpr);
    drawTimeline();
  }

  function viewRange() {
    const m = state.open;
    return state.view || [m.times[0], m.times[m.times.length - 1] + 1000];
  }
  const xOf = (t, w) => { const [a, b] = viewRange(); return TL.gutter + ((t - a) / (b - a)) * (w - TL.gutter - 8); };
  const tOf = (x, w) => { const [a, b] = viewRange(); return a + ((x - TL.gutter) / (w - TL.gutter - 8)) * (b - a); };

  function indexAt(t) {
    const ts = state.open.times;
    let lo = 0, hi = ts.length - 1;
    while (lo < hi) { const mid = (lo + hi) >> 1; if (ts[mid] < t) lo = mid + 1; else hi = mid; }
    if (lo > 0 && Math.abs(ts[lo - 1] - t) < Math.abs(ts[lo] - t)) lo--;
    return lo;
  }

  // The timeline's own colors (text, tracks, guide lines) follow the color theme; the coverage
  // colors themselves never change, so they always match the map and the exports.
  let colorCache = null;
  function themeColors() {
    if (!colorCache) {
      const css = getComputedStyle(document.documentElement);
      const v = (name) => css.getPropertyValue(name).trim();
      colorCache = { ink: v('--ink'), muted: v('--muted'), panel: v('--panel'), track: v('--tl-track'), grid: v('--tl-grid'),
        gridText: v('--tl-grid-text'), tick: v('--tl-tick'), mark: v('--tl-mark'), hover: v('--tl-hover') };
    }
    return colorCache;
  }

  function drawTimeline() {
    const m = state.open;
    if (!m) return;
    const c = canvas();
    const dpr = window.devicePixelRatio || 1;
    const w = c.width / dpr, h = c.height / dpr;
    if (w < TL.gutter + 40) return;
    const g = c.getContext('2d');
    g.setTransform(dpr, 0, 0, dpr, 0, 0);
    g.clearRect(0, 0, w, h);
    g.font = '11px system-ui, sans-serif';
    g.textBaseline = 'middle';
    const C = themeColors();

    const [va, vb] = viewRange();
    const first = Math.max(0, indexAt(va) - 1), last = Math.min(m.times.length - 1, indexAt(vb) + 1);
    const plotW = w - TL.gutter - 8;
    const colW = Math.max(1, plotW / ((vb - va) / 1000));
    const { rows } = layoutRows();

    // For each pixel column keep the worst second, so a short dead zone still shows when zoomed out.
    const cols = Math.ceil(plotW) + 1;
    const colOf = (i) => Math.floor(xOf(m.times[i], w) - TL.gutter);

    for (const row of rows) {
      if (row.kind === 'title') {
        g.fillStyle = C.ink; g.font = '600 12px system-ui, sans-serif';
        g.fillText(row.r.title || `SIM ${row.r.sim}`, 8, row.y + 6);
        g.font = '11px system-ui, sans-serif';
        continue;
      }
      if (row.label) { g.fillStyle = C.muted; g.fillText(row.label, 8, row.kind === 'strength' ? row.y + 8 : row.y + row.h / 2); }
      g.fillStyle = C.track;
      g.fillRect(TL.gutter, row.y, plotW, row.h);

      if (row.kind === 'strength') drawStrength(g, row, m, first, last, w, colW);
      else if (row.kind === 'speed') drawSpeed(g, row, m, w);
      else {
        const best = new Array(cols).fill(null);
        for (let i = first; i <= last; i++) {
          const col = colOf(i);
          if (col < 0 || col >= cols) continue;
          const v = rowValue(row, m, i);
          if (v && (!best[col] || v.rank > best[col].rank)) best[col] = v;
        }
        for (let col = 0; col < cols; col++) {
          const v = best[col];
          if (!v) continue;
          g.fillStyle = v.color;
          g.fillRect(TL.gutter + col, row.y, Math.max(1, Math.ceil(colW)), row.h);
        }
      }
    }
    drawGaps(g, m, first, last, w, rows);
    drawAxis(g, w, h);

    // Selected and hovered seconds.
    const mark = (i, color, width) => {
      if (i < 0) return;
      const x = xOf(m.times[i] + 500, w);
      if (x < TL.gutter || x > w - 8) return;
      g.strokeStyle = color; g.lineWidth = width;
      g.beginPath(); g.moveTo(x, TL.top); g.lineTo(x, h - TL.axis); g.stroke();
    };
    mark(hoverIndex, C.hover, 1);
    mark(state.selected, C.mark, 2);
    if (drag && drag.moved) {
      g.fillStyle = 'rgba(37, 99, 235, 0.15)';
      g.fillRect(Math.min(drag.x0, drag.x1), TL.top, Math.abs(drag.x1 - drag.x0), h - TL.axis - TL.top);
    }
  }

  function rowValue(row, m, i) {
    const bands = m.bands;
    switch (row.kind) {
      case 'status': {
        const c = row.r.cell[i];
        if (!c) return null;
        return { color: bands[c.band] || '#9E9E9E', rank: STATUS_RANK[c.status] || 0 };
      }
      case 'sat': return row.r.sat[i] ? { color: '#1A3A8F', rank: 1 } : null;
      case 'stale': {
        const p = row.r.sat[i] || row.r.cell[i];
        return p && p.source === 'No fresh reading' && p.status !== 'No Service' && p.status !== 'Emergency Only'
          ? { color: '#9aa1ad', rank: 1 } : null;
      }
      case 'data': {
        const s = m.secs[i];
        if (s.dataOk == null) return null;
        return s.dataOk ? { color: '#2e9d5b', rank: 1 } : { color: '#d4333b', rank: 2 };
      }
      case 'gps': return m.secs[i].lat == null ? { color: '#e0a526', rank: 1 } : null;
    }
    return null;
  }

  // dBm as bars from the bottom (-130) up (-65), colored by Color Band, with guide lines at the band edges.
  function drawStrength(g, row, m, first, last, w, colW) {
    const lo = -130, hi = -65;
    const yOf = (dbm) => row.y + row.h - ((Math.max(lo, Math.min(hi, dbm)) - lo) / (hi - lo)) * row.h;
    const C = themeColors();
    g.strokeStyle = C.grid; g.lineWidth = 1; g.fillStyle = C.gridText; g.font = '10px system-ui, sans-serif';
    for (const edge of [-90, -105, -115]) {
      const y = Math.round(yOf(edge)) + 0.5;
      g.beginPath(); g.moveTo(TL.gutter, y); g.lineTo(w - 8, y); g.stroke();
      g.fillText(String(edge), TL.gutter - 30, y);
    }
    g.font = '11px system-ui, sans-serif';
    const plotW = w - TL.gutter - 8;
    const cols = Math.ceil(plotW) + 1;
    const worst = new Array(cols).fill(null);
    for (let i = first; i <= last; i++) {
      const c = row.r.cell[i];
      if (!c || c.dbm == null) continue;
      const col = Math.floor(xOf(m.times[i], w) - TL.gutter);
      if (col < 0 || col >= cols) continue;
      if (!worst[col] || c.dbm < worst[col].dbm) worst[col] = c;
    }
    for (let col = 0; col < cols; col++) {
      const c = worst[col];
      if (!c) continue;
      const y = yOf(c.dbm);
      g.fillStyle = m.bands[c.band] || '#9E9E9E';
      g.fillRect(TL.gutter + col, y, Math.max(1, Math.ceil(colW)), row.y + row.h - y);
    }
  }

  // Each Speed Test as a bar for as long as it ran (at least a square), in its verdict color.
  function drawSpeed(g, row, m, w) {
    for (const s of m.speed) {
      if (s.i < 0) continue;
      const x0 = xOf(s.t, w);
      const x1 = Math.max(x0 + row.h, xOf(s.t + (s.durationS || 0) * 1000, w));
      if (x1 < TL.gutter || x0 > w - 8) continue;
      const a = Math.max(TL.gutter, x0), b = Math.min(w - 8, x1);
      g.fillStyle = s.color;
      g.fillRect(a, row.y, b - a, row.h);
      if (s.kind === 'spot') { g.strokeStyle = themeColors().ink; g.lineWidth = 1; g.strokeRect(a + 0.5, row.y + 0.5, b - a - 1, row.h - 1); }
    }
  }

  /** The Speed Test drawn at timeline x (within a few pixels), or null. */
  function speedAt(x, w) {
    const m = state.open;
    let best = null, bestD = 6;
    for (const s of m.speed) {
      if (s.i < 0) continue;
      const x0 = xOf(s.t, w), x1 = Math.max(x0 + TL.small, xOf(s.t + (s.durationS || 0) * 1000, w));
      const d = x < x0 ? x0 - x : x > x1 ? x - x1 : 0;
      if (d < bestD) { best = s; bestD = d; }
    }
    return best;
  }

  /** The Speed Test that covers second [i], if one was running then. */
  function speedDuring(i) {
    const m = state.open;
    const t = m.times[i];
    return m.speed.find((s) => s.i >= 0 && t >= s.t - 500 && t <= s.t + Math.max(1, s.durationS || 0) * 1000 + 500) || null;
  }

  // Stretches with no recording at all (app stopped or phone off), hatched.
  function drawGaps(g, m, first, last, w, rows) {
    const top = TL.top + 14, bottom = rows[rows.length - 1].y + TL.small;
    for (let i = Math.max(first, 1); i <= last; i++) {
      if (m.times[i] - m.times[i - 1] <= 5000) continue;
      const x0 = Math.max(TL.gutter, xOf(m.times[i - 1] + 1000, w)), x1 = Math.min(w - 8, xOf(m.times[i], w));
      if (x1 - x0 < 1) continue;
      g.save();
      g.beginPath(); g.rect(x0, top, x1 - x0, bottom - top); g.clip();
      g.fillStyle = themeColors().panel; g.fillRect(x0, top, x1 - x0, bottom - top);
      g.strokeStyle = 'rgba(120,120,120,0.35)'; g.lineWidth = 1;
      g.beginPath();
      for (let x = x0 - (bottom - top); x < x1; x += 6) { g.moveTo(x, bottom); g.lineTo(x + (bottom - top), top); }
      g.stroke();
      g.restore();
    }
  }

  function drawAxis(g, w, h) {
    const [a, b] = viewRange();
    const span = (b - a) / 1000;
    const steps = [10, 30, 60, 120, 300, 600, 900, 1800, 3600, 7200];
    const step = (steps.find((s) => span / s <= (w - TL.gutter) / 90) || 7200) * 1000;
    const C = themeColors();
    g.fillStyle = C.muted; g.strokeStyle = C.tick; g.textBaseline = 'top';
    for (let t = Math.ceil(a / step) * step; t <= b; t += step) {
      const x = Math.round(xOf(t, w)) + 0.5;
      g.beginPath(); g.moveTo(x, h - TL.axis); g.lineTo(x, h - TL.axis + 4); g.stroke();
      const label = new Date(t).toLocaleTimeString([], step < 60000 ? { hour: 'numeric', minute: '2-digit', second: '2-digit' } : { hour: 'numeric', minute: '2-digit' });
      g.fillText(label, x - g.measureText(label).width / 2, h - TL.axis + 6);
    }
    g.textBaseline = 'middle';
  }

  function initTimeline() {
    const c = canvas();
    const local = (e) => { const r = c.getBoundingClientRect(); return [e.clientX - r.left, e.clientY - r.top, r.width]; };
    c.addEventListener('mousemove', (e) => {
      if (!state.open) return;
      const [x, y, w] = local(e);
      if (drag) { drag.x1 = Math.max(TL.gutter, Math.min(w - 8, x)); drag.moved = drag.moved || Math.abs(drag.x1 - drag.x0) > 4; }
      hoverIndex = x >= TL.gutter ? indexAt(tOf(x, w)) : -1;
      drawTimeline();
      showTip(e, hoverIndex, y);
    });
    c.addEventListener('mouseleave', () => { hoverIndex = -1; $('#tip').hidden = true; if (state.open) drawTimeline(); });
    c.addEventListener('mousedown', (e) => {
      if (!state.open) return;
      const [x, y] = local(e);
      if (x < TL.gutter) return;
      drag = { x0: x, x1: x, y0: y, moved: false };
    });
    window.addEventListener('mouseup', (e) => {
      if (!drag || !state.open) { drag = null; return; }
      const [, , w] = local(e);
      const d = drag; drag = null;
      if (d.moved) {
        const a = tOf(Math.min(d.x0, d.x1), w), b = tOf(Math.max(d.x0, d.x1), w);
        if (b - a >= 10000) state.view = [a, b];
        drawTimeline();
        updateZoomNote();
      } else {
        const row = layoutRows().rows.find((r) => r.kind === 'speed');
        const hit = row && d.y0 >= row.y - 3 && d.y0 <= row.y + row.h + 3 ? speedAt(d.x0, w) : null;
        if (hit) selectSpeed(hit, { pan: true });
        else select(indexAt(tOf(d.x0, w)), { pan: true });
      }
    });
    c.addEventListener('dblclick', () => { state.view = null; drawTimeline(); updateZoomNote(); });
    window.addEventListener('resize', () => { resizeTimeline(); });
    window.addEventListener('keydown', (e) => {
      if (!state.open || e.target.closest('input, textarea, select')) return;
      if (e.key === 'ArrowRight' || e.key === 'ArrowLeft') {
        const step = (e.shiftKey ? 10 : 1) * (e.key === 'ArrowRight' ? 1 : -1);
        select(Math.max(0, Math.min(state.open.secs.length - 1, (state.selected < 0 ? 0 : state.selected) + step)), { pan: true });
        e.preventDefault();
      } else if (e.key === 'Escape') { state.view = null; drawTimeline(); updateZoomNote(); }
    });
    $('#zoom-reset').addEventListener('click', () => { state.view = null; drawTimeline(); updateZoomNote(); });
  }

  function updateZoomNote() { $('#zoom-reset').hidden = !state.view; }

  function showTip(e, i, y) {
    const tip = $('#tip');
    if (i < 0) { tip.hidden = true; return; }
    const m = state.open;
    const s = m.secs[i];
    const lines = [fmtTime(m.times[i], true)];
    for (const r of m.rows) {
      const c = r.cell[i], sat = r.sat[i];
      if (sat) lines.push(`SIM ${r.sim}: satellite${sat.satLevel != null ? ' level ' + sat.satLevel : ''}`);
      else if (c) lines.push(`SIM ${r.sim}: ${c.dbm != null ? c.dbm + ' dBm, ' : ''}${c.status}${c.network && c.network !== 'None' ? ', ' + c.network : ''}`);
    }
    if (s.dataOk != null) lines.push(`Data check ${s.dataOk ? 'OK' : 'FAILED'}`);
    const sp = speedDuring(i);
    if (sp) lines.push(`Speed test: ${speedLine(sp)}`);
    if (s.lat == null) lines.push('No GPS fix');
    tip.textContent = lines.join('\n');
    tip.hidden = false;
    const r = canvas().getBoundingClientRect();
    tip.style.left = Math.min(e.clientX + 14, window.innerWidth - tip.offsetWidth - 8) + 'px';
    tip.style.top = Math.max(8, r.top + y - tip.offsetHeight - 10) + 'px';
  }

  // ---------------------------------------------------------------- Selection and details

  function select(i, { pan = true } = {}) {
    state.selected = i;
    const m = state.open;
    // Keep the selected second on the timeline.
    const [a, b] = viewRange();
    if (state.view && (m.times[i] < a || m.times[i] > b)) {
      const half = (b - a) / 2;
      state.view = [m.times[i] - half, m.times[i] + half];
    }
    drawTimeline();
    moveCursor(i, pan);
    renderSecond(i);
    showTab('second');
  }

  function selectSpeed(s, { pan = true } = {}) {
    if (!s || s.i < 0) return;
    select(s.i, { pan });
  }

  /** "Pass ↓ 23.4 ↑ 5.1 Mbps", or why there's no result. */
  function speedLine(s) {
    if (s.cancelled) return 'cancelled (not counted)';
    const v = s.standard || s.video;
    return v ? v.title : 'not judged';
  }

  const mbps = (x) => (x == null ? '—' : `${(+x).toFixed(1)} Mbps`);
  const ms = (x) => (x == null ? '—' : `${Math.round(x)} ms`);

  function speedCard(s) {
    const chip = (label, v) => v ? el('span', { class: 'chip', style: `background:${v.color};color:${textOn(v.color)}`, text: `${label}: ${v.verdict}` }) : null;
    const kind = s.kind === 'spot' ? `Spot Test (${s.profile})` : 'Automatic test';
    return el('div', { class: 'card speed-card' },
      el('div', { class: 'card-title', text: `Speed test · SIM ${s.sim} ${s.carrier}` }),
      el('div', { class: 'status-line' }, ...[chip('Standard', s.standard), chip('Video Uplink', s.video)].filter(Boolean),
        s.cancelled ? el('span', { class: 'chip', style: 'background:#9aa1ad;color:#111', text: 'Cancelled' }) : null),
      kv([
        ['Kind', `${kind} · ${s.method || 'Full test'}`],
        ['Started', `${fmtTime(s.t, true)}${s.durationS != null ? ` · ran ${s.durationS} s` : ''}`],
        ['Network', `${s.carrier}${s.network ? ' · ' + s.network : ''}`],
        s.connected ? ['Download', mbps(s.down)] : ['Result', `No connection (${s.failure || 'failed'})`],
        s.connected ? ['Upload', mbps(s.up)] : null,
        s.connected ? ['Upload held', `${mbps(s.held)}${s.kind === 'spot' && s.profile === 'Video Uplink' ? ' over 30 s' : ' (8-second test)'}`] : null,
        s.connected && (s.latencyIdle != null || s.latencyLoaded != null)
          ? ['Latency', `${ms(s.latencyIdle)} idle · ${ms(s.latencyLoaded)} busy${s.jitter != null ? ` · jitter ${ms(s.jitter)}` : ''}`] : null,
        s.connected && s.kind === 'spot' && s.profile === 'Video Uplink' && s.videoLatency != null ? ['Latency while sending', ms(s.videoLatency)] : null,
        s.cutOff ? ['Note', 'Cut off before the end'] : null,
        s.inFccHours === false ? ['FCC hours', 'Outside 6 am–10 pm (not counted by the FCC)'] : null,
        s.lat == null ? ['Position', 'No GPS: not on the map'] : null,
      ]));
  }

  function renderSecond(i) {
    const m = state.open;
    const s = m.secs[i];
    const full = JSON.parse(m.drive.secondJson(i));
    const box = $('#second');
    box.replaceChildren();
    box.append(el('div', { class: 'second-head' },
      el('div', { class: 'second-time', text: fmtTime(m.times[i], true) }),
      el('div', { class: 'muted', text: `${fmtDate(m.times[i])} · second ${i + 1} of ${m.secs.length} · ← → to step` })));
    const sp = speedDuring(i);
    if (sp) box.append(speedCard(sp));

    for (const p of full.points) {
      const band = m.bands[p.colorBand] || '#9E9E9E';
      const isSat = p.linkType === 'Satellite';
      const card = el('div', { class: 'card' },
        el('div', { class: 'card-title', text: p.layer }),
        el('div', { class: 'status-line' },
          el('span', { class: 'chip', style: `background:${band};color:${textOn(band)}`, text: isSat ? p.strength : p.serviceStatus }),
          el('span', { class: 'big', text: isSat ? (p.satelliteSignal ? `signal ${p.satelliteSignal}` : 'signal unknown') : p.signalDbm != null ? `${p.signalDbm} dBm` : '' })),
        kv([
          ['Carrier', isSat ? `${p.carrier} (satellite)` : p.network === 'None' ? 'No tower' : `${p.carrier}${p.roaming ? ' (roaming)' : ''} · ${p.network}`],
          ['Strength', p.strength],
          p.signalMetric ? ['Measured as', p.signalMetric] : null,
          ['Signal numbers', signalAge(p)],
          p.lteRsrp != null ? ['LTE', `RSRP ${p.lteRsrp}, RSRQ ${dash(p.lteRsrq)}, SINR ${dash(p.lteSinr)}`] : null,
          p.nrSsRsrp != null ? ['5G', `SS-RSRP ${p.nrSsRsrp}, SINR ${dash(p.nrSsSinr)}`] : null,
          isSat ? ['Satellite found by', p.satelliteDetectedBy] : null,
          p.note ? ['Note', p.note] : null,
        ]));
      box.append(card);
    }
    if (!full.points.length) box.append(el('p', { class: 'muted', text: 'Nothing was recorded for the SIMs this second (radio off).' }));

    box.append(el('div', { class: 'card' },
      el('div', { class: 'card-title', text: 'Where and how' }),
      kv([
        ['Position', s.lat != null ? `${(+s.lat).toFixed(5)}, ${(+s.lon).toFixed(5)}` : 'No GPS fix this second'],
        ['GPS accuracy', s.gpsM != null ? `±${Math.round(s.gpsM)} m` : '—'],
        ['Speed', s.mph != null ? `${s.mph} mph` : '—'],
        ['Data check', s.dataOk == null ? 'none this second' : s.dataOk ? `OK (${s.dataMs} ms)` : `FAILED (${s.dataMs} ms)`],
        full.points[0] && full.points[0].roadHex ? ['Road Hex', full.points[0].roadHex] : null,
      ])));

    const all = el('details', { class: 'card' }, el('summary', { text: 'All values, as exported' }));
    for (const p of full.points) {
      all.append(el('div', { class: 'card-title', text: p.layer }));
      all.append(kv(Object.entries(p).filter(([k]) => !['description', 'layer'].includes(k)).map(([k, v]) => [k, v == null ? '—' : String(v)]), 'mono'));
    }
    box.append(all);
    box.append(el('details', { class: 'card' }, el('summary', { text: 'Raw recording for this second' }),
      el('pre', { class: 'raw', text: JSON.stringify(full.tick, null, 1) })));
  }

  function signalAge(p) {
    if (p.signalSource == null) return '—';
    const age = p.signalAgeMs != null ? fmtAge(p.signalAgeMs) : null;
    if (p.signalSource === 'No fresh reading') return age ? `No fresh reading (newest was ${age} old)` : 'No fresh reading';
    return `${p.signalSource}${age ? `, ${age} old` : ''}`;
  }

  function renderSummary() {
    const m = state.open;
    const box = $('#summary');
    box.replaceChildren();
    const d = m.deviceInfo || {};
    const t0 = m.times[0], t1 = m.times[m.times.length - 1];
    box.append(el('h2', { text: m.drive.name }),
      kv([
        ['Started', `${fmtDate(t0)} ${fmtTime(t0)}`],
        ['Length', fmtDuration(t1 - t0 + 1000) + (m.secs.length < (t1 - t0) / 1000 - 30 ? ` (${fmtDuration(m.secs.length * 1000)} recorded)` : '')],
        ['Phone', [d.manufacturer, d.model].filter(Boolean).join(' ') + (d.android ? ` · Android ${d.android}` : '') || 'unknown'],
        ['SIMs', m.rows.map((r) => r.title || `SIM ${r.sim}`).join(', ') || 'none recorded'],
        ['Map points', m.layers.layers.map((l) => `${l.title}: ${l.features.length}`).join(' · ') || 'none (no GPS)'],
        ['File', m.entry.path],
      ]));

    renderQuality(box, m);

    box.append(el('h3', { text: `Dead zones (${m.problems.length})` }));
    if (!m.problems.length) box.append(el('p', { class: 'muted', text: 'No stretch without service on this drive.' }));
    const list = el('div', { class: 'problems' });
    for (const p of m.problems) {
      list.append(el('button', {
        class: 'problem',
        onclick: () => {
          const pad = Math.max(60000, p.durationMs);
          state.view = [m.times[p.start] - pad, m.times[p.end] + pad];
          updateZoomNote();
          fitMapTo(p.start, p.end);
          select(p.start, { pan: false });
        },
      },
      el('span', { class: 'problem-when', text: `${fmtTime(m.times[p.start])} · ${fmtDuration(p.durationMs)}` }),
      el('span', { class: 'problem-what', text: `${p.row.title || 'SIM ' + p.row.sim}: ${p.kind}` })));
    }
    box.append(list);

    renderSpeedSummary(box, m);

    box.append(el('h3', { text: 'Export this drive' }),
      el('p', { class: 'muted', text: 'The same files the phone makes, with today\'s rules. A TAK package from here replaces the phone\'s copy in TAK.' }),
      el('div', { class: 'exports' },
        el('button', { onclick: () => download('GeoJSON', () => m.drive.geoJsonZip(), `${m.drive.fileBase}-GeoJSON.zip`) , text: 'GeoJSON (CalTopo, ArcGIS)' }),
        el('button', { onclick: () => download('KMZ', () => m.drive.kmzZip(), `${m.drive.fileBase}-KMZ.zip`), text: 'KMZ (TAK, Google Earth): coverage line' }),
        el('button', { onclick: () => download('TAK package', () => m.drive.takPackage(), `${m.drive.fileBase}-TAK.zip`), text: 'TAK data package: coverage line' })));
  }

  // Speed Tests on this drive: a count per verdict for each Speed Profile, then each test.
  function renderSpeedSummary(box, m) {
    if (!m.speed.length) return;
    box.append(el('h3', { text: `Speed tests (${m.speed.length})` }));
    const count = (key) => {
      const c = {};
      for (const s of m.speed) if (s[key]) c[s[key].verdict] = (c[s[key].verdict] || 0) + 1;
      return ['Pass', 'Marginal', 'Fail', 'No connection'].filter((v) => c[v]).map((v) => `${c[v]} ${v}`).join(', ') || 'none';
    };
    const cancelled = m.speed.filter((s) => s.cancelled).length;
    box.append(kv([
      ['Standard', count('standard')],
      ['Video Uplink', count('video')],
      cancelled ? ['Cancelled', `${cancelled} (not counted)`] : null,
    ]));
    const list = el('div', { class: 'problems' });
    for (const s of m.speed) {
      list.append(el('button', { class: 'speed-test', onclick: () => { if (s.lat != null) map.setView([s.lat, s.lon], Math.max(map.getZoom(), 15)); selectSpeed(s, { pan: false }); } },
        el('span', { class: 'problem-when' },
          el('span', { class: 'swatch', style: `background:${s.color}` }),
          document.createTextNode(`${Number.isNaN(s.t) ? '—' : fmtTime(s.t)} · ${s.kind === 'spot' ? 'Spot Test, ' + s.profile : 'Automatic'}`)),
        el('span', { class: 'problem-what', text: speedLine(s) })));
    }
    box.append(list);
  }

  // ---------------------------------------------------------------- Quality and review
  // Quality Flags only warn; a drive test lead decides whether to exclude a drive. The decision is
  // a note beside the drive's file in the Drive Library (docs/adr/0006), so everyone sees it.

  const OTHER_REASONS = ['Wrong vehicle or phone', 'Test or practice drive', 'Other'];
  const FLAG_TITLES = ['Poor GPS', 'GPS jumps', 'Stale readings', 'Pocket/bag placement', 'Short drive'];

  function renderQuality(box, m) {
    const d = m.entry;
    const q = Quality.known(d);
    const review = d.review;
    box.append(el('h3', { text: 'Quality' }));
    if (review && review.excluded) {
      box.append(el('div', { class: 'excluded-banner' },
        el('div', {}, el('strong', { text: 'Excluded: ' }), review.reason || 'no reason given', review.comment ? ` · ${review.comment}` : null),
        el('div', { class: 'small', text: `By ${review.by || 'unknown'}${review.at ? ' on ' + fmtDate(Date.parse(review.at)) : ''}. Its readings stay in the Drive Library but are left out of hex maps.` })));
    }
    if (!q) {
      box.append(el('p', { class: 'muted', text: 'Checking this drive…' }));
    } else {
      box.append(kv([['Phone placement', q.placement || 'Not recorded (recorded before Signal Probe 0.10)']]));
      if (!q.flags.length) box.append(el('p', { class: 'muted', text: 'No quality flags.' }));
      for (const f of q.flags) {
        const at = f.at != null && f.at < m.secs.length ? f.at : null;
        box.append(el('div', { class: 'flag-card' },
          el('div', { class: 'flag-title', text: f.title }),
          el('div', { class: 'flag-detail', text: f.detail }),
          at == null ? null : el('button', {
            class: 'link', text: `Show the first one (${fmtTime(m.times[at], true)})`,
            onclick: () => { fitMapTo(at, Math.min(m.secs.length - 1, at + 30)); select(at, { pan: false }); },
          })));
      }
    }
    renderReviewControls(box, m, q);
  }

  function renderReviewControls(box, m, q) {
    const d = m.entry;
    const excluded = !!(d.review && d.review.excluded);
    const area = el('div', { class: 'review' });
    box.append(area);
    const showButton = () => {
      area.replaceChildren(el('button', {
        class: excluded ? '' : 'danger',
        text: excluded ? 'Include this drive again…' : 'Exclude this drive…',
        disabled: d.place ? null : 'disabled',
        onclick: showForm,
      }));
      if (!d.place) {
        area.append(el('p', { class: 'muted small', text: 'To exclude or include drives, open the Drive Library with "Open Drive Library folder" in Edge or Chrome. Only drive test leads can save there.' }));
      }
      const history = d.review && Array.isArray(d.review.history) ? d.review.history : [];
      if (history.length) {
        const det = el('details', { class: 'history' }, el('summary', { text: `Review history (${history.length})` }));
        for (const h of [...history].reverse()) {
          det.append(el('div', { class: 'small', text: `${h.at ? fmtDate(Date.parse(h.at)) + ' ' + fmtTime(Date.parse(h.at)) : ''} · ${h.by || 'unknown'}: ${h.excluded ? 'Excluded' : 'Included'}${h.reason ? ' (' + h.reason + ')' : ''}${h.comment ? ' · ' + h.comment : ''}` }));
        }
        area.append(det);
      }
    };
    const showForm = () => {
      const raised = q ? q.flags.map((f) => f.title) : [];
      const reasons = [...raised, ...FLAG_TITLES.filter((t) => !raised.includes(t)), ...OTHER_REASONS];
      const reason = el('select', { id: 'review-reason' }, ...reasons.map((r) => el('option', { value: r, text: r })));
      const comment = el('textarea', { id: 'review-comment', rows: '2', placeholder: excluded ? 'Why it can be used again (optional)' : 'Details (needed for Other)' });
      const name = el('input', { id: 'review-name', type: 'text', placeholder: 'Your name' });
      name.value = prefs.reviewer || '';
      const error = el('p', { class: 'form-error', hidden: 'hidden' });
      const save = el('button', { class: excluded ? 'primary' : 'danger', text: excluded ? 'Include again' : 'Exclude drive' });
      save.addEventListener('click', async () => {
        const who = name.value.trim();
        const why = excluded ? '' : reason.value;
        const text = comment.value.trim();
        const problem = !who ? 'Enter your name.' : why === 'Other' && !text ? 'Describe the reason in Details.' : null;
        if (problem) { error.textContent = problem; error.hidden = false; return; }
        const entry = { excluded: !excluded, reason: why, comment: text, by: who, at: new Date().toISOString() };
        const history = d.review && Array.isArray(d.review.history) ? d.review.history : [];
        const note = { kind: 'Signal Probe drive review', version: 1, drive: d.runName, file: d.fileName, ...entry, history: [...history, entry] };
        try {
          await Library.saveReview(d, note);   // asks the browser for permission to save first
        } catch (err) {
          error.textContent = err.message || String(err); error.hidden = false; return;
        }
        setPref({ reviewer: who });
        toast(entry.excluded ? `Excluded. Others see it once OneDrive has synced the folder.` : 'Included again.');
        renderSummary();
        renderDriveList();
      });
      area.replaceChildren(el('div', { class: 'review-form' },
        el('strong', { text: excluded ? 'Include this drive again' : 'Exclude this drive' }),
        excluded ? null : el('label', { for: 'review-reason', text: 'Reason' }), excluded ? null : reason,
        el('label', { for: 'review-comment', text: excluded ? 'Comment' : 'Details' }), comment,
        el('label', { for: 'review-name', text: 'Your name' }), name,
        error,
        el('div', { class: 'form-buttons' }, save, el('button', { text: 'Cancel', onclick: showButton }))));
      (excluded ? comment : reason).focus();
    };
    showButton();
  }

  async function download(what, make, name) {
    setBusy(`Making ${what}…`);
    await nextFrame();
    try {
      const bytes = make();
      if (!bytes) { toast('Nothing to export: this drive has no map points (no GPS).'); return; }
      const blob = await Library.compressZip(new Uint8Array(bytes.buffer, bytes.byteOffset, bytes.length));
      const a = el('a', { href: URL.createObjectURL(blob), download: name });
      document.body.append(a); a.click(); a.remove();
      setTimeout(() => URL.revokeObjectURL(a.href), 60000);
    } finally { setBusy(null); }
  }

  function showTab(name) {
    for (const t of document.querySelectorAll('.tab')) t.classList.toggle('active', t.dataset.tab === name);
    $('#summary').hidden = name !== 'drive';
    $('#second').hidden = name !== 'second';
    if (name === 'second' && state.selected < 0) $('#second').replaceChildren(el('p', { class: 'muted', text: 'Click the timeline or a map point to see everything recorded at that moment.' }));
  }

  // ---------------------------------------------------------------- Small helpers

  function kv(pairs, cls = '') {
    const t = el('dl', { class: 'kv ' + cls });
    for (const pair of pairs) {
      if (!pair) continue;
      t.append(el('dt', { text: pair[0] }), el('dd', { text: pair[1] == null ? '—' : String(pair[1]) }));
    }
    return t;
  }
  const dash = (v) => (v == null ? '--' : v);
  const fmtTime = (t, seconds) => new Date(t).toLocaleTimeString([], seconds ? { hour: 'numeric', minute: '2-digit', second: '2-digit' } : { hour: 'numeric', minute: '2-digit' });
  const fmtDate = (t) => new Date(t).toLocaleDateString([], { weekday: 'short', month: 'short', day: 'numeric', year: 'numeric' });
  function fmtDuration(ms) {
    const s = Math.round(ms / 1000);
    if (s < 60) return `${s} s`;
    const m = Math.round(s / 60);
    return m < 60 ? `${m} min` : `${Math.floor(m / 60)} h ${m % 60} min`;
  }
  function fmtAge(ms) { return ms < 60000 ? `${Math.round(ms / 1000)} s` : `${Math.round(ms / 60000)} min`; }
  function textOn(hex) {
    const n = parseInt(hex.slice(1), 16);
    const l = 0.299 * (n >> 16) + 0.587 * ((n >> 8) & 255) + 0.114 * (n & 255);
    return l > 150 ? '#111' : '#fff';
  }
  function escapeHtml(s) { return s.replace(/[&<>"']/g, (c) => ({ '&': '&amp;', '<': '&lt;', '>': '&gt;', '"': '&quot;', "'": '&#39;' }[c])); }
  const nextFrame = () => new Promise((r) => requestAnimationFrame(() => setTimeout(r, 0)));
  function setBusy(text) { $('#busy').hidden = !text; $('#busy-text').textContent = text || ''; }
  let toastTimer;
  function toast(text) {
    const t = $('#toast'); t.textContent = text; t.hidden = false;
    clearTimeout(toastTimer); toastTimer = setTimeout(() => { t.hidden = true; }, 7000);
  }

  // ---------------------------------------------------------------- Start

  // ---------------------------------------------------------------- Hex map (V3)
  // Hex Summaries of every drive in the library, except excluded ones: one SIM carrier and Link Type
  // at a time (docs/adr/0003), at Road Hex or Town Hex size, colored by median or worst 10%.

  const SEASONS = { Winter: [12, 1, 2], Spring: [3, 4, 5], Summer: [6, 7, 8], Fall: [9, 10, 11] };
  const PLACEMENTS = ['Dash mount', 'Seat/console', 'Not recorded', 'External antenna', 'Pocket/bag'];
  const HANDHELD = ['Dash mount', 'Seat/console', 'Not recorded'];
  const hexState = {
    carrier: null, link: 'Cell', size: 'road', stat: 'median',
    months: null,                 // null = every month
    placements: [...HANDHELD],    // phone placements counted (decided for V3: handheld by default)
    includeStale: false,
    selected: null, byId: new Map(), summaries: [], facets: null, controlsFor: null,
    // Change map (V4): 'coverage' shows one period, 'change' compares Before with After.
    view: 'coverage', before: null, after: null, showOneSided: true,
    // Carrier slider: [carrier] on the left, [right] on the right, the line at [split] of the width.
    right: null, split: 0.5, rightSummaries: [], rightById: new Map(),
  };
  let hexLayer2 = null, swipe = null;
  let hexLayer = null, hexSeq = 0, hexTimer = null, hexFitted = false, hexUserMoved = false;
  // While drives are still being read, the map keeps zooming out to take in the new hexes, until the
  // person moves or zooms the map themselves.
  function fitHexes(bounds) {
    if (hexUserMoved || !bounds.isValid()) return;
    const reading = state.drives.some((d) => !Analysis.hexReady(d));
    if (hexFitted && !reading) return;
    map.fitBounds(bounds.pad(0.05));
    if (!reading) hexFitted = true;
  }

  const excludedIds = () => state.drives.filter((d) => d.review && d.review.excluded).map((d) => d.id);
  const monthName = (m) => new Date(Number(m.slice(0, 4)), Number(m.slice(5, 7)) - 1, 1).toLocaleDateString([], { month: 'short', year: 'numeric' });

  function setMode(mode) {
    if (state.mode === mode) return;
    state.mode = mode;
    for (const b of document.querySelectorAll('.mode')) {
      b.classList.toggle('active', b.dataset.mode === mode);
      b.setAttribute('aria-selected', String(b.dataset.mode === mode));
    }
    document.body.classList.toggle('hex-mode', mode === 'hex');
    if (mode === 'hex') {
      $('#welcome').hidden = true;
      $('#workspace').hidden = false;
      clearDriveLayers();
      $('#hexpanel').hidden = false;
      refreshHex();
    } else {
      removeHexLayer();
      $('#hexpanel').hidden = true;
      if (state.open) { drawMap(); showTab('drive'); } else { clearDriveLayers(); $('#workspace').hidden = true; $('#welcome').hidden = false; }
    }
    relayout();
  }

  function clearDriveLayers() {
    for (const l of mapLayers) map.removeLayer(l);
    mapLayers = [];
    if (track) map.removeLayer(track);
    if (layerControl) layerControl.remove();
    layerControl = L.control.layers(baseMaps, null, { collapsed: false, position: 'topright' }).addTo(map);
  }

  function removeHexLayer() {
    if (hexLayer) { map.removeLayer(hexLayer); layerControl.removeLayer(hexLayer); hexLayer = null; }
    if (hexLayer2) { map.removeLayer(hexLayer2); layerControl.removeLayer(hexLayer2); hexLayer2 = null; }
    showSwipe(false);
  }

  // ---- The carrier slider: one carrier left of a line, another right of it; drag the line ----

  function showSwipe(on) {
    if (on && !swipe) {
      swipe = el('div', { class: 'swipe' },
        el('div', { class: 'swipe-line' }),
        el('div', { class: 'swipe-handle', role: 'slider', tabindex: '0', 'aria-label': 'Carrier comparison slider', title: 'Drag to compare the two carriers' }, '◀ ▶'),
        el('div', { class: 'swipe-label left' }), el('div', { class: 'swipe-label right' }));
      map.getContainer().append(swipe);
      L.DomEvent.disableClickPropagation(swipe);
      L.DomEvent.disableScrollPropagation(swipe);
      for (const grip of [swipe.querySelector('.swipe-line'), swipe.querySelector('.swipe-handle')]) {
        let dragging = false;
        grip.addEventListener('pointerdown', (e) => { e.preventDefault(); e.stopPropagation(); grip.setPointerCapture(e.pointerId); dragging = true; map.dragging.disable(); });
        grip.addEventListener('pointermove', (e) => {
          if (!dragging) return;
          const r = map.getContainer().getBoundingClientRect();
          moveSwipe((e.clientX - r.left) / r.width);
        });
        const stop = () => { if (dragging) { dragging = false; map.dragging.enable(); } };
        grip.addEventListener('pointerup', stop);
        grip.addEventListener('pointercancel', stop);
      }
      swipe.querySelector('.swipe-handle').addEventListener('keydown', (e) => {
        const step = e.shiftKey ? 0.1 : 0.02;
        if (e.key === 'ArrowLeft') { moveSwipe(hexState.split - step); e.preventDefault(); }
        if (e.key === 'ArrowRight') { moveSwipe(hexState.split + step); e.preventDefault(); }
      });
      map.on('resize', placeSwipe);
    }
    if (swipe) swipe.hidden = !on;
    if (on) placeSwipe();
  }

  function moveSwipe(fraction) {
    hexState.split = Math.min(0.98, Math.max(0.02, fraction));
    placeSwipe();
  }

  function placeSwipe() {
    if (!swipe || swipe.hidden) return;
    const x = Math.round(hexState.split * map.getContainer().clientWidth);
    swipe.style.left = x + 'px';
    swipe.querySelector('.swipe-handle').setAttribute('aria-valuenow', String(Math.round(hexState.split * 100)));
    swipe.querySelector('.swipe-label.left').textContent = '◀ ' + (hexState.carrier || '');
    swipe.querySelector('.swipe-label.right').textContent = (hexState.right || 'No other carrier') + ' ▶';
    for (const l of [hexLayer, hexLayer2]) if (l) l.setSplit(x);
  }

  // New drives arrive one by one while the library is read: redraw at most every 1.5 s.
  function queueHexRefresh() {
    if (hexTimer) return;
    hexTimer = setTimeout(() => { hexTimer = null; if (state.mode === 'hex') refreshHex(); }, 1500);
  }

  const hexQuery = () => ({
    size: hexState.size, carrier: hexState.carrier, link: hexState.link, months: hexState.months,
    placements: hexState.placements, includeStale: hexState.includeStale,
    before: hexState.before, after: hexState.after, stat: hexState.stat,
    minReadings: prefs.hexMinReadings, minDrives: prefs.hexMinDrives, spacing: prefs.hexSpacing,
  });

  // How Low Confidence hexes look: full color with a dashed outline, hatched, faded or hidden.
  const LOW_STYLES = [['outline', 'Full color, dashed outline'], ['hatch', 'Hatched'], ['fade', 'Faded'], ['hide', 'Hidden']];
  function lowLook(lc, alpha = 0.72) {
    if (!lc) return { alpha };
    switch (prefs.hexLowStyle) {
      case 'hatch': return { alpha, hatched: true };
      case 'fade': return { alpha: 0.28 };
      case 'hide': return null;
      default: return { alpha, dashed: true };
    }
  }
  const lowRule = () => `fewer than ${prefs.hexMinReadings} reading${prefs.hexMinReadings === 1 ? '' : 's'}${prefs.hexSpacing ? ` (at least ${prefs.hexSpacing} m apart)` : ''} or ${prefs.hexMinDrives} drive${prefs.hexMinDrives === 1 ? '' : 's'}`;

  // Reading Spacing (issue #14): a reading counts on the hex maps only once the vehicle has moved this
  // far since the last counted one, so a stop at a light can't pile up readings. Kept for next time.
  const SPACINGS = [[0, 'Off (every second)'], [5, '5 m'], [10, '10 m (standard)'], [25, '25 m'], [50, '50 m']];
  const spacingRule = () => prefs.hexSpacing
    ? `a reading counts only after the vehicle has moved ${prefs.hexSpacing} m since the last counted one (GPS wander while stopped does not count), so a long stop counts once; a change of service (to or from no service, satellite, or another carrier's network) always counts, and so does the first reading after driving into a new hex`
    : 'off: every recorded second counts, moving or stopped';
  const lowOff = () => prefs.hexMinReadings <= 1 && prefs.hexMinDrives <= 1;
  const changeView = () => hexState.view === 'change';
  const compareView = () => hexState.view === 'compare';

  // Drawing order, worst on top, so a dead spot shows even when zoomed-out hexes overlap.
  const severity = (v) => (v === 'NS' ? 1e6 : v == null ? -1e6 : -v);
  const CHANGE_ORDER = { after: 0, before: 0, numbers: 1, same: 2, better: 3, gained: 4, none: 5, worse: 6, lost: 7 };

  // Before and After default to "the latest month against every earlier one", and are reset when
  // the library's months change under them.
  function checkPeriods(months) {
    const ok = (list) => Array.isArray(list) && list.every((m) => months.includes(m));
    if (!ok(hexState.before) || !ok(hexState.after) || !hexState.after.length) {
      hexState.after = months.slice(-1);
      hexState.before = months.slice(0, -1);
    }
  }

  async function refreshHex() {
    const seq = ++hexSeq;
    const excluded = excludedIds();
    const facets = await Analysis.facets(excluded);
    if (seq !== hexSeq) return;
    hexState.facets = facets;
    if (!facets.carriers.some((c) => c.name === hexState.carrier)) hexState.carrier = facets.carriers.length ? facets.carriers[0].name : null;
    const carrier = facets.carriers.find((c) => c.name === hexState.carrier);
    if (carrier && !carrier.links.includes(hexState.link)) hexState.link = carrier.links[0];
    if (changeView()) checkPeriods(facets.months);
    if (compareView()) {
      const others = facets.carriers.filter((c) => c.name !== hexState.carrier);
      if (!others.some((c) => c.name === hexState.right)) hexState.right = others.length ? others[0].name : null;
    }
    const [summaries, right] = await Promise.all([
      !hexState.carrier ? [] : changeView() ? Analysis.changes(hexQuery(), excluded) : Analysis.summaries(hexQuery(), excluded),
      compareView() && hexState.right ? Analysis.summaries({ ...hexQuery(), carrier: hexState.right }, excluded) : [],
    ]);
    if (seq !== hexSeq) return;
    hexState.summaries = summaries;
    hexState.byId = new Map(summaries.map((x) => [x.h, x]));
    hexState.rightSummaries = right;
    hexState.rightById = new Map(right.map((x) => [x.h, x]));
    drawHexes();
    renderHexPanel();
  }

  function drawHexes() {
    removeHexLayer();
    const median = hexState.stat === 'median';
    const both = (x) => !!(x.b && x.a);
    const items = changeView() ? hexState.summaries.filter((x) => (hexState.showOneSided || both(x)) && (!both(x) || lowLook(x.lc))).map((x) => ({
      h: x.h, fill: x.c, ...(both(x) ? lowLook(x.lc, 0.8) : { alpha: 0.3 }), z: CHANGE_ORDER[x.k] || 0,
      title: x.t + (x.dl != null && x.k !== 'same' ? ` (${x.dl > 0 ? '+' : ''}${x.dl}${hexState.link === 'Satellite' ? ' level' : ' dB'})` : '')
        + (x.b && x.a ? ` · before ${x.b.t}, after ${x.a.t}` : ''),
    })) : coverageItems(hexState.summaries, compareView() ? hexState.carrier : null);
    const res = hexState.size === 'road' ? 10 : 11;
    if (compareView()) {
      // Both sides get a layer, even an empty one, so the slider always splits the map.
      hexLayer = new HexLayer(items, { res, onClick: selectHex, side: 'left' }).addTo(map);
      hexLayer2 = new HexLayer(coverageItems(hexState.rightSummaries, hexState.right), { res, onClick: selectHex, side: 'right' }).addTo(map);
      layerControl.addOverlay(hexLayer, `Hexes: ${hexState.carrier} (left)`);
      layerControl.addOverlay(hexLayer2, `Hexes: ${hexState.right || 'none'} (right)`);
      for (const l of [hexLayer, hexLayer2]) l.setSelected(hexState.selected);
      showSwipe(true);
      const bounds = hexLayer.getBounds().extend(hexLayer2.getBounds());
      fitHexes(bounds);
      return;
    }
    if (!items.length) return;
    hexLayer = new HexLayer(items, { res, onClick: selectHex }).addTo(map);
    layerControl.addOverlay(hexLayer, 'Hexes');
    hexLayer.setSelected(hexState.selected);
    fitHexes(hexLayer.getBounds());
  }

  const SAT_UNKNOWN = '#00E5FF';  // MapStyle.SATELLITE_UNKNOWN_HEX
  function coverageItems(list, carrier) {
    const median = hexState.stat === 'median';
    return list.filter((x) => lowLook(x.lc)).map((x) => ({
      h: x.h, fill: median ? x.mc : x.wc, ...lowLook(x.lc), z: severity(median ? x.m : x.w),
      // A satellite hex with no level reported (bright cyan) gets a dark outline so it shows on any map.
      outlined: (median ? x.mc : x.wc) === SAT_UNKNOWN,
      title: `${carrier ? carrier + ' · ' : ''}${median ? 'Median' : 'Worst 10%'}: ${median ? x.mt : x.wt} · ${x.n} readings, ${x.d} drive${x.d === 1 ? '' : 's'}${x.lc ? ' · Low Confidence' : ''}`,
    }));
  }

  function selectHex(id) {
    hexState.selected = id;
    for (const l of [hexLayer, hexLayer2]) if (l) l.setSelected(id);
    renderHexDetail();
  }

  function renderHexPanel() {
    const box = $('#hexpanel');
    const f = hexState.facets;
    const sig = JSON.stringify([f.carriers, f.months, hexState.view]);
    if (hexState.controlsFor !== sig || !box.firstChild) {
      hexState.controlsFor = sig;
      box.replaceChildren(
        el('h2', { text: changeView() ? 'Change map' : compareView() ? 'Carrier comparison' : 'Hex map' }),
        el('p', { id: 'hex-status', class: 'muted' }),
        el('div', { id: 'hex-controls' }),
        el('div', { id: 'hex-legend' }),
        el('div', { id: 'hex-detail' }),
        el('div', { id: 'hex-exports' }));
      renderHexControls();
      renderHexExports();
    }
    syncHexControls();
    renderHexStatus();
    renderHexLegend();
    renderHexDetail();
  }

  function renderHexStatus() {
    const total = state.drives.length;
    const ready = state.drives.filter((d) => Analysis.hexReady(d)).length;
    const excluded = excludedIds().length;
    const parts = [];
    if (!total) parts.push('Open the Drive Library to build hex maps from its drives.');
    else {
      parts.push(`Built from ${hexState.facets.drives} drive${hexState.facets.drives === 1 ? '' : 's'}`);
      if (excluded) parts.push(`${excluded} excluded drive${excluded === 1 ? '' : 's'} left out`);
      if (ready < total) parts.push(`still reading ${total - ready} of ${total}…`);
      if (changeView()) {
        const both = hexState.summaries.filter((x) => x.b && x.a).length;
        parts.push(`${both} hex${both === 1 ? '' : 'es'} driven in both periods`);
        if (hexState.facets.months.length < 2) parts.push('a change map needs drives from at least two months');
      } else if (compareView()) {
        if (!hexState.right) parts.push('comparing needs drives from a second SIM carrier');
        else parts.push(`${hexState.carrier} ${hexState.summaries.length} hexes (left), ${hexState.right} ${hexState.rightSummaries.length} (right)`);
      } else parts.push(`${hexState.summaries.length} hexes`);
      const low = hexState.summaries.filter((x) => x.lc && (!changeView() || (x.b && x.a))).length;
      if (low) parts.push(`${low} Low Confidence${prefs.hexLowStyle === 'hide' ? ' (hidden)' : ''}`);
    }
    $('#hex-status').textContent = parts.join(' · ');
  }

  function radios(name, options, current, onPick) {
    return el('div', { class: 'choice', role: 'radiogroup' }, ...options.map(([value, label]) =>
      el('label', {}, el('input', { type: 'radio', name, value, ...(value === current ? { checked: 'checked' } : {}),
        onchange: () => onPick(value) }), ' ' + label)));
  }

  function renderHexControls() {
    const f = hexState.facets;
    const box = $('#hex-controls');
    box.replaceChildren();
    if (!f.carriers.length) { box.append(el('p', { class: 'muted', text: 'No hex data yet. Drives need GPS and hex IDs (every Signal Probe drive has them).' })); return; }
    const change = (fields) => { Object.assign(hexState, fields); refreshHex(); };
    const show = radios('hex-view', [['coverage', 'Coverage'], ['change', 'Change between two periods'], ['compare', 'Compare two carriers (slider)']], hexState.view,
      (v) => { hexState.selected = null; change({ view: v }); });
    const carrier = el('select', { id: 'hex-carrier', onchange: (e) => change({ carrier: e.target.value }) },
      ...f.carriers.map((c) => el('option', { value: c.name, text: c.name })));
    box.append(
      el('div', { class: 'field-label', text: 'Show' }), show,
      el('label', { class: 'field-label', for: 'hex-carrier', text: compareView() ? 'Left of the slider' : 'SIM carrier' }), carrier,
      ...(compareView() ? [
        el('label', { class: 'field-label', for: 'hex-carrier-right', text: 'Right of the slider' }),
        el('select', { id: 'hex-carrier-right', onchange: (e) => change({ right: e.target.value }) },
          ...f.carriers.map((c) => el('option', { value: c.name, text: c.name }))),
        el('div', { class: 'seasons' }, el('button', { class: 'chip-button', text: 'Swap sides',
          onclick: () => change({ carrier: hexState.right, right: hexState.carrier }) })),
        el('p', { class: 'muted small', text: 'Drag the line on the map (or use the arrow keys on its handle) to compare. Each carrier is its SIM\'s own carrier, roaming included.' }),
      ] : []),
      el('div', { class: 'field-label', text: 'Link type' }), el('div', { id: 'hex-link' }),
      el('div', { class: 'field-label', text: 'Hex size' }),
      radios('hex-size', [['road', 'Road Hex (about 130 m)'], ['town', 'Town Hex (about 50 m)']], hexState.size, (v) => { hexState.selected = null; change({ size: v }); }),
      el('div', { class: 'field-label', text: changeView() ? 'Compare' : 'Color by' }),
      radios('hex-stat', [['median', 'Median'], ['worst', 'Worst 10%']], hexState.stat,
        (v) => { if (changeView()) change({ stat: v }); else { hexState.stat = v; drawHexes(); renderHexLegend(); } }),
      ...(changeView() ? periodControls(f, change) : monthControls(f, change)),
      el('div', { class: 'field-label', text: 'Phone placement' }),
      ...placementControls(change));
  }

  function monthControls(f, change) {
    return [
      el('div', { class: 'field-label', text: 'Months' }),
      el('div', { class: 'seasons' },
        el('button', { class: 'chip-button', text: 'All', onclick: () => change({ months: null }) }),
        ...Object.entries(SEASONS).map(([name, ms]) => el('button', {
          class: 'chip-button', text: name,
          onclick: () => change({ months: f.months.filter((m) => ms.includes(Number(m.slice(5, 7)))) }),
        }))),
      el('div', { id: 'hex-months', class: 'checks' },
        ...f.months.map((m) => el('label', {}, el('input', { type: 'checkbox', value: m, onchange: () => {
          const on = [...document.querySelectorAll('#hex-months input:checked')].map((i) => i.value);
          change({ months: on.length === f.months.length ? null : on });
        } }), ' ' + monthName(m))))];
  }

  // Before and After: a month can be in one period only, so ticking it in one unticks it in the other.
  function periodControls(f, change) {
    const list = (id, mine, other) => el('div', { id, class: 'checks' },
      ...f.months.map((m) => el('label', {}, el('input', { type: 'checkbox', value: m, onchange: (e) => {
        const set = new Set(hexState[mine]), rest = new Set(hexState[other]);
        if (e.target.checked) { set.add(m); rest.delete(m); } else set.delete(m);
        hexState.selected = null;
        change({ [mine]: f.months.filter((x) => set.has(x)), [other]: f.months.filter((x) => rest.has(x)) });
      } }), ' ' + monthName(m))));
    return [
      el('div', { class: 'field-label', text: 'Before' }), list('hex-before', 'before', 'after'),
      el('div', { class: 'field-label', text: 'After' }), list('hex-after', 'after', 'before'),
      el('div', { class: 'seasons' },
        el('button', { class: 'chip-button', text: 'Latest month vs. all earlier', onclick: () => change({ before: f.months.slice(0, -1), after: f.months.slice(-1) }) })),
      el('label', { class: 'switch' }, el('input', { type: 'checkbox', id: 'hex-onesided', onchange: (e) => { hexState.showOneSided = e.target.checked; drawHexes(); } }),
        ' Show hexes driven in only one period (faint)'),
    ];
  }

  function placementControls(change) {
    return [
      el('div', { id: 'hex-placements', class: 'checks' },
        ...PLACEMENTS.map((p) => el('label', {}, el('input', { type: 'checkbox', value: p, onchange: () => {
          change({ placements: [...document.querySelectorAll('#hex-placements input:checked')].map((i) => i.value) });
        } }), ' ' + p))),
      el('p', { class: 'muted small', text: 'External antenna reads stronger and Pocket/bag weaker than a handheld phone, so they are off unless chosen.' }),
      el('label', { class: 'switch' }, el('input', { type: 'checkbox', id: 'hex-stale', onchange: (e) => change({ includeStale: e.target.checked }) }),
        ' Include stale readings'),
      el('p', { class: 'muted small', text: 'Stale readings are signal numbers the phone repeated from earlier, often from another place. Off, they count as in service but not toward the median and worst 10%.' }),
      ...lowControls(change)];
  }

  // Low Confidence: how little data counts as "little", and how those hexes look. Kept for next time.
  // After a disaster there may be one drive only: "One drive is enough" colors every hex it crossed.
  function lowControls(change) {
    const pick = (id, key, options) => el('select', { id, onchange: (e) => { setPref({ [key]: Number(e.target.value) }); change({}); } },
      ...options.map(([v, label]) => el('option', { value: String(v), text: label })));
    const preset = (text, readings, drives) => el('button', { class: 'chip-button', text,
      onclick: () => { setPref({ hexMinReadings: readings, hexMinDrives: drives }); syncHexControls(); change({}); } });
    return [
      el('div', { class: 'field-label', text: 'Reading Spacing' }),
      el('div', { class: 'low-rule' }, 'Count a reading every ',
        el('select', { id: 'hex-spacing', onchange: (e) => { setPref({ hexSpacing: Number(e.target.value) }); change({}); } },
          ...SPACINGS.map(([v, label]) => el('option', { value: String(v), text: label })))),
      el('p', { class: 'muted small', text: 'Stops at lights and in traffic count once, not once a second. Losing or regaining service always counts. Highway driving is unchanged up to 25 m.' }),
      el('div', { class: 'field-label', text: 'Low Confidence' }),
      el('div', { class: 'seasons' },
        preset('One drive is enough (after a disaster)', 3, 1),
        preset('Standard (5 readings, 2 drives)', 5, 2),
        preset('Off', 1, 1)),
      el('div', { class: 'low-rule' }, 'Fewer than ',
        pick('hex-min-readings', 'hexMinReadings', [[1, '1 (off)'], [3, '3'], [5, '5'], [10, '10'], [30, '30']]),
        ' readings or ',
        pick('hex-min-drives', 'hexMinDrives', [[1, '1 (off)'], [2, '2'], [3, '3'], [5, '5']]),
        ' drives'),
      el('div', { class: 'field-label', text: 'Show Low Confidence hexes' }),
      radios('hex-low-style', LOW_STYLES, prefs.hexLowStyle, (v) => { setPref({ hexLowStyle: v }); drawHexes(); renderHexLegend(); renderHexStatus(); }),
    ];
  }

  // Puts the controls in step with hexState (after a refresh picked a carrier or link, or a season).
  function syncHexControls() {
    const f = hexState.facets;
    if (!f || !f.carriers.length) return;
    $('#hex-carrier').value = hexState.carrier;
    if ($('#hex-carrier-right')) $('#hex-carrier-right').value = hexState.right || '';
    const carrier = f.carriers.find((c) => c.name === hexState.carrier);
    $('#hex-link').replaceChildren(radios('hex-link', (carrier ? carrier.links : ['Cell']).map((l) => [l, l === 'Cell' ? 'Cell towers' : 'Satellite']),
      hexState.link, (v) => { hexState.link = v; hexState.selected = null; refreshHex(); }));
    for (const i of document.querySelectorAll('#hex-months input')) i.checked = !hexState.months || hexState.months.includes(i.value);
    for (const i of document.querySelectorAll('#hex-before input')) i.checked = (hexState.before || []).includes(i.value);
    for (const i of document.querySelectorAll('#hex-after input')) i.checked = (hexState.after || []).includes(i.value);
    if ($('#hex-onesided')) $('#hex-onesided').checked = hexState.showOneSided;
    for (const i of document.querySelectorAll('#hex-placements input')) i.checked = hexState.placements.includes(i.value);
    $('#hex-stale').checked = hexState.includeStale;
    $('#hex-spacing').value = String(prefs.hexSpacing);
    $('#hex-min-readings').value = String(prefs.hexMinReadings);
    $('#hex-min-drives').value = String(prefs.hexMinDrives);
    for (const r of document.querySelectorAll('input[name=hex-low-style]')) r.checked = r.value === prefs.hexLowStyle;
  }

  function renderHexLegend() {
    const box = $('#hex-legend');
    if (!box) return;
    const sw = (color, label, cls = '') => el('div', { class: 'legend-row' }, el('i', { class: 'swatch ' + cls, style: `background:${color}` }), label);
    if (changeView()) {
      const step = hexState.link === 'Satellite' ? '1 satellite level' : '6 dB';
      box.replaceChildren(el('h3', { text: `Change in ${hexState.stat === 'median' ? 'median' : 'worst 10%'}, before to after` }),
        sw('#08519C', 'Gained service'), sw('#6BAED6', `Better by ${step} or more`), sw('#D9D9D9', 'About the same'),
        sw('#FD8D3C', `Worse by ${step} or more`), sw('#B30000', 'Lost service'), sw('#000000', 'No service both times'),
        sw('#9E9E9E', 'No signal numbers, or driven in only one period (faint)'),
        lowSwatch(sw, 'in either period'),
        el('p', { class: 'muted small', text: 'Lost or gained service: the statistic changed to or from No service, or the share of time with no service moved by 25 points or more.' }));
      return;
    }
    const rows = hexState.link === 'Satellite'
      ? [sw('#1A3A8F', 'Satellite level 4 (great)'), sw('#2A55AE', 'Level 3 (good)'), sw('#3D72C7', 'Level 2 (moderate)'),
        sw('#5B8DD6', 'Level 1 (poor)'), sw('#7FA8E0', 'Level 0 (connected, no signal)'),
        sw(SAT_UNKNOWN, 'Satellite, no level reported', 'outlined'), sw('#000000', 'No service')]
      : [sw('#00A651', 'Strong (> -90 dBm)'), sw('#FFD600', 'Fair (-90 to -105 dBm)'), sw('#FF8C00', 'Weak (-105 to -115 dBm)'),
        sw('#E00000', 'Degraded (< -115 dBm)'), sw('#000000', 'No service (or emergency only)'), sw('#9E9E9E', 'No signal numbers')];
    box.replaceChildren(el('h3', { text: hexState.stat === 'median' ? 'Median signal' : 'Worst 10% of the time' }), ...rows,
      lowSwatch(sw, ''));
  }

  function lowSwatch(sw, when) {
    if (lowOff()) return el('p', { class: 'muted small', text: 'Low Confidence is off: every hex is shown the same, however few readings it has.' });
    const what = `Low Confidence${when ? ' ' + when : ''}: ${lowRule()}`;
    switch (prefs.hexLowStyle) {
      case 'hatch': return sw('#8a93a0', what, 'hatched');
      case 'fade': return sw('#8a93a0', what + ' (faded)', 'faded');
      case 'hide': return el('p', { class: 'muted small', text: `${what}: hidden.` });
      default: return sw('#8a93a0', what, 'dashed');
    }
  }

  function renderHexDetail() {
    const box = $('#hex-detail');
    if (!box) return;
    box.replaceChildren();
    if (!hexState.selected) { box.append(el('p', { class: 'muted', text: 'Click a hex to see its numbers.' })); return; }
    if (compareView()) {
      box.append(el('h3', { text: 'Selected hex' }));
      const side = (name, x) => x
        ? `${hexState.stat === 'median' ? x.mt : x.wt} · ${x.n} s from ${x.d} drive${x.d === 1 ? '' : 's'} · ${x.ns}% no service${x.r ? ` · ${x.r}% roaming` : ''}${x.lc ? ' · Low Confidence' : ''}`
        : 'Not driven with this SIM';
      box.append(kv([
        [hexState.carrier + ' (left)', side(hexState.carrier, hexState.byId.get(hexState.selected))],
        [(hexState.right || 'Right') + ' (right)', side(hexState.right, hexState.rightById.get(hexState.selected))],
        ['Showing', hexState.stat === 'median' ? 'Median' : 'Worst 10%'],
        ['Hex ID', hexState.selected],
      ]));
      return;
    }
    const x = hexState.byId.get(hexState.selected);
    box.append(el('h3', { text: 'Selected hex' }));
    if (!x) { box.append(el('p', { class: 'muted', text: 'No readings in this hex with these choices.' })); return; }
    if (changeView()) {
      const unit = hexState.link === 'Satellite' ? ' level' : ' dB';
      const side = (p) => p ? `${p.t} · ${p.n} readings from ${p.d} drive${p.d === 1 ? '' : 's'} · ${p.ns}% no service` : 'Not driven';
      box.append(kv([
        ['Change', x.t + (x.dl != null ? ` (${x.dl > 0 ? '+' : ''}${x.dl}${unit})` : '')],
        ['Before', side(x.b)],
        ['After', side(x.a)],
        ['No service', x.dns == null ? '' : `${x.dns > 0 ? '+' : ''}${x.dns} points`],
        ['Months', [x.b && 'before ' + x.b.mo.map(monthName).join(', '), x.a && 'after ' + x.a.mo.map(monthName).join(', ')].filter(Boolean).join('; ')],
        ['Hex ID', x.h],
      ]));
      if (x.lc && x.b && x.a) box.append(el('p', { class: 'muted small', text: `Low Confidence: one of the periods has ${lowRule()} here, so the change may be chance. Drive it again to firm it up.` }));
      return;
    }
    box.append(kv([
      ['Median', x.mt],
      ['Worst 10%', x.wt],
      ['Readings', `${x.n} from ${x.d} drive${x.d === 1 ? '' : 's'}${prefs.hexSpacing ? ` (one per ${prefs.hexSpacing} m)` : ' (one per second)'}`],
      ['Months', x.mo.map(monthName).join(', ')],
      ['No service', `${x.ns}% of the time`],
      ['Stale', `${x.st}% (${hexState.includeStale ? 'included' : 'left out of median and worst 10%'})`],
      ['Roaming', `${x.r}%`],
      ['Hex ID', x.h],
    ]));
    if (x.lc) box.append(el('p', { class: 'muted small', text: `Low Confidence: ${lowRule()}. Drive it again to firm it up.` }));
  }

  function renderHexExports() {
    $('#hex-exports').replaceChildren(
      el('h3', { text: 'Export' }),
      el('p', { class: 'muted small', text: 'Hex Summaries hold no times, people or vehicles, so they can be shared outside your organization.' }),
      el('div', { class: 'exports' },
        el('button', { text: 'Hex Summaries, all drives (GeoJSON + CSV)', onclick: exportHexSummaries }),
        changeView()
          ? el('button', { text: 'This change map (GeoJSON + CSV)', onclick: exportChangeMap })
          : compareView()
            ? el('div', { class: 'exports' },
              el('button', { text: 'Left carrier map (GeoJSON)', onclick: () => exportHexMap(hexState.carrier) }),
              el('button', { text: 'Right carrier map (GeoJSON)', onclick: () => exportHexMap(hexState.right) }))
            : el('button', { text: 'This map (GeoJSON)', onclick: () => exportHexMap(hexState.carrier) })));
  }

  const HEX_README = `Drive Test Hex Summaries, from the Drive Test Viewer.

One row per hex, SIM carrier, link type, month and phone placement. Road Hex files use H3
resolution 10 (about 130 m across), Town Hex files resolution 11 (about 50 m). Excluded drives
are left out. Each file comes as GeoJSON (hexagon shapes, for ArcGIS or CalTopo) and CSV.

readings        readings counted in the hex (see Reading Spacing)
drives          drives that passed through it
lowConfidence   fewer than 5 readings or 2 drives

Reading Spacing: SPACING_RULE.
medianValue     median signal (dBm, or satellite level 0-4); empty when it is No service
worst10Value    the value 10% of readings were at or below
median, worst10 the same in words, e.g. "Fair, -98 dBm" or "No service"
colorBand       the median's map color
noServicePct    share of readings with no service or emergency only
stalePct        share of readings without fresh signal numbers (left out of median and worst 10%)
roamingPct      share of readings on another carrier's network
medianWithStale, worst10WithStale  the same with stale numbers included
`;

  async function exportHexSummaries() {
    setBusy('Making Hex Summaries…');
    try {
      const readme = HEX_README.replace('fewer than 5 readings or 2 drives', lowRule() + ' (as chosen in the viewer)').replace('SPACING_RULE', spacingRule());
      const bytes = await Analysis.exportZip(excludedIds(), readme, prefs.hexMinReadings, prefs.hexMinDrives, prefs.hexSpacing);
      const blob = await Library.compressZip(new Uint8Array(bytes.buffer, bytes.byteOffset, bytes.length));
      const day = new Date().toISOString().slice(0, 10).replace(/-/g, '');
      saveBlob(blob, `DriveTest-HexSummaries-${day}.zip`);
    } catch (err) { toast('Could not make the Hex Summaries: ' + (err.message || err)); }
    finally { setBusy(null); }
  }

  async function exportHexMap(carrier) {
    if (!carrier) return;
    setBusy('Making the map file…');
    try {
      const text = await Analysis.mapGeoJson({ ...hexQuery(), carrier }, excludedIds());
      const name = ['HexMap', carrier, hexState.link, hexState.size === 'road' ? 'RoadHex' : 'TownHex', hexState.stat === 'median' ? 'median' : 'worst10']
        .map((p) => p.replace(/[^A-Za-z0-9]+/g, '-')).join('-');
      saveBlob(new Blob([text], { type: 'application/geo+json' }), name + '.geojson');
    } catch (err) { toast('Could not make the map file: ' + (err.message || err)); }
    finally { setBusy(null); }
  }

  const CHANGE_README = `Drive Test Change Map, from the Drive Test Viewer.

One row per hex: the same hex in two periods (beforeMonths, afterMonths), for one SIM carrier and
link type. Excluded drives are left out. GeoJSON (hexagon shapes, for ArcGIS or CalTopo) and CSV.

change          Gained service, Better, About the same, Worse, Lost service, No service both times,
                No signal numbers, Driven only before, Driven only after
                Lost/Gained service: the statistic went to or from No service, or the share of
                no-service time moved by 25 points or more. Better/Worse: the statistic moved by
                6 dB (1 satellite level) or more.
statistic       median or worst 10%, as chosen in the viewer
changeValue     after minus before, in dB (or satellite levels)
beforeValue, afterValue, before, after   each period's statistic, as a number and in words
beforeNoServicePct, afterNoServicePct, noServiceChangePts   share of time with no service
lowConfidence   either period had fewer than 5 readings or 2 drives in the hex

Reading Spacing: SPACING_RULE.
`;

  async function exportChangeMap() {
    if (!hexState.carrier) return;
    setBusy('Making the change map…');
    try {
      const name = ['ChangeMap', hexState.carrier, hexState.link, hexState.size === 'road' ? 'RoadHex' : 'TownHex',
        (hexState.before || []).join('+') || 'none', 'to', (hexState.after || []).join('+') || 'none']
        .map((p) => p.replace(/[^A-Za-z0-9+]+/g, '-')).join('-');
      const bytes = await Analysis.changeZip(hexQuery(), excludedIds(), name, CHANGE_README.replace('fewer than 5 readings or 2 drives', lowRule() + ' (as chosen in the viewer)').replace('SPACING_RULE', spacingRule()));
      const blob = await Library.compressZip(new Uint8Array(bytes.buffer, bytes.byteOffset, bytes.length));
      saveBlob(blob, name + '.zip');
    } catch (err) { toast('Could not make the change map: ' + (err.message || err)); }
    finally { setBusy(null); }
  }

  function saveBlob(blob, name) {
    const a = el('a', { href: URL.createObjectURL(blob), download: name });
    document.body.append(a); a.click(); a.remove();
    setTimeout(() => URL.revokeObjectURL(a.href), 60000);
  }

  // ---------------------------------------------------------------- Layout and settings
  // The side panels can be closed and the timeline resized or hidden, to give the map more room.
  // Choices (and the color theme) are kept in this browser's storage for the next visit.

  const PREFS_KEY = 'driveTestViewer.prefs';
  const DEFAULT_PREFS = { theme: 'system', drives: true, details: true, timeline: true, timelineHeight: null, hideExcluded: true, reviewer: '',
    hexMinReadings: 5, hexMinDrives: 2, hexLowStyle: 'outline', hexSpacing: 10, tourSeen: false };
  let prefs = { ...DEFAULT_PREFS };
  const darkQuery = window.matchMedia ? window.matchMedia('(prefers-color-scheme: dark)') : null;

  function loadPrefs() {
    try { prefs = { ...DEFAULT_PREFS, ...JSON.parse(localStorage.getItem(PREFS_KEY) || '{}') }; } catch (_) { /* storage off: defaults */ }
  }
  function savePrefs() {
    try { localStorage.setItem(PREFS_KEY, JSON.stringify(prefs)); } catch (_) { /* storage off: this visit only */ }
  }

  function applyTheme() {
    const theme = prefs.theme === 'system' ? (darkQuery && darkQuery.matches ? 'dark' : 'light') : prefs.theme;
    document.documentElement.dataset.theme = theme;
    colorCache = null;
    if (state.open) drawTimeline();
    for (const r of document.querySelectorAll('input[name=theme]')) r.checked = r.value === prefs.theme;
  }

  // After the map's space changes, Leaflet must measure it again; the timeline redraws at its new width.
  let relayoutQueued = false;
  function relayout() {
    if (relayoutQueued) return;
    relayoutQueued = true;
    requestAnimationFrame(() => {
      relayoutQueued = false;
      map.invalidateSize({ pan: false });
      resizeTimeline();
    });
  }

  function applyLayout() {
    document.body.classList.toggle('no-drives', !prefs.drives);
    document.body.classList.toggle('no-details', !prefs.details);
    const drivesBtn = $('#toggle-drives'), detailsBtn = $('#toggle-details');
    drivesBtn.setAttribute('aria-pressed', String(prefs.drives));
    drivesBtn.title = prefs.drives ? 'Hide the drive list' : 'Show the drive list';
    detailsBtn.setAttribute('aria-pressed', String(prefs.details));
    detailsBtn.title = prefs.details ? 'Hide the details panel' : 'Show the details panel';
    const wrap = $('.timeline-wrap');
    wrap.classList.toggle('collapsed', !prefs.timeline);
    wrap.classList.toggle('sized', prefs.timelineHeight != null);
    wrap.style.height = prefs.timelineHeight != null ? prefs.timelineHeight + 'px' : '';
    $('#splitter').setAttribute('aria-valuenow', String(prefs.timeline ? Math.round(wrap.getBoundingClientRect().height) : 0));
    $('#show-drives').checked = prefs.drives;
    $('#show-details').checked = prefs.details;
    $('#show-timeline').checked = prefs.timeline;
    $('#hide-excluded').checked = prefs.hideExcluded;
    relayout();
  }

  function setPref(changes) { Object.assign(prefs, changes); savePrefs(); applyLayout(); }

  // The timeline may take at most what leaves the map 160 px; below 40 px it hides.
  function maxTimelineHeight() { return Math.max(80, $('#workspace').clientHeight - 160); }
  function setTimelineHeight(px) {
    if (px < 40) { setPref({ timeline: false }); return; }
    setPref({ timeline: true, timelineHeight: Math.round(Math.min(px, maxTimelineHeight())) });
  }

  function initSplitter() {
    const bar = $('#splitter');
    bar.addEventListener('pointerdown', (e) => {
      if (e.button !== 0) return;
      e.preventDefault();
      bar.setPointerCapture(e.pointerId);
      bar.classList.add('dragging');
      document.body.classList.add('resizing');
      const bottom = $('#workspace').getBoundingClientRect().bottom;
      const move = (ev) => setTimelineHeight(bottom - ev.clientY - bar.offsetHeight / 2);
      const up = () => {
        bar.classList.remove('dragging');
        document.body.classList.remove('resizing');
        bar.removeEventListener('pointermove', move);
        bar.removeEventListener('pointerup', up);
        bar.removeEventListener('pointercancel', up);
      };
      bar.addEventListener('pointermove', move);
      bar.addEventListener('pointerup', up);
      bar.addEventListener('pointercancel', up);
    });
    bar.addEventListener('dblclick', () => setPref({ timeline: !prefs.timeline }));
    bar.addEventListener('keydown', (e) => {
      const now = prefs.timeline ? $('.timeline-wrap').getBoundingClientRect().height : 0;
      if (e.key === 'ArrowUp') setTimelineHeight(Math.max(now, 40) + 40);
      else if (e.key === 'ArrowDown') setTimelineHeight(now - 40);
      else if (e.key === 'Enter') setPref({ timeline: !prefs.timeline });
      else return;
      e.preventDefault();
      e.stopPropagation();   // the arrow keys also step through seconds elsewhere on the page
    });
  }

  function initSettings() {
    const panel = $('#settings'), button = $('#settings-button');
    const show = (open) => { panel.hidden = !open; button.setAttribute('aria-expanded', String(open)); };
    button.addEventListener('click', (e) => { e.stopPropagation(); show(panel.hidden); });
    document.addEventListener('click', (e) => { if (!panel.hidden && !panel.contains(e.target)) show(false); });
    document.addEventListener('keydown', (e) => { if (e.key === 'Escape' && !panel.hidden) { show(false); button.focus(); } });
    for (const r of document.querySelectorAll('input[name=theme]')) {
      r.addEventListener('change', () => { prefs.theme = r.value; savePrefs(); applyTheme(); });
    }
    $('#show-drives').addEventListener('change', (e) => setPref({ drives: e.target.checked }));
    $('#show-details').addEventListener('change', (e) => setPref({ details: e.target.checked }));
    $('#show-timeline').addEventListener('change', (e) => setPref({ timeline: e.target.checked }));
    $('#convert-tak').addEventListener('click', convertAllForTak);
    $('#hide-excluded').addEventListener('change', (e) => { setPref({ hideExcluded: e.target.checked }); renderDriveList(); });
    $('#reset-layout').addEventListener('click', () => setPref({ drives: true, details: true, timeline: true, timelineHeight: null }));
    $('#toggle-drives').addEventListener('click', () => setPref({ drives: !prefs.drives }));
    $('#toggle-details').addEventListener('click', () => setPref({ details: !prefs.details }));
    if (darkQuery) darkQuery.addEventListener('change', () => { if (prefs.theme === 'system') applyTheme(); });
  }

  // ---------------------------------------------------------------- Onboarding tour
  // Four steps, each with a quote (design: style board option C). Shown the first time the viewer
  // opens on a computer; "Don't show this again" (ticked by default) keeps it closed after that, and
  // Settings › Show the tour brings it back. It follows the color theme.

  let tourStep = 1;
  let tourReturn = null;   // what had focus before the tour opened

  function showTourStep(n) {
    tourStep = Math.min(4, Math.max(1, n));
    for (const sec of document.querySelectorAll('.tour-step')) sec.hidden = Number(sec.dataset.step) !== tourStep;
    $('#tour-step-no').textContent = String(tourStep);
    [...document.querySelectorAll('.tour-dots i')].forEach((d, i) => d.classList.toggle('on', i + 1 === tourStep));
    $('.tour-back').hidden = tourStep === 1;
    $('.tour-next').textContent = tourStep === 4 ? 'Get started' : 'Next';
  }

  function openTour() {
    tourReturn = document.activeElement;
    $('#tour-dont-show').checked = true;
    showTourStep(1);
    $('#tour').hidden = false;
    $('.tour-next').focus();
  }

  function closeTour() {
    if ($('#tour').hidden) return;
    $('#tour').hidden = true;
    setPref({ tourSeen: $('#tour-dont-show').checked });
    if (tourReturn && tourReturn.focus && document.contains(tourReturn)) tourReturn.focus();
  }

  function initTour() {
    $('.tour-next').addEventListener('click', () => (tourStep === 4 ? closeTour() : showTourStep(tourStep + 1)));
    $('.tour-back').addEventListener('click', () => showTourStep(tourStep - 1));
    $('.tour-close').addEventListener('click', closeTour);
    $('.tour-skip').addEventListener('click', closeTour);
    $('#tour').addEventListener('keydown', (e) => {
      if (e.key === 'Escape') { e.preventDefault(); closeTour(); return; }
      if (e.key !== 'Tab') return;
      // Keep Tab inside the tour while it is open.
      const f = [...$('#tour').querySelectorAll('button, input')].filter((x) => !x.hidden && x.offsetParent !== null);
      if (!f.length) return;
      if (e.shiftKey && document.activeElement === f[0]) { e.preventDefault(); f[f.length - 1].focus(); }
      else if (!e.shiftKey && document.activeElement === f[f.length - 1]) { e.preventDefault(); f[0].focus(); }
    });
    $('#show-tour').addEventListener('click', () => { $('#settings').hidden = true; $('#settings-button').setAttribute('aria-expanded', 'false'); openTour(); });
    if (!prefs.tourSeen) openTour();
  }

  function initLayout() {
    loadPrefs();
    applyTheme();
    initSettings();
    initSplitter();
    applyLayout();
    initTour();
  }

  function init() {
    initMap();
    initTimeline();
    initLayout();
    for (const b of document.querySelectorAll('.mode')) b.addEventListener('click', () => setMode(b.dataset.mode));
    for (const b of document.querySelectorAll('.open-folder')) b.addEventListener('click', pickFolder);
    for (const b of document.querySelectorAll('.open-files')) b.addEventListener('click', () => $('#file-input').click());
    $('#folder-input').addEventListener('change', (e) => { const f = [...e.target.files]; e.target.value = ''; if (f.length) addFiles(f, (f[0].webkitRelativePath || '').split('/')[0]); });
    $('#file-input').addEventListener('change', (e) => { const f = [...e.target.files]; e.target.value = ''; if (f.length) addFiles(f, 'Opened files'); });
    $('#drive-search').addEventListener('input', renderDriveList);
    for (const t of document.querySelectorAll('.tab')) t.addEventListener('click', () => showTab(t.dataset.tab));
    window.addEventListener('dragover', (e) => { e.preventDefault(); document.body.classList.add('dropping'); });
    window.addEventListener('dragleave', (e) => { if (!e.relatedTarget) document.body.classList.remove('dropping'); });
    window.addEventListener('drop', (e) => {
      e.preventDefault(); document.body.classList.remove('dropping');
      const f = [...e.dataTransfer.files];
      if (f.length) addFiles(f, 'Dropped files');
    });
    renderDriveList();
  }

  // For tests and the browser console.
  window.DriveViewer = { state, openDrive, select, addFiles, openFolder, setMode, openTour, hex: hexState, get map() { return map; } };
  init();
})();
