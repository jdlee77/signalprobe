@file:OptIn(ExperimentalJsExport::class, kotlin.io.encoding.ExperimentalEncodingApi::class)

package gov.oregon.odem.signalprobe

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlin.io.encoding.Base64
import kotlin.math.roundToLong

/**
 * What the Drive Test Viewer calls: one recording in, everything the viewer shows out, judged by the
 * same rules as the app (docs/adr/0005). Results are JSON text, so the page needs no Kotlin types.
 *
 * @param ticksJsonl the recording's ticks.jsonl
 * @param deviceJson device.json, or null
 * @param metaJson meta.json (the driver's name for the Drive), or null
 * @param runName the recording's start-time name, e.g. "20261203-145018"
 */
@JsExport
class ViewerDrive(ticksJsonl: String, deviceJson: String?, metaJson: String?, val runName: String) {
    /** The driver's name for the Drive, or null. */
    private val meta: JsonObject? = metaJson?.let { MapPoints.parse(it) }
    val label: String? = meta.str("name")?.takeIf { it.isNotBlank() }
    /** The name to show, e.g. "Home around town" or "Drive Thu Dec 3, 7:00 PM". */
    val name: String = DriveNames.displayName(label, runName)
    /** "2026-12-03_1450_Lane_Home-around-town_SignalProbe", the start of every map file's name (DriveNames.mapBaseName). */
    val fileBase: String get() = DriveNames.mapBaseName(label, runName, collected.counties)

    private val homePlmn = MapPoints.homePlmns(deviceJson)
    private val ticks: List<JsonObject> = ticksJsonl.lineSequence().mapNotNull { MapPoints.parse(it) }.toList()
    private val collected by lazy { MapPoints.collectTicks(ticks.asSequence(), name, homePlmn) }
    /** The KMZ and TAK package draw the Coverage Line, as on the phone. */
    private val takCollected by lazy { MapPoints.collectTicks(ticks.asSequence(), name, homePlmn, MapPoints.Spacing.TAK) }

    private var speed = SpeedPoints.Collected(emptyList(), 0, 0)

    /** Adds the Drive's Speed Tests (speedtests.jsonl, app 0.12 and later); without it the Drive has none. */
    fun addSpeedTests(speedJsonl: String?) {
        speed = SpeedPoints.collect(speedJsonl.orEmpty().lineSequence(), name, homePlmn)
    }

    /** Signal layers, then Speed Test Layers. */
    private val allLayers get() = collected.layers + speed.layers

    /** Number of recorded seconds (lines that could be read). */
    val seconds: Int get() = ticks.size

    /**
     * The Map Layers as drawn on the map, thinned like the exports:
     * {"skippedNoGps": n, "layers": [{"title", "slot", "link", "features": [GeoJSON Feature…]}]}.
     * Each feature also carries "icon" (the symbol's file name in [iconsJson]) and "scale".
     * Speed Test Layers come last, with "link": "Speed" and "profile"; their features carry
     * "speedTest", the test's index in [speedJson].
     */
    fun layersJson(): String = JsonObject(mapOf(
        "skippedNoGps" to JsonPrimitive(collected.skippedNoGps),
        "layers" to JsonArray(allLayers.map { l ->
            val isSpeed = l.name != null
            JsonObject(mapOf(
                "title" to JsonPrimitive(l.title),
                "slot" to JsonPrimitive(l.slot),
                "link" to JsonPrimitive(if (isSpeed) "Speed" else l.link.label),
                "profile" to js(l.name?.removePrefix("Speed: ")),
                "features" to JsonArray(l.points.map { p ->
                    JsonObject(p.feature + listOfNotNull(
                        "icon" to JsonPrimitive(p.symbol.icon.fileName),
                        "scale" to JsonPrimitive(p.symbol.scale),
                        speed.testOf[p]?.let { "speedTest" to JsonPrimitive(it) },
                    ))
                }),
            ))
        }),
    )).toString()

    /**
     * The Coverage Line, as in the KMZ and TAK package: one entry per signal layer,
     * {"layers": [{"title", "slot", "link", "stretches": [{"hex", "name", "details": [line…],
     * "start", "end", "lonLat": [[lon, lat]…]}]}]}. "details" is what a tapped line says in ATAK.
     */
    fun coverageLineJson(): String = JsonObject(mapOf(
        "layers" to JsonArray(takCollected.layers.map { l ->
            JsonObject(mapOf(
                "title" to JsonPrimitive(l.title),
                "slot" to JsonPrimitive(l.slot),
                "link" to JsonPrimitive(l.link.label),
                "width" to JsonPrimitive(MapStyle.lineWidth(l.link)),
                "stretches" to JsonArray(l.lines.map { s ->
                    val details = DriveExports.lineDetails(l, s)
                    JsonObject(mapOf(
                        "hex" to JsonPrimitive(s.hex),
                        "name" to JsonPrimitive(details.first()),
                        "details" to JsonArray(details.map { JsonPrimitive(it) }),
                        "start" to js(s.start),
                        "end" to js(s.end),
                        "lonLat" to JsonArray(s.lonLat.map { (lon, lat) -> JsonArray(listOf(JsonPrimitive(lon), JsonPrimitive(lat))) }),
                    ))
                }),
            ))
        }),
    )).toString()

