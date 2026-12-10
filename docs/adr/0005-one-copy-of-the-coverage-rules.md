# One copy of the coverage rules, shared by the app and the Drive Test Viewer

The rules that turn raw readings into what a map shows (Service Status, strength levels, Coverage Color (was Network Color), satellite detection, which signal reading is fresh) run in two places: the Android app, for its exports and Live Feed, and the Drive Test Viewer, a web page opened on a laptop. We keep a single copy, written in Kotlin and built both for Android and as JavaScript for the viewer, so a fix can never reach one and miss the other. The rules changed twice in the first week of real drives; two hand-kept copies would drift, and a spot could read "Weak" in ATAK and "Fair" in the viewer.

## Considered Options

- **A second copy in JavaScript, checked by shared test cases**: simpler build, but every rule change must be made twice.
- **Viewer shows only what the phone already decided (its map exports)**: no second copy, but loses the second-by-second detail and old drives never benefit from rule fixes.
