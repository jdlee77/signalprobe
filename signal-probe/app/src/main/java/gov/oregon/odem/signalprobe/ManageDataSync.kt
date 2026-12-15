package gov.oregon.odem.signalprobe

import android.app.Activity
import android.app.AlertDialog
import android.content.Intent
import android.graphics.Color
import android.graphics.Typeface
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.text.InputType
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import java.io.File

/**
 * The drive test lead's controls for the Data Sync folder (the TAK mission), from the TAK window:
 * create it, see what is in it and how full it is, clean up Live Feed items, back it up, and delete it.
 * Only the phone holding the folder's owner key manages it (plan "Data Sync control", Dec 15, 2026).
 */
class ManageDataSync(private val a: Activity, private val takDir: File, private val config: TakConfig) {
    private val ui = Handler(Looper.getMainLooper())
    private val name get() = config.mission
    private fun mission() = TakMission(takDir, config, name)

    /** Works out where this phone stands with the folder, then shows the right screen. */
    fun open() {
        background("Checking the $name folder…", {
            val m = mission()
            when {
                m.currentChannels() == null -> Standing.MISSING
                m.isOwner || m.adoptOwnerRole() -> Standing.OWNER
                else -> Standing.MEMBER
            }
        }) { standing ->
            when (standing) {
                Standing.MISSING -> offerCreate()
                Standing.OWNER -> showOwner()
                Standing.MEMBER -> explainNotOwner()
            }
        }
    }

    private enum class Standing { MISSING, OWNER, MEMBER }

    private fun offerCreate() {
        AlertDialog.Builder(a).setTitle("Create the $name folder?")
            .setMessage("There is no $name folder in Data Sync on this server yet. Create it from this phone and this phone becomes its owner: " +
                "it can see what's in it, clean it up, back it up and delete it. Drivers' phones join it as members." +
                (config.channel?.let { "\n\nIt will be made in channel $it, so only people in that channel see it." }
                    ?: "\n\nNo channel is picked, so it will be made in all of this account's channels."))
            .setPositiveButton("Create") { _, _ ->
                background("Creating the $name folder…", { mission().create() }) { showOwner() }
            }
            .setNegativeButton("Cancel", null).show()
    }

    private fun explainNotOwner() {
        AlertDialog.Builder(a).setTitle("This phone doesn't own $name")
            .setMessage("Only the phone that owns a Data Sync folder can manage it. $name was made by another phone, or by an older version of " +
                "Signal Probe that didn't keep the owner key. Two ways forward:\n\n" +
                "1. Start a fresh folder from this phone: back up $name first, then type a new folder name in the TAK window and tap " +
                "Manage Data Sync folder again to create it. Drivers then switch to the new name.\n\n" +
                "2. Ask your TAK admin to make this phone an owner of $name. This phone's ID is ${TakSetup.clientUid(takDir)}. " +
                "Then tap Manage Data Sync folder again.")
            .setPositiveButton("Back up $name") { _, _ -> backup(then = null) }
            .setNegativeButton("Close", null).show()
    }

    private fun showOwner() {
        background("Reading the $name folder…", { mission().info() }) { info -> ownerScreen(info) }
    }

