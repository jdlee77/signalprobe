package gov.oregon.odem.signalprobe

import kotlin.math.abs
import kotlin.math.sqrt

/**
 * Draws map symbols as 64 px PNG images in plain Kotlin (no Android graphics), so the app, the
 * tests and the Drive Test Viewer produce the same images. Colors are baked into the images because not every map app
 * honors KML icon tinting.
 */
object IconArt {
    private const val SIZE = 64
    private const val SUB = 4   // 4x4 samples per pixel for smooth edges
    private const val DARK = 0x202020

    fun png(icon: Icon): ByteArray {
        val fill = rgb(icon.hex)
        // A white edge inside a thin dark one, so every color shows on light maps and dark imagery alike.
        val edge = 0xFFFFFF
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
        Shape.DOT, Shape.DIAMOND, Shape.SQUARE -> {
            val d = when (icon.shape) {
                Shape.DOT -> sqrt(x * x + y * y)
                Shape.DIAMOND -> (abs(x) + abs(y)) * 0.92
                else -> maxOf(abs(x), abs(y)) * 1.1   // a square drawn a little smaller than a dot looks the same size
            }
            val outer = 29.0
            when {
                d > outer -> null
                d > outer - 1.5 -> DARK
                d > outer - 4 -> edge
                icon.roaming && d < 9 -> 0xFFFFFF
                icon.roaming && d < 11 -> DARK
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
        val raw = Bytes()
        for (y in 0 until SIZE) {
            raw.u8(0)
            for (x in 0 until SIZE) {
                val p = argb[y * SIZE + x]
                raw.u8(p shr 16); raw.u8(p shr 8); raw.u8(p); raw.u8(p ushr 24)
            }
        }
        val out = Bytes()
        out.add(byteArrayOf(0x89.toByte(), 'P'.code.toByte(), 'N'.code.toByte(), 'G'.code.toByte(), 13, 10, 26, 10))
        val ihdr = Bytes().apply { u32be(SIZE); u32be(SIZE); u8(8); u8(6); u8(0); u8(0); u8(0) }.toByteArray()
        chunk(out, "IHDR", ihdr)
        chunk(out, "IDAT", Zlib.compress(raw.toByteArray(), 9))
        chunk(out, "IEND", ByteArray(0))
        return out.toByteArray()
    }

    private fun chunk(out: Bytes, type: String, body: ByteArray) {
        val t = type.encodeToByteArray()
        out.u32be(body.size); out.add(t); out.add(body)
        out.u32be(Crc32.of(t + body).toInt())
    }
}
