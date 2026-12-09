// Checks a LibreSpeed-compatible test server and runs one Full test against it, the way
// Signal Probe will: latency, then download and upload over 3 connections at once, with
// latency checks during each transfer. Needs Node 18 or newer; nothing to install.
//
//   node test-server/check.mjs https://your-worker.your-name.workers.dev
//   node test-server/check.mjs https://speed.example.org/backend --seconds 8 --key abc123
//
// Prints what it found and exits non-zero if the server doesn't behave like a test server.

const args = process.argv.slice(2);
const opt = (name, dflt) => {
  const i = args.indexOf('--' + name);
  return i >= 0 ? args[i + 1] : dflt;
};
const base = (args.find((a) => /^https?:\/\//.test(a)) || '').replace(/\/+$/, '');
if (!base) {
  console.error('Usage: node test-server/check.mjs <server address> [--seconds 8] [--streams 3] [--key KEY]');
  process.exit(2);
}
const SECONDS = +opt('seconds', 8);
const STREAMS = +opt('streams', 3);
const CHUNK_MIB = +opt('chunk', 4); // request size, MiB: 4 keeps each request well inside Cloudflare's free-plan CPU limit
const KEY = opt('key', '');
const MIB = 1024 * 1024;

const url = (path, extra = '') =>
  `${base}/${path}?r=${Math.random()}${extra}${KEY ? '&key=' + encodeURIComponent(KEY) : ''}`;
const now = () => performance.now();
let failures = 0;
const ok = (good, text) => {
  console.log(`${good ? 'ok  ' : 'FAIL'} ${text}`);
  if (!good) failures++;
};
const mbps = (bytes, ms) => ((bytes * 8) / (ms / 1000) / 1e6).toFixed(1);
const median = (xs) => { const s = [...xs].sort((a, b) => a - b); return s.length ? s[Math.floor(s.length / 2)] : NaN; };
const jitter = (xs) => xs.length < 2 ? 0 : xs.slice(1).reduce((t, x, i) => t + Math.abs(x - xs[i]), 0) / (xs.length - 1);

async function ping() {
  const t = now();
  const r = await fetch(url('empty.php'), { cache: 'no-store' });
  await r.arrayBuffer();
  if (!r.ok) throw new Error('HTTP ' + r.status);
  return now() - t;
}

// Pings every 250 ms until stop() is called: latency while the connection is busy.
function pingWhile() {
  const samples = [];
  let running = true;
  const loop = (async () => {
    while (running) {
      try { samples.push(await ping()); } catch { /* a lost ping during load is not fatal here */ }
      await new Promise((r) => setTimeout(r, 250));
    }
  })();
  return async () => { running = false; await loop; return samples; };
}

// Runs fn(stream, deadline, count) on STREAMS connections at once for SECONDS seconds.
// Bytes in the first second are left out of the speed, as the FCC asks (ramp-up).
async function transfer(fn) {
  const counts = [];
  const t0 = now();
  const deadline = t0 + SECONDS * 1000;
  const count = (n) => counts.push([now(), n]);
  await Promise.all(Array.from({ length: STREAMS }, (_, s) => fn(s, deadline, count)));
  const end = Math.min(now(), deadline);
  const total = counts.reduce((t, [, n]) => t + n, 0);
  const after = counts.filter(([t]) => t >= t0 + 1000).reduce((t, [, n]) => t + n, 0);
  return { total, mbpsAll: mbps(total, end - t0), mbpsSteady: mbps(after, end - t0 - 1000) };
}

async function downloadStream(_s, deadline, count) {
  const ac = new AbortController();
  const timer = setTimeout(() => ac.abort(), deadline - now());
  try {
    while (now() < deadline) {
      const r = await fetch(url('garbage.php', `&ckSize=${CHUNK_MIB}`), { signal: ac.signal, cache: 'no-store' });
      if (!r.ok) throw new Error('HTTP ' + r.status);
      for await (const part of r.body) count(part.byteLength);
    }
  } catch (e) {
    if (e.name !== 'AbortError') throw e;
  } finally {
    clearTimeout(timer);
  }
}

// Random, so nothing along the way can compress it.
const uploadBody = new Uint8Array(CHUNK_MIB * MIB);
for (let i = 0; i < uploadBody.length; i += 65536) crypto.getRandomValues(uploadBody.subarray(i, i + 65536));

async function uploadStream(_s, deadline, count) {
  // Upload in 1 MiB pieces of one streamed body, so progress is counted as it goes.
  const ac = new AbortController();
  const timer = setTimeout(() => ac.abort(), deadline - now());
  try {
    while (now() < deadline) {
      let sent = 0;
      const body = new ReadableStream({
        pull(c) {
          if (sent >= uploadBody.length || now() >= deadline) return c.close();
          const piece = uploadBody.subarray(sent, sent + MIB);
          sent += piece.byteLength;
          c.enqueue(piece);
          count(piece.byteLength);
        },
      });
      const r = await fetch(url('empty.php'), {
        method: 'POST', body, duplex: 'half', signal: ac.signal,
        headers: { 'Content-Type': 'application/octet-stream', 'Content-Encoding': 'identity' },
      });
      await r.arrayBuffer();
      if (!r.ok) throw new Error('HTTP ' + r.status);
    }
  } catch (e) {
    if (e.name !== 'AbortError') throw e;
  } finally {
    clearTimeout(timer);
  }
}

console.log(`Checking ${base}  (${STREAMS} connections, ${SECONDS} s each way, ${CHUNK_MIB} MiB requests)\n`);

// 1. Is it a test server?
try {
  const r = await fetch(url('empty.php'), { cache: 'no-store' });
  ok(r.ok, `latency endpoint answers (HTTP ${r.status})`);
  const g = await fetch(url('garbage.php', '&ckSize=1'), { cache: 'no-store' });
  const bytes = new Uint8Array(await g.arrayBuffer());
  ok(g.ok && bytes.length === MIB, `download endpoint sends 1 MiB when asked (got ${bytes.length} bytes)`);
  ok(!g.headers.get('content-encoding'), `download is not compressed (Content-Encoding: ${g.headers.get('content-encoding') || 'none'})`);
  const seen = new Set(bytes.subarray(0, 4096));
  ok(seen.size > 200, `download data looks random (${seen.size} distinct byte values in the first 4 KB)`);
  ok(/no-store/.test(g.headers.get('cache-control') || ''), 'download is marked not to be cached');
  const ip = await fetch(url('getIP.php'), { cache: 'no-store' });
  if (ip.ok) console.log(`info your address as the server sees it: ${(await ip.json().catch(() => ({}))).processedString || '(not given)'}`);
} catch (e) {
  ok(false, `server did not answer: ${e.message}`);
  process.exit(1);
}

// 2. Idle latency.
const idle = [];
for (let i = 0; i < 10; i++) idle.push(await ping());
console.log(`\nLatency, idle:        median ${median(idle).toFixed(0)} ms, jitter ${jitter(idle).toFixed(1)} ms (10 checks)`);

// 3. Download, then upload, each with latency checks while busy.
let stop = pingWhile();
const dl = await transfer(downloadStream);
let busy = await stop();
console.log(`Download:             ${dl.mbpsSteady} Mbps after ramp-up (${dl.mbpsAll} overall), ${(dl.total / MIB).toFixed(0)} MiB`);
console.log(`  latency while busy: median ${median(busy).toFixed(0)} ms, jitter ${jitter(busy).toFixed(1)} ms (${busy.length} checks)`);
ok(dl.total > 0, 'download moved data');

stop = pingWhile();
const ul = await transfer(uploadStream);
busy = await stop();
console.log(`Upload:               ${ul.mbpsSteady} Mbps after ramp-up (${ul.mbpsAll} overall), ${(ul.total / MIB).toFixed(0)} MiB`);
console.log(`  latency while busy: median ${median(busy).toFixed(0)} ms, jitter ${jitter(busy).toFixed(1)} ms (${busy.length} checks)`);
ok(ul.total > 0, 'upload moved data');

console.log(`\nData used: about ${((dl.total + ul.total) / MIB).toFixed(0)} MiB.`);
console.log(failures ? `\n${failures} check(s) failed.` : '\nAll checks passed.');
process.exit(failures ? 1 : 0);
