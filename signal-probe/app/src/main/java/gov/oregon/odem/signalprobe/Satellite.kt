package gov.oregon.odem.signalprobe

/**
 * Deciding whether a SIM is connected over satellite direct-to-cell.
 *
 * Satellite service such as T-Mobile T-Satellite (Starlink) does not use a separate SIM. The phone's
 * normal T-Mobile SIM roams onto a satellite network when no tower is in reach. So we check each SIM
 * four ways, strongest first:
 *   0. Android 17's carrier-satellite report (TelephonyCallback.CarrierRoamingNtnListener: "mode active")
 *   1. Android's own flag (ServiceState.isUsingNonTerrestrialNetwork, Android 15+)
 *   2. The network registration's flag (NetworkRegistrationInfo.isNonTerrestrialNetwork, Android 15+)
 *   3. The network name the phone shows, e.g. "T-Mobile SpaceX" or "T-Sat+Starlink" (any Android version)
 * The name check is a fallback in case a phone or carrier doesn't set the flags; the recording keeps all three
 * so the test drive shows which ones actually work.
 */
object Satellite {

    private val namePattern = Regex("(?i)(spacex|starlink|t-?sat|skylo|satellite)")

    /** Returns the first name that looks like a satellite network, or null. */
    fun nameMatch(vararg names: String?): String? = names.firstOrNull { it != null && namePattern.containsMatchIn(it) }

    data class Verdict(val connected: Boolean, val detectedBy: String?)

    /** Each flag is null when the phone is too old to report it. */
    fun decide(carrierSatelliteActive: Boolean?, androidFlag: Boolean?, registrationFlag: Boolean?, name: String?): Verdict = when {
        carrierSatelliteActive == true -> Verdict(true, "Android 17 satellite report")
        androidFlag == true -> Verdict(true, "Android flag")
        registrationFlag == true -> Verdict(true, "Network registration flag")
        name != null -> Verdict(true, "Network name \"$name\"")
        else -> Verdict(false, null)
    }
}
