# Signal Probe — Glossary

The shared language for this project. Definitions only; how things are built lives elsewhere.

## Collection

**Drive**
One collection run, from pressing Start to pressing Stop. Records who drove and for which Agency, which device, which vehicle, when, which Radios were logged, the Phone Placement, and an optional note. Every Reading belongs to exactly one Drive. A Drive counts in Hex Summaries straight away whoever collected it; a drive test lead can make it an Excluded Drive.
_Not:_ "session", "trip", "run".

**Collection Profile**
An organization's settings for collecting, made by its admin and imported onto each phone like any TAK data package: which Agencies to offer, the Live Spacing, the Drive Test channel and mission to share coverage in, the Drive Intake to send raw Drives to, and the Test Server for Speed Tests. Each organization's setup is one Collection Profile among many. With none loaded, Signal Probe records and shows coverage on the phone only.

**Agency**
The organization a Drive was collected for (an emergency management office, a county sheriff, a fire district, ...), picked at Start from the Collection Profile's list or typed if missing. Kept on the Drive only; never on anything shared. Lets a drive test lead find or exclude one agency's Drives.

**Excluded Drive**
A Drive a drive test lead has marked as untrustworthy, with a reason (e.g. wrong Phone Placement, GPS drift). Its Readings are kept but left out of Hex Summaries. The mark is a note kept beside the Drive's file in the Drive Library, so everyone sees it; it records who made each change and when, and removing the exclusion reverses it.
_Not:_ "deleted".

**Quality Flag**
An automatic warning the Drive Test Viewer raises about a Drive that may be untrustworthy: Poor GPS, GPS jumps, Stale readings, Pocket/bag placement, or Short drive. A Quality Flag never excludes a Drive by itself; a drive test lead reads it and decides whether the Drive becomes an Excluded Drive.
_Not:_ "error", "rejection".

**Vehicle**
An entry in the organization's maintained list of vehicles (unit number, agency, vehicle type). A Drive names a Vehicle, or "Other / personal vehicle" with a free-text description (the usual choice on a Partner Drive). Links a vehicle's Phone Drives to its Router Drives.

**Router Drive**
The Drive that Router Readings belong to: one per router per calendar day, created automatically (no one presses Start).

**Reading**
One timestamped record of signal and position, from one Source and one Radio. On a map a Reading appears as a point; Cradlepoint calls it a "sample". All three refer to this.
_Not:_ "point", "sample", "measurement" (as a noun for the record).

**Source**
The kind of equipment that produced a Reading:
- **Phone** — handheld Android running Signal Probe, either the standalone app or the ATAK plugin. Both make the same Drives.
- **Router** — vehicle Cradlepoint, roof antenna.
- _(Future: **LMR** — land mobile radio logging equipment. Not built; reserved.)_
Readings from different Sources are never averaged together.

**Radio**
One independently measurable connection on a device, chosen by the driver at the start of each Drive:
- **Cellular** — one per SIM/eSIM subscription, identified by carrier and slot.
- **Satellite** — a direct-to-cell satellite link (e.g. T-Mobile/Starlink). Where the device exposes no signal numbers, only whether satellite mode is on. It may share a SIM with a Cellular Radio (T-Satellite rides on the T-Mobile SIM); it is still a separate Radio.
Positioning (GPS/GNSS) is _not_ a Radio; its quality is recorded on every Reading as Position Quality.
Wi-Fi and Bluetooth are out of scope.

**Link Type**
Whether a Reading's connection is **Terrestrial** (a tower) or **Satellite**. Terrestrial and Satellite Readings are never mixed on a map or in a Hex Summary.

**Phone Placement**
Where the phone sat during a Drive: **Dash mount**, **Seat/console**, **Pocket/bag**, or **External antenna**. Required at Start; Hex Summaries can be filtered by it.

**Position Quality**
How trustworthy a Reading's location is: reported accuracy and number of positioning satellites used.

**Data Check**
A small periodic test (every ~30 s) of whether data actually gets through, recording success and response time. Stored on the Reading taken at that moment.

