package gov.oregon.odem.signalprobe

import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.double
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** TAK Spacing (CONTEXT.md): how far apart dots are in the files for TAK maps, the KMZ and the TAK data package. */
class TakSpacingTest {
    private val home = mapOf(0 to "310260")
    private val reg = """"registrations":[{"domain":2,"transport":1,"accessTech":13,"registered":true}]"""

    /** A hair over 1 m of latitude, in degrees, by the app's own distance math, so 500 test meters reach 500 m. */
    private val m = 1.0001 / MapPoints.metersBetween(44.94, -123.03, 45.94, -123.03)

    private enum class S { CELL, NO_SERVICE, SATELLITE }

    /** Second [i], [north] meters up the road, a T-Mobile SIM at [rsrp], with no service, or on satellite. */
    private fun tick(i: Int, north: Double, rsrp: Int = -95, s: S = S.CELL): JsonObject {
        val sub = when (s) {
            S.NO_SERVICE -> """{"slot":0,"carrier":"T-Mobile","service":{"state":1,"operator":"","operatorNumeric":""}}"""
            S.CELL -> """{"slot":0,"carrier":"T-Mobile","signal":{"ageMs":900,"parts":[{"rat":"LTE","rsrp":$rsrp,"rsrq":-10}]},""" +
                """"service":{"state":0,"operator":"T-Mobile","operatorNumeric":"310260","roaming":false,$reg},"display":{"networkType":13,"override":0}}"""
            S.SATELLITE -> """{"slot":0,"carrier":"T-Mobile","signal":{"ageMs":900,"parts":[{"rat":"LTE","rsrp":-118,"rsrq":-12}]},""" +
                """"service":{"state":0,"operator":"T-Mobile SpaceX","operatorNumeric":"310830","roaming":true,"nonTerrestrial":true,$reg},""" +
                """"display":{"networkType":13,"override":0},"satellite":{"checks":{"androidFlag":true,"registrationFlag":true,"carrierSatelliteActive":true,"carrierSatelliteSignalLevel":${i % 5}}}}"""
        }
        val time = "2026-12-04T${10 + i / 3600}:${(i / 60 % 60).toString().padStart(2, '0')}:${(i % 60).toString().padStart(2, '0')}.000Z"
        return MapPoints.parse("""{"time":"$time","location":{"lat":${44.94 + north * m},"lon":-123.03,"accuracyM":4,"ageMs":300},"subs":[$sub]}""")!!
    }

    private fun layers(ticks: List<JsonObject>, spacing: MapPoints.Spacing) =
        MapPoints.collectTicks(ticks.asSequence(), "d", home, spacing).layers

    /** Meters up the road of each kept dot in the layer of [link]. */
    private fun dots(ticks: List<JsonObject>, link: LinkType = LinkType.CELL): List<Int> =
        layers(ticks, MapPoints.Spacing.TAK).single { it.link == link }.points.map { p ->
            val lat = p.feature["geometry"]!!.jsonObject["coordinates"]!!.jsonArray[1].jsonPrimitive.double
            kotlin.math.round((lat - 44.94) / m).toInt()
        }

    @Test fun goodCoverageGetsADotEvery500m() {
        // 5 km at 20 m a second, flipping between Strong, Fair and Weak every few seconds.
        val drive = (0 until 250).map { tick(it, it * 20.0, rsrp = listOf(-85, -98, -108)[(it / 3) % 3]) }
        assertEquals((0..4500 step 500).toList() + 4980, dots(drive))
        // The other files keep today's detail: a dot every 50 m and at every change of color.
        assertTrue(layers(drive, MapPoints.Spacing.DETAILED).single().points.size > 80)
    }

    @Test fun aDeadZoneGetsADotEvery250mAndItsEdgesExactly() {
        // In coverage to 1,000 m, no service from 1,000 m to 2,000 m, then coverage again.
        val drive = (0 until 300).map { val d = it * 10.0; tick(it, d, s = if (d >= 1000 && d < 2000) S.NO_SERVICE else S.CELL) }
        assertEquals(listOf(0, 500, 1000, 1250, 1500, 1750, 2000, 2500, 2990), dots(drive))
    }

    @Test fun emergencyOnlyCountsAsADeadZone() {
        // Emergency only (Android's service state 2, purple) from 500 m to 1,500 m.
        val drive = (0 until 200).map { val d = it * 10.0
            if (d >= 500 && d < 1500) MapPoints.parse(tick(it, d, s = S.NO_SERVICE).toString().replace("\"state\":1", "\"state\":2"))!!
            else tick(it, d) }
        assertTrue(layers(drive, MapPoints.Spacing.TAK).single().points.any { it.symbol.icon.hex == Band.PURPLE.hex })
        assertEquals(listOf(0, 500, 750, 1000, 1250, 1500), dots(drive).filter { it <= 1500 })
    }

    @Test fun aRedStretchShowsItsStartAndEnd() {
        // Fair, then 300 m of Degraded between two 500 m dots, then Fair.
        val drive = (0 until 75).map { val d = it * 20.0; tick(it, d, rsrp = if (d >= 600 && d < 900) -120 else -98) }
        assertEquals(listOf(0, 500, 600, 900, 1400, 1480), dots(drive))
    }

    @Test fun aYellowToOrangeFlipAloneAddsNoDot() {
        val drive = (0 until 50).map { val d = it * 20.0; tick(it, d, rsrp = if (d >= 600 && d < 700) -108 else -98) }
        assertEquals(listOf(0, 500, 980), dots(drive))
    }

    @Test fun theSatelliteLayerShowsWhereTheLinkStartsAndEnds() {
        // Towers to 1,000 m, satellite from 1,000 m to 2,300 m, towers again.
        val drive = (0 until 400).map { val d = it * 10.0; tick(it, d, s = if (d >= 1000 && d < 2300) S.SATELLITE else S.CELL) }
        assertEquals(listOf(1000, 1500, 2000, 2290), dots(drive, LinkType.SATELLITE))
        // In the Cell layer, the satellite stretch has no tower: a dead zone, 250 m apart.
        assertEquals(listOf(0, 500, 1000, 1250, 1500, 1750, 2000, 2250, 2300, 2800, 3300, 3800, 3990), dots(drive))
    }

    @Test fun theDriveEndsWithADot() {
        val drive = (0 until 40).map { tick(it, it * 20.0) }
        assertEquals(listOf(0, 500, 780), dots(drive))
    }
}
