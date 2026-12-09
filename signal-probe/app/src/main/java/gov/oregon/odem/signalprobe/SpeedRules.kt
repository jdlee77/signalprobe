package gov.oregon.odem.signalprobe

import org.json.JSONObject
import java.net.URI
import java.util.Calendar

/**
 * The rules for Speed Tests (CONTEXT.md: Speed Test, Spot Test, Speed Profile, Data Budget, Test Server;
 * docs/adr/0009). Pure logic, no Android, so it is tested on the desktop.
 */
object SpeedRules {

    /** Seconds each way in a Full test (the FCC app's pattern: 8 s per direction, 3 connections). */
    const val FULL_SECONDS = 8
    const val STREAMS = 3
    /** The steady upload a Video Uplink Spot Test adds. */
    const val STEADY_SECONDS = 30
    /** Bytes per request: 4 MiB keeps each request inside Cloudflare's free-plan CPU limit (test-server/README.md). */
    const val CHUNK_BYTES = 4 * 1024 * 1024
    /** The first second of each transfer is ramp-up and left out of the speed, as the FCC asks. */
    const val RAMP_UP_MS = 1000L
    /** Automatic tests never closer together than this. */
    const val MIN_GAP_MS = 2 * 60 * 1000L
    /** A Test Area: H3 resolution 8, about 1 km across, the size the FCC counts speed tests in. */
    const val TEST_AREA_RES = 8
    /** Data Budget choices offered at Start, in MB; 2 GB is the default. */
    val BUDGETS_MB = listOf(500, 1000, 2000, 5000, 10000)
    const val DEFAULT_BUDGET_MB = 2000
    /** Warn when this share of the Data Budget is used. */
    const val WARN_SHARE = 0.8

    fun budgetLabel(mb: Int) = if (mb >= 1000) "${mb / 1000} GB" else "$mb MB"

    // ---------- Speed Profiles ----------

    enum class Verdict(val label: String) { PASS("Pass"), MARGINAL("Marginal"), FAIL("Fail") }

    /**
     * Standard: the FCC Broadband Data Collection minimums for the network type
     * (47 CFR 1.7004(c)(3)): 5G-NR 7/1 Mbps, otherwise 4G LTE's 5/1 Mbps.
     */
    fun standard(downMbps: Double?, upMbps: Double?, network: String): Verdict {
        if (downMbps == null || upMbps == null) return Verdict.FAIL
        val (down, up) = if (network.startsWith("5G")) 7.0 to 1.0 else 5.0 to 1.0
        return if (downMbps >= down && upMbps >= up) Verdict.PASS else Verdict.FAIL
    }

    /** Video Uplink thresholds, from 3GPP TS 22.125 table 7.1-1: 1080p needs 9 Mbps, 720p 4 Mbps, 100 ms. */
    const val VIDEO_PASS_MBPS = 9.0
    const val VIDEO_MARGINAL_MBPS = 4.0
    const val VIDEO_LATENCY_MS = 100.0

    /**
     * Video Uplink: Pass when the upload holds 9 Mbps (1080p) with latency under load of 100 ms or less;
     * Marginal when it holds 4 Mbps (720p); Fail below. "Holds" means the upload speed that 90% of the
     * test's seconds reached (the 10th percentile), so one good burst doesn't count as a steady feed.
     */
    fun videoUplink(heldUpMbps: Double?, loadedLatencyMs: Double?): Verdict = when {
        heldUpMbps == null -> Verdict.FAIL
        heldUpMbps >= VIDEO_PASS_MBPS && loadedLatencyMs != null && loadedLatencyMs <= VIDEO_LATENCY_MS -> Verdict.PASS
        heldUpMbps >= VIDEO_MARGINAL_MBPS -> Verdict.MARGINAL
        else -> Verdict.FAIL
    }

    // ---------- When automatic tests run ----------

    /** Why an automatic test does or doesn't run now. Null means run it. */
    fun automaticBlocker(
        area: String?, testedAreas: Set<String>, nowMs: Long, lastTestMs: Long?,
        onSatellite: Boolean, budgetLeft: Long, busy: Boolean,
    ): String? = when {
        busy -> "a test is running"
        area == null -> "waiting for a GPS fix"
        area in testedAreas -> "already tested here"
        lastTestMs != null && nowMs - lastTestMs < MIN_GAP_MS -> "less than 2 min since the last test"
        onSatellite -> "on satellite"
        budgetLeft <= 0 -> "Data Budget spent"
        else -> null
    }

