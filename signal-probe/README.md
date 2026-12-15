# Signal Probe

The Android drive test app. It records everything a phone reports about its radios once a second with GPS, runs speed tests, sends live coverage to a TAK server, and exports files for map apps. It started as the throwaway test app of milestone M1 (`../docs/phase-1-plan.md`) and grew into the drive test app itself.

It has no map on screen and does not upload to ArcGIS Online (dropped, see `../docs/adr/0011-no-automatic-arcgis-upload.md`): its exports open in CalTopo, ATAK, Google Earth and ArcGIS.

## What it answers

| Question | Where the answer shows up |
|---|---|
| Does T-Mobile's Starlink service look like a normal LTE cell? Does Android mark it as satellite? | `service.nonTerrestrial`, `registrations[].nonTerrestrial`, operator name, `satelliteModemEnabled` |
| How out-of-date are the second SIM's values on a dual-SIM phone? | per-SIM `signal.ageMs`, `signalCallbackAgeMs`, and how many `signal` events each SIM fires |
| How often does the modem really refresh, with the screen on and off? | timing of `signal` / `cellInfo` events vs. `screenOn`. `refreshReply.waitMs` shows how hard Android rate-limits refresh requests |
| Which fields come back blank on this phone (RSRQ, SINR, band, cell ID…)? | `null` values in `ticks.jsonl` |
| Does the hexagon (H3) library work on this phone? | `device.json` → `hexLibrary`, and `hex` on each tick |
| Does data actually get through? | `dataCheck` every 30 s |

## Install (sideload)

1. Copy `SignalProbe-0.11.0.apk` to the phone, or download it on the phone.
2. Tap it. Android asks to allow installs from that app (Files, Chrome, etc.). Allow it.
3. Play Protect may warn about an unknown developer. Choose **Install anyway**. That's expected for a test build.
4. Open **Signal Probe**, tap **Start recording**, and allow **precise** location, phone, and notifications.

From 0.17.1 every release is signed with the project's permanent key (see Build → Signing), so each one installs over the last. Copies before 0.17.1 used a temporary test key: to move to 0.17.1, export your drives, uninstall Signal Probe, and install 0.17.1 once.

### Updating from inside the app (0.17.0)

Once a day when the app opens (never during a drive), Signal Probe checks this project's [Releases page](https://github.com/jdlee77/signalprobe/releases) for a newer app release (tags `app-<version>`, with the APK attached; ATAK plugin releases and drafts are skipped). **About → Check for updates** checks right away. When there is one, it shows the version, the download size and the release notes, with **Update** and **Not now** (the daily check then stays quiet about that version).

**Before updating on a Samsung phone, turn off Auto Blocker.** It stops apps from updating themselves, and the update fails with "Self update is blocked by unknown source package". When you tap **Update**, a red box reminds you (0.19.3):

1. Tap **Open Settings** (it opens Security and privacy), or open the Settings app.
2. Tap **Security and privacy**, then **Auto Blocker**, and turn it **Off**.
3. Come back to Signal Probe and tap **It's off, update**.
4. Android asks you to confirm. The first time, it also asks you to let Signal Probe install apps ("Allow from this source"). The app then restarts as the new version; drives, settings and the TAK setup are kept.
5. **Turn Auto Blocker back on** the same way. The app reminds you the first time the new version opens.

Phones that aren't Samsung have no Auto Blocker: just tap **It's off, update**. If Auto Blocker was still on, the app says so in red with the same steps. Before installing, the app checks the download is Signal Probe, newer than this copy, and signed with the same key. An APK signed with a different key can't update this copy: the app says so, and the way forward is to export drives, uninstall, and install from the Releases page.

To publish an update: create a release tagged `app-<version>` (for example `app-0.17.0`) and attach the APK. Pre-release counts; draft doesn't.

## Field test

One loop of 30–60 minutes per phone:

