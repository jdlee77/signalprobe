package gov.oregon.odem.signalprobe

/**
 * One Radio's Coverage Line during a live Drive: the same rules as the files' line (MapPoints), worked
 * out as the Drive happens. Each stretch of one color is one TAK line that grows as the vehicle moves.
 *
 *  - No service, emergency only and Degraded start a new stretch at once, and are never smoothed away.
 *  - A flip between Strong, Fair and Weak starts a new stretch only once it has lasted [MERGE_UNDER_M];
 *    the new stretch then reaches back to where the flip began, so the colors change in the right place.
 *  - The line breaks, rather than joining, after [GAP_MS] without a position or a jump over [GAP_M].
 *
 * Plain Kotlin, so tests can drive it. Not thread-safe: the Live Feed calls it from one thread.
 *
 * @param idBase the start of every stretch's TAK id; each stretch adds "-l<n>"
 */
class LiveLine(private val idBase: String) {

    /** One stretch of one color. [points] are (lat, lon). */
    class Stretch(val uid: String, val hex: String, val label: String, val startIso: String?) {
        val points = mutableListOf<Pair<Double, Double>>()
        var lengthM = 0.0
        var endIso: String? = startIso
        /** Changed since it was last handed out by [changed]. */
        internal var dirty = true
    }

    private var n = 0
    private var open: Stretch? = null
    private var lastLat = Double.NaN
    private var lastLon = Double.NaN
    private var lastMs = 0L
    /** Stretches that ended and still owe TAK their final shape. */
    private val closed = mutableListOf<Stretch>()

    /** A flip of Strong/Fair/Weak not yet long enough to show: its color, where it began, how far it has gone. */
    private var pendingHex: String? = null
    private var pendingLabel = ""
    private var pendingIndex = 0
    private var pendingM = 0.0
    private var pendingStartIso: String? = null

    /**
     * One second's position and coverage.
     * @param hex the line color (the coverage color; [MapStyle.SATELLITE_LINE_HEX] on a Satellite layer)
     * @param label what the color means, e.g. "Fair (-90 to -105 dBm)" or "Satellite link"
     */
    fun add(lat: Double, lon: Double, timeMs: Long, timeIso: String?, hex: String, label: String) {
        var s = open
        val step = if (lastLat.isNaN()) 0.0 else MapPoints.metersBetween(lastLat, lastLon, lat, lon)
        if (s != null && (timeMs - lastMs > GAP_MS || step > GAP_M)) { close(); s = null }
        val moved = if (s == null) 0.0 else step

        if (s == null) {
            s = start(hex, label, timeIso, from = null)
        } else if (hex == s.hex) {
            pendingHex = null
        } else if (hex in KEEP || s.hex in KEEP) {
            pendingHex = null
            s = start(hex, label, timeIso, from = s)
        } else {
            if (pendingHex != hex) {
                // Mark exactly where the old color was last seen, so a flip that lasts starts there.
                if (lastLat.isFinite() && s.points.last() != (lastLat to lastLon)) s.points += lastLat to lastLon
                pendingHex = hex; pendingLabel = label; pendingIndex = s.points.size - 1; pendingM = 0.0; pendingStartIso = timeIso
            }
            pendingM += moved
            if (pendingM >= MERGE_UNDER_M) s = startBack(s)
        }

        s.lengthM += moved
        val last = s.points.lastOrNull()
        if (last == null || MapPoints.metersBetween(last.first, last.second, lat, lon) >= CORNER_M) s.points += lat to lon
        s.endIso = timeIso ?: s.endIso
        s.dirty = true
        lastLat = lat; lastLon = lon; lastMs = timeMs
        if (s.points.size >= MAX_POINTS) start(s.hex, s.label, timeIso, from = s)
    }

    /** Stretches whose shape changed since the last call, oldest first: each is sent again under its uid. */
    fun changed(): List<Stretch> {
        val out = closed.toMutableList()
        closed.clear()
        open?.takeIf { it.dirty && it.points.size >= 2 }?.let { out += it }
        out.forEach { it.dirty = false }
        return out.filter { it.points.size >= 2 }
    }

    /** The Radio stopped (or the Drive ended): the stretch being drawn ends here. */
    fun close() {
        open?.let { s ->
            if (lastLat.isFinite() && s.points.last() != (lastLat to lastLon)) s.points += lastLat to lastLon
            s.dirty = true; closed += s
        }
        open = null; pendingHex = null
    }

    private fun start(hex: String, label: String, timeIso: String?, from: Stretch?): Stretch {
        val next = Stretch("$idBase-l${++n}", hex, label, timeIso)
        if (from != null) {
            // The new color starts where the last one ended, so the line has no break between them.
            if (lastLat.isFinite() && from.points.last() != (lastLat to lastLon)) from.points += lastLat to lastLon
            from.dirty = true; closed += from
            next.points += from.points.last()
        }
        open = next
        return next
    }

    /** A flip has lasted long enough: it becomes its own stretch, starting where it began. */
    private fun startBack(s: Stretch): Stretch {
        val cut = pendingIndex.coerceIn(0, s.points.size - 1)
        val next = Stretch("$idBase-l${++n}", pendingHex!!, pendingLabel, pendingStartIso)
        next.points += s.points.subList(cut, s.points.size)
        next.lengthM = pendingM
        while (s.points.size > cut + 1) s.points.removeAt(s.points.size - 1)
        s.lengthM = (s.lengthM - pendingM).coerceAtLeast(0.0)
        s.endIso = pendingStartIso ?: s.endIso
        s.dirty = true; closed += s
        pendingHex = null
        open = next
        return next
    }

    companion object {
        /** Short flips under this many meters don't stripe the line (as in the files). */
        const val MERGE_UNDER_M = 150.0
        /** Break the line after this long without a position. */
        const val GAP_MS = 30_000L
        /** Break the line where consecutive positions are this far apart. */
        const val GAP_M = 400.0
        /** A corner every 20 m keeps the road's shape. */
        const val CORNER_M = 20.0
        /** Past this many corners a stretch carries on as a new line, so no single message grows too big. */
        const val MAX_POINTS = 400
        /** Never smoothed away: No service, Emergency only, Degraded. */
        val KEEP = setOf(Band.BLACK.hex, Band.PURPLE.hex, Band.RED.hex)
    }
}
