// Makes a SAMPLE Drive Library: made-up drives along Oregon's Interstates (I-5, I-84, I-82, I-205,
// I-405, I-105) for three carriers (T-Mobile, Verizon, AT&T), to try the Drive Test Viewer's hex map.
// THE SIGNAL VALUES ARE INVENTED. They are not real coverage and must never go in the real Drive
// Library, ArcGIS Online, or any report.
//
//   node viewer/sample/make-sample.mjs [output folder]   (default: viewer/sample/out)
//
// Writes the drive ZIPs to the folder (36 files, about 29 hours of driving) and also one bundle,
// SAMPLE-Oregon-Interstates.zip, beside it: the viewer opens that bundle directly ("Open drive files").
//
// Roads: oregon-interstates.geojson beside this file (U.S. DOT BTS National Highway Planning Network,
// public domain, simplified). Each road piece is driven twice, once in September or October and once
// in November or early December, so most hexes have the 2 drives they need to not be Low Confidence.
// Each trip has two phones on the dash: phone A with T-Mobile (SIM 1) and Verizon (SIM 2), phone B
// with AT&T. The same seed always gives the same files.
//
// How the made-up signal works, so the map looks plausible: it is strongest near towns (by
// population) and along the interstates, and weaker in remote country (the Coast Range, the Cascade
// passes, the Blue Mountains, Hells Canyon and the southeast desert). Verizon holds up best in rural
// areas, AT&T is close behind, and T-Mobile is strong in towns and on the interstates but drops out
// more in the country, where its phones often fall back to T-Satellite. Variation comes from a fixed
// map of noise, so two drives over the same spot agree within a few dB.
import { mkdirSync, readFileSync, writeFileSync, rmSync } from 'node:fs';
import { dirname, join, resolve } from 'node:path';
import { fileURLToPath } from 'node:url';
import { deflateRawSync, crc32 } from 'node:zlib';

const here = dirname(fileURLToPath(import.meta.url));
const outDir = resolve(process.argv[2] || join(here, 'out'));
const h3 = {};
new Function('exports', 'module', 'define', readFileSync(join(here, '..', 'vendor', 'h3-js', 'h3-js.umd.js'), 'utf8'))(h3, {}, undefined);

// A deflated ZIP, like the ones the phone writes.
function zip(files) {
  const parts = [], central = []; let off = 0;
  const u16 = (v) => Buffer.from([v & 255, v >> 8 & 255]);
  const u32 = (v) => { const b = Buffer.alloc(4); b.writeUInt32LE(v >>> 0); return b; };
  for (const [name, text] of Object.entries(files)) {
    const data = Buffer.from(text), packed = deflateRawSync(data, { level: 6 }), n = Buffer.from(name);
    const head = Buffer.concat([u16(20), u16(0), u16(8), u16(0), u16(0x21), u32(crc32(data)), u32(packed.length), u32(data.length), u16(n.length), u16(0)]);
    const local = Buffer.concat([u32(0x04034b50), head, n, packed]);
    central.push(Buffer.concat([u32(0x02014b50), u16(20), head, u16(0), u16(0), u16(0), u32(0), u32(off), n]));
    parts.push(local); off += local.length;
  }
  const cd = Buffer.concat(central);
  return Buffer.concat([...parts, cd, u32(0x06054b50), u16(0), u16(0), u16(central.length), u16(central.length), u32(cd.length), u32(off), u16(0)]);
}

// ---------------------------------------------------------------- random numbers (seeded)
function mulberry32(a) {
  return () => { a |= 0; a = (a + 0x6d2b79f5) | 0; let t = Math.imul(a ^ (a >>> 15), 1 | a); t = (t + Math.imul(t ^ (t >>> 7), 61 | t)) ^ t; return ((t ^ (t >>> 14)) >>> 0) / 4294967296; };
}
const rand = mulberry32(20261205);
const gauss = () => { let u = 0, v = 0; while (!u) u = rand(); while (!v) v = rand(); return Math.sqrt(-2 * Math.log(u)) * Math.cos(2 * Math.PI * v); };

