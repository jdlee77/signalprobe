package gov.oregon.odem.signalprobe

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class CountiesTest {
    @Test fun townsAreInTheirCounties() {
        assertEquals("Marion", Counties.at(44.9429, -123.0351))      // Salem
        assertEquals("Lane", Counties.at(44.0521, -123.0868))        // Eugene
        assertEquals("Hood-River", Counties.at(45.7054, -121.5215))  // Hood River
        assertEquals("Multnomah", Counties.at(45.5152, -122.6784))   // Portland
        assertEquals("Deschutes", Counties.at(44.0582, -121.3153))   // Bend
        assertEquals("Malheur", Counties.at(44.0266, -116.9629))     // Ontario
        assertEquals("Curry", Counties.at(42.0526, -124.2840))       // Brookings
    }

    @Test fun neighboringStatesCarryTheirState() {
        assertEquals("Clark-WA", Counties.at(45.6387, -122.6615))        // Vancouver, WA
        assertEquals("Walla-Walla-WA", Counties.at(46.0646, -118.3430))  // Walla Walla
        assertEquals("Payette-ID", Counties.at(44.0782, -116.9338))      // Payette, ID
        assertEquals("Siskiyou-CA", Counties.at(41.7354, -122.6345))     // Yreka
        assertEquals("Lewis-WA", Counties.at(46.7162, -122.9543))        // Centralia
        assertEquals("Thurston-WA", Counties.at(47.0379, -122.9007))     // Olympia
        assertEquals("King-WA", Counties.at(47.6062, -122.3321))         // Seattle
        assertEquals("Ada-ID", Counties.at(43.6150, -116.2023))          // Boise
    }

    @Test fun placesOutsideTheBuiltInCountiesHaveNone() {
        assertNull(Counties.at(44.5, -125.5))       // the Pacific
        assertNull(Counties.at(38.5816, -121.4944)) // Sacramento
    }

    @Test fun aDriveListsTheCountiesItWentThroughInOrder() {
        // Salem north on I-5 to Portland: Marion, Clackamas, then Multnomah (Washington County's corner near Tualatin may count too).
        val t = Counties.Tracker()
        val from = 44.9429 to -123.0351
        val to = 45.5152 to -122.6784
        val steps = 800
        for (i in 0..steps) t.add(from.first + (to.first - from.first) * i / steps, from.second + (to.second - from.second) * i / steps)
        assertEquals("Marion", t.counties.first())
        assertEquals("Multnomah", t.counties.last())
        assertEquals(true, "Clackamas" in t.counties)
    }

    @Test fun clippingACornerDoesNotCount() {
        val t = Counties.Tracker()
        // West through Salem for 3 km in Marion, then 300 m over the Willamette into Polk.
        for (i in 0..30) t.add(44.9429, -123.0070 - 0.0013 * i)
        for (i in 1..4) t.add(44.9429, -123.0470 - 0.0013 * i)
        assertEquals(listOf("Marion"), t.counties)
    }

    @Test fun aShortDriveStillGetsItsCounty() {
        val t = Counties.Tracker()
        for (i in 0..5) t.add(44.0521 + 0.0009 * i, -123.0868)
        assertEquals(listOf("Lane"), t.counties)
    }
}
