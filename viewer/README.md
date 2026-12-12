# Drive Test Viewer

One web page file, `DriveViewer.html`, for looking at Signal Probe drives on a laptop. Open it in Edge or Chrome; there is nothing to install. It reads drives from the **Drive Library** folder and stores nothing. Drive data never leaves the laptop. Only the background map comes from the internet: the U.S. Geological Survey's public topo map and aerial imagery, which need no key. (OpenStreetMap's free map server refuses pages opened as a file, so it is not used.)

## Using it

1. Open `DriveViewer.html` (double-click it).
2. Choose **Open Drive Library folder** and pick the shared folder of drive ZIPs, or **Open drive files** for one or more ZIPs. You can also drag ZIPs onto the page. A drive is the ZIP from *Share raw data* in Signal Probe; unzipped drive folders work too.
3. Pick a drive on the left.

For the drive you picked:

- **Map**: one layer per SIM and link type, drawn exactly as in the exports (0.11.0). Color is coverage (the same colors as the hex maps), a white center is roaming, every dot is the same size, SIM 2 is a diamond, and satellite is a dark blue ring. **Route** is the full GPS track. Click a point to see that moment.
- **Timeline**: one block per SIM, showing:
  - signal strength (dBm, colored by strength level) and service status;
  - satellite stretches;
  - "no fresh reading" (the phone's numbers were too old to use);
  - data checks (green worked, red failed) and seconds without GPS.

  Hatched areas mean nothing was recorded. Drag across the timeline to zoom in and double-click to zoom out. Click a moment to see it. The arrow keys step one second, or ten with Shift.
- **Drive** tab: a summary, the **dead zones** (each stretch where a SIM had no tower service; click one to jump to it), the **speed tests**, and **exports**.
- **Speed tests** (drives from app 0.12 and later, 0.10.0): the map has a Speed Test Layer per Speed Profile, "Speed: Standard" and "Speed: Video Uplink", drawn exactly as in the exports. Each test is a square where it started: green Pass, amber Marginal, red Fail, black no connection, larger for a Spot Test. The timeline's **Speed tests** row shows each test for as long as it ran, outlined for a Spot Test. The Drive tab counts the verdicts for each profile and lists every test, cancelled ones included (they're not counted or mapped). Clicking a square, a bar or a list entry shows the test's card on **This moment**: verdicts, download, upload, upload held, latency idle and busy, network, and whether it was outside the FCC's counted hours. The card stays while you step through the seconds the test ran. Verdicts are judged again from the raw numbers with the shared rules.
- **This moment** tab: everything recorded at the selected second. This covers each SIM's status, strength, network, which report the numbers came from and how old they were, and satellite details, plus position, speed and the data check. It also lists every exported value and the raw recorded line.
- **Quality**: each drive is checked in the background for Quality Flags (Poor GPS, GPS jumps, Stale readings, Pocket/bag placement, Short drive), using the shared rules' `QualityCheck`. Flags show as badges in the drive list and on the Drive tab, where "Show the first one" jumps to it. Results are kept in the browser, so each drive is checked once. Flags only warn.
- **Excluding a drive**: a drive test lead can exclude a drive (with a reason, details and their name) or include it again. The decision is saved as `<drive>.review.json` beside the drive's file, so everyone sees it once OneDrive syncs (`docs/adr/0006`). This needs the library opened with "Open Drive Library folder" in Edge or Chrome and edit rights on the folder. Excluded drives are hidden from the list unless "Hide excluded drives" is unchecked.
- **More map room**: the buttons at the top left and top right close the drive list and the details panel. Drag the bar above the timeline to make it taller or shorter; double-click it to hide or show the timeline.
- **Settings** (gear, top right): color theme (Match Windows, Light, Dark or High contrast) and which panels show. Coverage colors never change with the theme, so they always match the exports. Choices are kept in the browser for the next visit.
- **A ZIP of drive ZIPs** (a set of drives shared as one download) opens as those drives with **Open drive files**; there's no need to unzip it first.
- **Onboarding tour**: four short cards (open your drives, read one drive, hex map, what to trust), each with a quote. It opens the first time the viewer is used on a computer. "Don't show this again" is ticked by default; Settings › **Show the tour** brings it back. It follows the color theme.

### Hex map

**Hex map** (top bar) shows every drive in the library at once, on hexagons, for one SIM carrier and link type at a time (`docs/adr/0003`):

