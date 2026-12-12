// Opens dist/DriveViewer.html in a real browser with a made-up two-SIM drive and checks what a
// staff member relies on: the drive opens, its layers and dead zone show, a moment's details
// appear, and all three exports download as valid files. Screenshots go to test/out/.
//   node viewer/build.mjs && node viewer/test/smoke.mjs
// Uses the Playwright that is installed on the machine (require('playwright')).
import { createRequire } from 'node:module';
import { mkdirSync, writeFileSync, readFileSync } from 'node:fs';
import { dirname, join } from 'node:path';
import { fileURLToPath } from 'node:url';
import { zip } from './zip.mjs';

const require = createRequire(import.meta.url);
const { chromium } = require('playwright');
const here = dirname(fileURLToPath(import.meta.url));
const out = join(here, 'out');
mkdirSync(out, { recursive: true });

// ---- A made-up drive: 10 minutes heading east. T-Mobile on SIM 1, FirstNet on SIM 2.
// Minutes 3-5: SIM 1 loses service, then rides satellite for a minute; SIM 2 stays weak.
function makeDrive() {
  const start = Date.parse('2026-12-04T18:00:00Z');
  const reg = (tech) => [{ domain: 2, transport: 1, accessTech: tech, registered: true }];
  const lines = [];
  for (let s = 0; s < 600; s++) {
    const t = new Date(start + s * 1000).toISOString();
    const lat = 44.94 + s * 0.00002, lon = -123.03 + s * 0.00025;
    const min = s / 60;
    const sim1 = min < 3 || min >= 6
      ? { slot: 0, carrier: 'T-Mobile', signal: { ageMs: 900, parts: [{ rat: 'LTE', rsrp: min < 3 ? -85 - (s % 20) : -100, rsrq: -10, rssnr: 8 }] },
          service: { state: 0, operator: 'T-Mobile', operatorNumeric: '310260', roaming: false, registrations: reg(13) }, display: { networkType: 13, override: 0 } }
      : min < 5
        ? { slot: 0, carrier: 'T-Mobile', service: { state: 1, operator: '', operatorNumeric: '' } }
        : { slot: 0, carrier: 'T-Mobile', signal: { ageMs: 1500, parts: [{ rat: 'LTE', rsrp: -121, rsrq: -12 }] },
            service: { state: 0, operator: 'T-Mobile SpaceX', operatorNumeric: '310830', roaming: true, nonTerrestrial: true, registrations: reg(13) },
            display: { networkType: 13, override: 0 },
            satellite: { checks: { androidFlag: true, registrationFlag: true, carrierSatelliteActive: true, carrierSatelliteSignalLevel: 2, networkName: 'T-Mobile SpaceX' } } };
    const sim2 = { slot: 1, carrier: 'FirstNet', signal: { ageMs: 700, parts: [{ rat: 'NR', ssRsrp: min >= 3 && min < 6 ? -112 : -97, ssSinr: 5 }] },
      service: { state: 0, operator: 'AT&T', operatorNumeric: '313100', roaming: false, registrations: reg(20) }, display: { networkType: 20, override: 0 } };
    const tick = { time: t, location: { lat: +lat.toFixed(6), lon: +lon.toFixed(6), accuracyM: 4, ageMs: 300, speedMps: 20 },
      hex: { road: '8a28f0000000fff', town: '8b28f0000000fff' }, subs: [sim1, sim2] };
    if (s % 30 === 0) tick.dataCheck = { ok: !(min >= 3 && min < 6), ms: min >= 3 && min < 6 ? 5000 : 150 };
    lines.push(JSON.stringify(tick));
  }
  return {
    'ticks.jsonl': lines.join('\n') + '\n',
    'device.json': JSON.stringify({ manufacturer: 'Test', model: 'Phone', android: '17',
      sims: [{ slot: 0, carrier: 'T-Mobile', mcc: '310', mnc: '260' }, { slot: 1, carrier: 'FirstNet', mcc: '313', mnc: '100' }] }),
    'meta.json': JSON.stringify({ name: 'Smoke test drive', durationSec: 600 }),
    'speedtests.jsonl': speedTests(start),
  };
}

