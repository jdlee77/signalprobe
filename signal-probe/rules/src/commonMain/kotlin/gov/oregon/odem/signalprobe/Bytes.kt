package gov.oregon.odem.signalprobe

/** A growable byte buffer with the few writers the file formats here need. */
class Bytes {
    private var buf = ByteArray(1024)
    var size = 0
        private set

    private fun room(n: Int) {
        if (size + n > buf.size) buf = buf.copyOf(maxOf(buf.size * 2, size + n))
    }

    fun u8(v: Int) { room(1); buf[size++] = v.toByte() }
    fun add(b: ByteArray) { room(b.size); b.copyInto(buf, size); size += b.size }
    fun u16le(v: Int) { u8(v); u8(v shr 8) }
    fun u32le(v: Int) { u16le(v); u16le(v shr 16) }
    fun u32be(v: Int) { u8(v shr 24); u8(v shr 16); u8(v shr 8); u8(v) }
    fun toByteArray(): ByteArray = buf.copyOf(size)
}

object Crc32 {
    private val table = IntArray(256) { n ->
        var c = n
        repeat(8) { c = if (c and 1 != 0) (c ushr 1) xor 0xEDB88320.toInt() else c ushr 1 }
        c
    }

    fun of(data: ByteArray): Long {
        var c = -1
        for (b in data) c = table[(c xor b.toInt()) and 0xFF] xor (c ushr 8)
        return (c.inv().toLong()) and 0xFFFFFFFFL
    }
}

/**
 * Raw DEFLATE at the given level (1-9), or null where the platform has no synchronous compressor
 * (in a browser): callers then store the data uncompressed, which every reader accepts.
 */
internal expect fun deflateRaw(data: ByteArray, level: Int): ByteArray?

object Zlib {
    /** zlib-wrapped data (as PNG needs). Compressed where the platform can; otherwise stored blocks. */
    fun compress(data: ByteArray, level: Int): ByteArray {
        val out = Bytes()
        val deflated = deflateRaw(data, level)
        if (deflated != null) {
            out.u8(0x78); out.u8(if (level >= 7) 0xDA else if (level >= 6 || level < 0) 0x9C else 0x5E)
            out.add(deflated)
        } else {
            out.u8(0x78); out.u8(0x01)
            var i = 0
            do {
                val n = minOf(65535, data.size - i)
                val last = i + n >= data.size
                out.u8(if (last) 1 else 0); out.u16le(n); out.u16le(n.inv())
                out.add(data.copyOfRange(i, i + n)); i += n
            } while (!last)
        }
        var a = 1; var b = 0
        for (x in data) { a = (a + (x.toInt() and 0xFF)) % 65521; b = (b + a) % 65521 }
        out.u32be((b shl 16) or a)
        return out.toByteArray()
    }
}

/** Writes a .zip: compressed entries where the platform can compress, stored otherwise. */
class ZipWriter {
    private val out = Bytes()
    private val central = Bytes()
    private var count = 0

    fun add(name: String, data: ByteArray) {
        val nameBytes = name.encodeToByteArray()
        val crc = Crc32.of(data).toInt()
        val deflated = deflateRaw(data, 6)?.takeIf { it.size < data.size }
        val method = if (deflated != null) 8 else 0
        val body = deflated ?: data
        val offset = out.size
        fun header(b: Bytes) {
            b.u16le(20); b.u16le(0x0800); b.u16le(method)
            b.u16le(0); b.u16le(0x21)              // 1980-01-01 00:00: zip times are not used
            b.u32le(crc); b.u32le(body.size); b.u32le(data.size)
            b.u16le(nameBytes.size); b.u16le(0)
        }
        out.u32le(0x04034b50); header(out); out.add(nameBytes); out.add(body)
        central.u32le(0x02014b50); central.u16le(20); header(central)
        central.u16le(0); central.u16le(0); central.u16le(0); central.u32le(0); central.u32le(offset)
        central.add(nameBytes)
        count++
    }

    fun finish(): ByteArray {
        val start = out.size
        val c = central.toByteArray()
        out.add(c)
        out.u32le(0x06054b50); out.u16le(0); out.u16le(0); out.u16le(count); out.u16le(count)
        out.u32le(c.size); out.u32le(start); out.u16le(0)
        return out.toByteArray()
    }
}
