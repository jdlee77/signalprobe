// Hex map (V3). Opens dist/DriveViewer.html with a made-up Drive Library of four drives along the
// same road heading east, then checks the hex map: colors, Low Confidence, No Service, stale
// readings, the month and placement filters, clicking a hex, the exports, and that an excluded drive
// is left out.
//   node viewer/build.mjs && node viewer/test/hex.mjs
// The library lives in the browser's private file storage, which needs the page served over http.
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

// A one-SIM T-Mobile drive heading east. [noService] and [stale] are [from, to) second ranges.
function makeDrive({ name, seconds, placement, start, dbm, noService, stale }) {
  const t0 = Date.parse(start);
  const lines = [];
  for (let s = 0; s < seconds; s++) {
    const dead = noService && s >= noService[0] && s < noService[1];
    const old = stale && s >= stale[0] && s < stale[1];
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
const files = {
  // December, on the dash: -95 dBm, no service from 200 s to 240 s, stale -130 numbers from 100 s to 140 s.
  'SignalProbe-Dec-dash-20261204-090000.zip': makeDrive({ name: 'Dec dash', seconds: 300, placement: 'Dash mount', start: '2026-12-04T17:00:00Z', dbm: -95, noService: [200, 240], stale: [100, 140] }),
  // November, on the seat: -110 dBm, the same dead spot, and it stops sooner (the last hexes have one drive).
  'SignalProbe-Nov-seat-20261110-090000.zip': makeDrive({ name: 'Nov seat', seconds: 260, placement: 'Seat/console', start: '2026-11-10T17:00:00Z', dbm: -110, noService: [200, 240] }),
  // In a bag: -125 dBm. Left out unless Pocket/bag is chosen.
  // Named as raw drives are from app 0.21.0 (date first); the others keep the older name.
  '2026-12-05_090000_Bag.zip': makeDrive({ name: 'Bag', seconds: 300, placement: 'Pocket/bag', start: '2026-12-05T17:00:00Z', dbm: -125 }),
  // Excluded by a drive test lead: -60 dBm everywhere, which must never show.
  'SignalProbe-Excluded-20261206-090000.zip': makeDrive({ name: 'Excluded', seconds: 300, placement: 'Dash mount', start: '2026-12-06T17:00:00Z', dbm: -60 }),
  'SignalProbe-Excluded-20261206-090000.review.json': new TextEncoder().encode(JSON.stringify({
    kind: 'Signal Probe drive review', version: 1, drive: '20261206-090000', file: 'SignalProbe-Excluded-20261206-090000.zip',
    excluded: true, reason: 'Wrong vehicle or phone', comment: '', by: 'Test Lead', at: '2026-12-07T10:00:00Z', history: [] })),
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
await page.waitForFunction(() => /Built from 3 drives/.test(document.querySelector('#hex-status')?.textContent || '') && !/still reading/.test(document.querySelector('#hex-status').textContent), null, { timeout: 60000 });
const status = await page.textContent('#hex-status');
check(/1 excluded drive left out/.test(status), 'the status counts drives and the excluded one: ' + status);

const hexOf = (s) => page.evaluate((h) => window.DriveViewer.hex.byId.get(h) || null, roadHex(s));
const settle = () => page.waitForTimeout(400).then(() => page.waitForFunction(() => !document.querySelector('#busy') || document.querySelector('#busy').hidden));
const all = () => page.evaluate(() => window.DriveViewer.hex.summaries);

let sums = await all();
check(sums.length > 10 && (await page.$('#map canvas')) !== null, `hexes are drawn (${sums.length} Road Hexes)`);
check(sums.every((x) => x.m !== -60), 'the excluded drive is left out (its -60 dBm never shows)');
check(sums.every((x) => x.m === 'NS' || x.m >= -110), 'the Pocket/bag drive is left out by default');
const plain = await hexOf(40);
check(plain && plain.d === 2 && !plain.lc && plain.m <= -95 && plain.m >= -110, `a hex both handheld drives crossed: median ${plain && plain.mt}, ${plain && plain.d} drives, not Low Confidence`);
const tail = await hexOf(285);
check(tail && tail.d === 1 && tail.lc, 'a hex only one drive crossed is Low Confidence');
const dead = await hexOf(220);
check(dead && dead.m === 'NS' && dead.mc === '#000000' && dead.ns === 100, 'a hex with no service in both drives is black, 100% No service');
const staleOff = await hexOf(120);
check(staleOff && staleOff.st > 0 && staleOff.m === -110, `stale readings are left out of the median by default (median ${staleOff && staleOff.mt}, ${staleOff && staleOff.st}% stale)`);

await page.check('#hex-stale'); await settle();
const staleOn = await hexOf(120);
check(staleOn && staleOn.w !== staleOff.w || staleOn.m !== staleOff.m, `"Include stale readings" puts them back (median ${staleOn && staleOn.mt}, worst 10% ${staleOn && staleOn.wt})`);
await page.uncheck('#hex-stale'); await settle();

// Reading Spacing: the made-up drives move about 20 m a second, so 10 m (the standard) keeps every
// second, 50 m keeps about one in three, and Off keeps every second too.
check(await page.inputValue('#hex-spacing') === '10', 'Reading Spacing is 10 m by default');
const at10 = (await hexOf(40)).n;
await page.selectOption('#hex-spacing', '50'); await settle();
const at50 = (await hexOf(40)).n;
check(at50 < at10 && at50 >= Math.floor(at10 / 3) - 2, `50 m spacing counts fewer readings at 20 m a second (${at10} -> ${at50})`);
check(/at least 50 m apart/.test(await page.textContent('#hex-legend')), 'the Low Confidence rule names the spacing');
await page.selectOption('#hex-spacing', '0'); await settle();
check((await hexOf(40)).n === at10, 'Off counts every second, the same as 10 m when driving faster than 10 m a second');
await page.selectOption('#hex-spacing', '25'); await settle();

// Months: only November leaves the seat drive.
await page.uncheck('#hex-months input[value="2026-12"]'); await settle();
const nov = await hexOf(40);
check(nov && nov.d === 1 && nov.m === -110 && JSON.stringify(nov.mo) === '["2026-11"]', 'choosing November shows only the November drive');
await page.click('.seasons >> text=All'); await settle();
check((await hexOf(40)).d === 2, '"All" months brings December back');

// Placement: add Pocket/bag.
await page.check('#hex-placements input[value="Pocket/bag"]'); await settle();
check((await hexOf(40)).d === 3, 'adding Pocket/bag counts the bag drive');
await page.uncheck('#hex-placements input[value="Pocket/bag"]'); await settle();

// Worst 10% colors.
await page.check('input[name=hex-stat][value=worst]'); await settle();
check(/Worst 10%/.test(await page.textContent('#hex-legend')), 'the legend follows Median / Worst 10%');
await page.check('input[name=hex-stat][value=median]'); await settle();

// Low Confidence options: after a disaster one drive may be all there is.
check(/dashed outline/i.test(await page.textContent('#hexpanel')) && /Low Confidence: fewer than 5 readings \(at least \d+ m apart\) or 2 drives/.test(await page.textContent('#hex-legend')),
  'Low Confidence hexes are full color with a dashed outline by default');
await page.click('text=One drive is enough (after a disaster)'); await settle();
const solo = await hexOf(285);
check(solo && !solo.lc && solo.d === 1, 'with "One drive is enough", a hex one drive crossed is no longer Low Confidence');
check(await page.inputValue('#hex-min-drives') === '1' && await page.inputValue('#hex-min-readings') === '3', 'the threshold boxes follow the preset');
await page.selectOption('#hex-min-readings', '30'); await settle();
check((await hexOf(285)).lc, 'raising the readings threshold makes thin hexes Low Confidence again');
const shown = async () => page.evaluate(() => window.DriveViewer.hex.summaries.length);
await page.check('input[name=hex-low-style][value=hide]'); await settle();
check(/\(hidden\)/.test(await page.textContent('#hex-status')), 'Low Confidence hexes can be hidden: ' + await page.textContent('#hex-status'));
await page.reload();
await page.waitForFunction(() => window.DriveViewer);
const kept = await page.evaluate(() => JSON.parse(localStorage.getItem('driveTestViewer.prefs')));
check(kept.hexMinReadings === 30 && kept.hexMinDrives === 1 && kept.hexLowStyle === 'hide', 'the Low Confidence choices are remembered');
check(kept.hexSpacing === 25, 'the Reading Spacing choice is remembered');
await page.evaluate(async () => {
  const lib = await (await navigator.storage.getDirectory()).getDirectoryHandle('Drive Library');
  await window.DriveViewer.openFolder(lib);
});
await page.click('.mode[data-mode=hex]');
await page.waitForFunction(() => /Built from 3 drives/.test(document.querySelector('#hex-status')?.textContent || '') && !/still reading/.test(document.querySelector('#hex-status').textContent), null, { timeout: 60000 });
await page.click('text=Standard (5 readings, 2 drives)'); await settle();
await page.selectOption('#hex-spacing', '10'); await settle();
await page.check('input[name=hex-low-style][value=outline]'); await settle();
check((await hexOf(285)).lc && (await shown()) > 0, 'Standard puts the default back');

// Zoomed out, hexes stay big enough to see their color (they used to shrink to a dark line).
const colorAt = (lat, lon, zoom) => page.evaluate(async ({ lat, lon, zoom }) => {
  const m = window.DriveViewer.map; m.setView([lat, lon], zoom, { animate: false });
  await new Promise((r) => setTimeout(r, 300));
  const c = document.querySelector('.leaflet-overlay-pane canvas'), r = c.getBoundingClientRect();
  const p = m.latLngToContainerPoint([lat, lon]), box = m.getContainer().getBoundingClientRect();
  const x = Math.round((box.left + p.x - r.left) * c.width / r.width), y = Math.round((box.top + p.y - r.top) * c.height / r.height);
  return [...c.getContext('2d').getImageData(x, y, 1, 1).data];
}, { lat, lon, zoom });
const far = await colorAt(LAT, lonAt(40), 9);
check(far[3] > 200 && far[0] > 200 && far[1] > 100 && far[2] < 80, 'zoomed out (zoom 9), a Weak hex still shows orange: rgba ' + far.join(','));

// Clicking a hex on the map shows its numbers.
const pt = await page.evaluate(({ lat, lon }) => { const m = window.DriveViewer.map; m.setView([lat, lon], 16, { animate: false }); const p = m.latLngToContainerPoint([lat, lon]); const r = m.getContainer().getBoundingClientRect(); return { x: r.left + p.x, y: r.top + p.y }; }, { lat: LAT, lon: lonAt(220) });
await page.waitForTimeout(300);
await page.mouse.click(pt.x, pt.y);
await page.waitForFunction(() => /Selected hex/.test(document.querySelector('#hex-detail').textContent));
const detail = await page.textContent('#hex-detail');
check(/No service/.test(detail) && /100% of the time/.test(detail) && detail.includes(roadHex(220)), 'clicking a hex shows its numbers and ID');
await page.screenshot({ path: join(out, 'hex.png') });

// Exports.
const [zipDl] = await Promise.all([page.waitForEvent('download'), page.click('text=Hex Summaries, all drives')]);
const zipPath = join(out, 'hex-summaries.zip');
await zipDl.saveAs(zipPath);
const listing = JSON.parse(execFileSync('python3', ['-I', '-c', `
import zipfile, json, sys, csv, io
z = zipfile.ZipFile(sys.argv[1])
rows = list(csv.DictReader(io.StringIO(z.read('HexSummary-RoadHex.csv').decode())))
gj = json.loads(z.read('HexSummary-TownHex.geojson'))
print(json.dumps({'names': z.namelist(), 'cols': list(rows[0].keys()), 'rows': rows, 'townFeatures': len(gj['features'])}))`, zipPath]).toString());
check(JSON.stringify(listing.names.sort()) === JSON.stringify(['HexSummary-RoadHex.csv', 'HexSummary-RoadHex.geojson', 'HexSummary-TownHex.csv', 'HexSummary-TownHex.geojson', 'README.txt']),
  'the export holds Road and Town Hex files as GeoJSON and CSV, plus a README');
check(['hexId', 'simCarrier', 'month', 'phonePlacement', 'median', 'noServicePct', 'stalePct', 'centerLat', 'centerLon'].every((c) => listing.cols.includes(c)), 'the CSV has the expected columns');
check(listing.rows.some((r) => r.phonePlacement === 'Pocket/bag') && listing.rows.some((r) => r.month === '2026-11'), 'the export holds every month and placement, one row each');
check(listing.rows.every((r) => r.medianValue !== '-60'), 'the export leaves out the excluded drive');
check(listing.townFeatures > 0, 'the Town Hex GeoJSON has hexagons');
writeFileSync(join(out, 'hex-export-sample.csv'), listing.cols.join(',') + '\n');

const [mapDl] = await Promise.all([page.waitForEvent('download'), page.click('text=This map (GeoJSON)')]);
const mapJson = JSON.parse(readFileSync(await mapDl.path(), 'utf8'));
sums = await all();
check(mapJson.features.length === sums.length && mapJson.features[0].geometry.type === 'Polygon', `"This map" saves the hexes on screen (${mapJson.features.length})`);

// Convert all drives for TAK: one TAK package per drive with the coverage line, the excluded one left out.
const [takDl] = await Promise.all([page.waitForEvent('download', { timeout: 120000 }), page.click('#convert-tak')]);
const takPath = join(out, 'tak-convert-all.zip');
await takDl.saveAs(takPath);
const conv = JSON.parse(execFileSync('python3', ['-I', '-c', `
import zipfile, json, sys, io
z = zipfile.ZipFile(sys.argv[1])
out = {}
for n in z.namelist():
    pkg = zipfile.ZipFile(io.BytesIO(z.read(n)))
    kmz = [m for m in pkg.namelist() if m.endswith('.kmz')]
    kml = ''.join(zipfile.ZipFile(io.BytesIO(pkg.read(m))).read('doc.kml').decode() for m in kmz)
    out[n] = {'manifest': 'MANIFEST/manifest.xml' in pkg.namelist(), 'lines': kml.count('<LineString>')}
print(json.dumps(out))`, takPath]).toString());
const names = Object.keys(conv);
check(names.length === 3 && !names.some((n) => /Excluded/.test(n)), `Convert all drives for TAK makes one package per drive, excluded left out (${names.join(', ')})`);
check(Object.values(conv).every((c) => c.manifest && c.lines > 0), 'each converted package is a TAK data package drawn as a coverage line');

// Back to one drive.
await page.click('.mode[data-mode=drive]');
await page.click('.drive >> text=Dec dash');
await page.waitForFunction(() => window.DriveViewer.state.open && document.querySelector('#timeline canvas, .timeline-wrap canvas'));
await page.waitForTimeout(300);
check(await page.isVisible('.timeline-wrap') && !(await page.isVisible('#hexpanel')), 'switching back to One drive shows the drive and its timeline');

check(errors.length === 0, 'no page errors' + (errors.length ? ': ' + errors.join('; ') : ''));
await browser.close();
server.close();
if (failures.length) { console.log(`\n${failures.length} check(s) failed`); process.exit(1); }
console.log('\nAll checks passed. Screenshots in viewer/test/out/.');
