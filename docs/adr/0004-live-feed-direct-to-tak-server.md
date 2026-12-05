# Live Feed connects to the TAK server directly, not through an ATAK plugin

When live sharing became a goal, the ATAK plugin set aside in ADR 0001 was the obvious route. We chose instead to have the collector app connect to the TAK server itself, with its own account per phone, set up by importing the TAK connection data package admins already make. It works whether or not ATAK is open on the drive phone, avoids TAK.gov plugin signing for every ATAK version, and lets each phone be cut off on its own if lost. Plain ATAK cannot pass another app's points on to the server, so routing through ATAK would have required the plugin. This still holds for the standalone app; ADR 0007 adds a generic ATAK plugin, which uses the ATAK user's own connection instead.

## Considered Options

- **ATAK plugin**: reuses the driver's existing ATAK connection, but needs a signed plugin per ATAK release and ATAK running throughout the Drive.
- **Posting a map file to the mission every few minutes**: simple, but cannot send at once when service changes, which is the moment watchers care about.

## Consequences

Coverage shared on the TAK server carries no driver, phone or vehicle identity, so anyone on the server can watch it; the server's own account records still show which phone sent it. There is no live vehicle marker.
