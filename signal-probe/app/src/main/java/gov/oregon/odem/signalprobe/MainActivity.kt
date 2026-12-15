package gov.oregon.odem.signalprobe

import android.Manifest
import android.app.Activity
import android.app.AlertDialog
import android.app.UiModeManager
import android.content.ActivityNotFoundException
import android.content.Intent
import android.content.pm.PackageManager
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.RippleDrawable
import android.net.Uri
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.text.InputType
import android.text.SpannableStringBuilder
import android.text.Spanned
import android.text.style.RelativeSizeSpan
import android.text.style.StyleSpan
import android.text.style.UnderlineSpan
import android.view.Gravity
import android.view.View
import android.view.WindowInsets
import android.view.WindowManager
import android.widget.Button
import android.widget.EditText
import android.widget.AdapterView
import android.widget.LinearLayout
import android.widget.RadioButton
import android.widget.RadioGroup
import android.widget.ArrayAdapter
import android.widget.ScrollView
import android.widget.Spinner
import android.widget.Switch
import android.widget.TextView
import android.widget.Toast
import java.io.File

/**
 * One screen, top to bottom:
 *   header (title, About, Settings) · one large Start/Stop button · live status card · every saved recording · credit line.
 * Start asks for an optional drive name. Tapping a recording offers its exports, Rename, and Delete.
 */
class MainActivity : Activity() {

    private val ui = Handler(Looper.getMainLooper())
    private lateinit var recordBtn: Button
    /** "Test here": a Spot Test, shown while recording with speed tests on. */
    private lateinit var testHereBtn: Button
    private var spotDialog: AlertDialog? = null
    private lateinit var statusCard: TextView
    private lateinit var recordingsList: LinearLayout
    /** Name typed at Start, held while Android asks for permissions. */
    private var pendingName: String? = null
    /** Live Feed interval chosen at Start (0 = off). */
    private var pendingLive = 0
    private var pendingKeepMin = LiveFeed.DEFAULT_KEEP_MIN
    private var pendingPlacement: String? = null
    /** Data Budget chosen at Start in MB (0 = speed tests off). */
    private var pendingSpeedMb = 0
    private var shownRunning: Boolean? = null

    private val needed = buildList {
        add(Manifest.permission.ACCESS_FINE_LOCATION)
        add(Manifest.permission.ACCESS_COARSE_LOCATION)
        add(Manifest.permission.READ_PHONE_STATE)
        if (android.os.Build.VERSION.SDK_INT >= 33) add(Manifest.permission.POST_NOTIFICATIONS)
    }.toTypedArray()

    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        val header = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            addView(LinearLayout(this@MainActivity).apply {
                orientation = LinearLayout.VERTICAL
                addView(TextView(this@MainActivity).apply {
                    text = "Signal Probe"; textSize = 24f; setTypeface(typeface, Typeface.BOLD)
                })
                addView(TextView(this@MainActivity).apply {
                    text = "Test build ${packageManager.getPackageInfo(packageName, 0).versionName}"
                    textSize = 13f; alpha = 0.65f
                })
            }, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
            addView(Button(this@MainActivity, null, android.R.attr.borderlessButtonStyle).apply {
                text = "About"; setOnClickListener { showAbout() }
            })
            addView(Button(this@MainActivity, null, android.R.attr.borderlessButtonStyle).apply {
                text = "TAK"; setOnClickListener { showTak() }
            })
            addView(Button(this@MainActivity, null, android.R.attr.borderlessButtonStyle).apply {
                text = "Settings"; setOnClickListener { showSettings() }
            })
        }

        recordBtn = Button(this).apply {
            textSize = 18f
            setTextColor(Color.WHITE)
            setTypeface(typeface, Typeface.BOLD)
            isAllCaps = false
            minHeight = dp(64)
            stateListAnimator = null
            setOnClickListener { if (ProbeState.running) ProbeService.stop(this@MainActivity) else askNameThenStart() }
        }

        testHereBtn = Button(this).apply {
            text = "Test here (speed test)"
            textSize = 16f
            isAllCaps = false
            minHeight = dp(52)
            visibility = View.GONE
            setOnClickListener { askSpotTest() }
        }

        statusCard = TextView(this).apply {
            textSize = 15f
            setLineSpacing(0f, 1.15f)
            setPadding(dp(16), dp(14), dp(16), dp(14))
            background = GradientDrawable().apply { cornerRadius = dp(12).toFloat(); setColor(0x1F808080) }
        }