    /** The FCC counts tests between 6 am and 10 pm local time; others still run and are marked. */
    fun inFccHours(cal: Calendar): Boolean = cal.get(Calendar.HOUR_OF_DAY) in 6 until 22

    // ---------- Data Budget ----------

    class Budget(val limitBytes: Long) {
        @Volatile var usedBytes = 0L
            private set
        private var warned = false
        val left get() = limitBytes - usedBytes
        fun add(bytes: Long) { synchronized(this) { usedBytes += bytes } }
        fun raise(extraBytes: Long) = Budget(limitBytes + extraBytes).also { it.add(usedBytes) }
        /** True once, the first time 80% is passed. */
        fun crossedWarning(): Boolean = synchronized(this) {
            if (!warned && usedBytes >= limitBytes * WARN_SHARE) { warned = true; true } else false
        }
        fun line() = "Data used by speed tests: ${mb(usedBytes)} of ${mb(limitBytes)}" +
            (if (left <= 0) " (budget spent)" else if (usedBytes >= limitBytes * WARN_SHARE) " (over 80%)" else "")
        companion object {
            fun ofMb(mb: Int) = Budget(mb * 1_000_000L)
            fun mb(bytes: Long) = if (bytes >= 1_000_000_000) "%.1f GB".format(bytes / 1e9) else "${bytes / 1_000_000} MB"
        }
    }

    // ---------- Test Server ----------

    /**
     * Checks a Test Server address. Only https:// is accepted: Android refuses plain http by default,
     * and test traffic shouldn't be readable on the way. Returns the cleaned address (no trailing slash,
     * no endpoint file name) or throws with a message for the user.
     */
    fun serverAddress(input: String): String {
        val t = input.trim().removeSuffix("/")
        if (t.isEmpty()) throw IllegalArgumentException("Enter the server address.")
        val withScheme = if ("://" in t) t else "https://$t"
        val uri = try { URI(withScheme) } catch (e: Exception) { throw IllegalArgumentException("That isn't a web address.") }
        if (!uri.scheme.equals("https", true)) throw IllegalArgumentException("The address must start with https:// (plain http isn't allowed).")
        if (uri.host.isNullOrBlank() || '.' !in uri.host) throw IllegalArgumentException("That address has no server name.")
        if (uri.query != null || uri.fragment != null) throw IllegalArgumentException("Leave out anything after ? or #.")
        // Someone may paste the address of an endpoint file; keep its folder.
        return withScheme.replace(Regex("/(garbage|empty|getIP)(\\.php)?$", RegexOption.IGNORE_CASE), "")
    }

    /** The address of one LibreSpeed endpoint, with a cache-busting value and the optional key. */
    fun endpoint(server: String, name: String, key: String?, extra: String = ""): String =
        "$server/$name.php?r=${Math.random()}$extra" + (key?.takeIf { it.isNotEmpty() }?.let { "&key=" + java.net.URLEncoder.encode(it, "UTF-8") } ?: "")

    // ---------- Summaries ----------

    fun median(xs: List<Double>): Double? = if (xs.isEmpty()) null else xs.sorted()[xs.size / 2]
    fun percentile(xs: List<Double>, p: Double): Double? =
        if (xs.isEmpty()) null else xs.sorted()[((xs.size - 1) * p).toInt()]
    /** Mean absolute difference between consecutive latency checks (as LibreSpeed and RFC 3550 report jitter). */
    fun jitter(xs: List<Double>): Double? =
        if (xs.size < 2) null else xs.zipWithNext { a, b -> kotlin.math.abs(b - a) }.average()

    fun mbps(bytes: Long, ms: Long): Double? = if (ms <= 0) null else bytes * 8.0 / (ms / 1000.0) / 1e6

    /** One-line result for the status card and the notification. */
    fun summary(r: JSONObject): String {
        if (!r.optBoolean("connected", false)) return "no connection (${r.optString("failure", "failed")})"
        fun f(k: String) = r.optDouble(k).takeIf { !it.isNaN() }?.let { "%.1f".format(it) } ?: "--"
        val lat = r.optDouble("latencyLoadedMs").takeIf { !it.isNaN() } ?: r.optDouble("latencyIdleMs")
        val v = r.optJSONObject("verdicts")
        return "↓ ${f("downMbps")} ↑ ${f("upMbps")} Mbps · ${if (lat.isNaN()) "--" else lat.toInt()} ms" +
            (v?.let { " · Standard ${it.optString("standard")} · Video ${it.optString("videoUplink")}" } ?: "")
    }
}
