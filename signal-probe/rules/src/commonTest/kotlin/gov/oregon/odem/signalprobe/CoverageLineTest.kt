package gov.oregon.odem.signalprobe

import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.double
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** The Coverage Line (CONTEXT.md): how a Drive is drawn in the files for TAK maps, the KMZ and the TAK data package. */
class CoverageLineTest {
    private val home = mapOf(0 to "310260")
    private val reg = """"registrations":[{"domain":2,"transport":1,"accessTech":13,"registered":true}]"""

    /** A hair over 1 m of latitude, in degrees, by the app's own distance math, so 500 test meters reach 500 m. */
    private val m = 1.0001 / MapPoints.metersBetween(44.94, -123.03, 45.94, -123.03)

    private enum class S { CELL, NO_SERVICE, SATELLITE }

    /** Second [i], [north] meters up the road, a T-Mobile SIM at [rsrp], with no service, or on satellite. */
    private fun tick(i: Int, north: Double, rsrp: Int = -95, s: S = S.CELL, gps: Boolean = true): JsonObject {
        val sub = when (s) {
            S.NO_SERVICE -> """{"slot":0,"carrier":"T-Mobile","service":{"state":1,"operator":"","operatorNumeric":""}}"""
            S.CELL -> """{"slot":0,"carrier":"T-Mobile","signal":{"ageMs":900,"parts":[{"rat":"LTE","rsrp":$rsrp,"rsrq":-10}]},""" +
                """"service":{"state":0,"operator":"T-Mobile","operatorNumeric":"310260","roaming":false,$reg},"display":{"networkType":13,"override":0}}"""
            S.SATELLITE -> """{"slot":0,"carrier":"T-Mobile","signal":{"ageMs":900,"parts":[{"rat":"LTE","rsrp":-118,"rsrq":-12}]},""" +
                """"service":{"state":0,"operator":"T-Mobile SpaceX","operatorNumeric":"310830","roaming":true,"nonTerrestrial":true,$reg},""" +
                """"display":{"networkType":13,"override":0},"satellite":{"checks":{"androidFlag":true,"registrationFlag":true,"carrierSatelliteActive":true,"carrierSatelliteSignalLevel":${i % 5}}}}"""
        }
        val time = "2026-12-04T${10 + i / 3600}:${(i / 60 % 60).toString().padStart(2, '0')}:${(i % 60).toString().padStart(2, '0')}.000Z"
        val loc = if (gps) """"location":{"lat":${44.94 + north * m},"lon":-123.03,"accuracyM":4,"ageMs":300},""" else ""
        return MapPoints.parse("""{"time":"$time",$loc"subs":[$sub]}""")!!
    }

    private fun layers(ticks: List<JsonObject>, spacing: MapPoints.Spacing) =
        MapPoints.collectTicks(ticks.asSequence(), "d", home, spacing).layers

    /** Meters up the road of each kept dot in the layer of [link]. */
    private fun dots(ticks: List<JsonObject>, link: LinkType = LinkType.CELL): List<Int> =
        layers(ticks, MapPoints.Spacing.TAK).single { it.link == link }.points.map { p ->
            val lat = p.feature["geometry"]!!.jsonObject["coordinates"]!!.jsonArray[1].jsonPrimitive.double
            kotlin.math.round((lat - 44.94) / m).toInt()
        }

    private fun layer(ticks: List<JsonObject>, link: LinkType = LinkType.CELL) = layers(ticks, MapPoints.Spacing.TAK).single { it.link == link }

    /** Each stretch's color and its length to the nearest 10 m. */
    private fun stretches(ticks: List<JsonObject>, link: LinkType = LinkType.CELL) =
        layer(ticks, link).lines.map { it.hex to (kotlin.math.round(it.lengthM / 10) * 10).toInt() }

    private val fair = Band.YELLOW.hex
    private val black = Band.BLACK.hex

    @Test fun briefFlipsDontStripeTheLine() {
        // 2 km of Fair at 20 m a second, with a 40 m flip to Weak every 300 m.
        val drive = (0 until 100).map { tick(it, it * 20.0, rsrp = if (it % 15 in 13..14) -108 else -98) }
        assertEquals(listOf(fair to 1980), stretches(drive))
        assertEquals(emptyList(), dots(drive))   // TAK files carry the line alone, no dots
        // The GeoJSON keeps today's detail and has no line.
        val detailed = layers(drive, MapPoints.Spacing.DETAILED).single()
        assertTrue(detailed.points.size > 30 && detailed.lines.isEmpty())
    }

