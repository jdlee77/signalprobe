package gov.oregon.odem.signalprobe

import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlin.test.Test

class MapStyleTest {
    @Test fun discountBrandsAreNamedByTheNetworkTheyRunOn() {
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

    @Test fun colorIsCoverageAndEveryDotIsTheSameSize() {
        for (band in Band.entries) {
            val sym = MapStyle.cell(0, band, false)
            assertEquals(band.hex, sym.icon.hex)
            assertEquals(1.0, sym.scale)
        }
        assertEquals("Weak", MapStyle.cell(0, Band.ORANGE, false).colorMeaning)
    }

    @Test fun roamingGetsAWhiteCenterNotAnotherColor() {
        val home = MapStyle.cell(0, Band.YELLOW, false)
        val roaming = MapStyle.cell(0, Band.YELLOW, true)
        assertEquals(home.icon.hex, roaming.icon.hex)
        assertTrue(roaming.icon.roaming)
        assertFalse(home.icon.roaming)
        assertEquals("dot-ffd600-roaming.png", roaming.icon.fileName)
        assertEquals("Fair, roaming", roaming.colorMeaning)
    }

    @Test fun shapesTellSimsAndSatelliteApart() {
        assertEquals(Shape.DOT, MapStyle.cell(0, Band.GREEN, false).icon.shape)
        assertEquals(Shape.DIAMOND, MapStyle.cell(1, Band.GREEN, false).icon.shape)
        assertEquals(Shape.RING, MapStyle.satellite(2).icon.shape)
        assertTrue(MapStyle.cell(1, Band.GREEN, false).scale > MapStyle.cell(0, Band.GREEN, false).scale)
    }

    @Test fun noServiceAndEmergencyUseTheirOwnColors() {
        assertEquals(MapStyle.NO_SERVICE_HEX, MapStyle.cell(0, Band.BLACK, false).icon.hex)
        assertEquals(MapStyle.EMERGENCY_HEX, MapStyle.cell(0, Band.PURPLE, false).icon.hex)
    }

    @Test fun theChosenCarrierWinsOverThePhonesName() {
        val chosen = MapPoints.parse("""{"slot":0,"carrier":"T-Satellite","carrierChosen":"FirstNet"}""")
        val old = MapPoints.parse("""{"slot":0,"carrier":"Verizon"}""")
        assertEquals("FirstNet", MapPoints.simCarrier(chosen))
        assertEquals("Verizon", MapPoints.simCarrier(old))
    }
}
