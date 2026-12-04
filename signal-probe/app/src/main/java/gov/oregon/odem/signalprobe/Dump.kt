package gov.oregon.odem.signalprobe

import android.os.Build
import android.os.SystemClock
import android.telephony.CellIdentityGsm
import android.telephony.CellIdentityLte
import android.telephony.CellIdentityNr
import android.telephony.CellIdentityWcdma
import android.telephony.CellInfo
import android.telephony.CellInfoGsm
import android.telephony.CellInfoLte
import android.telephony.CellInfoNr
import android.telephony.CellInfoWcdma
import android.telephony.CellSignalStrength
import android.telephony.CellSignalStrengthGsm
import android.telephony.CellSignalStrengthLte
import android.telephony.CellSignalStrengthNr
import android.telephony.CellSignalStrengthWcdma
import android.telephony.ServiceState
import android.telephony.SignalStrength
import android.telephony.TelephonyDisplayInfo
import org.json.JSONArray
import org.json.JSONObject
import android.annotation.SuppressLint

/**
 * Turns Android telephony objects into JSON, keeping every value the public API offers.
 * Android uses Int.MAX_VALUE (CellInfo.UNAVAILABLE) for "not reported"; we write null instead,
 * so the findings show plainly which fields each phone leaves blank.
 */
@SuppressLint("MissingPermission") // Permissions are granted before recording starts.
object Dump {

    private fun JSONObject.num(key: String, v: Int): JSONObject =
        put(key, if (v == CellInfo.UNAVAILABLE) JSONObject.NULL else v)

    private fun JSONObject.num(key: String, v: Long): JSONObject =
        put(key, if (v == CellInfo.UNAVAILABLE_LONG || v == Long.MAX_VALUE) JSONObject.NULL else v)

    /** Runs a block, recording any error under "<key>Error" instead of crashing the probe. */
    private inline fun JSONObject.safe(key: String, block: () -> Unit) {
        try { block() } catch (t: Throwable) { put(key + "Error", t.toString()) }
    }

    fun signal(ss: SignalStrength?): JSONObject? {
        if (ss == null) return null
        val o = JSONObject()
        o.put("level", ss.level)
        o.put("ageMs", SystemClock.elapsedRealtime() - ss.timestampMillis)
        o.put("parts", JSONArray().apply { ss.cellSignalStrengths.forEach { put(cellSignal(it)) } })
        return o
    }

    fun cellSignal(c: CellSignalStrength): JSONObject {
        val o = JSONObject().put("level", c.level).num("dbm", c.dbm)
        when (c) {
            is CellSignalStrengthLte -> o.put("rat", "LTE")
                .num("rsrp", c.rsrp).num("rsrq", c.rsrq).num("rssnr", c.rssnr)
                .num("rssi", c.rssi).num("cqi", c.cqi).num("timingAdvance", c.timingAdvance)
            is CellSignalStrengthNr -> o.put("rat", "NR")
                .num("ssRsrp", c.ssRsrp).num("ssRsrq", c.ssRsrq).num("ssSinr", c.ssSinr)
                .num("csiRsrp", c.csiRsrp).num("csiRsrq", c.csiRsrq).num("csiSinr", c.csiSinr)
            is CellSignalStrengthWcdma -> o.put("rat", "WCDMA").num("ecNo", c.ecNo)
            is CellSignalStrengthGsm -> o.put("rat", "GSM").num("rssi", c.rssi)
            else -> o.put("rat", c.javaClass.simpleName)
        }
        return o
    }

