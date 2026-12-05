// Carrier slider. Opens dist/DriveViewer.html with a made-up Drive Library of two drives on the same
// road, one with a T-Mobile SIM (Fair, -95 dBm) and one with an AT&T SIM (Degraded, -120 dBm), then
// compares them with the slider: each side shows its own carrier, dragging the line moves the
// boundary, the arrow keys move it, a click shows both carriers' numbers, and sides can be swapped.
//   node viewer/build.mjs && node viewer/test/compare.mjs
import { createRequire } from 'node:module';
import { createServer } from 'node:http';
import { readFileSync, mkdirSync, writeFileSync } from 'node:fs';
import { execFileSync } from 'node:child_process';
import { dirname, join } from 'node:path';
import { fileURLToPath } from 'node:url';
import { zip } from './zip.mjs';

const require = createRequire(import.meta.url);
const { chromium } = require('playwright');
const here = dirname(fileURLToPath(import.meta.url));
const out = join(here, 'out');
mkdirSync(out, { recursive: true });

import { inflateSync } from 'node:zlib';

// The same H3 the viewer and the phone use, to give each made-up second its hexes.
const h3 = {};
new Function('exports', 'module', 'define', readFileSync(join(here, '..', 'vendor', 'h3-js', 'h3-js.umd.js'), 'utf8'))(h3, {}, undefined);

const LAT = 44.94;
const lonAt = (s) => +(-123.03 + s * 0.00026).toFixed(6);   // about 20 m a second
const roadHex = (s) => h3.latLngToCell(LAT, lonAt(s), 10);

function makeDrive({ name, carrier, plmn, dbm, start }) {
  const t0 = Date.parse(start);
  const lines = [];
  for (let s = 0; s < 300; s++) {
    lines.push(JSON.stringify({
      time: new Date(t0 + s * 1000).toISOString(),
      location: { lat: LAT, lon: lonAt(s), accuracyM: 4, ageMs: 300, speedMps: 20 },
      hex: { road: roadHex(s), town: h3.latLngToCell(LAT, lonAt(s), 11) },
      subs: [{ slot: 0, carrier, signal: { ageMs: 900, parts: [{ rat: 'LTE', rsrp: dbm, rsrq: -10 }] },
        service: { state: 0, operator: carrier, operatorNumeric: plmn, roaming: false,
          registrations: [{ domain: 2, transport: 1, accessTech: 13, registered: true }] },
        display: { networkType: 13, override: 0 } }],
    }));
  }
  return zip({
    'ticks.jsonl': lines.join('\n') + '\n',
    'device.json': JSON.stringify({ sims: [{ slot: 0, carrier, mcc: plmn.slice(0, 3), mnc: plmn.slice(3) }] }),
    'meta.json': JSON.stringify({ name, durationSec: 300, placement: 'Dash mount' }),
  });
}
const files = {
  'SignalProbe-TMobile-20261204-090000.zip': makeDrive({ name: 'T-Mobile phone', carrier: 'T-Mobile', plmn: '310260', dbm: -95, start: '2026-12-04T17:00:00Z' }),
  'SignalProbe-ATT-20261204-100000.zip': makeDrive({ name: 'AT&T phone', carrier: 'AT&T', plmn: '310410', dbm: -120, start: '2026-12-04T18:00:00Z' }),
};
// The band colors as drawn: 72% over a light map.
const YELLOW = [255, 225, 71], RED = [233, 71, 71];

const html = readFileSync(join(here, '..', 'dist', 'DriveViewer.html'));
const server = createServer((req, res) => { res.writeHead(200, { 'content-type': 'text/html' }); res.end(html); });
await new Promise((r) => server.listen(0, '127.0.0.1', r));
const url = `http://127.0.0.1:${server.address().port}/`;

const failures = [];
const check = (ok, what) => { console.log(`${ok ? 'ok  ' : 'FAIL'} ${what}`); if (!ok) failures.push(what); };