// Speed tests as the app writes them (0.12): a passing one at 1 min, a no-service one in the dead
// zone, a Video Uplink Spot Test at 7 min, and one cancelled by Stop.
function speedTests(start) {
  const sim = { slot: 0, carrier: 'T-Mobile', service: { state: 0, operator: 'T-Mobile' } };
  const at = (s) => ({ lat: +(44.94 + s * 0.00002).toFixed(6), lon: +(-123.03 + s * 0.00025).toFixed(6), accuracyM: 4 });
  const test = (s, extra) => JSON.stringify({ kind: 'automatic', profile: null, time: new Date(start + s * 1000).toISOString(), inFccHours: true,
    start: at(s), end: at(s + 25), dataSim: sim, network: 'LTE', method: 'Full test', server: 'https://speed.example.org', durationMs: 25000, ...extra });
  return [
    test(60, { connected: true, latencyIdleMs: 41, downMbps: 23.4, upMbps: 5.1, latencyLoadedMs: 80, jitterLoadedMs: 6, heldUpMbps: 3.2, videoLatencyMs: 85 }),
    test(200, { connected: false, failure: 'no service', durationMs: 4 }),
    test(420, { kind: 'spot', profile: 'Video Uplink', connected: true, downMbps: 60, upMbps: 14, heldUpMbps: 9.6, videoLatencyMs: 70, durationMs: 55000 }),
    test(540, { connected: true, downMbps: 2, upMbps: 0.5, cancelled: true }),
  ].join('\n') + '\n';
}

const failures = [];
const check = (ok, what) => { console.log(`${ok ? 'ok  ' : 'FAIL'} ${what}`); if (!ok) failures.push(what); };

const zipPath = join(out, 'SignalProbe-Smoke-test-drive-20261204-100000.zip');
writeFileSync(zipPath, zip(makeDrive()));

const proxy = process.env.HTTPS_PROXY || process.env.https_proxy;
const browser = await chromium.launch(proxy ? { proxy: { server: proxy } } : {});
const page = await browser.newPage({ viewport: { width: 1500, height: 950 }, timezoneId: 'America/Los_Angeles', deviceScaleFactor: 1 });
const errors = [];
page.on('pageerror', (e) => errors.push(e.message));
page.on('console', (m) => { if (m.type() === 'error' && !/ERR_|net::/.test(m.text())) errors.push(m.text()); });
await page.goto('file://' + join(here, '..', 'dist', 'DriveViewer.html'));
check(await page.isVisible('#welcome'), 'welcome screen shows');

// Onboarding tour: opens on the first visit, four steps with a quote each, remembers "Don't show this again".
check(await page.isVisible('#tour .tour'), 'onboarding tour opens on the first visit');
await page.screenshot({ path: join(out, 'tour.png') });
check(/Designed by humans built by robots/.test(await page.textContent('#tour')), 'tour carries the credit line');
const quotes = [];
for (let n = 1; n <= 4; n++) {
  check((await page.textContent('#tour-step-no')) === String(n), `tour shows step ${n} of 4`);
  quotes.push((await page.textContent(`.tour-step[data-step="${n}"] blockquote`)).trim());
  check(await page.isVisible('.tour-back') === (n > 1), `Back ${n > 1 ? 'shows' : 'hidden'} on step ${n}`);
  if (n < 4) await page.click('.tour-next');
}
check(/Meten is Weten/.test(quotes[0]) && /map is not the territory/.test(quotes[1]) && /All models are wrong/.test(quotes[2]) && /Trust, but verify/.test(quotes[3]), 'one quote per card: ' + quotes.join(' / '));
check((await page.textContent('.tour-next')).trim() === 'Get started', 'last step says Get started');
await page.click('.tour-back');
check((await page.textContent('#tour-step-no')) === '3', 'Back goes to the step before');
await page.click('.tour-next'); await page.click('.tour-next');
check(await page.isHidden('#tour'), 'Get started closes the tour');
await page.reload();
check(await page.isHidden('#tour'), 'tour stays closed after a reload once seen');
await page.click('#settings-button'); await page.click('#show-tour');
check(await page.isVisible('#tour .tour') && (await page.textContent('#tour-step-no')) === '1' && await page.isHidden('#settings'), 'Settings › Show the tour reopens it at step 1');
await page.uncheck('#tour-dont-show'); await page.keyboard.press('Escape');
check(await page.isHidden('#tour'), 'Escape closes the tour');
await page.reload();
check(await page.isVisible('#tour .tour'), 'unticking "Don\'t show this again" brings it back next visit');
await page.click('.tour-skip');
await page.reload();
check(await page.isHidden('#tour'), 'Skip the tour (box ticked) keeps it closed');

