package gov.oregon.odem.signalprobe

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.roundToLong
import kotlin.math.sqrt

/**
 * Turns a recording's seconds (ticks.jsonl lines) into map points, one Map Layer per SIM and Link
 * Type. The app's exports and Live Feed and the Drive Test Viewer all use this, so a spot reads the
 * same everywhere (docs/adr/0005-one-copy-of-the-coverage-rules.md).
 *
 * Each point is colored by whose network carried it ("marker-color") and sized by signal strength
 * ("marker-size", CalTopo's numeric size), per CONTEXT.md: Network Color and Strength Size. It also
 * has a short "title", a readable "description" (CalTopo pop-ups) and every value as its own
 * property (ArcGIS pop-ups).
 *
 * While a SIM is connected through satellite, its Cell layer records No Service at that spot and the
 * reading goes to the SIM's Satellite layer instead.
 *
 * To keep a map responsive, [collect] thins each layer by a [Spacing]: [Spacing.DETAILED] (GeoJSON, the
 * viewer's map) or [Spacing.TAK] (the KMZ and TAK data package). Dead zone edges are never thinned.
 */
object MapPoints {

    /** One map point. [feature] is a GeoJSON Feature whose "properties" hold every value. */
    class Point(val feature: JsonObject, val symbol: Symbol, val link: LinkType) {
        val properties: JsonObject get() = feature["properties"] as JsonObject
    }

    /** A point with the SIM it belongs to and that SIM's name for layer titles. */
    class SimPoint(val slot: Int, val carrier: String, val point: Point)

    /**
     * One Map Layer's points, already thinned.
     * @param name what follows the SIM in the title, when not the Link Type (e.g. "Speed: Standard")
     * @param groups the folders inside the layer, in order, when not the Link Type's
     */
    class Layer(val slot: Int, val carrier: String, val link: LinkType, val points: List<Point>,
                val name: String? = null, val groups: List<String>? = null) {
        /** "SIM 1 T-Mobile · Cell" */
        val title get() = "SIM ${slot + 1} $carrier · ${name ?: link.label}"
    }

    class Collected(val layers: List<Layer>, val skippedNoGps: Int)

    /**
     * How far apart a Map Layer's dots are kept (CONTEXT.md: TAK Spacing).
     * @param meters distance between dots in coverage
     * @param deadZoneMeters distance between dots in a dead zone (No Service or Emergency only)
     * @param everyChange true: also a dot at every change of color or size. false: only where coverage
     *   drops out or comes back, where it enters or leaves Degraded, and where a layer starts and ends
     *   (a satellite link coming and going, the end of the drive).
     */
    data class Spacing(val meters: Double, val deadZoneMeters: Double, val everyChange: Boolean) {
        companion object {
            /** GeoJSON for CalTopo and the viewer's map: every 50 m and every change. */
            val DETAILED = Spacing(50.0, 50.0, everyChange = true)
            /** The KMZ and TAK data package, for ATAK maps: 500 m, 250 m in dead zones, edges only. */
            val TAK = Spacing(500.0, 250.0, everyChange = false)
        }
    }

    /** GPS fixes older than this are not used. */
    const val MAX_GPS_AGE_MS = 10_000L

    /**
     * Reads a recording's lines into Map Layers: each SIM's Cell layer, then its Satellite layer.
     * @param drive the Drive's display name, shown in each point's pop-up
     * @param homePlmn each SIM's home network code by slot, from [homePlmns]
     */
    fun collect(lines: Sequence<String>, drive: String, homePlmn: Map<Int, String>, spacing: Spacing = Spacing.DETAILED): Collected =
        collectTicks(lines.mapNotNull { parse(it) }, drive, homePlmn, spacing)

