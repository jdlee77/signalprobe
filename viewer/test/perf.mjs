// Speed check: opens a made-up 10-hour, two-SIM drive (the longest drive the viewer must handle
// smoothly) and measures how long the page is frozen while opening it, zooming and panning.
//   node viewer/build.mjs && node viewer/test/perf.mjs
// Uses the Playwright that is installed on the machine (require('playwright')).
import { createRequire } from 'node:module';
import { mkdirSync, writeFileSync } from 'node:fs';
import { dirname, join } from 'node:path';
import { fileURLToPath } from 'node:url';
import { zip } from './zip.mjs';

const require = createRequire(import.meta.url);
const { chromium } = require('playwright');
const here = dirname(fileURLToPath(import.meta.url));
const out = join(here, 'out');
mkdirSync(out, { recursive: true });

// A winding 10-hour drive across the valley, 15-25 m/s, signal drifting so colors change often.
// SIM 1 drops to satellite now and then; SIM 2 (FirstNet) stays on.
function makeDrive(hours) {
  const start = Date.parse('2026-12-04T15:00:00Z');
  const reg = (tech) => [{ domain: 2, transport: 1, accessTech: tech, registered: true }];
  const lines = [];
  let lat = 44.0, lon = -123.6, heading = 0;
  for (let s = 0; s < hours * 3600; s++) {
    heading += Math.sin(s / 97) * 0.05;
    const v = 15 + 10 * Math.abs(Math.sin(s / 611));
    lat += Math.cos(heading) * v / 111000;
    lon += Math.sin(heading) * v / 80000;
    const t = new Date(start + s * 1000).toISOString();
    const wave = Math.sin(s / 53) * 18 + Math.sin(s / 371) * 12;
    const sat = s % 3600 > 3300;
    const sim1 = sat
      ? { slot: 0, carrier: 'T-Mobile', signal: { ageMs: 1500, parts: [{ rat: 'LTE', rsrp: -121, rsrq: -12 }] },
          service: { state: 0, operator: 'T-Mobile SpaceX', operatorNumeric: '310830', roaming: true, nonTerrestrial: true, registrations: reg(13) },
          display: { networkType: 13, override: 0 },
          satellite: { checks: { androidFlag: true, registrationFlag: true, carrierSatelliteActive: true, carrierSatelliteSignalLevel: 2, networkName: 'T-Mobile SpaceX' } } }
      : { slot: 0, carrier: 'T-Mobile', signal: { ageMs: 900, parts: [{ rat: 'LTE', rsrp: Math.round(-98 + wave), rsrq: -10, rssnr: 8 }] },
          service: { state: 0, operator: 'T-Mobile', operatorNumeric: '310260', roaming: false, registrations: reg(13) }, display: { networkType: 13, override: 0 } };
    const sim2 = { slot: 1, carrier: 'FirstNet', signal: { ageMs: 700, parts: [{ rat: 'NR', ssRsrp: Math.round(-100 - wave), ssSinr: 5 }] },
      service: { state: 0, operator: 'AT&T', operatorNumeric: '313100', roaming: false, registrations: reg(20) }, display: { networkType: 20, override: 0 } };
    const tick = { time: t, location: { lat: +lat.toFixed(6), lon: +lon.toFixed(6), accuracyM: 4, ageMs: 300, speedMps: v },
      subs: [sim1, sim2] };
    if (s % 30 === 0) tick.dataCheck = { ok: true, ms: 150 };
    lines.push(JSON.stringify(tick));
  }
  return {
    'ticks.jsonl': lines.join('\n') + '\n',
    'device.json': JSON.stringify({ manufacturer: 'Test', model: 'Phone', android: '17',
      sims: [{ slot: 0, carrier: 'T-Mobile', mcc: '310', mnc: '260' }, { slot: 1, carrier: 'FirstNet', mcc: '313', mnc: '100' }] }),
    'meta.json': JSON.stringify({ name: 'Ten hour drive', durationSec: hours * 3600 }),
  };
}

const hours = Number(process.argv[2] || 10);
const zipPath = join(out, `SignalProbe-Perf-${hours}h-drive-20261204-070000.zip`);
writeFileSync(zipPath, zip(makeDrive(hours)));

