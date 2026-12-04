package gov.oregon.odem.signalprobe

/**
 * The display rules from CONTEXT.md: Service Status, Signal Metric, and Color Band.
 * Pure Kotlin with no Android calls, so the rules can be tested on their own.
 */
enum class Band(val hex: String, val label: String) {
    GREEN("#00A651", "Strong (> -90 dBm)"),
    YELLOW("#FFD600", "Fair (-90 to -105 dBm)"),
    ORANGE("#FF8C00", "Weak (-105 to -115 dBm)"),
    RED("#E00000", "Degraded (< -115 dBm)"),
    PURPLE("#8E24AA", "Emergency only"),
    BLACK("#000000", "No service"),
    GREY("#9E9E9E", "Legacy network or no reading"),
}

enum class ServiceStatus(val label: String) {
    IN_SERVICE("In Service"), DEGRADED("Degraded"), EMERGENCY_ONLY("Emergency Only"), NO_SERVICE("No Service"),
}

data class Classified(
    val status: ServiceStatus,
    val band: Band,
    val metric: String?,   // "LTE RSRP" or "5G SS-RSRP"; null when no metric applies
    val value: Int?,       // dBm
)

object ColorBand {
    // Android ServiceState.getState() values.
    const val STATE_IN_SERVICE = 0
    const val STATE_OUT_OF_SERVICE = 1
    const val STATE_EMERGENCY_ONLY = 2
    const val STATE_POWER_OFF = 3

    /**
     * @param state Android service state, or null if unknown
     * @param lteRsrp LTE RSRP in dBm, or null if not reported
     * @param nrSsRsrp 5G SS-RSRP in dBm, or null if not reported
     * @return null for readings to discard (radio switched off)
     */
    fun classify(state: Int?, lteRsrp: Int?, nrSsRsrp: Int?): Classified? = when (state) {
        STATE_POWER_OFF -> null
        STATE_OUT_OF_SERVICE -> Classified(ServiceStatus.NO_SERVICE, Band.BLACK, null, null)
        STATE_EMERGENCY_ONLY -> Classified(ServiceStatus.EMERGENCY_ONLY, Band.PURPLE, null, null)
        else -> {
            // On 5G the 5G measurement sets the color; otherwise LTE.
            val (metric, value) = when {
                nrSsRsrp != null -> "5G SS-RSRP" to nrSsRsrp
                lteRsrp != null -> "LTE RSRP" to lteRsrp
                else -> null to null
            }
            when {
                value == null -> Classified(ServiceStatus.IN_SERVICE, Band.GREY, null, null)
                value > -90 -> Classified(ServiceStatus.IN_SERVICE, Band.GREEN, metric, value)
                value >= -105 -> Classified(ServiceStatus.IN_SERVICE, Band.YELLOW, metric, value)
                value >= -115 -> Classified(ServiceStatus.IN_SERVICE, Band.ORANGE, metric, value)
                else -> Classified(ServiceStatus.DEGRADED, Band.RED, metric, value)
            }
        }
    }
}
