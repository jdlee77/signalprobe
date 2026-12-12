package gov.oregon.odem.signalprobe

import org.json.JSONObject
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File
import java.time.Instant

/**
 * Not a check: replays a recorded drive through the Live Feed and reports what it would have sent.
 * A second counts as "can't send" when the drive's own internet check failed around then.
 *   RUN_DIR=/path/to/run ./gradlew testDebugUnitTest --tests '*LiveReplay*' -i
 */
class LiveReplay {
    @Test fun replay() {
        val run = System.getenv("RUN_DIR") ?: ""
        assumeTrue(run.isNotEmpty())
        val dir = File(run)
        var clock = 0L
        var online = true
        val sent = mutableListOf<String>()
        val feed = LiveFeed((System.getenv("LIVE_M") ?: "250").toDouble(), "Drive Test", { if (online) { sent += it; true } else false }, { clock })
        val drive = RunMeta.displayName(dir)
        val home = GeoJsonExport.homePlmns(dir)
        File(dir, "ticks.jsonl").forEachLine { line ->
            val tick = JSONObject(line)
            clock = Instant.parse(tick.getString("time")).toEpochMilli()
            tick.optJSONObject("dataCheck")?.let { online = it.optBoolean("ok") }
            val loc = tick.optJSONObject("location") ?: return@forEachLine
            val pts = GeoJsonExport.tickPoints(tick, drive, home).map { it.third.feature.getJSONObject("properties") }
            if (pts.isNotEmpty()) feed.offer(pts, loc.getDouble("lat"), loc.getDouble("lon"), loc.optDouble("accuracyM"))
        }
        fun attr(x: String, n: String) = Regex("$n=\"([^\"]*)\"").find(x)?.groupValues?.get(1)
        println("REPLAY sent=${sent.size} bytes=${sent.sumOf { it.length }}")
        println("REPLAY pointsOnMap=${sent.map { attr(it, "uid") }.toSet().size} problems=${sent.mapNotNull { attr(it, "problem") }.groupingBy { it }.eachCount()}")
        println("REPLAY byLayer=" + sent.groupingBy { attr(it, "layer") ?: "catch-up" }.eachCount())
        println("REPLAY catchUps=" + sent.filter { attr(it, "catchUp") == "true" }.map { attr(it, "callsign") })
        println("REPLAY labels=" + sent.groupingBy { attr(it, "callsign") }.eachCount())
        // The Coverage Line: how many stretches, how often they were resent, and the biggest message.
        val lines = sent.filter { attr(it, "coverageLine") == "true" }
        println("REPLAY lineMessages=${lines.size} stretches=${lines.map { attr(it, "uid") }.toSet().size} " +
            "maxLineBytes=${lines.maxOfOrNull { it.length } ?: 0} colors=${lines.groupBy { attr(it, "uid") }.values.map { Regex("strokeColor value=\"(-?\\d+)\"").find(it.last())!!.groupValues[1] }.groupingBy { it }.eachCount()}")
    }
}
