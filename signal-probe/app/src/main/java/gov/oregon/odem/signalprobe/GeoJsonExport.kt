package gov.oregon.odem.signalprobe

import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import kotlin.math.cos
import kotlin.math.sqrt

/**
 * Turns a recording's ticks.jsonl into Map Layers (one per SIM and Link Type) and writes each as
 * GeoJSON, for SARTopo/CalTopo or ArcGIS.
 *
 * Each point is colored by whose network carried it ("marker-color") and sized by signal strength
 * ("marker-size", CalTopo's numeric size), per CONTEXT.md: Network Color and Strength Size. It also
 * has a short "title", a readable "description" (CalTopo pop-ups) and every value as its own
 * property (ArcGIS pop-ups).
 *
 * While a SIM is connected through satellite, its Cell layer records No Service at that spot and the
 * reading goes to the SIM's Satellite layer instead.
 *
 * To keep the map responsive, a point is written only when the phone has moved [minSpacingM] since
 * the layer's last point, or the point's color or strength changed. Dead zone edges are never thinned.
 */
object GeoJsonExport {

    data class Result(val files: List<File>, val pointsPerFile: List<Int>, val skippedNoGps: Int)

    class Point(val feature: JSONObject, val symbol: Symbol, val link: LinkType)

    /** One Map Layer's points, already thinned. Each feature's "properties" hold every value. */
    class Layer(val slot: Int, val carrier: String, val link: LinkType, val points: List<Point>) {
        /** "SIM 1 T-Mobile · Cell" */
        val title get() = "SIM ${slot + 1} $carrier · ${link.label}"
        val features: JSONArray get() = JSONArray().also { a -> points.forEach { a.put(it.feature) } }
    }
    class Collected(val layers: List<Layer>, val skippedNoGps: Int)

    fun export(runDir: File, outDir: File, minSpacingM: Double = 50.0): Result {
        outDir.mkdirs()
        val c = collect(runDir, minSpacingM)
        val files = c.layers.map { layer ->
            File(outDir, "${baseName(runDir, layer)}.geojson").apply {
                writeText(JSONObject().put("type", "FeatureCollection").put("name", layer.title)
                    .put("features", layer.features).toString())
            }
        }
        return Result(files, c.layers.map { it.points.size }, c.skippedNoGps)
    }

    /** File name shared by every export format, without extension. */
    fun baseName(runDir: File, layer: Layer) =
        "${runBaseName(runDir)}-SIM${layer.slot + 1}-${safe(layer.carrier)}-${layer.link.label}"

    /** "SignalProbe-Hwy-20-Sisters-20261203-190000" when named, else "SignalProbe-20261203-190000". */
    fun runBaseName(runDir: File): String {
        val label = RunMeta.load(runDir).name?.let { RunMeta.safe(it) }?.takeIf { it.isNotEmpty() }
        return if (label == null) "SignalProbe-${runDir.name}" else "SignalProbe-$label-${runDir.name}"
    }

    /** Reads ticks.jsonl into Map Layers, used by the GeoJSON, KMZ and TAK exports. */
    fun collect(runDir: File, minSpacingM: Double = 50.0): Collected {
        val layers = linkedMapOf<Pair<Int, LinkType>, LayerBuilder>()
        var skippedNoGps = 0
        val drive = RunMeta.displayName(runDir)
        val homePlmn = homePlmns(runDir)

        File(runDir, "ticks.jsonl").forEachLine { line ->
            val tick = try { JSONObject(line) } catch (_: Exception) { return@forEachLine }
            val loc = tick.optJSONObject("location")
            if (loc == null || loc.optLong("ageMs", 0) > 10_000) { skippedNoGps++; return@forEachLine }
            val lat = loc.getDouble("lat"); val lon = loc.getDouble("lon")
            for ((slot, carrier, point) in tickPoints(tick, drive, homePlmn)) {
                layers.getOrPut(slot to point.link) { LayerBuilder(slot, carrier, point.link) }.offer(point, lat, lon, minSpacingM)
            }
        }
        // Each SIM's Cell layer, then its Satellite layer.
        val ordered = layers.values.sortedWith(compareBy({ it.slot }, { it.link.ordinal }))
        return Collected(ordered.map { Layer(it.slot, it.carrier, it.link, it.points) }, skippedNoGps)
    }

