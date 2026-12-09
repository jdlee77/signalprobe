package gov.oregon.odem.signalprobe

import org.json.JSONArray
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.security.SecureRandom
import java.util.concurrent.atomic.AtomicLongArray
import kotlin.concurrent.thread

/**
 * Runs one Speed Test against a LibreSpeed-compatible Test Server (docs/adr/0009, test-server/).
 * Knows nothing about Android: [open] makes each connection (on the phone, through the cellular
 * network only), so the same code runs in desktop tests against a real server.
 *
 * A Full test: 10 idle latency checks, then [SpeedRules.FULL_SECONDS] of download and of upload over
 * [SpeedRules.STREAMS] connections at once, with a latency check every 250 ms during each transfer.
 * A Video Uplink Spot Test adds [SpeedRules.STEADY_SECONDS] of upload on one connection, the way a
 * single video feed travels. Every byte moved is reported to [onBytes] for the Data Budget.
 */
class SpeedTester(
    private val server: String,
    private val key: String?,
    private val open: (URL) -> HttpURLConnection,
    private val onBytes: (Long) -> Unit = {},
    private val shouldStop: () -> Boolean = { false },
    private val fullSeconds: Int = SpeedRules.FULL_SECONDS,
    private val steadySeconds: Int = SpeedRules.STEADY_SECONDS,
) {
    /** One transfer's result: [perSecondMbps] covers whole seconds after ramp-up. */
    class Transfer(
        val bytes: Long, val ms: Long, val steadyMbps: Double?, val perSecondMbps: List<Double>,
        val loadedLatencyMs: List<Double>, val error: String?,
    ) {
        val heldMbps get() = SpeedRules.percentile(perSecondMbps, 0.1)
        fun json() = JSONObject()
            .put("bytes", bytes).put("ms", ms)
            .put("mbps", steadyMbps ?: JSONObject.NULL)
            .put("heldMbps", heldMbps ?: JSONObject.NULL)
            .put("perSecondMbps", JSONArray(perSecondMbps.map { round1(it) }))
            .put("latencyLoadedMs", JSONArray(loadedLatencyMs.map { round1(it) }))
            .put("error", error ?: JSONObject.NULL)
    }

    private fun url(name: String, extra: String = "") = URL(SpeedRules.endpoint(server, name, key, extra))

    /** One latency check: an empty request, timed. Null if it failed. */
    fun ping(): Double? = try {
        val t = System.nanoTime()
        val c = open(url("empty")).apply { connectTimeout = 5000; readTimeout = 5000; useCaches = false }
        val code = c.responseCode
        c.inputStream.use { it.readBytes() }
        c.disconnect()
        if (code in 200..299) (System.nanoTime() - t) / 1e6 else null
    } catch (_: Exception) { null }

    /** Pings every 250 ms on its own thread until the returned function is called. */
    private fun pingWhileBusy(): () -> List<Double> {
        val samples = java.util.Collections.synchronizedList(mutableListOf<Double>())
        val running = java.util.concurrent.atomic.AtomicBoolean(true)
        val t = thread(isDaemon = true, name = "speed-ping") {
            while (running.get() && !shouldStop()) {
                ping()?.let { samples += it }
                Thread.sleep(250)
            }
        }
        return { running.set(false); t.join(6000); samples.toList() }
    }

    /**
     * Runs [streams] connections for [seconds], each calling [work] until the deadline. [work] reports
     * bytes as they move through the count function. Bytes are kept per second, so ramp-up can be left out.
     */
    private fun transfer(seconds: Int, streams: Int, work: (deadlineNs: Long, count: (Long) -> Unit) -> Unit): Transfer {
        val perSecond = AtomicLongArray(seconds + 2)
        val t0 = System.nanoTime()
        val deadline = t0 + seconds * 1_000_000_000L
        val count: (Long) -> Unit = { n ->
            val s = ((System.nanoTime() - t0) / 1_000_000_000L).toInt().coerceIn(0, seconds + 1)
            perSecond.addAndGet(s, n)
            onBytes(n)
        }
        val errors = java.util.Collections.synchronizedList(mutableListOf<String>())
        val stopPings = pingWhileBusy()
        val workers = (0 until streams).map { i ->
            thread(isDaemon = true, name = "speed-$i") {
                try { work(deadline, count) } catch (e: Exception) { errors += e.javaClass.simpleName + (e.message?.let { ": $it" } ?: "") }
            }
        }
        workers.forEach { it.join(seconds * 1000L + 15_000) }
        val loaded = stopPings()
        val ms = ((minOf(System.nanoTime(), deadline) - t0) / 1_000_000).coerceAtLeast(1)
        val total = (0 until perSecond.length()).sumOf { perSecond[it] }
        // Second 0 is ramp-up (SpeedRules.RAMP_UP_MS); the speed counts whole seconds after it.
        val steadySeconds = (1 until seconds).map { perSecond[it] }
        val steadyBytes = steadySeconds.sum()
        val steady = if (seconds > 1) SpeedRules.mbps(steadyBytes, (seconds - 1) * 1000L) else SpeedRules.mbps(total, ms)
        return Transfer(total, ms, if (total > 0) steady else null, steadySeconds.map { it * 8 / 1e6 }, loaded,
            if (total == 0L) errors.firstOrNull() ?: "nothing moved" else null)
    }

    private val noise = ByteArray(64 * 1024).also { SecureRandom().nextBytes(it) }

    fun download(seconds: Int = fullSeconds, streams: Int = SpeedRules.STREAMS) = transfer(seconds, streams) { deadline, count ->
        val buf = ByteArray(64 * 1024)
        while (System.nanoTime() < deadline && !shouldStop()) {
            val c = open(url("garbage", "&ckSize=${SpeedRules.CHUNK_BYTES / (1024 * 1024)}"))
            c.connectTimeout = 5000; c.readTimeout = 5000; c.useCaches = false
            try {
                if (c.responseCode !in 200..299) throw java.io.IOException("HTTP ${c.responseCode}")
                c.inputStream.use { input ->
                    while (System.nanoTime() < deadline && !shouldStop()) {
                        val n = input.read(buf)
                        if (n < 0) break
                        count(n.toLong())
                    }
                }
            } finally { c.disconnect() }
        }
    }

    fun upload(seconds: Int = fullSeconds, streams: Int = SpeedRules.STREAMS) = transfer(seconds, streams) { deadline, count ->
        while (System.nanoTime() < deadline && !shouldStop()) {
            val c = open(url("empty"))
            c.connectTimeout = 5000; c.readTimeout = 10000; c.useCaches = false
            c.requestMethod = "POST"; c.doOutput = true
            c.setRequestProperty("Content-Type", "application/octet-stream")
            c.setFixedLengthStreamingMode(SpeedRules.CHUNK_BYTES)
            var cut = false
            try {
                c.outputStream.use { out ->
                    var sent = 0
                    while (sent < SpeedRules.CHUNK_BYTES) {
                        if (System.nanoTime() >= deadline || shouldStop()) { cut = true; break }
                        val n = minOf(noise.size, SpeedRules.CHUNK_BYTES - sent)
                        out.write(noise, 0, n)
                        sent += n
                        count(n.toLong())
                    }
                }
            } catch (e: java.io.IOException) {
                if (!cut) throw e // closing a half-sent body at the deadline is expected
            }
            try { if (!cut && c.responseCode !in 200..299) throw java.io.IOException("HTTP ${c.responseCode}") } finally { c.disconnect() }
        }
    }

    /**
     * Runs a whole Speed Test. [videoSpot] adds the steady upload. The result holds the raw numbers;
     * the caller adds where and on what network, and the verdicts.
     */
    fun run(videoSpot: Boolean): JSONObject {
        val r = JSONObject().put("method", "Full test").put("server", server)
            .put("streams", SpeedRules.STREAMS).put("seconds", fullSeconds).put("chunkBytes", SpeedRules.CHUNK_BYTES)
            .put("rampUpMs", SpeedRules.RAMP_UP_MS)
        val idle = mutableListOf<Double>()
        repeat(10) { if (!shouldStop()) ping()?.let { idle += it } }
        if (idle.isEmpty()) {
            return r.put("connected", false).put("failure", "could not reach the test server")
        }
        r.put("connected", true)
            .put("latencyIdleMs", round1(SpeedRules.median(idle)!!))
            .put("jitterIdleMs", SpeedRules.jitter(idle)?.let { round1(it) } ?: JSONObject.NULL)
        val down = download()
        val up = upload()
        r.put("download", down.json()).put("upload", up.json())
        r.put("downMbps", down.steadyMbps?.let { round1(it) } ?: JSONObject.NULL)
        r.put("upMbps", up.steadyMbps?.let { round1(it) } ?: JSONObject.NULL)
        val loaded = down.loadedLatencyMs + up.loadedLatencyMs
        r.put("latencyLoadedMs", SpeedRules.median(loaded)?.let { round1(it) } ?: JSONObject.NULL)
        r.put("jitterLoadedMs", SpeedRules.jitter(up.loadedLatencyMs)?.let { round1(it) } ?: JSONObject.NULL)
        // The upload a video feed could count on, and the latency it would see while sending.
        var heldUp = up.heldMbps
        var videoLatency = SpeedRules.median(up.loadedLatencyMs)
        if (videoSpot && !shouldStop()) {
            val steady = upload(steadySeconds, 1)
            r.put("steadyUpload", steady.json())
            heldUp = steady.heldMbps
            videoLatency = SpeedRules.median(steady.loadedLatencyMs)
            r.put("jitterSteadyMs", SpeedRules.jitter(steady.loadedLatencyMs)?.let { round1(it) } ?: JSONObject.NULL)
        }
        r.put("heldUpMbps", heldUp?.let { round1(it) } ?: JSONObject.NULL)
        r.put("videoLatencyMs", videoLatency?.let { round1(it) } ?: JSONObject.NULL)
        if (down.error != null && up.error != null) r.put("failure", "transfers failed: ${down.error}")
        else if (down.error != null || up.error != null) r.put("cutOff", true)
        return r
    }

    companion object {
        fun round1(x: Double) = Math.round(x * 10) / 10.0

        /** Adds the Speed Profile verdicts to a result from [run], given the network type label. */
        fun judge(r: JSONObject, network: String): JSONObject {
            fun d(k: String) = r.optDouble(k).takeIf { !it.isNaN() }
            val connected = r.optBoolean("connected", false)
            val std = if (connected) SpeedProfiles.standard(d("downMbps"), d("upMbps"), network) else SpeedProfiles.Verdict.FAIL
            val vid = if (connected) SpeedProfiles.videoUplink(d("heldUpMbps"), d("videoLatencyMs")) else SpeedProfiles.Verdict.FAIL
            return r.put("verdicts", JSONObject().put("standard", std.label).put("videoUplink", vid.label))
        }
    }
}
