# Signal Probe test server

Signal Probe's speed tests need a **Test Server** to send data to and from. The project doesn't run one ([ADR 0009](../docs/adr/0009-users-choose-the-speed-test-server.md)), so each user or organization picks one:

- **A Cloudflare Worker on your own free Cloudflare account**: the file [`worker.js`](worker.js) here. No server to look after, no cost.
- **A LibreSpeed server** you already run or start yourself: free, open-source software.
- **M-Lab**, the free public service, chosen in the app, for "Test here" Spot Tests only. Nothing to set up; it publishes every result with your IP address.

Both kinds of server speak the same LibreSpeed protocol, so Signal Probe treats them alike. Give the app the **server address**: the address of the folder that holds `garbage.php`, `empty.php` and `getIP.php` (for the Worker, just its address).

## Option 1: a free Cloudflare Worker (about 10 minutes)

The Worker makes its test data on the fly and throws away what is uploaded. It stores and logs nothing.

1. Sign up for a free account at [dash.cloudflare.com](https://dash.cloudflare.com/sign-up). No card is needed for the free plan.
2. In the dashboard, open **Workers & Pages** and choose **Create**, then start from the **Hello World** example. Name it, for example `signal-probe-test`, and choose **Deploy**. (Cloudflare renames these buttons from time to time; the steps stay the same.)
3. Choose **Edit code**. Delete everything in the editor, paste in the whole of [`worker.js`](worker.js), and choose **Deploy**.
4. Copy the Worker's address, which looks like `https://signal-probe-test.your-name.workers.dev`. That is the server address for Signal Probe. Opening it in a browser shows "Signal Probe test server (LibreSpeed-compatible)".
5. Optional, to keep strangers from using it: in the Worker's **Settings → Variables and Secrets**, add a **Secret** named `TEST_KEY` with any long random value, and deploy. Then give Signal Probe the same key. Anyone without it gets "Wrong or missing key".

**Limits of the free plan.** Cloudflare's free plan allows 100,000 requests a day, and a speed test makes about 30, so about 3,000 tests a day. It can't run up a bill: past the limit, the Worker just stops answering until the next day. Each request may use only 10 ms of processing time, which is why Signal Probe moves data in 4 MB requests: measured on Cloudflare's own runtime, a 4 MB download uses about 2 ms and a 4 MB upload about 3.5 ms.

**Turn off logs** if Cloudflare turned them on: in the Worker's **Settings → Observability**, leave **Workers Logs** off, so nothing about who tested is kept.

If you use Cloudflare's command-line tool instead of the dashboard, `npx wrangler deploy` from this folder deploys the same Worker ([`wrangler.toml`](wrangler.toml) is set up for it), and `npx wrangler secret put TEST_KEY` adds the key.

## Option 2: a LibreSpeed server

[LibreSpeed](https://github.com/librespeed/speedtest) runs on any computer or small rented server that can run Docker. To start just the test endpoints (no web page) on port 80:

```bash
docker run -d --restart unless-stopped -e MODE=backend -p 80:8080 --name speedtest ghcr.io/librespeed/speedtest
```

The server address is then `http://your-server/`. A LibreSpeed server set up with its web page (`MODE=standalone`) keeps the endpoints in a `backend` folder, so the address is `http://your-server/backend`. Put it behind HTTPS (for example with a free Let's Encrypt certificate): Android apps refuse plain `http://` addresses unless they are built to allow them.

A server you rent may charge for data. How much a test moves depends on the connection: at 100 Mbps down and 20 up, one test moves about 120 MB, mostly downloaded from the server.

## Check a server

[`check.mjs`](check.mjs) does what the app's **Check server** button will do, then runs one Full test the way Signal Probe will: latency, then 8 seconds of download and 8 of upload over 3 connections at once, with latency checks during each. It needs [Node.js](https://nodejs.org) 18 or newer and nothing else.

```bash
node test-server/check.mjs https://signal-probe-test.your-name.workers.dev
```

Add `--key YOUR_KEY` if the server has a key. Options: `--seconds 8`, `--streams 3`, `--chunk 4` (MB per request). It uses real data: on a fast connection, a run can move a few hundred MB.

## What was checked

- The Worker passes every check in `check.mjs` on Cloudflare's own local runtime (wrangler 4.172): correct, random, uncompressed, uncached download data; uploads read and discarded; latency checks answered; the key refused when wrong or missing and accepted as `?key=` or an `X-Test-Key` header.
- `check.mjs` also passes against LibreSpeed's own PHP server code, so the app can treat both kinds of server the same.
- The processing time per request was measured on the local runtime. It hasn't yet been measured on a real free Cloudflare account; Cloudflare shows each Worker's CPU time in its dashboard, so the first real deployment confirms it.
