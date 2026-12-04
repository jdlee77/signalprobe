package gov.oregon.odem.signalprobe

import android.annotation.TargetApi
import android.telephony.TelephonyCallback
import android.telephony.TelephonyManager
import android.telephony.satellite.NtnSignalStrength
import java.util.concurrent.Executor

/**
 * Android 17+: listens to Android's own reports on carrier satellite service ("carrier roaming
 * non-terrestrial network"), which is what T-Mobile T-Satellite is. Kept in its own class so older
 * phones never load it.
 *
 *   mode active   - the SIM is connected through a satellite right now
 *   eligible      - satellite is available here, because no tower is in reach
 *   services      - what the satellite link offers (Android service-type numbers: 2 data, 3 SMS, 5 emergency…)
 *   signal level  - 0 none, 1 poor, 2 moderate, 3 good, 4 great (Android's scale; no dBm is given)
 */
@TargetApi(37)
class NtnWatcher(
    private val tm: TelephonyManager,
    private val onChange: (field: String, value: Any?) -> Unit,
) {
    @Volatile var modeActive: Boolean? = null
    @Volatile var eligible: Boolean? = null
    @Volatile var services: IntArray? = null
    @Volatile var signalLevel: Int? = null

    private val cb = object : TelephonyCallback(), TelephonyCallback.CarrierRoamingNtnListener {
        override fun onCarrierRoamingNtnModeChanged(active: Boolean) { modeActive = active; onChange("modeActive", active) }
        override fun onCarrierRoamingNtnEligibleStateChanged(isEligible: Boolean) { eligible = isEligible; onChange("eligible", isEligible) }
        override fun onCarrierRoamingNtnAvailableServicesChanged(available: IntArray) { services = available; onChange("services", available.toList()) }
        override fun onCarrierRoamingNtnSignalStrengthChanged(s: NtnSignalStrength) { signalLevel = s.level; onChange("signalLevel", s.level) }
    }

    fun start(executor: Executor) = tm.registerTelephonyCallback(executor, cb)
    fun stop() = tm.unregisterTelephonyCallback(cb)

    companion object {
        fun levelName(level: Int?) = when (level) {
            null -> "no report"; 0 -> "none"; 1 -> "poor"; 2 -> "moderate"; 3 -> "good"; 4 -> "great"; else -> "level $level"
        }
    }
}
