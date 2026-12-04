package gov.oregon.odem.signalprobe

import java.util.UUID
import java.util.zip.CRC32
import java.util.zip.Inflater
import java.util.zip.ZipInputStream
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals

/** The shared file writers agree with Java's own, so files from the app and the viewer read the same. */
class JvmAgreementTest {
    @Test fun packageIdIsJavasNameBasedUuid() {
        for (run in listOf("20261203-145018", "20261203-190000", "x")) {
            assertEquals(UUID.nameUUIDFromBytes("signal-probe:$run".toByteArray()).toString(), DriveNames.packageUid(run))
        }
    }

    @Test fun zipFilesOpenWithJava() {
        val big = ByteArray(100_000) { (it % 7).toByte() }
        val zip = ZipWriter().apply { add("doc.kml", "<kml/>".encodeToByteArray()); add("icons/a.png", big) }.finish()
        ZipInputStream(zip.inputStream()).use { z ->
            assertEquals("doc.kml", z.nextEntry!!.name); assertContentEquals("<kml/>".encodeToByteArray(), z.readBytes())
            assertEquals("icons/a.png", z.nextEntry!!.name); assertContentEquals(big, z.readBytes())
        }
    }

    @Test fun zlibInflates() {
        val data = ByteArray(70_000) { (it * 31).toByte() }
        val inf = Inflater().apply { setInput(Zlib.compress(data, 9)) }
        val out = ByteArray(data.size); assertEquals(data.size, inf.inflate(out)); assertContentEquals(data, out)
        assertEquals(CRC32().apply { update(data) }.value, Crc32.of(data))
    }
}
