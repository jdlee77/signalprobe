# Signal Probe: Oregon cellular drive test

Tools for mapping cellular and satellite direct-to-cell coverage along Oregon roads, for emergency responders. Built for the Oregon Department of Emergency Management (ODEM) Statewide Interoperability program.

## What's here

| Folder / file | What it is |
|---|---|
| [`signal-probe/`](signal-probe/) | **Signal Probe**, the Android test app (milestone M1). It records every radio on the phone once a second with GPS, including T-Satellite, and exports map layers for SARTopo/CalTopo (GeoJSON), ATAK and Google Earth (KMZ), TAK data packages, and raw data. Its README covers install, field testing and exports. |
| [`sample-exports/`](sample-exports/) | Example export files built from **made-up** readings, for trying imports before a real drive. |
| [`docs/phase-1-plan.md`](docs/phase-1-plan.md) | The Phase 1 build plan, milestones M0–M7. |
| [`docs/adr/`](docs/adr/) | Decision records: why things are built the way they are. |
| [`CONTEXT.md`](CONTEXT.md) | The project glossary: what words like Drive, Reading, Map Layer, Network Color and Hex mean here. |

## How the maps read

Each drive exports one **map layer** per SIM, plus a **Satellite** layer when the phone used satellite.

- **Color** shows whose network carried the phone. It is a lighter shade when roaming, dark blue for satellite, and black for no service.
- **Dot size** shows signal strength.

See [`signal-probe/README.md`](signal-probe/README.md) for the full key.

## Build the app

```bash
cd signal-probe
./gradlew assembleDebug
```

Needs JDK 17+ and the Android SDK. Minimum Android 12.

## Credit

Created by [Jon Lee](https://jdlee77.github.io). MIT License (see [`LICENSE`](LICENSE)).
