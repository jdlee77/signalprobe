// Quality control (V2): Quality Flags and excluding a drive. Opens dist/DriveViewer.html in a real
// browser with a made-up Drive Library of two drives, one clean and one short with the phone in a
// bag, then excludes the flagged one and checks that the note is saved beside its file, read back
// by a fresh visit (as another person would see it), and can be undone.
//   node viewer/build.mjs && node viewer/test/review.mjs
// The library lives in the browser's private file storage, which needs the page served over http.
import { createRequire } from 'node:module';
import { createServer } from 'node:http';
import { readFileSync, mkdirSync, writeFileSync } from 'node:fs';
import { dirname, join } from 'node:path';
import { fileURLToPath } from 'node:url';
import { zip } from './zip.mjs';

const require = createRequire(import.meta.url);
const { chromium } = require('playwright');
const here = dirname(fileURLToPath(import.meta.url));
const out = join(here, 'out');
mkdirSync(out, { recursive: true });

// A made-up one-SIM drive heading east from Salem, one tick per second.
function makeDrive(name, seconds, placement, startIso) {
  const start = Date.parse(startIso);
  const lines = [];
  for (let s = 0; s < seconds; s++) {
    lines.push(JSON.stringify({
      time: new Date(start + s * 1000).toISOString(),
      location: { lat: 44.94, lon: +(-123.03 + s * 0.00026).toFixed(6), accuracyM: 4, ageMs: 300, speedMps: 20 },
      subs: [{ slot: 0, carrier: 'T-Mobile', signal: { ageMs: 900, parts: [{ rat: 'LTE', rsrp: -95, rsrq: -10 }] },
        service: { state: 0, operator: 'T-Mobile', operatorNumeric: '310260', roaming: false,
          registrations: [{ domain: 2, transport: 1, accessTech: 13, registered: true }] },
        display: { networkType: 13, override: 0 } }],
    }));
  }
  return zip({
    'ticks.jsonl': lines.join('\n') + '\n',
    'device.json': JSON.stringify({ sims: [{ slot: 0, carrier: 'T-Mobile', mcc: '310', mnc: '260' }] }),
    'meta.json': JSON.stringify({ name, durationSec: seconds, placement }),
  });
}
const library = {
  'SignalProbe-Clean-drive-20261204-090000.zip': makeDrive('Clean drive', 600, 'Dash mount', '2026-12-04T17:00:00Z'),
  'SignalProbe-Bag-drive-20261204-100000.zip': makeDrive('Bag drive', 120, 'Pocket/bag', '2026-12-04T18:00:00Z'),
};
for (const [n, b] of Object.entries(library)) writeFileSync(join(out, n), b);

const html = readFileSync(join(here, '..', 'dist', 'DriveViewer.html'));
const server = createServer((req, res) => { res.writeHead(200, { 'content-type': 'text/html' }); res.end(html); });
await new Promise((r) => server.listen(0, '127.0.0.1', r));
const url = `http://127.0.0.1:${server.address().port}/`;

const failures = [];
const check = (ok, what) => { console.log(`${ok ? 'ok  ' : 'FAIL'} ${what}`); if (!ok) failures.push(what); };

const browser = await chromium.launch();
const context = await browser.newContext({ viewport: { width: 1500, height: 950 }, timezoneId: 'America/Los_Angeles' });
// The onboarding tour opens on a first visit; this test is about other things, so mark it seen.
const SKIP_TOUR = () => { try { const k = 'driveTestViewer.prefs'; const p = JSON.parse(localStorage.getItem(k) || '{}'); if (p.tourSeen === undefined) localStorage.setItem(k, JSON.stringify({ ...p, tourSeen: true })); } catch (_) {} };
await context.addInitScript(SKIP_TOUR);
const page = await context.newPage();
const errors = [];
page.on('pageerror', (e) => errors.push(e.message));
page.on('console', (m) => { if (m.type() === 'error' && !/ERR_|net::/.test(m.text())) errors.push(m.text()); });
await page.goto(url);

// Puts the library into the browser's private storage, under "Drive Library".
await page.evaluate(async (files) => {
  const root = await navigator.storage.getDirectory();
  const lib = await root.getDirectoryHandle('Drive Library', { create: true });
  for (const [name, bytes] of Object.entries(files)) {
    const w = await (await lib.getFileHandle(name, { create: true })).createWritable();
    await w.write(new Uint8Array(bytes)); await w.close();
  }
}, Object.fromEntries(Object.entries(library).map(([n, b]) => [n, [...b]])));
const openLibrary = () => page.evaluate(async () => {
  const lib = await (await navigator.storage.getDirectory()).getDirectoryHandle('Drive Library');
  await window.DriveViewer.openFolder(lib);
});
const noteText = () => page.evaluate(async () => {
  const lib = await (await navigator.storage.getDirectory()).getDirectoryHandle('Drive Library');
  try { return await (await (await lib.getFileHandle('SignalProbe-Bag-drive-20261204-100000.review.json')).getFile()).text(); } catch (_) { return null; }
});
const itemText = (name) => page.$$eval('.drive', (items, n) => (items.find((i) => i.querySelector('.drive-name').textContent === n) || {}).innerText || null, name);

