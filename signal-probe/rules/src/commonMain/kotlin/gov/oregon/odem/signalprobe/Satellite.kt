package gov.oregon.odem.signalprobe

/**
 * Deciding whether a SIM is connected over satellite direct-to-cell.
 *
 * Satellite service such as T-Mobile T-Satellite (Starlink) does not use a separate SIM. The phone's
 * normal T-Mobile SIM roams onto a satellite network when no tower is in reach. Checks, strongest first:
 *   1. Android's own flag (ServiceState.isUsingNonTerrestrialNetwork, Android 15+)
 *   2. The network registration's flag (NetworkRegistrationInfo.isNonTerrestrialNetwork, Android 15+)
 *   3. Android 17's carrier-satellite report (TelephonyCallback.CarrierRoamingNtnListener: "mode active")
 *   4. The network name, e.g. "T-Mobile SpaceX" - only on phones too old for the flags (before Android 15)
 *
 * Lessons from the first real drive (Android 17, Samsung, T-Mobile, Dec 2026):
 *   - Android's two flags matched the satellite network code (310830, "T-Mobile SpaceX") exactly, every
 *     time. They are trusted first.
 *   - The SIM itself was named "T-Satellite", and the old name check matched it, so every reading was
 *     called satellite. The SIM's own name is never used, and names count only on phones too old for
 *     the flags.
 *   - Satellite direct-to-cell is LTE only, so where only the weaker checks say satellite, a SIM
 *     registered on 5G is not. "5G" must come from the network registration: the signal report's type
 *     froze on 5G while the phone was really on satellite LTE (see SignalPick).
 */
object Satellite {

    private val namePattern = Regex("spacex|starlink|t-?sat|skylo|satellite", RegexOption.IGNORE_CASE)

    /** Returns the first name that looks like a satellite network, or null. */
    fun nameMatch(vararg names: String?): String? = names.firstOrNull { it != null && namePattern.containsMatchIn(it) }

    data class Verdict(val connected: Boolean, val detectedBy: String?)

    /**
     * @param androidFlag, registrationFlag null when the phone is too old to report them (before Android 15)
     * @param carrierSatelliteActive null before Android 17
     * @param networkName the network name the phone shows (never the SIM's own name)
     * @param onFiveG the SIM is registered on 5G (from the registration), which satellite service never is
     */
    fun decide(carrierSatelliteActive: Boolean?, androidFlag: Boolean?, registrationFlag: Boolean?,
               networkName: String?, onFiveG: Boolean): Verdict {
        if (androidFlag == true) return Verdict(true, "Android flag")
        if (registrationFlag == true) return Verdict(true, "Network registration flag")
        if (onFiveG) return Verdict(false, null)
        val flagsAvailable = androidFlag != null || registrationFlag != null
        val name = if (flagsAvailable) null else nameMatch(networkName)
        return when {
            carrierSatelliteActive == true -> Verdict(true, "Android 17 satellite report")
            name != null -> Verdict(true, "Network name \"$name\"")
            else -> Verdict(false, null)
        }
    }

    /** Android's satellite signal scale is 0-4; anything else is treated as unknown. */
    fun validLevel(level: Int?): Int? = level?.takeIf { it in 0..4 }

    /** Android's satellite signal level in words. */
    fun levelName(level: Int?) = when (level) {
        null -> "no report"; 0 -> "none"; 1 -> "poor"; 2 -> "moderate"; 3 -> "good"; 4 -> "great"; else -> "level $level"
    }
}
