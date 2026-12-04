package gov.oregon.odem.signalprobe

import org.json.JSONObject

/**
 * Picks the freshest signal numbers recorded for a SIM at one moment, and the network technology it
 * is actually registered on.
 *
 * Lesson from the first real drive (Android 17, Samsung, Dec 2026): with the screen off, Android's
 * signal report (SignalStrength) stopped updating for up to 28 minutes, while the cell report
 * (CellInfo, refreshed every 5 s) stayed 1-6 s old. The signal report's network type froze too, so a
 * phone on satellite LTE still looked like 5G. So every export takes whichever report is newer, and
 * reads the technology from the network registration, which stayed current.
 */
object SignalPick {
    /** Numbers older than this are not used: the reading shows as "no fresh reading". */
    const val MAX_AGE_MS = 30_000L

    // TelephonyManager network types, as recorded in registrations' accessTech.
    const val TECH_LTE = 13
    const val TECH_NR = 20

    data class Pick(
        val lte: JSONObject?,
        val nr: JSONObject?,
        val legacyRat: String?,
        /** Age of the numbers used, or of the newest numbers seen when all were too old. */
        val ageMs: Long?,
        /** "Signal report", "Cell report", or null when nothing fresh enough was recorded. */
        val source: String?,
    )

    /** The technology of the SIM's mobile (not Wi-Fi) registration: data first, then voice; null if unknown. */
    fun registeredTech(service: JSONObject?): Int? {
        val regs = service?.optJSONArray("registrations") ?: return null
        val wwan = (0 until regs.length()).map { regs.getJSONObject(it) }
            .filter { it.optInt("transport") == 1 && it.optBoolean("registered") && it.optInt("accessTech") != 0 }
        return (wwan.firstOrNull { it.optInt("domain") == 2 } ?: wwan.firstOrNull())?.optInt("accessTech")
    }

    /**
     * @param onlySim true when the phone recorded one SIM, so any registered cell is that SIM's.
     *   With two SIMs, a cell counts only if its network code matches the SIM's current network.
     */
    fun pick(tick: JSONObject, sub: JSONObject, onlySim: Boolean): Pick {
        data class Cand(val lte: JSONObject?, val nr: JSONObject?, val legacy: String?, val age: Long, val source: String)
        val cands = mutableListOf<Cand>()

        sub.optJSONObject("signal")?.let { s ->
            val parts = s.optJSONArray("parts")
            if (parts != null && parts.length() > 0 && s.has("ageMs") && !s.isNull("ageMs")) {
                var lte: JSONObject? = null; var nr: JSONObject? = null; var legacy: String? = null
                for (i in 0 until parts.length()) {
                    val p = parts.getJSONObject(i)
                    when (p.optString("rat")) { "LTE" -> lte = p; "NR" -> nr = p; else -> legacy = p.optString("rat") }
                }
                cands += Cand(lte, nr, legacy, s.optLong("ageMs"), "Signal report")
            }
        }

        val plmn = sub.optJSONObject("service")?.optString("operatorNumeric")?.takeIf { it.isNotEmpty() && it != "null" }
        tick.optJSONArray("cells")?.let { cells ->
            val registered = (0 until cells.length()).map { cells.getJSONObject(it) }.filter { it.optBoolean("registered") }
            val mine = registered.filter { plmn != null && it.optString("mcc") + it.optString("mnc") == plmn }
                .ifEmpty { if (onlySim) registered else emptyList() }
            mine.filter { it.has("ageMs") && it.optJSONObject("signal") != null }.forEach { c ->
                val sig = c.getJSONObject("signal")
                when (c.optString("rat")) {
                    "LTE" -> cands += Cand(sig, null, null, c.optLong("ageMs"), "Cell report")
                    "NR" -> cands += Cand(null, sig, null, c.optLong("ageMs"), "Cell report")
                    else -> cands += Cand(null, null, c.optString("rat"), c.optLong("ageMs"), "Cell report")
                }
            }
        }

        val best = cands.filter { it.age <= MAX_AGE_MS }.minByOrNull { it.age }
            ?: return Pick(null, null, null, cands.minOfOrNull { it.age }, null)
        return Pick(best.lte, best.nr, best.legacy, best.age, best.source)
    }
}
