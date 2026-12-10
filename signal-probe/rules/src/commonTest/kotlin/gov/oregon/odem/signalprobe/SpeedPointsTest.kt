package gov.oregon.odem.signalprobe

import gov.oregon.odem.signalprobe.SpeedProfiles.Verdict
import kotlinx.serialization.json.JsonPrimitive
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class SpeedPointsTest {

    @Test fun standardUsesTheFccMinimumForTheNetworkType() {
        assertEquals(Verdict.PASS, SpeedProfiles.standard(5.0, 1.0, "LTE"))
        assertEquals(Verdict.FAIL, SpeedProfiles.standard(4.9, 1.0, "LTE"))
        assertEquals(Verdict.FAIL, SpeedProfiles.standard(50.0, 0.9, "LTE"))
        assertEquals(Verdict.FAIL, SpeedProfiles.standard(6.0, 2.0, "5G NSA")) // 5G needs 7 down
        assertEquals(Verdict.PASS, SpeedProfiles.standard(7.0, 1.0, "5G SA"))
        assertEquals(Verdict.FAIL, SpeedProfiles.standard(null, 3.0, "LTE"))
    }

    @Test fun videoUplinkIsPassMarginalOrFail() {
        assertEquals(Verdict.PASS, SpeedProfiles.videoUplink(9.0, 100.0))
        assertEquals(Verdict.MARGINAL, SpeedProfiles.videoUplink(9.0, 180.0)) // fast enough, but too much delay for 1080p
        assertEquals(Verdict.MARGINAL, SpeedProfiles.videoUplink(4.0, 50.0))
        assertEquals(Verdict.FAIL, SpeedProfiles.videoUplink(3.9, 50.0))
        assertEquals(Verdict.FAIL, SpeedProfiles.videoUplink(null, null))
    }

    private val sim = """"dataSim":{"slot":0,"carrier":"T-Mobile","service":{"operator":"T-Mobile"}}"""
    private val tests = listOf(
        // Automatic, LTE, 23.4/5.1: Standard Pass; held 3.0 up: Video Fail.
        """{"kind":"automatic","profile":null,"time":"2026-12-09T15:00:00-08:00","inFccHours":true,"start":{"lat":44.1,"lon":-121.5,"accuracyM":4.0,"speedMps":20.0},$sim,"network":"LTE","method":"Full test","server":"https://speed.example.org/backend","connected":true,"latencyIdleMs":40.0,"downMbps":23.4,"upMbps":5.1,"latencyLoadedMs":80.0,"jitterLoadedMs":6.5,"heldUpMbps":3.0,"videoLatencyMs":90.0,"verdicts":{"standard":"Fail","videoUplink":"Fail"},"durationMs":25400}""",
        // Automatic with no service, at night.
        """{"kind":"automatic","time":"2026-12-09T23:00:00-08:00","inFccHours":false,"start":{"lat":44.2,"lon":-121.6},$sim,"network":"None","connected":false,"failure":"no service","durationMs":3}""",
        // Video Uplink Spot Test: held 9.5 with 70 ms, so Pass; it goes in the Video layer only.
        """{"kind":"spot","profile":"Video Uplink","time":"2026-12-09T15:10:00-08:00","start":{"lat":44.3,"lon":-121.7},$sim,"network":"5G NSA","connected":true,"downMbps":80.0,"upMbps":12.0,"heldUpMbps":9.5,"videoLatencyMs":70.0}""",
        // Cancelled, and one with no GPS: both left out.
        """{"kind":"automatic","start":{"lat":44.4,"lon":-121.8},$sim,"network":"LTE","connected":true,"downMbps":1.0,"upMbps":1.0,"cancelled":true}""",
        """{"kind":"automatic","start":null,"end":null,$sim,"network":"LTE","connected":true,"downMbps":1.0,"upMbps":1.0}""",
        "not json, cut off when the phone di",
    )

    private val c = SpeedPoints.collect(tests.asSequence(), "Sample drive", emptyMap())

    private fun props(layer: Int, point: Int) = c.layers[layer].points[point].properties
    private fun text(layer: Int, point: Int, k: String) = (props(layer, point)[k] as JsonPrimitive).content

    @Test fun oneLayerPerProfileWithSpotTestsOnlyInTheirOwn() {
        assertEquals(listOf("SIM 1 T-Mobile · Speed: Standard", "SIM 1 T-Mobile · Speed: Video Uplink"), c.layers.map { it.title })
        assertEquals(2, c.layers[0].points.size)
        assertEquals(3, c.layers[1].points.size)
        assertEquals(1, c.cancelled)
        assertEquals(1, c.skippedNoGps)
        assertEquals("SignalProbe-20261209-150000-SIM1-T-Mobile-Speed-Standard",
            DriveNames.layerBaseName(null, "20261209-150000", c.layers[0]))
    }

    @Test fun verdictsAreJudgedAgainFromTheRawNumbers() {
        // The file said Fail; 23.4/5.1 on LTE passes today's Standard.
        assertEquals("Pass", text(0, 0, "verdict"))
        assertEquals("Pass: 23.4 down / 5.1 up Mbps", text(0, 0, "title"))
        assertEquals(SpeedPoints.PASS_HEX, text(0, 0, "marker-color"))
        assertEquals("Fail", text(1, 0, "verdict"))
        assertEquals("Fail: holds 3.0 Mbps up", text(1, 0, "title"))
        assertTrue("Judged from the 8-second upload" in text(1, 0, "description"))
        assertEquals("Pass", text(1, 2, "verdict"))
        assertEquals("Spot Test", text(1, 2, "testKind"))
        assertEquals(1.3, c.layers[1].points[2].symbol.scale)
    }

    @Test fun noConnectionIsBlackAndStillAFail() {
        assertEquals("No connection (no service)", text(0, 1, "title"))
        assertEquals("Fail", text(0, 1, "verdict"))
        assertEquals(SpeedPoints.NO_CONNECTION_HEX, text(0, 1, "marker-color"))
        assertEquals("No connection", c.layers[0].points[1].symbol.group)
        assertTrue("Outside the FCC's counted hours" in text(0, 1, "description"))
    }

    @Test fun onlyTheServerHostIsExported() {
        assertEquals("speed.example.org", text(0, 0, "testServer"))
        assertFalse(c.layers.flatMap { l -> l.points.map { it.feature.toString() } }.any { "/backend" in it })
    }

    @Test fun exportsCarryTheSpeedLayersInFoldersProblemsFirst() {
        val kml = DriveExports.kml(c.layers[0])
        assertTrue(kml.indexOf("<name>No connection (1)</name>") in 0 until kml.indexOf("<name>Pass (1)</name>"))
        assertTrue("icons/square-2e7d32.png" in kml)
        val empty = MapPoints.Collected(emptyList(), 0)
        assertEquals(2, DriveExports.geoJson(empty, null, "20261209-150000", c.layers).size)
        val pkg = DriveExports.takPackage(empty, null, "20261209-150000", c.layers)
        assertTrue(pkg != null && pkg.bytes.size > 100)
        assertEquals(2, DriveExports.kmz(empty, null, "20261209-150000", c.layers).size)
    }

    @Test fun oneDecimalEverywhere() {
        assertEquals("23.4", SpeedPoints.mbps(23.44))
        assertEquals("3.0", SpeedPoints.mbps(3.0))
        assertEquals("0.1", SpeedPoints.mbps(0.05))
        assertEquals("--", SpeedPoints.mbps(null))
    }

    @Test fun aTestPlacedWithoutGpsSaysItsPositionIsAnEstimate() {
        val indoor = """{"kind":"spot","profile":"Standard","time":"2026-12-10T10:00:00-08:00","start":{"lat":44.5,"lon":-123.0,"accuracyM":38.0,"source":"fused"},$sim,"network":"LTE","connected":true,"downMbps":30.0,"upMbps":5.0}"""
        val p = SpeedPoints.collect(sequenceOf(indoor), "Office", emptyMap()).layers[0].points[0].properties
        assertEquals("Wi-Fi/cell estimate", (p["locationSource"] as JsonPrimitive).content)
        assertTrue((p["description"] as JsonPrimitive).content.contains("Location: Wi-Fi/cell estimate ±38.0 m (no GPS fix)"))
        // Older tests have no source: GPS.
        assertEquals("GPS", text(0, 0, "locationSource"))
    }
}
