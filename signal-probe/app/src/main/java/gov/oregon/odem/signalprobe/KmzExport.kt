package gov.oregon.odem.signalprobe

import java.io.File
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/**
 * Writes the same Map Layers as [GeoJsonExport] as KMZ, one file per layer, for ATAK/WinTAK/iTAK,
 * Google Earth and ArcGIS.
 *
 * Inside each .kmz (a zip):
 *   doc.kml          - the layer's points in folders by strength, problems first, so a TAK user
 *                      can show only the dead zones
 *   icons/<name>.png - the symbols: color is whose network (lighter when roaming), shape is the SIM
 *                      (SIM 1 dot, other SIMs diamond, satellite ring), and the style's scale is
 *                      the signal strength. Colors are baked into the images rather than relying on
 *                      KML icon tinting, which not every viewer honors.
 *
 * Each placemark has a title, a pop-up description, a timestamp, and every value as ExtendedData
 * (which ArcGIS turns into attribute fields).
 */
object KmzExport {

    /** Properties already shown in the title/description or meant only for GeoJSON viewers. */
    private val notData = setOf("title", "description", "marker-color", "marker-size", "marker-symbol")

    fun export(runDir: File, outDir: File, minSpacingM: Double = 50.0): GeoJsonExport.Result =
        exportCollected(runDir, GeoJsonExport.collect(runDir, minSpacingM), outDir)

    /** Writes already-collected layers, so callers that also need the layers read the recording once. */
    fun exportCollected(runDir: File, c: GeoJsonExport.Collected, outDir: File): GeoJsonExport.Result {
        outDir.mkdirs()
        val files = c.layers.map { layer ->
            File(outDir, "${GeoJsonExport.baseName(runDir, layer)}.kmz").also { f ->
                ZipOutputStream(f.outputStream()).use { zip ->
                    // doc.kml must be the first entry: some viewers only read the first .kml they find.
                    zip.putNextEntry(ZipEntry("doc.kml"))
                    zip.write(kml(layer).toByteArray(Charsets.UTF_8))
                    zip.closeEntry()
                    layer.points.map { it.symbol.icon }.distinct().forEach { icon ->
                        zip.putNextEntry(ZipEntry(iconPath(icon))); zip.write(IconArt.png(icon)); zip.closeEntry()
                    }
                }
            }
        }
        return GeoJsonExport.Result(files, c.layers.map { it.points.size }, c.skippedNoGps)
    }

    fun iconPath(icon: Icon) = "icons/${icon.fileName}"

    private fun styleId(s: Symbol) = icon(s).removeSuffix(".png") + "-x" + (s.scale * 100).toInt()
    private fun icon(s: Symbol) = s.icon.fileName

    fun kml(layer: GeoJsonExport.Layer): String {
        val order = if (layer.link == LinkType.SATELLITE) MapStyle.satelliteGroups else MapStyle.cellGroups
        val byGroup = layer.points.groupBy { it.symbol.group }

        val sb = StringBuilder()
        sb.append("""<?xml version="1.0" encoding="UTF-8"?>""").append('\n')
        sb.append("""<kml xmlns="http://www.opengis.net/kml/2.2"><Document>""").append('\n')
        sb.append("<name>").append(esc(layer.title)).append("</name>\n")
        layer.points.map { it.symbol }.distinctBy { styleId(it) }.forEach { s ->
            sb.append("""<Style id="${styleId(s)}"><IconStyle><scale>${s.scale}</scale>""")
            sb.append("""<Icon><href>${iconPath(s.icon)}</href></Icon></IconStyle>""")
            sb.append("""<LabelStyle><scale>0</scale></LabelStyle></Style>""").append('\n')
        }
        for (group in order + (byGroup.keys - order.toSet())) {
            val points = byGroup[group] ?: continue
            sb.append("<Folder><name>").append(esc("$group (${points.size})")).append("</name>\n")
            points.forEach { placemark(sb, it) }
            sb.append("</Folder>\n")
        }
        sb.append("</Document></kml>\n")
        return sb.toString()
    }

    private fun placemark(sb: StringBuilder, point: GeoJsonExport.Point) {
        val f = point.feature
        val p = f.getJSONObject("properties")
        val coords = f.getJSONObject("geometry").getJSONArray("coordinates")
        sb.append("<Placemark>")
        sb.append("<name>").append(esc(p.optString("title"))).append("</name>")
        sb.append("<description>").append(esc(p.optString("description").replace("\n", "<br/>"))).append("</description>")
        p.optString("time").takeIf { it.isNotEmpty() }?.let { sb.append("<TimeStamp><when>").append(esc(it)).append("</when></TimeStamp>") }
        sb.append("<styleUrl>#").append(styleId(point.symbol)).append("</styleUrl>")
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