- **Road Hex** (H3 resolution 10, about 130 m) or **Town Hex** (resolution 11, about 50 m), the same hex IDs the phone records.
- Each hex is colored by its **median** or its **worst 10%** reading. No service and emergency only count as the worst value, so a dead spot is black. Hexes with little data are **Low Confidence**: by default fewer than 5 readings (at least 10 m apart) or fewer than 2 drives. They keep their full color with a dashed outline.
- Hexes are grouped by the SIM's own carrier, so roaming counts toward it, and FirstNet stays separate from AT&T.
- **Months** (with season shortcuts) show a stretch of time, to see coverage get better or worse, for example after a new tower or an outage.
- **Phone placement**: handheld drives (Dash mount, Seat/console, Not recorded) by default. External antenna and Pocket/bag can be added.
- **Include stale readings**: stale numbers (repeated from earlier, often from somewhere else) are left out of the median and worst 10% unless this is on.
- Zoomed out, every hex is drawn at least 10 pixels across from its center, with no outlines, and the worst hexes on top, so a long route stays readable and a dead spot is never hidden.
- Click a hex for its numbers: median, worst 10%, readings, drives, months, and No service, stale and roaming shares.
- **Satellite hexes** (0.11.1, issue #15): shaded medium blue (level 0, connected but no signal) to dark blue (level 4). A satellite hex with no level reported is bright cyan with a dark outline, so it shows on both the topo and aerial maps (it used to be grey, which disappeared). Cellular hexes are unchanged.
- **Reading Spacing** (issue #14): a reading counts on the hex maps only once the vehicle has moved this far since that SIM's last counted reading: Off, 5, 10 (standard), 25 or 50 m. A stop at a light or in traffic counts once instead of once a second, and GPS wander while parked doesn't count as moving. Losing or regaining service, satellite coming on and roaming onto another network always count, and so does the first reading after driving into a new hex, so a hex only clipped between two spaced readings still shows. Every spacing is worked out when a drive is first read, so switching is instant; the drive's file keeps every second. The rule is `HexSummary.tally` in the shared rules; the exports' READMEs state the spacing used, and Low Confidence counts only the readings that count. The single-drive dot map already keeps one dot per 50 m (plus every change of color or size), as the phone's exports do.
- **Low Confidence** settings: the thresholds (readings and drives) and how those hexes look (full color with a dashed outline, hatched, faded or hidden). "One drive is enough (after a disaster)" sets 3 readings and 1 drive, so a single drive colors every hex it crossed; "Standard" puts back 5 and 2; "Off" marks nothing. The choices are kept in the browser and used in the exports' `lowConfidence` column.
- Excluded drives are always left out.
- **Hex Summaries, all drives** saves a ZIP of Road Hex and Town Hex files as GeoJSON and CSV, one row per hex, carrier, link type, month and placement, with a README. They hold no times, people or vehicles. **This map** saves just the hexes on screen as GeoJSON.

**Compare two carriers (slider)** (under Show) puts one SIM carrier left of a line on the map and another right of it. Drag the line (or its handle; the arrow keys move it too) to wipe between them over the same roads. Both sides use the same link type, size, months, placement and Low Confidence choices, and "Swap sides" trades them. Clicking a hex shows both carriers' numbers side by side, and each side exports as GeoJSON.

**Change between two periods** (under Show) compares the same hexes in a Before and an After set of months, by default the latest month against every earlier one. Each hex driven in both is:

- **Lost service** or **Gained service** if the median (or worst 10%) went to or from No service, or the share of no-service time moved by 25 points or more;
- otherwise **Better** or **Worse** if it moved by 6 dB (1 satellite level) or more, and **About the same** if not;
- **No service both times** in black.

Hexes driven in only one period are faint, and can be hidden. Low Confidence in either period is marked the same way as on the coverage map. Click a hex to see both periods side by side. **This change map** saves it as GeoJSON and CSV with a README. The rules are in `HexChange` in the shared rules.

Each drive is read once in the background and its hex counts kept in the browser (IndexedDB), so reopening the library is quick.

**Exports** are the same files the phone makes, Speed Test Layers included: GeoJSON for CalTopo or ArcGIS, KMZ for TAK or Google Earth, and the TAK data package. They are made with today's rules, so an old drive picks up rule fixes. The KMZ and TAK package draw the Coverage Line (0.12.0): a line colored by coverage and no dots (speed tests still show), as on the phone; the GeoJSON keeps a dot every 50 m.

**Coverage line on the map** (0.12.0): a drive opens showing the same colored line as the TAK files, one line per SIM and link. The satellite line is thinner and light blue, drawn on top, so a black No Service stretch with a satellite link shows blue inside black. Tap the line for its coverage, length and when it was captured (Pacific time and UTC); the timeline jumps to its start. Each layer's dots are still in the layer list, switched off; turn them on to see every reading.

**Convert all drives for TAK** (0.12.0, at the bottom of the drive list) remakes every drive in the library as a TAK data package with the coverage line, one package per drive in a single ZIP; excluded drives are left out. Use it for drives sent to TAK as dots before app 0.21.0. Each package keeps the id the phone gave that drive, so importing it into TAK replaces the drive's old copy instead of adding a second one. Unzip the download first: TAK imports each package inside on its own. Packages are named like the phone's, date first with the counties (e.g. `2026-12-03_1450_Lewis-WA_Home-around-town_SignalProbe.zip`); so are the viewer's GeoJSON and KMZ downloads. A TAK package from the viewer has the same id as the phone's, so it replaces the phone's copy in TAK.

## Sample data (made up)

`sample/make-sample.mjs` makes a **sample** set of drives along real Interstates (I-5, I-84, I-82, I-205, I-405 and I-105) for T-Mobile, Verizon and AT&T. Use it to try the hex map. The roads are real (`sample/interstates.geojson`, from the U.S. DOT National Highway Planning Network, public domain). **The signal is invented.** Every file and drive name starts with SAMPLE. Never put these files in the real Drive Library or ArcGIS Online.

```
node viewer/sample/make-sample.mjs
```

This writes 36 drive ZIPs (about 29 hours of driving) to `viewer/sample/out` (not committed), plus one bundle, `viewer/sample/SAMPLE-Interstates.zip`. To open them, choose **Open drive files**, pick the bundle, then choose **Hex map**.

- Each road is driven twice, in Sep–Oct and in Nov–early Dec.
- Phone A carries T-Mobile and Verizon; phone B carries AT&T.
- The signal is stronger near towns, and weaker over the Siskiyous, through the Columbia Gorge and over the Blue Mountains.

## How it is built

The rules that decide how each spot looks are not written here. They come from `signal-probe/rules`, the same Kotlin code the app runs, built as JavaScript (`docs/adr/0005-one-copy-of-the-coverage-rules.md`). This includes:

- service status, strength levels, Network Color, satellite detection and fresh-reading choice;
- thinning;
- export files, map symbols and package ids.

The page's own code (`src/`) only reads files, draws and handles clicks.

```bash
node viewer/build.mjs
```

This builds the rules with Gradle, then writes `viewer/dist/DriveViewer.html` with everything inlined: [Leaflet](https://leafletjs.com) 1.9.4 (BSD-2-Clause, `vendor/leaflet/LICENSE`), [h3-js](https://github.com/uber/h3-js) 4.5.0 (Apache-2.0, `vendor/h3-js/LICENSE`), the rules and the page code. It needs Node.js and the Signal Probe build tools (JDK 17+).

```bash
node viewer/test/smoke.mjs
```

This opens the built page in a headless browser with a made-up two-SIM drive. It checks the layers, the dead zone, clicking a map point, a moment's details, stepping with the arrow keys, and all three exports. Screenshots go to `viewer/test/out/`.

```bash
node viewer/test/review.mjs
```

This checks quality control with a made-up two-drive library: the flags, excluding a drive, the saved note, a second visit seeing it, and including it again. It serves the page over http, because the browser's private file storage it uses as the library needs that.

```bash
node viewer/test/hex.mjs
```

This checks the hex map with a made-up four-drive library on one road: colors, Low Confidence, Reading Spacing, a dead spot, stale readings, the month and placement filters, clicking a hex, both exports, and that an excluded drive never shows.

```bash
node viewer/test/change.mjs
```

```bash
node viewer/test/compare.mjs
```

This checks the carrier slider with a made-up T-Mobile drive and AT&T drive on one road: each side's color on screen, dragging the line, the arrow keys, clicking a hex, swapping sides, and that the slider goes away outside the comparison.

This checks the change map with two November and two December drives on one road: Better, About the same, Gained and Lost service, hexes driven only after, the Before/After choices, clicking a hex and the export.

```bash
node viewer/test/perf.mjs
```

This is the speed check. It opens a made-up 10-hour, two-SIM drive (about 25,000 map points), the longest drive the viewer must handle smoothly, then zooms, pans and uses the timeline. It reports how long the page was frozen at each step. Add a number of hours to try another length (`node viewer/test/perf.mjs 2`). Set `PERF_LIMIT_MS=250` to make it fail when any step freezes longer than that.

Map points are painted on one canvas (`src/pointlayer.js`) rather than as one picture per point. The symbols are the same PNGs the KMZ and TAK exports use. The old way froze for minutes on a 10-hour drive.

To check that the viewer and the app agree on a real drive, see "The coverage rules" in `signal-probe/README.md`.
