package gov.oregon.odem.signalprobe

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class ColorBandTest {
    private fun band(lte: Int?, nr: Int? = null, state: Int = ColorBand.STATE_IN_SERVICE) =
        ColorBand.classify(state, lte, nr)?.band

    @Test fun thresholds() {
        assertEquals(Band.GREEN, band(-89))
        assertEquals(Band.YELLOW, band(-90))
        assertEquals(Band.YELLOW, band(-105))
        assertEquals(Band.ORANGE, band(-106))
        assertEquals(Band.ORANGE, band(-115))
        assertEquals(Band.RED, band(-116))
    }

    @Test fun weakerThanMinus115IsDegraded() {
        assertEquals(ServiceStatus.DEGRADED, ColorBand.classify(0, -120, null)!!.status)
        assertEquals(ServiceStatus.IN_SERVICE, ColorBand.classify(0, -115, null)!!.status)
    }

    @Test fun fiveGMeasurementWinsWhenPresent() {
        val c = ColorBand.classify(0, -80, -110)!!
        assertEquals(Band.ORANGE, c.band)
        assertEquals("5G SS-RSRP", c.metric)
        assertEquals(-110, c.value)
    }

    @Test fun noServiceIsBlackEvenWithStaleSignal() {
        assertEquals(Band.BLACK, band(-80, state = ColorBand.STATE_OUT_OF_SERVICE))
    }

    @Test fun emergencyOnlyIsPurple() {
        val c = ColorBand.classify(ColorBand.STATE_EMERGENCY_ONLY, null, null)!!
        assertEquals(Band.PURPLE, c.band)
        assertEquals(ServiceStatus.EMERGENCY_ONLY, c.status)
    }

    @Test fun radioOffIsDiscarded() {
        assertNull(ColorBand.classify(ColorBand.STATE_POWER_OFF, -80, null))
    }

    @Test fun inServiceWithoutLteOr5GIsGrey() {
        assertEquals(Band.GREY, band(null))
    }
}
