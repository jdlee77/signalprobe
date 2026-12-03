package gov.oregon.odem.signalprobe

import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File

/**
 * Not a check: writes sample GeoJSON and KMZ files from made-up readings, for trying imports in
 * SARTopo, ATAK, or Google Earth before a real drive. Runs only with SAMPLE_OUT set:
 *   SAMPLE_OUT=/some/dir SAMPLE_ICONS=/dots/dir ./gradlew testDebugUnitTest --tests '*SampleFiles*'
 */
class SampleFiles {
    @Test fun write() {
        val out = System.getenv("SAMPLE_OUT") ?: ""
        assumeTrue(out.isNotEmpty())
        val run = File(out, "20261203-sample").apply { mkdirs() }

        // A straight 12 km line east of Sweet Home: good signal, fading, a dead zone, emergency only, recovery.
        // FAKE DATA, not on a real road.
        val n = 400
        val ticks = (0 until n).joinToString("\n") { i ->
            val f = i / (n - 1.0)
            val lat = 44.397 + f * 0.02; val lon = -122.70 + f * 0.15
            val (tState, tRsrp) = when {
                f < 0.30 -> 0 to (-80 - (f * 80).toInt())
                f < 0.45 -> 0 to (-104 - ((f - 0.30) * 100).toInt())
                f < 0.60 -> 1 to null
                f < 0.70 -> 2 to null
                else -> 0 to (-112 + ((f - 0.70) * 80).toInt())
            }
            val fnRsrp = -88 - (f * 30).toInt()
            fun sub(slot: Int, carrier: String, st: Int, rsrp: Int?) =
                """{"slot":$slot,"carrier":"$carrier","service":{"state":$st,"operator":"$carrier"},""" +
                """"signal":{"ageMs":900,"parts":[${rsrp?.let { """{"rat":"LTE","rsrp":$it,"rsrq":-12,"rssnr":4}""" } ?: ""}]},""" +
                """"display":{"networkType":13,"override":0}}"""
            """{"time":"2026-12-03T19:%02d:%02d.000Z","location":{"lat":$lat,"lon":$lon,"accuracyM":4.0,"ageMs":400,"speedMps":26.8},""".format(i / 60, i % 60) +
                """"subs":[${sub(0, "T-Mobile", tState, tRsrp)},${sub(1, "FirstNet", 0, fnRsrp)}]}"""
        }
        File(run, "ticks.jsonl").writeText(ticks)

        // Dot images come from SAMPLE_ICONS (<band>.png, drawn outside the build); the app draws its own.
        val iconDir = File(System.getenv("SAMPLE_ICONS") ?: "")
        val icons = Band.entries.associateWith { File(iconDir, "${it.name.lowercase()}.png").readBytes() }
        GeoJsonExport.export(run, File(out))
        KmzExport.export(run, File(out), icons)
        TakPackageExport.export(run, File(out), icons)
    }
}
