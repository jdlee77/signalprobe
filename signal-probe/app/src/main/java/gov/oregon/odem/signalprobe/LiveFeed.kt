package gov.oregon.odem.signalprobe

import org.json.JSONObject
import java.util.UUID

/**
 * The Live Feed (CONTEXT.md): during a Drive, one Live Update per Map Layer each time the vehicle has
 * moved the chosen distance (Live Spacing), sent at once when Service Status or Link Type changes, and
 * one Catch-up Update after the phone could not send. Each update moves the Radio's Live Marker and
 * redraws its Coverage Line ([LiveLine]) up to where the vehicle is, so TAK maps show the same colored
 * line as the saved files, growing behind the marker. Spacing by distance, not time, keeps a parked
 * vehicle from sending again and again. Plain Kotlin: the service feeds it one second at a
 * time on a background thread.
 *
 * @param now clock in milliseconds (a parameter so tests can drive time)
 */
class LiveFeed(
    /** Live Spacing: a new Live Update (and a longer line) after the vehicle moves this many meters. */
    private val spacingM: Double,
    private val mission: String?,
    private val sender: CotSender,
    private val now: () -> Long = System::currentTimeMillis,
    /** Random per Drive: identifies the Drive's points to the TAK server without naming anyone. */
    private val driveId: String = UUID.randomUUID().toString().take(8),
    /** How long the Coverage Line stays on TAK maps, chosen by the driver at Start (Problem Points stay at least 12 hours). */
    private val keepMs: Long = DEFAULT_KEEP_MIN * 60_000L,
) {
    companion object {
        /**
         * Each Radio's Live Marker is one point that moves with the Drive; it fades this long after its
         * last update, so a finished Drive's markers leave the map.
         */
        const val MARKER_LIFE_MS = 15 * 60 * 1000L
        /** While parked, the Live Marker is refreshed this often, so it doesn't fade. */
        const val HEARTBEAT_MS = 5 * 60 * 1000L
        /** A marker whose Radio stopped (the phone left satellite) fades this soon after its last update. */
        const val ENDED_MARKER_LIFE_MS = 60 * 1000L
        /** Problem Points (lost service, emergency only, onto satellite, Catch-up Updates) stay this long. */
        const val PROBLEM_LIFE_MS = 12 * 60 * 60 * 1000L
        /** How long the Coverage Line stays, in minutes: the driver's choices at Start. */
        val KEEP_CHOICES_MIN = listOf(15, 60, 12 * 60, 24 * 60, 7 * 24 * 60)
        const val DEFAULT_KEEP_MIN = 12 * 60

        fun keepLabel(min: Int) = when {
            min < 60 -> "$min min"
            min < 24 * 60 -> "${min / 60} h"
            min == 24 * 60 -> "24 h"
            else -> "${min / (24 * 60)} days"
        }

        /** The connection test point fades quickly, so it never clutters anyone's map. */
        const val TEST_POINT_LIFE_MS = 10 * 1000L
        /** Changes send at once, but no more often than this per layer, so a flickering signal can't flood the server. */
        const val MIN_CHANGE_GAP_MS = 5_000L
        /** While the phone can't send, it tries again this often. */
        const val RETRY_MS = 30_000L
        /** Live Spacing choices at Start, in meters; 0 turns the Live Feed off. */
        val SPACINGS_M = listOf(0, 100, 250, 500, 1000)
        const val DEFAULT_SPACING_M = 250

        fun spacingLabel(m: Int) = when { m == 0 -> "Off"; m >= 1000 -> "${m / 1000} km"; else -> "$m m" }

        /** A test point to prove the connection to the mission; it fades after 10 seconds. */
        fun testPoint(mission: String, lat: Double, lon: Double, timeMs: Long = System.currentTimeMillis()) = CotPoint(
            uid = "signalprobe-test-" + UUID.randomUUID().toString().take(8), lat = lat, lon = lon, accuracyM = null,
            colorHex = MapStyle.SATELLITE_HEX,
            label = "Signal Probe test point",
            remarks = "Connection test from Signal Probe for the $mission mission. Fades after 10 seconds.",
            timeMs = timeMs, staleMs = TEST_POINT_LIFE_MS, mission = mission,
        )

        private val severity = listOf(ServiceStatus.IN_SERVICE, ServiceStatus.DEGRADED, ServiceStatus.EMERGENCY_ONLY, ServiceStatus.NO_SERVICE)
        private fun statusOf(label: String) = ServiceStatus.entries.firstOrNull { it.label == label } ?: ServiceStatus.NO_SERVICE
    }

    /** One second of one Map Layer. */
    private class Sample(val props: JSONObject, val lat: Double, val lon: Double, val accuracyM: Double?, val timeMs: Long) {
        val status = statusOf(props.optString("serviceStatus"))
        val dbm: Int? = if (props.isNull("signalDbm")) null else props.optInt("signalDbm", Int.MIN_VALUE).takeIf { it != Int.MIN_VALUE }
        val layer: String = props.optString("layer")
    }

    private inner class Layer(key: String) {
        val samples = mutableListOf<Sample>()
        val line = LiveLine("signalprobe-$driveId-${slug(key)}")
        var lastSentStatus: ServiceStatus? = null
        var lastSentAt = 0L
        /** The problem this Radio last left a Problem Point for, until it is back in service. */
        var marked: ServiceStatus? = null
        var satelliteMarked = false
        /** Where this Radio's last Live Update was sent from. */
        var trailLat = Double.NaN
        var trailLon = Double.NaN
    }

    private class Gap(val startMs: Long, val lat: Double, val lon: Double) {
        /** Seconds spent in each status, per layer, while the phone couldn't send. */
        val seconds = linkedMapOf<String, MutableMap<ServiceStatus, Int>>()
        var lastTry = 0L
    }

    private val layers = linkedMapOf<String, Layer>()
    private var seq = 0
    private var gap: Gap? = null
    /**
     * Coverage Line stretches waiting to reach TAK, by uid, newest shape only. Kept until sent, so a
     * stretch drawn while the phone couldn't send (often a dead zone) still reaches the map afterwards.
     */
    private val unsentLines = linkedMapOf<String, Out>()

    @Volatile var sent = 0
        private set
    @Volatile private var lastSentMs = 0L
    @Volatile private var gapStartMs = 0L

    /** One line for the driver: is the Live Feed getting through? */
    fun status(at: Long = now()): String = when {
        gapStartMs > 0 -> "Live: waiting for signal (${mins(at - gapStartMs)})"
        lastSentMs > 0 -> "Live: sent ${(at - lastSentMs) / 1000} s ago"
        else -> "Live: connecting"
    }

    /** One second of map points (from GeoJsonExport.tickPoints), with the position they were taken at. */
    fun offer(points: List<JSONObject>, lat: Double, lon: Double, accuracyM: Double?) {
        val t = now()
        val seen = mutableSetOf<String>()
        val urgent = mutableListOf<String>()
        for (props in points) {
            val s = Sample(props, lat, lon, accuracyM, t)
            seen += s.layer
            val isNew = s.layer !in layers
            val layer = layers.getOrPut(s.layer) { Layer(s.layer) }
            layer.samples += s
            val satellite = props.optString("linkType") == "Satellite"
            layer.line.add(lat, lon, t, props.optString("time").takeIf { it.isNotEmpty() },
                hex = if (satellite) MapStyle.SATELLITE_LINE_HEX else props.optString("marker-color", MapStyle.NO_SERVICE_HEX),
                label = if (satellite) "Satellite link" else props.optString("colorBand"))
            gap?.let { g -> g.seconds.getOrPut(s.layer) { linkedMapOf() }.merge(s.status, 1, Int::plus) }
            val changed = isNew || (layer.lastSentStatus != null && layer.lastSentStatus != s.status)
            if (changed && t - layer.lastSentAt >= MIN_CHANGE_GAP_MS) urgent += s.layer
        }
        // A layer that stopped (the phone left satellite) sends its last update now, then is forgotten.
        val ended = layers.keys.filter { it !in seen }
        ended.forEach { key ->
            layers[key]?.let { it.line.close(); if (it.samples.isNotEmpty()) flush(key, it, ending = true) else { queueLines(key, it); deliver(emptyList()) } }
            layers.remove(key)
        }

        for ((key, layer) in layers) {
            if (layer.samples.isEmpty()) continue
            val moved = moved(layer)
            when {
                key in urgent -> flush(key, layer, urgent = true)
                moved >= spacingM -> flush(key, layer)
                t - layer.lastSentAt >= HEARTBEAT_MS -> flush(key, layer)
            }
        }
        // Updates come from distance, so a parked phone may send nothing for minutes: retry a waiting
        // Catch-up Update on its own, and once it gets through, bring each marker up to date.
        gap?.let { g ->
            if (t - g.lastTry >= RETRY_MS) {
                deliver(emptyList())
                if (gap == null) layers.forEach { (key, layer) -> if (layer.samples.isNotEmpty()) flush(key, layer) }
            }
        }
    }

    /** Meters from where this Radio's last Live Update was sent to its latest position; infinite before the first. */
    private fun moved(layer: Layer): Double {
        val s = layer.samples.lastOrNull() ?: return 0.0
        return if (layer.trailLat.isNaN()) Double.POSITIVE_INFINITY
            else MapPoints.metersBetween(layer.trailLat, layer.trailLon, s.lat, s.lon)
    }

    private fun flush(key: String, layer: Layer, ending: Boolean = false, urgent: Boolean = false) {
        val samples = layer.samples.toList()
        layer.samples.clear()
        val rep = representative(samples)
        val last = samples.last()
        val marker = update(key, rep, last, samples, ending)
        // The line goes first (deliver sends queued lines before points), so the Live Marker is drawn on top.
        queueLines(key, layer)
        val out = mutableListOf<Out>()
        layer.trailLat = last.lat; layer.trailLon = last.lon
        out += Out(marker.xml(), marker.timeMs, marker.lat, marker.lon)
        problem(key, layer, rep, last)?.let { out += Out(it.xml(), it.timeMs, it.lat, it.lon) }
        layer.lastSentStatus = rep.status
        layer.lastSentAt = last.timeMs
        deliver(out, urgent)
    }

    /** Queues the Radio's Coverage Line stretches that changed since its last update, as TAK lines. */
    private fun queueLines(key: String, layer: Layer) = layer.line.changed().forEach { s ->
        val details = DriveExports.lineDetails(s.label, s.lengthM, key, s.startIso, s.endIso)
        val satellite = s.hex == MapStyle.SATELLITE_LINE_HEX
        val line = CotLine(
            uid = s.uid, points = s.points.toList(), colorHex = s.hex,
            widthPx = if (satellite) MapStyle.SATELLITE_LINE_WIDTH else MapStyle.LINE_WIDTH,
            label = details.first(), remarks = details.joinToString("\n"),
            timeMs = now(), staleMs = keepMs, mission = mission,
            extra = mapOf("layer" to key, "coverage" to s.label, "lengthM" to Math.round(s.lengthM).toString(),
                "dateCaptured" to DriveClock.dateCaptured(s.startIso), "coverageLine" to "true"),
        )
        unsentLines[s.uid] = Out(line.xml(), line.timeMs, s.points.last().first, s.points.last().second)
    }

    /** One message to send, with where and when it was, for a Catch-up Update if it can't go. */
    private class Out(val xml: String, val timeMs: Long, val lat: Double, val lon: Double)

    /**
     * A Problem Point when this Radio newly lost service, fell to emergency only, or went onto
     * satellite: it stays where it happened after the Live Marker moves on. One per problem, not one
     * per interval while it lasts.
     */
    private fun problem(key: String, layer: Layer, rep: Sample, last: Sample): CotPoint? {
        val sim = key.substringBefore(" · ")
        val satellite = rep.props.optString("linkType") == "Satellite"
        val what = when {
            satellite && !layer.satelliteMarked -> { layer.satelliteMarked = true; "On satellite" }
            satellite -> return null
            rep.status == ServiceStatus.NO_SERVICE || rep.status == ServiceStatus.EMERGENCY_ONLY -> {
                if (layer.marked == rep.status) return null
                layer.marked = rep.status
                if (rep.status == ServiceStatus.NO_SERVICE) "No service" else "Emergency only"
            }
            else -> { layer.marked = null; return null }
        }
        return CotPoint(
            uid = "signalprobe-$driveId-${slug(key)}-p${++seq}",
            lat = rep.lat, lon = rep.lon, accuracyM = rep.accuracyM,
            colorHex = rep.props.optString("marker-color", MapStyle.NO_SERVICE_HEX),
            label = "$sim · $what ${clock(rep.timeMs)}",
            remarks = "${rep.props.optString("description").trim()}\n\n$what here at ${CotPoint.iso(rep.timeMs)}.",
            timeMs = rep.timeMs, staleMs = maxOf(PROBLEM_LIFE_MS, keepMs), mission = mission,
            extra = mapOf("layer" to key, "problem" to what, "serviceStatus" to rep.status.label),
        )
    }

    /**
     * The Live Update's reading: the latest one with the worst problem if service was lost or
     * emergency-only; otherwise the median strength, so one odd second neither hides nor invents a weak spot.
     */
    private fun representative(samples: List<Sample>): Sample {
        val worst = samples.maxBy { severity.indexOf(it.status) }
        if (worst.status == ServiceStatus.NO_SERVICE || worst.status == ServiceStatus.EMERGENCY_ONLY) {
            return samples.last { it.status == worst.status }
        }
        val withDbm = samples.filter { it.dbm != null }.sortedBy { it.dbm }
        return if (withDbm.isEmpty()) samples.last() else withDbm[withDbm.size / 2]
    }

    /** The Radio's Live Marker: one point per Radio that moves with the Drive and shows its latest service. */
    private fun update(key: String, rep: Sample, last: Sample, samples: List<Sample>, ending: Boolean): CotPoint {
        val p = rep.props
        val satellite = p.optString("linkType") == "Satellite"
        val sim = key.substringBefore(" · ")
        // Short, so it doesn't cover the line; the coverage is the dot's color and in the details.
        val label = if (satellite) "$sim · Satellite" else sim
        val without = samples.count { it.status == ServiceStatus.NO_SERVICE }
        val remarks = buildString {
            append(p.optString("description").trim())
            append("\n\nLive Update covering ${samples.size} s")
            if (!satellite && without in 1 until samples.size) append(", $without s of them with no service")
            append(".")
        }
        return CotPoint(
            uid = "signalprobe-$driveId-${slug(key)}",
            lat = last.lat, lon = last.lon, accuracyM = last.accuracyM,
            colorHex = p.optString("marker-color", MapStyle.NO_SERVICE_HEX),
            label = label, remarks = remarks, timeMs = last.timeMs,
            staleMs = if (ending) ENDED_MARKER_LIFE_MS else MARKER_LIFE_MS, mission = mission,
            extra = buildMap {
                put("layer", key); put("serviceStatus", rep.status.label); put("strength", p.optString("strength"))
                put("linkType", p.optString("linkType")); put("seconds", samples.size.toString())
                if (rep.dbm != null) put("signalDbm", rep.dbm.toString())
            },
        )
    }

    /** Sends a marker update (and any Problem Point), or folds them into the gap while the phone can't send. */
    /** @param urgent a change of service, often the moment signal returns: try at once instead of waiting [RETRY_MS] */
    private fun deliver(points: List<Out>, urgent: Boolean = false) {
        val t = now()
        val g = gap
        if (g != null) {
            if (t - g.lastTry < RETRY_MS && !urgent) return
            g.lastTry = t
            if (!sender.send(catchUp(g, t).xml())) return
            gap = null; gapStartMs = 0L; sent++
        }
        val lines = unsentLines.entries.iterator()
        while (lines.hasNext()) {
            val line = lines.next().value
            if (!sender.send(line.xml)) {
                gap = Gap(line.timeMs, line.lat, line.lon).also { it.lastTry = t }
                gapStartMs = line.timeMs
                return
            }
            sent++; lastSentMs = t
            lines.remove()
        }
        for (point in points) {
            if (sender.send(point.xml)) {
                sent++; lastSentMs = t
            } else {
                gap = Gap(point.timeMs, point.lat, point.lon).also { it.lastTry = t }
                gapStartMs = point.timeMs
                return
            }
        }
    }

    /** The single update describing a stretch the phone couldn't send, placed where it began. */
    private fun catchUp(g: Gap, endMs: Long): CotPoint {
        val anyNoService = g.seconds.values.any { (it[ServiceStatus.NO_SERVICE] ?: 0) > 0 }
        val remarks = buildString {
            append("The drive phone could not send for ${mins(endMs - g.startMs)}")
            append(" (${CotPoint.iso(g.startMs)} to ${CotPoint.iso(endMs)}), starting here.")
            g.seconds.forEach { (layer, byStatus) ->
                append("\n$layer: ")
                append(byStatus.entries.joinToString(", ") { (s, n) -> "${s.label} ${mins(n * 1000L)}" })
            }
        }
        return CotPoint(
            uid = "signalprobe-$driveId-gap-${++seq}", lat = g.lat, lon = g.lon, accuracyM = null,
            colorHex = if (anyNoService) MapStyle.NO_SERVICE_HEX else "#808080",
            label = "No updates for ${mins(endMs - g.startMs)}", remarks = remarks,
            timeMs = g.startMs, staleMs = maxOf(PROBLEM_LIFE_MS, keepMs) + (endMs - g.startMs), mission = mission,
            extra = mapOf("catchUp" to "true", "gapSeconds" to ((endMs - g.startMs) / 1000).toString()),
        )
    }

    private fun mins(ms: Long): String {
        val s = ms / 1000
        return if (s < 90) "$s s" else "${(s + 30) / 60} min"
    }

    /** The phone's local time of day, e.g. "14:32", for Problem Point labels. */
    private fun clock(ms: Long): String = java.text.SimpleDateFormat("HH:mm", java.util.Locale.US).format(java.util.Date(ms))

    private fun slug(s: String) = s.lowercase().replace(Regex("[^a-z0-9]+"), "-").trim('-')
}
