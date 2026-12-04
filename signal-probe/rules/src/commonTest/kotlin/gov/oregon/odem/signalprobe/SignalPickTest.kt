package gov.oregon.odem.signalprobe

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.Test

class SignalPickTest {
    private fun obj(text: String): JsonObject = Json.parseToJsonElement(text).jsonObject

    private fun sub(signalAge: Long, rsrp: Int, plmn: String = "310260") = obj(
        """{"signal":{"ageMs":$signalAge,"parts":[{"rat":"NR","ssRsrp":$rsrp}]},
           "service":{"operatorNumeric":"$plmn","registrations":[
             {"domain":2,"transport":2,"accessTech":18,"registered":true},
             {"domain":1,"transport":1,"accessTech":20,"registered":true},
             {"domain":2,"transport":1,"accessTech":13,"registered":true}]}}""")

    private fun tick(cellAge: Long, rsrp: Int, mnc: String = "260") = obj(
        """{"cells":[{"registered":true,"ageMs":$cellAge,"rat":"LTE","mcc":"310","mnc":"$mnc","signal":{"rsrp":$rsrp}},
                     {"registered":false,"ageMs":1,"rat":"LTE","signal":{"rsrp":-70}}]}""")

    @Test fun aFrozenSignalReportGivesWayToAFreshCellReport() {
        val p = SignalPick.pick(tick(3_000, -104), sub(600_000, -90), onlySim = false)
        assertEquals("Cell report", p.source)
        assertEquals(-104, p.lte.int("rsrp"))
        assertNull(p.nr)
        assertEquals(3_000L, p.ageMs)
    }

    @Test fun aFreshSignalReportIsKeptWhenNewer() {
        val p = SignalPick.pick(tick(4_000, -104), sub(900, -90), onlySim = false)
        assertEquals("Signal report", p.source)
        assertEquals(-90, p.nr.int("ssRsrp"))
    }

    @Test fun nothingFreshMeansNoReading() {
        val p = SignalPick.pick(tick(45_000, -104), sub(600_000, -90), onlySim = false)
        assertNull(p.source); assertNull(p.lte); assertNull(p.nr)
        assertEquals(45_000L, p.ageMs)
    }

    @Test fun anotherNetworksCellIsNotUsedWithTwoSims() {
        val p = SignalPick.pick(tick(2_000, -104, mnc = "410"), sub(600_000, -90), onlySim = false)
        assertNull(p.source)
        assertEquals("Cell report", SignalPick.pick(tick(2_000, -104, mnc = "410"), sub(600_000, -90), onlySim = true).source)
    }

    @Test fun technologyComesFromTheMobileDataRegistration() {
        assertEquals(SignalPick.TECH_LTE, SignalPick.registeredTech(sub(0, 0).obj("service")))
        assertNull(SignalPick.registeredTech(obj("{}")))
    }
}
