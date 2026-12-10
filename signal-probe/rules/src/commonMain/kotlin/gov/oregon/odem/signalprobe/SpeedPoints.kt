package gov.oregon.odem.signalprobe

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlin.math.abs
import kotlin.math.roundToLong

/**
 * Turns a recording's Speed Tests (speedtests.jsonl) into Speed Test Map Layers for the exports:
 * one layer per Speed Profile for the data SIM, e.g. "SIM 1 T-Mobile · Speed: Standard".
 *
 *  - Automatic tests appear in both layers; a Spot Test only in the layer of the profile it was run for.
 *  - Each test is a square at the place it started, colored by its verdict (green Pass, amber
 *    Marginal, red Fail, black No connection). Spot Tests are drawn larger.
 *  - Verdicts are judged again from the raw numbers with [SpeedProfiles], not read from the file.
 *  - Tests that were cancelled (by the driver, by Stop, or by a Spot Test taking over) are left out:
 *    they say nothing about the place. So are tests with no GPS position.
 *  - Only the Test Server's host name is exported, never its full address.
 *
 * Speed Tests are never thinned: each is a separate measurement, at most one per Test Area.
 */
object SpeedPoints {

    const val PASS_HEX = "#2E7D32"
    const val MARGINAL_HEX = "#F9A825"
    const val FAIL_HEX = "#D32F2F"
    const val NO_CONNECTION_HEX = "#000000"
    const val NO_CONNECTION = "No connection"

    /** Folders inside a Speed Test layer, problems first. */
    val groups: List<String> = listOf(NO_CONNECTION, "Fail", "Marginal", "Pass")

    /** The layer name after the SIM, e.g. "Speed: Standard"; also its file name ending. */
    fun layerName(profile: String) = "Speed: $profile"

    /**
     * @param tests every test read, in order, including cancelled ones and ones without GPS
     * @param testOf which of [tests] each map point shows
     */
    class Collected(val layers: List<MapPoints.Layer>, val skippedNoGps: Int, val cancelled: Int,
                    val tests: List<JsonObject> = emptyList(), val testOf: Map<MapPoints.Point, Int> = emptyMap())

    /**
     * @param lines speedtests.jsonl, one test per line
     * @param drive the Drive's display name, shown in each pop-up
     * @param homePlmn each SIM's home network code by slot, as for the signal layers
     */
    fun collect(lines: Sequence<String>, drive: String, homePlmn: Map<Int, String>): Collected {
        val byLayer = linkedMapOf<Pair<Int, String>, Pair<String, MutableList<MapPoints.Point>>>()
        var noGps = 0
        var cancelled = 0
        val tests = mutableListOf<JsonObject>()
        val testOf = HashMap<MapPoints.Point, Int>()
        for (line in lines) {
            if (line.isBlank()) continue
            val t = MapPoints.parse(line) ?: continue
            tests += t
            if (t.bool("cancelled") == true) { cancelled++; continue }
            val at = place(t)
            if (at == null) { noGps++; continue }
            val sim = t.obj("dataSim")
            val slot = sim.int("slot") ?: 0
            val home = MapStyle.homeNetwork(MapPoints.simCarrier(sim) ?: "SIM", homePlmn[slot])
            val carrier = if (sim == null) "SIM" else MapPoints.simName(sim, home)
            val spotProfile = if (t.str("kind") == "spot") t.str("profile") ?: SpeedProfiles.STANDARD else null
            for (profile in listOf(SpeedProfiles.STANDARD, SpeedProfiles.VIDEO_UPLINK)) {
                if (spotProfile != null && spotProfile != profile) continue
                val p = point(t, at, profile, drive, slot, carrier, sim, home)
                testOf[p] = tests.size - 1
                byLayer.getOrPut(slot to profile) { carrier to mutableListOf() }.second += p
            }
        }
        val layers = byLayer.entries
            .sortedWith(compareBy({ it.key.first }, { if (it.key.second == SpeedProfiles.STANDARD) 0 else 1 }))
            .map { (k, v) -> MapPoints.Layer(k.first, v.first, LinkType.CELL, v.second, layerName(k.second), groups) }
        return Collected(layers, noGps, cancelled, tests, testOf)
    }

    /** Where a test is drawn: where it started, else where it ended; null without GPS. */
    fun position(t: JsonObject): Pair<Double, Double>? = place(t)

    /** The SIM name a test's layer is titled with, e.g. "T-Mobile". */
    fun carrierOf(t: JsonObject, homePlmn: Map<Int, String>): String {
        val sim = t.obj("dataSim") ?: return "SIM"
        val home = MapStyle.homeNetwork(MapPoints.simCarrier(sim) ?: "SIM", homePlmn[sim.int("slot") ?: 0])
        return MapPoints.simName(sim, home)
    }

    /** True when the test is judged against [profile]: automatic tests against both, a Spot Test against its own. */
    fun judgedFor(t: JsonObject, profile: String): Boolean =
        t.str("kind") != "spot" || (t.str("profile") ?: SpeedProfiles.STANDARD) == profile

