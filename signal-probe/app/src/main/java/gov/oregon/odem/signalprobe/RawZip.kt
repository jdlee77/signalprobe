package gov.oregon.odem.signalprobe

import org.json.JSONObject
import java.io.File
import java.io.OutputStream
import java.io.RandomAccessFile
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/**
 * A recording as one ZIP: what "Export raw data" saves, and the copy saved every [AUTOSAVE_MS]
 * while recording. The ZIP is compressed (a 70-minute drive's 10 MB of ticks becomes about 0.5 MB);
 * the files on the phone stay plain text, so a dead battery never leaves them unreadable.
 *
 * While recording, files are still being written: each .jsonl is cut at its last complete line, and
 * meta.json in the ZIP (not on the phone) gets "recording": {"inProgress": true, "savedAt": <ISO time>},
 * so the Drive Test Viewer can say the drive may be incomplete. The ZIP at Stop has no such mark.
 */
object RawZip {
    const val AUTOSAVE_MS = 15 * 60 * 1000L

    /** @param savedAt the save time (ISO 8601) while still recording; null for a finished drive. */
    fun write(dir: File, out: OutputStream, savedAt: String? = null) {
        ZipOutputStream(out).use { zip ->
            dir.listFiles().orEmpty().filter { it.isFile }.sortedBy { it.name }.forEach { f ->
                zip.putNextEntry(ZipEntry(f.name))
                when {
                    f.name == RunMeta.FILE && savedAt != null -> zip.write(inProgressMeta(f, savedAt))
                    f.name.endsWith(".jsonl") -> copyCompleteLines(f, zip)
                    else -> f.inputStream().use { it.copyTo(zip) }
                }
                zip.closeEntry()
            }
        }
    }

    private fun inProgressMeta(f: File, savedAt: String): ByteArray {
        val o = try { JSONObject(f.readText()) } catch (_: Exception) { JSONObject() }
        o.put("recording", JSONObject().put("inProgress", true).put("savedAt", savedAt))
        return o.toString(2).toByteArray()
    }

    /** Copies [f] as it is now, up to and including its last newline. */
    internal fun copyCompleteLines(f: File, out: OutputStream) {
        RandomAccessFile(f, "r").use { raf ->
            val length = raf.length()
            var end = length
            val buf = ByteArray(64 * 1024)
            // Find the last '\n' (a line is a few KB, so this looks at one or two blocks).
            search@ while (end > 0) {
                val from = maxOf(0L, end - buf.size)
                val n = (end - from).toInt()
                raf.seek(from); raf.readFully(buf, 0, n)
                for (i in n - 1 downTo 0) if (buf[i] == '\n'.code.toByte()) { end = from + i + 1; break@search }
                end = from
            }
            raf.seek(0)
            var left = end
            while (left > 0) {
                val n = raf.read(buf, 0, minOf(buf.size.toLong(), left).toInt())
                if (n < 0) break
                out.write(buf, 0, n); left -= n
            }
        }
    }
}
