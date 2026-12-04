package gov.oregon.odem.signalprobe

import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File

/**
 * Not a check: writes sample GeoJSON, KMZ and TAK files from made-up readings, for trying imports in
 * SARTopo, ATAK, or Google Earth before a real drive. Runs only with SAMPLE_OUT set:
 *   SAMPLE_OUT=/some/dir ./gradlew testDebugUnitTest --tests '*SampleFiles*'
 */
class SampleFiles {
    @Test fun write() {
        val out = System.getenv("SAMPLE_OUT") ?: ""
        assumeTrue(out.isNotEmpty())
        val run = File(out, "20261203-sample").apply { mkdirs() }

        // A straight 12 km line east of Sweet Home. FAKE DATA, not on a real road.
        // T-Mobile: strong, fading, roaming on AT&T, T-Satellite through a dead zone, no service,
        // emergency only, degraded, recovery. FirstNet: slow fade with a no-service gap.
        val n = 400
        val ticks = (0 until n).joinToString("\n") { i ->
            val f = i / (n - 1.0)
            val lat = 44.397 + f * 0.02; val lon = -122.70 + f * 0.15
            data class T(val state: Int, val rsrp: Int?, val roam: Boolean = false, val op: String = "T-Mobile", val sat: Int? = null)
            val t = when {
                f < 0.25 -> T(0, -80 - (f * 100).toInt())
                f < 0.35 -> T(0, -100 - ((f - 0.25) * 80).toInt(), roam = true, op = "AT&T")
                f < 0.55 -> T(0, -95, op = "T-Mobile SpaceX", sat = 2 + ((f * 40).toInt() % 3))
                f < 0.62 -> T(1, null)
                f < 0.68 -> T(2, null)
                else -> T(0, -117 + ((f - 0.68) * 90).toInt())
            }
            val (fnState, fnRsrp) = if (f in 0.40..0.50) 1 to null else 0 to (-88 - (f * 26).toInt())
            fun sub(slot: Int, carrier: String, st: Int, rsrp: Int?, roam: Boolean, op: String, sat: Int?) =
                """{"slot":$slot,"carrier":"$carrier","service":{"state":$st,"operator":"$op","roaming":$roam,"nonTerrestrial":${sat != null}},""" +
                """"signal":{"ageMs":900,"parts":[${rsrp?.let { """{"rat":"LTE","rsrp":$it,"rsrq":-12,"rssnr":4}""" } ?: ""}]},""" +
                """"display":{"networkType":13,"override":0},""" +
                """"satellite":{"connected":${sat != null},"detectedBy":${if (sat != null) "\"Android 17 satellite report\"" else "null"},""" +
                """"checks":{"carrierSatelliteSignalLevel":${sat ?: "null"}}}}"""
            """{"time":"2026-12-03T19:%02d:%02d.000Z","location":{"lat":$lat,"lon":$lon,"accuracyM":4.0,"ageMs":400,"speedMps":26.8},""".format(i / 60, i % 60) +
                """"subs":[${sub(0, "T-Mobile", t.state, t.rsrp, t.roam, t.op, t.sat)},${sub(1, "FirstNet", fnState, fnRsrp, false, "FirstNet", null)}]}"""
        }
        File(run, "ticks.jsonl").writeText(ticks)

        GeoJsonExport.export(run, File(out))
        KmzExport.export(run, File(out))
        TakPackageExport.export(run, File(out))
    }
}