    fun cell(ci: CellInfo): JSONObject {
        val o = JSONObject()
            .put("registered", ci.isRegistered)
            .put("connection", ci.cellConnectionStatus)
            .put("ageMs", SystemClock.elapsedRealtime() - ci.timestampMillis)
        o.safe("identity") {
            when (ci) {
                is CellInfoLte -> {
                    val id = ci.cellIdentity as CellIdentityLte
                    o.put("rat", "LTE").num("ci", id.ci).num("pci", id.pci).num("tac", id.tac)
                        .num("earfcn", id.earfcn).num("bandwidthKhz", id.bandwidth)
                        .put("bands", JSONArray(id.bands.toList()))
                        .put("mcc", id.mccString).put("mnc", id.mncString)
                        .put("operator", id.operatorAlphaLong?.toString())
                    o.put("signal", cellSignal(ci.cellSignalStrength))
                }
                is CellInfoNr -> {
                    val id = ci.cellIdentity as CellIdentityNr
                    o.put("rat", "NR").num("nci", id.nci).num("pci", id.pci).num("tac", id.tac)
                        .num("nrarfcn", id.nrarfcn)
                        .put("bands", JSONArray(id.bands.toList()))
                        .put("mcc", id.mccString).put("mnc", id.mncString)
                        .put("operator", id.operatorAlphaLong?.toString())
                    o.put("signal", cellSignal(ci.cellSignalStrength))
                }
                is CellInfoWcdma -> {
                    val id = ci.cellIdentity
                    o.put("rat", "WCDMA").num("cid", id.cid).num("lac", id.lac).num("uarfcn", id.uarfcn)
                        .put("mcc", id.mccString).put("mnc", id.mncString)
                        .put("operator", id.operatorAlphaLong?.toString())
                    o.put("signal", cellSignal(ci.cellSignalStrength))
                }
                is CellInfoGsm -> {
                    val id = ci.cellIdentity
                    o.put("rat", "GSM").num("cid", id.cid).num("lac", id.lac).num("arfcn", id.arfcn)
                        .put("mcc", id.mccString).put("mnc", id.mncString)
                        .put("operator", id.operatorAlphaLong?.toString())
                    o.put("signal", cellSignal(ci.cellSignalStrength))
                }
                else -> o.put("rat", ci.javaClass.simpleName).put("raw", ci.toString())
            }
        }
        return o
    }

    fun service(s: ServiceState?): JSONObject? {
        if (s == null) return null
        val o = JSONObject()
            .put("state", s.state) // 0 in service, 1 out of service, 2 emergency only, 3 radio off
            .put("stateName", stateName(s.state))
            .put("operator", s.operatorAlphaLong)
            .put("operatorNumeric", s.operatorNumeric)
            .put("roaming", s.roaming)
        if (Build.VERSION.SDK_INT >= 35) o.safe("ntn") { o.put("nonTerrestrial", s.isUsingNonTerrestrialNetwork) }
        o.safe("registrations") {
            val arr = JSONArray()
            s.networkRegistrationInfoList.forEach { nri ->
                val r = JSONObject()
                    .put("domain", nri.domain)            // 1 voice (CS), 2 data (PS), 3 both
                    .put("transport", nri.transportType)  // 1 cellular (WWAN), 2 Wi-Fi (WLAN)
                    .put("accessTech", nri.accessNetworkTechnology)
                    .put("registered", nri.isRegistered)
                    .put("searching", nri.isSearching)
                    .put("roaming", nri.isRoaming)
                    .put("services", JSONArray(nri.availableServices))
                    .put("plmn", nri.registeredPlmn)
                if (Build.VERSION.SDK_INT >= 35) r.safe("ntn") {
                    r.put("nonTerrestrial", nri.isNonTerrestrialNetwork).put("rejectCause", nri.rejectCause)
                }
                arr.put(r)
            }
            o.put("registrations", arr)
        }
        return o
    }

    fun display(d: TelephonyDisplayInfo?): JSONObject? = d?.let {
        // overrideNetworkType: 0 none, 1 LTE carrier aggregation, 2 LTE advanced pro, 3 5G NSA, 5 5G advanced/mmWave
        JSONObject().put("networkType", it.networkType).put("override", it.overrideNetworkType)
    }

    fun stateName(state: Int) = when (state) {
        ServiceState.STATE_IN_SERVICE -> "In service"
        ServiceState.STATE_OUT_OF_SERVICE -> "Out of service"
        ServiceState.STATE_EMERGENCY_ONLY -> "Emergency only"
        ServiceState.STATE_POWER_OFF -> "Radio off"
        else -> "Unknown($state)"
    }

    /** One-line summary for the live screen: the strongest-looking serving measurement. */
    fun headline(ss: SignalStrength?): String {
        val parts = ss?.cellSignalStrengths ?: return "no signal data"
        if (parts.isEmpty()) return "no signal data"
        return parts.joinToString("  ") { c -> headline(c) }
    }

    fun headline(c: CellSignalStrength): String = when (c) {
        is CellSignalStrengthLte -> "LTE RSRP ${v(c.rsrp)} RSRQ ${v(c.rsrq)} SINR ${v(c.rssnr)}"
        is CellSignalStrengthNr -> "5G SS-RSRP ${v(c.ssRsrp)} SINR ${v(c.ssSinr)}"
        else -> "${c.javaClass.simpleName.removePrefix("CellSignalStrength")} ${v(c.dbm)} dBm"
    }

    private fun v(x: Int) = if (x == CellInfo.UNAVAILABLE) "--" else x.toString()
}
