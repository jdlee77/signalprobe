package gov.oregon.odem.signalprobe

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class GeoJsonExportTest {
    @get:Rule val tmp = TemporaryFolder()

    /** A tick ~[stepM] meters north of the previous one, with one T-Mobile SIM and one FirstNet SIM. */
    private fun tick(i: Int, stepM: Double, tmoState: Int, tmoRsrp: Int?, gpsAgeMs: Long = 500): String {
        val lat = 44.0 + i * stepM / 111_320.0
        fun sub(slot: Int, carrier: String, state: Int, rsrp: Int?) = """
            {"slot":$slot,"carrier":"$carrier",
             "service":{"state":$state,"operator":"$carrier"},
             "signal":{"ageMs":800,"parts":[${if (rsrp == null) "" else """{"rat":"LTE","rsrp":$rsrp,"rsrq":-11,"rssnr":6}"""}]},
             "display":{"networkType":13,"override":0}}"""
        return """{"time":"2026-12-03T19:00:${"%02d".format(i)}.000Z",
            "location":{"lat":$lat,"lon":-122.5,"accuracyM":4.0,"ageMs":$gpsAgeMs,"speedMps":26.8},
            "hex":{"road":"8a28f0000000fff","town":"8b28f0000000fff"},
            "subs":[${sub(0, "T-Mobile", tmoState, tmoRsrp)},${sub(1, "FirstNet", 0, -100)}]}"""
            .replace("\n", " ")
    }

    @Test fun writesOneColoredFilePerSimAndThinsByDistance() {
        val run = tmp.newFolder("20261203-190000")
        val lines = listOf(
            tick(0, 30.0, 0, -85),          // first point: kept
            tick(1, 30.0, 0, -86),          // 30 m on, same color: thinned
            tick(2, 30.0, 0, -87),          // 60 m from last kept: kept
            tick(3, 30.0, 1, null),         // T-Mobile drops to No Service: kept (color changed)
            tick(4, 30.0, 3, null),         // radio off: discarded
            tick(5, 30.0, 0, -80, gpsAgeMs = 60_000), // stale GPS: skipped
        )
        java.io.File(run, "ticks.jsonl").writeText(lines.joinToString("\n"))

        val r = GeoJsonExport.export(run, tmp.newFolder("out"))

        assertEquals(2, r.files.size)
        assertEquals("SignalProbe-20261203-190000-SIM1-T-Mobile.geojson", r.files[0].name)
        assertEquals(1, r.skippedNoGps)

        val tmo = JSONObject(r.files[0].readText()).getJSONArray("features")
        assertEquals(3, tmo.length())
        val colors = (0 until tmo.length()).map { tmo.getJSONObject(it).getJSONObject("properties").getString("marker-color") }
        assertEquals(listOf(Band.GREEN.hex, Band.GREEN.hex, Band.BLACK.hex), colors)

        val first = tmo.getJSONObject(0)
        val coords = first.getJSONObject("geometry").getJSONArray("coordinates")
        assertEquals(-122.5, coords.getDouble(0), 1e-9)   // GeoJSON is longitude first
        assertEquals(44.0, coords.getDouble(1), 1e-9)
        val p = first.getJSONObject("properties")
        assertEquals("-85 dBm T-Mobile", p.getString("title"))
        assertEquals("LTE", p.getString("network"))
        assertEquals(60L, p.getLong("speedMph"))
        assertEquals("Drive Thu Dec 3, 7:00 PM", p.getString("drive"))

        val firstNet = JSONObject(r.files[1].readText()).getJSONArray("features")
        assertEquals(Band.YELLOW.hex, firstNet.getJSONObject(0).getJSONObject("properties").getString("marker-color"))
    }
}