    /**
     * One second's map points (slot, layer carrier name, point), judged by the same rules as the
     * exports. Used for exports and for the Live Feed. Empty without a recent GPS fix.
     */
    fun tickPoints(tick: JSONObject, drive: String, homePlmn: Map<Int, String>): List<Triple<Int, String, Point>> {
        val loc = tick.optJSONObject("location") ?: return emptyList()
        if (loc.optLong("ageMs", 0) > 10_000) return emptyList()
        val lat = loc.getDouble("lat"); val lon = loc.getDouble("lon")
        val subs = tick.optJSONArray("subs") ?: return emptyList()
        return (0 until subs.length()).flatMap { i ->
            val sub = subs.getJSONObject(i)
            val slot = sub.optInt("slot")
            val home = MapStyle.homeNetwork(sub.optString("carrier", "SIM"), homePlmn[slot])
            val carrier = simName(sub, home)
            points(tick, sub, lat, lon, drive, home, subs.length() == 1).map { Triple(slot, carrier, it) }
        }
    }

    /** Each SIM's home network code (MCC+MNC) from device.json, by slot. */
    internal fun homePlmns(runDir: File): Map<Int, String> = try {
        val sims = JSONObject(File(runDir, "device.json").readText()).optJSONArray("sims") ?: JSONArray()
        (0 until sims.length()).map { sims.getJSONObject(it) }.mapNotNull { s ->
            val mcc = s.optString("mcc"); val mnc = s.optString("mnc")
            if (mcc.isEmpty() || mcc == "null") null else s.optInt("slot") to mcc + mnc
        }.toMap()
    } catch (_: Exception) { emptyMap() }

    private class LayerBuilder(val slot: Int, val carrier: String, val link: LinkType) {
        val points = mutableListOf<Point>()
        private var lastLat = Double.NaN
        private var lastLon = Double.NaN
        private var lastLook: Symbol? = null

        fun offer(p: Point, lat: Double, lon: Double, minSpacingM: Double) {
            val moved = lastLat.isNaN() || metersBetween(lastLat, lastLon, lat, lon) >= minSpacingM
            val look = p.symbol
            if (moved || look.icon != lastLook?.icon || look.scale != lastLook?.scale) {
                points += p; lastLat = lat; lastLon = lon; lastLook = look
            }
        }
    }

    /** The SIM's Cell point, plus a Satellite point while it is connected through satellite. */
    private fun points(tick: JSONObject, sub: JSONObject, lat: Double, lon: Double, drive: String, home: Network, onlySim: Boolean): List<Point> {
        val service = sub.optJSONObject("service")
        val state = service?.let { if (it.has("state")) it.getInt("state") else null }
        if (state == ColorBand.STATE_POWER_OFF) return emptyList()
        val fresh = SignalPick.pick(tick, sub, onlySim)
        val lte = fresh.lte; val nr = fresh.nr; val legacyRat = fresh.legacyRat
        val tech = SignalPick.registeredTech(service)
        val display = sub.optJSONObject("display")
        // The registration says what the SIM is on now; the signal report's type can be stale.
        val onFiveG = if (tech != null) tech == SignalPick.TECH_NR else nr != null || display?.optInt("networkType") == SignalPick.TECH_NR
        val satObj = sub.optJSONObject("satellite")
        val verdict = satelliteVerdict(sub, service, onFiveG)
        val satellite = verdict.connected
        val operator = service?.optString("operator").orEmpty().let { if (it == "null") "" else it }
        val roaming = service?.optBoolean("roaming", false) == true

        val out = mutableListOf<Point>()

        // Cell: on satellite there is no tower, so the Cell layer says No Service here.
        val cellClass = if (satellite) Classified(ServiceStatus.NO_SERVICE, Band.BLACK, null, null)
            else ColorBand.classify(state, lte.int("rsrp"), nr.int("ssRsrp")) ?: return emptyList()
        val cellRoaming = roaming && cellClass.status != ServiceStatus.NO_SERVICE && cellClass.status != ServiceStatus.EMERGENCY_ONLY
        val cellSym = MapStyle.cell(sub.optInt("slot"), cellClass.band, home, cellRoaming)
        val network = if (cellClass.status == ServiceStatus.NO_SERVICE) "None"
            else networkLabel(tech?.let { t -> JSONObject(display?.toString() ?: "{}").put("networkType", t) } ?: display,
                nr != null, lte != null, legacyRat)
        val cellCarrier = if (satellite) sub.optString("carrier") else operator.ifEmpty { sub.optString("carrier") }
        val cell = base(tick, sub, drive, LinkType.CELL, cellCarrier, network, cellSym, home)
            .put("roaming", cellRoaming)
            .put("serviceStatus", cellClass.status.label)
            .put("signalMetric", cellClass.metric ?: JSONObject.NULL)
            .put("signalDbm", cellClass.value ?: JSONObject.NULL)
        if (!satellite) signalValues(cell, fresh)
        if (satellite) cell.put("note", "Connected through satellite here; no tower service")
        val dbm = cellClass.value?.let { "$it dBm" } ?: cellClass.status.label
        finish(cell, "$dbm $cellCarrier${if (cellRoaming) " (roaming)" else ""}", cellSym, lte, nr)
        out += Point(feature(lat, lon, cell), cellSym, LinkType.CELL)

        if (satellite) {
            val checks = satObj?.optJSONObject("checks")
            val level = Satellite.validLevel(checks?.let { if (it.isNull("carrierSatelliteSignalLevel")) null else it.optInt("carrierSatelliteSignalLevel") })
            val satSym = MapStyle.satellite(level)
            val satName = operator.ifEmpty { "Satellite" }
            val p = base(tick, sub, drive, LinkType.SATELLITE, satName, "Satellite", satSym, home)
                .put("serviceStatus", ServiceStatus.IN_SERVICE.label)
                .put("satelliteDetectedBy", verdict.detectedBy ?: JSONObject.NULL)
                .put("satelliteLevel", level ?: JSONObject.NULL)
                .put("satelliteSignal", level?.let { NtnWatcher.levelName(it) } ?: JSONObject.NULL)
            signalValues(p, fresh)
            finish(p, "SAT ${level?.let { "level $it" } ?: "level ?"} $satName", satSym, lte, nr)
            out += Point(feature(lat, lon, p), satSym, LinkType.SATELLITE)
        }
        return out
    }