    /** How the test's map position was found: "fused" (Wi-Fi/cell estimate) or "gps" (also for tests recorded before 0.20). */
    fun placedBy(t: JsonObject): String {
        for (k in listOf("start", "end")) {
            val o = t.obj(k) ?: continue
            if (o.double("lat") != null && o.double("lon") != null) return o.str("source") ?: "gps"
        }
        return "gps"
    }

    /** Where the test started, or where it ended if the start had no GPS fix. */
    private fun place(t: JsonObject): Pair<Double, Double>? {
        for (k in listOf("start", "end")) {
            val o = t.obj(k) ?: continue
            val lat = o.double("lat"); val lon = o.double("lon")
            if (lat != null && lon != null) return lat to lon
        }
        return null
    }

    /** The verdict for one profile, judged again from the raw numbers; null when the test didn't connect. */
    fun verdict(t: JsonObject, profile: String): SpeedProfiles.Verdict? {
        if (t.bool("connected") != true) return null
        return if (profile == SpeedProfiles.STANDARD)
            SpeedProfiles.standard(t.double("downMbps"), t.double("upMbps"), t.str("network") ?: "Unknown")
        else SpeedProfiles.videoUplink(t.double("heldUpMbps"), t.double("videoLatencyMs"))
    }

    fun symbol(verdict: SpeedProfiles.Verdict?, spot: Boolean): Symbol {
        val (hex, group) = when (verdict) {
            null -> NO_CONNECTION_HEX to NO_CONNECTION
            SpeedProfiles.Verdict.PASS -> PASS_HEX to verdict.label
            SpeedProfiles.Verdict.MARGINAL -> MARGINAL_HEX to verdict.label
            SpeedProfiles.Verdict.FAIL -> FAIL_HEX to verdict.label
        }
        return Symbol(
            icon = Icon(Shape.SQUARE, hex),
            scale = if (spot) 1.3 else 1.0,
            markerSize = if (spot) 1.6 else 1.25,
            colorMeaning = group,
            strength = if (spot) "Spot Test" else "Automatic test",
            group = group,
        )
    }

    private fun point(t: JsonObject, at: Pair<Double, Double>, profile: String, drive: String, slot: Int,
                      carrier: String, sim: JsonObject?, home: Network): MapPoints.Point {
        val spot = t.str("kind") == "spot"
        val verdict = verdict(t, profile)
        val sym = symbol(verdict, spot)
        val network = t.str("network") ?: "Unknown"
        val connected = t.bool("connected") == true
        val start = t.obj("start")
        val end = t.obj("end")
        val p = linkedMapOf<String, JsonElement>(
            "drive" to JsonPrimitive(drive),
            "layer" to JsonPrimitive("SIM ${slot + 1} $carrier · ${layerName(profile)}"),
            "time" to JsonPrimitive(t.str("time") ?: ""),
            "sim" to JsonPrimitive(slot + 1),
            "simCarrier" to JsonPrimitive(MapPoints.simCarrier(sim) ?: ""),
            "homeNetwork" to JsonPrimitive(home.label),
            "carrier" to JsonPrimitive(sim.obj("service").str("operator")?.takeIf { it != "null" && it.isNotEmpty() } ?: carrier),
            "network" to JsonPrimitive(network),
            "testKind" to JsonPrimitive(if (spot) "Spot Test" else "Automatic"),
            "speedProfile" to JsonPrimitive(profile),
            "verdict" to JsonPrimitive(verdict?.label ?: SpeedProfiles.Verdict.FAIL.label),
            "connected" to JsonPrimitive(connected),
            "downMbps" to d(t, "downMbps"),
            "upMbps" to d(t, "upMbps"),
            "latencyIdleMs" to d(t, "latencyIdleMs"),
            "latencyLoadedMs" to d(t, "latencyLoadedMs"),
            "jitterLoadedMs" to d(t, "jitterLoadedMs"),
            "heldUpMbps" to d(t, "heldUpMbps"),
            "videoLatencyMs" to d(t, "videoLatencyMs"),
            "failure" to js(t.str("failure")),
            "cutOff" to JsonPrimitive(t.bool("cutOff") == true),
            "testMethod" to JsonPrimitive(t.str("method") ?: "Full test"),
            "testServer" to js(t.str("server")?.let { host(it) }),
            "inFccHours" to (t.bool("inFccHours")?.let { JsonPrimitive(it) } ?: JsonNull),
            "environment" to js(t.str("environment")),
            "phonePlacement" to js(t.str("phonePlacement")),
            "testArea" to js(t.str("testArea")),
            "gpsAccuracyM" to (start?.get("accuracyM") ?: JsonNull),
            // "fused": placed by Google's Wi-Fi/cell estimate because there was no GPS fix (issue #37).
            "locationSource" to JsonPrimitive(if (placedBy(t) == "fused") "Wi-Fi/cell estimate" else "GPS"),
            "speedMph" to js(start.double("speedMps")?.let { (it * 2.23694).roundToLong() }),
            "endLat" to (end?.get("lat") ?: JsonNull),
            "endLon" to (end?.get("lon") ?: JsonNull),
            "durationS" to js(t.long("durationMs")?.let { (it + 500) / 1000 }),
        )
        p["title"] = JsonPrimitive(title(t, verdict, profile))
        p["description"] = JsonPrimitive(description(t, p, verdict, profile, spot, network))
        p["marker-color"] = JsonPrimitive(sym.icon.hex)
        p["marker-size"] = num(sym.markerSize)
        p["marker-symbol"] = JsonPrimitive("point")
        val feature = JsonObject(linkedMapOf(
            "type" to JsonPrimitive("Feature"),
            "geometry" to JsonObject(linkedMapOf("type" to JsonPrimitive("Point"),
                "coordinates" to JsonArray(listOf(num(at.second), num(at.first))))),
            "properties" to JsonObject(p),
        ))
        return MapPoints.Point(feature, sym, LinkType.CELL)
    }

