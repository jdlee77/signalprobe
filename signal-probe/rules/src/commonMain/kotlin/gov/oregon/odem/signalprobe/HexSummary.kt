package gov.oregon.odem.signalprobe

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonPrimitive
import kotlin.math.ceil
import kotlin.math.roundToInt

/**
 * Hex Summaries (CONTEXT.md): signal per Hex, per SIM carrier, Link Type and calendar month, never
 * mixed across Link Types (docs/adr/0003). Built in two steps so a library of drives can be filtered
 * quickly: [tally] turns one Drive into counts per hex, and [summarize] merges the counts of the
 * chosen Drives into statistics.
 *
 * The rules, decided for Phase 1 (docs/phase-1-plan.md, step V3):
 *  - Every recorded second of a SIM in a hex is one Reading. Seconds without a usable GPS fix, or
 *    without hex IDs, are left out.
 *  - Reading Spacing (CONTEXT.md, issue #14): a Reading counts only once the vehicle has moved the
 *    spacing since that Radio's last counted Reading, so a stop at a light or in traffic can't pile
 *    up Readings in one hex. Distance adds up only while the GPS says the vehicle is moving, so a
 *    parked phone's GPS wander doesn't count. A Reading where the service changed (to or from No
 *    Service or Emergency Only, a different network carrying it, or a Radio that just appeared, such
 *    as satellite coming on) always counts, and so does the first Reading after driving into a new
 *    hex, so a hex only clipped between two spaced Readings still shows. Every spacing in [SPACINGS] is tallied in one pass, so
 *    the viewer can switch without reading the Drives again. The Drive's file keeps every Reading.
 *  - Readings are grouped by the SIM's own carrier ("what a FirstNet responder gets here"), roaming
 *    included and counted.
 *  - No Service and Emergency Only count as the worst possible value, so a dead zone can't look
 *    covered. Their share is reported too.
 *  - Stale numbers (in service, but no fresh signal numbers) are left out of the median and worst
 *    10% unless asked for, and counted.
 *  - Median and worst 10% are nearest-rank: the value with at least half (a tenth) of the values at
 *    or below it.
 *  - Low Confidence: fewer than 5 Readings (counted after Reading Spacing) or fewer than 2 Drives, by default. The viewer can lower
 *    both (after a disaster there may be only one drive), so they are carried in the [Query].
 *  - Satellite hexes use Android's satellite signal level (0-4) instead of dBm.
 */
object HexSummary {
    const val LOW_READINGS = 5
    const val LOW_DRIVES = 2
    /** Reading Spacing choices in meters. 0 is Off: every recorded second counts. */
    val SPACINGS = listOf(0, 5, 10, 25, 50)
    const val DEFAULT_SPACING = 10
    /** Slower than this (about 2 mph) counts as stopped: GPS wander, not travel. */
    const val MOVING_MPS = 1.0
    /** The value No Service and Emergency Only count as: worse than any signal. */
    const val NO_SERVICE = Int.MIN_VALUE

    enum class Size(val key: String, val label: String) {
        ROAD("road", "Road Hex (about 130 m)"), TOWN("town", "Town Hex (about 50 m)");
        companion object { fun of(key: String) = entries.first { it.key == key } }
    }

    /** Counts for one Drive, hex size, hex, SIM carrier, Link Type and month. */
    class Tally {
        var readings = 0
        var noService = 0
        var stale = 0
        var roaming = 0
        val fresh = mutableMapOf<Int, Int>()        // value -> seconds
        val staleValues = mutableMapOf<Int, Int>()  // old numbers repeated while stale

        fun addAll(o: Tally) {
            readings += o.readings; noService += o.noService; stale += o.stale; roaming += o.roaming
            o.fresh.forEach { (v, n) -> fresh[v] = (fresh[v] ?: 0) + n }
            o.staleValues.forEach { (v, n) -> staleValues[v] = (staleValues[v] ?: 0) + n }
        }
    }

    data class Key(val size: Size, val hex: String, val carrier: String, val link: LinkType, val month: String,
                   /** The Reading Spacing these counts were taken with, in meters (0 = every Reading). */
                   val spacing: Int = 0)

