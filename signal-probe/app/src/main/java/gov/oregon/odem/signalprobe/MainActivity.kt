package gov.oregon.odem.signalprobe

import android.Manifest
import android.app.Activity
import android.app.AlertDialog
import android.app.UiModeManager
import android.content.ContentValues
import android.content.Intent
import android.content.pm.PackageManager
import android.content.res.ColorStateList
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.RippleDrawable
import android.net.Uri
import android.os.Bundle
import android.os.Environment
import android.os.Handler
import android.os.Looper
import android.provider.MediaStore
import android.text.SpannableStringBuilder
import android.text.Spanned
import android.text.style.RelativeSizeSpan
import android.text.style.StyleSpan
import android.view.Gravity
import android.view.View
import android.view.WindowInsets
import android.view.WindowManager
import android.widget.Button
import android.widget.LinearLayout
import android.widget.RadioButton
import android.widget.RadioGroup
import android.widget.ScrollView
import android.widget.Switch
import android.widget.TextView
import android.widget.Toast
import java.io.ByteArrayOutputStream
import java.io.File
import java.text.SimpleDateFormat
import java.util.Locale
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/**
 * One screen, top to bottom:
 *   header (title, Settings) · one large Start/Stop button · live status card · last recording + Export.
 * Settings holds appearance and keep-screen-on; Export holds the three file formats.
 */
class MainActivity : Activity() {

