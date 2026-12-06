# A generic ATAK plugin, alongside the standalone app

ADRs 0001 and 0004 set an ATAK plugin aside to avoid TAK.gov signing for every ATAK release and to keep recording independent of ATAK. We now build one anyway, because the goal widened from one team's drive testers to anyone in the TAK ecosystem, and most of those people already run ATAK and won't install a separate app. The plugin is generic and goes through the TAK Product Center's signing pipeline. Nothing specific to one organization is built in: an organization's server, mission, Agency list, Live Feed interval and Drive Intake come from a Collection Profile it imports. With no profile, the plugin records and shows coverage on the phone only. It reaches the TAK server through the ATAK user's existing connection, so no per-phone accounts are needed. The standalone app stays and shares one core with the plugin, for people without ATAK and for recording that must survive ATAK closing.

## Considered Options

- **Replace the app with the plugin**: one thing to maintain, but recording would stop whenever ATAK closes, and drive testing would depend on every ATAK release being signed in time.
- **Thin plugin that only displays the app's coverage**: cannot let ATAK users collect without installing the app.
- **One organization's setup built into the plugin**: simpler for that organization, but it puts its details in a public build meant for everyone.

## Consequences

- ATAK loads a plugin only if it was built for that exact ATAK version, so each release of ATAK-CIV needs a new signed build. We support the current Play Store version and the one before it.
- TAK.gov builds and signs the plugin from uploaded source. The account is personal, a second trusted person has upload access, and an automated upload at least monthly keeps it from being suspended after 30 days without activity.
- The plugin runs inside ATAK and has only ATAK's permissions. Play Store ATAK-CIV lists Phone access, which is needed to read SIM and carrier details.
- If ATAK closes mid-Drive, the Drive ends there; auto-save keeps what was recorded.
- On Android older than 12, the plugin installs but says it needs Android 12 and records nothing.
- Shared coverage stays anonymous; ATAK already shows team positions and callsigns separately.
- The Drive Test Viewer becomes generic too, with any one organization's defaults taken out.
