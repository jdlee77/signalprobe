package gov.oregon.odem.signalprobe

import java.io.File
import java.io.OutputStream
import java.net.InetSocketAddress
import java.net.Socket
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone
import javax.net.ssl.SSLSocket

/**
 * One point on a TAK map, as a Cursor on Target (CoT) message. Drawn by ATAK as a colored spot
 * (the same kind of point a user drops by hand), so no icon pack is needed on viewers' devices.
 * Carries no driver, phone or vehicle identity (CONTEXT.md: Live Feed).
 */
data class CotPoint(
    val uid: String,
    val lat: Double,
    val lon: Double,
    val accuracyM: Double?,
    /** "#RRGGBB" */
    val colorHex: String,
    /** The label next to the point on the map. */
    val label: String,
    /** The text in the point's details. */
    val remarks: String,
    val timeMs: Long,
    val staleMs: Long,
    val mission: String?,
    /** Plain values for anyone reading the raw message; ATAK ignores elements it doesn't know. */
    val extra: Map<String, String> = emptyMap(),
    /**
     * False: no text next to the dot, so a zoomed-out map stays readable. Tapping
     * still shows the remarks.
     */
    val showLabel: Boolean = true,
) {
    fun xml(): String {
        val argb = (0xFF000000.toInt() or colorHex.removePrefix("#").toInt(16)).toString()
        val ce = accuracyM?.let { "%.1f".format(Locale.US, it) } ?: "9999999.0"
        return buildString {
            append("<?xml version=\"1.0\" encoding=\"UTF-8\" standalone=\"yes\"?>")
            append("<event version=\"2.0\" uid=\"${esc(uid)}\" type=\"b-m-p-s-m\" how=\"h-e\"")
            append(" time=\"${iso(timeMs)}\" start=\"${iso(timeMs)}\" stale=\"${iso(timeMs + staleMs)}\">")
            append("<point lat=\"${"%.7f".format(Locale.US, lat)}\" lon=\"${"%.7f".format(Locale.US, lon)}\" hae=\"9999999.0\" ce=\"$ce\" le=\"9999999.0\"/>")
            append("<detail>")
            if (showLabel) append("<contact callsign=\"${esc(label)}\"/>")
            else append("<contact callsign=\"\"/><labels_on value=\"false\"/>")
            append("<color argb=\"$argb\"/>")
            append("<usericon iconsetpath=\"COT_MAPPING_SPOTMAP/b-m-p-s-m/$argb\"/>")
            append("<remarks>${esc(remarks)}</remarks>")
            if (extra.isNotEmpty()) {
                append("<__signalprobe")
                extra.forEach { (k, v) -> append(" $k=\"${esc(v)}\"") }
                append("/>")
            }
            mission?.let { append("<marti><dest mission=\"${esc(it)}\"/></marti>") }
            append("</detail></event>")
        }
    }

    companion object {
        /**
         * The first message on each connection, as every TAK client sends: it tells the server this
         * connection's device name ([clientUid]). It is already stale when sent, at 0,0, so no map shows
         * it, and it names no driver, phone or vehicle.
         */
        fun hello(clientUid: String, timeMs: Long = System.currentTimeMillis()): String = buildString {
            append("<?xml version=\"1.0\" encoding=\"UTF-8\" standalone=\"yes\"?>")
            append("<event version=\"2.0\" uid=\"${esc(clientUid)}\" type=\"a-f-G-E-S\" how=\"m-g\"")
            append(" time=\"${iso(timeMs)}\" start=\"${iso(timeMs)}\" stale=\"${iso(timeMs)}\">")
            append("<point lat=\"0.0\" lon=\"0.0\" hae=\"9999999.0\" ce=\"9999999.0\" le=\"9999999.0\"/>")
            append("<detail><contact callsign=\"Signal Probe\" endpoint=\"*:-1:stcp\"/>")
            append("<takv device=\"Signal Probe\" platform=\"Signal Probe\" os=\"Android\"/>")
            append("</detail></event>")
        }

        private val fmt = SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss.SSS'Z'", Locale.US).apply { timeZone = TimeZone.getTimeZone("UTC") }
        fun iso(ms: Long): String = synchronized(fmt) { fmt.format(Date(ms)) }
        fun esc(s: String) = s.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;")
            .replace("\"", "&quot;").replace("'", "&apos;").replace("\n", "&#10;")
    }
}

/**
 * One stretch of the Coverage Line on a TAK map, as a CoT drawing line (type u-d-f, what ATAK's own
 * drawing tool sends). Sent again under the same [uid] as it grows, so TAK redraws it longer rather
 * than adding another line. No text on the map; tapping it shows [remarks].
 */
