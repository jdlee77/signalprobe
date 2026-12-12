package gov.oregon.odem.signalprobe

/**
 * Times for people: when a stretch of a Drive was captured, in Pacific time (the clock in the car in
 * Oregon) with UTC alongside (the clock TAK uses). Plain arithmetic, so the phone and the Drive Test
 * Viewer write exactly the same text; US daylight time rules (second Sunday of March to first Sunday
 * of November, 2 AM).
 */
object DriveClock {
    private val MONTHS = listOf("Jan", "Feb", "Mar", "Apr", "May", "Jun", "Jul", "Aug", "Sep", "Oct", "Nov", "Dec")

    /** A wall-clock time. */
    data class Civil(val year: Int, val month: Int, val day: Int, val hour: Int, val minute: Int, val second: Int)

    /** Seconds since 1970 from an ISO time like 2026-12-03T22:50:49.736Z, or null. */
    fun epochSeconds(iso: String?): Long? {
        val m = iso?.let { ISO.matchEntire(it.trim()) } ?: return null
        val (y, mo, d, h, mi, s) = m.destructured
        return daysFromCivil(y.toInt(), mo.toInt(), d.toInt()) * 86_400L + h.toInt() * 3600 + mi.toInt() * 60 + s.toInt()
    }
    private val ISO = Regex("""(\d{4})-(\d{2})-(\d{2})T(\d{2}):(\d{2}):(\d{2})(?:\.\d+)?Z""")

    /** Pacific wall-clock time and its zone name (PST or PDT). */
    fun pacific(epochS: Long): Pair<Civil, String> {
        val year = civil(epochS).year
        // Daylight time starts 2 AM PST (10:00 UTC) on the second Sunday of March and ends
        // 2 AM PDT (09:00 UTC) on the first Sunday of November.
        val start = nthSunday(year, 3, 2) * 86_400L + 10 * 3600
        val end = nthSunday(year, 11, 1) * 86_400L + 9 * 3600
        val pdt = epochS in start until end
        return civil(epochS + (if (pdt) -7 else -8) * 3600L) to (if (pdt) "PDT" else "PST")
    }

    fun civil(epochS: Long): Civil {
        val days = floorDiv(epochS, 86_400L)
        val secs = (epochS - days * 86_400L).toInt()
        val (y, m, d) = civilFromDays(days)
        return Civil(y, m, d, secs / 3600, secs % 3600 / 60, secs % 60)
    }

    /** "Dec 3, 2026" */
    fun date(c: Civil) = "${MONTHS[c.month - 1]} ${c.day}, ${c.year}"

    /** "2:50 PM" */
    fun clock12(c: Civil): String {
        val h = if (c.hour % 12 == 0) 12 else c.hour % 12
        return "$h:${two(c.minute)} ${if (c.hour < 12) "AM" else "PM"}"
    }

    /** "2026-12-03" */
    fun isoDate(c: Civil) = "${c.year}-${two(c.month)}-${two(c.day)}"

    /** "22:50:49" */
    fun clock24(c: Civil) = "${two(c.hour)}:${two(c.minute)}:${two(c.second)}"

    /** "Captured Dec 3, 2026, 2:50 PM–2:57 PM PST", or "" when the start is unknown. */
    fun capturedLocal(start: String?, end: String?): String {
        val s = epochSeconds(start) ?: return ""
        val (a, zone) = pacific(s)
        val e = epochSeconds(end)?.takeIf { it > s } ?: return "Captured ${date(a)}, ${clock12(a)} $zone"
        val (b, zoneEnd) = pacific(e)
        val endText = if (b.year == a.year && b.month == a.month && b.day == a.day) clock12(b) else "${date(b)}, ${clock12(b)}"
        return "Captured ${date(a)}, ${clock12(a)}–$endText ${if (zoneEnd == zone) zone else zoneEnd}"
    }

    /** "2026-12-03 22:50:49–22:57:26 UTC", or "". */
    fun capturedUtc(start: String?, end: String?): String {
        val s = epochSeconds(start) ?: return ""
        val a = civil(s)
        val e = epochSeconds(end)?.takeIf { it > s } ?: return "${isoDate(a)} ${clock24(a)} UTC"
        val b = civil(e)
        val endText = if (isoDate(b) == isoDate(a)) clock24(b) else "${isoDate(b)} ${clock24(b)}"
        return "${isoDate(a)} ${clock24(a)}–$endText UTC"
    }

    /** The Pacific date a stretch started, "2026-12-03", or "". */
    fun dateCaptured(start: String?): String = epochSeconds(start)?.let { isoDate(pacific(it).first) } ?: ""

    private fun two(n: Int) = if (n < 10) "0$n" else "$n"
    private fun floorDiv(a: Long, b: Long): Long { val q = a / b; return if ((a % b != 0L) && ((a < 0) != (b < 0))) q - 1 else q }

    /** Days since 1970-01-01 (Howard Hinnant's algorithm). */
    private fun daysFromCivil(y0: Int, m: Int, d: Int): Long {
        val y = (if (m <= 2) y0 - 1 else y0).toLong()
        val era = floorDiv(y, 400)
        val yoe = y - era * 400
        val doy = (153 * (if (m > 2) m - 3 else m + 9) + 2) / 5 + d - 1
        val doe = yoe * 365 + yoe / 4 - yoe / 100 + doy
        return era * 146_097 + doe - 719_468
    }

    private fun civilFromDays(z0: Long): Triple<Int, Int, Int> {
        val z = z0 + 719_468
        val era = floorDiv(z, 146_097)
        val doe = z - era * 146_097
        val yoe = (doe - doe / 1460 + doe / 36_524 - doe / 146_096) / 365
        val doy = doe - (365 * yoe + yoe / 4 - yoe / 100)
        val mp = (5 * doy + 2) / 153
        val d = (doy - (153 * mp + 2) / 5 + 1).toInt()
        val m = (if (mp < 10) mp + 3 else mp - 9).toInt()
        val y = (yoe + era * 400 + (if (m <= 2) 1 else 0)).toInt()
        return Triple(y, m, d)
    }

    /** Days since 1970 of the [n]th Sunday of [month]. */
    private fun nthSunday(year: Int, month: Int, n: Int): Long {
        val first = daysFromCivil(year, month, 1)
        val weekday = ((first + 4) % 7 + 7) % 7   // 0 = Sunday; 1970-01-01 was a Thursday
        val firstSunday = first + (7 - weekday) % 7
        return firstSunday + (n - 1) * 7
    }
}
