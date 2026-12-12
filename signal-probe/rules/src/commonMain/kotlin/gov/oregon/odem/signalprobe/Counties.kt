package gov.oregon.odem.signalprobe

import kotlin.math.cos
import kotlin.math.sqrt

/**
 * Which counties a Drive went through, for its shared file names (e.g. "Lane-Linn"). Works on the
 * phone with no connection: the outlines are built in ([CountyShapes]: Oregon, Washington and Idaho,
 * plus the counties of California and Nevada near Oregon). Counties outside Oregon carry their state,
 * e.g. "Clark-WA". Places outside them all are left out.
 */
object Counties {
    /** A county counts once the Drive has gone at least this far in it, so clipping a corner doesn't. */
    const val MIN_M = 1000.0

    /** A position is looked up after moving at least this far; between lookups the county is assumed unchanged. */
    private const val STEP_M = 100.0

    private class Shape(val label: String, val rings: List<DoubleArray>) {
        val minLat = rings.minOf { r -> (r.indices step 2).minOf { r[it] } }
        val maxLat = rings.maxOf { r -> (r.indices step 2).maxOf { r[it] } }
        val minLon = rings.minOf { r -> (1 until r.size step 2).minOf { r[it] } }
        val maxLon = rings.maxOf { r -> (1 until r.size step 2).maxOf { r[it] } }

        fun contains(lat: Double, lon: Double): Boolean {
            if (lat < minLat || lat > maxLat || lon < minLon || lon > maxLon) return false
            return rings.any { inside(it, lat, lon) }
        }
    }

    private val shapes: List<Shape> by lazy {
        CountyShapes.all.map { c -> Shape(label(c.name, c.state), c.rings.map { decode(it) }) }
    }

    /** "Hood-River" in Oregon, "Walla-Walla-WA" elsewhere. */
    private fun label(name: String, state: String): String {
        val n = name.replace(Regex("[^A-Za-z0-9]+"), "-").trim('-')
        return if (state == "OR") n else "$n-$state"
    }

    /** The county at a place, or null outside the built-in counties. */
    fun at(lat: Double, lon: Double): String? = shapes.firstOrNull { it.contains(lat, lon) }?.label

    /**
     * Adds up how far a Drive went in each county. Feed it every GPS position in order; [counties]
     * then lists those it went at least [MIN_M] in, in the order it first entered them. A Drive
     * shorter than that everywhere still gets the county it went furthest in.
     */
    class Tracker {
        private val meters = linkedMapOf<String, Double>()
        private var lastLat = Double.NaN
        private var lastLon = Double.NaN
        private var lastShape: Shape? = null

        fun add(lat: Double, lon: Double) {
            if (lastLat.isNaN()) { lookUp(lat, lon, 0.0); return }
            val d = meters(lastLat, lastLon, lat, lon)
            if (d >= STEP_M) lookUp(lat, lon, d)
        }

        private fun lookUp(lat: Double, lon: Double, d: Double) {
            // Most steps stay in the same county: try it first.
            val shape = lastShape?.takeIf { it.contains(lat, lon) } ?: shapes.firstOrNull { it.contains(lat, lon) }
            // A jump (a gap in GPS) counts only up to one step's worth, so a long gap doesn't add a county.
            if (shape != null) meters[shape.label] = (meters[shape.label] ?: 0.0) + minOf(d, 2 * STEP_M)
            lastShape = shape; lastLat = lat; lastLon = lon
        }

        val counties: List<String>
            get() {
                val enough = meters.filterValues { it >= MIN_M }.keys.toList()
                if (enough.isNotEmpty()) return enough
                return meters.maxByOrNull { it.value }?.let { listOf(it.key) } ?: emptyList()
            }
    }

    private fun meters(lat1: Double, lon1: Double, lat2: Double, lon2: Double): Double {
        val k = 111_320.0
        val dy = (lat2 - lat1) * k
        val dx = (lon2 - lon1) * k * cos((lat1 + lat2) / 2 * kotlin.math.PI / 180)
        return sqrt(dx * dx + dy * dy)
    }

    /** Ray casting over a ring stored as lat, lon, lat, lon, … */
    private fun inside(r: DoubleArray, lat: Double, lon: Double): Boolean {
        var hit = false
        var j = r.size - 2
        var i = 0
        while (i < r.size) {
            val yi = r[i]; val xi = r[i + 1]; val yj = r[j]; val xj = r[j + 1]
            if ((yi > lat) != (yj > lat) && lon < (xj - xi) * (lat - yi) / (yj - yi) + xi) hit = !hit
            j = i; i += 2
        }
        return hit
    }

    /** An encoded polyline (precision 1e-4) as lat, lon, lat, lon, … */
    private fun decode(s: String): DoubleArray {
        val out = ArrayList<Double>()
        var i = 0; var lat = 0; var lon = 0
        fun next(): Int {
            var shift = 0; var result = 0
            while (true) {
                val b = s[i++].code - 63
                result = result or ((b and 0x1f) shl shift)
                shift += 5
                if (b < 0x20) break
            }
            return if (result and 1 != 0) (result shr 1).inv() else result shr 1
        }
        while (i < s.length) {
            lat += next(); lon += next()
            out += lat / 1e4; out += lon / 1e4
        }
        return out.toDoubleArray()
    }
}
