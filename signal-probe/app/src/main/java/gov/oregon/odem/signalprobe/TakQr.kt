package gov.oregon.odem.signalprobe

import java.net.URI
import java.net.URLDecoder

/**
 * What a TAK setup QR code says. The formats are the ones ATAK and iTAK read, as made by TAK admins
 * with tools such as qrtak (joshuafuller.github.io/qrtak; its docs/qr-formats.md):
 *
 *  - ATAK sign-in:  tak://com.atakmap.app/enroll?host=…&username=…&token=…
 *                   host may also be "host:port:protocol". Without a port, the stream is 8089 over ssl.
 *  - ATAK package:  tak://com.atakmap.app/import?url=<percent-encoded https link to a connection package>
 *  - ATAK settings: tak://com.atakmap.app/preference?key1=…  (ATAK's own settings; nothing for Signal Probe)
 *  - iTAK:          description,host,port,protocol   e.g. "TAK Server,tak.example.org,8089,ssl"
 *
 * Plain Kotlin, so it is tested on the desktop.
 */
sealed class TakCode {
    /** Sign in with [username] and [token] (a password or one-time token) to get this phone's certificate. */
    data class SignIn(val host: String, val port: Int, val protocol: String, val username: String?, val token: String?) : TakCode() {
        override fun toString() = "SignIn($host:$port:$protocol, user=$username)"   // never the token
    }
    /** Download the connection package at [url] and import it. */
    data class Package(val url: String) : TakCode()
    /** iTAK Quick Connect: the server only; the username and password are asked for. */
    data class Server(val description: String, val host: String, val port: Int, val protocol: String) : TakCode()
    /** ATAK's own settings: nothing Signal Probe uses. */
    object AtakSettings : TakCode()
    /** Not a code Signal Probe can use, with the reason to show. */
    data class Unusable(val reason: String) : TakCode()
}

object TakQr {
    const val DEFAULT_PORT = 8089

    fun parse(raw: String?): TakCode {
        val text = raw?.trim().orEmpty()
        if (text.isEmpty()) return TakCode.Unusable("The QR code was empty.")
        if (text.startsWith("tak://", ignoreCase = true)) return parseTak(text)
        return parseQuickConnect(text) ?: TakCode.Unusable("That QR code isn't a TAK setup code.")
    }

    private fun parseTak(text: String): TakCode {
        // Split by hand rather than with URI, which refuses characters a hand-made code may hold.
        val rest = text.substring("tak://".length)
        val path = rest.substringBefore('?').substringAfter('/', "").trim('/').lowercase()
        val q = query(if ('?' in rest) rest.substringAfter('?') else "")
        return when (path) {
            "enroll" -> {
                val hostValue = q["host"]?.trim().orEmpty()
                if (hostValue.isEmpty()) return TakCode.Unusable("The sign-in code names no TAK server.")
                val (host, port, protocol) = connectString(hostValue) ?: return TakCode.Unusable("The sign-in code's server \"$hostValue\" isn't valid.")
                if (protocol == "quic") return quic()
                TakCode.SignIn(host, port, protocol, q["username"]?.trim()?.ifEmpty { null }, q["token"]?.ifEmpty { null })
            }
            "import" -> {
                val url = q["url"]?.trim().orEmpty()
                val u = try { URI(url) } catch (_: Exception) { null }
                when {
                    url.isEmpty() || u == null || u.host.isNullOrEmpty() -> TakCode.Unusable("The package code has no valid link.")
                    !u.scheme.equals("https", true) -> TakCode.Unusable("The package link must start with https:// so the package can't be read or changed on the way. Ask your TAK admin for an https link.")
                    else -> TakCode.Package(url)
                }
            }
            "preference" -> TakCode.AtakSettings
            else -> TakCode.Unusable("That TAK code (\"$path\") isn't a server setup code.")
        }
    }

    /** "host", "host:port" or "host:port:protocol", as ATAK reads a connect string. */
    internal fun connectString(s: String): Triple<String, Int, String>? {
        val parts = s.split(':')
        val host = parts[0].trim()
        if (host.isEmpty() || parts.size > 3 || !hostOk(host)) return null
        val port = if (parts.size >= 2) parts[1].trim().toIntOrNull()?.takeIf { it in 1..65535 } ?: return null else DEFAULT_PORT
        val protocol = if (parts.size == 3) parts[2].trim().lowercase() else "ssl"
        if (protocol !in setOf("ssl", "tcp", "quic")) return null
        return Triple(host, port, protocol)
    }

    /** iTAK Quick Connect: "description,host,port,protocol". */
    private fun parseQuickConnect(text: String): TakCode? {
        val parts = text.split(',').map { it.trim() }
        if (parts.size != 4) return null
        val (description, host, portText, protocolText) = parts
        val port = portText.toIntOrNull()?.takeIf { it in 1..65535 } ?: return null
        if (!hostOk(host)) return null
        return when (val protocol = protocolText.lowercase()) {
            "ssl", "tcp" -> TakCode.Server(description.ifEmpty { host }, host, port, protocol)
            "quic" -> quic()
            else -> null
        }
    }

    private fun quic() = TakCode.Unusable("This server uses QUIC, which Signal Probe doesn't support. Ask your TAK admin for an SSL (port 8089) connection.")

    /** A server name or IPv4 address: letters, digits, dots and hyphens. */
    private fun hostOk(host: String) = host.length <= 253 && host.all { it.isLetterOrDigit() || it == '.' || it == '-' } && host.any { it.isLetterOrDigit() }

    private fun query(raw: String?): Map<String, String> = raw.orEmpty().split('&').filter { it.isNotEmpty() }.associate { pair ->
        val k = pair.substringBefore('=')
        val v = if ('=' in pair) pair.substringAfter('=') else ""
        decode(k).lowercase() to decode(v)
    }

    private fun decode(s: String) = try { URLDecoder.decode(s, "UTF-8") } catch (_: Exception) { s }
}