        recordingsList = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }

        val column = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), dp(12), dp(20), dp(24))
            addView(header)
            addView(recordBtn, spaced(20))
            addView(testHereBtn, spaced(10))
            addView(sectionLabel("LIVE STATUS"), spaced(24))
            addView(statusCard, spaced(8))
            addView(sectionLabel("RECORDINGS · tap one to export, rename, or delete"), spaced(24))
            addView(recordingsList, spaced(8))
            addView(creditLine(), spaced(32))
        }
        val root = ScrollView(this).apply { addView(column) }
        // Android 15+ draws apps edge to edge: keep content clear of the status and navigation bars.
        root.setOnApplyWindowInsetsListener { v, insets ->
            val bars = insets.getInsets(WindowInsets.Type.systemBars() or WindowInsets.Type.displayCutout())
            v.setPadding(bars.left, bars.top, bars.right, bars.bottom)
            insets
        }
        setContentView(root)
    }

    private fun spaced(topDp: Int) = LinearLayout.LayoutParams(
        LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT,
    ).apply { topMargin = dp(topDp) }

    private fun sectionLabel(text: String) = TextView(this).apply {
        this.text = text; textSize = 12f; letterSpacing = 0.08f; alpha = 0.6f; setTypeface(typeface, Typeface.BOLD)
    }

    override fun onResume() {
        super.onResume()
        // Drives that stopped without signal are posted to the mission once the phone can reach the server.
        if (!ProbeState.running) Thread { DriveSync.sendPending(applicationContext) }.start()
        // A newer test build on the Releases page is offered once a day at most, never during a drive.
        if (!ProbeState.running && System.currentTimeMillis() - prefs.getLong("updateCheckedAt", 0) > Updates.AUTO_CHECK_MS) checkForUpdate(quiet = true)
        UpdateInstaller.lastFailure?.let { msg ->
            UpdateInstaller.lastFailure = null
            if (UpdateInstaller.blockedByAutoBlocker(msg)) {
                AlertDialog.Builder(this)
                    .setView(ScrollView(this).apply { addView(redWarning("Auto Blocker stopped the update", autoBlockerSteps + "\n\n($msg)")) })
                    .setPositiveButton("Open Settings") { _, _ -> openSecuritySettings() }
                    .setNegativeButton("Close", null).show()
                return@let
            }
            AlertDialog.Builder(this).setTitle("Update not installed")
                .setMessage("$msg\n\nYou can install it yourself instead: open the Releases page, download the .apk under the newest " +
                    "release, and open it. Your drives and settings stay.")
                .setPositiveButton("Open Releases page") { _, _ -> startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(Updates.RELEASES_PAGE))) }
                .setNegativeButton("Close", null).show()
        }
        // First open after an in-app update: remind to turn Auto Blocker back on.
        prefs.getString(UPDATE_FROM, null)?.let { from ->
            if (from != versionName) {
                prefs.edit().remove(UPDATE_FROM).apply()
                AlertDialog.Builder(this).setTitle("Updated to Signal Probe $versionName")
                    .setMessage("If you turned off Auto Blocker for the update, turn it back on now: Settings → Security and privacy → Auto Blocker → On.")
                    .setPositiveButton("Open Settings") { _, _ -> openSecuritySettings() }
                    .setNegativeButton("Done", null).show()
            }
        }
        applyKeepScreenOn()
        shownRunning = null
        ui.post(refresh)
    }

    override fun onPause() { ui.removeCallbacks(refresh); super.onPause() }

    private val refresh = object : Runnable {
        override fun run() {
            val running = ProbeState.running
            if (running != shownRunning) {
                shownRunning = running
                recordBtn.text = if (running) "■  Stop recording" else "●  Start recording"
                recordBtn.background = pill(if (running) RED else GREEN)
                refreshRecordings()
            }
            statusCard.text = styledStatus(ProbeState.status)
            testHereBtn.visibility = if (running && ProbeState.speedBudget != null) View.VISIBLE else View.GONE
            showSpotProgress()
            ui.postDelayed(this, 1000)
        }
    }

    /** Rounded colored button background with a touch ripple. */
    private fun pill(color: Int) = RippleDrawable(
        ColorStateList.valueOf(0x33FFFFFF),
        GradientDrawable().apply { cornerRadius = dp(14).toFloat(); setColor(color) },
        null,
    )

    /** Bold, slightly larger "SIM n · Carrier" lines; everything else plain. */
    private fun styledStatus(text: String): CharSequence {
        val sb = SpannableStringBuilder(text)
        var start = 0
        for (line in text.split("\n")) {
            if (line.startsWith("SIM ") || line.startsWith("Recording ")) {
                sb.setSpan(StyleSpan(Typeface.BOLD), start, start + line.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                if (line.startsWith("SIM ")) sb.setSpan(RelativeSizeSpan(1.1f), start, start + line.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            }
            start += line.length + 1
        }
        return sb
    }

    // ---------- Recordings list ----------

    private fun allRuns(): List<File> =
        File(getExternalFilesDir(null), "runs").listFiles()?.filter { it.isDirectory }?.sortedByDescending { it.name }.orEmpty()

    /** Rebuilds the list off the main thread (counting a long drive's seconds reads its file). */
    private fun refreshRecordings() {
        val running = ProbeState.running
        val current = ProbeState.runDir
        Thread {
            val rows = allRuns().map { dir ->
                val live = running && dir == current
                val mins = RunMeta.durationSec(dir).let { (it + 30) / 60 }
                val mb = dir.listFiles().orEmpty().sumOf { it.length() } / 1_048_576.0
                val detail = listOf(
                    RunMeta.startedText(dir),
                    if (live) "recording now" else "$mins min",
                    "%.1f MB".format(mb),
                    when {
                        live -> null
                        DriveSync.isPending(dir) -> "waiting to send to TAK"
                        DriveSync.sentHash(dir) != null -> "in TAK mission"
                        else -> null
                    },
                ).filterNotNull().joinToString(" · ")
                Triple(dir, RunMeta.displayName(dir), detail) to live
            }
            ui.post {
                recordingsList.removeAllViews()
                if (rows.isEmpty()) {
                    recordingsList.addView(TextView(this).apply { text = "No recordings yet."; alpha = 0.7f })
                }
                rows.forEach { (row, live) -> recordingsList.addView(recordingRow(row.first, row.second, row.third, live), spaced(8)) }
            }
        }.start()
    }

    private fun recordingRow(dir: File, name: String, detail: String, live: Boolean) = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        setPadding(dp(16), dp(12), dp(16), dp(12))
        background = RippleDrawable(
            ColorStateList.valueOf(0x33808080),
            GradientDrawable().apply { cornerRadius = dp(12).toFloat(); setColor(0x1F808080) },
            null,
        )
        addView(TextView(this@MainActivity).apply { text = name; textSize = 16f; setTypeface(typeface, Typeface.BOLD) })
        addView(TextView(this@MainActivity).apply { text = detail; textSize = 13f; alpha = 0.7f })
        isClickable = true
        setOnClickListener {
            if (live) Toast.makeText(this@MainActivity, "Stop recording first.", Toast.LENGTH_SHORT).show()
            else showRecordingMenu(dir)
        }
    }

    private fun showRecordingMenu(dir: File) {
        val options = listOfNotNull<Pair<String, () -> Unit>>(
            "Export: SARTopo / CalTopo map (GeoJSON)" to { exportMapPoints("GeoJSON", dir) { GeoJsonExport.export(it, File(cacheDir, "geojson")) } },
            "Export: TAK / Google Earth map (KMZ)" to { exportMapPoints("KMZ", dir) { KmzExport.export(it, File(cacheDir, "kmz")) } },
            "Export: TAK data package (all SIMs)" to { exportMapPoints("TAK data package", dir) { TakPackageExport.export(it, File(cacheDir, "tak")) } },
            "Export: raw data for analysis (ZIP)" to { shareRaw(dir) },
            "Send to TAK mission (Data Sync)" to { sendDriveToTak(dir) },
            if (DriveSync.sentHash(dir) != null) "Remove from TAK folder" to { confirmRemoveFromTak(dir) } else null,
            "Rename" to { rename(dir) },
            "Delete" to { confirmDelete(dir) },
        )
        AlertDialog.Builder(this)
            .setTitle(RunMeta.displayName(dir))
            .setItems(options.map { it.first }.toTypedArray()) { _, which -> options[which].second() }
            .setNegativeButton("Cancel", null)
            .show()
    }

    /** A driver takes one of their own drives out of the Data Sync folder (plan Dec 15, 2026). */
    private fun confirmRemoveFromTak(dir: File) {
        val c = TakSetup.load(takDir)?.takeIf { it.ready } ?: run { toast("Set up TAK first (TAK button at the top)."); return }
        AlertDialog.Builder(this)
            .setTitle("Remove from TAK folder?")
            .setMessage("\"${RunMeta.displayName(dir)}\" will leave the ${c.mission} folder in Data Sync, so people in it no longer see it there. " +
                "The drive stays on this phone, and you can send it again later.")
            .setPositiveButton("Remove") { _, _ ->
                background("Taking the drive out of the ${c.mission} folder…", { DriveSync.remove(applicationContext, dir, c) }) {
                    toast("Removed from the ${c.mission} folder.")
                    refreshRecordings()
                }
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    private fun nameField(initial: String?) = EditText(this).apply {
        hint = "e.g. Hwy 20 Sweet Home to Sisters"
        setText(initial.orEmpty())
        setSingleLine()
        inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_CAP_SENTENCES
        setSelection(text.length)
    }

    private fun padded(v: View) = LinearLayout(this).apply { setPadding(dp(24), dp(8), dp(24), 0); addView(v, spaced(0)) }

    private fun rename(dir: File) {
        val meta = RunMeta.load(dir)
        val field = nameField(meta.name)
        AlertDialog.Builder(this)
            .setTitle("Rename drive")
            .setView(padded(field))
            .setPositiveButton("Save") { _, _ ->
                meta.copy(name = field.text.toString().trim().ifEmpty { null }).save(dir)
                refreshRecordings()
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    private fun confirmDelete(dir: File) {
        AlertDialog.Builder(this)
            .setTitle("Delete \"${RunMeta.displayName(dir)}\"?")
            .setMessage("This removes the recording from the phone. Files already exported to Downloads are kept.")
            .setPositiveButton("Delete") { _, _ ->
                dir.deleteRecursively()
                if (ProbeState.runDir == dir) ProbeState.runDir = null
                refreshRecordings()
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    // ---------- Recording ----------

    /** Optional name and the phone's placement first, then permissions, then recording. */
    private fun askNameThenStart() {
        val field = nameField(null)
        // Placement is required (CONTEXT.md: Phone Placement). The last one used is picked already.
        val placements = PhonePlacement.entries
        val placementGroup = RadioGroup(this).apply {
            placements.forEachIndexed { i, p -> addView(RadioButton(this@MainActivity).apply { id = i + 1; text = p.label }) }
            PhonePlacement.of(prefs.getString("placement", null))?.let { check(it.ordinal + 1) }
        }
        val carrierRows = carrierPickers()
        val tak = TakSetup.load(takDir)?.takeIf { it.ready }
        val choices = LiveFeed.SPACINGS_M
        val liveGroup = RadioGroup(this).apply {
            orientation = RadioGroup.HORIZONTAL
            choices.forEachIndexed { i, s -> addView(RadioButton(this@MainActivity).apply { id = i + 1; text = LiveFeed.spacingLabel(s) }) }
            val saved = if (tak == null) 0 else prefs.getInt("liveSpacingM", LiveFeed.DEFAULT_SPACING_M)
            check(choices.indexOf(saved).coerceAtLeast(0) + 1)
            isEnabled = tak != null
            for (i in 0 until childCount) getChildAt(i).isEnabled = tak != null
        }
        val keepChoices = LiveFeed.KEEP_CHOICES_MIN
        val keepGroup = RadioGroup(this).apply {
            orientation = RadioGroup.HORIZONTAL
            keepChoices.forEachIndexed { i, m -> addView(RadioButton(this@MainActivity).apply { id = i + 1; text = LiveFeed.keepLabel(m) }) }
            check(keepChoices.indexOf(prefs.getInt("liveKeepMin", LiveFeed.DEFAULT_KEEP_MIN)).coerceAtLeast(0) + 1)
            for (i in 0 until childCount) getChildAt(i).isEnabled = tak != null
        }
        val keepLabel = sectionLabel("KEEP THE COVERAGE LINE ON TAK MAPS FOR")
        val liveHint = TextView(this).apply {
            textSize = 13f; alpha = 0.7f
            text = if (tak == null) "Set up TAK first (TAK button at the top) to send coverage live."
                else "Each SIM is one moving dot drawing a line colored by coverage behind it, longer each time you drive the " +
                    "distance above. Places where service dropped stay at least 12 hours. " +
                    "At Stop, the whole drive is posted to the ${tak.mission} mission in Data Sync" +
                    (tak.channel?.let { " (channel $it)" } ?: "") + ". " +
                    "Everyone in the mission can see it."
        }
        // Speed tests (docs/adr/0009): off until turned on here, with a warning and a Data Budget.
        val server = prefs.getString("speedServer", null)
        val budgets = SpeedRules.BUDGETS_MB
        val speedSwitch = Switch(this).apply {
            text = "Run speed tests (uses mobile data)"
            isChecked = server != null && prefs.getBoolean("speedOn", false)
            isEnabled = server != null
        }
        val budgetGroup = RadioGroup(this).apply {
            orientation = RadioGroup.HORIZONTAL
            budgets.forEachIndexed { i, mb -> addView(RadioButton(this@MainActivity).apply { id = i + 1; text = SpeedRules.budgetLabel(mb) }) }
            check(budgets.indexOf(prefs.getInt("speedBudgetMb", SpeedRules.DEFAULT_BUDGET_MB)).coerceAtLeast(0) + 1)
        }
        val speedHint = TextView(this).apply { textSize = 13f; alpha = 0.75f }
        val budgetLabel = sectionLabel("DATA BUDGET FOR THIS DRIVE")
        fun showSpeed() {
            val on = speedSwitch.isChecked
            budgetGroup.visibility = if (on) View.VISIBLE else View.GONE
            budgetLabel.visibility = budgetGroup.visibility
            speedHint.text = when {
                server == null -> "Set a test server first (Settings at the top)."
                !on -> "Off. Speed tests measure download, upload and delay on the data SIM."
                else -> "Speed tests use real mobile data: about 50-150 MB each on a fast connection, more on 5G. " +
                    "One runs in each new area (about 1 km), at least 2 minutes apart. They stop when this " +
                    "Data Budget is used; you're warned at 80%. Only the data SIM is tested."
            }
        }
        speedSwitch.setOnCheckedChangeListener { _, _ -> showSpeed() }
        showSpeed()
        val body = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            addView(field)
            // The name is in every shared file name (DriveNames.mapBaseName), so it must not identify anyone.
            addView(TextView(this@MainActivity).apply {
                textSize = 13f; alpha = 0.7f
                text = "This name is shared: it's part of the drive's file name on TAK. Name the route, not people or addresses."
            }, spaced(4))
            addView(sectionLabel("WHERE IS THE PHONE?"), spaced(20))
            addView(placementGroup, spaced(4))
            if (carrierRows.isNotEmpty()) {
                addView(sectionLabel("CARRIER FOR EACH SIM"), spaced(20))
                carrierRows.forEach { addView(it.view, spaced(6)) }
                addView(TextView(this@MainActivity).apply {
                    textSize = 13f; alpha = 0.7f
                    text = "Used to name the SIM on every map. Dot colors show coverage, not the carrier."
                }, spaced(4))
            }
            addView(sectionLabel("LIVE FEED TO TAK: UPDATE EVERY"), spaced(20))
            addView(liveGroup, spaced(4))
            addView(keepLabel, spaced(10))
            addView(keepGroup, spaced(4))
            addView(liveHint, spaced(4))
            addView(sectionLabel("SPEED TESTS"), spaced(20))
            addView(speedSwitch, spaced(4))
            addView(budgetLabel, spaced(10))
            addView(budgetGroup, spaced(4))
            addView(speedHint, spaced(4))
        }
        val dialog = AlertDialog.Builder(this)
            .setTitle("Name this drive")
            .setMessage("The name is optional; you can rename it later.")
            .setView(ScrollView(this).apply { addView(padded(body)) })
            .setPositiveButton("Start recording", null)
            .setNegativeButton("Cancel", null)
            .show()
        dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
            val picked = placements.getOrNull(placementGroup.checkedRadioButtonId - 1)
            if (picked == null) { toast("Choose where the phone is before starting."); return@setOnClickListener }
            val missingName = carrierRows.firstOrNull { it.typedButEmpty() }
            if (missingName != null) { toast("Type the carrier's name for ${missingName.title}, or pick one."); return@setOnClickListener }
            pendingName = field.text.toString().trim().ifEmpty { null }
            pendingPlacement = picked.label
            pendingLive = if (tak == null) 0 else choices[liveGroup.checkedRadioButtonId - 1]
            pendingKeepMin = keepChoices.getOrElse(keepGroup.checkedRadioButtonId - 1) { LiveFeed.DEFAULT_KEEP_MIN }
            val budgetMb = budgets.getOrElse(budgetGroup.checkedRadioButtonId - 1) { SpeedRules.DEFAULT_BUDGET_MB }
            pendingSpeedMb = if (server != null && speedSwitch.isChecked) budgetMb else 0
            prefs.edit().putString("placement", picked.label).apply {
                carrierRows.forEach { CarrierChoice.save(this, it.subId, it.chosen()) }
                if (tak != null) putInt("liveSpacingM", pendingLive).putInt("liveKeepMin", pendingKeepMin)
                if (server != null) putBoolean("speedOn", speedSwitch.isChecked).putInt("speedBudgetMb", budgetMb)
            }.apply()
            dialog.dismiss()
            start()
        }
    }

    /** One SIM's carrier pick list on the Start screen. */
    private class CarrierRow(val subId: Int, val title: String, val view: View, val chosen: () -> String?, val typedButEmpty: () -> Boolean)

    /**
     * A pick list per SIM: the phone's own name first, then the main carriers, then Other with a typed
     * name. Empty when the SIMs can't be read yet (phone permission not given): the phone's names are used.
     */
    private fun carrierPickers(): List<CarrierRow> {
        if (checkSelfPermission(Manifest.permission.READ_PHONE_STATE) != PackageManager.PERMISSION_GRANTED) return emptyList()
        val infos = try {
            getSystemService(android.telephony.SubscriptionManager::class.java).activeSubscriptionInfoList.orEmpty()
        } catch (_: SecurityException) { emptyList() }
        return infos.sortedBy { it.simSlotIndex }.map { info ->
            val phoneName = info.carrierName?.toString()?.takeIf { it.isNotBlank() } ?: "unknown"
            val title = "SIM ${info.simSlotIndex + 1}"
            val options = listOf("As the phone says ($phoneName)") + MapStyle.CARRIER_CHOICES + CarrierChoice.OTHER
            val saved = CarrierChoice.load(prefs, info.subscriptionId)
            val spinner = Spinner(this).apply {
                adapter = ArrayAdapter(this@MainActivity, android.R.layout.simple_spinner_dropdown_item, options)
            }
            val typed = EditText(this).apply {
                hint = "Carrier name"; setSingleLine(); inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_CAP_WORDS
            }
            when {
                saved == null -> spinner.setSelection(0)
                saved in MapStyle.CARRIER_CHOICES -> spinner.setSelection(1 + MapStyle.CARRIER_CHOICES.indexOf(saved))
                else -> { spinner.setSelection(options.size - 1); typed.setText(saved) }
            }
            fun isOther() = spinner.selectedItemPosition == options.size - 1
            typed.visibility = if (isOther()) View.VISIBLE else View.GONE
            spinner.onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
                override fun onItemSelected(parent: AdapterView<*>?, v: View?, pos: Int, id: Long) {
                    typed.visibility = if (isOther()) View.VISIBLE else View.GONE
                }
                override fun onNothingSelected(parent: AdapterView<*>?) {}
            }
            val box = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                addView(TextView(this@MainActivity).apply { text = title; textSize = 14f })
                addView(spinner)
                addView(typed)
            }
            CarrierRow(info.subscriptionId, title, box,
                chosen = {
                    val pos = spinner.selectedItemPosition
                    when {
                        pos <= 0 -> null
                        isOther() -> typed.text.toString().trim().ifEmpty { null }
                        else -> options[pos]
                    }
                },
                typedButEmpty = { isOther() && typed.text.isBlank() })
        }
    }

    private fun start() {
        val missing = needed.filter { checkSelfPermission(it) != PackageManager.PERMISSION_GRANTED }
        if (missing.isNotEmpty()) { requestPermissions(missing.toTypedArray(), 1); return }
        ProbeService.start(this, pendingName, pendingLive, pendingPlacement, pendingSpeedMb, pendingKeepMin)
        shownRunning = null
        ui.postDelayed({ refreshRecordings() }, 1500)
    }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode != 1) return   // 2 = location for the TAK test point only
        val core = listOf(Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.READ_PHONE_STATE)
        if (core.all { checkSelfPermission(it) == PackageManager.PERMISSION_GRANTED }) start()
        else Toast.makeText(this, "Signal Probe needs precise location and phone permissions to read signal.", Toast.LENGTH_LONG).show()
    }

    // ---------- Spot Test ("Test here") ----------

    private fun askSpotTest() {
        val budget = ProbeState.speedBudget ?: return
        if (ProbeState.spotRunning != null) { showSpotProgress(); return }
        if (budget.left <= 0) {
            AlertDialog.Builder(this)
                .setTitle("Data Budget spent")
                .setMessage("${budget.line()}.\n\nRaise the budget by 1 GB to run this test? Automatic tests also start again.")
                .setPositiveButton("Raise by 1 GB") { _, _ -> ProbeService.raiseBudget(this, 1000); ui.postDelayed({ askSpotTest() }, 500) }
                .setNegativeButton("Cancel", null).show()
            return
        }
        AlertDialog.Builder(this)
            .setTitle("Test here")
            .setItems(arrayOf(
                "Standard: web, email, maps (about 25 seconds)",
                "Video Uplink: sending live video, such as a drone feed (about 55 seconds)",
            )) { _, which ->
                ProbeService.spotTest(this, video = which == 1)
                ProbeState.spotRunning = if (which == 1) "Video Uplink" else "Standard"
                showSpotProgress()
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    /** Keeps the Spot Test's progress or result on screen; called every second by [refresh]. */
    private fun showSpotProgress() {
        val result = ProbeState.spotResult
        if (result != null) {
            ProbeState.spotResult = null
            spotDialog?.dismiss(); spotDialog = null
            showSpotResult(result)
            return
        }
        val running = ProbeState.spotRunning
        if (running == null) { spotDialog?.dismiss(); spotDialog = null; return }
        if (spotDialog?.isShowing == true) return
        spotDialog = AlertDialog.Builder(this)
            .setTitle("Testing here: $running")
            .setMessage("Measuring download, upload and delay on the data SIM. Keep the phone still." +
                if (running == "Video Uplink") "\n\nThe last 30 seconds send a steady upload, like a video feed." else "")
            .setCancelable(false)
            .setNegativeButton("Cancel test") { _, _ -> ProbeService.cancelSpotTest(this) }
            .show()
    }

    private fun showSpotResult(r: org.json.JSONObject) {
        fun n(k: String, unit: String) = r.optDouble(k).takeIf { !it.isNaN() }?.let { "%.1f $unit".format(it) } ?: "--"
        val v = r.optJSONObject("verdicts")
        val text = if (!r.optBoolean("connected", false)) {
            "No connection: ${r.optString("failure", "the test could not reach the server")}."
        } else buildString {
            append("Download: ${n("downMbps", "Mbps")}\nUpload: ${n("upMbps", "Mbps")}\n")
            append("Delay: ${n("latencyIdleMs", "ms")} idle, ${n("latencyLoadedMs", "ms")} while busy\n")
            if (r.has("steadyUpload")) append("Steady upload (30 s): held ${n("heldUpMbps", "Mbps")}, delay ${n("videoLatencyMs", "ms")}\n")
            append("Network: ${r.optString("network")}\n\n")
            v?.let {
                append("Standard: ${it.optString("standard")} (needs ${if (r.optString("network").startsWith("5G")) "7" else "5"} down / 1 up Mbps)\n")
                append("Video Uplink: ${it.optString("videoUplink")} (Pass: 9 Mbps held, 100 ms; Marginal: 4 Mbps)")
            }
            if (r.optBoolean("cancelled")) append("\n\nCancelled before the end: numbers cover what ran.")
            if (r.optBoolean("cutOff")) append("\n\nOne direction failed part way.")
        }
        AlertDialog.Builder(this)
            .setTitle("Speed test result")
            .setMessage(text + "\n\n" + (ProbeState.speedBudget?.line() ?: ""))
            .setPositiveButton("OK", null)
            .show()
    }

    // ---------- About ----------

    private val creditUrl = "https://jdlee77.github.io"

    /** "Created by Jon Lee", underlined, opening his GitHub page in the browser. */
    private fun creditLine() = TextView(this).apply {
        text = SpannableStringBuilder("Created by ").append("Jon Lee",
            UnderlineSpan(), Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        textSize = 13f; alpha = 0.7f
        gravity = Gravity.CENTER
        setPadding(0, dp(8), 0, dp(8))
        contentDescription = "Created by Jon Lee. Opens jdlee77.github.io"
        setOnClickListener { openCredit() }
    }

    private fun openCredit() {
        try { startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(creditUrl))) }
        catch (_: ActivityNotFoundException) { Toast.makeText(this, creditUrl, Toast.LENGTH_LONG).show() }
    }

    private fun showAbout() {
        val version = packageManager.getPackageInfo(packageName, 0).versionName
        fun para(t: String, size: Float = 15f) = TextView(this).apply { text = t; textSize = size; setLineSpacing(0f, 1.15f) }
        val body = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(24), dp(8), dp(24), 0)
            addView(para("Test build $version", 13f).apply { alpha = 0.65f })
            addView(para("Signal Probe records what this phone reports about every radio, once a second, " +
                "with GPS: cellular signal (RSRP, RSRQ, SINR), service status, network type, and satellite " +
                "direct-to-cell (such as T-Satellite)."), spaced(12))
            addView(para("It maps cellular coverage and data speed along roads for emergency responders."), spaced(10))
            addView(para("Drives stay on this phone until you export or delete them. Exports: SARTopo / " +
                "CalTopo (GeoJSON), TAK and Google Earth (KMZ), TAK data package, and raw data (ZIP)."), spaced(10))
            addView(para("Uses the H3 hexagon library by Uber (Apache 2.0 license).", 13f).apply { alpha = 0.65f }, spaced(10))
            addView(creditLine().apply { gravity = Gravity.START; alpha = 1f; textSize = 15f }, spaced(12))
        }
        AlertDialog.Builder(this)
            .setTitle("About Signal Probe")
            .setView(ScrollView(this).apply { addView(body) })
            .setPositiveButton("Close", null)
            .setNeutralButton("Check for updates") { _, _ -> checkForUpdate(quiet = false) }
            .show()
    }

    // ---------- Settings ----------

    private val prefs get() = getSharedPreferences("settings", MODE_PRIVATE)

    // ---------- TAK server setup (Live Feed) ----------

    private val takDir get() = File(filesDir, "tak")

    private fun showTak() {
        val c = TakSetup.load(takDir)
        val info = TextView(this).apply {
            textSize = 15f; setLineSpacing(0f, 1.15f)
            text = when {
                c == null -> "Not set up.\n\nScan the TAK QR code your TAK admin gave you, or import the connection package they sent (a .zip). Drivers don't need ATAK."
                !c.ready -> "Server: ${c.description} (${c.host})\n\nThis package needs the phone's TAK username and password once, to get its certificate."
                else -> "Server: ${c.description} (${c.host}:${c.port})\nAccount: ${c.account ?: "from the package"}\n\n" +
                    "Choose the Data Sync mission and the channel it's in, then tap Test connection and send test point. " +
                    "The headings turn green once a test point has reached that mission and channel."
            }
        }
        val mission = EditText(this).apply {
            setSingleLine(); setText(c?.mission ?: TakConfig.DEFAULT_MISSION); hint = "Mission name, no spaces (e.g. ${TakConfig.DEFAULT_MISSION})"
        }
        // Channel picker: the account's TAK channels, read from the server. The first entry leaves it to the server.
        val anyChannel = "All of this account's channels"
        val channelNames = mutableListOf(anyChannel)
        val channel = Spinner(this).apply { isEnabled = false; minimumHeight = dp(48) }
        // A bordered box around the list, so it reads as something to tap (the bare list was hard to see).
        val channelBox = android.widget.FrameLayout(this).apply {
            background = GradientDrawable().apply {
                cornerRadius = dp(8).toFloat(); setStroke(dp(2), Color.parseColor("#808080")); setColor(Color.TRANSPARENT)
            }
            setPadding(dp(4), dp(2), dp(4), dp(2))
            addView(channel, android.widget.FrameLayout.LayoutParams(android.widget.FrameLayout.LayoutParams.MATCH_PARENT, android.widget.FrameLayout.LayoutParams.WRAP_CONTENT))
        }
        val missionLabel = sectionLabel("DATA SYNC MISSION")
        val channelLabel = sectionLabel("CHANNEL")
        val channelNote = TextView(this).apply { textSize = 13f; alpha = 0.75f; text = "Reading the channels from the server…" }
        fun pickedChannel(): String? = channelNames.getOrNull(channel.selectedItemPosition)?.takeIf { it != anyChannel }
        lateinit var d: AlertDialog
        // The drive test lead's folder controls (plan "Data Sync control", Dec 15, 2026).
        val manage = Button(this).apply { text = "Manage Data Sync folder" }
        val scan = Button(this).apply {
            text = if (c == null) "Scan QR code" else "Scan a new QR code"
            setOnClickListener { d.dismiss(); scanTakCode() }
        }
        val body = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            addView(scan)
            addView(info, spaced(12))
            if (c != null && c.ready) {
                addView(missionLabel, spaced(16)); addView(mission, spaced(4))
                addView(channelLabel, spaced(16)); addView(channelBox, spaced(6)); addView(channelNote, spaced(4))
                addView(manage, spaced(16))
            }
        }
        d = AlertDialog.Builder(this)
            .setTitle("Connect to TAK")
            .setView(ScrollView(this).apply { addView(padded(body)) })
            .setPositiveButton(if (c == null) "Import package" else if (!c.ready) "Sign in" else "Test connection and send test point", null)
            .setNeutralButton("Close", null)
            .setNegativeButton(if (c == null) null else "Remove", null)
            .create()
        if (c != null && c.ready) Thread {
            val m = TakMission(takDir, c, c.mission)
            val result = runCatching { m.accountChannels() to m.currentChannels() }
            ui.post {
                result.onSuccess { (mine, inMission) ->
                    channelNames += mine
                    c.channel?.let { if (it !in channelNames) channelNames += it }
                    channel.adapter = channelAdapter(channelNames)
                    channel.setSelection(c.channel?.let { channelNames.indexOf(it) }?.coerceAtLeast(0) ?: 0)
                    channel.isEnabled = true
                    channelNote.text = when {
                        inMission == null -> "There is no ${c.mission} mission yet. The drive test lead creates it with Manage Data Sync folder, in the channel picked here."
                        inMission.isEmpty() -> "The ${c.mission} mission is on the server (it didn't say which channel)."
                        else -> "The ${c.mission} mission is in channel ${inMission.joinToString(", ")}. Only ATAK users in that channel see it in Data Sync. " +
                            "Picking another channel here won't move it; only its owner or a TAK admin can, or use a new mission name."
                    }
                }.onFailure { e ->
                    c.channel?.let { channelNames += it }
                    channel.adapter = channelAdapter(channelNames)
                    channel.setSelection(channelNames.size - 1)
                    channelNote.text = "Couldn't read the channels: ${(e as? TakSetupException)?.message ?: e.javaClass.simpleName}"
                }
            }
        }.start()
        fun save(): TakConfig? = c?.let { old ->
            val m = mission.text.toString().trim().ifEmpty { TakConfig.DEFAULT_MISSION }
            val ch = if (channel.isEnabled || channel.adapter != null) pickedChannel() else old.channel
            old.copy(mission = m, channel = ch).also { if (it != old) TakSetup.save(takDir, it) }
        }
        // Red until a test point has reached this mission and channel; green once it has (and back to red if either changes).
        fun paintStatus() {
            if (c == null || !c.ready) return
            val m = mission.text.toString().trim().ifEmpty { TakConfig.DEFAULT_MISSION }
            val ch = if (channel.adapter != null) pickedChannel() else c.channel
            val ok = prefs.getString(TAK_VERIFIED, null) == takVerifiedKey(c, m, ch)
            for ((label, name) in listOf(missionLabel to "DATA SYNC MISSION", channelLabel to "CHANNEL")) {
                label.text = name + if (ok) "  ✓ CONNECTED" else "  · NOT CONNECTED YET"
                label.setTextColor(Color.parseColor(if (ok) "#2E7D32" else "#D32F2F"))
                label.alpha = 1f
            }
        }
        paintStatus()
        mission.addTextChangedListener(object : android.text.TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, a: Int, b: Int, n: Int) {}
            override fun onTextChanged(s: CharSequence?, a: Int, b: Int, n: Int) {}
            override fun afterTextChanged(e: android.text.Editable?) = paintStatus()
        })
        channel.onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
            override fun onItemSelected(parent: AdapterView<*>?, v: View?, pos: Int, id: Long) = paintStatus()
            override fun onNothingSelected(parent: AdapterView<*>?) {}
        }
        manage.setOnClickListener {
            val cfg = save() ?: return@setOnClickListener
            d.dismiss()
            ManageDataSync(this, takDir, cfg).open()
        }
        d.setOnShowListener {
            d.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
                val cfg = save()
                d.dismiss()
                when {
                    cfg == null -> pickPackage()
                    !cfg.ready -> askEnrollment(cfg)
                    else -> sendTestPoint(cfg)
                }
            }
            d.getButton(AlertDialog.BUTTON_NEGATIVE)?.setOnClickListener {
                d.dismiss()
                AlertDialog.Builder(this).setTitle("Remove the TAK setup?")
                    .setMessage("This phone stops sending live coverage until TAK is set up again.")
                    .setPositiveButton("Remove") { _, _ -> TakSetup.remove(takDir); toast("TAK setup removed.") }
                    .setNegativeButton("Cancel", null).show()
            }
        }
        d.show()
    }

    /** Larger, easier-to-read text for the channel list, closed and open. */
    private fun channelAdapter(names: List<String>) =
        object : ArrayAdapter<String>(this, android.R.layout.simple_spinner_item, names) {
            override fun getView(position: Int, convertView: View?, parent: android.view.ViewGroup) =
                (super.getView(position, convertView, parent) as TextView).apply { textSize = 17f; setPadding(dp(8), dp(10), dp(8), dp(10)) }
        }.apply { setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item) }

    /** Which server, mission and channel the last successful test point reached. */
    private fun takVerifiedKey(c: TakConfig, mission: String, channel: String?) = "${c.host}:${c.port}|$mission|${channel ?: ""}"

    private fun pickPackage() {
        if (ProbeState.running) { toast("Stop recording before changing the TAK setup."); return }
        val i = Intent(Intent.ACTION_OPEN_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE).setType("*/*")
            .putExtra(Intent.EXTRA_MIME_TYPES, arrayOf("application/zip", "application/x-zip-compressed", "application/octet-stream"))
        try { startActivityForResult(i, PICK_TAK) } catch (_: ActivityNotFoundException) { toast("No file picker on this phone.") }
    }

    @Deprecated("Activity result API needs AndroidX; this app has none.")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        val uri = data?.data
        if (requestCode != PICK_TAK || resultCode != RESULT_OK || uri == null) return
        background("Reading the package…", {
            val bytes = contentResolver.openInputStream(uri)?.use { it.readBytes() } ?: throw TakSetupException("Could not read that file.")
            TakSetup.importPackage(bytes, takDir)
        }) { cfg ->
            if (cfg.ready) { toast("TAK setup imported."); showTak() } else askEnrollment(cfg)
        }
    }

    /** Asks for the TAK username and password once; [dir] is where the setup is being made. */
    private fun askEnrollment(c: TakConfig, dir: File = takDir) {
        val user = EditText(this).apply { setSingleLine(); hint = "TAK username"; c.account?.let { setText(it) } }
        val pass = EditText(this).apply {
            setSingleLine(); hint = "Password"
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
        }
        val body = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; addView(user); addView(pass, spaced(8)) }
        AlertDialog.Builder(this)
            .setTitle("Sign in to ${c.description}")
            .setMessage("Once only. The password is not stored: the server gives this phone its own certificate.")
            .setView(padded(body))
            .setPositiveButton("Sign in") { _, _ ->
                val u = user.text.toString().trim(); val p = pass.text.toString()
                signIn(c, dir, u, p)
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    private fun signIn(c: TakConfig, dir: File, user: String, password: String) {
        background("Signing in…", { TakSetup.enroll(dir, c, user, password) }) {
            if (dir != takDir) TakSetup.replace(dir, takDir)
            toast("Signed in. This phone is set up for TAK."); showTak()
        }
    }

    // ---------- TAK setup from a QR code ----------

    /** A new setup is made here and moved into place only when it works, so a cancelled scan keeps the old one. */
    private val takNewDir get() = File(filesDir, "tak-new")

    private fun scanTakCode() {
        if (ProbeState.running) { toast("Stop recording before changing the TAK setup."); return }
        val options = com.google.mlkit.vision.codescanner.GmsBarcodeScannerOptions.Builder()
            .setBarcodeFormats(com.google.mlkit.vision.barcode.common.Barcode.FORMAT_QR_CODE).build()
        com.google.mlkit.vision.codescanner.GmsBarcodeScanning.getClient(this, options).startScan()
            .addOnSuccessListener { handleTakCode(TakQr.parse(it.rawValue)) }
            .addOnFailureListener { e ->
                AlertDialog.Builder(this).setTitle("Couldn't start the QR scanner")
                    .setMessage("The scanner is part of Google Play services and downloads once, the first time. Check the phone's connection and try again, or import the connection package instead.\n\n(${e.message ?: e.javaClass.simpleName})")
                    .setPositiveButton("OK", null).show()
            }
    }

    private fun handleTakCode(code: TakCode) {
        val replaces = if (TakSetup.load(takDir) != null) "\n\nThis replaces the current TAK setup." else ""
        fun ask(title: String, message: String, yes: String, go: () -> Unit) = AlertDialog.Builder(this).setTitle(title)
            .setMessage(message + replaces).setPositiveButton(yes) { _, _ -> go() }.setNegativeButton("Cancel", null).show()
        when (code) {
            is TakCode.Unusable -> AlertDialog.Builder(this).setTitle("Can't use this code").setMessage(code.reason).setPositiveButton("OK", null).show()
            is TakCode.AtakSettings -> AlertDialog.Builder(this).setTitle("ATAK settings code")
                .setMessage("This code only changes ATAK's own settings (such as team color). Signal Probe doesn't need it. Ask your TAK admin for the server setup code.")
                .setPositiveButton("OK", null).show()
            is TakCode.SignIn -> ask("Connect to ${code.host}?",
                "Server: ${code.host} (port ${code.port})" + (code.username?.let { "\nAccount: $it" } ?: ""), "Connect") {
                setUpServer(code.host, code.port, code.protocol, code.host, code.username) { cfg, dir ->
                    if (code.username != null && code.token != null) signIn(cfg, dir, code.username, code.token)
                    else askEnrollment(cfg, dir)
                }
            }
            is TakCode.Server -> ask("Connect to ${code.description}?", "Server: ${code.host} (port ${code.port})", "Connect") {
                setUpServer(code.host, code.port, code.protocol, code.description, null) { cfg, dir -> askEnrollment(cfg, dir) }
            }
            is TakCode.Package -> {
                val u = java.net.URI(code.url)
                ask("Download the TAK setup?", "Download the connection package from ${u.host}?", "Download") {
                    val port = if (u.port > 0) u.port else 443
                    background("Checking the server…", { TakSetup.serverCertificate(u.host, port) }) { cert ->
                        confirmServer(cert, u.host) {
                            background("Downloading the package…", { TakSetup.importPackage(TakSetup.download(code.url, cert), takNewDir) }) { cfg ->
                                if (cfg.ready) { TakSetup.replace(takNewDir, takDir); toast("TAK setup imported."); showTak() }
                                else askEnrollment(cfg, takNewDir)
                            }
                        }
                    }
                }
            }
        }
    }

    /**
     * Makes a setup for a server named by a QR code. An encrypted server's certificate is checked first
     * (on its sign-in port): a server the phone doesn't trust on its own needs the person to confirm it.
     */
    private fun setUpServer(host: String, port: Int, protocol: String, description: String, user: String?, then: (TakConfig, File) -> Unit) {
        val cfg = TakSetup.fromCode(takNewDir, host, port, protocol, description, user)
        if (protocol == "tcp") {
            TakSetup.replace(takNewDir, takDir)
            toast("TAK setup saved. This server is unencrypted (TCP), for lab servers only."); showTak(); return
        }
        background("Checking the server…", { TakSetup.serverCertificate(host, cfg.enrollPort) }) { cert ->
            confirmServer(cert, host) {
                then(if (cert.trusted) cfg else TakSetup.trustServer(takNewDir, cfg, cert), takNewDir)
            }
        }
    }

    /** Asks the person to confirm a certificate the phone doesn't trust on its own; runs [go] when trusted. */
    private fun confirmServer(cert: TakSetup.ServerCert, host: String, go: () -> Unit) {
        if (cert.trusted) { go(); return }
        val fp = TextView(this).apply {
            text = cert.fingerprint; typeface = Typeface.MONOSPACE; textSize = 13f; setTextIsSelectable(true)
        }
        val body = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            addView(TextView(this@MainActivity).apply {
                textSize = 15f; setLineSpacing(0f, 1.15f)
                text = "This phone doesn't recognize the server's certificate. That's normal for a TAK server that makes its own.\n\n" +
                    "Server: $host\nCertificate: ${cert.name}\n\nFingerprint (SHA-256):"
            })
            addView(fp, spaced(6))
            addView(TextView(this@MainActivity).apply {
                textSize = 15f; setLineSpacing(0f, 1.15f)
                text = "Only tap Trust if your TAK admin confirms this fingerprint. Nothing has been sent to the server yet."
            }, spaced(12))
        }
        AlertDialog.Builder(this).setTitle("Trust this TAK server?")
            .setView(padded(ScrollView(this).apply { addView(body) }))
            .setPositiveButton("Trust") { _, _ -> go() }
            .setNegativeButton("Cancel", null).show()
    }

    @android.annotation.SuppressLint("MissingPermission")
    private fun sendTestPoint(c: TakConfig) {
        if (checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(arrayOf(Manifest.permission.ACCESS_FINE_LOCATION), 2); toast("Allow location, then try again."); return
        }
        val lm = getSystemService(android.location.LocationManager::class.java)
        val loc = lm.getLastKnownLocation(android.location.LocationManager.GPS_PROVIDER)
            ?: lm.getLastKnownLocation(android.location.LocationManager.NETWORK_PROVIDER)
            ?: run { toast("No location yet. Go outside or start a recording for a minute, then try again."); return }
        val ageMin = ((System.currentTimeMillis() - loc.time) / 60_000).coerceAtLeast(0)
        val mission = c.mission
        background("Saved. Sending a test point and watching the connection…", {
            val link = TakLink(takDir, c)
            val point = LiveFeed.testPoint(mission, loc.latitude, loc.longitude)
            // Join first, so the server delivers the point to the mission's devices as it arrives.
            val m = TakMission(takDir, c, mission)
            val joinError = try { m.join(); null } catch (e: TakSetupException) { e.message }
            val check = link.check(point.xml())
            if (!check.sent) throw TakSetupException("Could not reach the TAK server: ${link.lastError ?: "unknown problem"}.")
            val joined = if (check.stayedOpen) {
                if (joinError != null) TestPointReport.Mission(m.created, joinError, m.channels)
                else try { m.add(listOf(point.uid)); TestPointReport.Mission(m.created, null, m.channels) }
                catch (e: TakSetupException) { TestPointReport.Mission(m.created, e.message, m.channels) }
            } else null
            check to joined
        }) { (check, joined) ->
            val details = TestPointReport.text(check, mission, ageMin, joined)
            if (TestPointReport.success(check, joined)) {
                prefs.edit().putString(TAK_VERIFIED, takVerifiedKey(c, c.mission, c.channel)).apply()
                // Everything worked: the server took the point and it's in the mission.
                val where = "Test point added to the $mission mission" +
                    (joined?.channels?.takeIf { it.isNotEmpty() }?.let { " in channel ${it.joinToString(", ")}" } ?: "") + "."
                AlertDialog.Builder(this).setView(ScrollView(this).apply { addView(Celebration.view(this@MainActivity, where, details)) })
                    .setPositiveButton("OK", null).show()
            } else {
                AlertDialog.Builder(this).setTitle(if (check.stayedOpen) "Test point sent" else "The server hung up")
                    .setMessage(details)
                    .setPositiveButton("OK", null).show()
            }
        }
    }

    /** Runs [work] off the main thread with a small progress note, then [done] on success or an error dialog. */
    private fun <T> background(note: String, work: () -> T, done: (T) -> Unit) {
        val wait = AlertDialog.Builder(this).setMessage(note).setCancelable(false).show()
        Thread {
            val result = runCatching(work)
            ui.post {
                wait.dismiss()
                result.onSuccess(done).onFailure { e ->
                    AlertDialog.Builder(this).setTitle("TAK setup")
                        .setMessage(if (e is TakSetupException) e.message else "Something went wrong: ${e.javaClass.simpleName}")
                        .setPositiveButton("OK", null).show()
                }
            }
        }.start()
    }

    private fun toast(t: String) = Toast.makeText(this, t, Toast.LENGTH_LONG).show()

    private fun showSettings() {
        val themes = listOf("Match phone setting", "Light", "Dark")
        val group = RadioGroup(this).apply {
            themes.forEachIndexed { i, label -> addView(RadioButton(this@MainActivity).apply { id = i + 1; text = label }) }
            check(prefs.getInt("theme", 0) + 1)
        }
        val keepOn = Switch(this).apply {
            text = "Keep screen on while the app is open"
            isChecked = prefs.getBoolean("keepScreenOn", false)
        }
        val serverField = EditText(this).apply {
            setSingleLine(); hint = "https://your-test-server"
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_URI
            setText(prefs.getString("speedServer", "").orEmpty())
        }
        val keyField = EditText(this).apply {
            setSingleLine(); hint = "Key (only if the server has one)"
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD
            setText(prefs.getString("speedKey", "").orEmpty())
        }
        val checkBtn = Button(this, null, android.R.attr.borderlessButtonStyle).apply {
            text = "Check server"; isAllCaps = false
            setOnClickListener { checkServer(serverField.text.toString(), keyField.text.toString()) }
        }
        val body = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(24), dp(8), dp(24), 0)
            addView(sectionLabel("SPEED TEST SERVER"))
            addView(TextView(this@MainActivity).apply {
                text = "A LibreSpeed-compatible server of your own, such as a free Cloudflare Worker " +
                    "(see test-server in the Signal Probe project). Must start with https://. Leave empty for no speed tests."
                textSize = 13f; alpha = 0.7f
            }, spaced(4))
            addView(serverField, spaced(4))
            addView(keyField, spaced(4))
            addView(checkBtn, spaced(0))
            addView(sectionLabel("APPEARANCE"), spaced(20))
            addView(group, spaced(4))
            addView(sectionLabel("WHILE DRIVING"), spaced(20))
            addView(keepOn, spaced(4))
            addView(TextView(this@MainActivity).apply {
                text = "Recording continues with the screen off either way."
                textSize = 13f; alpha = 0.65f
            }, spaced(4))
        }
        AlertDialog.Builder(this)
            .setTitle("Settings")
            .setView(ScrollView(this).apply { addView(body) })
            .setPositiveButton("Done") { _, _ ->
                val typed = serverField.text.toString()
                if (typed.isBlank()) prefs.edit().remove("speedServer").remove("speedKey").apply()
                else try {
                    prefs.edit().putString("speedServer", SpeedRules.serverAddress(typed))
                        .putString("speedKey", keyField.text.toString().trim()).apply()
                } catch (e: IllegalArgumentException) { toast("Test server not saved: ${e.message}") }
                val theme = group.checkedRadioButtonId - 1
                val themeChanged = theme != prefs.getInt("theme", 0)
                prefs.edit().putInt("theme", theme).putBoolean("keepScreenOn", keepOn.isChecked).apply()
                applyKeepScreenOn()
                if (themeChanged) applyTheme(theme)
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    /** What the test server's Check button does: a few latency checks and a 1 MB download, on whatever network the phone is using. */
    private fun checkServer(address: String, key: String) {
        val server = try { SpeedRules.serverAddress(address) } catch (e: IllegalArgumentException) { toast(e.message ?: "Not a valid address."); return }
        val wait = AlertDialog.Builder(this).setMessage("Checking $server…").setCancelable(false).show()
        Thread {
            val t = SpeedTester(server, key.trim().ifEmpty { null }, open = { it.openConnection() as java.net.HttpURLConnection })
            val pings = (1..3).mapNotNull { t.ping() }
            val download = try {
                val c = java.net.URL(SpeedRules.endpoint(server, "garbage", key.trim().ifEmpty { null }, "&ckSize=1"))
                    .openConnection() as java.net.HttpURLConnection
                c.connectTimeout = 5000; c.readTimeout = 10000
                val code = c.responseCode
                val bytes = if (code in 200..299) c.inputStream.use { it.readBytes().size } else -1
                c.disconnect()
                if (code == 403) "refused: wrong or missing key" else if (bytes == 1_048_576) "ok" else "unexpected reply (HTTP $code, $bytes bytes)"
            } catch (e: Exception) { "failed: ${e.javaClass.simpleName}" }
            ui.post {
                wait.dismiss()
                val good = pings.isNotEmpty() && download == "ok"
                AlertDialog.Builder(this)
                    .setTitle(if (good) "Test server works" else "Test server problem")
                    .setMessage(if (good) "$server answered in ${SpeedRules.median(pings)!!.toInt()} ms and sent test data correctly. Tap Done to save it."
                        else "Latency check: ${if (pings.isEmpty()) "no answer" else "ok"}\nTest download: $download\n\nCheck the address and key. See test-server/README.md in the Signal Probe project.")
                    .setPositiveButton("OK", null).show()
            }
        }.start()
    }

    private fun applyKeepScreenOn() {
        if (prefs.getBoolean("keepScreenOn", false)) window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        else window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
    }

    /** Android 12+ remembers this per app and redraws the screen in the chosen mode. */
    private fun applyTheme(choice: Int) {
        val mode = when (choice) {
            1 -> UiModeManager.MODE_NIGHT_NO
            2 -> UiModeManager.MODE_NIGHT_YES
            else -> UiModeManager.MODE_NIGHT_AUTO // follow the phone
        }
        getSystemService(UiModeManager::class.java).setApplicationNightMode(mode)
    }

    // ---------- Export ----------

    /** Zips a recording into Downloads/SignalProbe and opens the share menu. */
    private fun shareRaw(dir: File) {
        Thread {
            // The same name as the auto-saves during the drive, so this replaces them.
            val uri = try {
                Downloads.save(this, "${GeoJsonExport.runBaseName(dir)}.zip", "application/zip") { RawZip.write(dir, it) }
            } catch (t: Throwable) { null }
            ui.post {
                if (uri == null) { Toast.makeText(this, "Could not save the recording.", Toast.LENGTH_LONG).show(); return@post }
                Toast.makeText(this, "Saved to Downloads/SignalProbe", Toast.LENGTH_SHORT).show()
                startActivity(Intent.createChooser(Intent(Intent.ACTION_SEND).apply {
                    type = "application/zip"
                    putExtra(Intent.EXTRA_STREAM, uri)
                    putExtra(Intent.EXTRA_SUBJECT, "Signal Probe recording: ${RunMeta.displayName(dir)}")
                    addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                }, "Send recording"))
            }
        }.start()
    }

    /** Builds one map file per SIM with [build], saves them to Downloads/SignalProbe, and opens the share menu. */
    // ---------- Updates from the Releases page ----------

    private val versionName get() = packageManager.getPackageInfo(packageName, 0).versionName ?: "0.0.0"

    /** [quiet]: the automatic daily check says nothing unless there is a version the person hasn't turned down. */
    private fun checkForUpdate(quiet: Boolean) {
        val current = versionName
        if (!quiet) toast("Checking for updates…")
        Thread {
            val result = runCatching { Updates.check(current) }
            ui.post {
                if (isFinishing) return@post
                prefs.edit().putLong("updateCheckedAt", System.currentTimeMillis()).apply()
                result.onFailure { if (!quiet) AlertDialog.Builder(this).setTitle("Couldn't check for updates").setMessage(it.message).setPositiveButton("OK", null).show() }
                val r = result.getOrNull()
                when {
                    result.isFailure -> Unit
                    r == null -> if (!quiet) AlertDialog.Builder(this).setTitle("Signal Probe is up to date")
                        .setMessage("This is $current, the newest version on the Releases page.").setPositiveButton("OK", null).show()
                    quiet && prefs.getString("updateDeclined", null) == r.version -> Unit
                    else -> offerUpdate(r, current)
                }
            }
        }.start()
    }

    private fun offerUpdate(r: Updates.Release, current: String) {
        val notes = r.notes.take(1500).ifEmpty { "No notes for this version." }
        AlertDialog.Builder(this)
            .setTitle("Signal Probe ${r.version} is available")
            .setMessage("You have $current. Download: %.1f MB.\n\n$notes".format(r.sizeBytes / 1_048_576.0))
            .setPositiveButton("Update") { _, _ -> warnAutoBlocker { downloadUpdate(r) } }
            .setNegativeButton("Not now") { _, _ -> prefs.edit().putString("updateDeclined", r.version).apply() }
            .show()
    }

    /** The steps to turn Samsung's Auto Blocker off, which otherwise refuses an app updating itself. */
    private val autoBlockerSteps =
        "1. Tap Open Settings below (or open the Settings app).\n" +
        "2. Tap Security and privacy.\n" +
        "3. Tap Auto Blocker and turn it Off.\n" +
        "4. Come back to Signal Probe and tap Update.\n\n" +
        "After the update, turn Auto Blocker back on the same way. Phones that aren't Samsung don't have Auto Blocker: just tap Update."

    /** Opens Settings at Security and privacy (Samsung), where Auto Blocker is; plain Settings if that page isn't there. */
    private fun openSecuritySettings() {
        try { startActivity(Intent(android.provider.Settings.ACTION_SECURITY_SETTINGS)) }
        catch (_: ActivityNotFoundException) { startActivity(Intent(android.provider.Settings.ACTION_SETTINGS)) }
    }

    /** A red warning box with a heading and steps, for a dialog. */
    private fun redWarning(heading: String, steps: String) = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        setPadding(dp(20), dp(16), dp(20), dp(4))
        addView(LinearLayout(this@MainActivity).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), dp(14), dp(16), dp(14))
            background = GradientDrawable().apply { setColor(Color.parseColor("#C62828")); cornerRadius = dp(14).toFloat() }
            addView(TextView(this@MainActivity).apply {
                text = "⚠  $heading"; textSize = 20f; setTypeface(typeface, Typeface.BOLD); setTextColor(Color.WHITE)
            })
            addView(TextView(this@MainActivity).apply {
                text = "Samsung's Auto Blocker stops apps from updating themselves. The update fails with \"blocked by unknown source\" while it's on."
                textSize = 14f; setTextColor(Color.WHITE); setPadding(0, dp(6), 0, 0)
            })
        })
        addView(TextView(this@MainActivity).apply { text = steps; textSize = 15f; setLineSpacing(0f, 1.15f); setPadding(0, dp(14), 0, 0) })
    }

    /** Before every in-app update: the red Auto Blocker warning. [go] runs when the person says it's off. */
    private fun warnAutoBlocker(go: () -> Unit) {
        AlertDialog.Builder(this)
            .setView(ScrollView(this).apply { addView(redWarning("Turn off Auto Blocker first", autoBlockerSteps)) })
            .setPositiveButton("It's off, update") { _, _ -> go() }
            .setNeutralButton("Open Settings") { _, _ -> openSecuritySettings() }
            .setNegativeButton("Cancel", null)
            .show()
    }

    private fun downloadUpdate(r: Updates.Release) {
        if (ProbeState.running) { toast("Stop recording first: updating closes the app."); return }
        if (!packageManager.canRequestPackageInstalls()) {
            AlertDialog.Builder(this).setTitle("Allow updates")
                .setMessage("Android needs your OK for Signal Probe to install its own updates. On the next screen, turn on \"Allow from this source\", come back, and tap Update again.")
                .setPositiveButton("Open settings") { _, _ ->
                    startActivity(Intent(android.provider.Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:$packageName")))
                }
                .setNegativeButton("Cancel", null).show()
            return
        }
        val note = TextView(this).apply { text = "Downloading ${r.version}…"; textSize = 15f }
        val wait = AlertDialog.Builder(this).setView(padded(note)).setCancelable(false).show()
        Thread {
            val result = runCatching {
                val apk = Updates.download(r, File(cacheDir, "update")) { pct -> ui.post { note.text = "Downloading ${r.version}… $pct%" } }
                UpdateInstaller.problem(this, apk)?.let { throw java.io.IOException(it) }
                apk
            }
            ui.post {
                wait.dismiss()
                result.onSuccess { apk ->
                    try { prefs.edit().putString(UPDATE_FROM, versionName).apply(); UpdateInstaller.install(this, apk) }
                    catch (e: Exception) { AlertDialog.Builder(this).setTitle("Update").setMessage("Android could not start the install: ${e.javaClass.simpleName}").setPositiveButton("OK", null).show() }
                }.onFailure { e ->
                    AlertDialog.Builder(this).setTitle("Update not installed").setMessage(e.message ?: "Something went wrong.")
                        .setPositiveButton("OK", null)
                        .setNeutralButton("Open Releases page") { _, _ -> startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(Updates.RELEASES_PAGE))) }
                        .show()
                }
            }
        }.start()
    }

    /** Posts the whole drive's TAK package to the mission, replacing any copy sent before. */
    private fun sendDriveToTak(dir: File) {
        val c = TakSetup.load(takDir)?.takeIf { it.ready } ?: run { toast("Set up TAK first (TAK button at the top)."); return }
        background("Sending the whole drive to the ${c.mission} mission…", { DriveSync.send(applicationContext, dir, c) }) { r ->
            AlertDialog.Builder(this).setTitle("Drive sent to TAK")
                .setMessage("\"${r.name}\" is in the ${c.mission} mission" + (c.channel?.let { " (channel $it)" } ?: "") + (if (r.replaced) ", replacing the copy sent before" else "") +
                    ". In ATAK, open Data Sync, then ${c.mission}, and tap the drive to open it. It stays until someone removes it." +
                    (if (r.liveRemoved > 0) " The drive's ${r.liveRemoved} live items were taken out of the folder; the whole drive replaces them." else "") +
                    (r.percentFull?.let { MissionInfo.fullWarning(it) }?.let { "\n\n$it Open TAK, then Manage Data Sync folder." } ?: ""))
                .setPositiveButton("OK", null).show()
        }
    }

    private fun exportMapPoints(format: String, dir: File, build: (File) -> GeoJsonExport.Result) {
        Toast.makeText(this, "Building $format map points…", Toast.LENGTH_SHORT).show()
        Thread {
            val result = try { build(dir) } catch (t: Throwable) { null }
            val uris = result?.files?.mapNotNull { f -> saveToDownloads(f, "application/octet-stream") }.orEmpty()
            ui.post {
                if (result == null || uris.isEmpty()) {
                    Toast.makeText(this, "No map points: the recording has no GPS positions.", Toast.LENGTH_LONG).show()
                    return@post
                }
                val counts = if (result.linesPerFile.isNotEmpty()) "${result.linesPerFile.sum()} coverage line stretches"
                else result.pointsPerFile.joinToString(", ") + " points"
                Toast.makeText(this, "Saved ${uris.size} $format file(s) to Downloads/SignalProbe ($counts)", Toast.LENGTH_LONG).show()
                if (format.startsWith("TAK")) Toast.makeText(this, "In ATAK: Import Manager → Local SD → Download/SignalProbe", Toast.LENGTH_LONG).show()
                startActivity(Intent.createChooser(Intent(Intent.ACTION_SEND_MULTIPLE).apply {
                    type = "*/*"
                    putParcelableArrayListExtra(Intent.EXTRA_STREAM, ArrayList(uris))
                    putExtra(Intent.EXTRA_SUBJECT, "Signal Probe $format: ${RunMeta.displayName(dir)}")
                    addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                }, "Send map points"))
            }
        }.start()
    }

    private fun saveToDownloads(file: File, mime: String): Uri? =
        Downloads.save(this, file.name, mime) { out -> file.inputStream().use { it.copyTo(out) } }

    companion object {
        /** Pref: the server, mission and channel the last successful test point reached (see takVerifiedKey). */
        private const val TAK_VERIFIED = "takVerified"
        /** Pref: the version an in-app update was started from, until the new version first opens. */
        private const val UPDATE_FROM = "updateFrom"
        private const val PICK_TAK = 42
        private val GREEN = Color.parseColor("#2E7D32")
        private val RED = Color.parseColor("#C62828")
    }
}
