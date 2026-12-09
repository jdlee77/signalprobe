package gov.oregon.odem.signalprobe

import kotlin.math.roundToLong

/**
 * How a Reading is drawn on a Reading map (CONTEXT.md: Network Color, Strength Size, Map Layer).
 * Color says whose network carried the Reading; size says how strong it was.
 * Pure Kotlin with no Android calls, so the rules can be tested on their own.
 */
enum class Network(val label: String, val hex: String, val roamingHex: String) {
    TMOBILE("T-Mobile", "#E20074", "#F7A8CF"),
    ATT("AT&T / FirstNet", "#29B6F6", "#B9E6FC"),
    VERIZON("Verizon", "#D50000", "#F4A3A3"),
    OTHER("Other carrier", "#C9A227", "#EEDC9A"),
}

enum class LinkType(val label: String) { CELL("Cell"), SATELLITE("Satellite") }

/** DOT and DIAMOND: a SIM's cell readings; RING: satellite; SQUARE: a Speed Test. */
enum class Shape { DOT, DIAMOND, RING, SQUARE }

/** One map symbol image. [ringLevel] (satellite only): satellite signal level 0–4, or null if unknown. */
data class Icon(val shape: Shape, val hex: String, val outlined: Boolean = false, val ringLevel: Int? = null) {
    val fileName: String get() = buildString {
        append(shape.name.lowercase()).append('-').append(hex.removePrefix("#").lowercase())
        if (outlined) append("-outlined")
        if (shape == Shape.RING) append("-level").append(ringLevel?.toString() ?: "unknown")
    }.plus(".png")
}

/** Everything a map needs to draw one Reading. */
data class Symbol(
    val icon: Icon,
    /** KML icon scale (1.0 = a Strong SIM 1 dot). */
    val scale: Double,
    /** CalTopo / SARTopo "marker-size" (1 = CalTopo's default size). */
    val markerSize: Double,
    /** Plain-language color meaning, e.g. "T-Mobile, roaming". */
    val colorMeaning: String,
    /** Plain-language size meaning, e.g. "Weak". */
    val strength: String,
    /** The folder this Reading is sorted into inside its Map Layer. */
    val group: String,
)

object MapStyle {
    const val SATELLITE_HEX = "#1A3A8F"
    const val EMERGENCY_HEX = "#FFFFFF"
    const val NO_SERVICE_HEX = "#000000"

    private val IGNORE = RegexOption.IGNORE_CASE

    // Discount brands are colored by the network they run on (Mint → T-Mobile, Visible → Verizon, Cricket → AT&T).
    private val byName = listOf(
        Network.TMOBILE to Regex("t-?mobile|\\bmetro\\b|\\bmint\\b|sprint|ultra mobile|\\bgoogle fi\\b", IGNORE),
        Network.ATT to Regex("at&t|\\batt\\b|firstnet|cricket", IGNORE),
        Network.VERIZON to Regex("verizon|visible|xfinity|spectrum|total wireless", IGNORE),
    )
    private val tmobilePlmn = setOf("310160", "310200", "310210", "310220", "310230", "310240", "310250", "310260",
        "310270", "310310", "310490", "310660", "310800", "312250")
    private val attPlmn = setOf("310030", "310070", "310150", "310170", "310280", "310380", "310410", "310560",
        "310680", "313100", "313110", "313120", "313130", "313140")
    private val verizonPlmn = setOf("310004", "310010", "310012", "310013", "311110", "311390") +
        (311270..311289).map { it.toString() } + (311480..311489).map { it.toString() }

    /** The SIM's own carrier: from its name first, then its home network code (MCC+MNC). */
    fun homeNetwork(simCarrierName: String?, homePlmn: String?): Network {
        simCarrierName?.let { name -> byName.firstOrNull { it.second.containsMatchIn(name) }?.let { return it.first } }
        return when (homePlmn) {
            in tmobilePlmn -> Network.TMOBILE
            in attPlmn -> Network.ATT
            in verizonPlmn -> Network.VERIZON
            else -> Network.OTHER
        }
    }

    /** SIM 1 draws as a dot; any other SIM as a larger diamond, so both show at the same spot. */
    fun cellShape(slot: Int) = if (slot == 0) Shape.DOT else Shape.DIAMOND

    /** Strength Size: Strong biggest, Degraded smallest but never under two-thirds of Strong. */
    private fun sizeOf(band: Band) = when (band) {
        Band.GREEN -> 1.0
        Band.YELLOW -> 0.85
        Band.ORANGE -> 0.75
        Band.RED -> 0.67
        Band.PURPLE, Band.BLACK -> 0.85
        Band.GREY -> 0.75
    }

    private fun strengthName(band: Band) = when (band) {
        Band.GREEN -> "Strong"; Band.YELLOW -> "Fair"; Band.ORANGE -> "Weak"; Band.RED -> "Degraded"
        Band.PURPLE -> "Emergency only"; Band.BLACK -> "No service"; Band.GREY -> "Legacy network or no reading"
    }

    /** Folders inside a cell Map Layer, problems first. */
    val cellGroups: List<String> = listOf(Band.BLACK, Band.PURPLE, Band.RED, Band.ORANGE, Band.YELLOW, Band.GREEN, Band.GREY).map { it.label }

    /** Folders inside a satellite Map Layer, weakest first. */
    val satelliteGroups: List<String> = (0..4).map { satelliteGroup(it) } + satelliteGroup(null)

    private fun satelliteGroup(level: Int?) = if (level == null) "Satellite level unknown" else "Satellite level $level of 4"

    fun cell(slot: Int, band: Band, home: Network, roaming: Boolean): Symbol {
        val shape = cellShape(slot)
        val (hex, meaning) = when (band) {
            Band.BLACK -> NO_SERVICE_HEX to "No service"
            Band.PURPLE -> EMERGENCY_HEX to "Emergency only"
            else -> if (roaming) home.roamingHex to "${home.label}, roaming" else home.hex to home.label
        }
        val outlined = band == Band.ORANGE || band == Band.RED
        val size = sizeOf(band)
        // The diamond is drawn bigger so its corners show around a SIM 1 dot at the same spot.
        val shapeScale = if (shape == Shape.DIAMOND) 1.35 else 1.0
        return Symbol(
            icon = Icon(shape, hex, outlined),
            scale = round2(size * shapeScale),
            markerSize = round2(size * 1.5),
            colorMeaning = meaning,
            strength = strengthName(band),
            group = band.label,
        )
    }

    /** A satellite Reading: a dark blue ring around the SIM's dot, thicker when the satellite signal is stronger. */
    fun satellite(level: Int?): Symbol {
        val lv = Satellite.validLevel(level)
        return Symbol(
            icon = Icon(Shape.RING, SATELLITE_HEX, ringLevel = lv),
            scale = 1.6,
            markerSize = round2(if (lv == null) 1.25 else 1.0 + lv * 0.125),
            colorMeaning = "Satellite",
            strength = if (lv == null) "Satellite level unknown" else "Satellite level $lv of 4",
            group = satelliteGroup(lv),
        )
    }

    private fun round2(x: Double) = (x * 100).roundToLong() / 100.0
}
