# Android app built on Android's own APIs, not ATAK, web, or iOS

Signal metrics (RSRP, RSRQ, SINR) are only readable through Android's telephony APIs: browsers can't read them, and iOS exposes them to no app. Esri's field apps (Field Maps, Survey123, QuickCapture) can't read them and accept no plug-ins that could. So the collector is a custom Android app. It was planned on Esri's ArcGIS Maps SDK for Kotlin, because a clean pipeline into an ArcGIS Online organization mattered more than live team awareness. The app ended up needing no map of its own, so it uses only Android's APIs; ArcGIS remains where its exports are meant to open. ADR 0007 later added an ATAK plugin alongside it.

## Considered Options

- **ATAK plugin** — strong fit, live sharing over a TAK server, and a signing path exists through the TAK Product Center. Set aside, not rejected: it remained the route if live shared awareness became the priority. When it did, the app connected to the TAK server directly instead (ADR 0004).
- **iPhone app** — can only log position, network type (LTE/5G), and data checks; no signal numbers. iPhone users are covered by vehicle Router data instead.