    /**
     * One Drive's counts per hex, for each Reading Spacing in [spacings]. Every tick is judged by the
     * same rules as the map points.
     */
    fun tally(ticks: List<JsonObject>, homePlmn: Map<Int, String>, spacings: List<Int> = SPACINGS): Map<Key, Tally> {
        val out = linkedMapOf<Key, Tally>()
        var travelled = 0.0                  // meters moved so far, counting only while moving
        var prevLat = Double.NaN
        var prevLon = Double.NaN
        var fixes = 0                        // seconds with a usable fix so far
        val lastSeen = mutableMapOf<Pair<Int, LinkType>, Pair<Int, String>>()     // Radio -> (fix number, service)
        // Radio, spacing and hex size -> (travelled, hex) at its last counted Reading.
        val lastCounted = mutableMapOf<Triple<Pair<Int, LinkType>, Int, Size>, Pair<Double, String>>()
        for (tick in ticks) {
            val loc = tick.obj("location")
            if (loc == null || (loc.long("ageMs") ?: 0) > MapPoints.MAX_GPS_AGE_MS) continue
            val lat = loc.double("lat") ?: continue
            val lon = loc.double("lon") ?: continue
            if (!prevLat.isNaN()) {
                val d = MapPoints.metersBetween(prevLat, prevLon, lat, lon)
                // Without a GPS speed, a second's distance stands in for it.
                if ((loc.double("speedMps") ?: d) >= MOVING_MPS) travelled += d
            }
            prevLat = lat; prevLon = lon
            val fix = ++fixes
            val hexes = tick.obj("hex") ?: continue
            val month = tick.str("time")?.takeIf { it.length >= 7 }?.substring(0, 7) ?: continue
            val subs = tick.arr("subs")?.mapNotNull { it as? JsonObject }.orEmpty()
            for (sp in MapPoints.tickPoints(tick, "", homePlmn, needGps = false)) {
                val p = sp.point.properties
                val status = p.str("serviceStatus")
                val dead = status == ServiceStatus.NO_SERVICE.label || status == ServiceStatus.EMERGENCY_ONLY.label
                val stale = !dead && p.str("signalSource") == SignalPick.NO_FRESH
                val sat = sp.point.link == LinkType.SATELLITE
                val value = if (sat) p.int("satelliteLevel") else p.int("signalDbm")
                val oldValue = if (stale && !sat) subs.firstOrNull { it.int("slot") == sp.slot }?.let { staleDbm(it) } else null
                val radio = sp.slot to sp.point.link
                val service = "$status|${p.str("carrier")}"
                val seen = lastSeen[radio]
                val changed = seen == null || seen.first != fix - 1 || seen.second != service
                lastSeen[radio] = fix to service
                for (spacing in spacings) {
                    for (size in Size.entries) {
                        val hex = hexes.str(size.key)?.takeIf { it.isNotEmpty() && it != "null" } ?: continue
                        val counted = Triple(radio, spacing, size)
                        val last = lastCounted[counted]
                        val due = spacing == 0 || changed || last == null || travelled - last.first >= spacing ||
                            (hex != last.second && travelled > last.first)   // first Reading in a hex just driven into
                        if (!due) continue
                        lastCounted[counted] = travelled to hex
                        val t = out.getOrPut(Key(size, hex, sp.carrier, sp.point.link, month, spacing)) { Tally() }
                        t.readings++
                        if (p.bool("roaming") == true) t.roaming++
                        when {
                            dead -> t.noService++
                            stale -> { t.stale++; if (oldValue != null) t.staleValues[oldValue] = (t.staleValues[oldValue] ?: 0) + 1 }
                            value != null -> t.fresh[value] = (t.fresh[value] ?: 0) + 1
                        }
                    }
                }
            }
        }
        return out
    }

    /** The numbers a stale second repeats: the signal report's 5G or LTE strength, however old. */
    private fun staleDbm(sub: JsonObject): Int? {
        val parts = sub.obj("signal").arr("parts")?.mapNotNull { it as? JsonObject }.orEmpty()
        val nr = parts.firstNotNullOfOrNull { it.int("ssRsrp") }
        val lte = parts.firstNotNullOfOrNull { it.int("rsrp") }
        return if (SignalPick.registeredTech(sub.obj("service")) == SignalPick.TECH_NR) nr ?: lte else lte ?: nr
    }

    // ---- A Drive's counts as compact JSON, for keeping between visits ----

    /** [[size, hex, carrier, link, month, readings, noService, stale, roaming, [v, n…], [v, n…], spacing], …] */
    fun encode(tallies: Map<Key, Tally>): String = JsonArray(tallies.map { (k, t) ->
        JsonArray(listOf(
            JsonPrimitive(k.size.key), JsonPrimitive(k.hex), JsonPrimitive(k.carrier), JsonPrimitive(k.link.label),
            JsonPrimitive(k.month), JsonPrimitive(t.readings), JsonPrimitive(t.noService), JsonPrimitive(t.stale),
            JsonPrimitive(t.roaming), flat(t.fresh), flat(t.staleValues), JsonPrimitive(k.spacing),
        ))
    }).toString()