const browser = await chromium.launch();
const context = await browser.newContext({ viewport: { width: 1500, height: 950 }, timezoneId: 'America/Los_Angeles', acceptDownloads: true });
// The onboarding tour opens on a first visit; this test is about other things, so mark it seen.
const SKIP_TOUR = () => { try { const k = 'driveTestViewer.prefs'; const p = JSON.parse(localStorage.getItem(k) || '{}'); if (p.tourSeen === undefined) localStorage.setItem(k, JSON.stringify({ ...p, tourSeen: true })); } catch (_) {} };
await context.addInitScript(SKIP_TOUR);
const page = await context.newPage();
const errors = [];
page.on('pageerror', (e) => errors.push(e.message));
page.on('console', (m) => { if (m.type() === 'error' && !/ERR_|net::/.test(m.text())) errors.push(m.text()); });
await page.goto(url);
await page.evaluate(async (fs) => {
  const lib = await (await navigator.storage.getDirectory()).getDirectoryHandle('Drive Library', { create: true });
  for (const [name, bytes] of Object.entries(fs)) {
    const w = await (await lib.getFileHandle(name, { create: true })).createWritable();
    await w.write(new Uint8Array(bytes)); await w.close();
  }
  await window.DriveViewer.openFolder(lib);
}, Object.fromEntries(Object.entries(files).map(([n, b]) => [n, [...b]])));

await page.click('.mode[data-mode=hex]');
await page.waitForFunction(() => /Built from 2 drives/.test(document.querySelector('#hex-status')?.textContent || '') && !/still reading/.test(document.querySelector('#hex-status').textContent), null, { timeout: 60000 });
const settle = () => page.waitForTimeout(500).then(() => page.waitForFunction(() => !document.querySelector('#busy') || document.querySelector('#busy').hidden));
await page.check('input[name=hex-view][value=compare]'); await settle();
await page.waitForFunction(() => /Carrier comparison/.test(document.querySelector('#hexpanel h2').textContent));
// Hexes big enough to see, the route filling the width.
await page.evaluate(({ lat, lon }) => window.DriveViewer.map.setView([lat, lon], 14, { animate: false }), { lat: LAT, lon: lonAt(150) });
await page.waitForTimeout(600);

check(await page.isVisible('.swipe-handle'), 'the slider shows on the map');
const labels = await page.$$eval('.swipe-label', (l) => l.map((x) => x.textContent));
check(labels[0] === '◀ AT&T' && labels[1] === 'T-Mobile ▶', 'the slider is labeled with both carriers: ' + labels.join(' | '));

// The screen color at the center of a route second's hex, read from a 1-pixel screenshot.
async function pixel(s) {
  const [lat, lon] = h3.cellToLatLng(roadHex(s));   // the hex's center, away from its outline
  const pt = await page.evaluate(({ lat, lon }) => {
    const m = window.DriveViewer.map, p = m.latLngToContainerPoint([lat, lon]), r = m.getContainer().getBoundingClientRect();
    return { x: Math.round(r.left + p.x), y: Math.round(r.top + p.y) };
  }, { lat, lon });
  const png = await page.screenshot({ clip: { x: pt.x, y: pt.y, width: 1, height: 1 } });
  let i = 8, data = [];
  while (i < png.length) {
    const len = png.readUInt32BE(i), type = png.toString('ascii', i + 4, i + 8);
    if (type === 'IDAT') data.push(png.subarray(i + 8, i + 8 + len));
    i += 12 + len;
  }
  return [...inflateSync(Buffer.concat(data)).subarray(1, 4)];
}
const near = (a, b) => a.every((v, i) => Math.abs(v - b[i]) < 45);
const showsColor = async (s, color) => near(await pixel(s), color);
const mapX = (s) => page.evaluate(({ lat, lon }) => window.DriveViewer.map.latLngToContainerPoint([lat, lon]).x / window.DriveViewer.map.getContainer().clientWidth, { lat: LAT, lon: lonAt(s) });

