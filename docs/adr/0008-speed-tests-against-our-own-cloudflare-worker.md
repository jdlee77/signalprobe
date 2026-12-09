---
status: superseded by ADR-0009
---

# Speed tests run against our own Cloudflare Worker

Speed Tests send and receive data through a small program (a Worker) on a Cloudflare account the project owns, not through a public speed-test service. Public services don't allow what a drive test needs: M-Lab limits automated clients to 4 tests a day, Ookla's app kit is a paid license with no public price, and neither Cloudflare's public speed test nor the FCC's test servers offer terms for use from another app. A Worker on the $5 paid plan carries no bandwidth charge, Cloudflare's developer terms allow serving large files from it, and there is no server to patch. Tests end at the nearest Cloudflare site, which no carrier runs, as ETSI's benchmarking guidance asks.

## Considered Options

- **M-Lab NDT7**: free and well documented, but 4 automated tests a day, and every result (with the phone's IP address) is published.
- **Ookla Speedtest SDK**: the best-known name; licence by quote only.
- **A rented server (about $4–5 a month)**: measures everything, including UDP loss and jitter, but needs updates, a certificate and a firewall. Kept for later if pilots move to UDP video (such as SRT) and need loss figures.

## Consequences

- The tests are web transfers (TCP), so they match RTMP-style video feeds but report no UDP packet loss.
- Uploads go as several requests of about 25 MB, because a Cloudflare request body is capped at 100 MB on the free and Pro domain plans.
- The Worker answers only requests carrying the app's key, with a per-phone rate limit; the key can be pulled from the app, so this deters abuse rather than preventing it. It keeps nothing: no results and no IP addresses. Results live only in the Drive file.
- Results depend on the endpoint, so a Speed Test records which endpoint it used; a Collection Profile can name another one.