- **First 15 minutes: screen on.** Turn on Settings → "Keep screen on". Watch that the readout updates.
- **Rest of the drive: screen off.** Lock the phone. A notification stays visible.
- Include at least one known weak spot or dead zone.
- If a phone has T-Mobile's satellite service, include a place with no towers where the phone shows "T-Mobile SpaceX" / "T-Sat+Starlink".
- Note roughly when and where you entered and left dead zones. Times are useful.

When you tap **Start recording**, you can name the drive (optional, e.g. "Highway 20 eastbound") and must choose where the phone is: **Dash mount**, **Seat/console**, **Pocket/bag** or **External antenna** (the last choice is picked already next time). The placement is saved in `meta.json`; the Drive Test Viewer flags Pocket/bag drives. Then tap **Stop**, then **tap the drive under Recordings → Export: Raw data for analysis (ZIP)**. The zip is also saved in `Downloads/SignalProbe`.

**Auto-save (0.11.0).** While recording, the app saves the drive's raw ZIP to `Downloads/SignalProbe` every 15 minutes, and once more when you tap Stop. It is always one file per drive (the same name as "Export: Raw data"), replaced each time, so a long drive never leaves a pile of pieces, and a phone that dies mid-drive loses at most 15 minutes of what is in Downloads. A save is written to a hidden new file first and only then replaces the old one, so a save cut short keeps the previous copy. The recording screen shows when it last saved. A ZIP saved before Stop has `"recording": {"inProgress": true, "savedAt": …}` in its `meta.json`, and the Drive Test Viewer marks it "Saved mid-drive". The ZIP is compressed (a 70-minute drive is about 0.5 MB; about 5 MB for 12 hours); the files on the phone stay plain text, so a dead battery never leaves them unreadable. The phone still records every second: thinning for maps happens in the viewer (Reading Spacing). Auto-save keeps the drive on the phone: it reaches the Drive Library only when shared, as before.

## How the map points look (every export)

Each drive is split into **map layers**: one per SIM, plus a separate **Satellite** layer for a SIM that used satellite (e.g. T-Satellite). Example: "SIM 1 T-Mobile · Cell", "SIM 1 T-Mobile · Satellite", "SIM 2 FirstNet · Cell". Turn each on and off to compare them.

- **Color = coverage (0.18),** the same colors as the hex maps: **green** Strong (above −90 dBm) · **yellow** Fair · **orange** Weak · **red** Degraded (below −115) · **purple** emergency only · **black** no service · **grey** no signal numbers (3G/2G).
- **White center = roaming** on another carrier's network. Every dot is the same size.
- **No text by the dots,** so a zoomed-out drive stays readable. Tap a dot: the details start with its title and say the coverage, the dBm, and the carrier.
- **Which carrier** is in the layer name. At Start, under **Carrier for each SIM**, you can pick T-Mobile, AT&T, FirstNet or Verizon, or choose **Other…** and type a name; the app remembers it for that SIM card. Leave it on "As the phone says" to use the phone's name. Drives from older versions keep the phone's name.
- **Shape = which layer:** SIM 1 is a dot, SIM 2 a larger diamond behind it, satellite a ring around the dot (a thicker ring means a stronger satellite signal).
- While a SIM is on satellite, its Cell layer shows **No service** there; the satellite reading is in the Satellite layer. Places where satellite was only "available" are not drawn.

**Coverage line (0.21.0).** The **KMZ and TAK data package**, the files for ATAK maps, draw the drive as a **line colored by coverage** instead of a dot every few meters. Each stretch of one color is one line; tap it for its coverage, length and times. Short flips between green, yellow and orange (under 150 m) are smoothed out; red, purple and black stretches always show, however short. The line breaks where GPS was lost, and the Satellite layer is a light blue line. The TAK files have **no dots** at all; speed tests still show as their own points. On the first real drive (70 min), the TAK package went from 1,179 dots to 52 line stretches. The **GeoJSON** keeps a dot every 50 m, plus every time its look changes, for close study in CalTopo. Each point's pop-up lists the layer, time, coverage, carrier and network, RSRP/RSRQ/SINR, and GPS accuracy. Every value is also a separate field for ArcGIS.