    /**
     * Re-judges satellite from the checks the recording kept, with today's rules (Satellite.decide), so
     * drives recorded by older versions export correctly too. The recorded verdict is not trusted.
     */
    private fun satelliteVerdict(sub: JSONObject, service: JSONObject?, onFiveG: Boolean): Satellite.Verdict {
        val checks = sub.optJSONObject("satellite")?.optJSONObject("checks")
        fun flag(o: JSONObject?, key: String): Boolean? = if (o == null || !o.has(key) || o.isNull(key)) null else o.optBoolean(key)
        return Satellite.decide(
            carrierSatelliteActive = flag(checks, "carrierSatelliteActive"),
            androidFlag = flag(checks, "androidFlag") ?: flag(service, "nonTerrestrial"),
            registrationFlag = flag(checks, "registrationFlag"),
            networkName = checks?.optString("networkName")?.takeIf { it.isNotEmpty() && it != "null" }
                ?: service?.optString("operator")?.takeIf { it.isNotEmpty() && it != "null" },
            onFiveG = onFiveG,
        )
    }

    /**
     * The SIM's name for layer titles. Some phones name a T-Mobile SIM "T-Satellite" (first real drive,
     * Samsung, Android 17); that name would read as satellite coverage, so the home network is used instead.
     */
    internal fun simName(sub: JSONObject, home: Network): String {
        val name = sub.optString("carrier", "SIM")
        return if (Satellite.nameMatch(name) != null && home != Network.OTHER) home.label else name
    }

    private fun base(tick: JSONObject, sub: JSONObject, drive: String, link: LinkType, carrier: String,
                     network: String, sym: Symbol, home: Network): JSONObject {
        val slot = sub.optInt("slot")
        val p = JSONObject()
            .put("drive", drive)
            .put("layer", "SIM ${slot + 1} ${simName(sub, home)} · ${link.label}")
            .put("time", tick.optString("time"))
            .put("sim", slot + 1)
            .put("simCarrier", sub.optString("carrier"))
            .put("homeNetwork", home.label)
            .put("carrier", carrier)
            .put("network", network)
            .put("linkType", if (link == LinkType.SATELLITE) "Satellite" else "Terrestrial")
            .put("colorMeaning", sym.colorMeaning)
            .put("strength", sym.strength)
            .put("colorBand", sym.group)
            .put("gpsAccuracyM", tick.getJSONObject("location").opt("accuracyM"))
            .put("speedMph", tick.getJSONObject("location").optDouble("speedMps", Double.NaN)
                .let { if (it.isNaN()) JSONObject.NULL else Math.round(it * 2.23694) })
            .put("roadHex", tick.optJSONObject("hex")?.optString("road") ?: JSONObject.NULL)
            .put("townHex", tick.optJSONObject("hex")?.optString("town") ?: JSONObject.NULL)
        tick.optJSONObject("dataCheck")?.let {
            p.put("dataCheckOk", it.optBoolean("ok")).put("dataCheckMs", it.optLong("ms"))
        }
        return p
    }

