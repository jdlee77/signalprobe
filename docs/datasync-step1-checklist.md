# Data Sync control, step 1: test on a real TAK server

Signal Probe 0.22.0's folder controls have only been tested against a stand-in server. Try them on your TAK server before anyone relies on them. Use a **test folder**, never one with real drives in it. You need the lead's phone and a second phone (a driver), both with Signal Probe 0.22.0 and connected to the server, and ATAK on any device in the folder's channel.

For each step, note what happened. If something goes wrong, copy the message the app shows, or take a screenshot.

## Setup

1. On the lead's phone: TAK → type a new folder name, e.g. `SP-Test-1215`, and pick a channel → **Manage Data Sync folder**.
   - Expect: "Create the SP-Test-1215 folder?" Tap **Create**.
   - Expect: the Manage screen opens, showing "0 drives" and "0% full".
   - In ATAK: Data Sync shows SP-Test-1215, with the description "Cell coverage from Signal Probe drive tests…".
2. On the driver's phone: TAK → type the same folder name → **Test connection and send test point**.
   - Expect: success, and the test point appears in the folder in ATAK.
3. On the driver's phone: TAK → **Manage Data Sync folder**.
   - Expect: "This phone doesn't own SP-Test-1215", with the two ways forward and this phone's ID.
4. On the driver's phone, type a folder name that doesn't exist and send a test point.
   - Expect: "There is no … folder … Ask your drive test lead to set it up." Nothing new appears in ATAK's Data Sync.

## Drives and live items

5. On the driver's phone: start a short drive (5 to 10 minutes) with the Live Feed on, then stop.
   - Expect: in ATAK, the line grows during the drive.
   - Expect: after Stop, the finished drive appears in the folder.
   - Expect: in ATAK's Data Sync item list, the drive's live items (lines, markers) are gone from the folder.
6. On the driver's phone: open the drive's menu → **Remove from TAK folder** → Remove.
   - Expect: the drive disappears from the folder in ATAK.
   - Expect: the drive's line in the app no longer says "in TAK mission".
   - Send it again from the same menu, so the folder has a drive in it.
7. On the lead's phone: **Manage Data Sync folder**.
   - Expect: the drive is listed with its size.
   - Expect: the live item count is 0 or small.

## Cleanup, backup, delete

8. Start another drive on the driver's phone with the Live Feed on, and drive a few minutes so live items are in the folder.
   - While it is still recording, on the lead's phone: Manage → **Clean up live items** → **All**.
   - Expect: the count goes to 0, and ATAK's folder item list empties of live items.
   - Stop the drive afterwards (new items may appear during the drive; its finished file then replaces them).
9. Manage → **Back up the folder**.
   - Expect: a file `Downloads/SignalProbe/<today>_SP-Test-1215_backup.zip` and the share menu.
   - Send the file to a computer and open it: it should hold the drive's zip and a folder of points.
10. Manage → **Delete the folder…**.
    - Expect: the Delete button stays grey until the folder's name is typed exactly.
    - Delete it. Expect: a new backup is saved, then "SP-Test-1215 deleted".
    - Expect: the folder leaves ATAK's Data Sync.
11. On the driver's phone: send a test point to SP-Test-1215.
    - Expect: "There is no … folder … Ask your drive test lead".

## Optional (needs your TAK admin)

12. Ask the TAK admin to turn on `MissionDeleteRequiresOwner`.
13. Make a new test folder. Ask the TAK admin to make the driver's phone an owner of it, using the ID that step 3 showed.
    - On that phone, open Manage. Expect: the owner screen.

Report back what each step did, and I'll fix anything that misbehaves before step 2.
