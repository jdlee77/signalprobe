package gov.oregon.odem.signalprobe

import java.io.ByteArrayOutputStream
import java.io.DataOutputStream
import java.util.zip.CRC32
import java.util.zip.Deflater
import kotlin.math.abs
import kotlin.math.sqrt

/**
 * Draws map symbols as 64 px PNG images in plain Kotlin (no Android graphics), so the app and the
 * tests produce the same images. Colors are baked into the images because not every map app
 * honors KML icon tinting.
 */
object IconArt {
    private const val SIZE = 64
    private const val SUB = 4   // 4x4 samples per pixel for smooth edges

    fun png(icon: Icon): ByteArray {
        val fill = rgb(icon.hex)
        // A white symbol needs a dark edge; everything else gets a white edge so it shows on dark maps.
        val edge = if (icon.hex.equals("#FFFFFF", true)) 0x303030 else 0xFFFFFF
        val pixels = IntArray(SIZE * SIZE)
        for (py in 0 until SIZE) for (px in 0 until SIZE) {
            var a = 0; var r = 0; var g = 0; var b = 0
            for (sy in 0 until SUB) for (sx in 0 until SUB) {
                val x = px + (sx + 0.5) / SUB - SIZE / 2.0
                val y = py + (sy + 0.5) / SUB - SIZE / 2.0
                val c = sample(icon, x, y, fill, edge) ?: continue
                a++; r += c shr 16 and 0xFF; g += c shr 8 and 0xFF; b += c and 0xFF
            }
            if (a > 0) pixels[py * SIZE + px] = ((a * 255 / (SUB * SUB)) shl 24) or ((r / a) shl 16) or ((g / a) shl 8) or (b / a)
        }
        return encode(pixels)
    }

    /** The color at (x, y) measured from the center, or null where the image is clear. */
    private fun sample(icon: Icon, x: Double, y: Double, fill: Int, edge: Int): Int? = when (icon.shape) {
        Shape.DOT, Shape.DIAMOND -> {
            val d = if (icon.shape == Shape.DOT) sqrt(x * x + y * y) else (abs(x) + abs(y)) * 0.92
            val outer = 29.0
            when {
                d > outer -> null
                d > outer - 3 -> edge
                icon.outlined && d > outer - 9 -> 0x000000
                else -> fill
            }
        }
        Shape.RING -> {
            // Thickest ring still leaves a hole wider than a SIM 1 dot, so the dot shows inside it.
            val width = when (icon.ringLevel) { null -> 6.0; 0 -> 3.0; 1 -> 4.5; 2 -> 6.0; 3 -> 8.0; else -> 10.0 }
            val d = sqrt(x * x + y * y)
            val outer = 30.0
            when {
                d > outer -> null
                d > outer - 2 -> edge
                d > outer - 2 - width -> fill
                d > outer - 4 - width -> edge
                else -> null
            }
        }
    }

    private fun rgb(hex: String) = hex.removePrefix("#").toInt(16)

    /** Minimal PNG writer: 8-bit RGBA, no filtering. */
    private fun encode(argb: IntArray): ByteArray {
        val raw = ByteArrayOutputStream()
        for (y in 0 until SIZE) {
            raw.write(0)
            for (x in 0 until SIZE) {
                val p = argb[y * SIZE + x]
                raw.write(p shr 16 and 0xFF); raw.write(p shr 8 and 0xFF); raw.write(p and 0xFF); raw.write(p ushr 24)
            }
        }
        val deflater = Deflater(9).apply { setInput(raw.toByteArray()); finish() }
        val idat = ByteArrayOutputStream()
        val buf = ByteArray(8192)
        while (!deflater.finished()) idat.write(buf, 0, deflater.deflate(buf))
        deflater.end()

        val out = ByteArrayOutputStream()
        val data = DataOutputStream(out)
        data.write(byteArrayOf(0x89.toByte(), 'P'.code.toByte(), 'N'.code.toByte(), 'G'.code.toByte(), 13, 10, 26, 10))
        val ihdr = ByteArrayOutputStream().also { DataOutputStream(it).apply {
            writeInt(SIZE); writeInt(SIZE); writeByte(8); writeByte(6); writeByte(0); writeByte(0); writeByte(0)
        } }.toByteArray()
        chunk(data, "IHDR", ihdr)
        chunk(data, "IDAT", idat.toByteArray())
        chunk(data, "IEND", ByteArray(0))
        return out.toByteArray()
    }

    private fun chunk(out: DataOutputStream, type: String, body: ByteArray) {
        val t = type.toByteArray(Charsets.US_ASCII)
        out.writeInt(body.size); out.write(t); out.write(body)
        out.writeInt(CRC32().apply { update(t); update(body) }.value.toInt())
    }
}
