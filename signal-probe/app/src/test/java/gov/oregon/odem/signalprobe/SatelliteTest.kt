package gov.oregon.odem.signalprobe

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SatelliteTest {
    @Test fun recognizesKnownSatelliteNetworkNames() {
        assertEquals("T-Mobile SpaceX", Satellite.nameMatch("T-Mobile SpaceX"))
        assertEquals("T-Sat+Starlink", Satellite.nameMatch(null, "T-Sat+Starlink"))
        assertEquals("Skylo", Satellite.nameMatch("Skylo"))
    }

    @Test fun ordinaryCarrierNamesAreNotSatellite() {
        assertNull(Satellite.nameMatch("T-Mobile", "AT&T", "Verizon", "FirstNet", "Satsop Wireless".take(4), null))
    }

    @Test fun androidFlagsWinOverTheCarrierReport() {
        assertEquals("Android flag", Satellite.decide(true, true, true, "T-Mobile SpaceX", false).detectedBy)
        assertEquals("Network registration flag", Satellite.decide(false, false, true, null, false).detectedBy)
        assertEquals("Android 17 satellite report", Satellite.decide(true, false, false, "T-Mobile", false).detectedBy)
        assertFalse(Satellite.decide(false, false, false, null, false).connected)
    }

    /** First real drive: the network read "T-Satellite" on ordinary towers while Android said no satellite. */
    @Test fun namesAreIgnoredWhereAndroidReportsDirectly() {
        assertFalse(Satellite.decide(false, false, false, "T-Satellite", false).connected)
        assertFalse(Satellite.decide(null, false, false, "T-Satellite", false).connected)
        // Phones before Android 15 have only the name to go on.
        assertEquals("Network name \"T-Mobile SpaceX\"", Satellite.decide(null, null, null, "T-Mobile SpaceX", false).detectedBy)
    }

    /** First real drive: Android 17's report stayed "active" on 5G. Satellite direct-to-cell is LTE only. */
    @Test fun androidFlagsWinEvenWhenTheRegistrationLooksLike5G() {
        // First real drive: stale data said 5G while the phone was really on satellite. The flags were right.
        assertTrue(Satellite.decide(true, true, true, "T-Mobile SpaceX", true).connected)
        assertTrue(Satellite.decide(null, false, true, null, true).connected)
    }

    @Test fun withoutFlagsA5GRegistrationIsNotSatellite() {
        assertFalse(Satellite.decide(true, null, null, "T-Satellite", true).connected)
    }

    @Test fun networkNameCountsOnlyWhenAndroidGivesNoFlags() {
        assertTrue(Satellite.decide(null, null, null, "T-Mobile SpaceX", false).connected)
        assertFalse(Satellite.decide(null, false, false, "T-Satellite", false).connected)
    }

    @Test fun satelliteLevelsOutsideZeroToFourAreUnknown() {
        assertNull(Satellite.validLevel(5))
        assertEquals(4, Satellite.validLevel(4))
        assertTrue(MapStyle.satellite(5).strength.contains("unknown"))
    }
}
