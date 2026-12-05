// Change map (V4). Opens dist/DriveViewer.html with a made-up Drive Library: two November drives
// and two December drives along the same road, where December is better at the start, the same in
// the middle, gained service at one spot and lost it at another, and one December drive goes further
// east. Checks each kind of change, the Before/After choices, clicking a hex, and the export.
//   node viewer/build.mjs && node viewer/test/change.mjs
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

// The same H3 the viewer and the phone use, to give each made-up second its hexes.
const h3 = {};
new Function('exports', 'module', 'define', readFileSync(join(here, '..', 'vendor', 'h3-js', 'h3-js.umd.js'), 'utf8'))(h3, {}, undefined);

const LAT = 44.94;
const lonAt = (s) => +(-123.03 + s * 0.00026).toFixed(6);   // about 20 m a second
const roadHex = (s) => h3.latLngToCell(LAT, lonAt(s), 10);

// A one-SIM T-Mobile drive heading east; dbmAt(second) gives the signal, or null for no service.
function makeDrive({ name, seconds, placement, start, dbmAt }) {
  const t0 = Date.parse(start);
  const lines = [];
  for (let s = 0; s < seconds; s++) {
    const dbm = dbmAt(s), dead = dbm == null, old = false;
    lines.push(JSON.stringify({
      time: new Date(t0 + s * 1000).toISOString(),
      location: { lat: LAT, lon: lonAt(s), accuracyM: 4, ageMs: 300, speedMps: 20 },
      hex: { road: roadHex(s), town: h3.latLngToCell(LAT, lonAt(s), 11) },
      subs: [{ slot: 0, carrier: 'T-Mobile',
        signal: { ageMs: old ? 60000 : 900, parts: [{ rat: 'LTE', rsrp: old ? -130 : dbm, rsrq: -10 }] },
        service: dead
          ? { state: 1, operator: '', operatorNumeric: '', roaming: false, registrations: [] }
          : { state: 0, operator: 'T-Mobile', operatorNumeric: '310260', roaming: false,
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
// November: -110 / -108 dBm, no service from 200 s to 240 s.
const nov = (base) => (s) => (s >= 200 && s < 240 ? null : base);
// December: -95 before 100 s (better), the November value from 100 s to 200 s (same), -100 from
// 200 s to 240 s (gained service), no service from 240 s (lost).
const dec = (base) => (s) => (s < 100 ? -95 : s < 200 ? base : s < 240 ? -100 : null);
const files = {
  'SignalProbe-Nov-1-20261110-090000.zip': makeDrive({ name: 'Nov 1', seconds: 300, placement: 'Dash mount', start: '2026-11-10T17:00:00Z', dbmAt: nov(-110) }),
  'SignalProbe-Nov-2-20261112-090000.zip': makeDrive({ name: 'Nov 2', seconds: 300, placement: 'Seat/console', start: '2026-11-12T17:00:00Z', dbmAt: nov(-108) }),
  'SignalProbe-Dec-1-20261204-090000.zip': makeDrive({ name: 'Dec 1', seconds: 300, placement: 'Dash mount', start: '2026-12-04T17:00:00Z', dbmAt: dec(-110) }),
  'SignalProbe-Dec-2-20261206-090000.zip': makeDrive({ name: 'Dec 2', seconds: 360, placement: 'Seat/console', start: '2026-12-06T17:00:00Z', dbmAt: (s) => (s >= 300 ? -90 : dec(-108)(s)) }),
};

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
await page.waitForFunction(() => /Built from 4 drives/.test(document.querySelector('#hex-status')?.textContent || '') && !/still reading/.test(document.querySelector('#hex-status').textContent), null, { timeout: 60000 });
const settle = () => page.waitForTimeout(400).then(() => page.waitForFunction(() => !document.querySelector('#busy') || document.querySelector('#busy').hidden));
await page.check('input[name=hex-view][value=change]'); await settle();
await page.waitForFunction(() => /Change map/.test(document.querySelector('#hexpanel h2').textContent));

const st = await page.evaluate(() => ({ before: window.DriveViewer.hex.before, after: window.DriveViewer.hex.after }));
check(JSON.stringify(st) === JSON.stringify({ before: ['2026-11'], after: ['2026-12'] }), 'Before and After default to earlier months vs. the latest month');
check(await page.isChecked('#hex-before input[value="2026-11"]') && await page.isChecked('#hex-after input[value="2026-12"]'), 'the period boxes show it');

const at = (s) => page.evaluate((h) => window.DriveViewer.hex.byId.get(h) || null, roadHex(s));
const kind = async (s) => (await at(s) || {}).k;
const better = await at(40);
check(better && better.k === 'better' && !better.lc && better.dl >= 6, `December is Better at the start (${better && better.dl} dB)`);
check(await kind(150) === 'same', 'the middle is About the same');
check(await kind(222) === 'gained', 'the spot that had no service in November Gained service');
check(await kind(275) === 'lost', 'the spot with no service in December Lost service');
check(await kind(340) === 'after', 'past the November drives, hexes are Driven only after');
check(/Gained service/.test(await page.textContent('#hex-legend')), 'the legend shows the change colors');
await page.screenshot({ path: join(out, 'change.png') });

// Clicking a hex shows both periods.
const pt = await page.evaluate(({ lat, lon }) => { const m = window.DriveViewer.map; m.setView([lat, lon], 16, { animate: false }); const p = m.latLngToContainerPoint([lat, lon]); const r = m.getContainer().getBoundingClientRect(); return { x: r.left + p.x, y: r.top + p.y }; }, { lat: LAT, lon: lonAt(275) });
await page.waitForTimeout(300);
await page.mouse.click(pt.x, pt.y);
await page.waitForFunction(() => /Selected hex/.test(document.querySelector('#hex-detail').textContent));
const detail = await page.textContent('#hex-detail');
check(/Lost service/.test(detail) && /Before/.test(detail) && /After/.test(detail) && /No service/.test(detail), 'clicking a hex shows Before and After');

// Worst 10% re-compares.
await page.check('input[name=hex-stat][value=worst]'); await settle();
check(/worst 10%/.test(await page.textContent('#hex-legend')) && await kind(275) === 'lost', 'comparing worst 10% works');
await page.check('input[name=hex-stat][value=median]'); await settle();

// A month can only be in one period.
await page.check('#hex-after input[value="2026-11"]'); await settle();
check(!(await page.isChecked('#hex-before input[value="2026-11"]')) && /0 hexes driven in both/.test(await page.textContent('#hex-status')), 'ticking a month in After takes it out of Before');
await page.click('text=Latest month vs. all earlier'); await settle();
check(await kind(40) === 'better', '"Latest month vs. all earlier" puts the periods back');

// Export.
const [dl] = await Promise.all([page.waitForEvent('download'), page.click('text=This change map (GeoJSON + CSV)')]);
const zipPath = join(out, 'change-map.zip');
await dl.saveAs(zipPath);
const z = JSON.parse(execFileSync('python3', ['-I', '-c', `
import zipfile, json, sys, csv, io
z = zipfile.ZipFile(sys.argv[1])
names = z.namelist()
rows = list(csv.DictReader(io.StringIO(z.read([n for n in names if n.endswith('.csv')][0]).decode())))
gj = json.loads(z.read([n for n in names if n.endswith('.geojson')][0]))
print(json.dumps({'names': names, 'cols': list(rows[0].keys()), 'changes': sorted(set(r['change'] for r in rows)), 'features': len(gj['features']), 'rows': len(rows)}))`, zipPath]).toString());
check(z.names.length === 3 && z.names.includes('README.txt') && /^ChangeMap-T-Mobile-Cell-RoadHex-2026-11-to-2026-12\.csv$/.test(z.names.find((n) => n.endsWith('.csv'))), 'the export holds the change map as GeoJSON and CSV, plus a README: ' + z.names.join(', '));
check(['hexId', 'change', 'changeValue', 'beforeValue', 'afterValue', 'beforeNoServicePct', 'afterNoServicePct', 'lowConfidence', 'centerLat'].every((c) => z.cols.includes(c)), 'the CSV has the expected columns');
check(['About the same', 'Better', 'Driven only after', 'Gained service', 'Lost service'].every((c) => z.changes.includes(c)) && z.features === z.rows, 'every kind of change is in the export: ' + z.changes.join(', '));

// Back to coverage.
await page.check('input[name=hex-view][value=coverage]'); await settle();
check(/Hex map/.test(await page.textContent('#hexpanel h2')) && (await at(40)).mt != null, 'switching back to Coverage shows the hex map');

check(errors.length === 0, 'no page errors' + (errors.length ? ': ' + errors.join('; ') : ''));
await browser.close();
server.close();
if (failures.length) { console.log(`\n${failures.length} check(s) failed`); process.exit(1); }
console.log('\nAll checks passed. Screenshots in viewer/test/out/.');
