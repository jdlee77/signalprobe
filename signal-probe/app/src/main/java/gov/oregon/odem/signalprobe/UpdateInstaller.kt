package gov.oregon.odem.signalprobe

import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageInstaller
import android.content.pm.PackageManager
import android.widget.Toast
import java.io.File
import java.security.MessageDigest

/**
 * Installs a downloaded update with Android's package installer. Android asks the person to confirm,
 * and installs it only if it is signed with the same key as this copy of the app.
 */
object UpdateInstaller {
    private const val ACTION_STATUS = "gov.oregon.odem.signalprobe.UPDATE_STATUS"

    /** Why a downloaded file can't update this app, in plain words, or null when it can. */
    fun problem(ctx: Context, apk: File): String? {
        val pm = ctx.packageManager
        val info = pm.getPackageArchiveInfo(apk.path, PackageManager.GET_SIGNING_CERTIFICATES)
            ?: return "The downloaded file is not a working app. Try again."
        if (info.packageName != ctx.packageName) return "The downloaded file is a different app (${info.packageName})."
        val mine = pm.getPackageInfo(ctx.packageName, PackageManager.GET_SIGNING_CERTIFICATES)
        if (info.longVersionCode <= mine.longVersionCode) return "The download is not newer than this copy of Signal Probe."
        fun keys(signers: Array<android.content.pm.Signature>?) =
            signers.orEmpty().map { MessageDigest.getInstance("SHA-256").digest(it.toByteArray()).joinToString("") { b -> "%02x".format(b) } }.toSet()
        val theirs = keys(info.signingInfo?.apkContentsSigners)
        val ours = keys(mine.signingInfo?.apkContentsSigners)
        if (theirs.isEmpty() || theirs != ours) return "This update was signed with a different key than the Signal Probe on this phone, " +
            "so Android won't install it over this copy. Export any drives you need, uninstall Signal Probe, then install the update " +
            "from the Releases page. Your TAK setup will need to be scanned again."
        return null
    }

    fun install(ctx: Context, apk: File) {
        val installer = ctx.packageManager.packageInstaller
        val params = PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL).apply { setAppPackageName(ctx.packageName) }
        val id = installer.createSession(params)
        installer.openSession(id).use { session ->
            session.openWrite("update.apk", 0, apk.length()).use { out -> apk.inputStream().use { it.copyTo(out) }; session.fsync(out) }
            val intent = Intent(ctx, StatusReceiver::class.java).setAction(ACTION_STATUS)
            val pending = PendingIntent.getBroadcast(ctx, id, intent, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_MUTABLE)
            session.commit(pending.intentSender)
        }
    }

    private fun confirmIntent(intent: Intent): Intent? =
        if (android.os.Build.VERSION.SDK_INT >= 33) intent.getParcelableExtra(Intent.EXTRA_INTENT, Intent::class.java)
        else @Suppress("DEPRECATION") intent.getParcelableExtra(Intent.EXTRA_INTENT)

    /** Android's answers while installing: ask the person to confirm, or say why it failed. */
    class StatusReceiver : BroadcastReceiver() {
        override fun onReceive(ctx: Context, intent: Intent) {
            when (intent.getIntExtra(PackageInstaller.EXTRA_STATUS, PackageInstaller.STATUS_FAILURE)) {
                PackageInstaller.STATUS_PENDING_USER_ACTION ->
                    confirmIntent(intent)?.let { ctx.startActivity(it.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
                PackageInstaller.STATUS_SUCCESS -> Unit   // Android restarts the app as the new version
                PackageInstaller.STATUS_FAILURE_ABORTED -> Toast.makeText(ctx, "Update cancelled.", Toast.LENGTH_SHORT).show()
                PackageInstaller.STATUS_FAILURE_CONFLICT, PackageInstaller.STATUS_FAILURE_INCOMPATIBLE ->
                    Toast.makeText(ctx, "Android could not install the update over this copy (signed with a different key?).", Toast.LENGTH_LONG).show()
                PackageInstaller.STATUS_FAILURE_STORAGE -> Toast.makeText(ctx, "Not enough storage to install the update.", Toast.LENGTH_LONG).show()
                else -> Toast.makeText(ctx, "The update did not install: " + (intent.getStringExtra(PackageInstaller.EXTRA_STATUS_MESSAGE) ?: "unknown reason"), Toast.LENGTH_LONG).show()
            }
        }
    }
}
