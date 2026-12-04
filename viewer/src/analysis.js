// Reads every drive in the library once, in the background: its Quality Flags (V2) and its counts
// per hex for the hex map (V3). Both come from the shared rules (the same code as the app), run in a
// Web Worker so the page never freezes. Results are kept in this browser (flags in localStorage, hex
// counts in IndexedDB), so each drive is read only once, until the viewer version changes.
'use strict';

const Analysis = (() => {
  const QUALITY_KEY = 'driveTestViewer.quality';
  const CACHE_MAX = 3000;
  let qualityCache = {};
  try { qualityCache = JSON.parse(localStorage.getItem(QUALITY_KEY) || '{}'); } catch (_) { qualityCache = {}; }

  // A result is reused only for the same file (path, size, date) and the same viewer version, so a
  // rule change in a new viewer reads every drive again.
  const VERSION = document.querySelector('.version') ? document.querySelector('.version').textContent.trim() : '';
  const keyOf = (d) => [VERSION, d.path, d.size, d.modified].join('|');

  // ---- Hex counts kept between visits (IndexedDB; if it is unavailable they are recomputed) ----
  let dbPromise = null;
  function db() {
    if (!dbPromise) {
      dbPromise = new Promise((resolve) => {
        try {
          const req = indexedDB.open('driveTestViewer', 1);
          req.onupgradeneeded = () => req.result.createObjectStore('tallies');
          req.onsuccess = () => resolve(req.result);
          req.onerror = () => resolve(null);
        } catch (_) { resolve(null); }
      });
    }
    return dbPromise;
  }
  async function idb(mode, fn) {
    const d = await db();
    if (!d) return null;
    return new Promise((resolve) => {
      try {
        const tx = d.transaction('tallies', mode);
        const req = fn(tx.objectStore('tallies'));
        tx.oncomplete = () => resolve(req.result);
        tx.onerror = tx.onabort = () => resolve(null);
      } catch (_) { resolve(null); }
    });
  }
  const loadTallies = (key) => idb('readonly', (s) => s.get(key));
  const saveTallies = (key, value) => idb('readwrite', (s) => s.put(value, key));

  // ---- The worker: the shared rules, H3, and every drive's hex counts ----
  let worker = null;
  let nextId = 1;
  const waiting = new Map();

  function startWorker() {
    const rules = document.getElementById('rules-js').textContent;
    const h3 = document.getElementById('h3-js').textContent;
    const main = `
      const R = globalThis['signal-probe:rules'].gov.oregon.odem.signalprobe;
      const library = new R.HexLibrary();
      const shapes = (ids) => { const o = {}; for (const h of ids) o[h] = h3.cellToBoundary(h, true); return JSON.stringify(o); };
      const handlers = {
        analyze: (m) => {
          const a = R.analyzeDrive(m.ticks, m.device, m.meta);
          library.add(m.driveId, a.placement, a.tallies);
          return { quality: a.quality, tallies: a.tallies, placement: a.placement };
        },
        add: (m) => { library.add(m.driveId, m.placement, m.tallies); return true; },
        facets: (m) => library.facetsJson(m.excluded),
        summaries: (m) => library.summariesJson(m.query, m.excluded),
        mapGeoJson: (m) => {
          const ids = JSON.parse(library.summariesJson(m.query, m.excluded)).map((s) => s.h);
          return library.mapGeoJson(m.query, m.excluded, shapes(ids));
        },
        changes: (m) => library.changesJson(m.query, m.excluded),
        changeZip: (m) => {
          const ids = JSON.parse(library.changesJson(m.query, m.excluded)).map((c) => c.h);
          const files = library.changeFiles(m.query, m.excluded, shapes(ids));
          return R.zipTexts([m.name + '.geojson', m.name + '.csv', 'README.txt'], [files[0], files[1], m.readme]);
        },
        exportZip: (m) => {
          const names = [], texts = [];
          for (const [size, label] of [['road', 'RoadHex'], ['town', 'TownHex']]) {
            const files = library.exportFiles(size, m.excluded, shapes(JSON.parse(library.exportHexIds(size, m.excluded))), m.minReadings, m.minDrives, m.spacing);
            names.push('HexSummary-' + label + '.geojson', 'HexSummary-' + label + '.csv');
            texts.push(files[0], files[1]);
          }
          names.push('README.txt'); texts.push(m.readme);
          return R.zipTexts(names, texts);
        },
      };
      onmessage = (e) => {
        const m = e.data;
        try { postMessage({ id: m.id, result: handlers[m.type](m) }); }
        catch (err) { postMessage({ id: m.id, error: String(err && err.message || err) }); }
      };`;
    const url = URL.createObjectURL(new Blob([rules, '\n;', h3, '\n;', main], { type: 'text/javascript' }));
    worker = new Worker(url);
    worker.onmessage = (e) => {
      const w = waiting.get(e.data.id);
      waiting.delete(e.data.id);
      if (!w) return;
      if (e.data.error) w.reject(new Error(e.data.error)); else w.resolve(e.data.result);
    };
  }

  function ask(type, fields) {
    if (!worker) startWorker();
    const id = nextId++;
    return new Promise((resolve, reject) => {
      waiting.set(id, { resolve, reject });
      worker.postMessage({ id, type, ...fields });
    });
  }

  function saveQuality() {
    const keys = Object.keys(qualityCache);
    if (keys.length > CACHE_MAX) for (const k of keys.slice(0, keys.length - CACHE_MAX)) delete qualityCache[k];
    try { localStorage.setItem(QUALITY_KEY, JSON.stringify(qualityCache)); } catch (_) { /* storage full or off */ }
  }

  // ---- Reading drives, one at a time ----
  const inLibrary = new Set();   // drive ids whose hex counts the worker holds
  const pending = new Map();     // key -> promise
  const queue = [];
  let running = false;
  let onChange = () => {};

  /** The drive's Quality Flags if known: { seconds, placement, flags: [{ code, title, detail, at }] }. */
  function known(d) { return qualityCache[keyOf(d)] || null; }

  /** Reads the drive now (ahead of the queue) if needed; resolves to its Quality Flags. */
  function of(d) {
    const k = keyOf(d);
    if (qualityCache[k] && inLibrary.has(d.id)) return Promise.resolve(qualityCache[k]);
    if (pending.has(k)) return pending.get(k);
    const p = (async () => {
      if (qualityCache[k]) {
        const kept = await loadTallies(k);
        if (kept) {
          await ask('add', { driveId: d.id, placement: kept.placement, tallies: kept.tallies });
          inLibrary.add(d.id);
          onChange(d);
          return qualityCache[k];
        }
      }
      const [ticks, device, meta] = await Promise.all([d.read('ticks.jsonl'), d.read('device.json'), d.read('meta.json')]);
      const a = await ask('analyze', { driveId: d.id, ticks: ticks || '', device, meta });
      inLibrary.add(d.id);
      qualityCache[k] = JSON.parse(a.quality);
      saveQuality();
      saveTallies(k, { placement: a.placement, tallies: a.tallies });
      onChange(d);
      return qualityCache[k];
    })();
    pending.set(k, p);
    p.catch(() => {}).finally(() => pending.delete(k));
    return p;
  }

  /** Reads every drive not yet read, one at a time; [changed] is called as each one finishes. */
  function checkAll(drives, changed) {
    onChange = changed || onChange;
    for (const d of drives) if (!(known(d) && inLibrary.has(d.id)) && !queue.includes(d)) queue.push(d);
    if (!running) drain();
  }

  async function drain() {
    running = true;
    while (queue.length) {
      const d = queue.shift();
      if (known(d) && inLibrary.has(d.id)) continue;
      try { await of(d); } catch (err) { console.warn('Could not read', d.path, err); inLibrary.add(d.id); onChange(d); }
    }
    running = false;
  }

  const isChecking = (d) => !known(d) && (queue.includes(d) || pending.has(keyOf(d)));

  return {
    known, of, checkAll, isChecking,
    /** Whether a drive's hex counts are in (or it could not be read). */
    hexReady: (d) => inLibrary.has(d.id),
    facets: (excluded) => ask('facets', { excluded: JSON.stringify(excluded) }).then(JSON.parse),
    summaries: (query, excluded) => ask('summaries', { query: JSON.stringify(query), excluded: JSON.stringify(excluded) }).then(JSON.parse),
    mapGeoJson: (query, excluded) => ask('mapGeoJson', { query: JSON.stringify(query), excluded: JSON.stringify(excluded) }),
    changes: (query, excluded) => ask('changes', { query: JSON.stringify(query), excluded: JSON.stringify(excluded) }).then(JSON.parse),
    changeZip: (query, excluded, name, readme) => ask('changeZip', { query: JSON.stringify(query), excluded: JSON.stringify(excluded), name, readme }),
    exportZip: (excluded, readme, minReadings, minDrives, spacing) => ask('exportZip', { excluded: JSON.stringify(excluded), readme, minReadings, minDrives, spacing }),
  };
})();

// The V2 name for the quality half, used by the drive list and the Drive tab.
const Quality = Analysis;