    private fun ownerScreen(info: MissionInfo) {
        val body = LinearLayout(a).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(24), dp(8), dp(24), 0) }
        fun text(t: String, size: Float = 15f, bold: Boolean = false, color: Int? = null) = TextView(a).apply {
            text = t; textSize = size; setLineSpacing(0f, 1.15f)
            if (bold) setTypeface(typeface, Typeface.BOLD)
            color?.let { setTextColor(it) }
        }
        val pct = info.percentFull
        body.addView(text("Channel: ${info.channels.joinToString(", ").ifEmpty { "not given" }}\n" +
            "${info.files.size} ${if (info.files.size == 1) "drive" else "drives"} · ${info.liveItems.size} live items · " +
            "${info.items.size - info.liveItems.size} other points"))
        body.addView(text("$pct% full", 18f, bold = true,
            color = Color.parseColor(if (pct >= MissionInfo.WARN_AT[1]) "#D32F2F" else if (pct >= MissionInfo.WARN_AT[0]) "#E65100" else "#2E7D32")), spaced(12))
        body.addView(text("A TAK server usually stops adding to a folder at ${MissionInfo.UID_LIMIT} points or ${MissionInfo.FILE_LIMIT} files, " +
            "without saying so.", 13f).apply { alpha = 0.7f })
        MissionInfo.fullWarning(pct)?.let { body.addView(text(it, 14f, bold = true, color = Color.parseColor("#D32F2F")), spaced(8)) }

        body.addView(text("DRIVES IN THE FOLDER", 12f, bold = true).apply { alpha = 0.6f; letterSpacing = 0.08f }, spaced(20))
        val drives = info.files.sortedByDescending { it.name }
        body.addView(text(if (drives.isEmpty()) "None yet." else drives.joinToString("\n") { f ->
            "• ${f.name.removeSuffix(".zip")}  (${size(f.sizeBytes)})"
        }, 14f), spaced(4))

        lateinit var d: AlertDialog
        fun button(label: String, onClick: () -> Unit) = Button(a).apply { text = label; setOnClickListener { d.dismiss(); onClick() } }
        body.addView(button("Clean up live items (${info.liveItems.size})") { cleanUp(info) }, spaced(20))
        body.addView(button("Back up the folder") { backup(then = null) })
        body.addView(button("Delete the folder…") { confirmDelete() })
        d = AlertDialog.Builder(a).setTitle("Manage $name")
            .setView(ScrollView(a).apply { addView(body) })
            .setNegativeButton("Close", null).create()
        d.show()
    }

    private fun cleanUp(info: MissionInfo) {
        val now = System.currentTimeMillis()
        val week = LiveFeed.KEEP_CHOICES_MIN.max() * 60_000L
        val old = info.liveItemsOlderThan(now, week)
        val all = info.liveItems
        if (all.isEmpty()) { toast("No live items in the $name folder."); return }
        AlertDialog.Builder(a).setTitle("Clean up live items")
            .setMessage("Live items are the moving dots, coverage lines and problem points the Live Feed adds while people drive. " +
                "Each finished drive replaces its own, but some get left behind (a phone that never posted its drive, or older versions).\n\n" +
                "${old.size} of ${all.size} were added more than 7 days ago, longer than any driver can choose to keep the line. " +
                "Taking an item out of the folder doesn't change the finished drives.")
            .setPositiveButton("Older than 7 days (${old.size})") { _, _ -> remove(old.map { it.uid }) }
            .setNeutralButton("All (${all.size})") { _, _ -> remove(all.map { it.uid }) }
            .setNegativeButton("Cancel", null).show()
    }

    private fun remove(uids: List<String>) {
        if (uids.isEmpty()) { toast("Nothing to clean up."); return }
        background("Taking ${uids.size} live items out of the $name folder…", { mission().removeItems(uids) }) { n ->
            toast("Took $n live items out of the $name folder.")
            showOwner()
        }
    }

    /** Saves the whole folder as one zip in Downloads/SignalProbe, then [then] (or the share menu). */
    private fun backup(then: (() -> Unit)?) {
        val file = MissionInfo.backupName(name, System.currentTimeMillis())
        background("Backing up the $name folder…", {
            val bytes = mission().archive()
            Downloads.save(a, file, "application/zip") { it.write(bytes) }
                ?: throw TakSetupException("The backup couldn't be saved in Downloads/SignalProbe.")
        }) { uri ->
            if (then != null) then()
            else {
                toast("Backup saved: Downloads/SignalProbe/$file")
                share(uri, file)
            }
        }
    }

    private fun share(uri: Uri, file: String) {
        a.startActivity(Intent.createChooser(Intent(Intent.ACTION_SEND).apply {
            type = "application/zip"
            putExtra(Intent.EXTRA_STREAM, uri)
            putExtra(Intent.EXTRA_SUBJECT, "Signal Probe Data Sync backup: $file")
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }, "Send the backup"))
    }

    private fun confirmDelete() {
        val typed = EditText(a).apply {
            hint = name; setSingleLine(); inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
        }
        val body = LinearLayout(a).apply {
            orientation = LinearLayout.VERTICAL; setPadding(dp(24), dp(8), dp(24), 0)
            addView(TextView(a).apply {
                textSize = 15f; setLineSpacing(0f, 1.15f)
                text = "The $name folder leaves Data Sync for everyone in it. Drivers can't send to it until a new one is made.\n\n" +
                    "First a backup of everything in it is saved to Downloads/SignalProbe on this phone. The TAK server also keeps its " +
                    "own copy and the files, so a TAK admin can bring it back.\n\nType the folder's name to delete it:"
            })
            addView(typed, spaced(8))
        }
        val d = AlertDialog.Builder(a).setTitle("Delete $name?")
            .setView(body)
            .setPositiveButton("Back up and delete", null)
            .setNegativeButton("Cancel", null).create()
        d.setOnShowListener {
            val go = d.getButton(AlertDialog.BUTTON_POSITIVE)
            go.isEnabled = false
            typed.addTextChangedListener(object : android.text.TextWatcher {
                override fun beforeTextChanged(s: CharSequence?, st: Int, c: Int, n: Int) {}
                override fun onTextChanged(s: CharSequence?, st: Int, b: Int, c: Int) {}
                override fun afterTextChanged(e: android.text.Editable?) { go.isEnabled = typed.text.toString().trim() == name }
            })
            go.setOnClickListener {
                d.dismiss()
                val file = MissionInfo.backupName(name, System.currentTimeMillis())
                backup(then = {
                    background("Deleting the $name folder…", { mission().delete() }) {
                        AlertDialog.Builder(a).setTitle("$name deleted")
                            .setMessage("The backup is in Downloads/SignalProbe/$file. To keep collecting, create a new folder: type its name in the TAK window and tap Manage Data Sync folder.")
                            .setPositiveButton("OK", null).show()
                    }
                })
            }
        }
        d.show()
    }

    private fun <T> background(note: String, work: () -> T, done: (T) -> Unit) {
        val wait = AlertDialog.Builder(a).setMessage(note).setCancelable(false).show()
        Thread {
            val result = runCatching(work)
            ui.post {
                wait.dismiss()
                result.onSuccess(done).onFailure { e ->
                    AlertDialog.Builder(a).setTitle("Data Sync")
                        .setMessage(if (e is TakSetupException) e.message else "Something went wrong: ${e.javaClass.simpleName}")
                        .setPositiveButton("OK", null).show()
                }
            }
        }.start()
    }

    private fun toast(t: String) = Toast.makeText(a, t, Toast.LENGTH_LONG).show()
    private fun dp(v: Int) = (v * a.resources.displayMetrics.density).toInt()
    private fun spaced(topDp: Int) = LinearLayout.LayoutParams(
        LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT,
    ).apply { topMargin = dp(topDp) }

    private fun size(bytes: Long) = when {
        bytes >= 1_048_576 -> "%.1f MB".format(bytes / 1_048_576.0)
        else -> "${(bytes + 1023) / 1024} KB"
    }
}
