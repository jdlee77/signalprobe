package gov.oregon.odem.signalprobe

import kotlinx.serialization.json.JsonObject
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class HexSummaryTest {
    private val home = mapOf(0 to "310260")
    private val reg = """"registrations":[{"domain":2,"transport":1,"accessTech":13,"registered":true}]"""

    /** One second for a T-Mobile SIM in road hex [road] (town hex [road] + "t"). */
    private fun tick(time: String, road: String, rsrp: Int?, ageMs: Int = 900, noService: Boolean = false, roaming: Boolean = false, gps: Boolean = true): JsonObject {
        val sub = when {
            noService -> """{"slot":0,"carrier":"T-Mobile","service":{"state":1,"operator":"","operatorNumeric":""}}"""
            else -> """{"slot":0,"carrier":"T-Mobile","signal":{"ageMs":$ageMs,"parts":[{"rat":"LTE","rsrp":$rsrp,"rsrq":-10}]},""" +
                """"service":{"state":0,"operator":"${if (roaming) "Verizon" else "T-Mobile"}","operatorNumeric":"${if (roaming) "311480" else "310260"}","roaming":$roaming,$reg},"display":{"networkType":13,"override":0}}"""
        }
        val loc = if (gps) """"location":{"lat":44.94,"lon":-123.03,"accuracyM":4,"ageMs":300},""" else ""
        return MapPoints.parse("""{"time":"$time",$loc"hex":{"road":"$road","town":"${road}t"},"subs":[$sub]}""")!!
    }

    private fun drive(id: String, placement: String?, vararg ticks: JsonObject) =
        HexSummary.DriveTallies(id, placement, HexSummary.tally(ticks.toList(), home))

    private fun query(months: Set<String>? = null, placements: Set<String> = setOf("Dash mount", HexSummary.NOT_RECORDED), stale: Boolean = false) =
        HexSummary.Query(HexSummary.Size.ROAD, "T-Mobile", LinkType.CELL, months, placements, stale, spacing = 0)

    @Test fun medianAndWorstTenPercentAreNearestRank() {
        val values = listOf(-80, -85, -90, -95, -100, -105, -110, -115, -120, -125)
        val d = drive("a", null, *values.mapIndexed { i, v -> tick("2026-12-04T18:00:0$i.000Z", "A", v) }.toTypedArray())
        val s = HexSummary.summarize(listOf(d), query()).single()
        assertEquals(10, s.readings)
        assertEquals(-105, s.median)     // 5th worst of 10
        assertEquals(-125, s.worst10)    // the worst 1 of 10
        assertEquals("Fair, -105 dBm", HexSummary.look(s.median, LinkType.CELL).second)
    }

    @Test fun satelliteHexesAreShadedByLevelAndCyanWithoutOne() {   // issue #15
        assertEquals("#7FA8E0", HexSummary.look(0, LinkType.SATELLITE).first)
        assertEquals("#1A3A8F" to "Satellite level 4 of 4 (great)", HexSummary.look(4, LinkType.SATELLITE))
        assertEquals("#00E5FF" to "No satellite level reported", HexSummary.look(null, LinkType.SATELLITE))
        assertEquals("#9E9E9E", HexSummary.look(null, LinkType.CELL).first)   // cellular hexes unchanged
        assertEquals((0..4).map { MapStyle.satelliteHex(it) }.toSet().size, 5)
    }

    @Test fun noServiceCountsAsTheWorstValue() {
        val ticks = (0 until 3).map { tick("2026-12-04T18:00:0$it.000Z", "A", -85) } +
            (3 until 6).map { tick("2026-12-04T18:00:0$it.000Z", "A", null, noService = true) }
        val s = HexSummary.summarize(listOf(drive("a", null, *ticks.toTypedArray())), query()).single()
        assertEquals(HexSummary.NO_SERVICE, s.median)   // half the seconds had no service
        assertEquals("No service" to "#000000", HexSummary.look(s.median, LinkType.CELL).let { it.second to it.first })
        assertEquals(50, HexSummary.share(s.noService, s.readings))
    }

    @Test fun staleNumbersAreLeftOutUnlessAskedFor() {
        val ticks = listOf(tick("2026-12-04T18:00:00.000Z", "A", -110)) +
            (1 until 4).map { tick("2026-12-04T18:00:0$it.000Z", "A", -80, ageMs = 600_000) }
        val d = drive("a", null, *ticks.toTypedArray())
        val without = HexSummary.summarize(listOf(d), query()).single()
        assertEquals(3, without.stale)
        assertEquals(1, without.values)
        assertEquals(-110, without.median)
        val with = HexSummary.summarize(listOf(d), query(stale = true)).single()
        assertEquals(4, with.values)
        assertEquals(-80, with.median)
    }

    @Test fun lowConfidenceUnderFiveReadingsOrTwoDrives() {
        val five = (0 until 5).map { tick("2026-12-04T18:00:0$it.000Z", "A", -90) }.toTypedArray()
        val one = HexSummary.summarize(listOf(drive("a", null, *five)), query()).single()
        assertTrue(one.lowConfidence)   // one drive
        val two = HexSummary.summarize(listOf(drive("a", null, *five), drive("b", "Dash mount", tick("2026-12-05T18:00:00.000Z", "A", -90))), query()).single()
        assertEquals(2, two.drives)
        assertFalse(two.lowConfidence)
        // After a disaster one drive may be all there is: the thresholds can be lowered.
        val oneDriveOk = HexSummary.Query(HexSummary.Size.ROAD, "T-Mobile", LinkType.CELL, null, setOf(HexSummary.NOT_RECORDED), false, minReadings = 3, minDrives = 1, spacing = 0)
        assertFalse(HexSummary.summarize(listOf(drive("a", null, *five)), oneDriveOk).single().lowConfidence)
        val two2 = HexSummary.summarize(listOf(drive("a", null, *five.take(2).toTypedArray())), oneDriveOk).single()
        assertTrue(two2.lowConfidence)   // 2 readings, under 3
    }

    @Test fun filtersByMonthAndPlacement() {
        val dec = drive("a", null, tick("2026-12-04T18:00:00.000Z", "A", -90))
        val jan = drive("b", "Dash mount", tick("2027-01-04T18:00:00.000Z", "A", -110))
        val bag = drive("c", "Pocket/bag", tick("2027-01-05T18:00:00.000Z", "A", -125))
        val all = listOf(dec, jan, bag)
        assertEquals(2, HexSummary.summarize(all, query()).single().readings)             // Pocket/bag left out
        assertEquals(-110, HexSummary.summarize(all, query(months = setOf("2027-01"))).single().median)
        assertEquals(-125, HexSummary.summarize(all, query(placements = setOf("Pocket/bag"))).single().median)
    }

    @Test fun secondsWithoutGpsOrHexAreLeftOut() {
        val d = drive("a", null, tick("2026-12-04T18:00:00.000Z", "A", -90, gps = false), tick("2026-12-04T18:00:01.000Z", "A", -90))
        assertEquals(1, HexSummary.summarize(listOf(d), query()).single().readings)
    }

    @Test fun bothHexSizesAreCounted() {
        val d = drive("a", null, tick("2026-12-04T18:00:00.000Z", "A", -90))
        val town = HexSummary.summarize(listOf(d), HexSummary.Query(HexSummary.Size.TOWN, "T-Mobile", LinkType.CELL, null, setOf(HexSummary.NOT_RECORDED), false, spacing = 0))
        assertEquals("At", town.single().hex)
    }

    @Test fun roamingIsCountedUnderTheSimsCarrier() {
        val d = drive("a", null, tick("2026-12-04T18:00:00.000Z", "A", -90, roaming = true), tick("2026-12-04T18:00:01.000Z", "A", -90))
        val s = HexSummary.summarize(listOf(d), query()).single()
        assertEquals(2, s.readings)
        assertEquals(50, HexSummary.share(s.roaming, s.readings))
    }

    @Test fun countsSurviveBeingKept() {
        val d = HexSummary.tally(listOf(
            tick("2026-12-04T18:00:00.000Z", "A", -90), tick("2026-12-04T18:00:01.000Z", "A", -80, ageMs = 600_000),
            tick("2026-12-04T18:00:02.000Z", "B", null, noService = true)), home)
        val back = HexSummary.decode(HexSummary.encode(d))
        assertEquals(HexSummary.encode(d), HexSummary.encode(back))
        assertEquals(4 * HexSummary.SPACINGS.size, back.size)   // two hexes, two sizes, every Reading Spacing
    }

    @Test fun exportHasOneRowPerHexCarrierLinkMonthAndPlacement() {
        val a = drive("a", null, tick("2026-12-04T18:00:00.000Z", "A", -90), tick("2027-01-04T18:00:00.000Z", "A", -95))
        val b = drive("b", "Dash mount", tick("2026-12-05T18:00:00.000Z", "A", -100))
        val rows = HexSummary.exportRows(listOf(a, b), HexSummary.Size.ROAD, spacing = 0)
        assertEquals(listOf("2026-12 Dash mount", "2026-12 Not recorded", "2027-01 Not recorded"), rows.map { "${it.key.month} ${it.placement}" })
        val values = HexSummary.exportValues(rows[0])
        assertEquals(HexSummary.EXPORT_COLUMNS.size, values.size)
        assertEquals(listOf<Any?>("A", "road", "Phone", "T-Mobile", "Terrestrial", "2026-12", "Dash mount", 1, 1, true, -100, -100),
            values.take(12))
    }
}
