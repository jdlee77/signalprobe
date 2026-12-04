package gov.oregon.odem.signalprobe

/** MD5, only for name-based (version 3) UUIDs, which TAK package ids have always been. */
object Md5 {
    private val s = intArrayOf(7, 12, 17, 22, 7, 12, 17, 22, 7, 12, 17, 22, 7, 12, 17, 22, 5, 9, 14, 20, 5, 9, 14, 20,
        5, 9, 14, 20, 5, 9, 14, 20, 4, 11, 16, 23, 4, 11, 16, 23, 4, 11, 16, 23, 4, 11, 16, 23, 6, 10, 15, 21, 6, 10, 15, 21,
        6, 10, 15, 21, 6, 10, 15, 21)
    private val k = longArrayOf(
        0xd76aa478, 0xe8c7b756, 0x242070db, 0xc1bdceee, 0xf57c0faf, 0x4787c62a, 0xa8304613, 0xfd469501,
        0x698098d8, 0x8b44f7af, 0xffff5bb1, 0x895cd7be, 0x6b901122, 0xfd987193, 0xa679438e, 0x49b40821,
        0xf61e2562, 0xc040b340, 0x265e5a51, 0xe9b6c7aa, 0xd62f105d, 0x02441453, 0xd8a1e681, 0xe7d3fbc8,
        0x21e1cde6, 0xc33707d6, 0xf4d50d87, 0x455a14ed, 0xa9e3e905, 0xfcefa3f8, 0x676f02d9, 0x8d2a4c8a,
        0xfffa3942, 0x8771f681, 0x6d9d6122, 0xfde5380c, 0xa4beea44, 0x4bdecfa9, 0xf6bb4b60, 0xbebfbc70,
        0x289b7ec6, 0xeaa127fa, 0xd4ef3085, 0x04881d05, 0xd9d4d039, 0xe6db99e5, 0x1fa27cf8, 0xc4ac5665,
        0xf4292244, 0x432aff97, 0xab9423a7, 0xfc93a039, 0x655b59c3, 0x8f0ccc92, 0xffeff47d, 0x85845dd1,
        0x6fa87e4f, 0xfe2ce6e0, 0xa3014314, 0x4e0811a1, 0xf7537e82, 0xbd3af235, 0x2ad7d2bb, 0xeb86d391,
    ).map { it.toInt() }.toIntArray()

    fun digest(msg: ByteArray): ByteArray {
        val bitLen = msg.size.toLong() * 8
        val padLen = ((msg.size + 8) / 64 + 1) * 64
        val m = msg.copyOf(padLen)
        m[msg.size] = 0x80.toByte()
        for (i in 0 until 8) m[padLen - 8 + i] = (bitLen ushr (8 * i)).toByte()
        var a0 = 0x67452301; var b0 = 0xefcdab89.toInt(); var c0 = 0x98badcfe.toInt(); var d0 = 0x10325476
        for (chunk in 0 until padLen / 64) {
            val w = IntArray(16) { j ->
                val o = chunk * 64 + j * 4
                (m[o].toInt() and 0xFF) or ((m[o + 1].toInt() and 0xFF) shl 8) or
                    ((m[o + 2].toInt() and 0xFF) shl 16) or ((m[o + 3].toInt() and 0xFF) shl 24)
            }
            var a = a0; var b = b0; var c = c0; var d = d0
            for (i in 0 until 64) {
                val (f, g) = when (i / 16) {
                    0 -> ((b and c) or (b.inv() and d)) to i
                    1 -> ((d and b) or (d.inv() and c)) to (5 * i + 1) % 16
                    2 -> (b xor c xor d) to (3 * i + 5) % 16
                    else -> (c xor (b or d.inv())) to (7 * i) % 16
                }
                val t = d; d = c; c = b
                b += (a + f + k[i] + w[g]).rotateLeft(s[i])
                a = t
            }
            a0 += a; b0 += b; c0 += c; d0 += d
        }
        return ByteArray(16) { i -> (intArrayOf(a0, b0, c0, d0)[i / 4] ushr (8 * (i % 4))).toByte() }
    }

    /** The same id as Java's UUID.nameUUIDFromBytes. */
    fun uuidFromName(name: ByteArray): String {
        val h = digest(name)
        h[6] = ((h[6].toInt() and 0x0f) or 0x30).toByte()
        h[8] = ((h[8].toInt() and 0x3f) or 0x80).toByte()
        val hex = h.joinToString("") { (it.toInt() and 0xFF).toString(16).padStart(2, '0') }
        return "${hex.substring(0, 8)}-${hex.substring(8, 12)}-${hex.substring(12, 16)}-${hex.substring(16, 20)}-${hex.substring(20)}"
    }
}