    /** [collect] for seconds already read. */
    fun collectTicks(ticks: Sequence<JsonObject>, drive: String, homePlmn: Map<Int, String>, spacing: Spacing = Spacing.DETAILED): Collected {
        val layers = linkedMapOf<Pair<Int, LinkType>, LayerBuilder>()
        var skippedNoGps = 0
        for (tick in ticks) {
            val loc = tick.obj("location")
            if (loc == null || (loc.long("ageMs") ?: 0) > MAX_GPS_AGE_MS) { skippedNoGps++; continue }
            val lat = loc.double("lat") ?: continue
            val lon = loc.double("lon") ?: continue
            val offered = mutableSetOf<Pair<Int, LinkType>>()
            for (sp in tickPoints(tick, drive, homePlmn)) {
                val key = sp.slot to sp.point.link
                layers.getOrPut(key) { LayerBuilder(sp.slot, sp.carrier, sp.point.link, spacing) }.offer(sp.point, lat, lon)
                offered += key
            }
            for ((key, layer) in layers) if (key !in offered) layer.pause()
        }
        layers.values.forEach { it.finish() }
        val ordered = layers.values.sortedWith(compareBy({ it.slot }, { it.link.ordinal }))
        return Collected(ordered.map { Layer(it.slot, it.carrier, it.link, it.points) }, skippedNoGps)
    }

    /** One ticks.jsonl line, or null if it is not a JSON object (e.g. cut off when the phone died). */
    fun parse(line: String): JsonObject? = try { Json.parseToJsonElement(line).jsonObject } catch (_: Exception) { null }

    /** Any JSON value from text, or null. */
    fun parseAny(text: String): JsonElement? = try { Json.parseToJsonElement(text) } catch (_: Exception) { null }

    /**
     * One second's map points, judged by the same rules as the exports. Used for exports, the Live
     * Feed and the viewer. Empty without a recent GPS fix.
     */
    fun tickPoints(tick: JsonObject, drive: String, homePlmn: Map<Int, String>): List<SimPoint> =
        tickPoints(tick, drive, homePlmn, needGps = true)

    /**
     * @param needGps false to judge a second even without a usable GPS fix (the viewer's timeline);
     *   its points then have null coordinates.
     */
    fun tickPoints(tick: JsonObject, drive: String, homePlmn: Map<Int, String>, needGps: Boolean): List<SimPoint> {
        val loc = tick.obj("location")
        val fix = loc != null && (loc.long("ageMs") ?: 0) <= MAX_GPS_AGE_MS && loc["lat"] != null && loc["lon"] != null
        if (needGps && !fix) return emptyList()
        val lat = if (fix) loc!!["lat"]!! else JsonNull
        val lon = if (fix) loc!!["lon"]!! else JsonNull
        val subs = tick.arr("subs")?.mapNotNull { it as? JsonObject } ?: return emptyList()
        return subs.flatMap { sub ->
            val slot = sub.int("slot") ?: 0
            val home = MapStyle.homeNetwork(simCarrier(sub) ?: "SIM", homePlmn[slot])
            val carrier = simName(sub, home)
            points(tick, sub, lat, lon, drive, home, subs.size == 1).map { SimPoint(slot, carrier, it) }
        }
    }

    /** Each SIM's home network code (MCC+MNC) by slot, from a recording's device.json text. */
    fun homePlmns(deviceJson: String?): Map<Int, String> {
        val sims = deviceJson?.let { parse(it) }.arr("sims") ?: return emptyMap()
        return sims.mapNotNull { it as? JsonObject }.mapNotNull { s ->
            val mcc = s.str("mcc")
            if (mcc.isNullOrEmpty() || mcc == "null") null else (s.int("slot") ?: 0) to mcc + (s.str("mnc") ?: "")
        }.toMap()
    }

    /**
     * The SIM's carrier: the name the user chose at Start ("carrierChosen"), else the name the phone gave.
     * Drives recorded before the choice existed keep the phone's name.
     */
    fun simCarrier(sub: JsonObject?): String? =
        sub.str("carrierChosen")?.takeIf { it.isNotBlank() && it != "null" } ?: sub.str("carrier")

    /**
     * The SIM's name for layer titles. Some phones name a T-Mobile SIM "T-Satellite" (first real drive,
     * Samsung, Android 17); that name would read as satellite coverage, so the home network is used instead.
     */
    fun simName(sub: JsonObject, home: Network): String {
        val name = simCarrier(sub) ?: "SIM"
        return if (Satellite.nameMatch(name) != null && home != Network.OTHER) home.label else name
    }