// Smooth 2-D value noise on a lat/lon grid, -1..1. Same place, same value, on every drive.
function hash2(ix, iy, seed) {
  let h = Math.imul(ix, 374761393) ^ Math.imul(iy, 668265263) ^ Math.imul(seed, 2147483647);
  h = Math.imul(h ^ (h >>> 13), 1274126177); h ^= h >>> 16;
  return ((h >>> 0) / 4294967296) * 2 - 1;
}
function noise(lat, lon, cellKm, seed) {
  const x = (lon * 111.32 * Math.cos(44 * Math.PI / 180)) / cellKm, y = (lat * 111.32) / cellKm;
  const ix = Math.floor(x), iy = Math.floor(y), fx = x - ix, fy = y - iy;
  const s = (t) => t * t * (3 - 2 * t);
  const a = hash2(ix, iy, seed), b = hash2(ix + 1, iy, seed), c = hash2(ix, iy + 1, seed), d = hash2(ix + 1, iy + 1, seed);
  return (a + (b - a) * s(fx)) + ((c + (d - c) * s(fx)) - (a + (b - a) * s(fx))) * s(fy);
}

// ---------------------------------------------------------------- geography
const KM_LON = 111.32 * Math.cos(44 * Math.PI / 180);
const distKm = (lat1, lon1, lat2, lon2) => Math.hypot((lon1 - lon2) * KM_LON, (lat1 - lat2) * 111.32);

