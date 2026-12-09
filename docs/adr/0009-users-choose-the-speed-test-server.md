# Users choose the speed-test server; the project runs none

Signal Probe is open to the public, so the project pays for no server that strangers' tests would run against (this replaces ADR 0008). Each user or organization picks a **Test Server**: a LibreSpeed-compatible server of their own, set in the Collection Profile or in the app's settings, or the free M-Lab service. LibreSpeed is open source and starts with one command; the project also publishes a Cloudflare Worker that speaks the same protocol and can run on Cloudflare's free plan, with setup guides for both. M-Lab's rules allow 40 tests a day that a person starts but only 4 automatic ones, so M-Lab is offered for Spot Tests only, and automatic Speed Tests during a Drive need the user's own server.

## Considered Options

- **A server the project pays for (ADR 0008)**: simplest for users, but the cost grows with every stranger who installs the app.
- **Our own protocol**: no existing servers would speak it.
- **Several server kinds (LibreSpeed, OpenSpeedTest, iperf3)**: more choice, but separate code for each in the app.
- **M-Lab for automatic tests too**: 4 a day maps nothing.

## Consequences

- With no Test Server and no M-Lab choice, the app runs no Speed Tests; Data Checks continue.
- The app adds what LibreSpeed doesn't: 3 connections at once, the 30-second steady upload, and latency checks during the transfer. A **Check server** button tests the address before a Drive.
- Choosing M-Lab shows a notice that M-Lab publishes every result, with the phone's IP address. An M-Lab test is a single 10-second connection, so its results are marked "Short test (M-Lab)", including Video Uplink Spot Tests, which can't show whether a feed holds for 30 seconds.
- Single-connection results read slower than 3-connection ones on the same road, so the Hex map never mixes Test Methods; Full tests show by default.
- Every Speed Test records its Test Server and Test Method.