    private fun flat(m: Map<Int, Int>) = JsonArray(m.flatMap { (v, n) -> listOf(JsonPrimitive(v), JsonPrimitive(n)) })

    fun decode(json: String): Map<Key, Tally> {
        val out = linkedMapOf<Key, Tally>()
        val rows = MapPoints.parseAny(json)?.let { it as? JsonArray } ?: return out
        for (r in rows) {
            val a = r.jsonArray
            fun s(i: Int) = a[i].jsonPrimitive.content
            fun n(i: Int) = a[i].jsonPrimitive.int
            val link = LinkType.entries.firstOrNull { it.label == s(3) } ?: continue
            val t = Tally().apply {
                readings = n(5); noService = n(6); stale = n(7); roaming = n(8)
                a[9].jsonArray.chunked(2).forEach { (v, c) -> fresh[v.jsonPrimitive.int] = c.jsonPrimitive.int }
                a[10].jsonArray.chunked(2).forEach { (v, c) -> staleValues[v.jsonPrimitive.int] = c.jsonPrimitive.int }
            }
            out[Key(Size.of(s(0)), s(1), s(2), link, s(4), if (a.size > 11) n(11) else 0)] = t
        }
        return out
    }

    // ---- Merging Drives into statistics ----

    /** One Drive's counts, with what the filters need to know about it. */
    class DriveTallies(val id: String, val placement: String?, val tallies: Map<Key, Tally>)

    /** Placement filter value for Drives that recorded none. */
    const val NOT_RECORDED = "Not recorded"

    class Query(
        val size: Size,
        val carrier: String,
        val link: LinkType,
        /** Months to include ("2026-12"); null for all. */
        val months: Set<String>?,
        /** Placements to include: PhonePlacement labels and/or [NOT_RECORDED]. */
        val placements: Set<String>,
        val includeStale: Boolean,
        /** Low Confidence below this many Readings or Drives. */
        val minReadings: Int = LOW_READINGS,
        val minDrives: Int = LOW_DRIVES,
        /** Reading Spacing in meters; one of [SPACINGS]. */
        val spacing: Int = DEFAULT_SPACING,
    )

    class Stats(
        val hex: String,
        val readings: Int,
        val drives: Int,
        val noService: Int,
        val stale: Int,
        val roaming: Int,
        /** Values the median was taken from (No Service included). */
        val values: Int,
        /** dBm or satellite level; [NO_SERVICE]; or null when no value was recorded. */
        val median: Int?,
        val worst10: Int?,
        val months: List<String>,
        val minReadings: Int = LOW_READINGS,
        val minDrives: Int = LOW_DRIVES,
    ) {
        val lowConfidence get() = readings < minReadings || drives < minDrives
    }

    fun placementOf(d: DriveTallies) = d.placement ?: NOT_RECORDED

    /** The statistics for every hex the chosen Drives cover. */
    fun summarize(drives: Collection<DriveTallies>, q: Query): List<Stats> {
        class Acc { val t = Tally(); val drives = mutableSetOf<String>(); val months = mutableSetOf<String>() }
        val acc = linkedMapOf<String, Acc>()
        for (d in drives) {
            if (placementOf(d) !in q.placements) continue
            for ((k, t) in d.tallies) {
                if (k.size != q.size || k.carrier != q.carrier || k.link != q.link || k.spacing != q.spacing) continue
                if (q.months != null && k.month !in q.months) continue
                val a = acc.getOrPut(k.hex) { Acc() }
                a.t.addAll(t); a.drives += d.id; a.months += k.month
            }
        }
        return acc.map { (hex, a) -> stats(hex, a.t, a.drives.size, a.months.sorted(), q.includeStale, q.minReadings, q.minDrives) }
    }

    fun stats(
        hex: String, t: Tally, drives: Int, months: List<String>, includeStale: Boolean,
        minReadings: Int = LOW_READINGS, minDrives: Int = LOW_DRIVES,
    ): Stats {
        val table = mutableMapOf<Int, Int>()
        t.fresh.forEach { (v, n) -> table[v] = (table[v] ?: 0) + n }
        if (includeStale) t.staleValues.forEach { (v, n) -> table[v] = (table[v] ?: 0) + n }
        if (t.noService > 0) table[NO_SERVICE] = (table[NO_SERVICE] ?: 0) + t.noService
        val counts = table.entries.sortedBy { it.key }.map { it.key to it.value }
        val n = counts.sumOf { it.second }
        return Stats(hex, t.readings, drives, t.noService, t.stale, t.roaming, n,
            rank(counts, n, 0.5), rank(counts, n, 0.1), months, minReadings, minDrives)
    }

