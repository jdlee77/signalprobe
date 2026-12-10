# Phase 1 Build Plan — Phone App, Viewer and TAK Live Feed

Terms in **bold** are defined in `CONTEXT.md`. Decisions behind the design are in `docs/adr/`.

## What "done" means for Phase 1

**Changed Dec 10, 2026:** automatic upload to ArcGIS Online is dropped from Phase 1 and from release 1.0 (milestones M5 and M6). The TAK Live Feed, the phone's exports and the Drive Test Viewer cover what it was for. See `docs/adr/0011-no-automatic-arcgis-upload.md`.

A driver can install the app on a test Android phone, press Start, pick Radios / Phone Placement, drive with the screen off through dead zones, press Stop, and then:

1. See every **Reading** from that Drive as colored points: live on the TAK map during the Drive (when the Live Feed is on), and the whole Drive in the Drive Test Viewer and as a TAK package posted to the mission at Stop, each point with a pop-up listing its values.
2. Export that Drive as a GeoJSON file from the phone (even offline) and drop it into CalTopo with the same colors.
3. Nothing is lost if the phone is in a dead zone for an hour, the app is swiped away, or the battery saver kicks in.

Not in Phase 1: Hex Summaries, the seasonal dashboard, Cradlepoint data, iPhone.

---

## How the work is ordered

Each milestone ends with something you can hold in your hand and test. You don't need to read code — your job at each checkpoint is to install the new version and drive or tap through it.

### M0 — Setup (mostly you, with step-by-step help from me)