    private class LayerBuilder(val slot: Int, val carrier: String, val link: LinkType, val spacing: Spacing) {
        val points = mutableListOf<Point>()
        private var lastLat = Double.NaN
        private var lastLon = Double.NaN
        private var lastLook: Symbol? = null
        /** The newest point offered, and whether it was kept: the end of a stretch. */
        private var newest: Point? = null
        private var newestKept = false
        private var restart = false

        fun offer(p: Point, lat: Double, lon: Double) {
            val look = p.symbol
            fun moved(m: Double) = lastLat.isNaN() || metersBetween(lastLat, lastLon, lat, lon) >= m
            val keep = if (spacing.everyChange) moved(spacing.meters) || look.icon != lastLook?.icon || look.scale != lastLook?.scale
            else restart || moved(if (deadZone(look)) spacing.deadZoneMeters else spacing.meters) || edge(lastLook, look)
            restart = false
            if (keep) { points += p; lastLat = lat; lastLon = lon; lastLook = look }
            newest = p; newestKept = keep
        }

        /** The layer had no point this second (a satellite link ended): mark where, and start again at its next point. */
        fun pause() { if (!spacing.everyChange) { finish(); restart = true } }

        /** The end of the drive or of a stretch: its last point, if it wasn't kept. */
        fun finish() {
            if (spacing.everyChange) return
            newest?.takeIf { !newestKept }?.let { points += it; newestKept = true }
        }

        companion object {
            private val DEAD = setOf(Band.BLACK.hex, Band.PURPLE.hex)
            private val WATCHED = DEAD + Band.RED.hex

            /** No Service or Emergency only. Satellite rings never are. */
            fun deadZone(s: Symbol) = s.icon.shape != Shape.RING && s.icon.hex in DEAD

            /** Coverage dropping out or coming back, or entering or leaving Degraded. */
            fun edge(a: Symbol?, b: Symbol) = a != null && a.icon.shape != Shape.RING && b.icon.shape != Shape.RING &&
                a.icon.hex != b.icon.hex && (a.icon.hex in WATCHED || b.icon.hex in WATCHED)
        }
    }

    /** The SIM's Cell point, plus a Satellite point while it is connected through satellite. */
    private fun points(tick: JsonObject, sub: JsonObject, lat: JsonElement, lon: JsonElement, drive: String,
                       home: Network, onlySim: Boolean): List<Point> {
        val service = sub.obj("service")
        val state = service.int("state")
        if (state == ColorBand.STATE_POWER_OFF) return emptyList()
        val fresh = SignalPick.pick(tick, sub, onlySim)
        val lte = fresh.lte; val nr = fresh.nr
        val tech = SignalPick.registeredTech(service)
        val display = sub.obj("display")
        // The registration says what the SIM is on now; the signal report's type can be stale.
        val onFiveG = if (tech != null) tech == SignalPick.TECH_NR else nr != null || display.int("networkType") == SignalPick.TECH_NR
        val verdict = satelliteVerdict(sub, service, onFiveG)
        val satellite = verdict.connected
        val operator = service.str("operator")?.takeIf { it != "null" } ?: ""
        val roaming = service.bool("roaming") == true
        val simCarrier = simCarrier(sub) ?: ""

        val out = mutableListOf<Point>()

        // Cell: on satellite there is no tower, so the Cell layer says No Service here.
        val cellClass = if (satellite) Classified(ServiceStatus.NO_SERVICE, Band.BLACK, null, null)
            else ColorBand.classify(state, lte.int("rsrp"), nr.int("ssRsrp")) ?: return emptyList()
        val cellRoaming = roaming && cellClass.status != ServiceStatus.NO_SERVICE && cellClass.status != ServiceStatus.EMERGENCY_ONLY
        val cellSym = MapStyle.cell(sub.int("slot") ?: 0, cellClass.band, cellRoaming)
        val network = if (cellClass.status == ServiceStatus.NO_SERVICE) "None"
            else networkLabel(tech ?: display.int("networkType"), display.int("override"), nr != null, lte != null, fresh.legacyRat)
        val cellCarrier = if (satellite) simCarrier else operator.ifEmpty { simCarrier }
        val cell = base(tick, sub, drive, LinkType.CELL, cellCarrier, network, cellSym, home)
        cell["roaming"] = JsonPrimitive(cellRoaming)
        cell["serviceStatus"] = JsonPrimitive(cellClass.status.label)
        cell["signalMetric"] = js(cellClass.metric)
        cell["signalDbm"] = js(cellClass.value)
        if (!satellite) signalValues(cell, fresh)
        if (satellite) cell["note"] = JsonPrimitive("Connected through satellite here; no tower service")
        val dbm = cellClass.value?.let { "$it dBm" } ?: cellClass.status.label
        finish(cell, "$dbm $cellCarrier${if (cellRoaming) " (roaming)" else ""}", cellSym, lte, nr)
        out += Point(feature(lat, lon, cell), cellSym, LinkType.CELL)

        if (satellite) {
            val level = Satellite.validLevel(sub.obj("satellite").obj("checks").int("carrierSatelliteSignalLevel"))
            val satSym = MapStyle.satellite(level)
            val satName = operator.ifEmpty { "Satellite" }
            val p = base(tick, sub, drive, LinkType.SATELLITE, satName, "Satellite", satSym, home)
            p["serviceStatus"] = JsonPrimitive(ServiceStatus.IN_SERVICE.label)
            p["satelliteDetectedBy"] = js(verdict.detectedBy)
            p["satelliteLevel"] = js(level)
            p["satelliteSignal"] = js(level?.let { Satellite.levelName(it) })
            signalValues(p, fresh)
            finish(p, "SAT ${level?.let { "level $it" } ?: "level ?"} $satName", satSym, lte, nr)
            out += Point(feature(lat, lon, p), satSym, LinkType.SATELLITE)
        }
        return out
    }