const leftS = 100, rightS = 200;
check(await mapX(leftS) < 0.5 && await mapX(rightS) > 0.5, 'test points sit either side of the middle');
check(await showsColor(leftS, RED), 'left of the line shows AT&T (Degraded red): ' + (await pixel(leftS)).join(','));
check(await showsColor(rightS, YELLOW), 'right of the line shows T-Mobile (Fair yellow): ' + (await pixel(rightS)).join(','));
await page.screenshot({ path: join(out, 'compare.png') });

// Drag the handle most of the way right: the right point is now on AT&T's side.
const box = await page.$eval('#map', (m) => { const r = m.getBoundingClientRect(); return { x: r.left, y: r.top, w: r.width, h: r.height }; });
const h = await page.$eval('.swipe-handle', (e) => { const r = e.getBoundingClientRect(); return { x: r.left + r.width / 2, y: r.top + r.height / 2 }; });
const target = box.x + box.w * ((await mapX(rightS)) + 0.08);
await page.mouse.move(h.x, h.y);
await page.mouse.down();
await page.mouse.move((h.x + target) / 2, h.y, { steps: 5 });
await page.mouse.move(target, h.y, { steps: 5 });
await page.mouse.up();
await page.waitForTimeout(200);
check(await showsColor(rightS, RED), 'after dragging the line right, that point shows AT&T: ' + (await pixel(rightS)).join(','));
const center = await page.evaluate(() => window.DriveViewer.map.getCenter());
check(Math.abs(center.lng - lonAt(150)) < 1e-6, 'dragging the slider does not pan the map');

// Arrow keys on the handle.
await page.focus('.swipe-handle');
for (let i = 0; i < 25; i++) await page.keyboard.press('ArrowLeft');
await page.waitForTimeout(200);
check(await showsColor(rightS, YELLOW), 'the arrow keys move the line back');

// Clicking a hex shows both carriers.
const pt = await page.evaluate(({ lat, lon }) => { const m = window.DriveViewer.map; const p = m.latLngToContainerPoint([lat, lon]); const r = m.getContainer().getBoundingClientRect(); return { x: r.left + p.x, y: r.top + p.y }; }, { lat: LAT, lon: lonAt(rightS) });
await page.mouse.click(pt.x, pt.y);
await page.waitForFunction(() => /Selected hex/.test(document.querySelector('#hex-detail').textContent));
const detail = await page.textContent('#hex-detail');
check(/AT&T \(left\)/.test(detail) && /-120 dBm/.test(detail) && /T-Mobile \(right\)/.test(detail) && /-95 dBm/.test(detail), 'clicking a hex shows both carriers side by side');

// Swap sides.
await page.click('text=Swap sides'); await settle();
const swapped = await page.$$eval('.swipe-label', (l) => l.map((x) => x.textContent));
// The line is left of both points now (the arrow keys moved it), so they show the right-hand carrier.
check(swapped[0] === '◀ T-Mobile' && swapped[1] === 'AT&T ▶' && await showsColor(rightS, RED), '"Swap sides" puts AT&T on the right: ' + swapped.join(' | '));

// Leaving compare hides the slider.
await page.check('input[name=hex-view][value=coverage]'); await settle();
check(!(await page.isVisible('.swipe-handle')) && await showsColor(leftS, YELLOW) && await showsColor(rightS, YELLOW), 'back to Coverage: no slider, one carrier everywhere');
await page.check('input[name=hex-view][value=compare]'); await settle();
await page.click('.mode[data-mode=drive]');
check(!(await page.isVisible('.swipe-handle')), 'switching to One drive hides the slider');

check(errors.length === 0, 'no page errors' + (errors.length ? ': ' + errors.join('; ') : ''));
await browser.close();
server.close();
if (failures.length) { console.log(`\n${failures.length} check(s) failed`); process.exit(1); }
console.log('\nAll checks passed. Screenshots in viewer/test/out/.');
