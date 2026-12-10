package gov.oregon.odem.signalprobe

import org.json.JSONArray
import java.io.File
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL

/**
 * Finds a newer Signal Probe on the project's GitHub Releases page and downloads it. App releases
 * are tagged app-<version> (e.g. app-0.16.0 or app-0.15.0-test) and carry the APK; the ATAK plugin's
 * releases are left out. Blocking: call from a background thread.
 */
object Updates {
    const val RELEASES_PAGE = "https://github.com/jdlee77/signalprobe/releases"
    private const val RELEASES_API = "https://api.github.com/repos/jdlee77/signalprobe/releases?per_page=50"
    /** A drive phone checks on its own at most this often. */
    const val AUTO_CHECK_MS = 24 * 60 * 60 * 1000L

    data class Release(val version: String, val tag: String, val notes: String, val apkUrl: String, val apkName: String, val sizeBytes: Long)

    /** "0.15.0-test" or "app-0.16.0" → [0, 16, 0]. */
    fun versionOf(s: String): List<Int>? = Regex("(\\d+)\\.(\\d+)\\.(\\d+)").find(s)?.groupValues?.drop(1)?.map { it.toInt() }

    fun isNewer(candidate: String, current: String): Boolean {
        val a = versionOf(candidate) ?: return false
        val b = versionOf(current) ?: return true
        for (i in 0 until 3) if (a[i] != b[i]) return a[i] > b[i]
        return false
    }

    /** The newest app release in a GitHub releases list that is newer than [current], or null. */
    fun newest(json: String, current: String): Release? {
        val list = JSONArray(json)
        val apps = (0 until list.length()).map { list.getJSONObject(it) }
            .filter { !it.optBoolean("draft") && it.optString("tag_name").startsWith("app-") }
            .mapNotNull { r ->
                val assets = r.optJSONArray("assets") ?: return@mapNotNull null
                val apk = (0 until assets.length()).map { assets.getJSONObject(it) }
                    .firstOrNull { it.optString("name").endsWith(".apk") } ?: return@mapNotNull null
                val tag = r.optString("tag_name")
                val version = versionOf(tag)?.joinToString(".") ?: return@mapNotNull null
                Release(version, tag, r.optString("body").trim(), apk.optString("browser_download_url"),
                    apk.optString("name"), apk.optLong("size"))
            }
            .filter { it.apkUrl.startsWith("https://") && isNewer(it.version, current) }
        return apps.maxWithOrNull { x, y -> if (isNewer(x.version, y.version)) 1 else if (x.version == y.version) 0 else -1 }
    }

    /** Asks GitHub for the releases list. Throws IOException with a plain message. */
    fun check(current: String): Release? {
        val conn = URL(RELEASES_API).openConnection() as HttpURLConnection
        conn.connectTimeout = 10_000; conn.readTimeout = 20_000
        conn.setRequestProperty("Accept", "application/vnd.github+json")
        conn.setRequestProperty("User-Agent", "SignalProbe-app")
        try {
            when (val code = conn.responseCode) {
                200 -> return newest(conn.inputStream.use { String(it.readBytes()) }, current)
                403, 429 -> throw IOException("GitHub is limiting checks from this network right now. Try again in an hour.")
                else -> throw IOException("GitHub answered $code.")
            }
        } catch (e: IOException) {
            throw if (e.message?.startsWith("GitHub") == true) e else IOException("Could not reach GitHub. Check the internet connection.")
        } finally { conn.disconnect() }
    }

    /** Downloads the release's APK into [dir], reporting progress 0..100. */
    fun download(r: Release, dir: File, progress: (Int) -> Unit): File {
        dir.deleteRecursively(); dir.mkdirs()
        val out = File(dir, "update.apk")
        val conn = URL(r.apkUrl).openConnection() as HttpURLConnection
        conn.connectTimeout = 15_000; conn.readTimeout = 60_000
        conn.setRequestProperty("User-Agent", "SignalProbe-app")
        try {
            if (conn.responseCode != 200) throw IOException("The download failed (answer ${conn.responseCode}).")
            if (conn.url.protocol != "https") throw IOException("The download was not secure.")
            val total = if (r.sizeBytes > 0) r.sizeBytes else conn.contentLengthLong
            conn.inputStream.use { inp ->
                out.outputStream().use { o ->
                    val buf = ByteArray(64 * 1024); var done = 0L; var last = -1
                    while (true) {
                        val n = inp.read(buf); if (n < 0) break
                        o.write(buf, 0, n); done += n
                        if (total > 0) ((done * 100) / total).toInt().coerceAtMost(100).let { if (it != last) { last = it; progress(it) } }
                    }
                    if (r.sizeBytes > 0 && done != r.sizeBytes) throw IOException("The download was cut short. Try again.")
                }
            }
        } catch (e: IOException) {
            out.delete()
            throw if (e.message?.let { it.startsWith("The download") } == true) e else IOException("The download stopped. Check the internet connection and try again.")
        } finally { conn.disconnect() }
        return out
    }
}