    /** Every symbol the map uses, as {"<file name>": "<base64 PNG>"}: the same images as the KMZ. */
    fun iconsJson(): String = JsonObject(
        allLayers.flatMap { l -> l.points.map { it.symbol.icon } }.distinct()
            .associate { it.fileName to JsonPrimitive(Base64.encode(IconArt.png(it))) }
    ).toString()

    /**
     * One entry per recorded second, for the timeline:
     * {"bands": {"<Color Band name>": "#hex"…}, "seconds": [{"time", "lat", "lon", "gpsM", "mph",
     *  "dataOk", "dataMs", "points": [{"layer", "sim", "link", "status", "band", "dbm", "network",
     *  "satLevel", "ageMs", "source", "carrier"}]}]}.
     * Seconds without a usable GPS fix have null "lat"/"lon" but are still judged.
     */
    fun timelineJson(): String {
        val secs = ticks.map { tick ->
            val loc = tick.obj("location")
            val fix = loc != null && (loc.long("ageMs") ?: 0) <= MapPoints.MAX_GPS_AGE_MS
            val dc = tick.obj("dataCheck")
            val pts = MapPoints.tickPoints(tick, name, homePlmn, needGps = false).map { sp ->
                val p = sp.point.properties
                JsonObject(mapOf(
                    "layer" to (p["layer"] ?: JsonNull),
                    "sim" to JsonPrimitive(sp.slot + 1),
                    "link" to JsonPrimitive(sp.point.link.label),
                    "status" to (p["serviceStatus"] ?: JsonNull),
                    "band" to (p["colorBand"] ?: JsonNull),
                    "dbm" to (p["signalDbm"] ?: JsonNull),
                    "network" to (p["network"] ?: JsonNull),
                    "carrier" to (p["carrier"] ?: JsonNull),
                    "satLevel" to (p["satelliteLevel"] ?: JsonNull),
                    "ageMs" to (p["signalAgeMs"] ?: JsonNull),
                    "source" to (p["signalSource"] ?: JsonNull),
                    "color" to (p["marker-color"] ?: JsonNull),
                ))
            }
            JsonObject(mapOf(
                "time" to JsonPrimitive(tick.str("time") ?: ""),
                "lat" to ((if (fix) loc?.get("lat") else null) ?: JsonNull),
                "lon" to ((if (fix) loc?.get("lon") else null) ?: JsonNull),
                "gpsM" to (loc?.get("accuracyM") ?: JsonNull),
                "mph" to js(loc.double("speedMps")?.let { (it * 2.23694).roundToLong() }),
                "dataOk" to (dc?.bool("ok")?.let { JsonPrimitive(it) } ?: JsonNull),
                "dataMs" to js(dc.long("ms")),
                "points" to JsonArray(pts),
            ))
        }
        val bands = JsonObject(Band.entries.associate { it.label to JsonPrimitive(it.hex) } +
            ((0..4).map { "Satellite level $it of 4" } + "Satellite level unknown").associateWith { JsonPrimitive(MapStyle.SATELLITE_HEX) })
        return JsonObject(mapOf("bands" to bands, "seconds" to JsonArray(secs))).toString()
    }

