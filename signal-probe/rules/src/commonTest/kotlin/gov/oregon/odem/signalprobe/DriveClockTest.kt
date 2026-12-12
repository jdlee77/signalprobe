package gov.oregon.odem.signalprobe

import kotlin.test.Test
import kotlin.test.assertEquals

class DriveClockTest {
    @Test fun winterDrivesAreInPacificStandardTime() {
        assertEquals("Captured Dec 3, 2026, 2:50 PM–2:57 PM PST",
            DriveClock.capturedLocal("2026-12-03T22:50:49.736Z", "2026-12-03T22:57:26.078Z"))
        assertEquals("2026-12-03 22:50:49–22:57:26 UTC",
            DriveClock.capturedUtc("2026-12-03T22:50:49.736Z", "2026-12-03T22:57:26.078Z"))
        assertEquals("2026-12-03", DriveClock.dateCaptured("2026-12-03T22:50:49.736Z"))
    }

    @Test fun summerDrivesAreInPacificDaylightTime() {
        assertEquals("Captured Jul 4, 2026, 9:05 AM PDT", DriveClock.capturedLocal("2026-07-04T16:05:00Z", null))
    }

    @Test fun theLocalDateCanBeTheDayBeforeTheUtcDate() {
        // 03:30 UTC on Dec 4 is 7:30 PM on Dec 3 in Oregon.
        assertEquals("2026-12-03", DriveClock.dateCaptured("2026-12-04T03:30:00Z"))
        assertEquals("Captured Dec 3, 2026, 7:30 PM–Dec 4, 2026, 12:10 AM PST",
            DriveClock.capturedLocal("2026-12-04T03:30:00Z", "2026-12-04T08:10:00Z"))
        assertEquals("2026-12-04 03:30:00–08:10:00 UTC", DriveClock.capturedUtc("2026-12-04T03:30:00Z", "2026-12-04T08:10:00Z"))
    }

    @Test fun daylightTimeChangesAtTwoInTheMorning() {
        // 2026: daylight time from Sunday Mar 8 to Sunday Nov 1.
        assertEquals("Captured Mar 8, 2026, 1:59 AM PST", DriveClock.capturedLocal("2026-03-08T09:59:00Z", null))
        assertEquals("Captured Mar 8, 2026, 3:00 AM PDT", DriveClock.capturedLocal("2026-03-08T10:00:00Z", null))
        assertEquals("Captured Nov 1, 2026, 1:59 AM PDT", DriveClock.capturedLocal("2026-11-01T08:59:00Z", null))
        assertEquals("Captured Nov 1, 2026, 1:00 AM PST", DriveClock.capturedLocal("2026-11-01T09:00:00Z", null))
    }

    @Test fun noTimeMeansNoText() {
        assertEquals("", DriveClock.capturedLocal(null, null))
        assertEquals("", DriveClock.capturedUtc("not a time", null))
        assertEquals("", DriveClock.dateCaptured(null))
    }
}