// Towns and cities, approximate population.
const TOWNS = [
  ['Portland', 45.52, -122.68, 650000], ['Beaverton', 45.49, -122.80, 98000], ['Gresham', 45.50, -122.43, 114000],
  ['Hillsboro', 45.52, -122.99, 107000], ['Salem', 44.94, -123.03, 177000], ['Eugene', 44.05, -123.09, 178000],
  ['Springfield', 44.05, -122.98, 62000], ['Corvallis', 44.56, -123.26, 60000], ['Albany', 44.64, -123.11, 57000],
  ['Medford', 42.33, -122.87, 87000], ['Grants Pass', 42.44, -123.33, 39000], ['Ashland', 42.19, -122.71, 21000],
  ['Roseburg', 43.22, -123.34, 24000], ['Bend', 44.06, -121.31, 102000], ['Redmond', 44.27, -121.17, 37000],
  ['Klamath Falls', 42.22, -121.78, 22000], ['Pendleton', 45.67, -118.79, 17000], ['Hermiston', 45.84, -119.29, 19000],
  ['The Dalles', 45.60, -121.18, 16000], ['Hood River', 45.71, -121.52, 8000], ['La Grande', 45.32, -118.09, 13000],
  ['Baker City', 44.77, -117.83, 10000], ['Ontario', 44.03, -116.96, 11000], ['Astoria', 46.19, -123.83, 10000],
  ['Newport', 44.64, -124.05, 10000], ['Coos Bay', 43.37, -124.22, 16000], ['Florence', 43.98, -124.10, 9000],
  ['Lincoln City', 44.96, -124.01, 9000], ['Tillamook', 45.46, -123.84, 5000], ['Seaside', 45.99, -123.92, 7000],
  ['Brookings', 42.05, -124.28, 7000], ['Gold Beach', 42.41, -124.42, 2300], ['McMinnville', 45.21, -123.20, 35000],
  ['Woodburn', 45.14, -122.86, 27000], ['Oregon City', 45.36, -122.61, 38000], ['Canby', 45.26, -122.69, 18000],
  ['Newberg', 45.30, -122.97, 25000], ['Lebanon', 44.54, -122.91, 18000], ['Cottage Grove', 43.80, -123.06, 11000],
  ['Sutherlin', 43.39, -123.31, 8000], ['Prineville', 44.30, -120.83, 11000], ['Madras', 44.63, -121.13, 7500],
  ['Sisters', 44.29, -121.55, 3000], ['La Pine', 43.67, -121.50, 2600], ['Burns', 43.59, -119.05, 2800],
  ['Hines', 43.56, -119.08, 1600], ['John Day', 44.42, -118.95, 1700], ['Lakeview', 42.19, -120.35, 2400],
  ['Enterprise', 45.43, -117.28, 2000], ['Joseph', 45.35, -117.23, 1100], ['Milton-Freewater', 45.93, -118.39, 7000],
  ['Boardman', 45.84, -119.70, 3800], ['Umatilla', 45.92, -119.34, 7500], ['Arlington', 45.72, -120.20, 600],
  ['Biggs Junction', 45.67, -120.83, 100], ['St. Helens', 45.86, -122.81, 14000], ['Scappoose', 45.75, -122.88, 8000],
  ['Sandy', 45.40, -122.26, 12000], ['Estacada', 45.29, -122.33, 4000], ['Silverton', 45.01, -122.78, 10000],
  ['Stayton', 44.80, -122.79, 8000], ['Dallas', 44.92, -123.32, 17000], ['Sweet Home', 44.40, -122.74, 10000],
  ['Reedsport', 43.70, -124.10, 4000], ['Bandon', 43.12, -124.41, 3300], ['Coquille', 43.18, -124.19, 4000],
  ['Myrtle Point', 43.06, -124.14, 2500], ['Cave Junction', 42.16, -123.65, 2000], ['Canyonville', 42.93, -123.28, 1900],
  ['Oakridge', 43.75, -122.46, 3300], ['Chiloquin', 42.58, -121.87, 800], ['Christmas Valley', 43.24, -120.66, 1100],
  ['Paisley', 42.69, -120.54, 250], ['Fossil', 45.00, -120.21, 450], ['Condon', 45.23, -120.18, 700],
  ['Heppner', 45.35, -119.56, 1300], ['Vale', 43.98, -117.24, 1900], ['Nyssa', 43.88, -117.00, 3300],
  ['Jordan Valley', 42.97, -117.05, 200], ['Huntington', 44.35, -117.27, 450], ['Mitchell', 44.57, -120.15, 130],
  ['Maupin', 45.18, -121.08, 450], ['Government Camp', 45.30, -121.75, 200], ['Detroit', 44.73, -122.15, 200],
  ['Warrenton', 46.17, -123.92, 6000], ['Cannon Beach', 45.89, -123.96, 1700], ['Waldport', 44.43, -124.07, 2100],
  ['Yachats', 44.31, -124.10, 1000], ['Port Orford', 42.75, -124.50, 1100], ['Veneta', 44.05, -123.35, 5000],
  ['Junction City', 44.22, -123.21, 7000], ['Philomath', 44.54, -123.37, 5500], ['Toledo', 44.62, -123.94, 3500],
  ['Clatskanie', 46.10, -123.21, 1800], ['Rainier', 46.09, -122.94, 1900], ['Vernonia', 45.86, -123.19, 2400],
  ['Elgin', 45.56, -117.92, 1700], ['Union', 45.21, -117.87, 2100], ['Sumpter', 44.75, -118.20, 200],
  ['Prairie City', 44.46, -118.71, 900], ['Seneca', 44.14, -118.97, 200], ['Frenchglen', 42.83, -118.92, 20],
  ['Fields', 42.26, -118.68, 100], ['Merrill', 42.02, -121.60, 850], ['Bly', 42.40, -121.04, 300],
  ['Silver Lake', 43.13, -121.05, 150], ['Spray', 44.83, -119.79, 150], ['Ukiah', 45.13, -118.93, 200],
];
// Places that are hard on signal: [lat, lon, radius km, how much].
const ROUGH = [
  [45.70, -123.55, 35, 0.35],  // northern Coast Range (US 26, OR 6, OR 202)
  [44.90, -123.70, 25, 0.25],  // central Coast Range (OR 18, OR 22)
  [44.25, -123.75, 30, 0.35],  // Siuslaw country (OR 36, OR 126 west)
  [43.10, -123.85, 45, 0.40],  // southern Coast Range (OR 42, OR 38)
  [42.40, -123.95, 35, 0.45],  // Siskiyou / Rogue country
  [45.30, -121.85, 20, 0.25],  // Mount Hood (US 26 / OR 35)
  [44.45, -122.00, 30, 0.35],  // Santiam Pass and the McKenzie
  [43.55, -122.15, 30, 0.40],  // Willamette Pass (OR 58)
  [43.05, -122.40, 35, 0.40],  // Diamond Lake and the North Umpqua (OR 138, OR 230)
  [42.45, -122.40, 25, 0.30],  // Lake of the Woods, Prospect (OR 140, OR 62)
  [42.05, -122.60, 14, 0.40],  // Siskiyou Summit (I-5)
  [45.25, -118.35, 30, 0.45],  // Blue Mountains (I-84, OR 244)
  [44.70, -118.50, 40, 0.30],  // Elkhorns and Strawberry Mountains
  [45.30, -116.90, 40, 0.50],  // Hells Canyon and Wallowa backcountry
  [44.70, -120.10, 45, 0.35],  // John Day country, Ochocos (US 26, OR 19, OR 207)
  [45.35, -120.60, 40, 0.20],  // Columbia Plateau wheat country (OR 206, OR 218)
  [43.60, -118.20, 70, 0.40],  // Harney Basin east (US 20, OR 78)
  [42.60, -118.50, 80, 0.55],  // Steens, Alvord, and the far southeast (OR 205, US 95)
  [42.70, -117.50, 70, 0.55],  // Owyhee country (US 95)
  [43.10, -120.20, 75, 0.40],  // High Desert (OR 31, US 395 south)
  [42.30, -120.90, 40, 0.30],  // OR 140 east of Klamath Falls
  [44.30, -119.40, 40, 0.30],  // US 395 Burns to John Day
];

