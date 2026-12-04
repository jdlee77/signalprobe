package gov.oregon.odem.signalprobe

import kotlinx.serialization.json.JsonObject
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

class QualityCheckTest {
    private val home = mapOf(0 to "310260")

    /**
     * A made-up one-SIM T-Mobile drive heading east at about 45 mph, one tick per second.
     * [tweak] can change any second's GPS accuracy, position, signal age or service.
     */
    private fun drive(seconds: Int, tweak: (Int, Tick) -> Unit = { _, _ -> }): List<JsonObject> = (0 until seconds).map { s ->
        val t = Tick(lon = -123.03 + s * 0.00026)
        tweak(s, t)
        val sub = if (t.noService) """{"slot":0,"carrier":"T-Mobile","service":{"state":1,"operator":"","operatorNumeric":""}}"""
            else """{"slot":0,"carrier":"T-Mobile","signal":{"ageMs":${t.signalAgeMs},"parts":[{"rat":"LTE","rsrp":-95,"rsrq":-10}]},""" +
                """"service":{"state":0,"operator":"T-Mobile","operatorNumeric":"310260","roaming":false,""" +
                """"registrations":[{"domain":2,"transport":1,"accessTech":13,"registered":true}]},"display":{"networkType":13,"override":0}}"""
        val time = "2026-12-04T18:${two(s / 60)}:${two(s % 60)}.000Z"
        MapPoints.parse("""{"time":"$time","location":{"lat":44.94,"lon":${t.lon},"accuracyM":${t.accuracyM},"ageMs":300},"subs":[$sub]}""")!!
    }

    class Tick(var lon: Double, var accuracyM: Double = 4.0, var signalAgeMs: Int = 900, var noService: Boolean = false)

    private fun two(n: Int) = n.toString().padStart(2, '0')

    private fun meta(placement: String?) = MapPoints.parse(if (placement == null) """{"name":"Test"}""" else """{"name":"Test","placement":"$placement"}""")

    private fun codes(r: QualityCheck.Result) = r.flags.map { it.flag }

    @Test fun aCleanDriveRaisesNoFlags() {
        val r = QualityCheck.check(drive(600), meta("Dash mount"), home)
        assertEquals(emptyList(), codes(r))
        assertEquals(PhonePlacement.DASH_MOUNT, r.placement)
        assertEquals(600, r.seconds)
    }

    @Test fun underFiveMinutesIsShort() {
        val r = QualityCheck.check(drive(120), meta("Dash mount"), home)
        assertEquals(listOf(QualityCheck.Flag.SHORT), codes(r))
        assertEquals("Only 2 min long; under 5 minutes.", r.flags[0].detail)
        assertEquals(listOf<QualityCheck.Flag>(), codes(QualityCheck.check(drive(300), meta("Dash mount"), home)))
    }

    @Test fun pocketOrBagIsFlagged() {
        assertEquals(listOf(QualityCheck.Flag.POCKET_BAG), codes(QualityCheck.check(drive(600), meta("Pocket/bag"), home)))
    }

    @Test fun aDriveWithoutPlacementIsNotFlaggedForIt() {
        val r = QualityCheck.check(drive(600), meta(null), home)
        assertNull(r.placement)
        assertEquals(emptyList(), codes(r))
    }

    @Test fun poorGpsOverTenPercent() {
        val bad = QualityCheck.check(drive(600) { s, t -> if (s in 100 until 190) t.accuracyM = 35.0 }, meta("Dash mount"), home)
        assertEquals(listOf(QualityCheck.Flag.POOR_GPS), codes(bad))
        assertEquals("GPS was worse than 20 m, or missing, for 15% of the drive.", bad.flags[0].detail)
        assertEquals(100, bad.flags[0].firstIndex)
        val fine = QualityCheck.check(drive(600) { s, t -> if (s in 100 until 160) t.accuracyM = 35.0 }, meta("Dash mount"), home)
        assertEquals(emptyList(), codes(fine))   // exactly 10% is not over 10%
    }

    @Test fun aJumpFasterThan100MphIsFlagged() {
        // From second 200 on, the position is 1 km further east: one jump at second 200.
        val r = QualityCheck.check(drive(600) { s, t -> if (s >= 200) t.lon += 0.0127 }, meta("Dash mount"), home)
        assertEquals(listOf(QualityCheck.Flag.GPS_JUMPS), codes(r))
        assertEquals("The position jumped faster than 100 mph once.", r.flags[0].detail)
        assertEquals(200, r.flags[0].firstIndex)
        assertEquals(1, r.jumps)
    }

    @Test fun staleReadingsCountOnlyInServiceTime() {
        // 180 stale seconds out of 500 in service (100 seconds have no service): 36%.
        val r = QualityCheck.check(drive(600) { s, t ->
            if (s in 0 until 100) t.noService = true
            if (s in 300 until 480) t.signalAgeMs = 60_000
        }, meta("Dash mount"), home)
        assertEquals(listOf(QualityCheck.Flag.STALE), codes(r))
        assertEquals("No fresh signal numbers while in service: SIM 1 T-Mobile 36% of the time.", r.flags[0].detail)
        assertEquals(300, r.flags[0].firstIndex)
        // 120 of 500 is 24%: under the limit.
        val fine = QualityCheck.check(drive(600) { s, t ->
            if (s in 0 until 100) t.noService = true
            if (s in 300 until 420) t.signalAgeMs = 60_000
        }, meta("Dash mount"), home)
        assertTrue(QualityCheck.Flag.STALE !in codes(fine))
    }

    @Test fun placementNamesMatchTheGlossary() {
        assertEquals(listOf("Dash mount", "Seat/console", "Pocket/bag", "External antenna"), PhonePlacement.entries.map { it.label })
        assertEquals(PhonePlacement.POCKET_BAG, PhonePlacement.of(" pocket/bag "))
        assertNull(PhonePlacement.of("glovebox"))
    }

    @Test fun recordedTimesWithAnOffsetRead() {
        assertEquals(QualityCheck.timeMs("2026-12-04T18:00:00Z"), QualityCheck.timeMs("2026-12-04T10:00:00.000-08:00"))
    }
}
