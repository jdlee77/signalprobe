package gov.oregon.odem.signalprobe

import kotlinx.serialization.json.JsonObject
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class HexChangeTest {
    private val home = mapOf(0 to "310260")
    private val reg = """"registrations":[{"domain":2,"transport":1,"accessTech":13,"registered":true}]"""

    private fun tick(time: String, road: String, rsrp: Int?, noService: Boolean = false): JsonObject {
        val sub = if (noService) """{"slot":0,"carrier":"T-Mobile","service":{"state":1,"operator":"","operatorNumeric":""}}"""
        else """{"slot":0,"carrier":"T-Mobile","signal":{"ageMs":900,"parts":[{"rat":"LTE","rsrp":$rsrp,"rsrq":-10}]},""" +
            """"service":{"state":0,"operator":"T-Mobile","operatorNumeric":"310260","roaming":false,$reg},"display":{"networkType":13,"override":0}}"""
        return MapPoints.parse("""{"time":"$time","location":{"lat":44.94,"lon":-123.03,"accuracyM":4,"ageMs":300},"hex":{"road":"$road","town":"${road}t"},"subs":[$sub]}""")!!
    }

    /** A drive in [month] ("2026-11") with [n] seconds in each hex: value, or null for no service. */
    private fun drive(id: String, month: String, hexes: Map<String, Int?>, n: Int = 6) =
        HexSummary.DriveTallies(id, null, HexSummary.tally(hexes.flatMap { (hex, v) ->
            (0 until n).map { tick("$month-04T18:00:0$it.000Z", hex, v, noService = v == null) }
        }, home))

    private val q = HexSummary.Query(HexSummary.Size.ROAD, "T-Mobile", LinkType.CELL, null, setOf(HexSummary.NOT_RECORDED), false, spacing = 0)

    private fun kinds(drives: List<HexSummary.DriveTallies>) =
        HexChange.compare(drives, q, setOf("2026-11"), setOf("2026-12"), worst = false).associate { it.hex to it.kind }

    @Test fun classifiesEachHex() {
        val before = mapOf("better" to -110, "worse" to -90, "same" to -100, "lost" to -95, "gained" to null, "none" to null, "old" to -90)
        val after = mapOf("better" to -100, "worse" to -99, "same" to -104, "lost" to null, "gained" to -112, "none" to null, "new" to -90)
        val k = kinds(listOf(drive("a", "2026-11", before), drive("b", "2026-12", after)))
        assertEquals(HexChange.Kind.BETTER, k["better"])    // +10 dB
        assertEquals(HexChange.Kind.WORSE, k["worse"])      // -9 dB
        assertEquals(HexChange.Kind.SAME, k["same"])        // -4 dB is within 6
        assertEquals(HexChange.Kind.LOST, k["lost"])
        assertEquals(HexChange.Kind.GAINED, k["gained"])    // service came back, even if weak
        assertEquals(HexChange.Kind.STILL_NONE, k["none"])
        assertEquals(HexChange.Kind.ONLY_BEFORE, k["old"])
        assertEquals(HexChange.Kind.ONLY_AFTER, k["new"])
    }

    @Test fun aBigRiseInNoServiceTimeIsLostServiceEvenIfTheMedianHolds() {
        // Before: always -95. After: 6 s of -95 and 4 s of no service (40%), so the median is still -95.
        val before = drive("a", "2026-11", mapOf("A" to -95), n = 10)
        val after = HexSummary.DriveTallies("b", null, HexSummary.tally(
            (0 until 6).map { tick("2026-12-04T18:00:0$it.000Z", "A", -95) } +
                (6 until 10).map { tick("2026-12-04T18:00:0$it.000Z", "A", null, noService = true) }, home))
        val c = HexChange.compare(listOf(before, after), q, setOf("2026-11"), setOf("2026-12"), worst = false).single()
        assertEquals(HexChange.Kind.LOST, c.kind)
        assertEquals(40, c.noServiceDelta)
    }

    @Test fun lowConfidenceWhenEitherPeriodIs() {
        val c = HexChange.compare(listOf(drive("a", "2026-11", mapOf("A" to -110)), drive("b", "2026-12", mapOf("A" to -95))),
            q, setOf("2026-11"), setOf("2026-12"), worst = false).single()
        assertEquals(15, c.delta)
        assertTrue(c.lowConfidence)   // one drive each time
    }
}