    private val ui = Handler(Looper.getMainLooper())
    private lateinit var recordBtn: Button
    private lateinit var statusCard: TextView
    private lateinit var lastRunText: TextView
    private lateinit var exportBtn: Button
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
            setOnClickListener { if (ProbeState.running) ProbeService.stop(this@MainActivity) else start() }
        }

        statusCard = TextView(this).apply {
            textSize = 15f
            setLineSpacing(0f, 1.15f)
            setPadding(dp(16), dp(14), dp(16), dp(14))
            background = GradientDrawable().apply { cornerRadius = dp(12).toFloat(); setColor(0x1F808080) }
        }

        lastRunText = TextView(this).apply { textSize = 14f; alpha = 0.8f }
        exportBtn = Button(this).apply { text = "Export or share…"; isAllCaps = false; setOnClickListener { showExportMenu() } }

        val column = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), dp(12), dp(20), dp(24))
            addView(header)
            addView(recordBtn, spaced(20))
            addView(sectionLabel("LIVE STATUS"), spaced(24))
            addView(statusCard, spaced(8))
            addView(sectionLabel("LAST RECORDING"), spaced(24))
            addView(lastRunText, spaced(6))
            addView(exportBtn, spaced(8))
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
                updateLastRun()
            }
            statusCard.text = styledStatus(ProbeState.status)
            exportBtn.isEnabled = !running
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

    private fun updateLastRun() {
        val dir = latestRun()
        lastRunText.text = if (dir == null) "No recordings yet." else {
            val started = try {
                SimpleDateFormat("yyyyMMdd-HHmmss", Locale.US).parse(dir.name)
                    ?.let { SimpleDateFormat("EEE MMM d, h:mm a", Locale.US).format(it) } ?: dir.name
            } catch (_: Exception) { dir.name }
            val mb = dir.listFiles().orEmpty().sumOf { it.length() } / 1_048_576.0
            "Started $started · ${"%.1f".format(mb)} MB" + if (ProbeState.running) " · recording now" else ""
        }
    }

    // ---------- Recording ----------

    private fun start() {
        val missing = needed.filter { checkSelfPermission(it) != PackageManager.PERMISSION_GRANTED }
        if (missing.isNotEmpty()) { requestPermissions(missing.toTypedArray(), 1); return }
        ProbeService.start(this)
    }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        val core = listOf(Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.READ_PHONE_STATE)
        if (core.all { checkSelfPermission(it) == PackageManager.PERMISSION_GRANTED }) ProbeService.start(this)
        else Toast.makeText(this, "Signal Probe needs precise location and phone permissions to read signal.", Toast.LENGTH_LONG).show()
    }

    // ---------- Settings ----------

    private val prefs get() = getSharedPreferences("settings", MODE_PRIVATE)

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
        val body = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(24), dp(8), dp(24), 0)
            addView(sectionLabel("APPEARANCE"))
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
            .setView(body)
            .setPositiveButton("Done") { _, _ ->
                val theme = group.checkedRadioButtonId - 1
                val themeChanged = theme != prefs.getInt("theme", 0)
                prefs.edit().putInt("theme", theme).putBoolean("keepScreenOn", keepOn.isChecked).apply()
                applyKeepScreenOn()
                if (themeChanged) applyTheme(theme)
            }
            .setNegativeButton("Cancel", null)
            .show()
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

    private fun showExportMenu() {
        if (latestRun() == null) { Toast.makeText(this, "No recording yet.", Toast.LENGTH_SHORT).show(); return }
        val options = arrayOf(
            "SARTopo / CalTopo map (GeoJSON)",
            "TAK / Google Earth map (KMZ)",
            "TAK data package (all SIMs, ready to send over TAK)",
            "Raw data for analysis (ZIP)",
        )
        AlertDialog.Builder(this)
            .setTitle("Export last recording")
            .setItems(options) { _, which ->
                when (which) {
                    0 -> exportMapPoints("GeoJSON") { dir -> GeoJsonExport.export(dir, File(cacheDir, "geojson")) }
                    1 -> exportMapPoints("KMZ") { dir -> KmzExport.export(dir, File(cacheDir, "kmz"), dotIcons()) }
                    2 -> exportMapPoints("TAK data package") { dir -> TakPackageExport.export(dir, File(cacheDir, "tak"), dotIcons()) }
                    3 -> shareRaw()
                }
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    /** Zips the latest run into Downloads/SignalProbe and opens the share menu. */
    private fun shareRaw() {
        val dir = latestRun() ?: return
        Thread {
            val zip = File(cacheDir, "SignalProbe-${dir.name}.zip")
            val uri = try {
                ZipOutputStream(zip.outputStream()).use { out ->
                    dir.listFiles().orEmpty().forEach { f ->
                        out.putNextEntry(ZipEntry(f.name)); f.inputStream().use { it.copyTo(out) }; out.closeEntry()
                    }
                }
                saveToDownloads(zip, "application/zip")
            } catch (t: Throwable) { null } finally { zip.delete() }
            ui.post {
                if (uri == null) { Toast.makeText(this, "Could not save the recording.", Toast.LENGTH_LONG).show(); return@post }
                Toast.makeText(this, "Saved to Downloads/SignalProbe", Toast.LENGTH_SHORT).show()
                startActivity(Intent.createChooser(Intent(Intent.ACTION_SEND).apply {
                    type = "application/zip"
                    putExtra(Intent.EXTRA_STREAM, uri)
                    putExtra(Intent.EXTRA_SUBJECT, "Signal Probe recording ${dir.name}")
                    addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                }, "Send recording"))
            }
        }.start()
    }

    /** Builds one map file per SIM with [build], saves them to Downloads/SignalProbe, and opens the share menu. */
    private fun exportMapPoints(format: String, build: (File) -> GeoJsonExport.Result) {
        val dir = latestRun() ?: return
        Toast.makeText(this, "Building $format map points…", Toast.LENGTH_SHORT).show()
        Thread {
            val result = try { build(dir) } catch (t: Throwable) { null }
            val uris = result?.files?.mapNotNull { f -> saveToDownloads(f, "application/octet-stream") }.orEmpty()
            ui.post {
                if (result == null || uris.isEmpty()) {
                    Toast.makeText(this, "No map points: the recording has no GPS positions.", Toast.LENGTH_LONG).show()
                    return@post
                }
                val counts = result.pointsPerFile.joinToString(", ")
                Toast.makeText(this, "Saved ${uris.size} $format file(s) to Downloads/SignalProbe ($counts points)", Toast.LENGTH_LONG).show()
                if (format.startsWith("TAK")) Toast.makeText(this, "In ATAK: Import Manager → Local SD → Download/SignalProbe", Toast.LENGTH_LONG).show()
                startActivity(Intent.createChooser(Intent(Intent.ACTION_SEND_MULTIPLE).apply {
                    type = "*/*"
                    putParcelableArrayListExtra(Intent.EXTRA_STREAM, ArrayList(uris))
                    putExtra(Intent.EXTRA_SUBJECT, "Signal Probe $format map points ${dir.name}")
                    addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                }, "Send map points"))
            }
        }.start()
    }

    /** A 32 px dot per color band, with a thin outline so black and yellow dots stay visible on any map. */
    private fun dotIcons(): Map<Band, ByteArray> = Band.entries.associateWith { band ->
        val bmp = Bitmap.createBitmap(32, 32, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bmp)
        val fill = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.parseColor(band.hex) }
        val ring = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE; strokeWidth = 3f
            color = if (band == Band.BLACK) Color.WHITE else Color.parseColor("#202020")
        }
        canvas.drawCircle(16f, 16f, 13f, fill)
        canvas.drawCircle(16f, 16f, 13f, ring)
        ByteArrayOutputStream().also { bmp.compress(Bitmap.CompressFormat.PNG, 100, it) }.toByteArray()
    }

    private fun latestRun(): File? = ProbeState.runDir
        ?: File(getExternalFilesDir(null), "runs").listFiles()?.filter { it.isDirectory }?.maxByOrNull { it.name }

    private fun saveToDownloads(file: File, mime: String): Uri? {
        val values = ContentValues().apply {
            put(MediaStore.Downloads.DISPLAY_NAME, file.name)
            put(MediaStore.Downloads.MIME_TYPE, mime)
            put(MediaStore.Downloads.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS + "/SignalProbe")
        }
        val uri = contentResolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values) ?: return null
        contentResolver.openOutputStream(uri)!!.use { out -> file.inputStream().use { it.copyTo(out) } }
        return uri
    }

    companion object {
        private val GREEN = Color.parseColor("#2E7D32")
        private val RED = Color.parseColor("#C62828")
    }
}
