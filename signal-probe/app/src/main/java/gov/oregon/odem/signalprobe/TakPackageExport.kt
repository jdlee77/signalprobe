package gov.oregon.odem.signalprobe

import java.io.File

/**
 * A TAK data package: one .zip holding every Map Layer's KMZ plus a manifest, so the whole drive
 * imports into ATAK/WinTAK/iTAK in one step. The contents are decided in the shared rules module
 * (DriveExports), so the Drive Test Viewer makes the same package with the same id, and a package
 * re-exported from either replaces the earlier one in TAK.
 */
object TakPackageExport {

    fun packageUid(runDir: File): String = DriveNames.packageUid(runDir.name)

    /** The Coverage Line alone, no dots, so a whole drive stays light and clean on ATAK maps. */
    fun export(runDir: File, outDir: File): GeoJsonExport.Result {
        val c = GeoJsonExport.collect(runDir, MapPoints.Spacing.TAK)
        val speed = GeoJsonExport.speedLayers(runDir)
        val pkg = DriveExports.takPackage(c.shared, RunMeta.load(runDir).name, runDir.name, speed)
            ?: return GeoJsonExport.Result(emptyList(), emptyList(), c.skippedNoGps)
        val files = GeoJsonExport.write(outDir, listOf(pkg))
        return GeoJsonExport.Result(files, listOf(GeoJsonExport.pointCounts(c, speed).sum()), c.skippedNoGps,
            linesPerFile = listOf(c.shared.layers.sumOf { it.lines.size }), counties = c.shared.counties)
    }

    /** @param contents pairs of (path inside the zip, display name) */
    fun manifest(uid: String, name: String, contents: List<Pair<String, String>>): String =
        DriveExports.manifest(uid, name, contents)
}
