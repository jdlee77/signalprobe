// Signal Probe test server: a Cloudflare Worker that speaks the LibreSpeed protocol.
//
// Paste this whole file into a new Worker in the Cloudflare dashboard and deploy it
// (see test-server/README.md). It runs on Cloudflare's free plan. It stores and logs
// nothing: download data is generated on the fly and upload data is thrown away.
//
// Endpoints (the same paths LibreSpeed servers use, with or without "backend/" and ".php"):
//   GET  /garbage?ckSize=N  download: N MiB (1-1024, default 4) of random bytes
//   POST /empty             upload: reads and discards the body
//   GET  /empty             latency check: an empty reply
//   GET  /getIP             the caller's IP address and network name, as LibreSpeed returns it
//   GET  /                  a short plain-text description, for a "Check server" button
//
// Optional key: add a secret named TEST_KEY to the Worker (Settings > Variables and Secrets)
// and every request must then carry it, as ?key=... or an X-Test-Key header.

const MIB = 1024 * 1024;
const MAX_CHUNKS = 1024; // LibreSpeed's own limit
const DEFAULT_CHUNKS = 4; // LibreSpeed's own default

// One MiB of random bytes, made once per Worker instance and sent repeatedly, as LibreSpeed's
// garbage.php does. Random bytes can't be compressed by anything along the way.
let block = null;
function randomBlock() {
  if (!block) {
    block = new Uint8Array(MIB);
    for (let i = 0; i < MIB; i += 65536) crypto.getRandomValues(block.subarray(i, i + 65536));
  }
  return block;
}

const NO_CACHE = {
  'Cache-Control': 'no-store, no-cache, must-revalidate, max-age=0, s-maxage=0, no-transform',
  Pragma: 'no-cache',
};
const CORS = {
  'Access-Control-Allow-Origin': '*',
  'Access-Control-Allow-Methods': 'GET, POST, OPTIONS',
  'Access-Control-Allow-Headers': 'Content-Encoding, Content-Type, X-Test-Key',
  'Timing-Allow-Origin': '*',
};

function endpoint(pathname) {
  // "/backend/garbage.php", "/garbage.php", "/backend/garbage" and "/garbage" all mean garbage.
  const name = pathname.replace(/\/+$/, '').split('/').pop().replace(/\.php$/, '').toLowerCase();
  return name || 'root';
}

function download(url) {
  const asked = url.searchParams.get('ckSize');
  let chunks = /^\d+$/.test(asked || '') && +asked > 0 ? Math.min(+asked, MAX_CHUNKS) : DEFAULT_CHUNKS;
  const data = randomBlock();
  const body = new ReadableStream({
    pull(controller) {
      if (chunks-- > 0) controller.enqueue(data);
      else controller.close();
    },
  });
  return new Response(body, {
    headers: {
      ...NO_CACHE,
      ...CORS,
      'Content-Type': 'application/octet-stream',
      'Content-Disposition': 'attachment; filename=random.dat',
    },
  });
}

async function upload(request) {
  // Read and discard the body. Nothing is kept.
  if (request.body) {
    const reader = request.body.getReader();
    while (!(await reader.read()).done) { /* discard */ }
  }
  return new Response(null, { headers: { ...NO_CACHE, ...CORS, Connection: 'keep-alive' } });
}

function whoAmI(request) {
  const ip = request.headers.get('CF-Connecting-IP') || '';
  const org = (request.cf && request.cf.asOrganization) || '';
  const body = JSON.stringify({
    processedString: org ? `${ip} - ${org}` : ip,
    rawIspInfo: org ? { org, asn: request.cf && request.cf.asn } : '',
  });
  return new Response(body, { headers: { ...NO_CACHE, ...CORS, 'Content-Type': 'application/json' } });
}

export default {
  async fetch(request, env) {
    const url = new URL(request.url);
    if (request.method === 'OPTIONS') return new Response(null, { status: 204, headers: CORS });

    if (env && env.TEST_KEY) {
      const key = url.searchParams.get('key') || request.headers.get('X-Test-Key');
      if (key !== env.TEST_KEY) return new Response('Wrong or missing key\n', { status: 403, headers: { ...NO_CACHE, ...CORS } });
    }

    switch (endpoint(url.pathname)) {
      case 'garbage':
        return request.method === 'GET' ? download(url) : new Response('Use GET\n', { status: 405, headers: CORS });
      case 'empty':
        return request.method === 'POST' ? upload(request) : new Response(null, { headers: { ...NO_CACHE, ...CORS } });
      case 'getip':
        return whoAmI(request);
      case 'root':
        return new Response('Signal Probe test server (LibreSpeed-compatible). Nothing is stored.\n', {
          headers: { ...NO_CACHE, ...CORS, 'Content-Type': 'text/plain; charset=utf-8', 'X-Signal-Probe-Test-Server': '1' },
        });
      default:
        return new Response('Not found\n', { status: 404, headers: { ...NO_CACHE, ...CORS } });
    }
  },
};
