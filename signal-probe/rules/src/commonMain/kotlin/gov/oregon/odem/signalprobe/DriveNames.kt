package gov.oregon.odem.signalprobe

/**
 * How a Drive is named in the app, its export files and the viewer. A recording's folder (its
 * "run name") is its start time, e.g. "20261203-145018"; the driver may also give it a name.
 */
object DriveNames {
    private val runTime = Regex("(\\d{4})(\\d{2})(\\d{2})-(\\d{2})(\\d{2})(\\d{2})")
    private val months = listOf("Jan", "Feb", "Mar", "Apr", "May", "Jun", "Jul", "Aug", "Sep", "Oct", "Nov", "Dec")
    private val days = listOf("Sun", "Mon", "Tue", "Wed", "Thu", "Fri", "Sat")

    /** The run name inside a file name, e.g. from "SignalProbe-Hwy-20-20261203-145018.zip". */
    fun findRunName(text: String): String? = runTime.findAll(text).lastOrNull()?.value

    /** The name to show: the driver's name for it, or "Drive Thu Dec 3, 7:00 PM". */
    fun displayName(name: String?, runName: String): String =
        name?.takeIf { it.isNotBlank() } ?: "Drive ${startedText(runName)}"

    /** "Thu Dec 3, 7:00 PM" from "20261203-190000"; the run name itself if it is not a time. */
    fun startedText(runName: String): String {
        val m = runTime.matchEntire(runName) ?: return runName
        val (y, mo, d, h, mi) = m.destructured.toList().take(5).map { it.toInt() }
        if (mo !in 1..12 || d !in 1..31) return runName
        val hour12 = if (h % 12 == 0) 12 else h % 12
        return "${days[dayOfWeek(y, mo, d)]} ${months[mo - 1]} $d, $hour12:${mi.toString().padStart(2, '0')} ${if (h < 12) "AM" else "PM"}"
    }

    private fun dayOfWeek(y: Int, m: Int, d: Int): Int {
        val t = intArrayOf(0, 3, 2, 5, 0, 3, 5, 1, 4, 6, 2, 4)
        val yy = if (m < 3) y - 1 else y
        return (yy + yy / 4 - yy / 100 + yy / 400 + t[m - 1] + d) % 7
    }

    /** File-name-safe version of a label: "Hwy 20 / Sweet Home" -> "Hwy-20-Sweet-Home". */
    fun safe(s: String) = s.replace(Regex("[^A-Za-z0-9]+"), "-").trim('-').take(60)

    /**
     * The raw Drive's file name, without extension: "SignalProbe-Hwy-20-Sisters-20261203-190000" when
     * named, else "SignalProbe-20261203-190000". The Drive Test Viewer finds the start time in it.
     */
    fun runBaseName(name: String?, runName: String): String {
        val label = name?.let { safe(it) }?.takeIf { it.isNotEmpty() }
        return if (label == null) "SignalProbe-$runName" else "SignalProbe-$label-$runName"
    }

    /** More counties than this are shortened to the first ones and "and-N-more". */
    const val MAX_COUNTIES = 3

    /**
     * The name of a Drive's map files (TAK data package, KMZ, GeoJSON), the files shared to Data Sync,
     * without extension: date and start time first so they sort and read well when cut off on a phone,
     * then the counties, the driver's name for the Drive, and the app.
     * "2026-12-03_1450_Lane-Linn_Hwy-20-Sisters_SignalProbe"; parts that are missing are left out.
     */
    fun mapBaseName(name: String?, runName: String, counties: List<String>): String {
        val m = runTime.matchEntire(runName)
        val start = if (m == null) safe(runName) else {
            val (y, mo, d, h, mi) = m.destructured.toList().take(5)
            "$y-$mo-${d}_$h$mi"
        }
        val where = if (counties.size <= MAX_COUNTIES) counties.joinToString("-")
            else counties.take(MAX_COUNTIES).joinToString("-") + "-and-${counties.size - MAX_COUNTIES}-more"
        val label = name?.let { safe(it) }
        return listOf(start, where, label, "SignalProbe").filter { !it.isNullOrEmpty() }.joinToString("_")
    }

    /** One Map Layer's file name, without extension: "<map base name>_SIM1-AT-T-Cell". */
    fun layerBaseName(name: String?, runName: String, counties: List<String>, layer: MapPoints.Layer): String {
        val carrier = layer.carrier.replace(Regex("[^A-Za-z0-9]+"), "-").trim('-').ifEmpty { "SIM" }
        return "${mapBaseName(name, runName, counties)}_SIM${layer.slot + 1}-$carrier-${layer.name?.let { safe(it) } ?: layer.link.label}"
    }

    /**
     * The TAK data package's id. It comes from the run name, so exporting the same drive again (even
     * renamed, even from the viewer) replaces the earlier package in TAK instead of adding a duplicate.
     */
    fun packageUid(runName: String): String = Md5.uuidFromName("signal-probe:$runName".encodeToByteArray())
}
