package gov.oregon.odem.signalprobe

/** The plain-language result of Send test point, so a driver knows where to look next. */
object TestPointReport {
    /** What happened when the app joined the mission and added the point; [error] is null when it worked. */
    data class Mission(val created: Boolean, val error: String?)

    fun text(check: TakLink.Check, mission: String?, locationAgeMin: Long, joined: Mission? = null): String = buildString {
        if (!check.stayedOpen) {
            append("The phone reached the server, but the server closed the connection right after the test point. ")
            append("It probably did not accept this phone's certificate or account. ")
            append("Ask your TAK admin to check the server's log for this phone's account, and that the account is in a group.")
            return@buildString
        }
        append("The server accepted the connection")
        append(if (check.answered) " and answered." else ". It did not answer, which some servers never do.")
        append("\n\n")
        if (mission == null) {
            append("Look for \"Signal Probe test point (everyone)\" on any ATAK device connected to this server. ")
            append("If it isn't there, the ATAK device and this phone's account are probably in different groups on the server.")
        } else if (joined != null && joined.error == null) {
            if (joined.created) append("The server had no $mission mission, so this phone created it. ")
            append("The point was added to the $mission mission. In ATAK, open Data Sync, join $mission, and look for \"Signal Probe test point\" in its contents and on the map.")
        } else {
            joined?.error?.let { append("The point reached the server but was not added to the $mission mission: $it\n\n") }
            append("ATAK devices that joined the $mission mission (Data Sync) may still see it on the map. ")
            append("If it doesn't show, try again with \"send to everyone\" ticked.")
        }
        append("\n\nIt's placed where this phone last knew its location")
        append(if (locationAgeMin >= 2) " ($locationAgeMin minutes ago)" else "")
        append(". It fades after 10 seconds, so look right away.")
    }
}