**Speed Test**
A timed measurement of how fast data moves over the data SIM's cellular connection at one moment and place: download, upload, and latency while the connection is busy. A test that fails to connect or is cut off is a result, not a missing one; with no service it is recorded as a failure without trying. Only the data SIM is tested; comparing carriers takes one phone per carrier. No Speed Test runs over satellite. During a Drive, Speed Tests run automatically once in each new **Test Area** (an H3 resolution 8 cell, about 1 km across, the size the FCC counts speed tests in), never closer together than a set gap. Tests outside the FCC's counted hours (6 am to 10 pm local) still run and are marked.
_Not:_ "Data Check" (which only asks whether data gets through), "ping".

**Spot Test**
A Speed Test started by hand ("Test here") while stopped, for one place such as a launch site. It runs for the Speed Profile picked for it: a Video Uplink Spot Test adds a long steady upload to show whether a video feed would hold.

**Speed Profile**
What a Speed Test is judged against: the needs of one kind of user. **Standard** (web, email, maps, voice over data) passes at the federal minimum for the network type. **Video Uplink** (sending live video out, such as a drone pilot's feed) is Pass at 1080p video's needs, Marginal at 720p's, and Fail below. Every automatic Speed Test is judged against every Speed Profile; a Spot Test is run for one. The raw numbers are always kept, so a Speed Test can be judged again against a changed or new Speed Profile.
_Not:_ "Collection Profile" (an organization's settings), "mission".

**Test Server**
Where a Speed Test sends and receives its data: the user's or organization's own server (named in the Collection Profile or in the app's settings, and changeable by the user) or the free public M-Lab service, which is offered for Spot Tests only. With neither, no Speed Tests run. Every Speed Test records its Test Server.

**Test Method**
How a Speed Test moved its data: **Full test** (3 connections at once, the FCC pattern) on the user's own server, or **Short test (M-Lab)** (one 10-second connection). Results of different Test Methods are never mixed on a Hex map, because one connection reads slower than three on the same road.

**Data Budget**
The most cellular data Speed Tests may use on one Drive, set at Start after a warning that Speed Tests use data. When it is spent, automatic Speed Tests stop for the rest of the Drive, and a Spot Test asks whether to raise it.
_Not:_ a budget per mission or per day.

**Map Layer**
The Readings of one Source, one Radio and one Link Type, shown and switched on/off as a unit. A phone with two SIMs and T-Satellite on SIM 1 gives three Map Layers: SIM 1 Cellular, SIM 1 Satellite, SIM 2 Cellular. A Map Layer exists only if it has Readings. Exports always carry every Map Layer of a Drive.
_Not:_ "overlay" (that is what a map app calls an imported file).

**Speed Test Layer**
A Drive's Speed Tests judged against one Speed Profile, shown and switched on/off as a unit beside the Map Layers: "SIM 1 T-Mobile · Speed: Standard" and "… · Speed: Video Uplink". Automatic Speed Tests are in every Speed Test Layer; a Spot Test only in the one for the Speed Profile it was run for. Exports carry every Speed Test Layer of a Drive.

**Drive Library**
An organization's shared folder holding every Drive's raw data file, one per Drive, kept where its staff can reach it. The Drive Test Viewer reads it each time it opens and stores nothing of its own; the files are the record.
A Drive always stays on the phone that made it; when the Collection Profile names a Drive Intake, it is also sent there, and the organization copies it into its Drive Library. A Drive's raw file is never posted to the Drive Test channel, because it names who drove.

**Drive Intake**
Where a Collection Profile sends finished raw Drives: a TAK channel that collectors can send to but only the organization can read, or a drop location.

## Live

**Drive Test channel**
The TAK server group, named in the Collection Profile, that everyone collecting or watching an organization's coverage belongs to. The Drive Test mission lives in it, holding Live Updates and each finished Drive's coverage package. Everything posted there carries no driver, phone or Vehicle identity.
_Not:_ the place raw Drives go (see Drive Library).

**Folder Owner**
The phone that created the Drive Test mission, which alone can see what is in it, clean it up, back it up and delete it; normally the drive test lead's. The server makes the creating phone the owner, and the phone keeps the key that proves it. Drivers' phones are members: they add their own Drives and Live Updates, take their own Drives out, and never create the mission.
_Not:_ the TAK admin, who runs the server and can act on every mission.

**Shared File Name**
How a Drive's map files are named wherever others see them (the Drive Test mission, exports): its start date and time, the counties it went through, the driver's name for it, then "SignalProbe". The driver's name is in it, so it names the route, never people or addresses.
_Not:_ the raw Drive file's name, which has the start time to the second and the driver's name, but no counties.

**Live Feed**
Live Updates sent to the TAK server during a Drive, while the phone has a data connection. Serves two uses: watching dead zones being found as it happens, and building a coverage map others can see during and after the Drive. Each Radio is one Live Marker drawing its Coverage Line behind it, with Problem Points where it had trouble. The driver sets the Live Spacing at Start. Anyone on the TAK server may join the Drive Test mission to watch coverage being mapped, so Live Updates and shared packages carry no driver, phone or Vehicle identity. The standalone app uses its own TAK server account per phone; the ATAK plugin uses the ATAK user's existing connection. Either way, Live Updates are always anonymous. Live Markers fade 15 minutes after their last update, the Coverage Line after the time the driver chose, and Problem Points and Catch-up Updates after 12 hours or the trail's time if longer; at Stop, the Drive's full TAK data package is shared to the mission and becomes the lasting map.

**Coverage Line**
How a Drive is drawn for TAK maps (the KMZ, the TAK data package, the Live Feed and the ATAK plugin) and on the Drive Test Viewer's map: a line along the road, colored by coverage, one Stretch per color. Stretches of Strong, Fair or Weak shorter than 150 m join the Stretch before them, so a flickering signal doesn't stripe the road; Degraded, Emergency only and No Service Stretches are never merged, however short. The line breaks, rather than joining, where the GPS was lost for 30 seconds or a Satellite link ended. A Satellite layer's line is light blue and thinner, drawn on top, so over a black No Service Stretch it shows blue inside black. The TAK files carry the line alone, with no dots; tapping a Stretch shows its coverage, length and when it was captured (Pacific time and UTC). In the Live Feed the line grows as the vehicle drives: a flip between Strong, Fair and Weak shows only once it has lasted 150 m, and then starts where it began. Speed tests still show as their own points. The GeoJSON for CalTopo has no line and keeps a dot every 50 m and at every change of look.
_Not:_ Live Spacing (how often the Live Feed redraws it).

**Live Spacing**
How far the vehicle drives between a Radio's Live Updates, each one drawing its Coverage Line further: Off, 100 m, 250 m (default), 500 m or 1 km. Distance, not time, so a stopped vehicle doesn't keep sending. While parked, the Live Marker is still refreshed every 5 minutes so it doesn't fade.
_Avoid_: Live Feed interval (the earlier, time-based setting)

**Live Update**
One summary per Radio for one stretch of a Drive (one Live Spacing): the worst Service Status and typical strength across that stretch's Readings, at the vehicle's latest position. A change of Service Status or Link Type (lost service, back in service, onto satellite, roaming) sends a Live Update at once, without waiting for the distance.
_Not:_ a Reading (a Live Update summarizes many Readings).

**Live Marker**
One point per Radio on the TAK map that moves with the Drive: each Live Update moves it to the vehicle's position and recolors it for the latest service. It names no driver, phone or Vehicle.
_Not:_ a vehicle tracker (it exists only while the Radio is sending Live Updates, and fades soon after).

**Trail Point** (retired in app 0.21.0)
A dot the Live Feed used to leave at each Live Update's position. Replaced by the Coverage Line, which the driver chooses at Start how long to keep on TAK maps (15 minutes to 7 days; 12 hours by default).

**Problem Point**
A point left where a Radio lost service, fell to emergency only, or went onto satellite, labeled with the time. One per problem, however long it lasts; it stays after the Live Marker moves on.

**Catch-up Update**
The single Live Update sent when the phone can send again after it could not (a dead zone, or satellite without data). It describes the gap, e.g. "No service for 12 min, from A to B", rather than replaying the missed intervals.

## Signal status

**Service Status** — one of:
- **In Service** — connected to the Radio's own network.
- **Degraded** — In Service, but signal weaker than −115 dBm.
- **Emergency Only** — can reach 911 via another network, nothing else.
- **No Service** — no network at all.

Readings taken with the radio switched off (e.g. airplane mode) are discarded, not recorded as No Service.

**Satellite Fallback**
A place where a Cellular Radio has No Service but a Satellite Radio is available. The Cellular Reading still says No Service, even when the same SIM is connected through satellite; the Satellite Reading records the satellite link separately.
Satellite Readings appear on a map only where the device was actually connected to satellite. "Satellite available, not connected" is recorded but not shown.

**Signal Metric**
The number that sets a Reading's color: LTE RSRP, or 5G SS-RSRP when on 5G. Readings on 3G/2G get a fixed "legacy" color. Each Reading records which metric was used.

**Color Band**
The strength level of a Reading, from the Signal Metric and Service Status: Strong > −90 · Fair −90 to −105 · Weak −105 to −115 · Degraded < −115 · Emergency Only · No Service · Legacy network.
It is shown as color everywhere, on Hex maps and Reading maps alike: Green · Yellow · Orange · Red · Purple · Black · Grey.

**Coverage Color**
The color of a Reading on a Reading map: its Color Band. Every Cellular Reading's dot is the same size; a white center marks Roaming. A Satellite Reading is a dark blue ring whose thickness follows the satellite signal level. The carrier is not shown by color: it is named in the Map Layer and in the Reading's details.
_Avoid_: Network Color, Strength Size (the earlier scheme: color by carrier, size by strength; replaced, docs/adr/0010)

**Chosen Carrier**
The carrier the user names for a SIM at Start (T-Mobile, AT&T, FirstNet, Verizon, or any typed name), when the phone's own name is wrong or unhelpful. It names the SIM everywhere the drive is shown. The phone's own name is still recorded beside it. Drives recorded without a choice use the phone's name.

**Roaming**
A Cellular Reading taken on a network other than the SIM's own carrier's. A FirstNet SIM on AT&T is not Roaming.

**Reading map** / **Hex map**
A Reading map draws every Reading as a point (exports, a single Drive). A Hex map draws Hex Summaries. Each Map Layer of a Reading map is grouped by Color Band so the weak levels can be shown alone.

**Signal Age**
How old the signal value on a Reading is. The modem refreshes less often than we log (and a standby SIM may refresh rarely), so consecutive Readings can repeat one value.

## Location and aggregation

**Hex**
A fixed H3 hexagon cell. Every Reading carries its Hex ID at two sizes: **Road Hex** (H3 res 10, ~66 m edge, ~130 m across) and **Town Hex** (H3 res 11, ~25 m edge, ~50 m across). Same place → same Hex ID forever.

**Hex Summary**
Aggregated signal for one Hex, per Source, Radio/carrier, Link Type, and calendar month. Holds the **median** and **worst 10%** of the Signal Metric. Contains no times, people, or vehicles, so it may be shared outside the organization; raw Readings and Drives stay internal.

**Low Confidence**
A Hex Summary built from fewer than 5 Readings (counted after Reading Spacing) or fewer than 2 Drives.

**Reading Spacing**
The shortest distance between Readings counted on a Hex map. A Reading closer than this to its Radio's last counted one is left out, so a stop at a light or in traffic counts once, not once a second. Distance adds up only while the GPS says the vehicle is moving, so a parked phone's GPS wander doesn't count. A Reading where the service changed (to or from No Service, satellite, or another carrier's network) always counts, and so does the first Reading after driving into a new Hex, so every Hex driven through shows. The Drive's file keeps every Reading. Default 10 m; can be turned off.
_Not:_ "sample rate", "resampling", "decimation".

**Season**
A display grouping of months (default: Winter Dec–Feb, Spring Mar–May, Summer Jun–Aug, Fall Sep–Nov). Not stored; any grouping can be built from months.
