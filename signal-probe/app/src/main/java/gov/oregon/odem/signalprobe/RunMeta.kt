package gov.oregon.odem.signalprobe

import org.json.JSONObject
import java.io.File
import java.text.SimpleDateFormat
import java.util.Locale

/**
 * A recording's label and summary, kept in meta.json beside its data. Older recordings have no
 * meta.json; they get a name from their start time and their length is counted from ticks.jsonl.
 */
data class RunMeta(
    val name: String?,          // what the driver called it, e.g. "Hwy 20 Sweet Home to Sisters"
    val durationSec: Int? = null,
) {
    fun save(runDir: File) {
        File(runDir, FILE).writeText(JSONObject()
            .put("name", name ?: JSONObject.NULL)
            .put("durationSec", durationSec ?: JSONObject.NULL)
            .toString(2))
    }

    companion object {
        const val FILE = "meta.json"
        private val folderFmt get() = SimpleDateFormat("yyyyMMdd-HHmmss", Locale.US)

        fun load(runDir: File): RunMeta {
            val f = File(runDir, FILE)
            if (!f.exists()) return RunMeta(null)
            return try {
                val o = JSONObject(f.readText())
                RunMeta(
                    name = o.optString("name").takeIf { !o.isNull("name") && it.isNotBlank() },
                    durationSec = if (o.isNull("durationSec")) null else o.optInt("durationSec"),
                )
            } catch (_: Exception) { RunMeta(null) }
        }

        /** The name to show: the driver's label, or "Drive Thu Dec 3, 7:00 PM". */
        fun displayName(runDir: File): String = load(runDir).name ?: "Drive ${startedText(runDir)}"

        fun startedText(runDir: File): String = try {
            folderFmt.parse(runDir.name)?.let { SimpleDateFormat("EEE MMM d, h:mm a", Locale.US).format(it) } ?: runDir.name
        } catch (_: Exception) { runDir.name }

        /** Length in seconds: from meta.json, else one tick per second in ticks.jsonl. */
        fun durationSec(runDir: File): Int = load(runDir).durationSec
            ?: File(runDir, "ticks.jsonl").takeIf { it.exists() }?.useLines { it.count() } ?: 0

        /** File-name-safe version of a label: "Hwy 20 / Sweet Home" -> "Hwy-20-Sweet-Home". */
        fun safe(s: String) = s.replace(Regex("[^A-Za-z0-9]+"), "-").trim('-').take(60)
    }
}