    /**
     * Re-judges satellite from the checks the recording kept, with today's rules (Satellite.decide), so
     * drives recorded by older versions read correctly too. The recorded verdict is not trusted.
     */
    private fun satelliteVerdict(sub: JsonObject, service: JsonObject?, onFiveG: Boolean): Satellite.Verdict {
        val checks = sub.obj("satellite").obj("checks")
        fun name(s: String?) = s?.takeIf { it.isNotEmpty() && it != "null" }
        return Satellite.decide(
            carrierSatelliteActive = checks.bool("carrierSatelliteActive"),
            androidFlag = checks.bool("androidFlag") ?: service.bool("nonTerrestrial"),
            registrationFlag = checks.bool("registrationFlag"),
            networkName = name(checks.str("networkName")) ?: name(service.str("operator")),
            onFiveG = onFiveG,
        )
    }

    private fun base(tick: JsonObject, sub: JsonObject, drive: String, link: LinkType, carrier: String,
                     network: String, sym: Symbol, home: Network): MutableMap<String, JsonElement> {
        val slot = sub.int("slot") ?: 0
        val loc = tick.obj("location")
        val hex = tick.obj("hex")
        val p = linkedMapOf<String, JsonElement>(
            "drive" to JsonPrimitive(drive),
            "layer" to JsonPrimitive("SIM ${slot + 1} ${simName(sub, home)} · ${link.label}"),
            "time" to JsonPrimitive(tick.str("time") ?: ""),
            "sim" to JsonPrimitive(slot + 1),
            "simCarrier" to JsonPrimitive(simCarrier(sub) ?: ""),
            "homeNetwork" to JsonPrimitive(home.label),
            "carrier" to JsonPrimitive(carrier),
            "network" to JsonPrimitive(network),
            "linkType" to JsonPrimitive(if (link == LinkType.SATELLITE) "Satellite" else "Terrestrial"),
            "colorMeaning" to JsonPrimitive(sym.colorMeaning),
            "strength" to JsonPrimitive(sym.strength),
            "colorBand" to JsonPrimitive(sym.group),
        )
        loc?.get("accuracyM")?.let { p["gpsAccuracyM"] = it }
        p["speedMph"] = js(loc.double("speedMps")?.let { (it * 2.23694).roundToLong() })
        p["roadHex"] = if (hex == null) JsonNull else JsonPrimitive(hex.str("road") ?: "")
        p["townHex"] = if (hex == null) JsonNull else JsonPrimitive(hex.str("town") ?: "")
        tick.obj("dataCheck")?.let {
            p["dataCheckOk"] = JsonPrimitive(it.bool("ok") ?: false)
            p["dataCheckMs"] = JsonPrimitive(it.long("ms") ?: 0L)
        }
        return p
    }