    private fun signalValues(p: JSONObject, fresh: SignalPick.Pick) {
        p.put("lteRsrp", fresh.lte.int("rsrp") ?: JSONObject.NULL)
            .put("lteRsrq", fresh.lte.int("rsrq") ?: JSONObject.NULL)
            .put("lteSinr", fresh.lte.int("rssnr") ?: JSONObject.NULL)
            .put("nrSsRsrp", fresh.nr.int("ssRsrp") ?: JSONObject.NULL)
            .put("nrSsSinr", fresh.nr.int("ssSinr") ?: JSONObject.NULL)
            .put("signalAgeMs", fresh.ageMs ?: JSONObject.NULL)
            .put("signalSource", fresh.source ?: "No fresh reading")
    }

    private fun finish(p: JSONObject, title: String, sym: Symbol, lte: JSONObject?, nr: JSONObject?) {
        val sat = p.getString("linkType") == "Satellite"
        p.put("title", title)
        p.put("description", buildString {
            append("${p.getString("drive")}\n${p.getString("time")}\n")
            append("${p.getString("layer")}\n")
            append("Network: ${p.getString("colorMeaning")}${if (!sat) ", ${p.getString("network")}" else " (${p.getString("carrier")})"}\n")
            append("Strength: ${sym.strength}\n")
            if (p.has("lteRsrp") && lte != null) append("LTE RSRP ${v(lte.int("rsrp"))}, RSRQ ${v(lte.int("rsrq"))}, SINR ${v(lte.int("rssnr"))}\n")
            if (p.has("nrSsRsrp") && nr != null) append("5G SS-RSRP ${v(nr.int("ssRsrp"))}, SINR ${v(nr.int("ssSinr"))}\n")
            if (p.has("note")) append("${p.getString("note")}\n")
            append("GPS ±${p.opt("gpsAccuracyM")} m")
            if (p.has("dataCheckOk")) append("\nData check: ${if (p.getBoolean("dataCheckOk")) "OK" else "FAILED"} (${p.getLong("dataCheckMs")} ms)")
        })
        p.put("marker-color", sym.icon.hex)
        p.put("marker-size", sym.markerSize)
        p.put("marker-symbol", "point")
    }

    private fun feature(lat: Double, lon: Double, p: JSONObject) = JSONObject().put("type", "Feature")
        .put("geometry", JSONObject().put("type", "Point").put("coordinates", JSONArray().put(lon).put(lat)))
        .put("properties", p)

    /** TelephonyManager network types: 13 LTE, 20 NR; display override 3 = 5G NSA, 5 = 5G+ / mmWave. */
    fun networkLabel(display: JSONObject?, hasNr: Boolean, hasLte: Boolean, legacy: String?): String {
        val type = display?.optInt("networkType", 0) ?: 0
        val override = display?.optInt("override", 0) ?: 0
        return when {
            type == 20 -> "5G SA"
            override == 5 -> "5G+ (NSA)"
            override == 3 -> "5G NSA"
            type == 13 || hasLte -> if (hasNr) "5G NSA" else "LTE"
            hasNr -> "5G"
            type in listOf(3, 8, 9, 10, 15) || legacy == "WCDMA" -> "3G"
            type in listOf(1, 2, 16) || legacy == "GSM" -> "2G"
            else -> "Unknown"
        }
    }

    private fun JSONObject?.int(key: String): Int? =
        if (this == null || !has(key) || isNull(key)) null else optInt(key)

    private fun v(x: Int?) = x?.toString() ?: "--"

    private fun safe(s: String) = s.replace(Regex("[^A-Za-z0-9]+"), "-").trim('-').ifEmpty { "SIM" }

    private fun metersBetween(lat1: Double, lon1: Double, lat2: Double, lon2: Double): Double {
        val r = 6_371_000.0
        val dLat = Math.toRadians(lat2 - lat1)
        val dLon = Math.toRadians(lon2 - lon1) * cos(Math.toRadians((lat1 + lat2) / 2))
        return r * sqrt(dLat * dLat + dLon * dLon)
    }
}
