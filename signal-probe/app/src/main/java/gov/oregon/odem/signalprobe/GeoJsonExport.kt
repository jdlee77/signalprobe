package gov.oregon.odem.signalprobe

import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/**
 * Writes a recording's Map Layers (one per SIM and Link Type) as GeoJSON, for SARTopo/CalTopo or
 * ArcGIS. The rules that decide each point and the file contents live in the shared rules module
 * (MapPoints, DriveExports), used by the Drive Test Viewer too; this file adapts them to the app's
 * folders and org.json.
 */
object GeoJsonExport {

    data class Result(val files: List<File>, val pointsPerFile: List<Int>, val skippedNoGps: Int,
                      /** Coverage Line stretches per file (KMZ, TAK package); empty for GeoJSON. */
                      val linesPerFile: List<Int> = emptyList(),
                      /** The counties the Drive went through (Counties), for TAK search words. */
                      val counties: List<String> = emptyList())

    class Point(val shared: MapPoints.Point) {
        val feature: JSONObject by lazy { JSONObject(shared.feature.toString()) }
        val symbol: Symbol get() = shared.symbol
        val link: LinkType get() = shared.link
    }

    /** One Map Layer's points, already thinned. Each feature's "properties" hold every value. */
    class Layer(val shared: MapPoints.Layer) {
        val slot get() = shared.slot
        val carrier get() = shared.carrier
        val link get() = shared.link
        val points = shared.points.map(::Point)
        /** "SIM 1 T-Mobile · Cell" */
        val title get() = shared.title
        val features: JSONArray get() = JSONArray().also { a -> points.forEach { a.put(it.feature) } }
    }

    class Collected(val shared: MapPoints.Collected) {
        val layers = shared.layers.map(::Layer)
        val skippedNoGps get() = shared.skippedNoGps
    }

    fun export(runDir: File, outDir: File): Result {
        val c = collect(runDir, MapPoints.Spacing.DETAILED)
        val speed = speedLayers(runDir)
        val files = write(outDir, DriveExports.geoJson(c.shared, RunMeta.load(runDir).name, runDir.name, speed))
        return Result(files, pointCounts(c, speed), c.skippedNoGps)
    }

    /** The Drive's Speed Test layers (one per Speed Profile) from speedtests.jsonl; none without Speed Tests. */
    fun speedLayers(runDir: File): List<MapPoints.Layer> {
        val f = File(runDir, "speedtests.jsonl")
        if (!f.exists()) return emptyList()
        return f.useLines { SpeedPoints.collect(it, RunMeta.displayName(runDir), homePlmns(runDir)).layers }
    }

    /** Points in each exported file: the signal layers, then the Speed Test layers. */
    internal fun pointCounts(c: Collected, speed: List<MapPoints.Layer>) = c.layers.map { it.points.size } + speed.map { it.points.size }

    /**
     * The raw Drive's file name: "SignalProbe-Hwy-20-Sisters-20261203-190000" when named, else
     * "SignalProbe-20261203-190000". Map files are named by DriveNames.mapBaseName instead.
     */
    fun runBaseName(runDir: File): String = DriveNames.runBaseName(RunMeta.load(runDir).name, runDir.name)

    /** Reads ticks.jsonl into Map Layers, used by the GeoJSON, KMZ and TAK exports, thinned by [spacing]. */
    fun collect(runDir: File, spacing: MapPoints.Spacing): Collected = Collected(
        File(runDir, "ticks.jsonl").useLines { lines ->
            MapPoints.collect(lines, RunMeta.displayName(runDir), homePlmns(runDir), spacing)
        })

    /**
     * One second's map points (slot, layer carrier name, point), judged by the same rules as the
     * exports. Used for the Live Feed. Empty without a recent GPS fix.
     */
    fun tickPoints(tick: JSONObject, drive: String, homePlmn: Map<Int, String>): List<Triple<Int, String, Point>> {
        val t = MapPoints.parse(tick.toString()) ?: return emptyList()
        return MapPoints.tickPoints(t, drive, homePlmn).map { Triple(it.slot, it.carrier, Point(it.point)) }
    }

    /** Each SIM's home network code (MCC+MNC) from device.json, by slot. */
    internal fun homePlmns(runDir: File): Map<Int, String> =
        MapPoints.homePlmns(File(runDir, "device.json").takeIf { it.exists() }?.readText())

    /** TelephonyManager network types: 13 LTE, 20 NR; display override 3 = 5G NSA, 5 = 5G+ / mmWave. */
    fun networkLabel(display: JSONObject?, hasNr: Boolean, hasLte: Boolean, legacy: String?): String =
        MapPoints.networkLabel(display?.optInt("networkType", 0), display?.optInt("override", 0), hasNr, hasLte, legacy)

    /** Writes export files into [outDir]. */
    internal fun write(outDir: File, files: List<DriveExports.ExportFile>): List<File> {
        outDir.mkdirs()
        return files.map { File(outDir, it.name).apply { writeBytes(it.bytes) } }
    }
}
