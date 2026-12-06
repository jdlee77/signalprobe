# Drive Test Viewer: ready to use

`DriveViewer.html` is the Drive Test Viewer, built and ready to open. Download it, then double-click it to open it in Edge or Chrome. There is nothing to install. How to use it: [viewer/README.md](../viewer/README.md).

| | |
|---|---|
| Version | 0.9.2 |
| Built | Dec 6, 2026, from `main` at 969205a plus the 0.9.2 changes (no Oregon or ODEM text) |
| Checked | the viewer's smoke and hex-map tests passed on this build |

To download it from GitHub, open `DriveViewer.html` here and use **Download raw file** (the arrow button above the file).

This copy is replaced by hand each time the viewer changes: run `node viewer/build.mjs`, check it with `node viewer/test/smoke.mjs`, copy `viewer/dist/DriveViewer.html` here, and update the table above.

The page carries two open-source libraries inside it, whose licences are in `licenses/`: [Leaflet](https://leafletjs.com) 1.9.4 (BSD-2-Clause) and [h3-js](https://github.com/uber/h3-js) 4.5.0 (Apache-2.0).
