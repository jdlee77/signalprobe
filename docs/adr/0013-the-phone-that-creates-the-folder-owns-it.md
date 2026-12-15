# The phone that creates the Data Sync folder owns it; drivers never create it

The drive test lead manages the Drive Test mission (the Data Sync folder) from the Signal Probe app: what is in it, how full it is, cleanup, backup and delete (Dec 15, 2026). We read the TAK Server source to see what it allows. Three facts shaped the design:

- The phone that creates a mission is its owner, but only while it presents the key the server returns at creation. Before 0.22.0 the app threw that key away.
- Before 0.22.0 any driver's phone created the mission when it was missing, so whichever phone posted first became its owner.
- By default any member can delete a whole mission (unless the TAK admin turns on `MissionDeleteRequiresOwner`). There is no lock; the nearest thing is making members view-only.

So the lead's phone creates the mission and keeps the owner key in its private storage. Only a phone holding a key sees the management controls. Driver phones never create a mission: a missing one says to ask the drive test lead.

We considered a plain "Manage" switch any phone could turn on, relying on the server to refuse what a phone may not do. We rejected it because the server would let any member delete the mission.

## Consequences

- Missions made before 0.22.0 have no saved key. The lead either backs one up and starts a fresh mission, or has the TAK admin make the lead's phone an owner. The app keeps the key of a phone the server already counts as an owner.
- If the lead's phone is lost, only the TAK admin can manage the mission until a second owner exists (planned for step 2).
- Missions are created with `defaultRole=MISSION_SUBSCRIBER`, which the server needs before an owner can change a member's role (step 2: view-only close-out, second owner).
- Deleting is the server's normal delete, after the app saves a backup: the server keeps its own copy and the files. Deep deletes and expiry dates (which deep-delete with no backup) are left to the TAK admin.
- Each finished Drive takes its own Live Feed items out of the mission when it is posted, so missions stay well under the server's default limit of 8,192 points.
