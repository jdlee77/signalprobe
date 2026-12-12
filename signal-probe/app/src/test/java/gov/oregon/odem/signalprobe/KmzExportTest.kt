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

    @Test fun writesValidKmzWithOnlyTheColoredCoverageLineAndEscapedText() {
        val run = tmp.newFolder("20261203-190000")
        java.io.File(run, "ticks.jsonl").writeText(listOf(
            tick(0, "AT&T", 0, -85),   // strong
            tick(1, "AT&T", 0, -120),  // degraded: red
            tick(2, "AT&T", 1, null),  // no service
            tick(3, "AT&T", 0, -84),   // strong
        ).joinToString("\n"))

        val r = KmzExport.export(run, tmp.newFolder("out"))

        assertEquals(listOf("2026-12-03_1900_Lane_SignalProbe_SIM1-AT-T-Cell.kmz"), r.files.map { it.name })

        ZipFile(r.files[0]).use { zip ->
            val names = zip.entries().toList().map { it.name }
            assertEquals("doc.kml", names.first())
            // TAK files carry the coverage line alone: no dots, so no dot icons.
            assertEquals(emptyList<String>(), names.filter { it.startsWith("icons/") })

            // Must parse as XML even though the carrier is "AT&T".
            val doc = DocumentBuilderFactory.newInstance().newDocumentBuilder().parse(zip.getInputStream(zip.getEntry("doc.kml")))
            assertEquals("2026-12-03 1900 · SIM 1 AT&T · Cell", (doc.getElementsByTagName("Document").item(0) as Element)
                .getElementsByTagName("name").item(0).textContent)
            val folders = doc.getElementsByTagName("Folder")
            val folderNames = (0 until folders.length).map {
                (folders.item(it) as Element).getElementsByTagName("name").item(0).textContent
            }
            assertEquals(listOf("Coverage line (3)"), folderNames)
            assertEquals(0, doc.getElementsByTagName("Point").length)

            // The coverage line: one colored line per stretch, in KML's aabbggrr colors.
            val lineStyles = doc.getElementsByTagName("LineStyle")
            assertEquals(setOf("ff51a600", "ff0000e0", "ff000000"), (0 until lineStyles.length)
                .map { (lineStyles.item(it) as Element).getElementsByTagName("color").item(0).textContent }.toSet())
            // Each line is named (what ATAK shows when it is tapped) and carries its values as ExtendedData.
            val pm = doc.getElementsByTagName("Placemark").item(0) as Element
            val name = pm.getElementsByTagName("name").item(0).textContent
            val details = pm.getElementsByTagName("description").item(0).textContent
            assertTrue(name, name.endsWith(" m") || name.endsWith(" km"))
            assertTrue(details, details.startsWith("$name<br/>SIM 1 AT&T · Cell"))
            val data = pm.getElementsByTagName("Data")
            val keys = (0 until data.length).map { (data.item(it) as Element).getAttribute("name") }
            assertEquals(listOf("coverage", "lengthM", "dateCaptured", "capturedLocal", "start", "end", "layer"), keys)
            // 19:00 UTC on Dec 3 is 11 AM Pacific.
            assertTrue(details, details.contains("<br/>Captured Dec 3, 2026, 11:00 AM"))
            assertTrue(details, details.endsWith(" UTC"))
        }
    }
}
