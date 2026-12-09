package gov.oregon.odem.signalprobe

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** The QR formats as ATAK, iTAK and qrtak write them (qrtak docs/qr-formats.md). */
class TakQrTest {
    private fun unusable(text: String) = (TakQr.parse(text) as TakCode.Unusable).reason

    @Test fun atakSignInCode() {
        assertEquals(TakCode.SignIn("takserver.com", 8089, "ssl", "john.doe", "password"),
            TakQr.parse("tak://com.atakmap.app/enroll?host=takserver.com&username=john.doe&token=password"))
    }

    @Test fun signInValuesArePercentDecoded() {
        // qrtak encodes every value with encodeURIComponent.
        val c = TakQr.parse("tak://com.atakmap.app/enroll?host=tak.example.org&username=drive%20phone%201&token=p%40ss%26w%3Drd%2B1") as TakCode.SignIn
        assertEquals("drive phone 1", c.username)
        assertEquals("p@ss&w=rd+1", c.token)
    }

    @Test fun signInHostCanCarryPortAndProtocol() {
        assertEquals(TakCode.SignIn("10.0.0.5", 8090, "ssl", "u", "t"), TakQr.parse("tak://com.atakmap.app/enroll?host=10.0.0.5%3A8090%3Assl&username=u&token=t"))
        assertEquals(TakCode.SignIn("lab.local", 8087, "tcp", "u", "t"), TakQr.parse("tak://com.atakmap.app/enroll?host=lab.local:8087:tcp&username=u&token=t"))
        assertTrue(unusable("tak://com.atakmap.app/enroll?host=tak.example.org:8090:quic&username=u&token=t").contains("QUIC"))
        assertTrue(unusable("tak://com.atakmap.app/enroll?username=u&token=t").contains("no TAK server"))
        assertTrue(unusable("tak://com.atakmap.app/enroll?host=tak.example.org:99999&username=u").contains("isn't valid"))
    }

    @Test fun signInWithoutCredentialsAsksForThem() {
        assertEquals(TakCode.SignIn("tak.example.org", 8089, "ssl", null, null), TakQr.parse("tak://com.atakmap.app/enroll?host=tak.example.org"))
    }

    @Test fun theTokenNeverShowsInText() {
        assertFalse(TakQr.parse("tak://com.atakmap.app/enroll?host=h.example&username=u&token=SECRET").toString().contains("SECRET"))
    }

    @Test fun packageCodesMustUseHttps() {
        assertEquals(TakCode.Package("https://tak.example.org/pkgs/phone.zip"),
            TakQr.parse("tak://com.atakmap.app/import?url=https%3A%2F%2Ftak.example.org%2Fpkgs%2Fphone.zip"))
        assertTrue(unusable("tak://com.atakmap.app/import?url=http%3A%2F%2Ftak.example.org%2Fphone.zip").contains("https"))
        assertTrue(unusable("tak://com.atakmap.app/import").contains("no valid link"))
    }

    @Test fun atakSettingsCodesAreRecognized() {
        assertEquals(TakCode.AtakSettings, TakQr.parse("tak://com.atakmap.app/preference?key1=locationTeam&type1=string&value1=Dark Blue"))
    }

    @Test fun iTakQuickConnect() {
        assertEquals(TakCode.Server("TAK Server", "my.takserver.us", 8089, "ssl"), TakQr.parse("TAK Server,my.takserver.us,8089,ssl"))
        assertEquals(TakCode.Server("Lab", "192.168.1.20", 8087, "tcp"), TakQr.parse(" Lab , 192.168.1.20 , 8087 , TCP "))
        assertTrue(unusable("TAK Server,my.takserver.us,8089,quic").contains("QUIC"))
    }

    @Test fun otherCodesAreRefusedPlainly() {
        assertTrue(unusable("https://example.com").contains("isn't a TAK setup code"))
        assertTrue(unusable("a,b,c").contains("isn't a TAK setup code"))
        assertTrue(unusable("tak://com.atakmap.app/somethingelse?x=1").contains("isn't a server setup code"))
        assertTrue(unusable("").contains("empty"))
    }
}
