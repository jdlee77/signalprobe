package gov.oregon.odem.signalprobe

/** The plain-language result of Send test point, so a driver knows where to look next. */
object TestPointReport {
    fun text(check: TakLink.Check, mission: String?, locationAgeMin: Long): String = buildString {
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
        } else {
            append("Look for \"Signal Probe test point\" in ATAK, which must have joined the $mission mission (Data Sync). ")
            append("If the mission doesn't exist on the server, the point is dropped. ")
            append("If it doesn't show, try again with \"send to everyone\" ticked.")
        }
        append("\n\nIt's placed where this phone last knew its location")
        append(if (locationAgeMin >= 2) " ($locationAgeMin minutes ago)" else "")
        append(" and fades after 5 minutes.")
    }
}
