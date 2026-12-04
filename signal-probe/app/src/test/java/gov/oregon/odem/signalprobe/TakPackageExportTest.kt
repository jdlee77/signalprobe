package gov.oregon.odem.signalprobe

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.w3c.dom.Element
import java.util.zip.ZipFile
import javax.xml.parsers.DocumentBuilderFactory

class TakPackageExportTest {
    @get:Rule val tmp = TemporaryFolder()

    private fun tick(i: Int): String {
        val lat = 44.0 + i * 100 / 111_320.0
        fun sub(slot: Int, carrier: String, rsrp: Int) =
            """{"slot":$slot,"carrier":"$carrier","service":{"state":0,"operator":"$carrier"},""" +
            """"signal":{"ageMs":800,"parts":[{"rat":"LTE","rsrp":$rsrp,"rsrq":-11,"rssnr":6}]},"display":{"networkType":13,"override":0}}"""
        return """{"time":"2026-12-03T19:00:0$i.000Z","location":{"lat":$lat,"lon":-122.5,"accuracyM":4.0,"ageMs":500},""" +
            """"subs":[${sub(0, "AT&T", -85)},${sub(1, "FirstNet", -100)}]}"""
    }

    @Test fun packagesEverySimKmzWithAMatchingManifest() {
        val run = tmp.newFolder("20261203-190000")
        java.io.File(run, "ticks.jsonl").writeText((0..3).joinToString("\n") { tick(it) })

        val r = TakPackageExport.export(run, tmp.newFolder("out"))

        assertEquals(listOf("SignalProbe-20261203-190000-TAK.zip"), r.files.map { it.name })
        assertEquals(listOf(8), r.pointsPerFile)   // 4 points x 2 SIMs

        ZipFile(r.files[0]).use { zip ->
            val manifest = zip.getEntry("MANIFEST/manifest.xml")
            assertNotNull(manifest)
            val doc = DocumentBuilderFactory.newInstance().newDocumentBuilder().parse(zip.getInputStream(manifest))
            assertEquals("MissionPackageManifest", doc.documentElement.tagName)
            assertEquals("2", doc.documentElement.getAttribute("version"))

            val params = doc.getElementsByTagName("Configuration").item(0) as Element
            val cfg = (0 until params.getElementsByTagName("Parameter").length).associate {
                val p = params.getElementsByTagName("Parameter").item(it) as Element
                p.getAttribute("name") to p.getAttribute("value")
            }
            assertEquals(TakPackageExport.packageUid(run), cfg["uid"])
            assertEquals("Signal Probe 20261203-190000 (SIM 1 AT&T, SIM 2 FirstNet)", cfg["name"])

            // Every manifest entry exists in the zip, and every KMZ is listed.
            val contents = doc.getElementsByTagName("Content")
            val listed = (0 until contents.length).map { (contents.item(it) as Element).getAttribute("zipEntry") }
            assertEquals(2, listed.size)
            listed.forEach { assertNotNull("missing $it", zip.getEntry(it)) }
            val kmzInZip = zip.entries().toList().map { it.name }.filter { it.endsWith(".kmz") }
            assertEquals(listed.sorted(), kmzInZip.sorted())
            assertTrue(listed.all { it.startsWith(cfg["uid"] + "/") })
            val shownNames = (0 until contents.length).map { c ->
                val ps = (contents.item(c) as Element).getElementsByTagName("Parameter")
                (0 until ps.length).map { ps.item(it) as Element }.first { it.getAttribute("name") == "name" }.getAttribute("value")
            }
            assertEquals(listOf("SIM 1 AT&T · Cell", "SIM 2 FirstNet · Cell"), shownNames)
        }
    }

    @Test fun namedDrivesUseTheirNameForPackageAndFiles() {
        val run = tmp.newFolder("20261203-190000")
        java.io.File(run, "ticks.jsonl").writeText((0..1).joinToString("\n") { tick(it) })
        RunMeta("Hwy 20 Sweet Home", null).save(run)

        val r = TakPackageExport.export(run, tmp.newFolder("out"))

        assertEquals("SignalProbe-Hwy-20-Sweet-Home-20261203-190000-TAK.zip", r.files[0].name)
        ZipFile(r.files[0]).use { zip ->
            val xml = zip.getInputStream(zip.getEntry("MANIFEST/manifest.xml")).reader().readText()
            assertTrue(xml.contains("value=\"Hwy 20 Sweet Home (SIM 1 AT&amp;T, SIM 2 FirstNet)\""))
            assertTrue(zip.entries().toList().any { it.name.endsWith("/SignalProbe-Hwy-20-Sweet-Home-20261203-190000-SIM1-AT-T-Cell.kmz") })
        }
    }

    @Test fun sameRecordingAlwaysGetsTheSamePackageId() {
        val a = TakPackageExport.packageUid(java.io.File("/x/20261203-190000"))
        val b = TakPackageExport.packageUid(java.io.File("/y/20261203-190000"))
        assertEquals(a, b)
        assertTrue(a != TakPackageExport.packageUid(java.io.File("/x/20261204-080000")))
    }
}
