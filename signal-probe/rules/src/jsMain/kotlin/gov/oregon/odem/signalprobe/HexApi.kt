@file:OptIn(ExperimentalJsExport::class)

package gov.oregon.odem.signalprobe

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonPrimitive

/**
 * What the Drive Test Viewer's hex map calls (step V3). It runs in the viewer's background worker:
 * [analyzeDrive] reads one recording once for both its Quality Flags and its hex counts, and
 * [HexLibrary] keeps every Drive's counts to answer map queries and write the Hex Summary export.
 */
@JsExport
class DriveAnalysis(
    /** Quality Flags, as [qualityOf] gives them. */
    val quality: String,
    /** The Drive's hex counts (HexSummary.encode), to keep between visits. */
    val tallies: String,
    /** Phone Placement label, or null. */
    val placement: String?,
)

@JsExport
fun analyzeDrive(ticksJsonl: String, deviceJson: String?, metaJson: String?): DriveAnalysis {
    val ticks = ticksJsonl.lineSequence().mapNotNull { MapPoints.parse(it) }.toList()
    val meta = metaJson?.let { MapPoints.parse(it) }
    val home = MapPoints.homePlmns(deviceJson)
    val q = QualityCheck.check(ticks, meta, home)
    return DriveAnalysis(qualityText(q), HexSummary.encode(HexSummary.tally(ticks, home)), q.placement?.label)
}

/** Files as one ZIP (stored; the viewer compresses it before download). */
@JsExport
fun zipTexts(names: Array<String>, texts: Array<String>): ByteArray =
    ZipWriter().apply { names.indices.forEach { add(names[it], texts[it].encodeToByteArray()) } }.finish()

@JsExport
class HexLibrary {
    private val drives = linkedMapOf<String, HexSummary.DriveTallies>()

    fun add(id: String, placement: String?, talliesJson: String) {
        drives[id] = HexSummary.DriveTallies(id, placement, HexSummary.decode(talliesJson))
    }

    fun remove(id: String) { drives.remove(id) }

    fun has(id: String): Boolean = id in drives

    private fun chosen(excludedJson: String): Collection<HexSummary.DriveTallies> {
        val excluded = (MapPoints.parseAny(excludedJson) as? JsonArray)?.map { it.jsonPrimitive.content }?.toSet().orEmpty()
        return drives.values.filter { it.id !in excluded }
    }

    /**
     * What there is to choose from, over the Drives that are not excluded:
     * {"carriers": [{"name", "links": ["Cell", "Satellite"]}], "months": ["2026-12"…], "placements": […], "drives": n}
     */
    fun facetsJson(excludedJson: String): String {
        val ds = chosen(excludedJson)
        val carriers = linkedMapOf<String, MutableSet<String>>()
        val months = mutableSetOf<String>()
        for (d in ds) for (k in d.tallies.keys) { carriers.getOrPut(k.carrier) { mutableSetOf() } += k.link.label; months += k.month }
        return JsonObject(mapOf(
            "carriers" to JsonArray(carriers.entries.sortedBy { it.key }.map { (c, links) ->
                JsonObject(mapOf("name" to JsonPrimitive(c), "links" to JsonArray(LinkType.entries.filter { it.label in links }.map { JsonPrimitive(it.label) })))
            }),
            "months" to JsonArray(months.sorted().map { JsonPrimitive(it) }),
            "placements" to JsonArray(ds.map { HexSummary.placementOf(it) }.distinct().sorted().map { JsonPrimitive(it) }),
            "drives" to JsonPrimitive(ds.size),
        )).toString()
    }

    /**
     * Every hex for a query: [{"h" hex, "n" readings, "d" drives, "ns"/"st"/"r" No Service, stale and
     * roaming %, "m"/"w" median and worst 10% ("NS" for No Service), "mc"/"wc" their colors,
     * "mt"/"wt" their words, "lc" Low Confidence, "mo" months}].
     * Query: {"size", "carrier", "link", "months" (or null), "placements", "includeStale",
     * "minReadings", "minDrives", "spacing" (Reading Spacing in meters, 0 = every Reading)}.
     */
    fun summariesJson(queryJson: String, excludedJson: String): String {
        val q = query(queryJson)
        return JsonArray(HexSummary.summarize(chosen(excludedJson), q).map { statsJson(it, q.link) }).toString()
    }

