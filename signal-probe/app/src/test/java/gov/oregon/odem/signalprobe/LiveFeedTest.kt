package gov.oregon.odem.signalprobe

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class LiveFeedTest {
    private var clock = 1_000_000L
    private val sent = mutableListOf<String>()
    private var online = true
    private var lat = 44.5
    private val feed = LiveFeed(250.0, "Drive Test", { xml -> if (online) { sent += xml; true } else false }, { clock }, "d1",
        keepMs = 60 * 60_000L)
    /** The moving Live Marker updates only, without the Coverage Line and Problem Points. */
    private val markers get() = sent.filter { attr(it, "coverageLine") == null && attr(it, "problem") == null && attr(it, "catchUp") == null }
    private val lines get() = sent.filter { attr(it, "coverageLine") == "true" }

    private fun cell(status: String, dbm: Int?, strength: String = "Fair", color: String = "#E20074") = JSONObject()
        .put("layer", "SIM 1 T-Mobile · Cell").put("serviceStatus", status).put("strength", strength)
        .put("signalDbm", dbm ?: JSONObject.NULL).put("linkType", "Terrestrial").put("marker-color", color)
        .put("description", "Home around town\nSIM 1 T-Mobile · Cell").put("colorBand", if (dbm == null) "No service" else "Fair (-90 to -105 dBm)")
        .put("time", CotPoint.iso(clock))
    private val sat = JSONObject().put("layer", "SIM 1 T-Mobile · Satellite").put("serviceStatus", "In Service")
        .put("strength", "Satellite level 2 of 4").put("linkType", "Satellite").put("marker-color", MapStyle.SATELLITE_HEX)

    /** Runs [n] seconds, each offering [points], moving north [mps] meters each second (0: parked). */
    private fun seconds(n: Int, vararg points: JSONObject, mps: Double = 0.0) = repeat(n) {
        feed.offer(points.toList(), lat, -123.0, 4.0); clock += 1000; lat += mps / 111_194.93
    }

    private fun attr(xml: String, name: String) = Regex("$name=\"([^\"]*)\"").find(xml)?.groupValues?.get(1)

    @Test fun onePerSpacingWithTheMedianStrength() {
        seconds(1, cell("In Service", -95), mps = 26.0)          // first second: a new layer sends at once
        assertEquals(1, markers.size)
        for (d in listOf(-80, -120, -100, -101, -99)) seconds(1, cell("In Service", d), mps = 26.0)
        seconds(4, cell("In Service", -100), mps = 26.0)
        assertEquals(1, markers.size)                            // nothing more until 250 m are driven
        seconds(1, cell("In Service", -100), mps = 26.0)         // 260 m
        assertEquals(2, markers.size)
        assertEquals("-100", attr(markers[1], "signalDbm"))      // median, not the -120 spike
        assertEquals("SIM 1 T-Mobile", attr(markers[1], "callsign"))   // short: the color shows the coverage
        assertTrue(sent.all { it.contains("<dest mission=\"Drive Test\"/>") })
    }

    @Test fun aParkedVehicleDrawsNoLineAndKeepsItsMarkerAlive() {
        seconds(20 * 60, cell("In Service", -100))
        assertEquals(0, lines.size)                                    // nothing to draw at a stop
        assertEquals(4, markers.size)                                  // the first, then every 5 minutes
        val last = markers.last()
        assertEquals(CotPoint.iso(1_000_000L + 15 * 60_000L + LiveFeed.MARKER_LIFE_MS), attr(last, "stale"))
        // Service lost while parked: the marker and a Problem Point, but still no line.
        seconds(1, cell("No Service", null, "No service", MapStyle.NO_SERVICE_HEX))
        assertEquals(0, lines.size)
        assertEquals(1, sent.count { attr(it, "problem") == "No service" })
        assertEquals(listOf("Off", "100 m", "250 m", "500 m", "1 km"), LiveFeed.SPACINGS_M.map { LiveFeed.spacingLabel(it) })
    }

    @Test fun losingServiceSendsAtOnceAndWins() {
        seconds(10, cell("In Service", -100), mps = 10.0)
        val before = sent.size
        seconds(1, cell("No Service", null, "No service", MapStyle.NO_SERVICE_HEX))
        assertEquals(before + 3, sent.size)                      // the line up to here, the marker update and a Problem Point
        assertEquals("true", attr(sent[before], "coverageLine"))
        assertEquals(listOf("No Service", "No Service"), sent.takeLast(2).map { attr(it, "serviceStatus") })
        // Flickering back and forth within 5 s doesn't flood the server.
        seconds(1, cell("In Service", -100)); seconds(1, cell("No Service", null, "No service", MapStyle.NO_SERVICE_HEX))
        assertEquals(before + 3, sent.size)
    }

    @Test fun satelliteGetsItsOwnUpdatesAndALastOneWhenItEnds() {
        seconds(5, cell("In Service", -100))
        seconds(1, cell("No Service", null, "No service", MapStyle.NO_SERVICE_HEX), sat)
        assertTrue(markers.any { attr(it, "linkType") == "Satellite" })
        val satCount = markers.count { attr(it, "linkType") == "Satellite" }
        seconds(10, cell("No Service", null, "No service", MapStyle.NO_SERVICE_HEX), sat)
        seconds(1, cell("In Service", -100))                     // satellite ended
        assertEquals(satCount + 1, markers.count { attr(it, "linkType") == "Satellite" })
    }

    @Test fun aDeadZoneBecomesOneCatchUpUpdate() {
        seconds(31, cell("In Service", -100))
        val before = sent.size
        online = false
        seconds(5, cell("No Service", null, "No service", MapStyle.NO_SERVICE_HEX))   // can't send
        seconds(600, cell("No Service", null, "No service", MapStyle.NO_SERVICE_HEX))
        assertTrue(feed.status(clock).startsWith("Live: waiting for signal"))
        online = true
        seconds(40, cell("In Service", -100))
        val after = sent.drop(before)
        val catchUps = after.filter { attr(it, "catchUp") == "true" }
        assertEquals(1, catchUps.size)
        assertTrue(catchUps[0].contains("No updates for 10 min"))
        assertTrue(catchUps[0].contains("No Service 10 min"))
        assertTrue(after.size <= 4)                              // no replay of the missed intervals
        assertTrue(feed.status(clock).startsWith("Live: sent"))
    }

    @Test fun eachRadioIsOneMarkerThatMovesAndFades() {
        seconds(95, cell("In Service", -100), mps = 26.0)
        assertTrue(markers.size >= 3)
        assertEquals(setOf("signalprobe-d1-sim-1-t-mobile-cell"), markers.map { attr(it, "uid") }.toSet())
        assertEquals(CotPoint.iso(1_000_000L + LiveFeed.MARKER_LIFE_MS), attr(markers[0], "stale"))
        assertTrue(sent.none { attr(it, "problem") != null })        // all good: nothing left behind
    }

    @Test fun problemsLeaveOnePointEachThatStays() {
        seconds(10, cell("In Service", -100))
        seconds(70, cell("No Service", null, "No service", MapStyle.NO_SERVICE_HEX))   // several intervals without service
        val problems = sent.filter { attr(it, "problem") != null }
        assertEquals(1, problems.size)                                // one point, not one per interval
        assertEquals("No service", attr(problems[0], "problem"))
        assertTrue(attr(problems[0], "callsign")!!.startsWith("SIM 1 T-Mobile · No service "))
        assertEquals(CotPoint.iso(1_010_000L + LiveFeed.PROBLEM_LIFE_MS), attr(problems[0], "stale"))
        assertTrue(attr(problems[0], "uid")!!.startsWith("signalprobe-d1-sim-1-t-mobile-cell-p"))

        seconds(40, cell("In Service", -100))                         // back in service
        seconds(1, cell("Emergency Only", null, "Emergency only", MapStyle.EMERGENCY_HEX))
        seconds(1, cell("No Service", null, "No service", MapStyle.NO_SERVICE_HEX))
        seconds(6, cell("No Service", null, "No service", MapStyle.NO_SERVICE_HEX))
        assertEquals(listOf("No service", "Emergency only", "No service"), sent.mapNotNull { attr(it, "problem") })
    }

    @Test fun satelliteLeavesOnePointAndItsMarkerFadesWhenItEnds() {
        seconds(5, cell("In Service", -100))
        seconds(40, cell("No Service", null, "No service", MapStyle.NO_SERVICE_HEX), sat)
        assertEquals(1, sent.count { attr(it, "problem") == "On satellite" })
        seconds(1, cell("In Service", -100))                          // satellite ended
        val last = markers.last { attr(it, "linkType") == "Satellite" }
        assertEquals(CotPoint.iso(clock - 2000 + LiveFeed.ENDED_MARKER_LIFE_MS), attr(last, "stale"))   // its last second
    }

    @Test fun eachUpdateRedrawsTheCoverageLineLongerForTheChosenTime() {
        seconds(65, cell("In Service", -100), mps = 26.0)
        assertTrue(lines.size >= 6)
        // One stretch of one color: the same line sent again, longer each time, not a new line each update.
        assertEquals(setOf("signalprobe-d1-sim-1-t-mobile-cell-l1"), lines.map { attr(it, "uid") }.toSet())
        val counts = lines.map { Regex("<link point=").findAll(it).count() }
        assertEquals(counts.sorted(), counts)
        assertTrue(counts.last() > 60)                                   // a corner every 20 m over ~1.7 km
        val last = lines.last()
        assertEquals("u-d-f", attr(last, "type"))
        assertTrue(last.contains("<strokeColor value=\"${(0xFF000000.toInt() or 0xE20074)}\"/>") && last.contains("<strokeWeight value=\"6.0\"/>"))
        assertTrue(last.contains("<labels_on value=\"false\"/>"))   // no text along the line
        assertTrue(last.take(300), Regex("callsign=\"Fair \\(-90 to -105 dBm\\) · 1\\.[0-9] km\"").containsMatchIn(last))
        assertTrue(last.contains("Captured ") && last.contains(" UTC</remarks>"))
        assertEquals(CotPoint.iso(java.time.Instant.parse(attr(last, "time")).toEpochMilli() + 60 * 60_000L), attr(last, "stale"))
        // The line goes first, so the Live Marker is drawn on top of it.
        assertTrue(sent.indexOf(last) < sent.indexOf(markers.last()))
        assertTrue(markers.none { it.contains("labels_on") })
        assertTrue(LiveFeed.KEEP_CHOICES_MIN.contains(LiveFeed.DEFAULT_KEEP_MIN))
        assertEquals(listOf("15 min", "1 h", "12 h", "24 h", "7 days"), LiveFeed.KEEP_CHOICES_MIN.map { LiveFeed.keepLabel(it) })
    }

    @Test fun losingServiceStartsABlackStretch() {
        seconds(30, cell("In Service", -100), mps = 26.0)
        seconds(30, cell("No Service", null, "No service", MapStyle.NO_SERVICE_HEX), mps = 26.0)
        val uids = lines.map { attr(it, "uid") }.distinct()
        assertEquals(listOf("signalprobe-d1-sim-1-t-mobile-cell-l1", "signalprobe-d1-sim-1-t-mobile-cell-l2"), uids)
        val black = lines.last { attr(it, "uid") == uids[1] }
        assertTrue(black.contains("<strokeColor value=\"${0xFF000000.toInt()}\"/>"))
        assertTrue(attr(black, "callsign")!!.startsWith("No service · "))
        // The black stretch starts where the magenta one ended: no break between them.
        val firstEnd = Regex("<link point=\"([^\"]+)\"/>").findAll(lines.last { attr(it, "uid") == uids[0] }).last().groupValues[1]
        val blackStart = Regex("<link point=\"([^\"]+)\"/>").find(black)!!.groupValues[1]
        assertEquals(firstEnd, blackStart)
    }

    @Test fun aLineDrawnWhileThePhoneCouldNotSendArrivesWhenSignalReturns() {
        seconds(30, cell("In Service", -100), mps = 26.0)
        online = false
        seconds(40, cell("No Service", null, "No service", MapStyle.NO_SERVICE_HEX), mps = 26.0)
        online = true
        seconds(40, cell("In Service", -100), mps = 26.0)
        val black = lines.filter { it.contains("<strokeColor value=\"${0xFF000000.toInt()}\"/>") }
        assertTrue(black.isNotEmpty())
        assertTrue(attr(black.last(), "callsign")!!.startsWith("No service · 1."))   // the whole ~1 km dead zone
        assertEquals(1, sent.count { attr(it, "catchUp") == "true" })
    }

    @Test fun problemPointsStayAtLeastAsLongAsTheTrail() {
        var t = 1_000_000L
        val out = mutableListOf<String>()
        val week = LiveFeed(250.0, "Drive Test", { out += it; true }, { t }, "d2", keepMs = 7 * 24 * 60 * 60_000L)
        week.offer(listOf(cell("No Service", null, "No service", MapStyle.NO_SERVICE_HEX)), 44.5, -123.0, 4.0)
        val p = out.single { attr(it, "problem") != null }
        assertEquals(CotPoint.iso(1_000_000L + 7 * 24 * 60 * 60_000L), attr(p, "stale"))
    }

    @Test fun theTestPointFadesAfterTenSeconds() {
        val p = LiveFeed.testPoint("Drive Test", 44.5, -123.0, timeMs = 1_000_000L)
        assertEquals(CotPoint.iso(1_010_000L), attr(p.xml(), "stale"))
    }
}
