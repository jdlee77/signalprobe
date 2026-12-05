package gov.oregon.odem.signalprobe

/**
 * Change maps (step V4): the same hexes in two periods, Before and After, and whether coverage got
 * better or worse there, for example after a new tower or during an outage.
 *
 * Each period is summarized exactly as the hex map does it ([HexSummary.summarize]), with the same
 * carrier, link type, size, placement and stale-reading choices. Then each hex driven in both periods
 * gets one [Kind], decided in this order:
 *  1. No signal numbers in either period: [Kind.NO_NUMBERS].
 *  2. No service in both periods' statistic: [Kind.STILL_NONE].
 *  3. The statistic went from a number to No Service, or the share of no-service time rose by
 *     [SERVICE_STEP] points or more: [Kind.LOST]. The reverse: [Kind.GAINED].
 *  4. Otherwise the statistic moved by [DBM_STEP] dB (or [SATELLITE_STEP] satellite level) or more:
 *     [Kind.BETTER] or [Kind.WORSE]; less: [Kind.SAME].
 * Hexes driven in only one period are [Kind.ONLY_BEFORE] or [Kind.ONLY_AFTER].
 * A change is Low Confidence when either period is (by the query's thresholds).
 */
object HexChange {
    /** About the spread of two drives' readings at the same place on the same day. */
    const val DBM_STEP = 6
    const val SATELLITE_STEP = 1
    /** Percentage points of no-service time. */
    const val SERVICE_STEP = 25

    enum class Kind(val key: String, val label: String, val hex: String) {
        GAINED("gained", "Gained service", "#08519C"),
        BETTER("better", "Better", "#6BAED6"),
        SAME("same", "About the same", "#D9D9D9"),
        WORSE("worse", "Worse", "#FD8D3C"),
        LOST("lost", "Lost service", "#B30000"),
        STILL_NONE("none", "No service both times", "#000000"),
        NO_NUMBERS("numbers", "No signal numbers", "#9E9E9E"),
        ONLY_BEFORE("before", "Driven only before", "#9E9E9E"),
        ONLY_AFTER("after", "Driven only after", "#9E9E9E"),
    }

    class Change(
        val hex: String,
        val kind: Kind,
        val before: HexSummary.Stats?,
        val after: HexSummary.Stats?,
        /** After minus before, in dB or satellite levels, when both are numbers. */
        val delta: Int?,
        /** After minus before no-service share, in percentage points, when driven both times. */
        val noServiceDelta: Int?,
    ) {
        val lowConfidence get() = before?.lowConfidence == true || after?.lowConfidence == true
    }

    fun value(s: HexSummary.Stats, worst: Boolean) = if (worst) s.worst10 else s.median

    fun classify(hex: String, before: HexSummary.Stats?, after: HexSummary.Stats?, link: LinkType, worst: Boolean): Change {
        if (before == null) return Change(hex, Kind.ONLY_AFTER, null, after, null, null)
        if (after == null) return Change(hex, Kind.ONLY_BEFORE, before, null, null, null)
        val b = value(before, worst)
        val a = value(after, worst)
        val ns = HexSummary.share(after.noService, after.readings) - HexSummary.share(before.noService, before.readings)
        val none = HexSummary.NO_SERVICE
        val delta = if (b != null && a != null && b != none && a != none) a - b else null
        val step = if (link == LinkType.SATELLITE) SATELLITE_STEP else DBM_STEP
        val kind = when {
            b == null && a == null -> Kind.NO_NUMBERS
            b == none && a == none -> Kind.STILL_NONE
            a == none && b != none -> Kind.LOST
            b == none && a != none -> Kind.GAINED
            ns >= SERVICE_STEP -> Kind.LOST
            ns <= -SERVICE_STEP -> Kind.GAINED
            delta == null -> Kind.NO_NUMBERS
            delta >= step -> Kind.BETTER
            delta <= -step -> Kind.WORSE
            else -> Kind.SAME
        }
        return Change(hex, kind, before, after, delta, ns)
    }

    /** Every hex driven in either period. [q]'s months are ignored: [before] and [after] are used. */
    fun compare(
        drives: Collection<HexSummary.DriveTallies>, q: HexSummary.Query,
        before: Set<String>, after: Set<String>, worst: Boolean,
    ): List<Change> {
        fun period(months: Set<String>) = HexSummary.summarize(drives,
            HexSummary.Query(q.size, q.carrier, q.link, months, q.placements, q.includeStale, q.minReadings, q.minDrives, q.spacing)).associateBy { it.hex }
        val b = period(before)
        val a = period(after)
        return (b.keys + a.keys).map { classify(it, b[it], a[it], q.link, worst) }
    }

    /** The Change Map export's columns, one row per hex. */
    val EXPORT_COLUMNS = listOf(
        "hexId", "hexSize", "simCarrier", "linkType", "statistic", "beforeMonths", "afterMonths",
        "change", "changeValue", "beforeValue", "afterValue", "before", "after",
        "beforeNoServicePct", "afterNoServicePct", "noServiceChangePts",
        "beforeReadings", "afterReadings", "beforeDrives", "afterDrives", "lowConfidence", "includesStale", "valueUnit",
    )

    fun exportValues(c: Change, q: HexSummary.Query, before: Set<String>, after: Set<String>, worst: Boolean): List<Any?> {
        fun num(s: HexSummary.Stats?) = s?.let { value(it, worst) }?.takeIf { it != HexSummary.NO_SERVICE }
        fun words(s: HexSummary.Stats?) = s?.let { HexSummary.look(value(it, worst), q.link).second }
        fun ns(s: HexSummary.Stats?) = s?.let { HexSummary.share(it.noService, it.readings) }
        return listOf(
            c.hex, q.size.key, q.carrier, if (q.link == LinkType.CELL) "Terrestrial" else "Satellite",
            if (worst) "worst 10%" else "median", before.sorted().joinToString(" "), after.sorted().joinToString(" "),
            c.kind.label, c.delta, num(c.before), num(c.after), words(c.before), words(c.after),
            ns(c.before), ns(c.after), c.noServiceDelta,
            c.before?.readings, c.after?.readings, c.before?.drives, c.after?.drives, c.lowConfidence, q.includeStale,
            if (q.link == LinkType.CELL) "dBm" else "satellite level 0-4",
        )
    }
}
