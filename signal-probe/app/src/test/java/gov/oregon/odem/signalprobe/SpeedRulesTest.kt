package gov.oregon.odem.signalprobe

import gov.oregon.odem.signalprobe.SpeedRules.Verdict
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Calendar

class SpeedRulesTest {

    @Test fun standardUsesTheFccMinimumForTheNetworkType() {
        assertEquals(Verdict.PASS, SpeedRules.standard(5.0, 1.0, "LTE"))
        assertEquals(Verdict.FAIL, SpeedRules.standard(4.9, 1.0, "LTE"))
        assertEquals(Verdict.FAIL, SpeedRules.standard(50.0, 0.9, "LTE"))
        assertEquals(Verdict.FAIL, SpeedRules.standard(6.0, 2.0, "5G NSA")) // 5G needs 7 down
        assertEquals(Verdict.PASS, SpeedRules.standard(7.0, 1.0, "5G SA"))
        assertEquals(Verdict.FAIL, SpeedRules.standard(null, 3.0, "LTE"))
    }

    @Test fun videoUplinkIsPassMarginalOrFail() {
        assertEquals(Verdict.PASS, SpeedRules.videoUplink(9.0, 100.0))
        assertEquals(Verdict.MARGINAL, SpeedRules.videoUplink(9.0, 180.0)) // fast enough, but too much delay for 1080p
        assertEquals(Verdict.MARGINAL, SpeedRules.videoUplink(4.0, 50.0))
        assertEquals(Verdict.FAIL, SpeedRules.videoUplink(3.9, 50.0))
        assertEquals(Verdict.FAIL, SpeedRules.videoUplink(null, null))
    }

    @Test fun heldSpeedIsWhatNineSecondsInTenReached() {
        val perSecond = listOf(20.0, 20.0, 20.0, 20.0, 20.0, 20.0, 20.0, 20.0, 20.0, 2.0)
        assertEquals(2.0, SpeedRules.percentile(perSecond, 0.1)!!, 0.0)
        assertEquals(20.0, SpeedRules.percentile(perSecond.dropLast(1), 0.1)!!, 0.0)
    }

    @Test fun automaticTestsRunOncePerTestAreaAtLeastTwoMinutesApart() {
        val t = 10_000_000L
        assertNull(SpeedRules.automaticBlocker("a", emptySet(), t, null, false, 1, false))
        assertEquals("already tested here", SpeedRules.automaticBlocker("a", setOf("a"), t, null, false, 1, false))
        assertEquals("less than 2 min since the last test", SpeedRules.automaticBlocker("b", setOf("a"), t, t - 60_000, false, 1, false))
        assertNull(SpeedRules.automaticBlocker("b", setOf("a"), t, t - 120_000, false, 1, false))
        assertEquals("on satellite", SpeedRules.automaticBlocker("b", emptySet(), t, null, true, 1, false))
        assertEquals("Data Budget spent", SpeedRules.automaticBlocker("b", emptySet(), t, null, false, 0, false))
        assertEquals("waiting for a GPS fix", SpeedRules.automaticBlocker(null, emptySet(), t, null, false, 1, false))
    }

    @Test fun fccHoursAreSixAmToTenPm() {
        fun at(h: Int) = Calendar.getInstance().apply { set(Calendar.HOUR_OF_DAY, h) }
        assertFalse(SpeedRules.inFccHours(at(5)))
        assertTrue(SpeedRules.inFccHours(at(6)))
        assertTrue(SpeedRules.inFccHours(at(21)))
        assertFalse(SpeedRules.inFccHours(at(22)))
    }

    @Test fun budgetWarnsOnceAtEightyPercent() {
        val b = SpeedRules.Budget.ofMb(100)
        b.add(79_000_000); assertFalse(b.crossedWarning())
        b.add(2_000_000); assertTrue(b.crossedWarning()); assertFalse(b.crossedWarning())
        b.add(30_000_000); assertTrue(b.left < 0)
        val raised = b.raise(1_000_000_000)
        assertEquals(111_000_000, raised.usedBytes)
        assertTrue(raised.left > 0)
        assertEquals("Data used by speed tests: 111 MB of 1.1 GB", raised.line())
    }

    @Test fun serverAddressMustBeHttps() {
        assertEquals("https://t.example.workers.dev", SpeedRules.serverAddress(" https://t.example.workers.dev/ "))
        assertEquals("https://t.example.workers.dev", SpeedRules.serverAddress("t.example.workers.dev"))
        assertEquals("https://speed.example.org/backend", SpeedRules.serverAddress("https://speed.example.org/backend/garbage.php"))
        for (bad in listOf("http://speed.example.org", "", "https://", "https://x.org/?a=1")) {
            try { SpeedRules.serverAddress(bad); throw AssertionError("accepted $bad") } catch (_: IllegalArgumentException) {}
        }
    }

    @Test fun endpointCarriesTheKeyWhenSet() {
        assertTrue(SpeedRules.endpoint("https://s", "empty", null).matches(Regex("https://s/empty\\.php\\?r=[0-9.E-]+")))
        assertTrue(SpeedRules.endpoint("https://s", "garbage", "a b", "&ckSize=4").endsWith("&ckSize=4&key=a+b"))
    }

    @Test fun verdictsAndSummary() {
        val r = JSONObject().put("connected", true).put("downMbps", 42.0).put("upMbps", 6.5)
            .put("heldUpMbps", 5.1).put("videoLatencyMs", 80.0).put("latencyLoadedMs", 80.0)
        SpeedTester.judge(r, "LTE")
        assertEquals("Pass", r.getJSONObject("verdicts").getString("standard"))
        assertEquals("Marginal", r.getJSONObject("verdicts").getString("videoUplink"))
        assertEquals("↓ 42.0 ↑ 6.5 Mbps · 80 ms · Standard Pass · Video Marginal", SpeedRules.summary(r))
        val none = SpeedTester.judge(JSONObject().put("connected", false).put("failure", "no service"), "LTE")
        assertEquals("Fail", none.getJSONObject("verdicts").getString("standard"))
        assertEquals("no connection (no service)", SpeedRules.summary(none))
    }
}
