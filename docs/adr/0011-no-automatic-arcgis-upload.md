# No automatic upload to ArcGIS Online

The Phase 1 plan had the app upload every Reading to ArcGIS Online by itself once back in coverage (milestones M5 and M6), with ArcGIS named-account sign-in, an upload queue and hosted layers. We dropped it from Phase 1 and from release 1.0 (Dec 10, 2026). Live awareness now comes from the TAK Live Feed (ADR 0004), whole Drives from the phone's exports and the TAK package posted to the mission at Stop, and analysis from the Drive Test Viewer reading the shared Drive Library folder. Building the upload would have meant ArcGIS sign-in on every phone, an organization app registration and hosted layers to maintain, for a team that already works in TAK and the viewer.

## Consequences

- The Drive Library folder stays the shared record of Drives, and Excluded Drives stay as notes beside each Drive's file (ADR 0006); there is no ArcGIS Drives table to fill from them.
- ArcGIS is still where the exports can be opened by hand: the GeoJSON and KMZ files carry every value as fields.
- If automatic upload is wanted later, M5 and M6 in `docs/phase-1-plan.md` still describe it.
