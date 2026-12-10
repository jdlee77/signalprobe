package gov.oregon.odem.signalprobe

/** The plain-language result of Send test point, so a driver knows where to look next. */
object TestPointReport {
    /**
     * What happened when the app joined the mission and added the point; [error] is null when it worked.
     * [channels]: the TAK channels the mission is in (only people in one of them see it in Data Sync).
     */
    data class Mission(val created: Boolean, val error: String?, val channels: List<String> = emptyList())

    /** One test point's outcome. [estimate]: e.g. "Wi-Fi/cell estimate ±35 m" when placed without GPS. */
    data class Sent(val check: TakLink.Check, val joined: Mission?, val locationAgeMin: Long, val estimate: String?)

    /** True when the TAK setup works end to end: the server kept the connection and the point is in the mission. */
    fun success(check: TakLink.Check, joined: Mission?): Boolean = check.stayedOpen && joined != null && joined.error == null

    fun text(check: TakLink.Check, mission: String, locationAgeMin: Long, joined: Mission? = null, estimate: String? = null): String = buildString {
        if (!check.stayedOpen) {
            append("The phone reached the server, but the server closed the connection right after the test point. ")
            append("It probably did not accept this phone's certificate or account. ")
            append("Ask your TAK admin to check the server's log for this phone's account, and that the account is in a group.")
            return@buildString
        }
        append("The server accepted the connection")
        append(if (check.answered) " and answered." else ". It did not answer, which some servers never do.")
        append("\n\n")
        if (joined != null && joined.error == null) {
            if (joined.created) append("The server had no $mission mission, so this phone created it. ")
            append("The point was added to the $mission mission. In ATAK, open Data Sync, join $mission, and look for \"Signal Probe test point\" in its contents and on the map.")
        } else {
            joined?.error?.let { append("The point reached the server but was not added to the $mission mission: $it\n\n") }
            append("ATAK devices that joined the $mission mission (Data Sync) may still see it on the map.")
        }
        joined?.channels?.takeIf { it.isNotEmpty() }?.let { ch ->
            append("\n\nThe $mission mission is in channel ${ch.joinToString(", ")}. ")
            append("Only ATAK users in ${if (ch.size == 1) "that channel" else "one of those channels"} see it in Data Sync (ATAK: Settings, Channels).")
        }
        if (estimate != null) append("\n\nThere's no GPS fix here, so it's placed at Google's location for this phone ($estimate)")
        else {
            append("\n\nIt's placed where this phone last knew its location")
            append(if (locationAgeMin >= 2) " ($locationAgeMin minutes ago)" else "")
        }
        append(". It fades after 10 seconds, so look right away.")
    }
}
