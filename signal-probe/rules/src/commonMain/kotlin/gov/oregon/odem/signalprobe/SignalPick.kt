package gov.oregon.odem.signalprobe

import kotlinx.serialization.json.JsonObject

/**
 * Picks the freshest signal numbers recorded for a SIM at one moment, and the network technology it
 * is actually registered on.
 *
 * Lesson from the first real drive (Android 17, Samsung, Dec 2026): with the screen off, Android's
 * signal report (SignalStrength) stopped updating for up to 35 minutes, while the cell report
 * (CellInfo, refreshed every 5 s) stayed 1-6 s old. The signal report's network type froze too, so a
 * phone on satellite LTE still looked like 5G. So every export takes whichever report is newer, and
 * reads the technology from the network registration, which stayed current.
 */
object SignalPick {
    /** Numbers older than this are not used: the reading shows as "no fresh reading". */
    const val MAX_AGE_MS = 30_000L

    /** What a reading's Signal Source says when no numbers were fresh enough. */
    const val NO_FRESH = "No fresh reading"

    // TelephonyManager network types, as recorded in registrations' accessTech.
    const val TECH_LTE = 13
    const val TECH_NR = 20

    data class Pick(
        val lte: JsonObject?,
        val nr: JsonObject?,
        val legacyRat: String?,
        /** Age of the numbers used, or of the newest numbers seen when all were too old. */
        val ageMs: Long?,
        /** "Signal report", "Cell report", or null when nothing fresh enough was recorded. */
        val source: String?,
    )

    /** The technology of the SIM's mobile (not Wi-Fi) registration: data first, then voice; null if unknown. */
    fun registeredTech(service: JsonObject?): Int? {
        val regs = service.arr("registrations") ?: return null
        val wwan = regs.mapNotNull { it as? JsonObject }
            .filter { it.int("transport") == 1 && it.bool("registered") == true && (it.int("accessTech") ?: 0) != 0 }
        return (wwan.firstOrNull { it.int("domain") == 2 } ?: wwan.firstOrNull())?.int("accessTech")
    }

    /**
     * @param onlySim true when the phone recorded one SIM, so any registered cell is that SIM's.
     *   With two SIMs, a cell counts only if its network code matches the SIM's current network.
     */
    fun pick(tick: JsonObject, sub: JsonObject, onlySim: Boolean): Pick {
        data class Cand(val lte: JsonObject?, val nr: JsonObject?, val legacy: String?, val age: Long, val source: String)
        val cands = mutableListOf<Cand>()

        sub.obj("signal")?.let { s ->
            val parts = s.arr("parts")?.mapNotNull { it as? JsonObject }
            val age = s.long("ageMs")
            if (!parts.isNullOrEmpty() && age != null) {
                var lte: JsonObject? = null; var nr: JsonObject? = null; var legacy: String? = null
                for (p in parts) {
                    when (val rat = p.str("rat") ?: "") { "LTE" -> lte = p; "NR" -> nr = p; else -> legacy = rat }
                }
                cands += Cand(lte, nr, legacy, age, "Signal report")
            }
        }

        val plmn = sub.obj("service").str("operatorNumeric")?.takeIf { it.isNotEmpty() && it != "null" }
        tick.arr("cells")?.let { cells ->
            val registered = cells.mapNotNull { it as? JsonObject }.filter { it.bool("registered") == true }
            val mine = registered.filter { plmn != null && (it.str("mcc") ?: "") + (it.str("mnc") ?: "") == plmn }
                .ifEmpty { if (onlySim) registered else emptyList() }
            for (c in mine) {
                val age = c.long("ageMs") ?: continue
                val sig = c.obj("signal") ?: continue
                when (val rat = c.str("rat") ?: "") {
                    "LTE" -> cands += Cand(sig, null, null, age, "Cell report")
                    "NR" -> cands += Cand(null, sig, null, age, "Cell report")
                    else -> cands += Cand(null, null, rat, age, "Cell report")
                }
            }
        }

        val best = cands.filter { it.age <= MAX_AGE_MS }.minByOrNull { it.age }
            ?: return Pick(null, null, null, cands.minOfOrNull { it.age }, null)
        return Pick(best.lte, best.nr, best.legacy, best.age, best.source)
    }
}
