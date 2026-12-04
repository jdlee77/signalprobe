@file:OptIn(kotlin.time.ExperimentalTime::class)

package gov.oregon.odem.signalprobe

import kotlinx.serialization.json.JsonObject
import kotlin.math.roundToInt
import kotlin.time.Instant

/**
 * Quality Flags (CONTEXT.md): automatic warnings that a Drive may not be trustworthy. A flag never
 * excludes a Drive by itself; a drive test lead reads it and decides (Excluded Drive).
 *
 * The limits are Phase 1's (docs/phase-1-plan.md, step V2):
 *  - Poor GPS: position worse than 20 m, or missing, for over 10% of the Drive
 *  - GPS jumps: the position moved faster than 100 mph between two fixes
 *  - Stale readings: a SIM had service but no fresh signal numbers for over 25% of that time
 *  - Pocket/bag: the driver chose Pocket/bag as the Phone Placement
 *  - Short drive: under 5 minutes
 */
object QualityCheck {
    const val POOR_GPS_M = 20.0
    const val POOR_GPS_SHARE = 0.10
    const val JUMP_MPS = 44.704            // 100 mph
    const val JUMP_MIN_M = 50.0            // ignores small wobbles between nearby fixes
    const val STALE_SHARE = 0.25
    const val SHORT_SEC = 300

    enum class Flag(val title: String) {
        POOR_GPS("Poor GPS"),
        GPS_JUMPS("GPS jumps"),
        STALE("Stale readings"),
        POCKET_BAG("Pocket/bag placement"),
        SHORT("Short drive"),
    }

    /** One raised flag: what it is, a plain sentence, and the first second it applies to (or null). */
    class Found(val flag: Flag, val detail: String, val firstIndex: Int?)

    class Result(
        val flags: List<Found>,
        /** Recorded seconds. */
        val seconds: Int,
        /** Phone Placement from meta.json; null when the Drive did not record one. */
        val placement: PhonePlacement?,
        val poorGpsShare: Double,
        val jumps: Int,
        /** Share of in-service time without fresh numbers, by SIM title ("SIM 2 FirstNet"). */
        val staleShare: Map<String, Double>,
    )

    fun check(ticks: List<JsonObject>, meta: JsonObject?, homePlmn: Map<Int, String>): Result {
        val placement = PhonePlacement.of(meta.str("placement"))
        val found = mutableListOf<Found>()

        // Position quality, and jumps between consecutive fixes.
        var poor = 0
        var firstPoor: Int? = null
        var jumps = 0
        var firstJump: Int? = null
        var last: Triple<Long, Double, Double>? = null
        ticks.forEachIndexed { i, tick ->
            val loc = tick.obj("location")
            val lat = loc.double("lat"); val lon = loc.double("lon")
            val acc = loc.double("accuracyM")
            val fresh = loc != null && lat != null && lon != null && (loc.long("ageMs") ?: 0) <= MapPoints.MAX_GPS_AGE_MS
            if (!fresh || acc == null || acc > POOR_GPS_M) { poor++; if (firstPoor == null) firstPoor = i }
            val t = timeMs(tick.str("time"))
            if (fresh && t != null) {
                last?.let { (t0, lat0, lon0) ->
                    val dt = (t - t0) / 1000.0
                    val d = MapPoints.metersBetween(lat0, lon0, lat!!, lon!!)
                    if (dt > 0 && d >= JUMP_MIN_M && d / dt > JUMP_MPS) { jumps++; if (firstJump == null) firstJump = i }
                }
                last = Triple(t, lat!!, lon!!)
            }
        }
        val poorShare = if (ticks.isEmpty()) 0.0 else poor.toDouble() / ticks.size
        if (poorShare > POOR_GPS_SHARE) {
            found += Found(Flag.POOR_GPS, "GPS was worse than 20 m, or missing, for ${pct(poorShare)} of the drive.", firstPoor)
        }
        if (jumps > 0) {
            found += Found(Flag.GPS_JUMPS, "The position jumped faster than 100 mph ${times(jumps)}.", firstJump)
        }

        // Stale readings: seconds a SIM had service but no fresh signal numbers, as on the timeline.
        val inService = linkedMapOf<String, Int>()
        val stale = linkedMapOf<String, Int>()
        val firstStale = linkedMapOf<String, Int>()
        ticks.forEachIndexed { i, tick ->
            val bySim = MapPoints.tickPoints(tick, "", homePlmn, needGps = false).groupBy { it.slot }
            for ((slot, pts) in bySim) {
                val p = (pts.firstOrNull { it.point.link == LinkType.SATELLITE } ?: pts.first())
                val status = p.point.properties.str("serviceStatus")
                if (status == ServiceStatus.NO_SERVICE.label || status == ServiceStatus.EMERGENCY_ONLY.label) continue
                val sim = "SIM ${slot + 1} ${p.carrier}".trim()
                inService[sim] = (inService[sim] ?: 0) + 1
                if (p.point.properties.str("signalSource") == SignalPick.NO_FRESH) {
                    stale[sim] = (stale[sim] ?: 0) + 1
                    if (sim !in firstStale) firstStale[sim] = i
                }
            }
        }
        val staleShare = inService.mapValues { (sim, n) -> (stale[sim] ?: 0).toDouble() / n }
        val staleSims = staleShare.filterValues { it > STALE_SHARE }
        if (staleSims.isNotEmpty()) {
            found += Found(Flag.STALE, "No fresh signal numbers while in service: " +
                staleSims.entries.joinToString("; ") { (sim, s) -> "$sim ${pct(s)} of the time" } + ".",
                staleSims.keys.mapNotNull { firstStale[it] }.minOrNull())
        }

        if (placement == PhonePlacement.POCKET_BAG) {
            found += Found(Flag.POCKET_BAG, "The phone was in a pocket or bag, so signal reads weaker than a mounted phone.", null)
        }
        if (ticks.size < SHORT_SEC) {
            found += Found(Flag.SHORT, "Only ${minutes(ticks.size)} long; under 5 minutes.", null)
        }
        return Result(found, ticks.size, placement, poorShare, jumps, staleShare)
    }

    /** Milliseconds since 1970 from a recorded ISO time, or null. */
    internal fun timeMs(iso: String?): Long? =
        iso?.let { try { Instant.parse(it).toEpochMilliseconds() } catch (_: Exception) { null } }

    private fun pct(share: Double) = "${(share * 100).roundToInt()}%"
    private fun times(n: Int) = if (n == 1) "once" else "$n times"
    private fun minutes(sec: Int): String = if (sec < 60) "$sec seconds" else "${(sec + 30) / 60} min"
}
