# Shared map files are named date first, with counties

Every Drive's map files (the TAK data package posted to Data Sync, and the KMZ and GeoJSON exports) are named `<date>_<time>_<counties>_<drive name>_SignalProbe`, for example `2026-12-03_1450_Lewis-WA_Home-around-town_SignalProbe.zip`. All of an organization's Drives go into one standing Data Sync mission, `Drive-Test-Coverage` unless the Collection Profile names another (Dec 12, 2026).

We chose this because Data Sync lists a mission's files by name and phones cut long names off at the end. The date and time come first, so the list sorts by when the Drive was made and the part people scan for is always visible. The counties come next because people look for coverage by place ("what do we have in Linn County?"), and a driver's name for a Drive often doesn't say where it was. "SignalProbe" is last, so a file still says where it came from once it is copied out of the mission.

We considered one mission per county or region (easier to browse, but a Drive crossing a county line would belong in two, and drivers would have to pick), and a mission per event (kept possible: an organization can name an event mission in its Collection Profile).

## Consequences

- Counties are worked out on the phone with no connection, from county outlines built into the shared rules (`rules/.../CountyShapes.kt`, made by `rules/tools/make_counties.py` from the US Census Bureau's public-domain boundaries): Oregon, Washington and Idaho, plus the California and Nevada counties near Oregon. Counties outside Oregon carry their state ("Clark-WA"). A county counts once the Drive has gone 1 km in it; more than three are shortened to the first three and "and-N-more". A Drive outside every built-in county has no county in its name.
- The driver's name for a Drive is in a file everyone in the mission sees, so the Start screen warns: name the route, not people or addresses.
- The raw Drive file is named date first too, but to the second and without counties or "SignalProbe": `2026-12-03_145018_Home-around-town.zip`. The Drive Test Viewer reads the Drive's start time from it, and still reads the older `SignalProbe-<name>-<yyyyMMdd-HHmmss>.zip` names.
- Inside TAK the Drive is named the same way, readably ("2026-12-03 1450 Lewis-WA Home around town"), and each layer starts with the date and time ("2026-12-03 1450 · SIM 1 T-Mobile · Cell"), so many Drives' layers stand apart in ATAK's lists. The file on the server carries search words: SignalProbe, the date, and each county. A mission Signal Probe creates is described as "Cell coverage from Signal Probe drive tests. Each file is one drive, named by date and county; line colors show coverage."
- The TAK package's id still comes from the Drive's start time, so a Drive sent again under the new name replaces its earlier copy in TAK.
- Mission names have no spaces: TAK server tools refuse them. Phones set up before this keep the mission name they have.
- Changing the pattern later leaves a mission with files named both ways, so it should stay stable.
