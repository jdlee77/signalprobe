package gov.oregon.odem.signalprobe

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class LiveLineTest {
    private val fair = Band.YELLOW.hex
    private val weak = Band.ORANGE.hex
    private val black = Band.BLACK.hex
    private val line = LiveLine("x")
    private var t = 0L
    private var north = 0.0
    private val sent = linkedMapOf<String, LiveLine.Stretch>()

    /** [n] seconds of [hex], 10 m north each second. */
    private fun drive(n: Int, hex: String, step: Double = 10.0) = repeat(n) {
        line.add(44.0 + north / 111_194.93, -123.0, t, null, hex, hex)
        north += step; t += 1000
        line.changed().forEach { sent[it.uid] = it }
    }

    private fun colors() = sent.values.map { it.hex }
    private fun meters(s: LiveLine.Stretch) = (s.points.last().first - s.points.first().first) * 111_194.93

    @Test fun aShortFlipDoesNotStripeTheLine() {
        drive(30, fair); drive(10, weak); drive(30, fair)            // 100 m of Weak
        assertEquals(listOf(fair), colors())
        assertEquals(690.0, sent.values.single().lengthM, 1.0)
    }

    @Test fun aLongFlipBecomesItsOwnStretchStartingWhereItBegan() {
        drive(30, fair); drive(30, weak)                             // 300 m of Weak
        assertEquals(listOf(fair, weak), colors())
        val (a, b) = sent.values.toList()
        assertEquals(a.points.last(), b.points.first())                // no break between them
        assertEquals(290.0, meters(a), 1.0)                          // Fair ends at its last reading, where Weak began, not 150 m later
        assertEquals(290.0, a.lengthM + 0.0, 15.0)
        assertTrue(b.lengthM >= 150.0)
    }

    @Test fun losingServiceSwitchesAtOnceHoweverShort() {
        drive(30, fair); drive(3, black); drive(30, fair)            // 30 m with no service
        assertEquals(listOf(fair, black, fair), colors())
    }

    @Test fun aGpsGapBreaksTheLine() {
        drive(30, fair)
        t += 40_000                                                   // 40 s with no position
        drive(30, fair)
        assertEquals(2, sent.size)
        val (a, b) = sent.values.toList()
        assertTrue(a.points.last() != b.points.first())
    }

    @Test fun aVeryLongStretchCarriesOnAsANewLine() {
        drive(LiveLine.MAX_POINTS + 10, fair, step = 25.0)
        assertEquals(2, sent.size)
        val (a, b) = sent.values.toList()
        assertEquals(a.points.last(), b.points.first())
    }
}
