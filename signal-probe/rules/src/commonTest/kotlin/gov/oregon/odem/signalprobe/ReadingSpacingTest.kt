package gov.oregon.odem.signalprobe

import kotlinx.serialization.json.JsonObject
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** Reading Spacing (CONTEXT.md, issue #14): what counts toward a hex once the vehicle stops or speeds up. */
class ReadingSpacingTest {
    private val home = mapOf(0 to "310260")
    private val reg = """"registrations":[{"domain":2,"transport":1,"accessTech":13,"registered":true}]"""

    /** About 1 m of latitude, in degrees. */
    private val m = 1.0 / 111_195

    /** Second [i] of a T-Mobile SIM, [north] meters up the road from the start, all in road hex "A". */
    private fun tick(i: Int, north: Double, mps: Double?, rsrp: Int? = -95, noService: Boolean = false, operator: String = "T-Mobile", road: String = "A"): JsonObject {
        val sub = if (noService) """{"slot":0,"carrier":"T-Mobile","service":{"state":1,"operator":"","operatorNumeric":""}}"""
        else """{"slot":0,"carrier":"T-Mobile","signal":{"ageMs":900,"parts":[{"rat":"LTE","rsrp":$rsrp,"rsrq":-10}]},""" +
            """"service":{"state":0,"operator":"$operator","operatorNumeric":"${if (operator == "T-Mobile") "310260" else "311480"}","roaming":${operator != "T-Mobile"},$reg},"display":{"networkType":13,"override":0}}"""
        val speed = if (mps == null) "" else ""","speedMps":$mps"""
        val time = "2026-12-04T18:${(i / 60).toString().padStart(2, '0')}:${(i % 60).toString().padStart(2, '0')}.000Z"
        return MapPoints.parse("""{"time":"$time","location":{"lat":${44.94 + north * m},"lon":-123.03,"accuracyM":4,"ageMs":300$speed},""" +
            """"hex":{"road":"$road","town":"${road}t"},"subs":[$sub]}""")!!
    }

    private fun readings(ticks: List<JsonObject>, spacing: Int): Int {
        val d = HexSummary.DriveTallies("a", null, HexSummary.tally(ticks, home))
        val q = HexSummary.Query(HexSummary.Size.ROAD, "T-Mobile", LinkType.CELL, null, setOf(HexSummary.NOT_RECORDED), false, spacing = spacing)
        return HexSummary.summarize(listOf(d), q).singleOrNull()?.readings ?: 0
    }

    @Test fun aStopCountsOnce() {
        // A minute parked at a light, GPS reporting zero speed.
        val parked = (0 until 60).map { tick(it, 0.0, 0.0) }
        assertEquals(60, readings(parked, 0))
        assertEquals(1, readings(parked, 10))
        assertEquals(1, readings(parked, 50))
    }

    @Test fun gpsWanderWhileParkedAddsNothing() {
        // The fix wanders 0-12 m back and forth, but the GPS says the car isn't moving.
        val wander = (0 until 60).map { tick(it, if (it % 2 == 0) 0.0 else 12.0, 0.3) }
        assertEquals(1, readings(wander, 10))
    }

    @Test fun highwaySpeedIsLeftAsRecorded() {
        // 60 mph is about 27 m a second: every second is past 5, 10 or 25 m; 50 m keeps every other one.
        val highway = (0 until 20).map { tick(it, it * 27.0, 27.0) }
        assertEquals(20, readings(highway, 10))
        assertEquals(20, readings(highway, 25))
        assertEquals(10, readings(highway, 50))
    }

    @Test fun slowDrivingIsThinnedByDistance() {
        // 5 mph is about 2.2 m a second: 10 m spacing keeps about one second in five.
        val slow = (0 until 50).map { tick(it, it * 2.2, 2.2) }
        val n = readings(slow, 10)
        assertTrue(n in 10..12, "kept $n")
    }

    @Test fun aServiceChangeWhileStoppedAlwaysCounts() {
        // Parked: signal, then 10 s of No Service, then signal again, then roaming on another network.
        val ticks = (0 until 10).map { tick(it, 0.0, 0.0) } +
            (10 until 20).map { tick(it, 0.0, 0.0, rsrp = null, noService = true) } +
            (20 until 30).map { tick(it, 0.0, 0.0) } +
            (30 until 40).map { tick(it, 0.0, 0.0, operator = "Verizon") }
        val d = HexSummary.DriveTallies("a", null, HexSummary.tally(ticks, home))
        val q = HexSummary.Query(HexSummary.Size.ROAD, "T-Mobile", LinkType.CELL, null, setOf(HexSummary.NOT_RECORDED), false, spacing = 10)
        val s = HexSummary.summarize(listOf(d), q).single()
        assertEquals(4, s.readings)      // first, lost service, back, another network
        assertEquals(1, s.noService)
        assertEquals(1, s.roaming)
    }

    @Test fun withoutAGpsSpeedTheDistanceStandsIn() {
        val parked = (0 until 30).map { tick(it, 0.0, null) }
        assertEquals(1, readings(parked, 10))
        val moving = (0 until 30).map { tick(it, it * 15.0, null) }
        assertEquals(30, readings(moving, 10))
    }

    @Test fun lowConfidenceCountsOnlyTheReadingsThatCount() {
        val parked = (0 until 60).map { tick(it, 0.0, 0.0) }
        val d = HexSummary.DriveTallies("a", null, HexSummary.tally(parked, home))
        val q = HexSummary.Query(HexSummary.Size.ROAD, "T-Mobile", LinkType.CELL, null, setOf(HexSummary.NOT_RECORDED), false,
            minReadings = 3, minDrives = 1, spacing = 10)
        assertTrue(HexSummary.summarize(listOf(d), q).single().lowConfidence)   // a long stop is one spot, not sixty
    }

    private fun hexReadings(ticks: List<JsonObject>, spacing: Int): Map<String, Int> {
        val d = HexSummary.DriveTallies("a", null, HexSummary.tally(ticks, home))
        val q = HexSummary.Query(HexSummary.Size.ROAD, "T-Mobile", LinkType.CELL, null, setOf(HexSummary.NOT_RECORDED), false, spacing = spacing)
        return HexSummary.summarize(listOf(d), q).associate { it.hex to it.readings }
    }

    @Test fun aHexOnlyClippedStillShows() {
        // 50 m spacing at 27 m a second counts every other second; second 3 alone is in hex "B".
        val ticks = (0 until 8).map { tick(it, it * 27.0, 27.0, road = if (it == 3) "B" else "A") }
        val n = hexReadings(ticks, 50)
        assertEquals(1, n["B"])            // second 3 counts as the first in B, though only 27 m on
        assertEquals(4, n["A"])            // A: 0, 2 (54 m), 4 (first back in A) and 6 (54 m after 4)
    }

    @Test fun gpsWanderAcrossAHexEdgeWhileParkedCountsOnce() {
        val ticks = (0 until 40).map { tick(it, if (it % 2 == 0) 0.0 else 8.0, 0.2, road = if (it % 2 == 0) "A" else "B") }
        val n = hexReadings(ticks, 10)
        assertEquals(1, n["A"])
        assertEquals(null, n["B"])         // never moved, so never "drove into" B
    }
}