**Speed test layers (0.13).** A drive with speed tests also gets two more layers in every export, one per Speed Profile: "SIM 1 T-Mobile · Speed: Standard" and "SIM 1 T-Mobile · Speed: Video Uplink".
- Each test is a **square** where it started, colored by its verdict: **green** Pass, **amber** Marginal, **red** Fail, **black** no connection. Spot Tests are drawn larger.
- Automatic tests are in both layers. A Spot Test is only in the layer of the profile it was run for.
- Inside each layer, folders list problems first: No connection, Fail, Marginal, Pass.
- The pop-up shows the verdict and what the profile needs, download, upload, held upload, latency idle and busy, the network, and whether the test was outside the FCC's counted hours. In the Video Uplink layer, an automatic test is judged from its 8-second upload; only a Video Uplink Spot Test checks 30 seconds.
- Verdicts are judged again from the raw numbers when exporting, with the same rules as the app.
- Cancelled tests and tests with no GPS position are left out. Only the test server's name is exported, never its full address.

## View a drive on a map (SARTopo / CalTopo)

Tap **the drive under Recordings → Export: SARTopo / CalTopo map (GeoJSON)**. You get one `.geojson` file per map layer in `Downloads/SignalProbe`, and the share menu opens. In SARTopo, use **Import** and choose the file.

Dots are colored by coverage (`marker-color`), so SARTopo shows them correctly even though it may ignore dot size.

## View a drive in TAK or Google Earth (KMZ)

Tap **the drive under Recordings → Export: TAK / Google Earth map (KMZ)**. You get one `.kmz` file per map layer.

- **ATAK:** open the Import Manager and choose the `.kmz`. Each file appears as its own overlay.
- Inside each layer, points are in folders by strength, problems first ("No service (30)", "Degraded (…)", "Weak (…)" …), so you can show only the problem spots.
- Tap a point for its readout. Every value also rides along as KML ExtendedData, which ArcGIS turns into attribute fields.
- The symbols are images inside the file, so they look the same in any viewer, offline.

`../sample-exports/` has GeoJSON, KMZ and TAK files built from **made-up** readings, for trying imports before a real drive.

## Send a drive to TAK users (data package)

Tap **the drive under Recordings → Export: TAK data package**. You get one ZIP holding every map layer's KMZ plus a TAK manifest, named date first, for example `2026-12-03_1450_Lewis-WA_Home-around-town_SignalProbe.zip` (start date and time, the counties the drive went through, the drive's name, then the app; see `docs/adr/0012-shared-files-named-date-first-with-counties.md`).

- **Import in ATAK:** Import Manager → Local SD → `Download/SignalProbe` → the `_SignalProbe.zip`. Or share it straight to ATAK from the share menu. Each layer shows up separately in the Overlay Manager.
- **Send to others:** in ATAK, open the **Data Packages** tool, select the package, and send it to contacts or post it to the TAK server.
- Exporting the same drive again gives the package the same ID, so TAK replaces the old copy instead of adding a duplicate.

## Recordings

Every drive stays on the phone until you delete it. The **Recordings** list shows each one (name, start time, length, size), newest first. Tap one to:

- export it in any format (GeoJSON, KMZ, TAK data package, raw ZIP)
- rename it
- delete it (files already exported to Downloads are kept)

The drive name appears in map file names (after the date and counties), in the raw ZIP's name (`2026-12-03_145018_Home-around-town.zip`, date and start time first; before 0.21.0 it was `SignalProbe-Home-around-town-20261203-145018.zip`), in each map point's pop-up, as a `drive` property on every point, and in the TAK data package's name. In TAK the package is named like `2026-12-03 1450 Lewis-WA Home around town`, and each layer starts with the date and time (`2026-12-03 1450 · SIM 1 T-Mobile · Cell`). Renaming and re-exporting keeps the same TAK package ID, so TAK replaces the old copy. The name is shared with everyone who sees the files, so the Start screen asks you to name the route, not people or addresses.

