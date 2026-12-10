package gov.oregon.odem.signalprobe

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class UpdatesTest {
    private fun release(tag: String, asset: String?, draft: Boolean = false, body: String = "Notes for $tag") =
        """{"tag_name":"$tag","draft":$draft,"prerelease":true,"body":"$body","assets":[""" +
            (asset?.let { """{"name":"$it","size":7300000,"browser_download_url":"https://github.com/jdlee77/signalprobe/releases/download/$tag/$it"}""" } ?: "") +
            "]}"

    /** The Releases page as it is on Dec 10, newest first, plus a newer draft. */
    private val page = "[" + listOf(
        release("app-0.17.0", "signal-probe-0.17.0.apk", draft = true),
        release("app-0.15.1", "signal-probe-0.15.1.apk"),
        release("app-0.15.0-test", "signal-probe-0.15.0.apk"),
        release("app-0.14.3-test", "signal-probe-0.14.3.apk"),
        release("atak-plugin-0.1.3-test", "ATAK-Plugin-signalprobe-0.1.3-1-5.6.0-civ-debug.apk"),
        release("app-0.11.0-test", "SignalProbe-0.11.0.apk"),
    ).joinToString(",") + "]"

    @Test fun versionsCompareByNumberNotText() {
        assertTrue(Updates.isNewer("0.10.0", "0.9.3"))
        assertTrue(Updates.isNewer("0.15.1", "0.15.0"))
        assertTrue(Updates.isNewer("1.0.0", "0.99.99"))
        assertFalse(Updates.isNewer("0.15.0", "0.15.0"))
        assertFalse(Updates.isNewer("0.14.3", "0.15.0"))
        assertEquals(listOf(0, 15, 0), Updates.versionOf("app-0.15.0-test"))
    }

    @Test fun offersTheNewestPublishedAppRelease() {
        val r = Updates.newest(page, "0.14.3")!!
        assertEquals("0.15.1", r.version)
        assertEquals("app-0.15.1", r.tag)
        assertEquals("signal-probe-0.15.1.apk", r.apkName)
        assertTrue(r.apkUrl.endsWith("/app-0.15.1/signal-probe-0.15.1.apk"))
        assertEquals(7300000L, r.sizeBytes)
        assertEquals("Notes for app-0.15.1", r.notes)
    }

    @Test fun skipsDraftsPluginReleasesAndReleasesWithoutAnApk() {
        assertNull(Updates.newest(page, "0.15.1"))                    // the 0.17.0 draft isn't offered
        assertNull(Updates.newest("[" + release("atak-plugin-0.2.0", "plugin.apk") + "]", "0.15.1"))
        assertNull(Updates.newest("[" + release("app-0.18.0", null) + "]", "0.15.1"))
        assertNull(Updates.newest("[]", "0.15.1"))
    }

    @Test fun recognizesSamsungAutoBlockerRefusals() {
        assertTrue(UpdateInstaller.blockedByAutoBlocker("The update was cancelled (Android says: INSTALL_FAILED_ABORTED: Self update is blocked by unknown source package, code 3)."))
        assertFalse(UpdateInstaller.blockedByAutoBlocker("The update was cancelled (Android says: no reason given, code 3)."))
    }
}
