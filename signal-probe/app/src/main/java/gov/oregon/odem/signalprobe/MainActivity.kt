package gov.oregon.odem.signalprobe

import android.Manifest
import android.app.Activity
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

        startBtn = Button(this).apply { text = "Start recording"; setOnClickListener { start() } }
        stopBtn = Button(this).apply { text = "Stop"; setOnClickListener { ProbeService.stop(this@MainActivity) } }
        val shareBtn = Button(this).apply { text = "Share last recording"; setOnClickListener { share() } }
        val keepOn = CheckBox(this).apply {
            text = "Keep screen on while recording"
            setOnCheckedChangeListener { _, on ->
                if (on) window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
                else window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
            }
        }
        readout = TextView(this).apply { typeface = Typeface.MONOSPACE; textSize = 13f; setPadding(0, pad, 0, 0) }

        val column = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(pad, pad, pad, pad)
            addView(TextView(this@MainActivity).apply {
                text = "Signal Probe"; textSize = 22f; setTypeface(typeface, Typeface.BOLD)
            })
            addView(TextView(this@MainActivity).apply {
                text = "Test build. Records what this phone reports about every SIM, " +
                    "satellite, and GPS. Try one drive with the screen on and one with it off."
            })
            addView(startBtn); addView(stopBtn); addView(shareBtn); addView(keepOn); addView(readout)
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
        val dir = ProbeState.runDir
            ?: File(getExternalFilesDir(null), "runs").listFiles()?.filter { it.isDirectory }?.maxByOrNull { it.name }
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
}