    /** "Pass: 23.4 down / 5.1 up Mbps", "Marginal: holds 5.2 Mbps up", or "No connection (no service)". */
    fun title(t: JsonObject, verdict: SpeedProfiles.Verdict?, profile: String): String {
        if (verdict == null) return "$NO_CONNECTION (${t.str("failure") ?: "failed"})"
        return if (profile == SpeedProfiles.STANDARD)
            "${verdict.label}: ${mbps(t.double("downMbps"))} down / ${mbps(t.double("upMbps"))} up Mbps"
        else "${verdict.label}: holds ${mbps(t.double("heldUpMbps"))} Mbps up"
    }

    private fun description(t: JsonObject, p: Map<String, JsonElement>, verdict: SpeedProfiles.Verdict?,
                            profile: String, spot: Boolean, network: String): String = buildString {
        fun text(k: String) = (p[k] as? JsonPrimitive)?.takeIf { it !is JsonNull }?.content
        append("${text("drive")}\n${text("time")}\n${text("layer")}\n")
        append(if (spot) "Spot Test ($profile)" else "Automatic test").append(", ${text("testMethod")}\n")
        append("Network: ${text("carrier")}, $network\n")
        if (verdict == null) {
            append("$NO_CONNECTION: ${t.str("failure") ?: "failed"}")
        } else {
            append("$profile: ${verdict.label}")
            if (profile == SpeedProfiles.STANDARD) {
                val (down, up) = SpeedProfiles.standardMinimum(network)
                append(" (needs ${mbps(down)} down / ${mbps(up)} up Mbps on ${if (network.startsWith("5G")) "5G" else "4G"})\n")
            } else {
                append(" (Pass holds ${mbps(SpeedProfiles.VIDEO_PASS_MBPS)} Mbps up with latency ${SpeedProfiles.VIDEO_LATENCY_MS.toInt()} ms or less; Marginal holds ${mbps(SpeedProfiles.VIDEO_MARGINAL_MBPS)})\n")
                append("Upload held: ${mbps(t.double("heldUpMbps"))} Mbps, latency ${ms(t.double("videoLatencyMs"))}\n")
                if (!spot) append("Judged from the 8-second upload; a Video Uplink Spot Test checks 30 seconds\n")
            }
            append("Download ${mbps(t.double("downMbps"))} Mbps, upload ${mbps(t.double("upMbps"))} Mbps\n")
            append("Latency ${ms(t.double("latencyIdleMs"))} idle, ${ms(t.double("latencyLoadedMs"))} busy")
            t.double("jitterLoadedMs")?.let { append(", jitter ${ms(it)}") }
            if (t.bool("cutOff") == true) append("\nCut off before the end")
        }
        if (t.bool("inFccHours") == false) append("\nOutside the FCC's counted hours (6 am to 10 pm)")
        if (text("locationSource") == "Wi-Fi/cell estimate") append("\nLocation: Wi-Fi/cell estimate${text("gpsAccuracyM")?.let { " ±$it m" } ?: ""} (no GPS fix)")
        else text("gpsAccuracyM")?.let { append("\nGPS ±$it m") }
    }

    private fun d(t: JsonObject, k: String): JsonElement = t.double(k)?.let { num(it) } ?: JsonNull

    /** One decimal, written the same on the phone and in a browser. */
    internal fun mbps(x: Double?): String {
        if (x == null) return "--"
        val r = (x * 10).roundToLong()
        return "${r / 10}.${abs(r % 10)}"
    }

    private fun ms(x: Double?) = x?.let { "${it.roundToLong()} ms" } ?: "-- ms"

    /** "speed.example.org" from "https://speed.example.org/backend". */
    internal fun host(server: String): String = server.substringAfter("://").substringBefore('/').substringBefore('?')
}