| Task | Who | Why |
|---|---|---|
| Send me your phone list (model, Android version, carrier per SIM) | You | Decides what M1 can test, especially satellite |
| Create or pick a GitHub home | You / IT | So the code and these docs survive this workspace |
| Register an "app" in ArcGIS Online to get a **Client ID** | You (I'll give exact clicks) | Lets drivers sign in with their own named accounts. It is not a password, and it's safe to share with me |
| Create an ArcGIS group, e.g. "Drive Test – Internal" | You | Controls who can see raw Readings |
| Turn on "Install unknown apps" on one test phone | You | For sideloading test builds |
| Send the Cradlepoint API request + one-pager | You | Long lead time. Not needed until Phase 3 |
| Ask the records officer about retention | You | Not blocking |

### M1 — Signal Probe (a throwaway test app)

**Purpose:** before building the real thing, find out what *your* phones actually report. Everything uncertain from the research gets answered here:

- Does T-Mobile's Starlink service show up as a normal LTE cell with an RSRP? Does the phone flag it as satellite?
- On dual-SIM phones, how stale are the second SIM's numbers?
- How often does each phone's modem really refresh signal values, with the screen on and with it off?
- Does each phone report 5G SS-RSRP, RSRQ, SINR, band, and cell ID, or leave some blank?
- Does the hexagon library run on your phones?

**What it is:** one screen that dumps everything the phone reports, per Radio, every second, and saves it to a file. You drive one loop that includes a known weak spot (and, if you can, somewhere with satellite fallback), then send me the file.

**Outcome:** a short findings note. That note may adjust field choices below before M2.

### M2 — Logging core (no fancy screens yet)

- Start/Stop a **Drive**. Logging runs as a *foreground service*: the permanent notification that tells Android "don't kill this app."
- Every second, for each selected **Radio**, build one **Reading** with position, **Position Quality**, **Service Status**, **Signal Metric**, **Color Band**, **Signal Age**, **Link Type**, and both **Hex** IDs.
- A **Data Check** every 30 s, using Android's standard internet-check address.
- Discard Readings taken while the radio is switched off.
- Everything is written to a local database on the phone the moment it's created.
- **Automated tests** for the rules that must never be wrong: color thresholds, status rules, hex IDs at known coordinates, discarding radio-off Readings. These run on every change, so later edits can't quietly break them.

**Checkpoint:** drive 30 minutes with the screen off, including a dead zone. Readings keep coming the whole way, and none are missing in the dead zone.

### M3 — Driver screens

- **Start screen:** Radio checkboxes (pre-filled from last time), Phone Placement (required), Vehicle (pick from list, or Other + text), optional note.
- **Driving screen:** one large color tile per Radio (status + dBm), a Reading count, and an "N waiting to upload" count.
- **Notification** (screen-off mode) shows the same at a glance.
- **Optional spoken alerts** when status changes ("T-Mobile: no service", "FirstNet restored").
- **Settings:** keep screen awake vs. screen-off logging, alerts on/off.

**Checkpoint:** a driver who's never seen the app starts a Drive in under 15 seconds without help.

### M4 — GeoJSON export

- A "Share Drive" button produces a `.geojson` file of that Drive's Readings. Every value becomes a property, and `marker-color` holds the Color Band.
- Sent through Android's normal share menu (email, Drive, Teams, USB).

**Checkpoint:** import into CalTopo. Points appear in the right colors, and clicking one shows all values.

### M5 — ArcGIS connection (dropped Dec 10, 2026; see ADR 0011)

- Sign in with ArcGIS named accounts (sign-in is remembered, and works offline after the first time).
- **Upload queue:** when there's a connection, Readings go up in batches. Each Reading has a permanent unique ID, so a batch that's interrupted and resent never creates duplicates.
- The Drive record and **Vehicle** list sync too. The Vehicle list downloads to the phone so it works offline.
- Uploaded Readings are deleted from the phone after 30 days. Un-uploaded Readings are never deleted.

**Checkpoint:** do a Drive in airplane mode, turn airplane mode off, and watch the "waiting to upload" count drop to zero. The points appear in ArcGIS Online.

### M5b — Live Feed to TAK

- **Connect to TAK** screen: import the connection package the TAK admin sends (one account per phone), then **Send test point** to prove it works.
- During a Drive, one **Live Update** per SIM at the interval the driver picks at Start (Off, 15 s, 30 s, 1 min, 5 min; default 30 s), sent at once when Service Status or Link Type changes. After a dead zone, one **Catch-up Update** instead of a replay.
- Updates go to one open "Drive Test" mission that anyone on the TAK server can join, with no driver, phone or vehicle identity. Live points fade after 24 hours; at Stop, the Drive's full TAK package is posted to the mission (queued if there's no signal).
- Drivers don't need ATAK. See `docs/adr/0004-live-feed-direct-to-tak-server.md`.

**Checkpoint:** drive through a dead zone with the Live Feed on and watch coverage appear in the mission on another ATAK device, followed by one catch-up update.

### M6 — ArcGIS configuration (dropped Dec 10, 2026; see ADR 0011)

- **Readings** layer (points), **Drives** table, **Vehicles** table, all shared only to the internal group.
- Symbols drawn from the stored Color Band, so ArcGIS and CalTopo colors always match.
- Pop-up laid out as a readable table.
- An **Excluded** flag and reason on Drives, editable by admins only.
- I'll write this as a repeatable script plus written steps, so it can be rebuilt or copied to a test org.

### M7 — Field pilot

Three routes that stress different things:

1. **Urban:** a city center. Lots of cells, handoffs, and 5G.
2. **Highway:** an interstate stretch at speed. Tests hex spacing and logging every second.
3. **Rural/terrain:** Hwy 20 or a Coast Range route. Dead zones, Emergency Only, and satellite fallback.

Phase 1 is done when all three pass the "what done means" list at the top.

---

## Drive Test Viewer track (alongside M2–M7)

A single web page file, `DriveViewer.html`, opened in Edge or Chrome with nothing to install. It reads the **Drive Library** (a shared internal SharePoint or OneDrive folder of raw drive ZIPs) and stores nothing of its own; drive data never leaves the laptop. ArcGIS Online stays the shared record; the viewer is the analyst's tool next to it. The coverage rules exist once, shared with the app (`docs/adr/0005-one-copy-of-the-coverage-rules.md`).

