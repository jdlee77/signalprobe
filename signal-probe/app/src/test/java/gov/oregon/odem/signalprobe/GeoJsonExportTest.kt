package gov.oregon.odem.signalprobe

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class GeoJsonExportTest {
    @get:Rule val tmp = TemporaryFolder()

    private fun sub(slot: Int, carrier: String, state: Int, rsrp: Int?, roaming: Boolean = false,
                    operator: String = carrier, satLevel: Int? = null, onSatellite: Boolean = false) = """
        {"slot":$slot,"carrier":"$carrier",
         "service":{"state":$state,"operator":"$operator","roaming":$roaming,"nonTerrestrial":$onSatellite},
         "signal":{"ageMs":800,"parts":[${if (rsrp == null) "" else """{"rat":"LTE","rsrp":$rsrp,"rsrq":-11,"rssnr":6}"""}]},
         "display":{"networkType":13,"override":0},
         "satellite":{"connected":$onSatellite,"detectedBy":${if (onSatellite) "\"Android 17 satellite report\"" else "null"},
           "checks":{"carrierSatelliteSignalLevel":${satLevel ?: "null"}}}}"""

    /** A tick ~[stepM] meters north of the previous one. */
    private fun tick(i: Int, stepM: Double, vararg subs: String, gpsAgeMs: Long = 500): String {
        val lat = 44.0 + i * stepM / 111_320.0
        return """{"time":"2026-12-03T19:00:${"%02d".format(i)}.000Z",
            "location":{"lat":$lat,"lon":-122.5,"accuracyM":4.0,"ageMs":$gpsAgeMs,"speedMps":26.8},
            "hex":{"road":"8a28f0000000fff","town":"8b28f0000000fff"},
            "subs":[${subs.joinToString(",")}]}""".replace("\n", " ")
    }

    private fun props(f: java.io.File) = JSONObject(f.readText()).getJSONArray("features").let { a ->
        (0 until a.length()).map { a.getJSONObject(it).getJSONObject("properties") }
    }

    @Test fun colorsByNetworkSizesByStrengthAndThinsByDistance() {
        val run = tmp.newFolder("20261203-190000")
        val fn = sub(1, "FirstNet", 0, -100)
        java.io.File(run, "ticks.jsonl").writeText(listOf(
            tick(0, 30.0, sub(0, "T-Mobile", 0, -85), fn),          // first point: kept
            tick(1, 30.0, sub(0, "T-Mobile", 0, -86), fn),          // 30 m on, same look: thinned
            tick(2, 30.0, sub(0, "T-Mobile", 0, -87), fn),          // 60 m from last kept: kept
            tick(3, 30.0, sub(0, "T-Mobile", 1, null), fn),         // No Service: kept (look changed)
            tick(4, 30.0, sub(0, "T-Mobile", 3, null), fn),         // radio off: discarded
            tick(5, 30.0, sub(0, "T-Mobile", 0, -80), fn, gpsAgeMs = 60_000), // stale GPS: skipped
        ).joinToString("\n"))

        val r = GeoJsonExport.export(run, tmp.newFolder("out"))

        assertEquals(listOf("2026-12-03_1900_Lane_SignalProbe_SIM1-T-Mobile-Cell.geojson",
            "2026-12-03_1900_Lane_SignalProbe_SIM2-FirstNet-Cell.geojson"), r.files.map { it.name })
        assertEquals(1, r.skippedNoGps)

        val tmo = props(r.files[0])
        assertEquals(listOf(Band.GREEN.hex, Band.GREEN.hex, MapStyle.NO_SERVICE_HEX), tmo.map { it.getString("marker-color") })
        assertEquals(listOf(1.5, 1.5, 1.5), tmo.map { it.getDouble("marker-size") })
        assertEquals(listOf("Strong", "Strong", "No service"), tmo.map { it.getString("strength") })

        val p = tmo[0]
        assertEquals("-85 dBm T-Mobile", p.getString("title"))
        assertEquals("SIM 1 T-Mobile · Cell", p.getString("layer"))
        assertEquals("LTE", p.getString("network"))
        assertEquals(60L, p.getLong("speedMph"))
        assertEquals("Drive Thu Dec 3, 7:00 PM", p.getString("drive"))

        // Color is coverage whatever the carrier: Fair is yellow, same size as every dot.
        val first = props(r.files[1])[0]
        assertEquals(Band.YELLOW.hex, first.getString("marker-color"))
        assertEquals(1.5, first.getDouble("marker-size"), 1e-9)
    }

    @Test fun roamingKeepsTheCoverageColorAndSaysSo() {
        val run = tmp.newFolder("20261203-190000")
        java.io.File(run, "ticks.jsonl").writeText(tick(0, 0.0, sub(0, "T-Mobile", 0, -101, roaming = true, operator = "AT&T")))

        val p = props(GeoJsonExport.export(run, tmp.newFolder("out")).files[0])[0]
        assertEquals(Band.YELLOW.hex, p.getString("marker-color"))
        assertTrue(p.getBoolean("roaming"))
        assertEquals("Fair, roaming", p.getString("colorMeaning"))
        assertEquals("AT&T", p.getString("carrier"))
        assertEquals("-101 dBm AT&T (roaming)", p.getString("title"))
    }

    /** First real drive: the SIM was named "T-Satellite" and the old app called every reading satellite. */
    @Test fun aSimNamedTSatelliteOnOrdinaryTowersStaysInTheCellLayer() {
        val run = tmp.newFolder("20261203-145018")
        val sim = { st: Int, rsrp: Int, op: String, active: Boolean ->
            sub(0, "T-Satellite", st, rsrp, operator = op).replace("\"carrierSatelliteSignalLevel\":null",
                "\"carrierSatelliteSignalLevel\":5,\"carrierSatelliteActive\":$active,\"androidFlag\":false,\"registrationFlag\":false,\"networkName\":\"$op\"") }
        java.io.File(run, "ticks.jsonl").writeText(listOf(
            tick(0, 100.0, sim(0, -87, "T-Mobile", false)),
            tick(1, 100.0, sim(0, -88, "T-Satellite", false)),     // name only: not satellite
            tick(2, 100.0, sim(0, -115, "T-Satellite", true)),     // Android 17 report on LTE: satellite
        ).joinToString("\n"))
        java.io.File(run, "device.json").writeText("""{"sims":[{"slot":0,"mcc":"310","mnc":"260"}]}""")

        val r = GeoJsonExport.export(run, tmp.newFolder("out"))
        // Layers are named for the home network, so "T-Satellite" never reads as satellite coverage.
        assertEquals(listOf("2026-12-03_1450_Lane_SignalProbe_SIM1-T-Mobile-Cell.geojson",
            "2026-12-03_1450_Lane_SignalProbe_SIM1-T-Mobile-Satellite.geojson"), r.files.map { it.name })
        assertEquals("SIM 1 T-Mobile · Cell", props(r.files[0])[0].getString("layer"))
        assertEquals(listOf("Terrestrial", "Terrestrial", "Terrestrial"), props(r.files[0]).map { it.getString("linkType") })
        val sat = props(r.files[1]).single()
        assertEquals("Android 17 satellite report", sat.getString("satelliteDetectedBy"))
        assertTrue(sat.isNull("satelliteLevel"))   // level 5 is not on Android's 0-4 scale
    }

    @Test fun satelliteGetsItsOwnLayerAndTheCellLayerSaysNoService() {
        val run = tmp.newFolder("20261203-190000")
        val onSat = sub(0, "T-Mobile", 0, -80, operator = "T-Mobile SpaceX", satLevel = 3, onSatellite = true)
        java.io.File(run, "ticks.jsonl").writeText(listOf(
            tick(0, 100.0, sub(0, "T-Mobile", 0, -95)),
            tick(1, 100.0, onSat),
        ).joinToString("\n"))

        val r = GeoJsonExport.export(run, tmp.newFolder("out"))
        assertEquals(listOf("2026-12-03_1900_Lane_SignalProbe_SIM1-T-Mobile-Cell.geojson",
            "2026-12-03_1900_Lane_SignalProbe_SIM1-T-Mobile-Satellite.geojson"), r.files.map { it.name })

        val cell = props(r.files[0])[1]
        assertEquals(MapStyle.NO_SERVICE_HEX, cell.getString("marker-color"))
        assertEquals("No Service", cell.getString("serviceStatus"))
        assertEquals("None", cell.getString("network"))
        assertEquals("Terrestrial", cell.getString("linkType"))
        assertFalse(cell.has("lteRsrp"))   // the satellite's numbers don't belong to the tower layer

        val sat = props(r.files[1]).single()
        assertEquals(MapStyle.SATELLITE_HEX, sat.getString("marker-color"))
        assertEquals("Satellite", sat.getString("linkType"))
        assertEquals("SIM 1 T-Mobile · Satellite", sat.getString("layer"))
        assertEquals(3, sat.getInt("satelliteLevel"))
        assertEquals("Android flag", sat.getString("satelliteDetectedBy"))
        assertEquals("T-Mobile SpaceX", sat.getString("carrier"))
        assertEquals(-80, sat.getInt("lteRsrp"))
        assertEquals(1.38, sat.getDouble("marker-size"), 1e-9)
    }
}
