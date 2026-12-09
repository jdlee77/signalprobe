package gov.oregon.odem.signalprobe

import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.net.URL
import java.net.URLEncoder
import javax.net.ssl.HttpsURLConnection

/**
 * A Data Sync mission on the TAK server. Naming a mission on a point only routes it to devices
 * that joined; the point is in the mission (and in Data Sync) only once it is added through the
 * server's mission service. That service is on the web port (8443) and takes this phone's
 * certificate. Blocking: call from a background thread.
 */
class TakMission(private val dir: File, private val config: TakConfig, val name: String, private val clientUid: String = TakSetup.clientUid(dir)) {
    /** True after [join] created the mission because the server had none by this name. */
    var created = false
        private set
    private var joined = false
    private var token: String? = null
    private val path = "/Marti/api/missions/" + enc(name)

    /** Joins the mission, creating it first if the server has none by this name. */
    fun join() {
        if (joined) return
        val get = call("GET", path)
        when (get.code) {
            200 -> Unit
            404 -> {
                val put = call("PUT", "$path?creatorUid=${enc(clientUid)}&tool=public&description=${enc("Signal Probe drive tests")}")
                if (put.code !in 200..201) throw refused(put.code, "create the $name mission")
                created = true
            }
            else -> throw refused(get.code, "open the $name mission")
        }
        val sub = call("PUT", "$path/subscription?uid=${enc(clientUid)}")
        if (sub.code !in 200..201) throw refused(sub.code, "join the $name mission", locked = true)
        token = try { JSONObject(sub.body).optJSONObject("data")?.optString("token")?.ifEmpty { null } } catch (_: Exception) { null }
        joined = true
    }

    /** Adds points already sent to the server, by their uid. Joins first if needed. */
    fun add(uids: List<String>) {
        if (uids.isEmpty()) return
        if (!joined) join()
        val body = JSONObject().put("uids", JSONArray(uids)).toString()
        val put = call("PUT", "$path/contents?creatorUid=${enc(clientUid)}", body)
        if (put.code == 401 || put.code == 403) joined = false
        if (put.code !in 200..201) throw refused(put.code, "add points to the $name mission", readOnly = true)
    }

    private class Answer(val code: Int, val body: String)

    private fun call(method: String, pathAndQuery: String, json: String? = null): Answer {
        val conn = URL("https://${config.host}:${config.apiPort}$pathAndQuery").openConnection() as HttpsURLConnection
        conn.sslSocketFactory = TakSetup.sslContext(dir, config).socketFactory
        conn.setHostnameVerifier { h, s -> TakSetup.serverNameOk(dir, config, h, s) }
        conn.connectTimeout = 10_000; conn.readTimeout = 20_000
        conn.instanceFollowRedirects = false
        conn.requestMethod = method
        conn.setRequestProperty("Accept", "application/json")
        token?.let { conn.setRequestProperty("Authorization", "Bearer $it") }
        try {
            if (json != null) {
                conn.doOutput = true
                conn.setRequestProperty("Content-Type", "application/json")
                conn.outputStream.use { it.write(json.toByteArray()) }
            }
            val code = conn.responseCode
            val text = (if (code < 400) conn.inputStream else conn.errorStream)?.use { String(it.readBytes()) } ?: ""
            return Answer(code, text)
        } catch (e: IOException) {
            throw TakSetupException(
                if (e is javax.net.ssl.SSLException) "The server's mission service (port ${config.apiPort}) did not accept this phone's certificate."
                else "Could not reach the server's mission service (port ${config.apiPort}). It may be closed to phones; ask your TAK admin."
            )
        } finally { conn.disconnect() }
    }

    private fun refused(code: Int, what: String, locked: Boolean = false, readOnly: Boolean = false) = TakSetupException(when {
        code == 401 || code == 403 -> "The server did not let this phone's account $what." + when {
            locked -> " The mission may have a password or be invite-only; ask the mission's owner to invite this account."
            readOnly -> " This account may only read the mission; ask the mission's owner to let it add content."
            else -> " Ask your TAK admin to check the account's groups."
        }
        code == 404 -> "The server has no mission service, or no mission named $name it lets this account see."
        else -> "The server could not $what (answer $code)."
    })

    private fun enc(s: String) = URLEncoder.encode(s, "UTF-8").replace("+", "%20")
}

/**
 * Sends points over [link] and adds each one to [mission], so they also appear in Data Sync.
 * A point that reached the server still counts as sent when adding it fails; the reason is kept in
 * [missionError], and the mission is tried again after a pause.
 */
class MissionSender(private val link: CotSender, private val mission: TakMission?, private val now: () -> Long = System::currentTimeMillis) : CotSender {
    @Volatile var missionError: String? = null
        private set
    private var pausedUntil = 0L
    private val added = mutableSetOf<String>()

    override fun send(xml: String): Boolean {
        val m = mission
        // Join before sending: the server delivers a point to the mission's devices only when the sender has joined.
        if (m != null && now() >= pausedUntil) attempt { m.join() }
        if (!link.send(xml)) return false
        m ?: return true
        val uid = UID.find(xml)?.groupValues?.get(1) ?: return true
        // A Live Marker keeps its uid as it moves: adding it once keeps it in the mission.
        if (uid in added || now() < pausedUntil) return true
        attempt { m.add(listOf(uid)); added += uid }
        return true
    }

    private fun attempt(work: () -> Unit) {
        try {
            work(); missionError = null
        } catch (e: Exception) {
            missionError = (e as? TakSetupException)?.message ?: e.javaClass.simpleName
            pausedUntil = now() + RETRY_MS
        }
    }

    companion object {
        const val RETRY_MS = 5 * 60_000L
        private val UID = Regex("<event [^>]*\\buid=\"([^\"]+)\"")
    }
}
