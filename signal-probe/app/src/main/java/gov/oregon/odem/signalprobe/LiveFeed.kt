package gov.oregon.odem.signalprobe

import org.json.JSONObject
import java.util.UUID

/**
 * The Live Feed (CONTEXT.md): during a Drive, one Live Update per Map Layer each interval, sent
 * at once when Service Status or Link Type changes, and one Catch-up Update after the phone could
 * not send. Plain Kotlin: the service feeds it one second at a time on a background thread.
 *
 * @param now clock in milliseconds (a parameter so tests can drive time)
 */
class LiveFeed(
    private val intervalMs: Long,
    private val mission: String?,
    private val sender: CotSender,
    private val now: () -> Long = System::currentTimeMillis,
    /** Random per Drive: identifies the Drive's points to the TAK server without naming anyone. */
    private val driveId: String = UUID.randomUUID().toString().take(8),
) {
    companion object {
        /** Live points fade from TAK maps after this; the Drive's full package is the lasting map. */
        const val POINT_LIFE_MS = 24 * 60 * 60 * 1000L
        /** Changes send at once, but no more often than this per layer, so a flickering signal can't flood the server. */
        const val MIN_CHANGE_GAP_MS = 5_000L
        /** While the phone can't send, it tries again this often. */
        const val RETRY_MS = 30_000L
        val INTERVALS_S = listOf(0, 15, 30, 60, 300)

        fun intervalLabel(s: Int) = when (s) { 0 -> "Off"; 60 -> "1 min"; 300 -> "5 min"; else -> "$s s" }

        /** A test point to prove the connection; it fades after 5 minutes. With no [mission] it goes to everyone on the server. */
        fun testPoint(mission: String?, lat: Double, lon: Double, timeMs: Long = System.currentTimeMillis()) = CotPoint(
            uid = "signalprobe-test-" + UUID.randomUUID().toString().take(8), lat = lat, lon = lon, accuracyM = null,
            colorHex = MapStyle.SATELLITE_HEX,
            label = if (mission == null) "Signal Probe test point (everyone)" else "Signal Probe test point",
            remarks = if (mission == null) "Connection test from Signal Probe, sent to everyone on the server. Fades after 5 minutes."
                else "Connection test from Signal Probe for the $mission mission. Fades after 5 minutes.",
            timeMs = timeMs, staleMs = 5 * 60_000L, mission = mission,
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

    private class Layer {
        val samples = mutableListOf<Sample>()
        var lastSentStatus: ServiceStatus? = null
        var lastSentAt = 0L
    }

    private class Gap(val startMs: Long, val lat: Double, val lon: Double) {
        /** Seconds spent in each status, per layer, while the phone couldn't send. */
        val seconds = linkedMapOf<String, MutableMap<ServiceStatus, Int>>()
        var lastTry = 0L
    }

    private val layers = linkedMapOf<String, Layer>()
    private var lastFlush = 0L
    private var seq = 0
    private var gap: Gap? = null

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
        if (lastFlush == 0L) lastFlush = t
        val seen = mutableSetOf<String>()
        val urgent = mutableListOf<String>()
        for (props in points) {
            val s = Sample(props, lat, lon, accuracyM, t)
            seen += s.layer
            val isNew = s.layer !in layers
            val layer = layers.getOrPut(s.layer) { Layer() }
            layer.samples += s
            gap?.let { g -> g.seconds.getOrPut(s.layer) { linkedMapOf() }.merge(s.status, 1, Int::plus) }
            val changed = isNew || (layer.lastSentStatus != null && layer.lastSentStatus != s.status)
            if (changed && t - layer.lastSentAt >= MIN_CHANGE_GAP_MS) urgent += s.layer
        }
        // A layer that stopped (the phone left satellite) sends its last update now, then is forgotten.
        val ended = layers.keys.filter { it !in seen }
        ended.forEach { key -> layers[key]?.let { if (it.samples.isNotEmpty()) flush(key, it) }; layers.remove(key) }

        if (t - lastFlush >= intervalMs) {
            layers.forEach { (key, layer) -> if (layer.samples.isNotEmpty()) flush(key, layer) }
            lastFlush = t
        } else {
            urgent.forEach { key -> layers[key]?.let { flush(key, it) } }
        }
    }

    private fun flush(key: String, layer: Layer) {
        val samples = layer.samples.toList()
        layer.samples.clear()
        val rep = representative(samples)
        val last = samples.last()
        val point = update(key, rep, last, samples)
        layer.lastSentStatus = rep.status
        layer.lastSentAt = last.timeMs
        deliver(point)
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

    private fun update(key: String, rep: Sample, last: Sample, samples: List<Sample>): CotPoint {
        val p = rep.props
        val satellite = p.optString("linkType") == "Satellite"
        val sim = key.substringBefore(" · ")
        val label = "$sim · ${p.optString("strength")}"
        val without = samples.count { it.status == ServiceStatus.NO_SERVICE }
        val remarks = buildString {
            append(p.optString("description").trim())
            append("\n\nLive Update covering ${samples.size} s")
            if (!satellite && without in 1 until samples.size) append(", $without s of them with no service")
            append(".")
        }
        return CotPoint(
            uid = "signalprobe-$driveId-${slug(key)}-${++seq}",
            lat = last.lat, lon = last.lon, accuracyM = last.accuracyM,
            colorHex = p.optString("marker-color", MapStyle.NO_SERVICE_HEX),
            label = label, remarks = remarks, timeMs = last.timeMs, staleMs = POINT_LIFE_MS, mission = mission,
            extra = buildMap {
                put("layer", key); put("serviceStatus", rep.status.label); put("strength", p.optString("strength"))
                put("linkType", p.optString("linkType")); put("seconds", samples.size.toString())
                if (rep.dbm != null) put("signalDbm", rep.dbm.toString())
            },
        )
    }

    /** Sends an update, or folds it into the gap while the phone can't send. */
    private fun deliver(point: CotPoint) {
        val t = now()
        val g = gap
        if (g != null) {
            if (t - g.lastTry < RETRY_MS) return
            g.lastTry = t
            if (!sender.send(catchUp(g, t).xml())) return
            gap = null; gapStartMs = 0L; sent++
        }
        if (sender.send(point.xml())) {
            sent++; lastSentMs = t
        } else {
            gap = Gap(point.timeMs, point.lat, point.lon).also { it.lastTry = t }
            gapStartMs = point.timeMs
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
            timeMs = g.startMs, staleMs = POINT_LIFE_MS + (endMs - g.startMs), mission = mission,
            extra = mapOf("catchUp" to "true", "gapSeconds" to ((endMs - g.startMs) / 1000).toString()),
        )
    }

    private fun mins(ms: Long): String {
        val s = ms / 1000
        return if (s < 90) "$s s" else "${(s + 30) / 60} min"
    }

    private fun slug(s: String) = s.lowercase().replace(Regex("[^a-z0-9]+"), "-").trim('-')
}