    /**
     * Every Speed Test, in order: [{"time", "lat", "lon" (null without GPS), "kind" ("automatic"/"spot"),
     * "profile" (a Spot Test's), "sim", "carrier", "network", "method", "connected", "failure",
     * "cutOff", "cancelled", "inFccHours", "down", "up", "held", "latencyIdle", "latencyLoaded",
     * "jitter", "videoLatency", "durationS", "standard"/"video": {"verdict", "color", "title"} or null
     * when the test isn't judged for that profile (or was cancelled)}].
     */
    fun speedJson(): String = JsonArray(speed.tests.map { t ->
        val at = SpeedPoints.position(t)
        val cancelled = t.bool("cancelled") == true
        fun judged(profile: String): JsonElement {
            if (cancelled || !SpeedPoints.judgedFor(t, profile)) return JsonNull
            val v = SpeedPoints.verdict(t, profile)
            val sym = SpeedPoints.symbol(v, t.str("kind") == "spot")
            return JsonObject(mapOf(
                "verdict" to JsonPrimitive(sym.group),
                "color" to JsonPrimitive(sym.icon.hex),
                "title" to JsonPrimitive(SpeedPoints.title(t, v, profile)),
            ))
        }
        fun d(k: String) = t.double(k)?.let { num(it) } ?: JsonNull
        JsonObject(linkedMapOf(
            "time" to js(t.str("time")),
            "lat" to (at?.let { num(it.first) } ?: JsonNull),
            "lon" to (at?.let { num(it.second) } ?: JsonNull),
            "kind" to js(t.str("kind")),
            "profile" to js(if (t.str("kind") == "spot") t.str("profile") ?: SpeedProfiles.STANDARD else null),
            "sim" to JsonPrimitive((t.obj("dataSim").int("slot") ?: 0) + 1),
            "carrier" to JsonPrimitive(SpeedPoints.carrierOf(t, homePlmn)),
            "network" to js(t.str("network")),
            "method" to js(t.str("method")),
            "connected" to JsonPrimitive(t.bool("connected") == true),
            "failure" to js(t.str("failure")),
            "cutOff" to JsonPrimitive(t.bool("cutOff") == true),
            "cancelled" to JsonPrimitive(cancelled),
            "inFccHours" to (t.bool("inFccHours")?.let { JsonPrimitive(it) } ?: JsonNull),
            "down" to d("downMbps"), "up" to d("upMbps"), "held" to d("heldUpMbps"),
            "latencyIdle" to d("latencyIdleMs"), "latencyLoaded" to d("latencyLoadedMs"),
            "jitter" to d("jitterLoadedMs"), "videoLatency" to d("videoLatencyMs"),
            "durationS" to js(t.long("durationMs")?.let { (it + 500) / 1000 }),
            "standard" to judged(SpeedProfiles.STANDARD),
            "video" to judged(SpeedProfiles.VIDEO_UPLINK),
        ))
    }).toString()

    /** Everything known about one second: {"tick": <the raw recorded line>, "points": [<every property>…]}. */
    fun secondJson(index: Int): String {
        val tick = ticks.getOrNull(index) ?: return "null"
        val pts = MapPoints.tickPoints(tick, name, homePlmn, needGps = false).map { it.point.properties }
        return JsonObject(mapOf("tick" to tick, "points" to JsonArray(pts))).toString()
    }

    /** The Drive's Quality Flags; see [qualityOf]. */
    fun qualityJson(): String = qualityText(QualityCheck.check(ticks, meta, homePlmn))

    /** A zip of the GeoJSON files the app would export. */
    fun geoJsonZip(): ByteArray = zipOf(DriveExports.geoJson(collected, label, runName, speed.layers))

    /** A zip of the KMZ files the app would export. */
    fun kmzZip(): ByteArray = zipOf(DriveExports.kmz(takCollected, label, runName, speed.layers))

    /** The TAK data package the app would export (same package id), or null with no map points. */
    fun takPackage(): ByteArray? = DriveExports.takPackage(takCollected, label, runName, speed.layers)?.bytes

    private fun zipOf(files: List<DriveExports.ExportFile>): ByteArray =
        ZipWriter().apply { files.forEach { add(it.name, it.bytes) } }.finish()
}

/** Builds a zip in the page, e.g. "Convert all drives for TAK": one TAK package per drive. */
@JsExport
class ZipBuilder {
    private val zip = ZipWriter()
    fun add(name: String, bytes: ByteArray) { zip.add(name, bytes) }
    fun finish(): ByteArray = zip.finish()
}

/**
 * The recording's start-time name inside a file name, e.g. "20261203-145018" from
 * "SignalProbe-Home-around-town-20261203-145018.zip"; null if there is none.
 */
@JsExport
fun runNameIn(fileName: String): String? = DriveNames.findRunName(fileName)

/** "Thu Dec 3, 2:50 PM" for a run name. */
@JsExport
fun startedText(runName: String): String = DriveNames.startedText(runName)

/**
 * Quality Flags for a recording, without the rest of the viewer's work, for checking a whole Drive
 * Library: {"seconds", "placement" (or null), "flags": [{"code", "title", "detail", "at"}]}.
 * "at" is the index of the first second the flag applies to, or null.
 */
@JsExport
fun qualityOf(ticksJsonl: String, deviceJson: String?, metaJson: String?): String {
    val ticks = ticksJsonl.lineSequence().mapNotNull { MapPoints.parse(it) }.toList()
    return qualityText(QualityCheck.check(ticks, metaJson?.let { MapPoints.parse(it) }, MapPoints.homePlmns(deviceJson)))
}

internal fun qualityText(r: QualityCheck.Result): String = JsonObject(mapOf(
    "seconds" to JsonPrimitive(r.seconds),
    "placement" to js(r.placement?.label),
    "flags" to JsonArray(r.flags.map { f ->
        JsonObject(mapOf(
            "code" to JsonPrimitive(f.flag.name),
            "title" to JsonPrimitive(f.flag.title),
            "detail" to JsonPrimitive(f.detail),
            "at" to js(f.firstIndex),
        ))
    }),
)).toString()
