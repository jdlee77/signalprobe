package gov.oregon.odem.signalprobe

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlin.math.roundToInt
import kotlin.math.roundToLong

/**
 * The export files for a Drive's Map Layers, made the same way by the app and the Drive Test Viewer:
 *
 *  - GeoJSON, one file per layer, for SARTopo/CalTopo or ArcGIS.
 *  - KMZ, one file per layer, for ATAK/WinTAK/iTAK, Google Earth and ArcGIS. Inside each .kmz:
 *      doc.kml          - the layer's Coverage Line (TAK files carry only the line, no dots), then any
 *                         points in folders by strength, problems first (speed tests)
 *      icons/<name>.png - the symbols: color is coverage (white center when roaming), shape is the SIM
 *                         (SIM 1 dot, other SIMs diamond, satellite ring), and the style's scale is
 *                         the signal strength. Colors are baked into the images rather than relying on
 *                         KML icon tinting, which not every viewer honors.
 *    Each placemark has a name (what ATAK shows when it is tapped), a pop-up description led by its title, a timestamp, and every value as ExtendedData
 *    (which ArcGIS turns into attribute fields).
 *  - A TAK data package (ATAK's "Data Package"; older docs say "Mission Package"): one .zip holding
 *    every layer's KMZ plus a manifest, so the whole drive imports into ATAK/WinTAK/iTAK in one step
 *    and can be sent to other TAK users or posted to a TAK server. Layout:
 *      MANIFEST/manifest.xml
 *      <package uid>/<date>_<time>_<counties>_<name>_SignalProbe_SIM1-<carrier>-Cell.kmz …
 *    The package itself is "<date>_<time>_<counties>_<name>_SignalProbe.zip" (DriveNames.mapBaseName).
 *    The package uid comes from the run name (DriveNames.packageUid), so exporting the same drive
 *    again replaces the earlier package in TAK.
 *
 *  - Speed Test layers (SpeedPoints), when the Drive has Speed Tests, are added after the signal
 *    layers in every format, one per Speed Profile.
 *
 * @param name the driver's name for the Drive, or null
 * @param runName the recording's folder name, e.g. "20261203-145018"
 * @param speed the Drive's Speed Test layers (SpeedPoints.collect), or none
 */
object DriveExports {

    class ExportFile(val name: String, val bytes: ByteArray)

    fun geoJson(c: MapPoints.Collected, name: String?, runName: String,
                speed: List<MapPoints.Layer> = emptyList()): List<ExportFile> = (c.layers + speed).map { layer ->
        val doc = JsonObject(linkedMapOf(
            "type" to JsonPrimitive("FeatureCollection"),
            "name" to JsonPrimitive(layer.title),
            "features" to JsonArray(layer.points.map { it.feature }),
        ))
        ExportFile("${DriveNames.layerBaseName(name, runName, c.counties, layer)}.geojson", doc.toString().encodeToByteArray())
    }

    fun kmz(c: MapPoints.Collected, name: String?, runName: String,
            speed: List<MapPoints.Layer> = emptyList()): List<ExportFile> = (c.layers + speed).map { layer ->
        val zip = ZipWriter()
        // doc.kml must be the first entry: some viewers only read the first .kml they find.
        zip.add("doc.kml", kml(layer, DriveNames.startLabel(runName)).encodeToByteArray())
        layer.points.map { it.symbol.icon }.distinct().forEach { icon -> zip.add(iconPath(icon), IconArt.png(icon)) }
        ExportFile("${DriveNames.layerBaseName(name, runName, c.counties, layer)}.kmz", zip.finish())
    }

    /** The whole Drive as one TAK data package, or null when no layer has points. */
    fun takPackage(c: MapPoints.Collected, name: String?, runName: String,
                   speed: List<MapPoints.Layer> = emptyList()): ExportFile? {
        val kmz = kmz(c, name, runName, speed)
        if (kmz.isEmpty()) return null
        val layers = c.layers + speed
        val uid = DriveNames.packageUid(runName)
        val title = DriveNames.packageTitle(name, runName, c.counties)
        val start = DriveNames.startLabel(runName)
        val zip = ZipWriter()
        zip.add("MANIFEST/manifest.xml", manifest(uid, title, kmz.zip(layers).map { (f, layer) -> "$uid/${f.name}" to layerName(layer, start) }).encodeToByteArray())
        kmz.forEach { zip.add("$uid/${it.name}", it.bytes) }
        return ExportFile("${DriveNames.mapBaseName(name, runName, c.counties)}.zip", zip.finish())
    }

