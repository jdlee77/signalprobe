package gov.oregon.odem.signalprobe

import java.io.File
import java.util.UUID
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/**
 * A TAK data package (ATAK calls it a "Data Package"; older docs say "Mission Package"): one .zip
 * holding every Map Layer's KMZ (each SIM's Cell layer, plus its Satellite layer if it used satellite)
 * plus a manifest, so the whole drive imports into ATAK/WinTAK/iTAK in one
 * step and can be sent to other TAK users or posted to a TAK server (e.g. ORTAK) from ATAK's
 * Data Packages tool.
 *
 * Layout inside the zip:
 *   MANIFEST/manifest.xml
 *   <package uid>/SignalProbe-<run>-SIM1-<carrier>-Cell.kmz
 *   <package uid>/SignalProbe-<run>-SIM1-<carrier>-Satellite.kmz
 *   <package uid>/SignalProbe-<run>-SIM2-<carrier>-Cell.kmz …
 *
 * The package uid is derived from the recording's name, so exporting the same drive again replaces
 * the earlier package in TAK instead of adding a duplicate, even after renaming the drive.
 */
object TakPackageExport {

    fun packageUid(runDir: File): String = UUID.nameUUIDFromBytes("signal-probe:${runDir.name}".toByteArray()).toString()

    fun export(runDir: File, outDir: File, minSpacingM: Double = 50.0): GeoJsonExport.Result {
        outDir.mkdirs()
        val kmzDir = File(outDir, "kmz-for-package").apply { deleteRecursively(); mkdirs() }
        val collected = GeoJsonExport.collect(runDir, minSpacingM)
        val kmz = KmzExport.exportCollected(runDir, collected, kmzDir)
        if (kmz.files.isEmpty()) return GeoJsonExport.Result(emptyList(), emptyList(), kmz.skippedNoGps)

        val uid = packageUid(runDir)
        val sims = collected.layers.map { "SIM ${it.slot + 1} ${it.carrier}" }.distinct().joinToString(", ")
        val label = RunMeta.load(runDir).name
        val name = if (label != null) "$label ($sims)" else "Signal Probe ${runDir.name} ($sims)"
        val out = File(outDir, "${GeoJsonExport.runBaseName(runDir)}-TAK.zip")

        ZipOutputStream(out.outputStream()).use { zip ->
            zip.putNextEntry(ZipEntry("MANIFEST/manifest.xml"))
            zip.write(manifest(uid, name, kmz.files.zip(collected.layers).map { (f, layer) -> "$uid/${f.name}" to layer.title }).toByteArray(Charsets.UTF_8))
            zip.closeEntry()
            kmz.files.forEach { f ->
                zip.putNextEntry(ZipEntry("$uid/${f.name}")); f.inputStream().use { it.copyTo(zip) }; zip.closeEntry()
            }
        }
        kmzDir.deleteRecursively()
        return GeoJsonExport.Result(listOf(out), listOf(kmz.pointsPerFile.sum()), kmz.skippedNoGps)
    }

    /** @param contents pairs of (path inside the zip, display name) */
    fun manifest(uid: String, name: String, contents: List<Pair<String, String>>): String = buildString {
        append("""<?xml version="1.0" encoding="UTF-8"?>""").append('\n')
        append("""<MissionPackageManifest version="2">""").append('\n')
        append("  <Configuration>\n")
        append("""    <Parameter name="uid" value="${KmzExport.esc(uid)}"/>""").append('\n')
        append("""    <Parameter name="name" value="${KmzExport.esc(name)}"/>""").append('\n')
        append("""    <Parameter name="onReceiveImport" value="true"/>""").append('\n')
        append("""    <Parameter name="onReceiveDelete" value="false"/>""").append('\n')
        append("  </Configuration>\n")
        append("  <Contents>\n")
        contents.forEach { (path, display) ->
            append("""    <Content ignore="false" zipEntry="${KmzExport.esc(path)}">""").append('\n')
            append("""      <Parameter name="name" value="${KmzExport.esc(display)}"/>""").append('\n')
            append("""      <Parameter name="contentType" value="KML"/>""").append('\n')
            append("    </Content>\n")
        }
        append("  </Contents>\n")
        append("</MissionPackageManifest>\n")
    }
}