**Counties in file names (0.21.0).** The app works out which counties a drive went through from county outlines built into the app (no connection needed): Oregon, Washington and Idaho, plus the California and Nevada counties near Oregon. Counties outside Oregon carry their state, e.g. `Clark-WA`. A county counts once the drive has gone 1 km in it; more than three become the first three and `and-N-more`.

## Settings

**Settings** (top right):
- Appearance: match the phone's light/dark setting (default), or force Light or Dark.
- Keep screen on while the app is open. Recording continues with the screen off either way.
- Speed test server: the address of your test server (must start with `https://`), and its key if it has one. **Check server** tries it. See [Speed tests](#speed-tests-012).

## About

**About** (top right) gives a short description of the app, its version, and the credit, and has **Check for updates**. The bottom of the main screen also shows "Created by Jon Lee", which opens https://jdlee77.github.io.

## Live Feed to TAK (trial)

Sends coverage to a TAK server while you drive, so people in the Data Sync mission (default **Drive-Test-Coverage**) watch it being mapped. Drivers don't need ATAK. Viewers follow the one-page guide "See Drive Test Coverage in ATAK".

**Set up the phone once:** tap **TAK** at the top, then either **Scan QR code** (0.14) or import the connection package (.zip) your TAK admin made for this phone.
- If the package includes the phone's certificate, it's ready.
- If it asks to sign in, enter the phone's TAK username and password once. The server issues the phone its own certificate, and the password is not stored.

**QR codes (0.14).** Signal Probe reads the same setup codes as ATAK and iTAK. It uses Google's code scanner, so it needs Google Play services and no camera permission; the scanner downloads once.
| Code | Looks like | What happens |
|---|---|---|
| ATAK sign-in | `tak://com.atakmap.app/enroll?host=…&username=…&token=…` | Asks "Connect to … as …?", then signs in once and gets the phone's certificate. The host may include a port and protocol (`host:8089:ssl`). |
| ATAK package | `tak://com.atakmap.app/import?url=…` | Asks before downloading the connection package, then imports it as if picked from the phone. The link must be https. |
| iTAK | `TAK Server,tak.example.org,8089,ssl` | Fills in the server, then asks for the username and password. |
| ATAK settings | `tak://com.atakmap.app/preference?…` | Explains that it only changes ATAK's settings. |
- **Trusting the server.** A QR code carries no server certificate. A server with a public certificate connects without a question. Otherwise the app shows the certificate's fingerprint (SHA-256) before sending anything: tap **Trust** only if your TAK admin confirms it. It is then remembered for this setup.
- **A sign-in code holds the password as plain text.** Treat it like the password: don't post it, prefer one-time tokens, and use it once. The app uses it to get the certificate and never stores it.
- **Best for admins:** a package code that links to an auto-enrollment package (it includes the server's certificate, so there's no fingerprint question, and the code holds no password). [qrtak](https://joshuafuller.github.io/qrtak/), a free community tool, makes both the codes and the packages; Signal Probe reads its package layout and fills in the username it includes.
- QUIC connections aren't supported. A scan that's cancelled or fails keeps the current setup.

Then choose the **Data Sync mission** (default "Drive-Test-Coverage"; no spaces, which TAK server tools refuse. Phones set up before 0.21.0 keep the "Drive Test" name they had) and its **channel**, and tap **Test connection and send test point**. Check that "Signal Probe test point" appears in the mission. It fades after 10 seconds, so look right away. The **Data Sync mission** and **Channel** headings are red ("not connected yet") until a test point reaches that mission and channel, then green ("connected"), with a Success banner (0.19.2). Changing either turns them red again until the next test. (0.19.0: the "send to everyone" box and the **Import new package** button are gone; set up a new server by scanning its QR code. A connection package can still be imported when TAK isn't set up yet.)

**Channel (0.19.0).** TAK channels are the server's groups: ATAK users see a mission in Data Sync only if they're in one of its channels (ATAK: Settings → Channels). The channel list is read from the server for this phone's account. A new mission is made in the channel you pick (or in all of the account's channels with the first choice). The window says which channel an existing mission is in. Picking another channel doesn't move an existing mission; only its owner or a TAK admin can, so pick its channel or use a new mission name. The test point result, the Start screen and "Send to TAK mission" all name the channel.

Each connection first tells the server which device it is (a hidden, already-stale "hello" with the phone's random device name, as every TAK client sends). Without it, TAK Server drops points addressed to a mission, and they appeared in ATAK only when something else made Data Sync refresh (fixed in 0.15.1). The app joins the mission through the server's mission service (port 8443, with the phone's certificate), creates it if the server has none by that name, and adds each point it sends, so points appear in ATAK's Data Sync as well as on the map. If the server refuses (for example a mission with a password, or a read-only account), the test point result and the Live line say why; points still reach ATAK devices that joined the mission. If the point doesn't show, check that the ATAK device is in the mission's channel. After sending, the app watches the connection for a few seconds and says if the server hung up, which usually means it didn't accept the phone's certificate or account.

**On a drive:** choose the spacing at Start: **update every** Off, 100 m, 250 m (default), 500 m or 1 km (0.19.0; before, it was a time interval, which piled dots on one spot whenever the vehicle stopped).
- **Live Markers (0.15.0):** each map layer (each SIM's Cell layer, plus Satellite while connected) is one marker that moves with the drive. Each time the vehicle has driven the spacing, it moves to the phone's position and shows the latest service: lost service or emergency-only shows as that; otherwise the median strength. While parked it's refreshed every 5 minutes. A marker fades 15 minutes after its last update, and a Satellite marker 1 minute after satellite ends, so finished drives leave the map.
- **Coverage line (0.21.0; replaces the Trail Points of 0.16.0):** behind each marker the phone draws the same colored line as the saved TAK files, redrawn longer at each update. No service, emergency only and red start a new color at once; a flip between green, yellow and orange shows only once it has lasted 150 m, and then starts where it began. The line breaks after 30 s without GPS. Each stretch is one TAK line (a CoT drawing line) sent again as it grows; a stretch drawn while the phone couldn't send (often a dead zone) is sent once it can. Tapping a stretch shows its coverage, length and when it was captured. The driver picks how long the line stays at Start (Keep the coverage line on TAK maps for: 15 min, 1 h, 12 h (default), 24 h or 7 days); the phone remembers the choice. The phone sets this for everyone: ATAK users can't change it on their own screens.
- **Problem Points:** losing service, falling to emergency only, or going onto satellite leaves one point where it happened, labeled with the time (e.g. "SIM 1 T-Mobile · No service 14:32"). It stays 12 hours, or as long as the line if that is longer. Only one per problem, however long it lasts.
- **Changes:** losing service, regaining it, or switching to satellite sends at once, at most once every 5 s per layer.
- **No signal:** while the phone can't send, nothing is replayed. When it can send again, one Catch-up Update marks where the gap began and how long each status lasted. It stays 12 hours, like a Problem Point.
- **How it looks:** coverage colors, as on every map (0.18.0). The line has no text on the map; the moving marker is labeled with the SIM and carrier (e.g. "SIM 1 T-Mobile"). They carry no driver, phone or vehicle names.
- **Status:** the status card and notification show "Live: sent 12 s ago", "Live: waiting for signal (4 min)" or "Live: off".

Replaying the first real drive (70 min, 30 s interval) sends about 130 messages, about 100 KB per hour. Before 0.15.0 each one was a new point that stayed 24 hours, so that drive left 130 dots on every ATAK map; now it leaves 11: two Live Markers, four Problem Points (2 no service, 2 onto satellite) and five Catch-up Updates. Each point is added to the mission once. With the coverage line (0.21.0, 250 m spacing) the same drive sends about 300 messages, about 400 KB per hour, and leaves 46 line stretches instead of the trail dots.

**The whole drive in Data Sync (0.16.0):** at Stop, when the Live Feed was on, the app uploads the drive's TAK data package (every SIM's map, plus speed tests; the same file as "Export: TAK data package") to the server and adds it to the mission. It appears in ATAK's Data Sync as one item named after the drive, and never fades. If the phone has no signal at Stop, the drive waits ("waiting to send to TAK" in the list) and is sent the next time the app opens and can reach the server. Any past drive can be sent, or sent again after a rename, from its menu: **Send to TAK mission (Data Sync)**; a drive sent again replaces its earlier copy in the mission. The drive's name is visible to everyone in the mission. The file on the server carries search words (SignalProbe, the date, each county), and a mission the app creates gets the description "Cell coverage from Signal Probe drive tests. Each file is one drive, named by date and county; line colors show coverage."

**Managing the Data Sync folder (0.22.0).** The drive test lead runs the folder (the TAK mission) from the phone: TAK at the top → **Manage Data Sync folder** (docs/adr/0013-the-phone-that-creates-the-folder-owns-it.md).

- **Creating it.** Driver phones no longer create the folder: if it's missing they say "Ask your drive test lead to set it up". The lead taps Manage Data Sync folder → **Create**. The server makes that phone the owner and the app keeps the owner key, in the phone's private storage.
- **On the owner's phone**, Manage shows the channel, the drives in the folder (by name and size), the live items, and how full it is, warning at 75% and 90%. It has three buttons:
  - **Clean up live items:** take Live Feed items out of the folder, either those added more than 7 days ago or all of them.
  - **Back up the folder:** the server's own zip of everything in it (files, points and settings), saved as `Downloads/SignalProbe/2026-12-15_<folder>_backup.zip`, then the share menu.
  - **Delete the folder…:** type its name to confirm; a backup is saved first. It is a normal delete: the server keeps its own copy and the files, so a TAK admin can bring it back. Deep deletes and expiry dates are left to the TAK admin.
- **On other phones**, Manage explains the two ways forward for a folder this phone doesn't own: back it up and start a fresh one from this phone, or have the TAK admin make this phone an owner (the screen shows the phone's ID). A phone the server already counts as an owner keeps that key the next time Manage is opened.
- **Drivers:** a drive in the folder has **Remove from TAK folder** in its menu. When a finished drive is posted, its own Live Feed items are taken out of the folder, since the whole drive replaces them; that keeps the folder from filling up.
- **For TAK admins:** by default TAK Server lets any member of a mission delete it. Turning on the server setting `MissionDeleteRequiresOwner` limits that to owners. The app itself only offers Delete on the owner's phone.
- Still to come (step 2): closing a folder (view-only) and reopening it, a second owner, and a QR code that moves drivers' phones to a new folder.

**Mission size:** every Live Feed point is added to the mission, and TAK Server allows 8,192 points per mission by default (its `missionUidLimit` setting). Replaying the first real drive (70 min, one SIM, 30 s interval) leaves 136 points (trail, markers, problem and catch-up points), about 120 an hour per SIM, so a mission reaches the limit after roughly 70 hours of one-SIM driving (half that with two SIMs); then new points still show on maps but are no longer added to the mission. The TAK admin can raise the limit or start a fresh mission. From 0.22.0 each drive's live items leave the folder when the whole drive is posted, and the lead can clean up the rest. The sign-in and certificate steps follow the standard TAK server sign-in service and are tested against a stand-in server, not yet against a real TAK server.

## Speed tests (0.12)

Measures how fast data moves on the **data SIM** (the one Android uses for mobile data): download, upload, and delay (latency) both idle and while the connection is busy. Design: [ADR 0009](../docs/adr/0009-users-choose-the-speed-test-server.md) and the glossary's Speed Test, Spot Test, Speed Profile and Data Budget.

**Set up once:** Signal Probe runs no server of its own. Set up a free test server (a Cloudflare Worker on your own free account, or a LibreSpeed server) with [`test-server/README.md`](../test-server/README.md), then put its `https://` address in **Settings** and tap **Check server**.

**On a drive:** at Start, turn on **Run speed tests**. The screen warns that tests use mobile data, and you choose a **Data Budget** for the drive (500 MB, 1, 2, 5 or 10 GB; 2 GB by default). Then:
- **Automatic tests** run once in each new area about 1 km across (an H3 resolution 8 cell, the size the FCC counts tests in), at least 2 minutes apart. Each is a Full test: 10 latency checks, then 8 seconds of download and 8 of upload over 3 connections at once, in 4 MB requests, with a latency check every 250 ms during each. The first second of each direction is ramp-up and left out of the speed.
- **Test here** (below Start/Stop while recording) runs a Spot Test where you are. **Standard** is the Full test (about 25 s). **Video Uplink** adds 30 seconds of steady upload on one connection, like a single video feed (about 55 s in all). A results screen shows the numbers and verdicts.
- Tests always go over **cellular**, even with Wi-Fi on. None run over **satellite**. With **no service** a test is recorded as a failure without using data.
- The status card shows the last result and the data used. The app warns at **80%** of the budget. When it's spent, automatic tests stop; **Test here** offers to raise it by 1 GB.

**Verdicts** (every test is judged against both Speed Profiles; the raw numbers are always kept):
| Speed Profile | Pass | Marginal | Fail |
|---|---|---|---|
| Standard | at least 5 Mbps down and 1 up on 4G; 7 and 1 on 5G (FCC minimums) | — | below that |
| Video Uplink | upload held at 9 Mbps or more with delay under load of 100 ms or less (1080p) | upload held at 4 Mbps or more (720p) | below 4 Mbps |

"Held" is the speed that 90% of the test's seconds reached, so one fast burst doesn't count as a steady feed.

**Data used:** depends on the connection. At 100 Mbps down and 20 up, a Full test moves about 120 MB.

**On the map:** since 0.13, every map export carries the speed tests as their own layers (see "How the map points look").

**Not yet:** the M-Lab choice for Spot Tests without a server of your own, speed results in the Drive Test Viewer (including its re-exports), and sending them over the Live Feed. Those are the next build steps.

## Satellite (T-Satellite and similar)

Satellite direct-to-cell does not use its own SIM: the regular T-Mobile SIM roams onto the satellite network. Each SIM is checked every second, and every check is recorded:

| Check | Needs | Shows as |
|---|---|---|
| Android's satellite flag | Android 15+ | `subs[].satellite.checks.androidFlag` |
| Network registration's satellite flag | Android 15+ | `subs[].satellite.checks.registrationFlag` |
| Android's carrier-satellite report: active, available here, services, signal level 0–4 | Android 17+ | `subs[].satellite.checks.carrierSatellite*` |
| Network name contains SpaceX / Starlink / T-Sat / Skylo / satellite | any | `subs[].satellite.checks.nameMatch` |

Rules learned from the first real drive (Samsung, Android 17):
- **Android's satellite flags come first.** When the phone says it is on a satellite network, that wins, even if other data says 5G. On the drive the flags matched the satellite network code (310 830) exactly.
- **5G is read from the network registration**, not from the signal report. The signal report froze for up to 35 minutes with the screen off and kept saying 5G while the phone was on satellite.
- Without the flags, a reading registered on 5G is not satellite.
- **Names count only on phones older than Android 15.** The SIM's own name is never used: the test phone named its T-Mobile SIM "T-Satellite". Layers are named for the home network (T-Mobile) instead.
- Satellite signal levels outside Android's 0–4 scale are recorded but treated as unknown.

**Frozen signal numbers.** When the signal report stops updating, the cell report (refreshed every 5 s) is used instead. Exports take whichever is newer. A number older than 30 seconds is not used, and the point shows "no fresh reading". Each point records `signalSource` and `signalAgeMs`.

Exports re-judge every reading with these rules, so drives recorded by older versions export correctly when exported again.

`device.json` also records each SIM's carrier satellite settings (every carrier setting that mentions satellite or NTN). Two phone-wide checks are also recorded: a satellite **data network** (`satelliteNetwork`, Android 15+) and whether the **satellite modem** is switched on (`satelliteModemEnabled`, Android 16+).

## Output files

- `device.json`: phone model, Android version, SIMs, hexagon library status
- `ticks.jsonl`: one line per second: GPS, per-SIM signal and service state, every visible cell
- `events.jsonl`: one line per modem update, refresh request, satellite change, data check, or speed test summary
- `speedtests.jsonl`: one line per speed test, when they're on: kind (automatic or Spot Test), time, start and end position, the data SIM's carrier, network and signal, server, idle and loaded latency, download and upload with per-second speeds, verdicts, whether it was in the FCC's counted hours (6 am to 10 pm), and the Data Budget used so far

Roughly 5–15 MB per hour on the phone, depending on how many cells are visible; the raw ZIP is about 20 times smaller.

## Build

```bash
./gradlew assembleDebug
```

Needs JDK 17+ and the Android SDK (platform 36). Output: `app/build/outputs/apk/debug/app-debug.apk`. Minimum Android 12.

### Signing

From 0.17.1, published builds are signed with the project's permanent key (certificate `CN=Signal Probe, O=Signal Probe`, SHA-256 `07:AF:2C:77:E1:99:9F:CD:B0:5B:E8:02:8D:54:52:1C:99:89:35:EB:E3:92:9D:97:73:F2:E2:38:7F:18:DB:01`). Android installs an update only over a copy signed with the same key, so every release must use it, and in-app updates depend on it.

The key file and its password are kept by the project owner, never in this repo (`.gitignore` blocks `*.p12`, `*.jks`, `*.keystore` and `keystore.properties`). To build a signed copy, put a `keystore.properties` file at `~/.signalprobe/keystore.properties`, or anywhere named by the `SIGNALPROBE_SIGNING` environment variable:

```properties
storeFile=/full/path/to/signalprobe-release.p12
storePassword=…
keyAlias=signalprobe
keyPassword=…
```

Without it the build falls back to Gradle's own debug key: fine for trying changes, but that APK can't update a published copy. Check which key an APK has with `apksigner verify --print-certs`. Copies installed before 0.17.1 used a temporary test key: export drives, uninstall, then install 0.17.1 once; updates work from then on.

### The coverage rules (`rules/`)

The rules that turn a recording into map points (Service Status, strength levels, Coverage Color, satellite detection, which signal reading is fresh, thinning) live once in `rules/`, a Kotlin Multiplatform module built for the app and as JavaScript for the Drive Test Viewer (`docs/adr/0005-one-copy-of-the-coverage-rules.md`). The app's exports and Live Feed call it; nothing in `app/` should decide how a point looks.

```bash
./gradlew :rules:allTests
```

Runs every rule test on both the JVM and Node.js (Node.js must be installed; the build uses it rather than downloading one). A made-up sample drive must give the same output, word for word, on both. To check a real drive the same way:

```bash
RUN_DIR=/path/to/20261203-145018 RULES_OUT=/tmp/rules-check ./gradlew :rules:allTests --rerun
```

then `jvm.json` and `js.json` in `RULES_OUT` must be identical. The viewer's JavaScript library is built with `./gradlew :rules:jsNodeProductionLibraryDistribution` (output in `rules/build/dist/js/productionLibrary/`).