function urban(lat, lon) {
  let u = 0;
  for (const [, tl, tn, pop] of TOWNS) {
    const r = 2.2 * Math.pow(pop / 1500, 0.42);   // 2 km for a small town, ~30 km for Portland
    const d = distKm(lat, lon, tl, tn);
    if (d < r * 4) u = Math.max(u, Math.exp(-d / r) * Math.min(1, 0.45 + Math.log10(pop) / 8));
  }
  return u;
}
function rough(lat, lon) {
  let p = 0;
  for (const [zl, zn, r, s] of ROUGH) { const d = distKm(lat, lon, zl, zn); if (d < r * 3) p = Math.max(p, s * Math.exp(-((d / r) ** 2))); }
  return p;
}

// ---------------------------------------------------------------- carriers
const CARRIERS = {
  'T-Mobile': { mcc: '310', mnc: '260', op: 'T-Mobile', seed: 11, rural: 0.92, floor: 0.00, interstate: 0.14, nrAt: 0.35 },
  Verizon: { mcc: '311', mnc: '480', op: 'Verizon', seed: 23, rural: 0.80, floor: 0.17, interstate: 0.06, nrAt: 0.70 },
  'AT&T': { mcc: '310', mnc: '410', op: 'AT&T', seed: 37, rural: 0.85, floor: 0.11, interstate: 0.08, nrAt: 0.60 },
};

// 0..1 signal quality at a spot for a carrier (no pass-to-pass variation).
function quality(c, lat, lon, kind, u, p) {
  const k = CARRIERS[c];
  const corridor = kind === 'Interstate' ? 0.08 + k.interstate : kind === 'US route' ? 0.07 : 0;
  const base = 0.22 + 0.62 * u + corridor - 1.05 * p;
  const n = 0.16 * noise(lat, lon, 4, k.seed) + 0.09 * noise(lat, lon, 0.9, k.seed + 100);
  return base * k.rural + k.floor + n;
}

// ---------------------------------------------------------------- one trip
const SPEED = { Interstate: 29, 'US route': 25, 'Oregon route': 23 };

function walk(coords, kind) {
  // One position per second along the line, at road speed, slower in town.
  const pts = [];
  let i = 0, along = 0;   // along: metres into segment i
  const segLen = (j) => distKm(coords[j][1], coords[j][0], coords[j + 1][1], coords[j + 1][0]) * 1000;
  let len = segLen(0);
  for (;;) {
    const f = len ? along / len : 0;
    const lon = coords[i][0] + (coords[i + 1][0] - coords[i][0]) * f, lat = coords[i][1] + (coords[i + 1][1] - coords[i][1]) * f;
    const u = urban(lat, lon);
    const v = Math.max(9, SPEED[kind] * (1 - 0.45 * Math.min(1, u * 1.4)) + gauss() * 1.2);
    const bearing = (Math.atan2((coords[i + 1][0] - coords[i][0]) * KM_LON, (coords[i + 1][1] - coords[i][1]) * 111.32) * 180 / Math.PI + 360) % 360;
    pts.push({ lat, lon, v, bearing, u });
    along += v;
    while (along > len) { along -= len; i++; if (i >= coords.length - 1) return pts; len = segLen(i); }
  }
}

