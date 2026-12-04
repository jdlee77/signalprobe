package gov.oregon.odem.signalprobe

import java.util.zip.Deflater

internal actual fun deflateRaw(data: ByteArray, level: Int): ByteArray? {
    val d = Deflater(level, true)
    try {
        d.setInput(data); d.finish()
        val out = java.io.ByteArrayOutputStream()
        val buf = ByteArray(8192)
        while (!d.finished()) out.write(buf, 0, d.deflate(buf))
        return out.toByteArray()
    } finally { d.end() }
}