const proxy = process.env.HTTPS_PROXY || process.env.https_proxy;
const browser = await chromium.launch(proxy ? { proxy: { server: proxy } } : {});
const page = await browser.newPage({ viewport: { width: 1500, height: 950 }, timezoneId: 'America/Los_Angeles', deviceScaleFactor: 1 });
// The onboarding tour opens on a first visit; this test is about other things, so mark it seen.
const SKIP_TOUR = () => { try { const k = 'driveTestViewer.prefs'; const p = JSON.parse(localStorage.getItem(k) || '{}'); if (p.tourSeen === undefined) localStorage.setItem(k, JSON.stringify({ ...p, tourSeen: true })); } catch (_) {} };
await page.addInitScript(SKIP_TOUR);
const errors = [];
page.on('pageerror', (e) => errors.push(e.message));
await page.goto('file://' + join(here, '..', 'dist', 'DriveViewer.html'));
// Counts every stretch where the page could not respond (a "long task": over 50 ms).
await page.evaluate(() => {
  window.__blocked = [];
  new PerformanceObserver((l) => { for (const e of l.getEntries()) window.__blocked.push(e.duration); }).observe({ entryTypes: ['longtask'] });
});
const settle = () => page.evaluate(() => new Promise((r) => setTimeout(() => requestAnimationFrame(() => requestAnimationFrame(r)), 400)));
const take = () => page.evaluate(() => { const b = window.__blocked; window.__blocked = []; return { total: Math.round(b.reduce((a, x) => a + x, 0)), worst: Math.round(Math.max(0, ...b)) }; });

const t0 = Date.now();
await page.setInputFiles('#file-input', zipPath);
await page.waitForSelector('#workspace:not([hidden])', { timeout: 300000 });
await settle();
const openMs = Date.now() - t0;
const opened = await take();
const points = await page.$$eval('.leaflet-control-layers-overlays .count', (c) => c.reduce((n, x) => n + Number(x.textContent), 0));
console.log(`${hours} h drive, ${points} map points. Open: ${(openMs / 1000).toFixed(1)} s (frozen ${opened.total} ms, longest ${opened.worst} ms)`);

const box = await page.locator('#map').boundingBox();
const cx = box.x + box.width / 2, cy = box.y + box.height / 2;
await page.mouse.move(cx, cy);
const steps = [];
for (const [what, act] of [
  ['zoom in', () => page.mouse.wheel(0, -300)],
  ['zoom in', () => page.mouse.wheel(0, -300)],
  ['pan', async () => { await page.mouse.down(); await page.mouse.move(cx + 300, cy + 150, { steps: 15 }); await page.mouse.up(); }],
  ['zoom out', () => page.mouse.wheel(0, 300)],
  ['zoom out', () => page.mouse.wheel(0, 300)],
  ['pan', async () => { await page.mouse.down(); await page.mouse.move(cx - 300, cy - 150, { steps: 15 }); await page.mouse.up(); }],
]) {
  await act(); await settle();
  const b = await take();
  steps.push(b);
  console.log(`  ${what.padEnd(8)} frozen ${b.total} ms, longest ${b.worst} ms`);
}
const tl = await page.locator('#timeline').boundingBox();
const ty = tl.y + 60;
for (const [what, act] of [
  ['timeline click', () => page.mouse.click(tl.x + tl.width * 0.3, ty)],
  ['timeline click', () => page.mouse.click(tl.x + tl.width * 0.7, ty)],
  ['timeline drag-zoom', async () => { await page.mouse.move(tl.x + tl.width * 0.4, ty); await page.mouse.down(); await page.mouse.move(tl.x + tl.width * 0.5, ty, { steps: 10 }); await page.mouse.up(); }],
]) {
  await act(); await settle();
  const b = await take();
  steps.push(b);
  console.log(`  ${what.padEnd(18)} frozen ${b.total} ms, longest ${b.worst} ms`);
}
const worst = Math.max(...steps.map((s) => s.worst));
console.log(`Worst freeze while using the map and timeline: ${worst} ms`);
console.log(errors.length ? 'Page errors: ' + errors.join('; ') : 'No page errors');
await browser.close();
if (process.env.PERF_LIMIT_MS && worst > Number(process.env.PERF_LIMIT_MS)) { console.log('Too slow'); process.exit(1); }
