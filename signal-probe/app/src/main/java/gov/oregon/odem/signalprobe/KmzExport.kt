package gov.oregon.odem.signalprobe

import java.io.File

/**
 * Writes the same Map Layers as [GeoJsonExport] as KMZ, one file per layer, for ATAK/WinTAK/iTAK,
 * Google Earth and ArcGIS. What goes inside each file is decided in the shared rules module
 * (DriveExports), so the Drive Test Viewer re-exports exactly the same files.
 */
object KmzExport {

    /** The KMZ is for ATAK and Google Earth maps, so it draws the Coverage Line alone, no dots. */
    fun export(runDir: File, outDir: File): GeoJsonExport.Result =
        exportCollected(runDir, GeoJsonExport.collect(runDir, MapPoints.Spacing.TAK), outDir)

    /** Writes already-collected layers, so callers that also need the layers read the recording once. */
    fun exportCollected(runDir: File, c: GeoJsonExport.Collected, outDir: File): GeoJsonExport.Result {
        val speed = GeoJsonExport.speedLayers(runDir)
        val files = GeoJsonExport.write(outDir, DriveExports.kmz(c.shared, RunMeta.load(runDir).name, runDir.name, speed))
        return GeoJsonExport.Result(files, GeoJsonExport.pointCounts(c, speed), c.skippedNoGps,
            linesPerFile = c.shared.layers.map { it.lines.size } + speed.map { 0 })
    }

    fun iconPath(icon: Icon) = DriveExports.iconPath(icon)

    fun kml(layer: GeoJsonExport.Layer): String = DriveExports.kml(layer.shared)

    /** XML-escapes text, so a carrier like "AT&T" can't break the file. */
    fun esc(s: String) = DriveExports.esc(s)
}