    @Test fun aDeadZoneIsABlackStretch() {
        val drive = (0 until 300).map { val d = it * 10.0; tick(it, d, s = if (d >= 1000 && d < 2000) S.NO_SERVICE else S.CELL) }
        assertEquals(listOf(fair to 990, black to 1000, fair to 1000), stretches(drive))   // a new color starts at the last reading of the old one
        assertEquals(emptyList(), dots(drive))   // TAK files carry the line alone, no dots
        // The stretches join: each starts where the one before ended.
        val lines = layer(drive).lines
        assertEquals(lines[0].lonLat.last(), lines[1].lonLat.first())
    }

    @Test fun emergencyOnlyIsAPurpleStretch() {
        val drive = (0 until 200).map { val d = it * 10.0
            if (d >= 500 && d < 1500) MapPoints.parse(tick(it, d, s = S.NO_SERVICE).toString().replace("\"state\":1", "\"state\":2"))!!
            else tick(it, d) }
        assertEquals(listOf(fair, Band.PURPLE.hex, fair), stretches(drive).map { it.first })
        assertEquals(emptyList(), dots(drive))   // TAK files carry the line alone, no dots
    }

    @Test fun aShortRedStretchIsNeverMergedAway() {
        // 100 m of Degraded in Fair: under the merge length, but red always shows, with a dot at each end.
        val drive = (0 until 75).map { val d = it * 20.0; tick(it, d, rsrp = if (d >= 600 && d < 700) -120 else -98) }
        assertEquals(listOf(fair to 580, Band.RED.hex to 100, fair to 800), stretches(drive))
        assertEquals(emptyList(), dots(drive))   // TAK files carry the line alone, no dots
    }

    @Test fun theSatelliteLayerIsALightBlueLine() {
        // Towers to 1,000 m, satellite from 1,000 m to 2,300 m, towers again.
        val drive = (0 until 400).map { val d = it * 10.0; tick(it, d, s = if (d >= 1000 && d < 2300) S.SATELLITE else S.CELL) }
        assertEquals(listOf(MapStyle.SATELLITE_LINE_HEX to 1290), stretches(drive, LinkType.SATELLITE))
        assertEquals(emptyList(), dots(drive, LinkType.SATELLITE))   // TAK files carry the line alone, no dots
        // In the Cell layer the satellite stretch has no tower: black.
        assertEquals(listOf(fair, black, fair), stretches(drive).map { it.first })
        assertEquals(emptyList(), dots(drive))   // TAK files carry the line alone, no dots
    }

    @Test fun aGpsGapBreaksTheLineInsteadOfJoiningIt() {
        // 40 seconds with no GPS fix in the middle.
        val drive = (0 until 100).map { tick(it, it * 20.0, gps = it !in 30 until 70) }
        val lines = layer(drive).lines
        assertEquals(2, lines.size)
        assertTrue(lines[0].lonLat.last() != lines[1].lonLat.first())
    }

    @Test fun theKmzDrawsEachStretchAsAColoredLine() {
        val drive = (0 until 300).map { val d = it * 10.0; tick(it, d, s = if (d >= 1000 && d < 2000) S.NO_SERVICE else S.CELL) }
        val kml = DriveExports.kml(layer(drive))
        assertTrue("<Point>" !in kml && "icons/" !in kml, "no dots, no dot icons")
        assertTrue("Coverage line (3)" in kml)
        assertEquals(3, Regex("<LineString>").findAll(kml).count())
        assertTrue("<LineStyle><color>ff00d6ff</color><width>5</width>" in kml, "yellow is ff00d6ff in KML's aabbggrr")
        assertTrue("<LineStyle><color>ff000000</color>" in kml, "No Service is a black line")
        // Each line carries its own color: ATAK on a phone drew shared (styleUrl) line colors as white.
        assertEquals(3, Regex("<Style><LineStyle>").findAll(kml).count())
        assertTrue("#line-" !in kml && "id=\"line-" !in kml)
        assertTrue("<name>No service · 1.0 km</name>" in kml, "a tapped line is named, not Unnamed")
        // When it was captured: Pacific time for the driver, UTC for TAK, and the date as its own field.
        assertTrue(Regex("Captured [A-Z][a-z]{2} \\d+, \\d{4}, \\d+:\\d{2} [AP]M–\\d+:\\d{2} [AP]M P[SD]T").containsMatchIn(kml), kml.take(600))
        assertTrue(Regex("\\d{4}-\\d{2}-\\d{2} \\d{2}:\\d{2}:\\d{2}–\\d{2}:\\d{2}:\\d{2} UTC").containsMatchIn(kml))
        assertTrue(Regex("<Data name=\"dateCaptured\"><value>\\d{4}-\\d{2}-\\d{2}</value>").containsMatchIn(kml))
    }
}
