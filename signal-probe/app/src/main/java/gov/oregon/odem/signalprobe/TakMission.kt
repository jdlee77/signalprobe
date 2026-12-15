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

    /** True after [create] made the mission on the server. */
    var created = false
        private set
    private var joined = false
    private var token: String? = null

    /** The key that makes this phone the mission's owner, saved when this phone created it; null on other phones. */
    val ownerKey: String? get() = MissionKeys.get(dir, config.host, name)
    val isOwner: Boolean get() = ownerKey != null

    /** The TAK channels (server groups) the mission is in, as the server reported when joining. */
    var channels: List<String> = emptyList()
        private set
    private val path = "/Marti/api/missions/" + enc(name)

    /**
     * Joins the mission. Driver phones never create it (Data Sync control, plan Dec 15, 2026): a
     * missing mission is the drive test lead's to make, with [create]. The phone holding the owner key
     * uses it instead of joining again, which could give it an ordinary member's key.
     */
    fun join() {
        if (joined) return
        ownerKey?.let { key ->
            token = key
            val get = call("GET", path)
            when (get.code) {
                200 -> { channels = groupsIn(get.body); joined = true; return }
                404 -> { MissionKeys.remove(dir, config.host, name); throw noMission() }
                401, 403 -> { MissionKeys.remove(dir, config.host, name); token = null }   // the key no longer works: join as a member
                else -> throw refused(get.code, "open the $name mission")
            }
        }
        val get = call("GET", path)
        when (get.code) {
            200 -> channels = groupsIn(get.body)
            404 -> throw noMission()
            else -> throw refused(get.code, "open the $name mission")
        }
        val sub = call("PUT", "$path/subscription?uid=${enc(clientUid)}")
        if (sub.code !in 200..201) throw refused(sub.code, "join the $name mission", locked = true)
        token = tokenIn(sub.body)
        joined = true
    }

    private fun noMission() = TakSetupException(
        "There is no $name folder in Data Sync on this server yet. Ask your drive test lead to set it up.")

    /**
     * Makes the mission on the server, in the chosen channel, and keeps the owner key the server returns,
     * so this phone can manage it. Members join as ordinary members (defaultRole), which also lets the
     * owner change a member's role later. Throws if the server already has a mission by this name.
     */
    fun create() {
        val get = call("GET", path)
        if (get.code == 200) throw TakSetupException("The server already has a folder named $name. Pick another name, or join that one.")
        if (get.code != 404) throw refused(get.code, "open the $name mission")
        // Made in the chosen channel, so the people in it see the mission; without one, the account's own channels.
        val group = config.channel?.let { "&group=${enc(it)}" } ?: ""
        val put = call("PUT", "$path?creatorUid=${enc(clientUid)}&tool=public&defaultRole=MISSION_SUBSCRIBER" +
            "&description=${enc(DESCRIPTION)}$group")
        if (put.code !in 200..201) throw refused(put.code, "create the $name mission" +
            (config.channel?.let { " in channel $it" } ?: ""))
        created = true
        channels = groupsIn(put.body).ifEmpty { listOfNotNull(config.channel) }
        // The creator is the owner, but only while it shows the key it was given. Some servers return it
        // only when the creator subscribes; the creator's subscription is the owner's.
        val key = tokenIn(put.body) ?: run {
            val sub = call("PUT", "$path/subscription?uid=${enc(clientUid)}")
            if (sub.code in 200..201) tokenIn(sub.body) else null
        } ?: throw TakSetupException("The server made the $name folder but gave this phone no owner key, so it can't manage it. " +
            "Ask your TAK admin to make this phone an owner.")
        MissionKeys.put(dir, config.host, name, key)
        token = key
        joined = true
    }

    /**
     * For a phone without a saved key: if the server already counts this phone as an owner (a TAK admin
     * made it one), keeps that key so it can manage the mission. Returns whether it is an owner now.
     */
    fun adoptOwnerRole(): Boolean {
        if (isOwner) return true
        join()
        if (role() != "MISSION_OWNER") return false
        val key = token ?: return false
        MissionKeys.put(dir, config.host, name, key)
        return true
    }

    /** This phone's role in the mission as the server sees it, e.g. "MISSION_OWNER"; null if it doesn't say. */
    fun role(): String? {
        join()
        val get = call("GET", "$path/role")
        if (get.code != 200) return null
        return try {
            val o = JSONObject(get.body)
            val d = o.opt("data")
            when (d) {
                is JSONObject -> d.optString("type").ifEmpty { d.optString("name") }.ifEmpty { null }
                is String -> d.ifEmpty { null }
                else -> o.optString("type").ifEmpty { null }
            }
        } catch (_: Exception) { null }
    }

    /** What is in the mission now. Joins first if needed. */
    fun info(): MissionInfo {
        join()
        val get = call("GET", path)
        if (get.code != 200) throw refused(get.code, "read the $name mission")
        return MissionInfo.parse(get.body)
    }

    /** Takes points (by uid) out of the mission, one call each; returns how many came out. */
    fun removeItems(uids: List<String>, progress: (Int) -> Unit = {}): Int {
        if (uids.isEmpty()) return 0
        join()
        var done = 0
        for (uid in uids) {
            val del = call("DELETE", "$path/contents?uid=${enc(uid)}&creatorUid=${enc(clientUid)}")
            if (del.code == 401 || del.code == 403) throw refused(del.code, "take points out of the $name mission", readOnly = true)
            if (del.code in 200..204 || del.code == 404) done++
            progress(done)
        }
        return done
    }

    /** The whole mission (files, points and settings) as one zip, the server's own mission package. */
    fun archive(): ByteArray {
        join()
        val get = call("GET", "$path/archive", accept = "application/zip")
        if (get.code != 200 || get.bytes.isEmpty()) throw refused(get.code, "make a backup of the $name mission")
        return get.bytes
    }

    /**
     * Deletes the mission the ordinary way: it leaves Data Sync, the server keeps its own backup and the
     * files themselves, so a TAK admin can bring it back. Only for the owner.
     */
    fun delete() {
        if (!isOwner) throw TakSetupException("Only the phone that owns the $name folder can delete it.")
        join()
        val del = call("DELETE", "$path?creatorUid=${enc(clientUid)}&deepDelete=false")
        if (del.code !in 200..204) throw refused(del.code, "delete the $name mission")
        MissionKeys.remove(dir, config.host, name)
        joined = false; token = null
    }

    private fun tokenIn(body: String): String? = try {
        val o = JSONObject(body)
        val d = o.opt("data")
        val inData = when (d) {
            is JSONObject -> d.optString("token")
            is JSONArray -> d.optJSONObject(0)?.optString("token") ?: ""
            else -> ""
        }
        inData.ifEmpty { o.optString("token") }.ifEmpty { null }
    } catch (_: Exception) { null }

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
        if (del.code !in 200..204 && del.code != 404) throw refused(del.code, "take a drive out of the $name mission", readOnly = true)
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

    private class Answer(val code: Int, val bytes: ByteArray) {
        val body: String get() = String(bytes)
    }

    private fun call(method: String, pathAndQuery: String, body: ByteArray? = null, contentType: String? = null,
                     accept: String = "application/json"): Answer {
        val conn = URL("https://${config.host}:${config.apiPort}$pathAndQuery").openConnection() as HttpsURLConnection
        conn.sslSocketFactory = TakSetup.sslContext(dir, config).socketFactory
        conn.setHostnameVerifier { h, s -> TakSetup.serverNameOk(dir, config, h, s) }
        conn.connectTimeout = 10_000
        conn.readTimeout = if ((body != null && body.size > 100_000) || accept != "application/json") 120_000 else 20_000
        conn.instanceFollowRedirects = false
        conn.requestMethod = method
        conn.setRequestProperty("Accept", accept)
        token?.let { conn.setRequestProperty("Authorization", "Bearer $it") }
        try {
            if (body != null) {
                conn.doOutput = true
                conn.setFixedLengthStreamingMode(body.size)
                conn.setRequestProperty("Content-Type", contentType ?: "application/octet-stream")
                conn.outputStream.use { it.write(body) }
            }
            val code = conn.responseCode
            val bytes = (if (code < 400) conn.inputStream else conn.errorStream)?.use { it.readBytes() } ?: ByteArray(0)
            return Answer(code, bytes)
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
        code == 405 || code == 501 -> "This TAK server can't $what (answer $code); it may be an older version."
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

/**
 * What a mission holds, read from the server: its files (finished Drives) and its points (Live Feed
 * items). TAK servers stop adding to a mission past [UID_LIMIT] points or [FILE_LIMIT] files by default,
 * and they do so without telling the phone.
 */
class MissionInfo(val description: String, val channels: List<String>, val files: List<DriveFile>, val items: List<Item>) {
    class DriveFile(val name: String, val hash: String, val sizeBytes: Long, val time: String?, val keywords: List<String>)
    /** A point in the mission: [time] is when it was added. */
    class Item(val uid: String, val time: String?)

    /** The fuller of the two limits, 0 to 100 (or more on a server with lower limits). */
    val percentFull: Int get() = percentFull(items.size, files.size)

    /** Points the Signal Probe Live Feed put there (not test points, not other people's). */
    val liveItems: List<Item> get() = items.filter { it.uid.startsWith("signalprobe-") && !it.uid.startsWith("signalprobe-test-") }

    /** Live items added more than [ageMs] before [nowMs]; ones without a readable time count as old. */
    fun liveItemsOlderThan(nowMs: Long, ageMs: Long): List<Item> = liveItems.filter { item ->
        val t = item.time?.let { runCatching { java.time.Instant.parse(it).toEpochMilli() }.getOrNull() }
        t == null || nowMs - t > ageMs
    }

    companion object {
        /** TAK Server's default missionUidLimit and missionContentLimit. */
        const val UID_LIMIT = 8192
        const val FILE_LIMIT = 4096
        /** The lead's phone warns at these. */
        val WARN_AT = listOf(75, 90)

        /** The fuller of the two limits for a mission with these many points and files. */
        fun percentFull(points: Int, files: Int): Int = maxOf(points * 100 / UID_LIMIT, files * 100 / FILE_LIMIT)

        /** The warning for a mission this full, or null below the first warning. */
        fun fullWarning(percent: Int): String? = when {
            percent >= WARN_AT[1] -> "The folder is $percent% full. Soon the TAK server will stop adding to it without saying so. Clean up live items now, or start a new folder."
            percent >= WARN_AT[0] -> "The folder is $percent% full. Clean up live items, or plan a new folder."
            else -> null
        }

        /** "2026-12-15_Drive-Test-Coverage_backup.zip", the date in the phone's time zone. */
        fun backupName(mission: String, nowMs: Long, zone: java.time.ZoneId = java.time.ZoneId.systemDefault()): String =
            java.time.Instant.ofEpochMilli(nowMs).atZone(zone).toLocalDate().toString() + "_" +
                mission.replace(Regex("[^A-Za-z0-9]+"), "-").trim('-').ifEmpty { "mission" } + "_backup.zip"

        fun parse(body: String): MissionInfo {
            val m = try { JSONObject(body).optJSONArray("data")?.optJSONObject(0) } catch (_: Exception) { null }
                ?: return MissionInfo("", emptyList(), emptyList(), emptyList())
            fun arr(k: String) = m.optJSONArray(k) ?: JSONArray()
            val groups = arr("groups").let { g -> (0 until g.length()).mapNotNull { g.optString(it).takeIf { s -> s.isNotBlank() } } }
            val files = arr("contents").let { a ->
                (0 until a.length()).mapNotNull { i ->
                    val c = a.optJSONObject(i) ?: return@mapNotNull null
                    val d = c.optJSONObject("data") ?: c
                    val kw = d.optJSONArray("keywords")
                    DriveFile(
                        d.optString("name").ifEmpty { d.optString("filename") },
                        d.optString("hash"),
                        d.optLong("size"),
                        c.optString("timestamp").ifEmpty { d.optString("submissionTime") }.ifEmpty { null },
                        if (kw == null) emptyList() else (0 until kw.length()).map { kw.optString(it) })
                }
            }
            val items = arr("uids").let { a ->
                (0 until a.length()).mapNotNull { i ->
                    val u = a.optJSONObject(i) ?: return@mapNotNull null
                    val uid = u.optString("data").ifEmpty { u.optString("uid") }
                    if (uid.isEmpty()) null else Item(uid, u.optString("timestamp").ifEmpty { null })
                }
            }
            return MissionInfo(m.optString("description"), groups, files, items)
        }
    }
}

/**
 * Owner keys this phone holds, one per server and mission, in the phone's private TAK folder. The
 * server makes the phone that creates a mission its owner, but only while it shows this key.
 */
object MissionKeys {
    private const val FILE = "mission-keys.json"
    private fun key(host: String, mission: String) = "$host|$mission"
    private fun load(dir: File): JSONObject = try { JSONObject(File(dir, FILE).readText()) } catch (_: Exception) { JSONObject() }

    @Synchronized fun get(dir: File, host: String, mission: String): String? =
        load(dir).optString(key(host, mission)).ifEmpty { null }

    @Synchronized fun put(dir: File, host: String, mission: String, token: String) {
        dir.mkdirs()
        File(dir, FILE).writeText(load(dir).put(key(host, mission), token).toString())
    }

    @Synchronized fun remove(dir: File, host: String, mission: String) {
        val o = load(dir)
        if (o.has(key(host, mission))) { o.remove(key(host, mission)); File(dir, FILE).writeText(o.toString()) }
    }
}
