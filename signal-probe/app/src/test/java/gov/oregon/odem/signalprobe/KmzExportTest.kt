package gov.oregon.odem.signalprobe

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.w3c.dom.Element
import java.util.zip.ZipFile
import javax.xml.parsers.DocumentBuilderFactory

class KmzExportTest {
    @get:Rule val tmp = TemporaryFolder()

    private fun tick(i: Int, carrier: String, state: Int, rsrp: Int?): String {
        val lat = 44.0 + i * 100 / 111_320.0   // 100 m apart, so nothing is thinned
        val parts = if (rsrp == null) "" else """{"rat":"LTE","rsrp":$rsrp,"rsrq":-11,"rssnr":6}"""
        return """{"time":"2026-12-03T19:00:0$i.000Z","location":{"lat":$lat,"lon":-122.5,"accuracyM":4.0,"ageMs":500},
            "subs":[{"slot":0,"carrier":"$carrier","service":{"state":$state,"operator":"$carrier"},
            "signal":{"ageMs":800,"parts":[$parts]},"display":{"networkType":13,"override":0}}]}""".replace("\n", " ")
    }

    @Test fun writesValidKmzWithBandFoldersIconsAndEscapedText() {
        val run = tmp.newFolder("20261203-190000")
        java.io.File(run, "ticks.jsonl").writeText(listOf(
            tick(0, "AT&T", 0, -85),   // green
            tick(1, "AT&T", 0, -110),  // orange
            tick(2, "AT&T", 1, null),  // no service
            tick(3, "AT&T", 0, -84),   // green
        ).joinToString("\n"))

        val icons = Band.entries.associateWith { byteArrayOf(1, 2, 3) }
        val r = KmzExport.export(run, tmp.newFolder("out"), icons)

        assertEquals(1, r.files.size)
        assertEquals("SignalProbe-20261203-190000-SIM1-AT-T.kmz", r.files[0].name)

        ZipFile(r.files[0]).use { zip ->
            val names = zip.entries().toList().map { it.name }
            assertEquals("doc.kml", names.first())
            Band.entries.forEach { assertTrue(names.contains(KmzExport.iconPath(it))) }

            // Must parse as XML even though the carrier is "AT&T".
            val doc = DocumentBuilderFactory.newInstance().newDocumentBuilder().parse(zip.getInputStream(zip.getEntry("doc.kml")))
            val folders = doc.getElementsByTagName("Folder")
            val folderNames = (0 until folders.length).map {
                (folders.item(it) as Element).getElementsByTagName("name").item(0).textContent
            }
            assertEquals(listOf("No service (1)", "Weak (-105 to -115 dBm) (1)", "Strong (> -90 dBm) (2)"), folderNames)

            val pm = doc.getElementsByTagName("Placemark").item(0) as Element
            assertEquals("No Service AT&T", pm.getElementsByTagName("name").item(0).textContent)
            assertEquals("#black", pm.getElementsByTagName("styleUrl").item(0).textContent)
            assertEquals("-122.5,44.00179", pm.getElementsByTagName("coordinates").item(0).textContent.take(15))
            val data = pm.getElementsByTagName("Data")
            val keys = (0 until data.length).map { (data.item(it) as Element).getAttribute("name") }
            assertTrue(keys.containsAll(listOf("carrier", "serviceStatus", "network", "time")))
            assertTrue(!keys.contains("marker-color"))
        }
    }
}
