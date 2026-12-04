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
 * Lessons from the first real drive (Android 17, T-Mobile, Dec 2026):
 *   - The SIM itself can be named "T-Satellite", and the network name can read "T-Satellite" while on an
 *     ordinary tower. Names are therefore never used where Android's flags exist, and the SIM's own name
 *     is never used at all.
 *   - Android 17's report sometimes stayed "active" while the phone was on 5G. Satellite direct-to-cell
 *     is LTE only, so a reading on 5G is never satellite.
 */
object Satellite {

    private val namePattern = Regex("(?i)(spacex|starlink|t-?sat|skylo|satellite)")

    /** Returns the first name that looks like a satellite network, or null. */
    fun nameMatch(vararg names: String?): String? = names.firstOrNull { it != null && namePattern.containsMatchIn(it) }

    data class Verdict(val connected: Boolean, val detectedBy: String?)

    /**
     * @param androidFlag, registrationFlag null when the phone is too old to report them (before Android 15)
     * @param carrierSatelliteActive null before Android 17
     * @param networkName the network name the phone shows (never the SIM's own name)
     * @param onFiveG the reading is on 5G, which satellite service never is
     */
    fun decide(carrierSatelliteActive: Boolean?, androidFlag: Boolean?, registrationFlag: Boolean?,
               networkName: String?, onFiveG: Boolean): Verdict {
        if (onFiveG) return Verdict(false, null)
        val flagsAvailable = androidFlag != null || registrationFlag != null
        val name = if (flagsAvailable) null else nameMatch(networkName)
        return when {
            androidFlag == true -> Verdict(true, "Android flag")
            registrationFlag == true -> Verdict(true, "Network registration flag")
            carrierSatelliteActive == true -> Verdict(true, "Android 17 satellite report")
            name != null -> Verdict(true, "Network name \"$name\"")
            else -> Verdict(false, null)
        }
    }

    /** Android's satellite signal scale is 0-4; anything else is treated as unknown. */
    fun validLevel(level: Int?): Int? = level?.takeIf { it in 0..4 }
}