data class CotLine(
    val uid: String,
    /** (lat, lon), in driving order. */
    val points: List<Pair<Double, Double>>,
    /** "#RRGGBB" */
    val colorHex: String,
    val widthPx: Int,
    /** The line's name, shown when it is tapped. */
    val label: String,
    val remarks: String,
    val timeMs: Long,
    val staleMs: Long,
    val mission: String?,
    val extra: Map<String, String> = emptyMap(),
) {
    fun xml(): String {
        val argb = (0xFF000000.toInt() or colorHex.removePrefix("#").toInt(16)).toString()
        fun f(d: Double) = "%.7f".format(Locale.US, d)
        val (lat0, lon0) = points.first()
        return buildString {
            append("<?xml version=\"1.0\" encoding=\"UTF-8\" standalone=\"yes\"?>")
            append("<event version=\"2.0\" uid=\"${CotPoint.esc(uid)}\" type=\"u-d-f\" how=\"h-e\"")
            append(" time=\"${CotPoint.iso(timeMs)}\" start=\"${CotPoint.iso(timeMs)}\" stale=\"${CotPoint.iso(timeMs + staleMs)}\">")
            append("<point lat=\"${f(lat0)}\" lon=\"${f(lon0)}\" hae=\"9999999.0\" ce=\"9999999.0\" le=\"9999999.0\"/>")
            append("<detail>")
            for ((lat, lon) in points) append("<link point=\"${f(lat)},${f(lon)}\"/>")
            append("<strokeColor value=\"$argb\"/><strokeWeight value=\"$widthPx.0\"/><strokeStyle value=\"solid\"/>")
            append("<contact callsign=\"${CotPoint.esc(label)}\"/><labels_on value=\"false\"/>")
            append("<remarks>${CotPoint.esc(remarks)}</remarks>")
            if (extra.isNotEmpty()) {
                append("<__signalprobe")
                extra.forEach { (k, v) -> append(" $k=\"${CotPoint.esc(v)}\"") }
                append("/>")
            }
            mission?.let { append("<marti><dest mission=\"${CotPoint.esc(it)}\"/></marti>") }
            append("</detail></event>")
        }
    }
}

/** Sends CoT messages to the TAK server. Blocking: call from a background thread. */
fun interface CotSender {
    /** True when the message was handed to the server's connection. */
    fun send(xml: String): Boolean
}

/**
 * The connection to the TAK server: TLS with this phone's certificate on port 8089 (or plain TCP for
 * lab servers). Connects when first needed and again after any failure. Anything the server sends
 * back is read and ignored, so its messages can't back up the connection.
 */
class TakLink(private val dir: File, private val config: TakConfig, private val clientUid: String = TakSetup.clientUid(dir)) : CotSender {
    private var socket: Socket? = null
    private var out: OutputStream? = null
    @Volatile var lastError: String? = null
        private set
    /** Bytes the server has sent on the current connection. */
    @Volatile private var heard = 0L
    /** Opens when the server closes the current connection. */
    @Volatile private var hungUp = java.util.concurrent.CountDownLatch(1)

    /** What the server did after a test message. */
    data class Check(val sent: Boolean, val stayedOpen: Boolean, val answered: Boolean)

    /**
     * Sends [xml], then watches the connection for [watchMs]. The server never confirms a message, but
     * a server that rejects this phone usually hangs up right away, and a TAK server that accepts it
     * usually says hello first. Closes the connection afterwards.
     */
    fun check(xml: String, watchMs: Long = 3_000): Check {
        if (!send(xml)) return Check(sent = false, stayedOpen = false, answered = false)
        val latch = hungUp
        val closed = latch.await(watchMs, java.util.concurrent.TimeUnit.MILLISECONDS)
        val answered = heard > 0
        close()
        return Check(sent = true, stayedOpen = !closed, answered = answered)
    }

    @Synchronized
    override fun send(xml: String): Boolean {
        repeat(2) { attempt ->
            try {
                val o = out ?: connect()
                o.write(xml.toByteArray(Charsets.UTF_8)); o.flush()
                lastError = null
                return true
            } catch (e: Exception) {
                lastError = describe(e)
                close()
                if (attempt == 1) return false
            }
        }
        return false
    }

    private fun connect(): OutputStream {
        val s: Socket = if (config.protocol == "tcp") Socket() else TakSetup.sslContext(dir, config).socketFactory.createSocket()
        s.connect(InetSocketAddress(config.host, config.port), 8_000)
        s.soTimeout = 0
        if (s is SSLSocket) {
            s.startHandshake()
            if (!TakSetup.serverNameOk(dir, config, config.host, s.session)) {
                s.close(); throw TakSetupException("The server's certificate doesn't match ${config.host}.")
            }
        }
        heard = 0
        val latch = java.util.concurrent.CountDownLatch(1).also { hungUp = it }
        Thread({
            try {
                val buf = ByteArray(8192); val inp = s.getInputStream()
                while (true) { val n = inp.read(buf); if (n < 0) break; heard += n }
            } catch (_: Exception) {}
            latch.countDown()
            // The server closed the connection: forget it, so the next message reconnects.
            synchronized(this) { if (socket === s) { socket = null; out = null } }
        }, "tak-drain").apply { isDaemon = true }.start()
        socket = s
        // Say who this connection is first: the server delivers points addressed to a mission only from
        // a connection it knows, and checks that device's mission membership.
        return s.getOutputStream().also { o -> out = o; o.write(CotPoint.hello(clientUid).toByteArray(Charsets.UTF_8)); o.flush() }
    }

    @Synchronized
    fun close() {
        try { socket?.close() } catch (_: Exception) {}
        socket = null; out = null
    }

    private fun describe(e: Exception): String = when {
        e is TakSetupException -> e.message ?: "setup problem"
        e is java.net.UnknownHostException -> "no internet or server not found"
        e is java.net.SocketTimeoutException -> "server did not answer"
        e is java.net.ConnectException -> "server refused the connection"
        e is javax.net.ssl.SSLException -> "secure connection failed (certificate not accepted?)"
        else -> e.javaClass.simpleName
    }
}
