package gov.oregon.odem.signalprobe

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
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

    @Test fun androidFlagWinsThenRegistrationThenName() {
        assertEquals("Android flag", Satellite.decide(true, true, "T-Mobile SpaceX").detectedBy)
        assertEquals("Network registration flag", Satellite.decide(false, true, null).detectedBy)
        assertEquals("Network name \"T-Mobile SpaceX\"", Satellite.decide(null, null, "T-Mobile SpaceX").detectedBy)
        assertFalse(Satellite.decide(false, false, null).connected)
    }
}
