package gov.oregon.odem.signalprobe

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Test
import java.io.DataInputStream
import java.util.zip.Inflater

class IconArtTest {
    @Test fun writesA64PixelPngWithClearCornersAndColoredMiddle() {
        val png = IconArt.png(Icon(Shape.DOT, "#E20074"))
        assertArrayEquals(byteArrayOf(0x89.toByte(), 'P'.code.toByte(), 'N'.code.toByte(), 'G'.code.toByte(), 13, 10, 26, 10), png.copyOf(8))
        val pixels = decode(png)
        assertEquals(0, pixels[0] ushr 24)                       // corner is transparent
        assertEquals(0xFFE20074.toInt(), pixels[32 * 64 + 32])   // center is magenta
    }

    @Test fun ringHasAClearMiddle() {
        val pixels = decode(IconArt.png(Icon(Shape.RING, MapStyle.SATELLITE_HEX, ringLevel = 2)))
        assertEquals(0, pixels[32 * 64 + 32] ushr 24)
        assertEquals(0xFF1A3A8F.toInt(), pixels[32 * 64 + 61 - 4])   // inside the ring band
    }

    /** Reads back our own PNG layout: one IHDR, one IDAT, filter 0, RGBA. */
    private fun decode(png: ByteArray): IntArray {
        val input = DataInputStream(png.inputStream()); input.skipBytes(8)
        var idat = ByteArray(0)
        while (true) {
            val len = input.readInt(); val type = String(ByteArray(4).also { input.readFully(it) })
            val body = ByteArray(len).also { input.readFully(it) }; input.readInt()
            if (type == "IDAT") idat = body
            if (type == "IEND") break
        }
        val raw = ByteArray(64 * (1 + 64 * 4))
        Inflater().apply { setInput(idat); inflate(raw); end() }
        return IntArray(64 * 64) { i ->
            val o = (i / 64) * (1 + 64 * 4) + 1 + (i % 64) * 4
            ((raw[o + 3].toInt() and 0xFF) shl 24) or ((raw[o].toInt() and 0xFF) shl 16) or
                ((raw[o + 1].toInt() and 0xFF) shl 8) or (raw[o + 2].toInt() and 0xFF)
        }
    }
}
