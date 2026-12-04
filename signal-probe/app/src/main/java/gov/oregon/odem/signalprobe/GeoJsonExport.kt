package gov.oregon.odem.signalprobe

import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/**
 * Writes a recording's Map Layers (one per SIM and Link Type) as GeoJSON, for SARTopo/CalTopo or
 * ArcGIS. The rules that decide each point live in the shared rules module (MapPoints), used by the
 * Drive Test Viewer too; this file adapts them to the app's files and org.json.
 */
object GeoJsonExport {

    data class Result(val files: List<File>, val pointsPerFile: List<Int>, val skippedNoGps: Int)

    class Point(val feature: JSONObject, val symbol: Symbol, val link: LinkType)

    /** One Map Layer's points, already thinned. Each feature's "properties" hold every value. */
    class Layer(val slot: Int, val carrier: String, val link: LinkType, val points: List<Point>) {
        /** "SIM 1 T-Mobile · Cell" */
        val title get() = "SIM ${slot + 1} $carrier · ${link.label}"
        val features: JSONArray get() = JSONArray().also { a -> points.forEach { a.put(it.feature) } }
    }
    class Collected(val layers: List<Layer>, val skippedNoGps: Int)

    fun export(runDir: File, outDir: File, minSpacingM: Double = 50.0): Result {
        outDir.mkdirs()
        val c = collect(runDir, minSpacingM)
        val files = c.layers.map { layer ->
            File(outDir, "${baseName(runDir, layer)}.geojson").apply {
                writeText(JSONObject().put("type", "FeatureCollection").put("name", layer.title)
                    .put("features", layer.features).toString())
            }
        }
        return Result(files, c.layers.map { it.points.size }, c.skippedNoGps)
    }

    /** File name shared by every export format, without extension. */
    fun baseName(runDir: File, layer: Layer) =
        "${runBaseName(runDir)}-SIM${layer.slot + 1}-${safe(layer.carrier)}-${layer.link.label}"

    /** "SignalProbe-Hwy-20-Sisters-20261203-190000" when named, else "SignalProbe-20261203-190000". */
    fun runBaseName(runDir: File): String {
        val label = RunMeta.load(runDir).name?.let { RunMeta.safe(it) }?.takeIf { it.isNotEmpty() }
        return if (label == null) "SignalProbe-${runDir.name}" else "SignalProbe-$label-${runDir.name}"
    }

    /** Reads ticks.jsonl into Map Layers, used by the GeoJSON, KMZ and TAK exports. */
    fun collect(runDir: File, minSpacingM: Double = 50.0): Collected {
        val c = File(runDir, "ticks.jsonl").useLines { lines ->
            MapPoints.collect(lines, RunMeta.displayName(runDir), homePlmns(runDir), minSpacingM)
        }
        return Collected(c.layers.map { l -> Layer(l.slot, l.carrier, l.link, l.points.map(::toApp)) }, c.skippedNoGps)
    }

    /**
     * One second's map points (slot, layer carrier name, point), judged by the same rules as the
     * exports. Used for the Live Feed. Empty without a recent GPS fix.
     */
    fun tickPoints(tick: JSONObject, drive: String, homePlmn: Map<Int, String>): List<Triple<Int, String, Point>> {
        val t = MapPoints.parse(tick.toString()) ?: return emptyList()
        return MapPoints.tickPoints(t, drive, homePlmn).map { Triple(it.slot, it.carrier, toApp(it.point)) }
    }

    /** Each SIM's home network code (MCC+MNC) from device.json, by slot. */
    internal fun homePlmns(runDir: File): Map<Int, String> =
        MapPoints.homePlmns(File(runDir, "device.json").takeIf { it.exists() }?.readText())

    /** TelephonyManager network types: 13 LTE, 20 NR; display override 3 = 5G NSA, 5 = 5G+ / mmWave. */
    fun networkLabel(display: JSONObject?, hasNr: Boolean, hasLte: Boolean, legacy: String?): String =
        MapPoints.networkLabel(display?.optInt("networkType", 0), display?.optInt("override", 0), hasNr, hasLte, legacy)

    private fun toApp(p: MapPoints.Point) = Point(JSONObject(p.feature.toString()), p.symbol, p.link)

    private fun safe(s: String) = s.replace(Regex("[^A-Za-z0-9]+"), "-").trim('-').ifEmpty { "SIM" }
}
