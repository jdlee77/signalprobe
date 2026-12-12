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

    @Test fun writesValidKmzWithStrengthFoldersCoverageColorsAndEscapedText() {
        val run = tmp.newFolder("20261203-190000")
        java.io.File(run, "ticks.jsonl").writeText(listOf(
            tick(0, "AT&T", 0, -85),   // strong
            tick(1, "AT&T", 0, -120),  // degraded: red, same size (kept: the TAK files keep a dot where red starts)
            tick(2, "AT&T", 1, null),  // no service
            tick(3, "AT&T", 0, -84),   // strong
        ).joinToString("\n"))

        val r = KmzExport.export(run, tmp.newFolder("out"))

        assertEquals(listOf("SignalProbe-20261203-190000-SIM1-AT-T-Cell.kmz"), r.files.map { it.name })

        ZipFile(r.files[0]).use { zip ->
            val names = zip.entries().toList().map { it.name }
            assertEquals("doc.kml", names.first())
            val icons = names.filter { it.startsWith("icons/") }.sorted()
            assertEquals(listOf("icons/dot-000000.png", "icons/dot-00a651.png", "icons/dot-e00000.png"), icons)

            // Must parse as XML even though the carrier is "AT&T".
            val doc = DocumentBuilderFactory.newInstance().newDocumentBuilder().parse(zip.getInputStream(zip.getEntry("doc.kml")))
            assertEquals("SIM 1 AT&T · Cell", (doc.getElementsByTagName("Document").item(0) as Element)
                .getElementsByTagName("name").item(0).textContent)
            val folders = doc.getElementsByTagName("Folder")
            val folderNames = (0 until folders.length).map {
                (folders.item(it) as Element).getElementsByTagName("name").item(0).textContent
            }
            assertEquals(listOf("Coverage line (3)", "No service (1)", "Degraded (< -115 dBm) (1)", "Strong (> -90 dBm) (2)"), folderNames)

            // Every dot is the same size; color tells the coverage.
            val scales = doc.getElementsByTagName("Style").let { s ->
                (0 until s.length).map { s.item(it) as Element }.filter { it.getElementsByTagName("scale").length > 0 }
                    .associate { e -> e.getAttribute("id") to e.getElementsByTagName("scale").item(0).textContent.toDouble() }
            }
            assertEquals(1.0, scales["dot-00a651-x100"])
            assertEquals(1.0, scales["dot-e00000-x100"])

            // The first dot (after the coverage line's placemarks).
            val pm = doc.getElementsByTagName("Placemark").let { all -> (0 until all.length).map { all.item(it) as Element }
                .first { it.getElementsByTagName("Point").length > 0 } }
            // The coverage line: one colored line per stretch, in KML's aabbggrr colors.
            val lineStyles = doc.getElementsByTagName("LineStyle")
            assertEquals(setOf("ff51a600", "ff0000e0", "ff000000"), (0 until lineStyles.length)
                .map { (lineStyles.item(it) as Element).getElementsByTagName("color").item(0).textContent }.toSet())
            // The name is what ATAK shows when the dot is tapped; the title also leads the details.
            assertEquals("No Service AT&T", pm.getElementsByTagName("name").item(0).textContent)
            assertTrue(pm.getElementsByTagName("description").item(0).textContent.startsWith("No Service AT&T<br/>"))
            assertEquals("#dot-000000-x100", pm.getElementsByTagName("styleUrl").item(0).textContent)
            assertEquals("-122.5,44.00179", pm.getElementsByTagName("coordinates").item(0).textContent.take(15))
            val data = pm.getElementsByTagName("Data")
            val keys = (0 until data.length).map { (data.item(it) as Element).getAttribute("name") }
            assertTrue(keys.containsAll(listOf("carrier", "serviceStatus", "network", "time", "strength", "colorMeaning")))
            assertTrue(!keys.contains("marker-color") && !keys.contains("marker-size"))
        }
    }
}