await page.setInputFiles('#file-input', zipPath);
await page.waitForSelector('#workspace:not([hidden])', { timeout: 30000 });
check((await page.textContent('.drive-name')) === 'Smoke test drive', 'drive listed by its name');

const layers = await page.$$eval('.leaflet-control-layers-overlays label', (l) => l.map((x) => x.innerText.trim().replace(/\s+\d+$/, '')));
await page.waitForSelector('.leaflet-tile-loaded', { timeout: 20000 }).catch(() => {});
const tiles = await page.$$eval('.leaflet-tile-loaded', (t) => t.map((x) => x.src));
check(tiles.length > 0 && tiles.every((u) => u.startsWith('https://basemap.nationalmap.gov/')), `USGS map tiles load (${tiles.length})`);
check(JSON.stringify(layers) === JSON.stringify(['Route',
  'Coverage line: SIM 1 T-Mobile · Cell', 'Coverage line: SIM 2 FirstNet · Cell', 'Coverage line: SIM 1 T-Mobile · Satellite',
  'Dots: SIM 1 T-Mobile · Cell', 'Dots: SIM 2 FirstNet · Cell', 'Dots: SIM 1 T-Mobile · Satellite',
  'SIM 1 T-Mobile · Speed: Standard', 'SIM 1 T-Mobile · Speed: Video Uplink']), 'a coverage line and dots per SIM and link type, then the speed test layers: ' + layers.join(', '));
// The Coverage Line is drawn and shown; signal dots start hidden.
const overlayOn = (name) => page.$eval(`.leaflet-control-layers-overlays label:has-text("${name}") input`, (i) => i.checked);
const lines = await page.$$eval('path.coverage-line', (p) => p.map((x) => x.getAttribute('stroke')));
check(lines.length > 0 && lines.includes('#000000') && await overlayOn('Coverage line: SIM 1 T-Mobile · Cell') && !(await overlayOn('Dots: SIM 1 T-Mobile · Cell')),
  `coverage line shown, dots hidden (${lines.length} stretches: ${[...new Set(lines)].join(' ')})`);
const black = await page.$('path.coverage-line[stroke="#000000"]');
const box = await black.boundingBox();
await black.click({ position: { x: box.width / 2, y: box.height / 2 }, force: true }).catch(() => {});
const popup = await page.waitForSelector('.leaflet-popup-content', { timeout: 3000 }).then((e) => e.innerText()).catch(() => '');
check(/^[A-Z][^·]* · [0-9.]+ k?m\n/.test(popup) && /Captured [A-Z][a-z]{2} \d+, \d{4}, .* P[SD]T/.test(popup) && / UTC$/.test(popup.trim()), 'a tapped stretch says its coverage, length and when it was captured: ' + popup.replace(/\n/g, ' | '));
await page.$eval('.leaflet-popup-close-button', (b) => b.click()).catch(() => {});
for (const name of ['Dots: SIM 1 T-Mobile · Cell', 'Dots: SIM 2 FirstNet · Cell', 'Dots: SIM 1 T-Mobile · Satellite'])
  await page.click(`.leaflet-control-layers-overlays label:has-text("${name}") input`);
await page.waitForTimeout(300);
const counts = await page.$$eval('.leaflet-control-layers-overlays .count', (c) => c.map((x) => Number(x.textContent)));
// Map points are painted on one canvas: find a painted spot, then click it.
const spot = await page.evaluate(() => {
  const c = document.querySelector('#map canvas'), r = c.getBoundingClientRect();
  const d = c.getContext('2d').getImageData(0, 0, c.width, c.height).data;
  let painted = 0, at = null;
  for (let y = 0; y < c.height; y += 2) for (let x = 0; x < c.width; x += 2) {
    if (d[(y * c.width + x) * 4 + 3] > 200) { painted++; if (!at && y > c.height * 0.4) at = { x: r.left + x * r.width / c.width, y: r.top + y * r.height / c.height }; }
  }
  return { painted, at };
});
check(counts.reduce((a, b) => a + b, 0) > 50 && spot.painted > 500, `map points drawn (${counts.join(' + ')} points)`);

