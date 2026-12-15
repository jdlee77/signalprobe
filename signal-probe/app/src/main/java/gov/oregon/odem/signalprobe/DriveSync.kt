package gov.oregon.odem.signalprobe

import android.content.Context
import org.json.JSONObject
import java.io.File
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Posts a whole Drive to the TAK mission: its TAK data package (every Map Layer, the same file as
 * "Export: TAK data package") goes into Data Sync as one item that never fades. A Drive sent again
 * replaces its earlier copy. A Drive that stopped without signal waits and is sent when the phone
 * can reach the server. Blocking: call from a background thread.
 */
object DriveSync {
    /** In a Drive's folder: waiting to be posted. */
    private const val PENDING = "tak-sync-pending"
    /** In a Drive's folder: what was posted, so a re-send replaces it. */
    private const val SENT = "tak-sync.json"
    /** In a Drive's folder: the Live Feed's random id for this Drive, so its live items can be found in the mission. */
    const val LIVE = "tak-live.json"
    private val busy = AtomicBoolean(false)

    /** @param liveRemoved the Drive's Live Feed items taken out of the mission, now that the whole Drive is in it */
    /** @param percentFull how full the mission is, only on the phone that owns it (else null) */
    class Result(val name: String, val replaced: Boolean, val liveRemoved: Int = 0, val percentFull: Int? = null)

    /** The Live Feed's id for a Drive, or null if the Live Feed was off (or the Drive is older than app 0.21.0). */
    fun liveDriveId(runDir: File): String? = File(runDir, LIVE).takeIf { it.exists() }?.let {
        try { JSONObject(it.readText()).optString("driveId").ifEmpty { null } } catch (_: Exception) { null }
    }

    /** Records the Live Feed's id for a Drive at Start. */
    fun saveLiveDriveId(runDir: File, driveId: String, mission: String) {
        File(runDir, LIVE).writeText(JSONObject().put("driveId", driveId).put("mission", mission).toString())
    }

    fun queue(runDir: File) { File(runDir, PENDING).writeText("") }
    fun isPending(runDir: File) = File(runDir, PENDING).exists()
    fun sentHash(runDir: File): String? = File(runDir, SENT).takeIf { it.exists() }?.let {
        try { JSONObject(it.readText()).optString("hash").ifEmpty { null } } catch (_: Exception) { null }
    }

    /** Sends one Drive now. Throws [TakSetupException] with a plain reason when it can't. */
    fun send(ctx: Context, runDir: File, config: TakConfig): Result {
        val takDir = File(ctx.filesDir, "tak")
        val out = File(ctx.cacheDir, "tak-sync").apply { deleteRecursively(); mkdirs() }
        return send(runDir, takDir, config, out)
    }

    internal fun send(runDir: File, takDir: File, config: TakConfig, workDir: File): Result {
        val export = TakPackageExport.export(runDir, workDir)
        val file = export.files.firstOrNull()
            ?: throw TakSetupException("This drive has no GPS positions, so there is no map to send.")
        val mission = TakMission(takDir, config, config.mission)
        val old = sentHash(runDir)
        val hash = mission.addFile(file.name, file.readBytes(), DriveNames.keywords(runDir.name, export.counties))
        val replaced = old != null && old != hash
        if (replaced) try { mission.removeFile(old!!) } catch (_: TakSetupException) { /* the new copy is in; an old one left over is harmless */ }
        File(runDir, SENT).writeText(JSONObject().put("hash", hash).put("mission", config.mission)
            .put("file", file.name).put("sentAt", System.currentTimeMillis()).toString())
        File(runDir, PENDING).delete()
        // The finished file replaces the Drive's live items, which would otherwise fill the mission.
        val info = try { mission.info() } catch (_: TakSetupException) { null }
        val removed = try { info?.let { removeLiveItems(mission, runDir, it) } ?: 0 } catch (_: TakSetupException) { 0 }
        val full = if (mission.isOwner && info != null) MissionInfo.percentFull(info.items.size - removed, info.files.size) else null
        return Result(RunMeta.displayName(runDir), replaced, removed, full)
    }

    /** Takes this Drive's Live Feed items out of the mission; the lead's cleanup catches any left over. */
    internal fun removeLiveItems(mission: TakMission, runDir: File, info: MissionInfo): Int {
        val id = liveDriveId(runDir) ?: return 0
        return mission.removeItems(info.items.map { it.uid }.filter { it.startsWith("signalprobe-$id-") })
    }

    /** Takes a Drive's finished file out of the mission ("Remove from TAK folder"). The server keeps the file itself. */
    fun remove(ctx: Context, runDir: File, config: TakConfig) = remove(runDir, File(ctx.filesDir, "tak"), config)

    internal fun remove(runDir: File, takDir: File, config: TakConfig) {
        val hash = sentHash(runDir) ?: return
        val sent = try { JSONObject(File(runDir, SENT).readText()) } catch (_: Exception) { JSONObject() }
        TakMission(takDir, config, sent.optString("mission").ifEmpty { config.mission }).removeFile(hash)
        File(runDir, SENT).delete()
        File(runDir, PENDING).delete()
    }

    /** Tries every Drive waiting to be posted; a failure leaves it waiting for the next try. */
    fun sendPending(ctx: Context) {
        if (!busy.compareAndSet(false, true)) return
        try {
            val config = TakSetup.load(File(ctx.filesDir, "tak"))?.takeIf { it.ready } ?: return
            val runs = File(ctx.getExternalFilesDir(null), "runs").listFiles()?.filter { isPending(it) }.orEmpty()
            for (dir in runs) {
                if (ProbeState.running && ProbeState.runDir == dir) continue
                try { send(ctx, dir, config) } catch (_: Exception) { return }   // no signal or refused: try again later
            }
        } finally { busy.set(false) }
    }
}
