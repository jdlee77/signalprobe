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

        assertEquals(listOf("2026-12-03_1900_Lane_SignalProbe.zip"), r.files.map { it.name })
        assertEquals(listOf(0), r.pointsPerFile)   // TAK files: the coverage line alone, no dots
        assertEquals(listOf(2), r.linesPerFile)    // one stretch per SIM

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
            assertEquals("2026-12-03 1900 Lane", cfg["name"])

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
            assertEquals(listOf("2026-12-03 1900 · SIM 1 AT&T · Cell", "2026-12-03 1900 · SIM 2 FirstNet · Cell"), shownNames)
        }
    }

    @Test fun namedDrivesUseTheirNameForPackageAndFiles() {
        val run = tmp.newFolder("20261203-190000")
        java.io.File(run, "ticks.jsonl").writeText((0..1).joinToString("\n") { tick(it) })
        RunMeta("Hwy 20 Sweet Home", null).save(run)

        val r = TakPackageExport.export(run, tmp.newFolder("out"))

        assertEquals("2026-12-03_1900_Lane_Hwy-20-Sweet-Home_SignalProbe.zip", r.files[0].name)
        ZipFile(r.files[0]).use { zip ->
            val xml = zip.getInputStream(zip.getEntry("MANIFEST/manifest.xml")).reader().readText()
            assertTrue(xml, xml.contains("value=\"2026-12-03 1900 Lane Hwy 20 Sweet Home\""))
            assertTrue(xml, xml.contains("value=\"2026-12-03 1900 · SIM 1 AT&amp;T · Cell\""))
            assertTrue(zip.entries().toList().any { it.name.endsWith("/2026-12-03_1900_Lane_Hwy-20-Sweet-Home_SignalProbe_SIM1-AT-T-Cell.kmz") })
        }
    }

    @Test fun sameRecordingAlwaysGetsTheSamePackageId() {
        val a = TakPackageExport.packageUid(java.io.File("/x/20261203-190000"))
        val b = TakPackageExport.packageUid(java.io.File("/y/20261203-190000"))
        assertEquals(a, b)
        assertTrue(a != TakPackageExport.packageUid(java.io.File("/x/20261204-080000")))
    }

    @Test fun speedTestsAddTheirOwnLayersToEveryExport() {
        val run = tmp.newFolder("20261203-190000")
        java.io.File(run, "ticks.jsonl").writeText((0..3).joinToString("\n") { tick(it) })
        // As ProbeService.finishSpeedTest writes them: an automatic test, then a Standard Spot Test.
        val sim = """"dataSim":{"subId":3,"slot":0,"carrier":"AT&T","service":{"state":0,"operator":"AT&T"}}"""
        java.io.File(run, "speedtests.jsonl").writeText(listOf(
            """{"kind":"automatic","profile":null,"time":"2026-12-03T19:00:01.000Z","inFccHours":true,"environment":"in-vehicle",""" +
                """"phonePlacement":"Dash mount","testArea":"8828f00007fffff","start":{"lat":44.0,"lon":-122.5,"accuracyM":4,"speedMps":25,"speedAccuracyMps":null},""" +
                """$sim,"network":"LTE","app":"Signal Probe 0.12.0","method":"Full test","server":"https://speed.example.org","streams":3,"seconds":8,""" +
                """"connected":true,"latencyIdleMs":41.2,"jitterIdleMs":3.1,"downMbps":31.5,"upMbps":0.8,"latencyLoadedMs":95.0,"jitterLoadedMs":12.0,""" +
                """"heldUpMbps":0.5,"videoLatencyMs":110.0,"verdicts":{"standard":"Fail","videoUplink":"Fail"},"end":{"lat":44.002,"lon":-122.5},"durationMs":25012,"budgetUsedBytes":61000000}""",
            """{"kind":"spot","profile":"Standard","time":"2026-12-03T19:05:00.000Z","start":{"lat":44.003,"lon":-122.5},$sim,"network":"5G NSA",""" +
                """"connected":true,"downMbps":120.0,"upMbps":15.0,"heldUpMbps":11.0,"videoLatencyMs":60.0}""",
        ).joinToString("\n", postfix = "\n"))
        val out = tmp.newFolder("out")

        val tak = TakPackageExport.export(run, out)
        assertEquals(listOf(2 + 1), tak.pointsPerFile)   // TAK files: no signal dots, but every speed test
        ZipFile(tak.files[0]).use { zip ->
            val kmz = zip.entries().toList().map { it.name.substringAfter('/') }.filter { it.endsWith(".kmz") }.sorted()
            assertEquals(listOf(
                "2026-12-03_1900_Lane_SignalProbe_SIM1-AT-T-Cell.kmz",
                "2026-12-03_1900_Lane_SignalProbe_SIM1-AT-T-Speed-Standard.kmz",
                "2026-12-03_1900_Lane_SignalProbe_SIM1-AT-T-Speed-Video-Uplink.kmz",
                "2026-12-03_1900_Lane_SignalProbe_SIM2-FirstNet-Cell.kmz"), kmz)
        }

        val geo = GeoJsonExport.export(run, out)
        assertEquals(listOf(4, 4, 2, 1), geo.pointsPerFile)
        val std = org.json.JSONObject(geo.files[2].readText())
        assertEquals("SIM 1 AT&T · Speed: Standard", std.getString("name"))
        val first = std.getJSONArray("features").getJSONObject(0).getJSONObject("properties")
        assertEquals("Fail", first.getString("verdict"))   // 0.8 up is under the 1 Mbps minimum
        assertEquals("Dash mount", first.getString("phonePlacement"))
        assertEquals(25, first.getInt("durationS"))
        val spot = std.getJSONArray("features").getJSONObject(1).getJSONObject("properties")
        assertEquals("Pass: 120.0 down / 15.0 up Mbps", spot.getString("title"))

        assertEquals(4, KmzExport.export(run, out).files.size)
    }

    @Test fun drivesWithoutSpeedTestsExportAsBefore() {
        val run = tmp.newFolder("20261203-190000")
        java.io.File(run, "ticks.jsonl").writeText((0..3).joinToString("\n") { tick(it) })
        assertEquals(listOf(4, 4), GeoJsonExport.export(run, tmp.newFolder("out")).pointsPerFile)
    }
}
