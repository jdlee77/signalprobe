package gov.oregon.odem.signalprobe

import org.json.JSONObject
import java.io.File
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/**
 * Writes the same per-SIM points as [GeoJsonExport] as KMZ, for ATAK/WinTAK/iTAK, Google Earth and ArcGIS.
 *
 * Inside each .kmz (a zip):
 *   doc.kml          - one folder per color band, so a TAK user can show only dead zones, say
 *   dots/<band>.png  - a pre-colored dot per band. Colors are baked into the images rather than
 *                      relying on KML icon tinting, which not every viewer honors.
 *
 * Each placemark has a title, a pop-up description, a timestamp, and every value as ExtendedData
 * (which ArcGIS turns into attribute fields).
 */
object KmzExport {

    /** Bands in the order folders appear: problems first. */
    private val folderOrder = listOf(Band.BLACK, Band.PURPLE, Band.RED, Band.ORANGE, Band.YELLOW, Band.GREEN, Band.GREY)

    /** Properties already shown in the title/description or meant only for GeoJSON viewers. */
    private val notData = setOf("title", "description", "marker-color", "marker-symbol")

    /**
     * @param icons PNG bytes for each band's dot (drawn by the app; any bytes work in tests)
     */
    fun export(runDir: File, outDir: File, icons: Map<Band, ByteArray>, minSpacingM: Double = 50.0): GeoJsonExport.Result =
        exportCollected(runDir, GeoJsonExport.collect(runDir, minSpacingM), outDir, icons)

    /** Writes already-collected layers, so callers that also need the layers read the recording once. */
    fun exportCollected(runDir: File, c: GeoJsonExport.Collected, outDir: File, icons: Map<Band, ByteArray>): GeoJsonExport.Result {
        outDir.mkdirs()
        val files = c.layers.map { layer ->
            val name = GeoJsonExport.baseName(runDir, layer)
            File(outDir, "$name.kmz").also { f ->
                ZipOutputStream(f.outputStream()).use { zip ->
                    // doc.kml must be the first entry: some viewers only read the first .kml they find.
                    zip.putNextEntry(ZipEntry("doc.kml"))
                    zip.write(kml(name, layer).toByteArray(Charsets.UTF_8))
                    zip.closeEntry()
                    icons.forEach { (band, png) ->
                        zip.putNextEntry(ZipEntry(iconPath(band))); zip.write(png); zip.closeEntry()
                    }
                }
            }
        }
        return GeoJsonExport.Result(files, c.layers.map { it.features.length() }, c.skippedNoGps)
    }

    fun iconPath(band: Band) = "dots/${band.name.lowercase()}.png"

    fun kml(docName: String, layer: GeoJsonExport.Layer): String {
        val byBand = linkedMapOf<Band, MutableList<JSONObject>>()
        for (i in 0 until layer.features.length()) {
            val f = layer.features.getJSONObject(i)
            val hex = f.getJSONObject("properties").getString("marker-color")
            val band = Band.entries.firstOrNull { it.hex == hex } ?: Band.GREY
            byBand.getOrPut(band) { mutableListOf() }.add(f)
        }

        val sb = StringBuilder()
        sb.append("""<?xml version="1.0" encoding="UTF-8"?>""").append('\n')
        sb.append("""<kml xmlns="http://www.opengis.net/kml/2.2"><Document>""").append('\n')
        sb.append("<name>").append(esc(docName)).append("</name>\n")
        for (band in Band.entries) {
            sb.append("""<Style id="${band.name.lowercase()}"><IconStyle><scale>0.7</scale>""")
            sb.append("""<Icon><href>${iconPath(band)}</href></Icon></IconStyle>""")
            sb.append("""<LabelStyle><scale>0</scale></LabelStyle></Style>""").append('\n')
        }
        for (band in folderOrder) {
            val features = byBand[band] ?: continue
            sb.append("<Folder><name>").append(esc("${band.label} (${features.size})")).append("</name>\n")
            features.forEach { placemark(sb, band, it) }
            sb.append("</Folder>\n")
        }
        sb.append("</Document></kml>\n")
        return sb.toString()
    }

    private fun placemark(sb: StringBuilder, band: Band, f: JSONObject) {
        val p = f.getJSONObject("properties")
        val coords = f.getJSONObject("geometry").getJSONArray("coordinates")
        sb.append("<Placemark>")
        sb.append("<name>").append(esc(p.optString("title"))).append("</name>")
        sb.append("<description>").append(esc(p.optString("description").replace("\n", "<br/>"))).append("</description>")
        p.optString("time").takeIf { it.isNotEmpty() }?.let { sb.append("<TimeStamp><when>").append(esc(it)).append("</when></TimeStamp>") }
        sb.append("<styleUrl>#").append(band.name.lowercase()).append("</styleUrl>")
        sb.append("<ExtendedData>")
        p.keys().forEach { k ->
            if (k in notData || p.isNull(k)) return@forEach
            sb.append("<Data name=\"").append(esc(k)).append("\"><value>").append(esc(p.get(k).toString())).append("</value></Data>")
        }
        sb.append("</ExtendedData>")
        sb.append("<Point><coordinates>").append(coords.getDouble(0)).append(',').append(coords.getDouble(1)).append("</coordinates></Point>")
        sb.append("</Placemark>\n")
    }

    /** XML-escapes text, so a carrier like "AT&T" can't break the file. */
    fun esc(s: String) = s.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;")
        .replace("\"", "&quot;").replace("'", "&apos;")
}
