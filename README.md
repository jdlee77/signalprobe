# Signal Probe: Cellular drive test

Tools for mapping cellular and satellite direct-to-cell coverage along roads, for emergency responders.

![The Drive Test Viewer's hex map, built from 36 sample drives along the interstates](docs/images/viewer-hex-map.jpg)

## Get it

| Product | Version | Links |
|---|---|---|
| **Signal Probe app** (Android 12 or newer) | 0.19.3, pre-release | [Download the APK](https://github.com/jdlee77/signalprobe/releases/download/app-0.19.3/signal-probe-0.19.3.apk) · [Release notes](https://github.com/jdlee77/signalprobe/releases/tag/app-0.19.3) · [How to install](signal-probe/README.md#install-sideload) |
| **Signal Probe ATAK plugin** (ATAK-CIV 5.6) | 0.1.3, test build | [Download the APK](https://github.com/jdlee77/signalprobe/releases/download/atak-plugin-0.1.3-test/ATAK-Plugin-signalprobe-0.1.3-1-5.6.0-civ-debug.apk) · [Release notes](https://github.com/jdlee77/signalprobe/releases/tag/atak-plugin-0.1.3-test) |
| **Drive Test Viewer** (Edge or Chrome) | 0.11.1 | [Open it in your browser](https://jdlee77.github.io/driveviewer/) · [Download it](https://github.com/jdlee77/driveviewer) · [Sample drives](https://github.com/jdlee77/driveviewer/tree/main/sample) |

- **The app and the plugin** are pre-release builds on this repo's [Releases page](https://github.com/jdlee77/signalprobe/releases). Release 1.0 comes after the field pilot (milestone M7 in the [plan](docs/phase-1-plan.md)).
- **The app updates itself:** it checks the Releases page once a day and from About, and installs a newer release from inside the app. On Samsung phones, turn off Auto Blocker first (the app shows how). Builds from 0.17.1 on are signed with the project's permanent key; an older copy needs one uninstall and reinstall.
- **The plugin** loads only in the developer ATAK-CIV 5.6 from the TAK.gov SDK. Play Store ATAK needs a TAK.gov-signed build, which comes later.
- **The viewer** needs no install. Drives are opened from your own computer and never uploaded.
- **No ArcGIS upload.** Live coverage goes to TAK, and whole drives are shared as files in a Drive Library folder and opened in the viewer. The exports still open in ArcGIS by hand. Why: [ADR 0011](docs/adr/0011-no-automatic-arcgis-upload.md).

## The Drive Test Viewer

The viewer opens the drive ZIPs the app and the plugin save and turns them into maps you can read in a browser. Every screenshot here uses the **made-up sample drives** ([`SAMPLE-Interstates.zip`](https://github.com/jdlee77/driveviewer/tree/main/sample)): 36 drives by two phones along the interstates. Download the sample and open it in the viewer to try everything below.

**One drive.** The route on the map, colored by coverage, and a timeline of signal strength and service for each SIM. Click a moment on the timeline to see it on the map.

![One sample drive: its route on the map and a signal timeline for each SIM](docs/images/viewer-one-drive.jpg)

**Hex map, up close.** All the drives are combined into hexes about 130 m across, colored by the typical signal for the chosen carrier. Red and black hexes show where coverage gives out, here on the climb through the mountains.

![The hex map zoomed in on a mountain stretch, with hexes going from green to red](docs/images/viewer-hex-zoomed.jpg)

**Compare two carriers.** Drag the slider to see one carrier on each side of the same road, here AT&T on the left and T-Mobile on the right.

![Two carriers side by side on the hex map, split by a slider](docs/images/viewer-compare-carriers.jpg)

**Built-in tour.** The first time you open the viewer, a short tour points out each part of the screen.

![The viewer's first-run tour](docs/images/viewer-tour.jpg)

## What's here

| Folder / file | What it is |
|---|---|
| [`signal-probe/`](signal-probe/) | **Signal Probe**, the Android drive test app. It records every radio on the phone once a second with GPS, including T-Satellite, runs speed tests, sends a Live Feed to a TAK server, and exports map layers for SARTopo/CalTopo (GeoJSON), ATAK and Google Earth (KMZ), TAK data packages, and raw data. Its README covers install, field testing, TAK setup and exports. |
| [`viewer/`](viewer/) | The **Drive Test Viewer**'s source, tests and sample-drive maker. Its README covers how to use it. |
| [`driveviewer/`](driveviewer/) | A ready-to-open copy of the viewer, `DriveViewer.html`. |
| [`test-server/`](test-server/) | A free **test server** for speed tests: a Cloudflare Worker you run on your own free account, a guide to running a LibreSpeed server instead, and a script that checks either one. |
| [`sample-exports/`](sample-exports/) | Example export files built from **made-up** readings, for trying imports before a real drive. |
| [`docs/phase-1-plan.md`](docs/phase-1-plan.md) | The Phase 1 build plan, milestones M0–M7 (M5 and M6, ArcGIS upload, dropped). |
| [`docs/adr/`](docs/adr/) | Decision records: why things are built the way they are. |
| [`CONTEXT.md`](CONTEXT.md) | The project glossary: what words like Drive, Reading, Map Layer, Coverage Color and Hex mean here. |

## How the maps read

Each drive exports one **map layer** per SIM, plus a **Satellite** layer when the phone used satellite.

- **Color** shows coverage, in the same colors as the hex maps: green Strong, yellow Fair, orange Weak, red Degraded, purple emergency only, black no service. A dark blue ring is satellite.
- **A white center** means roaming on another carrier's network. Every dot is the same size.
- **No text** sits next to the dots, so a zoomed-out drive stays readable. Tap a dot for its carrier and signal.
- **The carrier** is named in each layer's title. At Start you can pick each SIM's carrier (T-Mobile, AT&T, FirstNet, Verizon, or type another) if the phone's own name is wrong.

See [`signal-probe/README.md`](signal-probe/README.md) for the full key.

## Build the app

```bash
cd signal-probe
./gradlew assembleDebug
```

Needs JDK 17+ and the Android SDK. Minimum Android 12.

## Credit

Created by [Jon Lee](https://jdlee77.github.io). MIT License (see [`LICENSE`](LICENSE)).
