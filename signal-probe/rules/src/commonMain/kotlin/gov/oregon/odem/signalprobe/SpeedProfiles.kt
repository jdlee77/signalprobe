package gov.oregon.odem.signalprobe

/**
 * The Speed Profiles a Speed Test is judged against (CONTEXT.md: Speed Profile). One copy, used by
 * the app when a test finishes and by the exports (and later the Drive Test Viewer), which judge the
 * raw numbers again so every file reads the same.
 */
object SpeedProfiles {

    enum class Verdict(val label: String) { PASS("Pass"), MARGINAL("Marginal"), FAIL("Fail") }

    const val STANDARD = "Standard"
    const val VIDEO_UPLINK = "Video Uplink"

    /** Video Uplink thresholds, from 3GPP TS 22.125 table 7.1-1: 1080p needs 9 Mbps, 720p 4 Mbps, 100 ms. */
    const val VIDEO_PASS_MBPS = 9.0
    const val VIDEO_MARGINAL_MBPS = 4.0
    const val VIDEO_LATENCY_MS = 100.0

    /** The FCC Broadband Data Collection minimums (47 CFR 1.7004(c)(3)): 5G-NR 7/1 Mbps, otherwise 4G LTE's 5/1. */
    fun standardMinimum(network: String): Pair<Double, Double> = if (network.startsWith("5G")) 7.0 to 1.0 else 5.0 to 1.0

    /** Standard: Pass at the federal minimum for the network type, Fail below. */
    fun standard(downMbps: Double?, upMbps: Double?, network: String): Verdict {
        if (downMbps == null || upMbps == null) return Verdict.FAIL
        val (down, up) = standardMinimum(network)
        return if (downMbps >= down && upMbps >= up) Verdict.PASS else Verdict.FAIL
    }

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
}