function sub(slot, c, q, lat, lon, kind, u) {
  const k = CARRIERS[c];
  const reg = (tech) => [{ domain: 2, transport: 1, accessTech: tech, registered: true }];
  if (q < 0.07) {
    if (c === 'T-Mobile' && hash2(Math.floor(lat * 200), Math.floor(lon * 200), 5) > -0.55) {
      const lvl = 1 + Math.floor((hash2(Math.floor(lat * 900), Math.floor(lon * 900), 6) + 1) * 1.5);
      return { slot, carrier: c, signal: { ageMs: 1200 + Math.floor(rand() * 800), parts: [{ rat: 'LTE', rsrp: -110 - Math.floor(rand() * 10), rsrq: -11 }] },
        service: { state: 0, operator: 'T-Satellite', operatorNumeric: '310830', roaming: true, nonTerrestrial: true, registrations: reg(13) },
        display: { networkType: 13, override: 0 },
        satellite: { connected: true, checks: { androidFlag: true, registrationFlag: true, carrierSatelliteActive: true, carrierSatelliteSignalLevel: lvl, networkName: 'T-Satellite' } } };
    }
    return { slot, carrier: c, service: { state: 1, operator: '', operatorNumeric: '', roaming: false, registrations: [] } };
  }
  const dbm = Math.round(Math.max(-124, Math.min(-66, -126 + 62 * q + gauss() * 2.5)));
  const nr = u > k.nrAt || (kind === 'Interstate' && c === 'T-Mobile' && q > 0.55);
  const stale = rand() < 0.004;
  const signal = nr
    ? { ageMs: stale ? 45000 : 500 + Math.floor(rand() * 900), parts: [{ rat: 'NR', ssRsrp: dbm + 2, ssRsrq: -11, ssSinr: Math.round(q * 25 - 3) }] }
    : { ageMs: stale ? 45000 : 500 + Math.floor(rand() * 900), parts: [{ rat: 'LTE', rsrp: dbm, rsrq: -8 - Math.round((1 - q) * 8), rssnr: Math.round(q * 25 - 4) }] };
  return { slot, carrier: c, signal,
    service: { state: 0, operator: k.op, operatorNumeric: k.mcc + k.mnc, roaming: false, registrations: reg(nr ? 20 : 13) },
    display: { networkType: nr ? 20 : 13, override: 0 } };
}

function phoneFiles(pts, kind, startMs, name, carriers, model) {
  const lines = [];
  for (let s = 0; s < pts.length; s++) {
    const { lat, lon, v, bearing, u } = pts[s];
    const p = rough(lat, lon);
    const subs = carriers.map((c, slot) => sub(slot, c, quality(c, lat, lon, kind, u, p) + gauss() * 0.02, lat, lon, kind, u));
    const tick = {
      time: new Date(startMs + s * 1000).toISOString(), sinceStartMs: s * 1000,
      location: { lat: +lat.toFixed(6), lon: +lon.toFixed(6), accuracyM: +(3 + rand() * 3).toFixed(1), ageMs: 200 + Math.floor(rand() * 700), speedMps: +v.toFixed(2), bearing: +bearing.toFixed(1) },
      hex: { road: h3.latLngToCell(lat, lon, 10), town: h3.latLngToCell(lat, lon, 11) },
      subs,
    };
    if (s % 30 === 0) {
      const best = subs.find((x) => x.service.state === 0 && !x.service.nonTerrestrial);
      tick.dataCheck = best ? { ok: true, ms: 80 + Math.floor(rand() * 250) } : { ok: false, ms: 5000 };
    }
    lines.push(JSON.stringify(tick));
  }
  const sims = carriers.map((c, slot) => ({ slot, carrier: c, mcc: CARRIERS[c].mcc, mnc: CARRIERS[c].mnc }));
  return {
    'ticks.jsonl': lines.join('\n') + '\n',
    'device.json': JSON.stringify({ manufacturer: 'SAMPLE', model, android: '17', probeVersion: 'sample-data', note: 'Made-up drive for trying the viewer. Not real coverage.',
      startedAt: new Date(startMs).toISOString(), activeModems: carriers.length, sims }, null, 2),
    'meta.json': JSON.stringify({ name, durationSec: pts.length, placement: 'Dash mount', sample: true }, null, 2),
  };
}

// ---------------------------------------------------------------- the library
const roads = JSON.parse(readFileSync(join(here, 'oregon-interstates.geojson'), 'utf8')).features;
const MAX_KM = 300;   // a trip is at most about 3-4 hours
const legs = [];
for (const f of roads) {
  const c = f.geometry.coordinates, { route, kind, piece } = f.properties;
  const n = Math.max(1, Math.ceil(f.properties.km / MAX_KM)), per = Math.ceil((c.length - 1) / n);
  const pieces = roads.filter((g) => g.properties.route === route).length;
  for (let i = 0; i < n; i++) {
    const part = c.slice(i * per, Math.min(c.length, (i + 1) * per + 1));
    if (part.length < 2) continue;
    legs.push({ route, kind, coords: part, label: route + (pieces > 1 ? ` piece ${piece}` : '') + (n > 1 ? ` part ${i + 1} of ${n}` : '') });
  }
}

