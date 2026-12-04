// Quality Flags for every drive in the library, checked in the background. The check is the shared
// rules' QualityCheck (the same code as the app), run in a Web Worker so the page never freezes,
// one drive at a time. Results are kept in this browser, so each drive is checked only once.
'use strict';

const Quality = (() => {
  const CACHE_KEY = 'driveTestViewer.quality';
  const CACHE_MAX = 3000;
  let cache = {};
  try { cache = JSON.parse(localStorage.getItem(CACHE_KEY) || '{}'); } catch (_) { cache = {}; }

  // A result is reused only for the same file (path, size, date) and the same viewer version, so a
  // rule change in a new viewer checks every drive again.
  const VERSION = document.querySelector('.version') ? document.querySelector('.version').textContent.trim() : '';
  const keyOf = (d) => [VERSION, d.path, d.size, d.modified].join('|');

  let worker = null;
  let nextId = 1;
  const waiting = new Map();   // request id -> { resolve, reject }
  const queue = [];            // drives waiting to be checked
  const pending = new Map();   // key -> promise of a result
  let running = false;
  let onChange = () => {};

  function startWorker() {
    const rules = document.getElementById('rules-js').textContent;
    const main = `
      const R = globalThis['signal-probe:rules'].gov.oregon.odem.signalprobe;
      onmessage = (e) => {
        const { id, ticks, device, meta } = e.data;
        try { postMessage({ id, json: R.qualityOf(ticks, device, meta) }); }
        catch (err) { postMessage({ id, error: String(err && err.message || err) }); }
      };`;
    const url = URL.createObjectURL(new Blob([rules, '\n;', main], { type: 'text/javascript' }));
    worker = new Worker(url);
    worker.onmessage = (e) => {
      const w = waiting.get(e.data.id);
      waiting.delete(e.data.id);
      if (!w) return;
      if (e.data.error) w.reject(new Error(e.data.error)); else w.resolve(JSON.parse(e.data.json));
    };
  }

  function runInWorker(ticks, device, meta) {
    if (!worker) startWorker();
    const id = nextId++;
    return new Promise((resolve, reject) => {
      waiting.set(id, { resolve, reject });
      worker.postMessage({ id, ticks, device, meta });
    });
  }

  function save() {
    const keys = Object.keys(cache);
    if (keys.length > CACHE_MAX) for (const k of keys.slice(0, keys.length - CACHE_MAX)) delete cache[k];
    try { localStorage.setItem(CACHE_KEY, JSON.stringify(cache)); } catch (_) { /* storage full or off: check again next time */ }
  }

  /** The drive's result if already known: { seconds, placement, flags: [{ code, title, detail, at }] }. */
  function known(d) { return cache[keyOf(d)] || null; }

  /** The drive's result, checking it now (ahead of the background queue) if needed. */
  function of(d) {
    const k = keyOf(d);
    if (cache[k]) return Promise.resolve(cache[k]);
    if (pending.has(k)) return pending.get(k);
    const p = (async () => {
      const [ticks, device, meta] = await Promise.all([d.read('ticks.jsonl'), d.read('device.json'), d.read('meta.json')]);
      const result = await runInWorker(ticks || '', device, meta);
      cache[k] = result;
      save();
      onChange(d);
      return result;
    })();
    pending.set(k, p);
    p.catch(() => {}).finally(() => pending.delete(k));
    return p;
  }

  /** Checks every drive not yet known, one at a time; [changed] is called as each one finishes. */
  function checkAll(drives, changed) {
    onChange = changed || onChange;
    for (const d of drives) if (!known(d) && !queue.includes(d)) queue.push(d);
    if (!running) drain();
  }

  async function drain() {
    running = true;
    while (queue.length) {
      const d = queue.shift();
      if (known(d)) continue;
      try { await of(d); } catch (err) { console.warn('Quality check failed for', d.path, err); }
    }
    running = false;
  }

  const isChecking = (d) => !known(d) && (queue.includes(d) || pending.has(keyOf(d)));

  return { known, of, checkAll, isChecking };
})();
