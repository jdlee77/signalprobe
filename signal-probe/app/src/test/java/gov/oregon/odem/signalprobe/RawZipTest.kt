package gov.oregon.odem.signalprobe

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.zip.ZipInputStream

class RawZipTest {
    @get:Rule val tmp = TemporaryFolder()

    private fun unzip(bytes: ByteArray): Map<String, String> {
        val out = linkedMapOf<String, String>()
        ZipInputStream(ByteArrayInputStream(bytes)).use { z ->
            while (true) { val e = z.nextEntry ?: break; out[e.name] = z.readBytes().decodeToString() }
        }
        return out
    }

    private fun run(): File = tmp.newFolder("20261203-145018").also { dir ->
        RunMeta("Home around town", placement = "Dash mount").save(dir)
        File(dir, "device.json").writeText("""{"model":"test"}""")
        File(dir, "events.jsonl").writeText("{\"e\":1}\n")
    }

    @Test fun whileRecordingTheHalfWrittenLastLineIsLeftOutAndTheDriveIsMarked() {
        val dir = run()
        File(dir, "ticks.jsonl").writeText("{\"t\":1}\n{\"t\":2}\n{\"t\":3,\"lo")   // the phone is mid-line
        val bytes = ByteArrayOutputStream().also { RawZip.write(dir, it, "2026-12-05T18:15:00.000Z") }.toByteArray()
        val files = unzip(bytes)
        assertEquals(setOf("device.json", "events.jsonl", "meta.json", "ticks.jsonl"), files.keys)
        assertEquals("{\"t\":1}\n{\"t\":2}\n", files["ticks.jsonl"])
        val meta = JSONObject(files["meta.json"])
        assertEquals("Home around town", meta.getString("name"))
        assertTrue(meta.getJSONObject("recording").getBoolean("inProgress"))
        assertEquals("2026-12-05T18:15:00.000Z", meta.getJSONObject("recording").getString("savedAt"))
        // The phone's own meta.json is not changed.
        assertFalse(JSONObject(File(dir, "meta.json").readText()).has("recording"))
    }

    @Test fun aFinishedDriveIsCopiedWholeAndUnmarked() {
        val dir = run()
        File(dir, "ticks.jsonl").writeText("{\"t\":1}\n{\"t\":2}\n")
        val files = unzip(ByteArrayOutputStream().also { RawZip.write(dir, it) }.toByteArray())
        assertEquals("{\"t\":1}\n{\"t\":2}\n", files["ticks.jsonl"])
        assertFalse(JSONObject(files["meta.json"]).has("recording"))
    }

    @Test fun longFilesAreCutAtTheirLastLineAcrossBlocks() {
        val dir = run()
        val line = "{\"pad\":\"" + "x".repeat(3000) + "\"}\n"
        val whole = line.repeat(100)                       // about 300 KB, several 64 KB blocks
        File(dir, "ticks.jsonl").writeText(whole + "{\"half")
        val files = unzip(ByteArrayOutputStream().also { RawZip.write(dir, it, "2026-12-05T18:15:00.000Z") }.toByteArray())
        assertEquals(whole, files["ticks.jsonl"])
    }

    @Test fun theZipIsCompressed() {
        val dir = run()
        File(dir, "ticks.jsonl").writeText((1..2000).joinToString("") { "{\"time\":\"2026-12-05T18:00:00Z\",\"rsrp\":-95,\"i\":$it}\n" })
        val bytes = ByteArrayOutputStream().also { RawZip.write(dir, it) }.toByteArray()
        assertTrue("zip ${bytes.size} bytes", bytes.size < File(dir, "ticks.jsonl").length() / 5)
    }
}
