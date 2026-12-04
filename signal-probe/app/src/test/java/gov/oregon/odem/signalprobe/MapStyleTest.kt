package gov.oregon.odem.signalprobe

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class MapStyleTest {
    @Test fun discountBrandsTakeTheColorOfTheNetworkTheyRunOn() {
        assertEquals(Network.TMOBILE, MapStyle.homeNetwork("Mint Mobile", null))
        assertEquals(Network.TMOBILE, MapStyle.homeNetwork("Metro by T-Mobile", null))
        assertEquals(Network.ATT, MapStyle.homeNetwork("FirstNet", null))
        assertEquals(Network.ATT, MapStyle.homeNetwork("Cricket", null))
        assertEquals(Network.VERIZON, MapStyle.homeNetwork("Visible", null))
        // Unknown name: fall back to the SIM's home network code.
        assertEquals(Network.VERIZON, MapStyle.homeNetwork("My Phone Co", "311480"))
        assertEquals(Network.ATT, MapStyle.homeNetwork(null, "313100"))
        assertEquals(Network.OTHER, MapStyle.homeNetwork("Regional Wireless", "310999"))
    }

    @Test fun weakSpotsStayVisible() {
        val strong = MapStyle.cell(0, Band.GREEN, Network.TMOBILE, false)
        val degraded = MapStyle.cell(0, Band.RED, Network.TMOBILE, false)
        assertTrue(degraded.scale >= strong.scale * 2 / 3 - 0.01)
        assertTrue(degraded.icon.outlined)
        assertTrue(MapStyle.cell(0, Band.ORANGE, Network.TMOBILE, false).icon.outlined)
        assertFalse(strong.icon.outlined)
    }

    @Test fun shapesTellSimsAndSatelliteApart() {
        assertEquals(Shape.DOT, MapStyle.cell(0, Band.GREEN, Network.TMOBILE, false).icon.shape)
        assertEquals(Shape.DIAMOND, MapStyle.cell(1, Band.GREEN, Network.ATT, false).icon.shape)
        assertEquals(Shape.RING, MapStyle.satellite(2).icon.shape)
        assertTrue(MapStyle.cell(1, Band.GREEN, Network.ATT, false).scale > MapStyle.cell(0, Band.GREEN, Network.TMOBILE, false).scale)
    }

    @Test fun noServiceAndEmergencyIgnoreTheCarrier() {
        assertEquals(MapStyle.NO_SERVICE_HEX, MapStyle.cell(0, Band.BLACK, Network.VERIZON, true).icon.hex)
        assertEquals(MapStyle.EMERGENCY_HEX, MapStyle.cell(0, Band.PURPLE, Network.VERIZON, false).icon.hex)
        assertEquals(Network.VERIZON.roamingHex, MapStyle.cell(0, Band.YELLOW, Network.VERIZON, true).icon.hex)
    }
}