    /** Nearest-rank percentile of a value -> count table sorted from worst to best. */
    private fun rank(counts: List<Pair<Int, Int>>, n: Int, p: Double): Int? {
        if (n == 0) return null
        val k = ceil(p * n).toInt().coerceAtLeast(1)
        var seen = 0
        for ((v, c) in counts) { seen += c; if (seen >= k) return v }
        return null
    }

    /** The color and words for a statistic, as on the reading maps. */
    fun look(value: Int?, link: LinkType): Pair<String, String> = when {
        value == null && link == LinkType.SATELLITE -> MapStyle.SATELLITE_UNKNOWN_HEX to "No satellite level reported"
        value == null -> Band.GREY.hex to "No signal numbers"
        value == NO_SERVICE -> Band.BLACK.hex to "No service"
        link == LinkType.SATELLITE -> MapStyle.satelliteHex(value) to "Satellite level $value of 4 (${Satellite.levelName(value)})"
        else -> ColorBand.classify(ColorBand.STATE_IN_SERVICE, value, null)!!.band.let { it.hex to "${it.label.substringBefore(" (")}, $value dBm" }
    }

    fun share(part: Int, whole: Int): Int = if (whole == 0) 0 else (part * 100.0 / whole).roundToInt()

    // ---- The Hex Summary export: every hex, carrier, link type, month and placement ----

    class ExportRow(val key: Key, val placement: String, val withoutStale: Stats, val withStale: Stats)

    /** One row per hex, SIM carrier, Link Type, month and placement, for one hex size. */
    fun exportRows(
        drives: Collection<DriveTallies>, size: Size, minReadings: Int = LOW_READINGS, minDrives: Int = LOW_DRIVES,
        spacing: Int = DEFAULT_SPACING,
    ): List<ExportRow> {
        class Acc { val t = Tally(); val drives = mutableSetOf<String>() }
        val acc = linkedMapOf<Pair<Key, String>, Acc>()
        for (d in drives) for ((k, t) in d.tallies) {
            if (k.size != size || k.spacing != spacing) continue
            val a = acc.getOrPut(k to placementOf(d)) { Acc() }
            a.t.addAll(t); a.drives += d.id
        }
        return acc.entries.sortedWith(compareBy({ it.key.first.hex }, { it.key.first.carrier }, { it.key.first.link }, { it.key.first.month }, { it.key.second }))
            .map { (k, a) ->
                ExportRow(k.first, k.second,
                    stats(k.first.hex, a.t, a.drives.size, listOf(k.first.month), includeStale = false, minReadings, minDrives),
                    stats(k.first.hex, a.t, a.drives.size, listOf(k.first.month), includeStale = true, minReadings, minDrives))
            }
    }

    val EXPORT_COLUMNS = listOf(
        "hexId", "hexSize", "source", "simCarrier", "linkType", "month", "phonePlacement",
        "readings", "drives", "lowConfidence", "medianValue", "worst10Value", "median", "worst10", "colorBand",
        "noServicePct", "stalePct", "roamingPct", "medianWithStale", "worst10WithStale", "valueUnit",
    )

    /** The export's values for a row, in [EXPORT_COLUMNS] order. Values are text, numbers or null. */
    fun exportValues(r: ExportRow): List<Any?> {
        val s = r.withoutStale
        val w = r.withStale
        fun num(v: Int?) = v?.takeIf { it != NO_SERVICE }
        val link = r.key.link
        return listOf(
            r.key.hex, r.key.size.key, "Phone", r.key.carrier, if (link == LinkType.CELL) "Terrestrial" else "Satellite",
            r.key.month, r.placement, s.readings, s.drives, s.lowConfidence, num(s.median), num(s.worst10),
            look(s.median, link).second, look(s.worst10, link).second, look(s.median, link).first,
            share(s.noService, s.readings), share(s.stale, s.readings), share(s.roaming, s.readings),
            look(w.median, link).second, look(w.worst10, link).second,
            if (link == LinkType.CELL) "dBm" else "satellite level 0-4",
        )
    }
}