    /** Properties already shown in the title/description or meant only for GeoJSON viewers. */
    private val notData = setOf("title", "description", "marker-color", "marker-size", "marker-symbol")

    fun iconPath(icon: Icon) = "icons/${icon.fileName}"

    private fun styleId(s: Symbol) = s.icon.fileName.removeSuffix(".png") + "-x" + (s.scale * 100).toInt()

    /** A layer's name in TAK: "2026-12-03 1450 · SIM 1 T-Mobile · Cell", so each Drive's layers stand apart in ATAK's lists. */
    fun layerName(layer: MapPoints.Layer, start: String?) = if (start.isNullOrEmpty()) layer.title else "$start · ${layer.title}"

    /** @param start the Drive's [DriveNames.startLabel], put before the layer's name; null for the title alone */
    fun kml(layer: MapPoints.Layer, start: String? = null): String {
        val order = layer.groups ?: if (layer.link == LinkType.SATELLITE) MapStyle.satelliteGroups else MapStyle.cellGroups
        val byGroup = layer.points.groupBy { it.symbol.group }

        val sb = StringBuilder()
        sb.append("""<?xml version="1.0" encoding="UTF-8"?>""").append('\n')
        sb.append("""<kml xmlns="http://www.opengis.net/kml/2.2"><Document>""").append('\n')
        sb.append("<name>").append(esc(layerName(layer, start))).append("</name>\n")
        layer.points.map { it.symbol }.distinctBy { styleId(it) }.forEach { s ->
            sb.append("""<Style id="${styleId(s)}"><IconStyle><scale>${decimal(s.scale)}</scale>""")
            sb.append("""<Icon><href>${iconPath(s.icon)}</href></Icon></IconStyle>""")
            sb.append("""<LabelStyle><scale>0</scale></LabelStyle></Style>""").append('\n')
        }
        // The Coverage Line (TAK files only): one colored line per stretch, before the dots.
        if (layer.lines.isNotEmpty()) {
            sb.append("<Folder><name>").append(esc("Coverage line (${layer.lines.size})")).append("</name>\n")
            layer.lines.forEach { line(sb, layer, it) }
            sb.append("</Folder>\n")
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

    private fun placemark(sb: StringBuilder, point: MapPoints.Point) {
        val p = point.properties
        val coords = point.feature.obj("geometry").arr("coordinates")
        fun text(k: String) = (p[k] as? JsonPrimitive)?.takeIf { it !is JsonNull }?.content ?: ""
        sb.append("<Placemark>")
        // The name is what ATAK shows when the dot is tapped ("Unnamed" without one). LabelStyle scale 0
        // keeps it off the map in Google Earth; ATAK may print it, but TAK files keep few dots now.
        sb.append("<name>").append(esc(text("title"))).append("</name>")
        val details = text("title") + "\n" + text("description")
        sb.append("<description>").append(esc(details.replace("\n", "<br/>"))).append("</description>")
        text("time").takeIf { it.isNotEmpty() }?.let { sb.append("<TimeStamp><when>").append(esc(it)).append("</when></TimeStamp>") }
        sb.append("<styleUrl>#").append(styleId(point.symbol)).append("</styleUrl>")
        sb.append("<ExtendedData>")
        for ((k, v) in p) {
            if (k in notData || v is JsonNull) continue
            val value = (v as? JsonPrimitive)?.content ?: v.toString()
            sb.append("<Data name=\"").append(esc(k)).append("\"><value>").append(esc(value)).append("</value></Data>")
        }
        sb.append("</ExtendedData>")
        val lon = (coords?.getOrNull(0) as? JsonPrimitive)?.content
        val lat = (coords?.getOrNull(1) as? JsonPrimitive)?.content
        sb.append("<Point><coordinates>").append(lon).append(',').append(lat).append("</coordinates></Point>")
        sb.append("</Placemark>\n")
    }


    /** KML colors are aabbggrr. */
    fun kmlColor(hex: String): String {
        val h = hex.removePrefix("#").lowercase()
        return "ff" + h.substring(4, 6) + h.substring(2, 4) + h.substring(0, 2)
    }

    /** "1.2 km" or "350 m". */
    fun distance(m: Double): String {
        if (m < 1000) return "${(m / 10).roundToInt() * 10} m"
        val tenths = (m / 100).roundToInt()   // whole numbers, so the phone and the viewer write the same text
        return "${tenths / 10}.${tenths % 10} km"
    }

    /** What a tapped Coverage Line stretch says, line by line: the same in the files, the viewer and the live feed. */
    fun lineDetails(layer: MapPoints.Layer, s: MapPoints.Stretch): List<String> =
        lineDetails(s.label, s.lengthM, layer.title, s.start, s.end)

    fun lineDetails(label: String, lengthM: Double, layerTitle: String, start: String?, end: String?): List<String> =
        listOf("$label · ${distance(lengthM)}", layerTitle, DriveClock.capturedLocal(start, end), DriveClock.capturedUtc(start, end))
            .filter { it.isNotEmpty() }

    /** A stretch's values as fields (ExtendedData; ArcGIS attribute fields). */
    fun lineData(layer: MapPoints.Layer, s: MapPoints.Stretch): List<Pair<String, String>> = listOf(
        "coverage" to s.label, "lengthM" to s.lengthM.roundToInt().toString(),
        "dateCaptured" to DriveClock.dateCaptured(s.start), "capturedLocal" to DriveClock.capturedLocal(s.start, s.end).removePrefix("Captured "),
        "start" to (s.start ?: ""), "end" to (s.end ?: ""), "layer" to layer.title)

    private fun line(sb: StringBuilder, layer: MapPoints.Layer, s: MapPoints.Stretch) {
        sb.append("<Placemark>")
        // The name is what ATAK shows when the line is tapped ("Unnamed" without one).
        sb.append("<name>").append(esc("${s.label} · ${distance(s.lengthM)}")).append("</name>")
        val details = lineDetails(layer, s).joinToString("\n")
        sb.append("<description>").append(esc(details.replace("\n", "<br/>"))).append("</description>")
        if (s.start != null && s.end != null) sb.append("<TimeSpan><begin>").append(esc(s.start)).append("</begin><end>").append(esc(s.end)).append("</end></TimeSpan>")
        // The color is written inside each line rather than shared by id: ATAK drew shared line
        // colors as plain white on a phone, and a color inside the line reaches it directly.
        sb.append("<Style><LineStyle><color>").append(kmlColor(s.hex)).append("</color><width>")
            .append(MapStyle.lineWidth(layer.link)).append("</width></LineStyle></Style>")
        sb.append("<ExtendedData>")
        for ((k, v) in lineData(layer, s))
            sb.append("<Data name=\"").append(k).append("\"><value>").append(esc(v)).append("</value></Data>")
        sb.append("</ExtendedData>")
        sb.append("<LineString><tessellate>1</tessellate><coordinates>")
        s.lonLat.joinTo(sb, " ") { (lon, lat) -> "${round6(lon)},${round6(lat)}" }
        sb.append("</coordinates></LineString></Placemark>\n")
    }

    private fun round6(d: Double): String = decimal((d * 1_000_000).roundToLong() / 1_000_000.0)

    /** @param contents pairs of (path inside the zip, display name) */
    fun manifest(uid: String, name: String, contents: List<Pair<String, String>>): String = buildString {
        append("""<?xml version="1.0" encoding="UTF-8"?>""").append('\n')
        append("""<MissionPackageManifest version="2">""").append('\n')
        append("  <Configuration>\n")
        append("""    <Parameter name="uid" value="${esc(uid)}"/>""").append('\n')
        append("""    <Parameter name="name" value="${esc(name)}"/>""").append('\n')
        append("""    <Parameter name="onReceiveImport" value="true"/>""").append('\n')
        append("""    <Parameter name="onReceiveDelete" value="false"/>""").append('\n')
        append("  </Configuration>\n")
        append("  <Contents>\n")
        contents.forEach { (path, display) ->
            append("""    <Content ignore="false" zipEntry="${esc(path)}">""").append('\n')
            append("""      <Parameter name="name" value="${esc(display)}"/>""").append('\n')
            append("""      <Parameter name="contentType" value="KML"/>""").append('\n')
            append("    </Content>\n")
        }
        append("  </Contents>\n")
        append("</MissionPackageManifest>\n")
    }

    /** XML-escapes text, so a carrier like "AT&T" can't break the file. */
    fun esc(s: String) = s.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;")
        .replace("\"", "&quot;").replace("'", "&apos;")

    /** A decimal written the same everywhere: 1.0 stays "1.0" (as the app always wrote it), 0.85 stays "0.85". */
    private fun decimal(d: Double): String {
        val whole = d.toLong()
        return if (d == whole.toDouble()) "$whole.0" else d.toString()
    }
}
