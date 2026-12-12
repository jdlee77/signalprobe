package gov.oregon.odem.signalprobe

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class DriveNamesTest {
    @Test fun unnamedDrivesAreNamedByStartTime() {
        assertEquals("Drive Thu Dec 3, 7:00 PM", DriveNames.displayName(null, "20261203-190000"))
        assertEquals("Drive Mon Jan 4, 12:05 AM", DriveNames.displayName(" ", "20270104-000500"))
        assertEquals("Hwy 20", DriveNames.displayName("Hwy 20", "20261203-190000"))
        assertEquals("odd-folder", DriveNames.startedText("odd-folder"))
    }

    @Test fun fileNames() {
        assertEquals("SignalProbe-Hwy-20-Sisters-20261203-190000", DriveNames.runBaseName("Hwy 20: Sisters!", "20261203-190000"))
        assertEquals("SignalProbe-20261203-190000", DriveNames.runBaseName(null, "20261203-190000"))
        assertEquals("20261203-145018", DriveNames.findRunName("SignalProbe-Home-around-town-20261203-145018.zip"))
        assertNull(DriveNames.findRunName("notes.zip"))
    }

    @Test fun mapFilesStartWithTheDateAndEndWithTheApp() {
        assertEquals("2026-12-03_1450_Lane-Linn_Home-around-town_SignalProbe",
            DriveNames.mapBaseName("Home around town", "20261203-145018", listOf("Lane", "Linn")))
        assertEquals("2026-12-03_1900_SignalProbe", DriveNames.mapBaseName(null, "20261203-190000", emptyList()))
        assertEquals("2026-12-03_1900_Multnomah-Clark-WA_SignalProbe", DriveNames.mapBaseName(" ", "20261203-190000", listOf("Multnomah", "Clark-WA")))
        assertEquals("2026-12-03_1900_Marion-Polk-Yamhill-and-2-more_Loop_SignalProbe",
            DriveNames.mapBaseName("Loop", "20261203-190000", listOf("Marion", "Polk", "Yamhill", "Washington", "Multnomah")))
        assertEquals("2026-12-03_1900_Lane_Hwy-20-Sisters_SignalProbe_SIM1-AT-T-Cell",
            DriveNames.layerBaseName("Hwy 20: Sisters!", "20261203-190000", listOf("Lane"), MapPoints.Layer(0, "AT&T", LinkType.CELL, emptyList())))
    }

    @Test fun md5MatchesTheStandard() {
        fun hex(b: ByteArray) = b.joinToString("") { (it.toInt() and 0xFF).toString(16).padStart(2, '0') }
        assertEquals("d41d8cd98f00b204e9800998ecf8427e", hex(Md5.digest(ByteArray(0))))
        assertEquals("900150983cd24fb0d6963f7d28e17f72", hex(Md5.digest("abc".encodeToByteArray())))
        assertEquals("57edf4a22be3c955ac49da2e2107b67a", hex(Md5.digest("12345678901234567890123456789012345678901234567890123456789012345678901234567890".encodeToByteArray())))
    }

    @Test fun crc32MatchesTheStandard() {
        assertEquals(0xCBF43926L, Crc32.of("123456789".encodeToByteArray()))
    }
}
