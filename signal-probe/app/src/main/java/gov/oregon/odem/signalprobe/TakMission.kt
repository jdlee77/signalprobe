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
    companion object {
        /** The description a mission gets when Signal Probe creates it. */
        const val DESCRIPTION = "Cell coverage from Signal Probe drive tests. Each file is one drive, named by date and county; line colors show coverage."
    }

    /** True after [join] created the mission because the server had none by this name. */
    var created = false
        private set
    private var joined = false
    private var token: String? = null

    /** The TAK channels (server groups) the mission is in, as the server reported when joining. */
    var channels: List<String> = emptyList()
        private set
    private val path = "/Marti/api/missions/" + enc(name)

    /** Joins the mission, creating it first if the server has none by this name. */
    fun join() {
        if (joined) return
        val get = call("GET", path)
        when (get.code) {
            200 -> channels = groupsIn(get.body)
            404 -> {
                // Made in the chosen channel, so the people in it see the mission; without one, the account's own channels.
                val group = config.channel?.let { "&group=${enc(it)}" } ?: ""
                val put = call("PUT", "$path?creatorUid=${enc(clientUid)}&tool=public&description=${enc(DESCRIPTION)}$group")
                if (put.code !in 200..201) throw refused(put.code, "create the $name mission" +
                    (config.channel?.let { " in channel $it" } ?: ""))
                created = true
                channels = groupsIn(put.body).ifEmpty { listOfNotNull(config.channel) }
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
        if (uids.isNotEmpty()) addContent(JSONObject().put("uids", JSONArray(uids)), "add points to the $name mission")
    }

    /**
     * Uploads a file (a TAK data package) to the server's file store and adds it to the mission, so it
     * shows in Data Sync. Returns the file's hash, the server's name for it.
     * @param keywords search words stored with the file on the server, after "missionpackage"
     */
    fun addFile(fileName: String, bytes: ByteArray, keywords: List<String> = emptyList()): String {
        if (!joined) join()
        val safe = fileName.replace(Regex("[^\\p{L}\\p{N} ._()\\-]"), "-")
        val words = (listOf("missionpackage") + keywords).distinct().joinToString("") { "&keywords=${enc(it)}" }
        val up = call("POST", "/Marti/sync/upload?name=${enc(safe)}$words&creatorUid=${enc(clientUid)}",
            bytes, "application/x-zip-compressed")
        if (up.code !in 200..201) throw refused(up.code, "store the drive's package")
        val hash = try { JSONObject(up.body).optString("Hash") } catch (_: Exception) { "" }
        if (hash.isEmpty()) throw TakSetupException("The server stored the drive's package but did not say where.")
        addContent(JSONObject().put("hashes", JSONArray(listOf(hash))), "add the drive to the $name mission")
        return hash
    }

    /** Takes a file out of the mission (an older copy of a drive). The server keeps the file itself. */
    fun removeFile(hash: String) {
        if (!joined) join()
        val del = call("DELETE", "$path/contents?hash=${enc(hash)}&creatorUid=${enc(clientUid)}")
        if (del.code !in 200..204 && del.code != 404) throw refused(del.code, "replace the older copy of the drive", readOnly = true)
    }

    private fun addContent(content: JSONObject, what: String) {
        if (!joined) join()
        val put = call("PUT", "$path/contents?creatorUid=${enc(clientUid)}", content.toString().toByteArray(), "application/json")
        if (put.code == 401 || put.code == 403) joined = false
        if (put.code !in 200..201) throw refused(put.code, what, readOnly = true)
    }

    /**
     * The mission's channels, or null if the server has no mission by this name that this account can see.
     * Does not join or create it.
     */
    fun currentChannels(): List<String>? {
        val get = call("GET", path)
        return when (get.code) {
            200 -> groupsIn(get.body)
            404 -> null
            else -> throw refused(get.code, "open the $name mission")
        }
    }

    /** The channels this phone's account is in, by name, for the channel picker. */
    fun accountChannels(): List<String> {
        val get = call("GET", "/Marti/api/groups/all?useCache=true")
        if (get.code !in 200..299) throw refused(get.code, "list its channels")
        val data = try { JSONObject(get.body).optJSONArray("data") } catch (_: Exception) { null } ?: return emptyList()
        return (0 until data.length()).mapNotNull { data.optJSONObject(it)?.optString("name")?.takeIf { n -> n.isNotBlank() } }
            .distinct().sorted()
    }

    private fun groupsIn(body: String): List<String> = try {
        val m = JSONObject(body).optJSONArray("data")?.optJSONObject(0)
        val g = m?.optJSONArray("groups")
        if (g == null) emptyList() else (0 until g.length()).mapNotNull { g.optString(it).takeIf { s -> s.isNotBlank() } }
    } catch (_: Exception) { emptyList() }

    private class Answer(val code: Int, val body: String)

    private fun call(method: String, pathAndQuery: String, body: ByteArray? = null, contentType: String? = null): Answer {
        val conn = URL("https://${config.host}:${config.apiPort}$pathAndQuery").openConnection() as HttpsURLConnection
        conn.sslSocketFactory = TakSetup.sslContext(dir, config).socketFactory
        conn.setHostnameVerifier { h, s -> TakSetup.serverNameOk(dir, config, h, s) }
        conn.connectTimeout = 10_000; conn.readTimeout = if (body != null && body.size > 100_000) 120_000 else 20_000
        conn.instanceFollowRedirects = false
        conn.requestMethod = method
        conn.setRequestProperty("Accept", "application/json")
        token?.let { conn.setRequestProperty("Authorization", "Bearer $it") }
        try {
            if (body != null) {
                conn.doOutput = true
                conn.setFixedLengthStreamingMode(body.size)
                conn.setRequestProperty("Content-Type", contentType ?: "application/octet-stream")
                conn.outputStream.use { it.write(body) }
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