await openLibrary();
await page.waitForFunction(() => document.querySelectorAll('.drive .badge.checking').length === 0 && document.querySelectorAll('.drive').length === 2, null, { timeout: 30000 });
check(/2 quality flags/.test(await itemText('Bag drive')), 'the flagged drive shows its flags in the list: ' + (await itemText('Bag drive')).replace(/\n/g, ' | '));
check(!/flag/.test(await itemText('Clean drive')), 'the clean drive shows no flags');

await page.click('.drive >> text=Bag drive');
await page.waitForSelector('.flag-card');
const flags = await page.$$eval('.flag-card .flag-title', (f) => f.map((x) => x.textContent));
check(JSON.stringify(flags) === JSON.stringify(['Pocket/bag placement', 'Short drive']), 'the Drive tab lists the flags: ' + flags.join(', '));
check(/Pocket\/bag/.test(await page.textContent('#summary')), 'the Drive tab shows the phone placement');
await page.screenshot({ path: join(out, 'quality.png') });

// Exclude it.
await page.click('text=Exclude this drive…');
const reasons = await page.$$eval('#review-reason option', (o) => o.map((x) => x.value));
check(reasons[0] === 'Pocket/bag placement' && reasons.includes('Other'), 'reasons offer the raised flags first: ' + reasons.slice(0, 3).join(', ') + '…');
await page.click('text=Exclude drive');
check(/Enter your name/.test(await page.textContent('.review-form')), 'a name is required');
await page.fill('#review-name', 'Test Lead');
await page.fill('#review-comment', 'Phone was in a backpack');
await page.click('text=Exclude drive');
await page.waitForSelector('.excluded-banner');
const note = JSON.parse(await noteText() || 'null');
check(note && note.excluded === true && note.reason === 'Pocket/bag placement' && note.by === 'Test Lead' && note.drive === '20261204-100000' && note.history.length === 1,
  'the review note is saved beside the drive file');
check(/Excluded/.test(await itemText('Bag drive')), 'the open drive shows Excluded in the list');
await page.screenshot({ path: join(out, 'excluded.png') });

// A fresh visit, as another person: the exclusion is read back, and the drive is hidden by default.
const other = await context.newPage();
await other.goto(url);
await other.evaluate(async () => {
  const lib = await (await navigator.storage.getDirectory()).getDirectoryHandle('Drive Library');
  await window.DriveViewer.openFolder(lib);
});
await other.waitForSelector('.drive');
check((await other.$$('.drive')).length === 1 && /\(1\)/.test(await other.textContent('#hidden-count')), 'excluded drives are hidden by default, with a count');
await other.uncheck('#hide-excluded');
check(/Excluded/.test(await other.$$eval('.drive', (i) => i.map((x) => x.innerText).join(' | '))), 'another visit sees the drive as excluded');
check(await other.evaluate(() => document.querySelectorAll('.badge.checking').length) === 0, 'quality results are remembered: nothing is checked again');

// Include it again from the other visit.
await other.click('.drive >> text=Bag drive');
await other.waitForSelector('.excluded-banner');
await other.click('text=Include this drive again…');
await other.fill('#review-comment', 'Checked: placement was wrong in the app');
await other.click('text=Include again');
await other.waitForSelector('.excluded-banner', { state: 'detached' });
const note2 = JSON.parse(await noteText() || 'null');
check(note2 && note2.excluded === false && note2.history.length === 2 && note2.history[0].excluded === true, 'including again keeps the history');
await other.check('#hide-excluded');

// Files opened one by one can't be saved to: the button explains why.
const third = await context.newPage();
await third.goto(url);
await third.setInputFiles('#file-input', join(out, 'SignalProbe-Bag-drive-20261204-100000.zip'));
await third.waitForSelector('.review button');
check(await third.isDisabled('.review button') && /Open Drive Library folder/.test(await third.textContent('.review')), 'a drive opened as a single file cannot be excluded, and says why');

check(errors.length === 0, 'no page errors' + (errors.length ? ': ' + errors.join('; ') : ''));
await browser.close();
server.close();
if (failures.length) { console.log(`\n${failures.length} check(s) failed`); process.exit(1); }
console.log('\nAll checks passed. Screenshots in viewer/test/out/.');