const problems = await page.$$eval('.problem', (b) => b.map((x) => x.innerText.replace(/\n/g, ' | ')));
check(problems.length === 1 && /SIM 1 T-Mobile/.test(problems[0]) && /3 min/.test(problems[0]) && /satellite/.test(problems[0]), 'dead zone found: ' + problems.join('; '));
await page.screenshot({ path: join(out, 'drive.png') });

await page.mouse.click(spot.at.x, spot.at.y);
await page.waitForSelector('#second:not([hidden]) .card', { timeout: 5000 }).catch(() => {});
check(/second \d+ of 600/.test(await page.textContent('#second')), 'clicking a map point opens that moment');
await page.click('.tab[data-tab=drive]');
await page.click('.problem');
await page.waitForSelector('#second:not([hidden]) .card');
const cards = await page.$$eval('#second .card-title', (c) => c.map((x) => x.textContent));
check(cards.includes('SIM 1 T-Mobile · Cell') && cards.includes('SIM 2 FirstNet · Cell'), 'details for the moment: ' + cards.join(', '));
check(/No Service/.test(await page.textContent('#second')), 'the dead zone moment says No Service');
await page.keyboard.press('Shift+ArrowRight'); await page.keyboard.press('Shift+ArrowRight');
check(/second 201 of 600/.test(await page.textContent('#second')), 'arrow keys step through seconds (dead zone starts at second 181, +20)');
await page.screenshot({ path: join(out, 'moment.png') });

// Speed tests: listed on the Drive tab with their verdicts; choosing one shows its card.
await page.click('.tab[data-tab=drive]');
const speedRows = await page.$$eval('.speed-test', (b) => b.map((x) => x.innerText.replace(/\n/g, ' | ')));
check(speedRows.length === 4 && /Pass: 23\.4 down \/ 5\.1 up Mbps/.test(speedRows[0]) && /No connection \(no service\)/.test(speedRows[1])
  && /Spot Test, Video Uplink/.test(speedRows[2]) && /Pass: holds 9\.6 Mbps up/.test(speedRows[2]) && /cancelled/.test(speedRows[3]), 'speed tests listed: ' + speedRows.join('; '));
const speedSummary = await page.textContent('#summary');
check(/Standard\s*1 Pass, 1 No connection/.test(speedSummary) && /Video Uplink\s*1 Pass, 1 Fail, 1 No connection/.test(speedSummary), 'speed test counts per profile');
await page.click('.speed-test >> nth=2');
await page.waitForSelector('#second .speed-card');
const card = await page.textContent('#second .speed-card');
check(/Spot Test \(Video Uplink\)/.test(card) && /Video Uplink: Pass/.test(card) && /9\.6 Mbps over 30 s/.test(card) && !/Standard:/.test(card), 'a speed test\'s card shows its result: ' + card.slice(0, 160));
await page.keyboard.press('Shift+ArrowRight');
check(await page.isVisible('#second .speed-card'), 'the card stays while stepping through seconds the test ran');
await page.screenshot({ path: join(out, 'speed.png') });