rmSync(outDir, { recursive: true, force: true });
mkdirSync(outDir, { recursive: true });
const pad = (x) => String(x).padStart(2, '0');
const stamp = (ms) => { const d = new Date(ms - 8 * 3600e3); return `${d.getUTCFullYear()}${pad(d.getUTCMonth() + 1)}${pad(d.getUTCDate())}-${pad(d.getUTCHours())}${pad(d.getUTCMinutes())}${pad(d.getUTCSeconds())}`; };
const slug = (s) => s.replace(/&/g, 'and').replace(/[^A-Za-z0-9]+/g, '-').replace(/^-|-$/g, '');
const PASSES = [
  { from: Date.parse('2026-09-14T16:00:00Z'), days: 47 },   // Sep 14 - Oct 30
  { from: Date.parse('2026-11-02T16:00:00Z'), days: 32 },   // Nov 2 - Dec 3
];
let files = 0, ticks = 0, bytes = 0;
const index = [];
for (const [pi, pass] of PASSES.entries()) {
  for (const leg of legs) {
    const coords = pi === 1 ? [...leg.coords].reverse() : leg.coords;
    const pts = walk(coords, leg.kind);
    if (pts.length < 120) continue;
    const day = Math.floor(rand() * pass.days);
    const start = pass.from + day * 86400e3 + Math.floor(rand() * 5 * 3600) * 1000;   // 8 am - 1 pm Pacific
    const dir = pi === 1 ? ' (return)' : '';
    for (const [phone, carriers, model] of [['A', ['T-Mobile', 'Verizon'], 'Sample phone A'], ['B', ['AT&T'], 'Sample phone B']]) {
      const name = `SAMPLE ${leg.label}${dir} · phone ${phone}`;
      const t0 = start + (phone === 'B' ? 1000 : 0);
      const file = `SignalProbe-SAMPLE-${slug(leg.label)}${pi ? '-return' : ''}-${phone}-${stamp(t0)}.zip`;
      const data = zip(phoneFiles(pts, leg.kind, t0, name, carriers, model));
      writeFileSync(join(outDir, file), data);
      files++; if (phone === 'A') ticks += pts.length; bytes += data.length;
      index.push({ file, route: leg.route, kind: leg.kind, carriers: carriers.join(' + '), start: new Date(t0).toISOString(), minutes: Math.round(pts.length / 60) });
    }
  }
}
const readme = `SAMPLE DATA - NOT REAL COVERAGE

Every drive here is made up by viewer/sample/make-sample.mjs to try the Drive Test Viewer's hex map.
The roads are real (Oregon's Interstates, from the U.S. DOT National Highway Planning Network); the
signal values are invented. Do not copy these files into the real Drive Library, upload them to
ArcGIS Online, or quote them in any report.

${files} drive files, ${Math.round(ticks / 3600)} hours of driving, ${legs.length} road trips each driven twice
(Sep-Oct and Nov-early Dec). Phone A: T-Mobile (SIM 1) + Verizon (SIM 2). Phone B: AT&T.

To use: in the Drive Test Viewer choose "Open drive files" and pick SAMPLE-Oregon-Interstates.zip
(no need to unzip it), then choose Hex map and a SIM carrier. Reading every drive takes about a
minute the first time.
`;
writeFileSync(join(outDir, 'README-SAMPLE-DATA.txt'), readme);
writeFileSync(join(outDir, 'sample-index.json'), JSON.stringify(index, null, 1));

// One bundle of every drive, which the viewer opens as is.
const bundle = { 'README-SAMPLE-DATA.txt': readme };
for (const { file } of index) bundle[file] = readFileSync(join(outDir, file));
const bundlePath = join(dirname(outDir), 'SAMPLE-Oregon-Interstates.zip');
writeFileSync(bundlePath, zip(bundle));
console.log(`${files} files, ${legs.length} trips x 2 passes, ${Math.round(ticks / 3600)} h of driving, ${(bytes / 1e6).toFixed(1)} MB -> ${outDir}`);
console.log(`bundle: ${bundlePath}`);
