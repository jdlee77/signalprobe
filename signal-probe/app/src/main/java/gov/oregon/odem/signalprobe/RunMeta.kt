package gov.oregon.odem.signalprobe

import org.json.JSONObject
import java.io.File

/**
 * A recording's label and summary, kept in meta.json beside its data. Older recordings have no
 * meta.json; they get a name from their start time and their length is counted from ticks.jsonl.
 */
data class RunMeta(
    val name: String?,          // what the driver called it, e.g. "Hwy 20 Sweet Home to Sisters"
    val durationSec: Int? = null,
    val placement: String? = null,   // PhonePlacement.label, chosen at Start; null on older drives
) {
    fun save(runDir: File) {
        File(runDir, FILE).writeText(JSONObject()
            .put("name", name ?: JSONObject.NULL)
            .put("durationSec", durationSec ?: JSONObject.NULL)
            .put("placement", placement ?: JSONObject.NULL)
            .toString(2))
    }

    companion object {
        const val FILE = "meta.json"

        fun load(runDir: File): RunMeta {
            val f = File(runDir, FILE)
            if (!f.exists()) return RunMeta(null)
            return try {
                val o = JSONObject(f.readText())
                RunMeta(
                    name = o.optString("name").takeIf { !o.isNull("name") && it.isNotBlank() },
                    durationSec = if (o.isNull("durationSec")) null else o.optInt("durationSec"),
                    placement = o.optString("placement").takeIf { !o.isNull("placement") && it.isNotBlank() },
                )
            } catch (_: Exception) { RunMeta(null) }
        }

        /** The name to show: the driver's label, or "Drive Thu Dec 3, 7:00 PM". */
        fun displayName(runDir: File): String = DriveNames.displayName(load(runDir).name, runDir.name)

        fun startedText(runDir: File): String = DriveNames.startedText(runDir.name)

        /** Length in seconds: from meta.json, else one tick per second in ticks.jsonl. */
        fun durationSec(runDir: File): Int = load(runDir).durationSec
            ?: File(runDir, "ticks.jsonl").takeIf { it.exists() }?.useLines { it.count() } ?: 0

        /** File-name-safe version of a label: "Hwy 20 / Sweet Home" -> "Hwy-20-Sweet-Home". */
        fun safe(s: String) = DriveNames.safe(s)
    }
}
