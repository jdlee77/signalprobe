package gov.oregon.odem.signalprobe

import android.Manifest
import android.app.Activity
import android.app.AlertDialog
import android.app.UiModeManager
import android.content.res.ColorStateList
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.net.Uri
import android.view.Gravity
import android.content.ContentValues
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Typeface
import android.os.Bundle
import android.os.Environment
import android.os.Handler
import android.os.Looper
import android.provider.MediaStore
import android.view.WindowInsets
import android.view.WindowManager
import android.widget.Button
import android.widget.CheckBox
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/** One screen: Start, Stop, Share, a keep-screen-on box, and a live readout. */
class MainActivity : Activity() {

    private val ui = Handler(Looper.getMainLooper())
    private lateinit var readout: TextView
    private lateinit var startBtn: Button
    private lateinit var stopBtn: Button

    private val needed = buildList {
        add(Manifest.permission.ACCESS_FINE_LOCATION)
        add(Manifest.permission.ACCESS_COARSE_LOCATION)
        add(Manifest.permission.READ_PHONE_STATE)
        if (android.os.Build.VERSION.SDK_INT >= 33) add(Manifest.permission.POST_NOTIFICATIONS)
    }.toTypedArray()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val pad = (16 * resources.displayMetrics.density).toInt()

        startBtn = coloredButton("Start recording", GREEN) { start() }
        stopBtn = coloredButton("Stop", RED) { ProbeService.stop(this@MainActivity) }
        val shareBtn = Button(this).apply { text = "Share last recording (raw data)"; setOnClickListener { share() } }
        val geoBtn = Button(this).apply {
            text = "Export map points (GeoJSON for SARTopo)"
            setOnClickListener { exportMapPoints("GeoJSON") { dir -> GeoJsonExport.export(dir, File(cacheDir, "geojson")) } }
        }
        val kmzBtn = Button(this).apply {
            text = "Export for TAK / Google Earth (KMZ)"
            setOnClickListener { exportMapPoints("KMZ") { dir -> KmzExport.export(dir, File(cacheDir, "kmz"), dotIcons()) } }
        }
        val keepOn = CheckBox(this).apply {
            text = "Keep screen on while recording"
            setOnCheckedChangeListener { _, on ->
                if (on) window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
                else window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
            }
        }
        readout = TextView(this).apply { typeface = Typeface.MONOSPACE; textSize = 13f; setPadding(0, pad, 0, 0) }

        val header = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            addView(TextView(this@MainActivity).apply {
                text = "Signal Probe"; textSize = 22f; setTypeface(typeface, Typeface.BOLD)
            }, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
            addView(Button(this@MainActivity, null, android.R.attr.borderlessButtonStyle).apply {
                text = "Settings"; setOnClickListener { showSettings() }
            })
        }

        val column = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(pad, pad, pad, pad)
            addView(header)
            addView(TextView(this@MainActivity).apply {
                text = "Test build. Records what this phone reports about every SIM, " +
                    "satellite, and GPS. Try one drive with the screen on and one with it off."
            })
            addView(startBtn); addView(stopBtn); addView(shareBtn); addView(geoBtn); addView(kmzBtn); addView(keepOn); addView(readout)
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

    /** A filled button in [color], grey while disabled. */
    private fun coloredButton(label: String, color: Int, onClick: () -> Unit) = Button(this).apply {
        text = label
        setTextColor(Color.WHITE)
        setTypeface(typeface, Typeface.BOLD)
        backgroundTintList = ColorStateList(
            arrayOf(intArrayOf(-android.R.attr.state_enabled), intArrayOf()),
            intArrayOf(Color.parseColor("#9E9E9E"), color),
        )
        setOnClickListener { onClick() }
    }

    // ---------- Settings ----------

    private val prefs get() = getSharedPreferences("settings", MODE_PRIVATE)

    private fun showSettings() {
        val choices = arrayOf("Match phone setting", "Light", "Dark")
        AlertDialog.Builder(this)
            .setTitle("Appearance")
            .setSingleChoiceItems(choices, prefs.getInt("theme", 0)) { d, which ->
                prefs.edit().putInt("theme", which).apply()
                d.dismiss()
                applyTheme(which)
            }
            .setNegativeButton("Close", null)
            .show()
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

    override fun onResume() { super.onResume(); ui.post(refresh) }
    override fun onPause() { ui.removeCallbacks(refresh); super.onPause() }

    private val refresh = object : Runnable {
        override fun run() {
            readout.text = ProbeState.status
            startBtn.isEnabled = !ProbeState.running
            stopBtn.isEnabled = ProbeState.running
            ui.postDelayed(this, 1000)
        }
    }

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

    /** Zips the latest run into Downloads/SignalProbe and opens the share menu. */
    private fun share() {
        if (ProbeState.running) { Toast.makeText(this, "Stop recording first.", Toast.LENGTH_SHORT).show(); return }
        val dir = latestRun()
        if (dir == null) { Toast.makeText(this, "No recording yet.", Toast.LENGTH_SHORT).show(); return }

        val values = ContentValues().apply {
            put(MediaStore.Downloads.DISPLAY_NAME, "SignalProbe-${dir.name}.zip")
            put(MediaStore.Downloads.MIME_TYPE, "application/zip")
            put(MediaStore.Downloads.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS + "/SignalProbe")
        }
        val uri = contentResolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values)
        if (uri == null) { Toast.makeText(this, "Could not create the file.", Toast.LENGTH_LONG).show(); return }
        contentResolver.openOutputStream(uri)!!.use { out ->
            ZipOutputStream(out).use { zip ->
                dir.listFiles().orEmpty().forEach { f ->
                    zip.putNextEntry(ZipEntry(f.name)); f.inputStream().use { it.copyTo(zip) }; zip.closeEntry()
                }
            }
        }
        Toast.makeText(this, "Saved to Downloads/SignalProbe", Toast.LENGTH_SHORT).show()
        startActivity(Intent.createChooser(Intent(Intent.ACTION_SEND).apply {
            type = "application/zip"
            putExtra(Intent.EXTRA_STREAM, uri)
            putExtra(Intent.EXTRA_SUBJECT, "Signal Probe recording ${dir.name}")
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }, "Send recording"))
    }

    /** Builds one map file per SIM with [build], saves them to Downloads/SignalProbe, and opens the share menu. */
    private fun exportMapPoints(format: String, build: (File) -> GeoJsonExport.Result) {
        if (ProbeState.running) { Toast.makeText(this, "Stop recording first.", Toast.LENGTH_SHORT).show(); return }
        val dir = latestRun() ?: run { Toast.makeText(this, "No recording yet.", Toast.LENGTH_SHORT).show(); return }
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