await page.click('.tab[data-tab=drive]');
for (const [i, name, minEntries] of [[0, 'GeoJSON', 4], [1, 'KMZ', 4], [2, 'TAK', 6]]) {
  const [dl] = await Promise.all([page.waitForEvent('download'), page.click(`.exports button >> nth=${i}`)]);
  const p = join(out, dl.suggestedFilename());
  await dl.saveAs(p);
  const bytes = readFileSync(p);
  const entries = bytes.toString('latin1').split('PK\x01\x02').length - 1;
  check(bytes.readUInt32LE(0) === 0x04034b50 && entries >= minEntries, `${name} export downloads (${dl.suggestedFilename()}, ${entries} files inside)`);
}
// Layout and settings: closing both side panels widens the map, the timeline bar resizes it, and
// the color theme is kept for the next visit.
const mapWidth = async () => (await page.locator('#map').boundingBox()).width;
const before = await mapWidth();
await page.click('#toggle-drives'); await page.click('#toggle-details'); await page.waitForTimeout(300);
check(await mapWidth() > before + 500, `closing the side panels widens the map (${Math.round(before)} to ${Math.round(await mapWidth())} px)`);
const tlBox = async () => page.locator('.timeline-wrap').boundingBox();
const tl0 = await tlBox(), bar = await page.locator('#splitter').boundingBox();
await page.mouse.move(bar.x + bar.width / 2, bar.y + 4); await page.mouse.down();
await page.mouse.move(bar.x + bar.width / 2, bar.y + 150, { steps: 6 }); await page.mouse.up(); await page.waitForTimeout(300);
const tl1 = await tlBox();
check(tl1.height < tl0.height - 100, `dragging the bar shrinks the timeline (${Math.round(tl0.height)} to ${Math.round(tl1.height)} px)`);
await page.dblclick('#splitter'); await page.waitForTimeout(200);
check(!(await page.isVisible('.timeline-wrap')), 'double-clicking the bar hides the timeline');
await page.click('#settings-button'); await page.check('input[name=theme][value=dark]');
check(await page.evaluate(() => document.documentElement.dataset.theme) === 'dark', 'dark theme applies');
await page.reload();
check(await page.evaluate(() => document.documentElement.dataset.theme + ' ' + document.body.className) === 'dark no-drives no-details',
  'theme and layout are remembered after reopening the page');
await page.click('#settings-button'); await page.click('#reset-layout'); await page.check('input[name=theme][value=system]');

// An auto-save made while the phone was still recording (app 0.11.0) is listed with a badge.
const partial = makeDrive();
partial['meta.json'] = JSON.stringify({ name: 'Partial drive', durationSec: null, recording: { inProgress: true, savedAt: '2026-12-05T22:15:00.000Z' } });
const partialPath = join(out, 'SignalProbe-Partial-drive-20261205-140000.zip');
writeFileSync(partialPath, zip(partial));
await page.setInputFiles('#file-input', partialPath);
await page.waitForFunction(() => [...document.querySelectorAll('.drive-name')].some((n) => n.textContent === 'Partial drive'), null, { timeout: 30000 });
const partialRow = await page.$$eval('.drive', (rows) => rows.map((r) => r.innerText).find((t) => t.includes('Partial drive')) || '');
check(/Saved mid-drive Dec 5, 2:15/.test(partialRow), 'a mid-drive auto-save is marked: ' + partialRow.replace(/\n/g, ' | '));
const wholeRow = await page.$$eval('.drive', (rows) => rows.map((r) => r.innerText).find((t) => t.includes('Smoke test drive')) || '');
check(!/Saved mid-drive/.test(wholeRow), 'a finished drive has no such mark');

// A ZIP that holds drive ZIPs (a set of drives shared as one download) opens as those drives.
const one = makeDrive(), two = makeDrive();
one['meta.json'] = JSON.stringify({ name: 'Bundled drive one', durationSec: 600 });
two['meta.json'] = JSON.stringify({ name: 'Bundled drive two', durationSec: 600 });
const bundlePath = join(out, 'Shared-drives.zip');
writeFileSync(bundlePath, zip({ 'README.txt': 'two drives', 'drives/SignalProbe-Bundled-one-20261201-090000.zip': zip(one), 'drives/SignalProbe-Bundled-two-20261202-090000.zip': zip(two) }));
await page.setInputFiles('#file-input', bundlePath);
await page.waitForFunction(() => [...document.querySelectorAll('.drive-name')].filter((n) => /Bundled drive/.test(n.textContent)).length === 2, null, { timeout: 30000 }).catch(() => {});
const bundled = await page.$$eval('.drive-name', (n) => n.map((x) => x.textContent).filter((t) => /Bundled drive/.test(t)));
check(bundled.length === 2, 'a ZIP of drive ZIPs opens as its drives: ' + bundled.join(', '));

check(errors.length === 0, 'no page errors' + (errors.length ? ': ' + errors.join('; ') : ''));
await browser.close();

if (failures.length) { console.log(`\n${failures.length} check(s) failed`); process.exit(1); }
console.log('\nAll checks passed. Screenshots in viewer/test/out/.');