- **V0 Shared rules:** move the rule code into a shared module built for Android and as JavaScript. **Checkpoint:** re-exporting "Home around town" gives the same result from both.
- **V1 One drive:**
  - a map with one layer per Map Layer
  - a linked signal timeline per SIM: strength, service status, satellite stretches, data checks, stale readings
  - full details for any second
  - re-export as GeoJSON, KMZ or a TAK package

  **Checkpoint:** a staff member explains a dead zone on a real drive in under 5 minutes.
- **V2 Quality control:**
  - **Quality Flags:** GPS worse than 20 m for over 10% of the drive; jumps over 100 mph; over 25% stale readings; Pocket/bag placement; drives under 5 minutes.
  - **Excluded Drive:** a note beside the drive's file, with a reason.

  **Checkpoint:** an excluded drive shows as excluded for everyone and drops out of hex maps.
- **V3 Hex view:**
  - **Hex Summaries** per carrier and Link Type at Road Hex or Town Hex size
  - median and worst 10%, with Low Confidence hatched
  - filters for months, seasons and Phone Placement
  - GeoJSON/CSV export

  **Checkpoint:** Hex Summaries of all drives open in ArcGIS.

Drives reach the Drive Library from the phone (Share raw data → OneDrive app). Most staff can view the folder; drive test leads can edit it, so only they can exclude drives. The viewer reads raw files from Signal Probe and from the full app. Background maps: free OpenStreetMap maps, plus Esri maps if an ArcGIS key is provided.

## Data layout (first draft. M1 may change it)

**Readings** (one row per Reading)

| Group | Fields |
|---|---|
| Identity | Reading ID, Drive ID, Source (Phone), Radio (carrier + SIM slot, or Satellite), Link Type |
| When/where | Time, latitude/longitude, speed, heading, position accuracy, positioning satellites used |
| Hex | Road Hex ID (res 10), Town Hex ID (res 11) |
| Network | Carrier name, carrier code, network type (LTE/5G/…), band, cell ID, tracking area |
| Signal | RSRP, RSRQ, SINR, RSSI, Signal Metric used, Signal Age (seconds) |
| Status | Service Status, Color Band, `marker-color` |
| Data Check | Success yes/no, response time (ms). Blank on Readings without a check |

**Drives:** Drive ID, driver (ArcGIS username), device model, app version, Vehicle, Phone Placement, Radios logged, start/end time, note, Excluded flag + reason.

**Vehicles:** unit number, agency, vehicle type, active yes/no.

---

## Things to know

- **ArcGIS Online storage costs credits.** Each phone with two Radios creates about 7,200 Readings per hour of driving, roughly 5–10 MB. At Esri's usual feature-storage rate (about 2.4 credits per 10 MB per month; check your org's agreement), 100 hours of driving is around 100–250 credits a month, and it grows as history builds up. Moving old raw data to PostgreSQL later (already in the long-term plan) solves this.
- **Battery:** GPS every second plus the radio is a heavy load. Plan on a car charger for every Drive.
- **Driver safety:** the screens are designed to be glanced at, not read. Spoken alerts are the main feedback while moving.
- **Building:** I write and build the app in this workspace and hand you an `.apk` file (the Android installer) at each checkpoint. You don't need Android Studio.

## Open items carried from planning

- Phone list (blocks M1)
- Whether the test phones are under device management (affects distribution after Phase 1)
- GitHub home (needed before M2 so nothing is lost)
- TAK server admin: open "Drive Test" mission (people who join can only view it; only drive phones add to it), one account and connection package per drive phone, optional automatic mission for chosen groups, about 1 MB per hour per phone allowed (needed before M5b)
- IT or SharePoint owner: internal "Drive Library" folder for raw drives (staff view, drive test leads edit); OneDrive app on drive phones