    /** The hexes on the map for a query, as GeoJSON polygons. [geometryJson]: {"<hex>": [[lon, lat]…]}. */
    fun mapGeoJson(queryJson: String, excludedJson: String, geometryJson: String): String {
        val q = query(queryJson)
        val geometry = MapPoints.parse(geometryJson)
        return featureCollection(HexSummary.summarize(chosen(excludedJson), q).mapNotNull { s ->
            val ring = geometry?.get(s.hex) as? JsonArray ?: return@mapNotNull null
            val (mc, mt) = HexSummary.look(s.median, q.link)
            val (_, wt) = HexSummary.look(s.worst10, q.link)
            feature(ring, linkedMapOf(
                "hexId" to JsonPrimitive(s.hex), "hexSize" to JsonPrimitive(q.size.key), "simCarrier" to JsonPrimitive(q.carrier),
                "linkType" to JsonPrimitive(if (q.link == LinkType.CELL) "Terrestrial" else "Satellite"),
                "months" to JsonPrimitive(s.months.joinToString(", ")), "readings" to JsonPrimitive(s.readings),
                "drives" to JsonPrimitive(s.drives), "lowConfidence" to JsonPrimitive(s.lowConfidence),
                "median" to JsonPrimitive(mt), "worst10" to JsonPrimitive(wt),
                "noServicePct" to JsonPrimitive(HexSummary.share(s.noService, s.readings)),
                "includesStale" to JsonPrimitive(q.includeStale), "fill" to JsonPrimitive(mc),
            ))
        })
    }

    /** The hexes the export of one size covers, so the viewer can work out their shapes. */
    fun exportHexIds(size: String, excludedJson: String): String =
        JsonArray(chosen(excludedJson).flatMap { d -> d.tallies.keys.filter { it.size.key == size }.map { it.hex } }
            .distinct().map { JsonPrimitive(it) }).toString()

    /**
     * The Hex Summary export for one size: [GeoJSON text, CSV text], one row per hex, SIM carrier,
     * Link Type, month and Phone Placement (HexSummary.EXPORT_COLUMNS).
     */
    fun exportFiles(size: String, excludedJson: String, geometryJson: String, minReadings: Int, minDrives: Int, spacing: Int): Array<String> {
        val rows = HexSummary.exportRows(chosen(excludedJson), HexSummary.Size.of(size), minReadings, minDrives, spacing)
        val geometry = MapPoints.parse(geometryJson)
        val cols = HexSummary.EXPORT_COLUMNS
        val csv = StringBuilder(cols.joinToString(",") + ",centerLat,centerLon\r\n")
        val features = mutableListOf<JsonObject>()
        for (r in rows) {
            val values = HexSummary.exportValues(r)
            val ring = geometry?.get(r.key.hex) as? JsonArray
            val center = ring?.let { center(it) }
            csv.append((values + listOf(center?.first, center?.second)).joinToString(",") { csvCell(it) }).append("\r\n")
            if (ring != null) features += feature(ring, linkedMapOf<String, kotlinx.serialization.json.JsonElement>().apply {
                cols.forEachIndexed { i, c -> put(c, jsonOf(values[i])) }
            })
        }
        return arrayOf(featureCollection(features), csv.toString())
    }

    /**
     * The change map (V4) for a query that also has "before" and "after" (month lists) and "stat"
     * ("median" or "worst"): [{"h" hex, "k" kind key, "c" color, "t" words, "lc" Low Confidence,
     * "dl" change in dB or levels, "dns" change in no-service points, "b"/"a" each period's
     * {"t" words, "n" readings, "d" drives, "ns" no-service %, "mo" months} or null}].
     */
    fun changesJson(queryJson: String, excludedJson: String): String {
        val (q, before, after, worst) = changeQuery(queryJson)
        fun side(s: HexSummary.Stats?) = if (s == null) JsonNull else JsonObject(mapOf(
            "t" to JsonPrimitive(HexSummary.look(HexChange.value(s, worst), q.link).second),
            "n" to JsonPrimitive(s.readings), "d" to JsonPrimitive(s.drives),
            "ns" to JsonPrimitive(HexSummary.share(s.noService, s.readings)), "st" to JsonPrimitive(HexSummary.share(s.stale, s.readings)),
            "lc" to JsonPrimitive(s.lowConfidence), "mo" to JsonArray(s.months.map { JsonPrimitive(it) }),
        ))
        return JsonArray(HexChange.compare(chosen(excludedJson), q, before, after, worst).map { c ->
            JsonObject(mapOf(
                "h" to JsonPrimitive(c.hex), "k" to JsonPrimitive(c.kind.key), "c" to JsonPrimitive(c.kind.hex),
                "t" to JsonPrimitive(c.kind.label), "lc" to JsonPrimitive(c.lowConfidence),
                "dl" to (c.delta?.let { JsonPrimitive(it) } ?: JsonNull), "dns" to (c.noServiceDelta?.let { JsonPrimitive(it) } ?: JsonNull),
                "b" to side(c.before), "a" to side(c.after),
            ))
        }).toString()
    }