    private fun signalValues(p: MutableMap<String, JsonElement>, fresh: SignalPick.Pick) {
        p["lteRsrp"] = js(fresh.lte.int("rsrp"))
        p["lteRsrq"] = js(fresh.lte.int("rsrq"))
        p["lteSinr"] = js(fresh.lte.int("rssnr"))
        p["nrSsRsrp"] = js(fresh.nr.int("ssRsrp"))
        p["nrSsSinr"] = js(fresh.nr.int("ssSinr"))
        p["signalAgeMs"] = js(fresh.ageMs)
        p["signalSource"] = JsonPrimitive(fresh.source ?: SignalPick.NO_FRESH)
    }

    private fun finish(p: MutableMap<String, JsonElement>, title: String, sym: Symbol, lte: JsonObject?, nr: JsonObject?) {
        fun text(k: String) = (p[k] as? JsonPrimitive)?.content ?: "null"
        val sat = text("linkType") == "Satellite"
        p["title"] = JsonPrimitive(title)
        p["description"] = JsonPrimitive(buildString {
            append("${text("drive")}\n${text("time")}\n")
            append("${text("layer")}\n")
            val dbm = text("signalDbm").takeIf { !sat && it != "null" }?.let { ", $it dBm" } ?: ""
            append("Coverage: ${sym.strength}$dbm\n")
            if (sat) append("Carrier: ${text("carrier")} (satellite)\n")
            else append("Carrier: ${text("carrier")}${if (text("roaming") == "true") " (roaming)" else ""}" +
                "${text("network").takeIf { it != "None" }?.let { ", $it" } ?: ""}\n")
            if ("lteRsrp" in p && lte != null) append("LTE RSRP ${v(lte.int("rsrp"))}, RSRQ ${v(lte.int("rsrq"))}, SINR ${v(lte.int("rssnr"))}\n")
            if ("nrSsRsrp" in p && nr != null) append("5G SS-RSRP ${v(nr.int("ssRsrp"))}, SINR ${v(nr.int("ssSinr"))}\n")
            if ("note" in p) append("${text("note")}\n")
            append("GPS ±${text("gpsAccuracyM")} m")
            if ("dataCheckOk" in p) append("\nData check: ${if (text("dataCheckOk") == "true") "OK" else "FAILED"} (${text("dataCheckMs")} ms)")
        })
        p["marker-color"] = JsonPrimitive(sym.icon.hex)
        p["marker-size"] = num(sym.markerSize)
        p["marker-symbol"] = JsonPrimitive("point")
    }

    private fun feature(lat: JsonElement, lon: JsonElement, p: Map<String, JsonElement>) = JsonObject(linkedMapOf(
        "type" to JsonPrimitive("Feature"),
        "geometry" to JsonObject(linkedMapOf("type" to JsonPrimitive("Point"), "coordinates" to JsonArray(listOf(lon, lat)))),
        "properties" to JsonObject(p),
    ))

    /** TelephonyManager network types: 13 LTE, 20 NR; display override 3 = 5G NSA, 5 = 5G+ / mmWave. */
    fun networkLabel(networkType: Int?, override: Int?, hasNr: Boolean, hasLte: Boolean, legacy: String?): String {
        val type = networkType ?: 0
        val ovr = override ?: 0
        return when {
            type == 20 -> "5G SA"
            ovr == 5 -> "5G+ (NSA)"
            ovr == 3 -> "5G NSA"
            type == 13 || hasLte -> if (hasNr) "5G NSA" else "LTE"
            hasNr -> "5G"
            type in listOf(3, 8, 9, 10, 15) || legacy == "WCDMA" -> "3G"
            type in listOf(1, 2, 16) || legacy == "GSM" -> "2G"
            else -> "Unknown"
        }
    }

    private fun v(x: Int?) = x?.toString() ?: "--"

    fun metersBetween(lat1: Double, lon1: Double, lat2: Double, lon2: Double): Double {
        val r = 6_371_000.0
        val toRad = PI / 180
        val dLat = (lat2 - lat1) * toRad
        val dLon = (lon2 - lon1) * toRad * cos((lat1 + lat2) / 2 * toRad)
        return r * sqrt(dLat * dLat + dLon * dLon)
    }
}
