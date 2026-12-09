package gov.oregon.odem.signalprobe

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.net.HttpURLConnection
import java.util.concurrent.atomic.AtomicLong

/**
 * Runs real Speed Tests against a LibreSpeed-compatible server. Skipped unless SPEED_TEST_SERVER is set,
 * for example to a local copy of test-server/worker.js (`npx wrangler dev`) or LibreSpeed's PHP backend:
 *   SPEED_TEST_SERVER=http://127.0.0.1:8787 ./gradlew :app:testDebugUnitTest --tests '*SpeedTesterTest*'
 * (The app itself accepts only https; the tester takes whatever it is given.)
 */
class SpeedTesterTest {
    private val server = System.getenv("SPEED_TEST_SERVER")?.removeSuffix("/")
    private val key = System.getenv("SPEED_TEST_KEY")

    private fun tester(used: AtomicLong, seconds: Int = 3, steady: Int = 4) = SpeedTester(
        server!!, key, open = { it.openConnection(java.net.Proxy.NO_PROXY) as HttpURLConnection },
        onBytes = { used.addAndGet(it) }, fullSeconds = seconds, steadySeconds = steady,
    )

    @Test fun fullTestMovesDataBothWaysAndCountsEveryByte() {
        assumeTrue("set SPEED_TEST_SERVER to run", server != null)
        val used = AtomicLong()
        val r = SpeedTester.judge(tester(used).run(videoSpot = false), "LTE")
        println("Full test: " + SpeedRules.summary(r) + " · counted ${used.get() / 1_000_000} MB")
        assertTrue(r.getBoolean("connected"))
        assertTrue(r.getDouble("downMbps") > 0 && r.getDouble("upMbps") > 0)
        assertTrue(r.getDouble("latencyIdleMs") >= 0)
        assertTrue(r.getJSONObject("download").getJSONArray("latencyLoadedMs").length() > 0)
        val moved = r.getJSONObject("download").getLong("bytes") + r.getJSONObject("upload").getLong("bytes")
        assertEquals(moved, used.get())
        assertEquals(2, r.getJSONObject("download").getJSONArray("perSecondMbps").length()) // 3 s minus the ramp-up second
        assertTrue(r.has("verdicts"))
        assertTrue(!r.has("failure"))
    }

    @Test fun videoSpotTestAddsASteadyUploadOnOneConnection() {
        assumeTrue("set SPEED_TEST_SERVER to run", server != null)
        val r = tester(AtomicLong(), seconds = 2, steady = 4).run(videoSpot = true)
        println("Video spot: held ${r.optDouble("heldUpMbps")} Mbps up, latency ${r.optDouble("videoLatencyMs")} ms")
        val steady = r.getJSONObject("steadyUpload")
        assertEquals(3, steady.getJSONArray("perSecondMbps").length())
        assertTrue(r.getDouble("heldUpMbps") > 0)
    }

    @Test fun anUnreachableServerIsAResultNotAnError() {
        val r = SpeedTester("http://127.0.0.1:9", null, open = { it.openConnection(java.net.Proxy.NO_PROXY) as HttpURLConnection })
            .run(videoSpot = false)
        assertEquals(false, r.getBoolean("connected"))
        assertEquals("could not reach the test server", r.getString("failure"))
    }

    @Test fun stoppingEndsATestEarly() {
        assumeTrue("set SPEED_TEST_SERVER to run", server != null)
        var stop = false
        val t = SpeedTester(server!!, key, open = { it.openConnection(java.net.Proxy.NO_PROXY) as HttpURLConnection },
            shouldStop = { stop }, fullSeconds = 30)
        val started = System.nanoTime()
        Thread { Thread.sleep(1500); stop = true }.start()
        t.run(videoSpot = true)
        assertTrue("took ${(System.nanoTime() - started) / 1e9} s", System.nanoTime() - started < 20_000_000_000L)
    }
}
