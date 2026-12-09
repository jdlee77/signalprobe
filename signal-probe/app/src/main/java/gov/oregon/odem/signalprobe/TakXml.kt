package gov.oregon.odem.signalprobe

/**
 * Reads the two small XML files TAK setup needs: an ATAK .pref file (<entry key="…">value</entry>)
 * and the TAK server's certificate settings (<nameEntry name="…" value="…"/>).
 *
 * Written by hand rather than with javax.xml: Android's built-in parser refuses the setting that
 * turns off DOCTYPEs (ParserConfigurationException on phones, while desktop tests passed). This
 * reader never fetches or expands anything: a file with a DOCTYPE or ENTITY is refused outright,
 * and only the five standard escapes and numeric character references are decoded.
 */
internal object TakXml {

    class BadXml(message: String) : Exception(message)

    private val entry = Regex("""<entry\b([^>]*?)(/>|>(.*?)</entry\s*>)""", RegexOption.DOT_MATCHES_ALL)
    private val nameEntry = Regex("""<(?:[\w.-]+:)?nameEntry\b([^>]*?)/?>""", RegexOption.DOT_MATCHES_ALL)
    private val attr = Regex("""([\w:.-]+)\s*=\s*("([^"]*)"|'([^']*)')""")
    private val cdata = Regex("""<!\[CDATA\[(.*?)]]>""", RegexOption.DOT_MATCHES_ALL)
    private val reference = Regex("""&(#x[0-9a-fA-F]+|#[0-9]+|amp|lt|gt|quot|apos);""")

    /** Every <entry key="…">value</entry>, from all preference sections; a later key wins. */
    fun prefEntries(xml: ByteArray): Map<String, String> {
        val text = checked(xml)
        return entry.findAll(text).mapNotNull { m ->
            val key = attributes(m.groupValues[1])["key"] ?: return@mapNotNull null
            key to content(m.groupValues[3]).trim()
        }.toMap()
    }

    /** Every <nameEntry name="…" value="…"/> as (name, value), in order. */
    fun nameEntries(xml: ByteArray): List<Pair<String, String>> {
        val text = checked(xml)
        return nameEntry.findAll(text).map { m ->
            val a = attributes(m.groupValues[1])
            (a["name"] ?: "") to (a["value"] ?: "")
        }.toList()
    }

    private fun checked(xml: ByteArray): String {
        val text = xml.decodeToString().removePrefix("\uFEFF")
        if (Regex("<!(DOCTYPE|ENTITY)", RegexOption.IGNORE_CASE).containsMatchIn(text)) throw BadXml("DOCTYPE or ENTITY not allowed")
        // Comments can hold anything, including text that looks like an entry.
        return text.replace(Regex("<!--.*?-->", RegexOption.DOT_MATCHES_ALL), "")
    }

    private fun attributes(s: String): Map<String, String> =
        attr.findAll(s).associate { m -> m.groupValues[1].substringAfter(':') to unescape(m.groups[3]?.value ?: m.groups[4]?.value ?: "") }

    /** Element text: CDATA kept as written, everything else unescaped, nested tags dropped. */
    private fun content(s: String): String {
        val out = StringBuilder()
        var last = 0
        for (m in cdata.findAll(s)) {
            out.append(unescape(stripTags(s.substring(last, m.range.first)))).append(m.groupValues[1])
            last = m.range.last + 1
        }
        out.append(unescape(stripTags(s.substring(last))))
        return out.toString()
    }

    private fun stripTags(s: String) = s.replace(Regex("<[^>]*>"), "")

    fun unescape(s: String): String = reference.replace(s) { m ->
        when (val r = m.groupValues[1]) {
            "amp" -> "&"; "lt" -> "<"; "gt" -> ">"; "quot" -> "\""; "apos" -> "'"
            else -> {
                val code = if (r.startsWith("#x")) r.substring(2).toIntOrNull(16) else r.substring(1).toIntOrNull()
                if (code == null || code !in 1..0x10FFFF) m.value else String(Character.toChars(code))
            }
        }
    }
}