    /** The change map as [GeoJSON text, CSV text], one row per hex (HexChange.EXPORT_COLUMNS). */
    fun changeFiles(queryJson: String, excludedJson: String, geometryJson: String): Array<String> {
        val (q, before, after, worst) = changeQuery(queryJson)
        val geometry = MapPoints.parse(geometryJson)
        val cols = HexChange.EXPORT_COLUMNS
        val csv = StringBuilder(cols.joinToString(",") + ",centerLat,centerLon\r\n")
        val features = mutableListOf<JsonObject>()
        for (c in HexChange.compare(chosen(excludedJson), q, before, after, worst).sortedBy { it.hex }) {
            val values = HexChange.exportValues(c, q, before, after, worst)
            val ring = geometry?.get(c.hex) as? JsonArray
            val center = ring?.let { center(it) }
            csv.append((values + listOf(center?.first, center?.second)).joinToString(",") { csvCell(it) }).append("\r\n")
            if (ring != null) features += feature(ring, linkedMapOf<String, kotlinx.serialization.json.JsonElement>().apply {
                cols.forEachIndexed { i, col -> put(col, jsonOf(values[i])) }
                put("fill", JsonPrimitive(c.kind.hex))
            })
        }
        return arrayOf(featureCollection(features), csv.toString())
    }

    private data class ChangeQuery(val q: HexSummary.Query, val before: Set<String>, val after: Set<String>, val worst: Boolean)

    private fun changeQuery(json: String): ChangeQuery {
        val o = MapPoints.parse(json)!!
        fun months(key: String) = o.arr(key)?.map { it.jsonPrimitive.content }?.toSet().orEmpty()
        return ChangeQuery(query(json), months("before"), months("after"), o.str("stat") == "worst")
    }

    private fun query(json: String): HexSummary.Query {
        val o = MapPoints.parse(json)!!
        return HexSummary.Query(
            size = HexSummary.Size.of(o.str("size") ?: "road"),
            carrier = o.str("carrier") ?: "",
            link = if (o.str("link") == LinkType.SATELLITE.label) LinkType.SATELLITE else LinkType.CELL,
            months = o.arr("months")?.map { it.jsonPrimitive.content }?.toSet(),
            placements = o.arr("placements")?.map { it.jsonPrimitive.content }?.toSet().orEmpty(),
            includeStale = o.bool("includeStale") == true,
            minReadings = o.int("minReadings") ?: HexSummary.LOW_READINGS,
            minDrives = o.int("minDrives") ?: HexSummary.LOW_DRIVES,
            spacing = o.int("spacing")?.takeIf { it in HexSummary.SPACINGS } ?: HexSummary.DEFAULT_SPACING,
        )
    }

    private fun statsJson(s: HexSummary.Stats, link: LinkType): JsonObject {
        val (mc, mt) = HexSummary.look(s.median, link)
        val (wc, wt) = HexSummary.look(s.worst10, link)
        fun v(x: Int?) = when (x) { null -> JsonNull; HexSummary.NO_SERVICE -> JsonPrimitive("NS"); else -> JsonPrimitive(x) }
        return JsonObject(mapOf(
            "h" to JsonPrimitive(s.hex), "n" to JsonPrimitive(s.readings), "d" to JsonPrimitive(s.drives),
            "ns" to JsonPrimitive(HexSummary.share(s.noService, s.readings)), "st" to JsonPrimitive(HexSummary.share(s.stale, s.readings)),
            "r" to JsonPrimitive(HexSummary.share(s.roaming, s.readings)),
            "m" to v(s.median), "w" to v(s.worst10), "mc" to JsonPrimitive(mc), "mt" to JsonPrimitive(mt),
            "wc" to JsonPrimitive(wc), "wt" to JsonPrimitive(wt), "lc" to JsonPrimitive(s.lowConfidence),
            "mo" to JsonArray(s.months.map { JsonPrimitive(it) }),
        ))
    }

    private fun feature(ring: JsonArray, props: Map<String, kotlinx.serialization.json.JsonElement>) = JsonObject(linkedMapOf(
        "type" to JsonPrimitive("Feature"),
        "geometry" to JsonObject(mapOf("type" to JsonPrimitive("Polygon"), "coordinates" to JsonArray(listOf(ring)))),
        "properties" to JsonObject(props),
    ))

    private fun featureCollection(features: List<JsonObject>) =
        JsonObject(mapOf("type" to JsonPrimitive("FeatureCollection"), "features" to JsonArray(features))).toString()

    /** Center of a closed ring [[lon, lat]…], as (lat, lon) to 6 places. */
    private fun center(ring: JsonArray): Pair<Double, Double> {
        val pts = ring.dropLast(1).map { it as JsonArray }
        fun avg(i: Int) = pts.sumOf { it[i].jsonPrimitive.content.toDouble() } / pts.size
        fun r6(x: Double) = kotlin.math.round(x * 1e6) / 1e6
        return r6(avg(1)) to r6(avg(0))
    }

    private fun jsonOf(v: Any?): kotlinx.serialization.json.JsonElement = when (v) {
        null -> JsonNull
        is Boolean -> JsonPrimitive(v)
        is Int -> JsonPrimitive(v)
        is Double -> JsonPrimitive(v)
        else -> JsonPrimitive(v.toString())
    }

    private fun csvCell(v: Any?): String {
        val s = when (v) { null -> ""; is Double -> v.toString(); else -> v.toString() }
        return if (s.any { it == ',' || it == '"' || it == '\n' }) "\"" + s.replace("\"", "\"\"") + "\"" else s
    }
}
