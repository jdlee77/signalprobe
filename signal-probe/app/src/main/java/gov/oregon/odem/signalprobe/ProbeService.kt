package gov.oregon.odem.signalprobe

import android.annotation.SuppressLint
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.location.GnssStatus
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.location.Location
import android.location.LocationListener
import android.location.LocationManager
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.PowerManager
import android.os.SystemClock
import android.telephony.CellInfo
import android.telephony.ServiceState
import android.telephony.SignalStrength
import android.telephony.SubscriptionManager
import android.telephony.TelephonyCallback
import android.telephony.TelephonyDisplayInfo
import android.telephony.TelephonyManager
import com.uber.h3core.H3Core
import org.json.JSONArray
import org.json.JSONObject
import java.io.BufferedWriter
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone
import java.util.concurrent.Executors

/** Shared between the service and the screen. Everything runs on the main thread except the data check. */
object ProbeState {
    @Volatile var running = false
    @Volatile var runDir: File? = null
    @Volatile var status = "Not recording. Tap Start to begin."
    /** Speed tests (CONTEXT.md: Speed Test, Spot Test, Data Budget). Null budget = speed tests off this Drive. */
    @Volatile var speedBudget: SpeedRules.Budget? = null
    @Volatile var speedBusy = false
    /** What the running Spot Test is ("Standard" or "Video Uplink"), for the progress dialog. */
    @Volatile var spotRunning: String? = null
    /** The last Spot Test's result, for the results screen; cleared once shown. */
    @Volatile var spotResult: org.json.JSONObject? = null
}

/**
 * Records, once per second, everything Android reports about each SIM's radio, plus GPS.
 * Separately logs every callback the modem fires, which shows how often values really refresh.
 *
 * Output (in the run folder):
 *   device.json  - phone model, Android version, SIMs, whether the hexagon library loaded
 *   ticks.jsonl  - one line per second: location, per-SIM signal/service, all visible cells
 *   events.jsonl - one line per modem callback, satellite change, or data check
 *   speedtests.jsonl - one line per Speed Test (automatic or Spot Test), when speed tests are on
 */
@SuppressLint("MissingPermission") // MainActivity grants permissions before starting the service.
class ProbeService : Service() {

    private val main = Handler(Looper.getMainLooper())
    private val net = Executors.newSingleThreadExecutor()
    private lateinit var ticks: BufferedWriter
    private lateinit var events: BufferedWriter
    private lateinit var wake: PowerManager.WakeLock
    private val t0 = SystemClock.elapsedRealtime()

    private lateinit var tmBase: TelephonyManager
    private lateinit var lm: LocationManager
    private val subs = mutableListOf<Sub>()

    private var h3: H3Core? = null
    private var h3Error: String? = null

    private var lastLoc: Location? = null
    /** Google's fused (Wi-Fi/cell) position, for tests when GPS has no fix; never used for drive readings (issue #37). */
    @Volatile private var lastFused: Location? = null
    private val fusedCallback = object : com.google.android.gms.location.LocationCallback() {
        override fun onLocationResult(r: com.google.android.gms.location.LocationResult) { r.lastLocation?.let { lastFused = it } }
    }
    private var gnss: JSONObject? = null
    private var satEnabled: Boolean? = null
    /** Why satEnabled is null, for the readout. */
    private var satModemNote = "no report yet"
    private var satListener: Any? = null
    @Volatile private var lastCheck: JSONObject? = null
    /** Live Feed to the TAK server, when the driver turned it on at Start. Runs on its own thread. */
    private var live: LiveFeed? = null
    private var liveLink: TakLink? = null
    private var liveSender: MissionSender? = null
    /** The mission this Drive's Live Feed went to; the whole Drive is posted there at Stop. */
    private var liveMission: String? = null
    private var liveExec: java.util.concurrent.ExecutorService? = null
    private var homePlmn: Map<Int, String> = emptyMap()
    private var liveNote: String? = null
    private var tickCount = 0

    // ---------- Speed tests (docs/adr/0009) ----------
    private val speedExec = Executors.newSingleThreadExecutor()
    private var speedOut: BufferedWriter? = null
    private var speedServer: String? = null
    private var speedKey: String? = null
    private var placement: String? = null
    private val testedAreas = mutableSetOf<String>()
    private var lastSpeedMs: Long? = null
    @Volatile private var lastSpeed: JSONObject? = null
    /** The running test's stop switch; each test has its own, so stopping one never stops the next. */
    @Volatile private var currentCancel: java.util.concurrent.atomic.AtomicBoolean? = null
    private val speedPending = java.util.concurrent.atomic.AtomicInteger(0)
    private var speedNote = "Speed tests: off"
    private var lastSpeedLine: String? = null

    // ---------- Auto-save: the drive's ZIP in Downloads/SignalProbe every 15 minutes ----------
    private val saver = Executors.newSingleThreadExecutor()
    @Volatile private var autosaveNote = "Auto-save: every ${RawZip.AUTOSAVE_MS / 60_000} min to Downloads/SignalProbe"
    private var autosavedName: String? = null   // touched only on the saver thread

    private val autosave = object : Runnable {
        override fun run() {
            if (!ProbeState.running) return
            val dir = ProbeState.runDir ?: return
            saver.execute { saveZip(dir, finished = false) }
            main.postDelayed(this, RawZip.AUTOSAVE_MS)
        }
    }

    /** Writes the drive's ZIP to Downloads/SignalProbe, replacing the last one (and any under an old name). */
    private fun saveZip(dir: File, finished: Boolean) {
        val name = "${GeoJsonExport.runBaseName(dir)}.zip"
        val now = System.currentTimeMillis()
        val ok = try {
            Downloads.save(this, name, "application/zip") { RawZip.write(dir, it, if (finished) null else iso(now)) } != null
        } catch (t: Throwable) { false }
        if (ok) autosavedName?.takeIf { it != name }?.let { old -> try { Downloads.delete(this, old) } catch (_: Throwable) {} }
        if (ok) autosavedName = name
        val at = SimpleDateFormat("h:mm a", Locale.US).format(Date(now))
        autosaveNote = when {
            !ok -> "Auto-save FAILED at $at (the recording on the phone is fine)"
            finished -> "Saved to Downloads/SignalProbe at $at"
            else -> "Auto-saved to Downloads/SignalProbe at $at"
        }
        if (!finished) main.post { if (ProbeState.running) event("autosave", JSONObject().put("ok", ok).put("file", name)) }
        else ProbeState.status = ProbeState.status.substringBefore("\n\n") + "\n\n" + autosaveNote
    }
    private var eventCount = 0

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_SPOT -> { if (ProbeState.running) spotTest(intent.getBooleanExtra(EXTRA_VIDEO, false)); return START_STICKY }
            ACTION_CANCEL_SPOT -> { currentCancel?.set(true); return START_STICKY }
            ACTION_RAISE_BUDGET -> {
                ProbeState.speedBudget?.let { b ->
                    val extra = intent.getIntExtra(EXTRA_SPEED_MB, 1000)
                    ProbeState.speedBudget = b.raise(extra * 1_000_000L)
                    event("speedBudget", JSONObject().put("raisedMb", extra).put("limitBytes", b.limitBytes + extra * 1_000_000L))
                }
                return START_STICKY
            }
        }
        if (ProbeState.running) return START_STICKY
        startForegroundNow()
        try {
            begin(intent?.getStringExtra(EXTRA_NAME)?.trim()?.takeIf { it.isNotEmpty() },
                intent?.getIntExtra(EXTRA_LIVE_M, 0) ?: 0,
                intent?.getIntExtra(EXTRA_KEEP_MIN, LiveFeed.DEFAULT_KEEP_MIN) ?: LiveFeed.DEFAULT_KEEP_MIN,
                intent?.getStringExtra(EXTRA_PLACEMENT),
                intent?.getIntExtra(EXTRA_SPEED_MB, 0) ?: 0)
        } catch (t: Throwable) {
            ProbeState.status = "Could not start recording: $t"
            stopSelf()
        }
        return START_STICKY
    }

    private fun startForegroundNow() {
        val nm = getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(NotificationChannel(CHANNEL, "Recording", NotificationManager.IMPORTANCE_LOW))
        startForeground(NOTIF_ID, notification("Starting…"), ServiceInfo.FOREGROUND_SERVICE_TYPE_LOCATION)
    }

    private fun notification(text: String): Notification {
        val open = PendingIntent.getActivity(this, 0, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE)
        return Notification.Builder(this, CHANNEL)
            .setSmallIcon(android.R.drawable.ic_menu_compass)
            .setContentTitle(driveName?.let { "Recording: $it" } ?: "Signal Probe recording")
            .setContentText(text)
            .setOngoing(true)
            .setContentIntent(open)
            .build()
    }

    private var driveName: String? = null

    private fun begin(name: String?, liveSpacingM: Int, keepMin: Int, placement: String?, speedMb: Int) {
        driveName = name
        this.placement = placement
        ProbeState.running = true
        wake = getSystemService(PowerManager::class.java)
            .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "SignalProbe:record").apply { acquire(12 * 60 * 60 * 1000L) } // 12 h cap

        val stamp = SimpleDateFormat("yyyyMMdd-HHmmss", Locale.US).format(Date())
        val dir = File(getExternalFilesDir(null), "runs/$stamp").apply { mkdirs() }
        ProbeState.runDir = dir
        RunMeta(name, placement = placement).save(dir)
        ticks = File(dir, "ticks.jsonl").bufferedWriter()
        events = File(dir, "events.jsonl").bufferedWriter()

        // Native library packaged in the APK; fall back to the jar's own loader if that fails.
        try { h3 = H3Core.newSystemInstance() } catch (t: Throwable) {
            try { h3 = H3Core.newInstance() } catch (t2: Throwable) { h3Error = "$t / $t2" }
        }

        tmBase = getSystemService(TelephonyManager::class.java)
        lm = getSystemService(LocationManager::class.java)

        val sm = getSystemService(SubscriptionManager::class.java)
        val infos = sm.activeSubscriptionInfoList.orEmpty()
        val prefs = getSharedPreferences("settings", MODE_PRIVATE)
        infos.forEach { info ->
            subs += Sub(info.subscriptionId, info.simSlotIndex, info.carrierName?.toString() ?: "?",
                CarrierChoice.load(prefs, info.subscriptionId)).also { it.start() }
        }

        File(dir, "device.json").writeText(deviceInfo(infos).toString(2))
        startLiveFeed(dir, infos, liveSpacingM, keepMin)
        startSpeedTests(dir, speedMb)

        lm.requestLocationUpdates(LocationManager.GPS_PROVIDER, 1000L, 0f, locListener, Looper.getMainLooper())
        // A low-power fallback position for Spot Tests and speed tests indoors (Wi-Fi and cell towers, every 20 s).
        try {
            com.google.android.gms.location.LocationServices.getFusedLocationProviderClient(this).requestLocationUpdates(
                com.google.android.gms.location.LocationRequest.Builder(com.google.android.gms.location.Priority.PRIORITY_BALANCED_POWER_ACCURACY, 20_000L).build(),
                fusedCallback, Looper.getMainLooper())
        } catch (t: Throwable) { event("fusedLocationError", JSONObject().put("detail", t.toString())) }
        lm.registerGnssStatusCallback(mainExecutor, gnssCallback)
        startSatelliteWatch()
        try {
            getSystemService(ConnectivityManager::class.java)
                .registerNetworkCallback(NetworkRequest.Builder().clearCapabilities().build(), netCallback, main)
        } catch (t: Throwable) { event("networkWatchError", JSONObject().put("detail", t.toString())) }

        main.post(tick)
        main.post(dataCheck)
        main.postDelayed(autosave, RawZip.AUTOSAVE_MS)
    }

    private fun startLiveFeed(dir: File, infos: List<android.telephony.SubscriptionInfo>, spacingM: Int, keepMin: Int) {
        if (spacingM <= 0) { liveNote = "Live: off"; return }
        val takDir = File(filesDir, "tak")
        val config = TakSetup.load(takDir)
        if (config == null || !config.ready) { liveNote = "Live: off (set up TAK first)"; return }
        homePlmn = infos.mapNotNull { i -> i.mccString?.let { mcc -> i.simSlotIndex to mcc + i.mncString } }.toMap()
        val link = TakLink(takDir, config)
        liveLink = link
        val sender = MissionSender(link, TakMission(takDir, config, config.mission))
        liveSender = sender
        live = LiveFeed(spacingM.toDouble(), config.mission, sender, keepMs = keepMin * 60_000L)
        liveExec = Executors.newSingleThreadExecutor()
        event("liveFeed", JSONObject().put("spacingM", spacingM).put("keepMin", keepMin).put("server", config.host).put("mission", config.mission)
            .put("channel", config.channel ?: JSONObject.NULL))
        liveMission = config.mission
        driveLabel = RunMeta.displayName(dir)
    }

    private var driveLabel = ""

    /** Hands one second to the Live Feed thread. [rec] is not changed after this. */
    private fun feedLive(rec: JSONObject) {
        val feed = live ?: return
        val exec = liveExec ?: return
        exec.execute {
            try {
                val loc = rec.optJSONObject("location") ?: return@execute
                val points = GeoJsonExport.tickPoints(rec, driveLabel, homePlmn).map { it.third.feature.getJSONObject("properties") }
                if (points.isNotEmpty()) feed.offer(points, loc.getDouble("lat"), loc.getDouble("lon"), loc.optDouble("accuracyM").takeIf { !it.isNaN() })
            } catch (t: Throwable) {
                liveNote = "Live: error ${t.javaClass.simpleName}"
            }
        }
    }

    private fun liveLine(): String = live?.let { f ->
        val err = liveLink?.lastError
        f.status() + (if (err != null && f.status().contains("waiting")) " · $err" else "") + " · ${f.sent} sent" +
            (liveSender?.missionError?.let { " · not in Data Sync: $it" } ?: "")
    } ?: liveNote ?: "Live: off"

    private fun startSpeedTests(dir: File, budgetMb: Int) {
        val prefs = getSharedPreferences("settings", MODE_PRIVATE)
        speedServer = prefs.getString("speedServer", null)
        speedKey = prefs.getString("speedKey", null)?.takeIf { it.isNotEmpty() }
        if (budgetMb <= 0 || speedServer == null) {
            ProbeState.speedBudget = null
            speedNote = if (budgetMb > 0) "Speed tests: off (no test server set)" else "Speed tests: off"
            return
        }
        ProbeState.speedBudget = SpeedRules.Budget.ofMb(budgetMb)
        speedOut = File(dir, "speedtests.jsonl").bufferedWriter()
        speedNote = "Speed tests: on, one per new area (about 1 km), at least 2 min apart"
        event("speedTests", JSONObject().put("server", speedServer).put("budgetMb", budgetMb).put("keySet", speedKey != null))
    }

    /** The SIM Android sends data over: the only one a Speed Test can measure. */
    private fun dataSim(): Sub? = SubscriptionManager.getDefaultDataSubscriptionId().let { id -> subs.firstOrNull { it.subId == id } }

    private fun dataSimNetwork(sub: Sub?): String = try {
        val sig = sub?.tm?.signalStrength
        GeoJsonExport.networkLabel(Dump.display(sub?.display),
            sig?.cellSignalStrengths?.any { it is android.telephony.CellSignalStrengthNr } == true,
            sig?.cellSignalStrengths?.any { it is android.telephony.CellSignalStrengthLte } == true, null)
    } catch (t: Throwable) { "Unknown" }

    /**
     * Where a test is: a GPS fix from the last 30 s, else the latest Wi-Fi/cell estimate (marked
     * "source": "fused"), else an older GPS fix. Drive readings don't use this (they stay GPS-only).
     */
    private fun testLocation(): Pair<Location, String>? {
        val gps = lastLoc
        val fused = lastFused
        return when {
            gps != null && PhoneLocation.ageMs(gps) <= PhoneLocation.GPS_FRESH_MS -> gps to PhoneLocation.SOURCE_GPS
            fused != null && PhoneLocation.ageMs(fused) <= 2 * 60_000L -> fused to PhoneLocation.SOURCE_FUSED
            gps != null -> gps to PhoneLocation.SOURCE_GPS
            else -> null
        }
    }

    private fun locationJson(): JSONObject? = testLocation()?.let { (loc, source) ->
        JSONObject().put("lat", loc.latitude).put("lon", loc.longitude).put("accuracyM", loc.accuracy)
            .put("source", source)
            .put("speedMps", if (loc.hasSpeed()) loc.speed else JSONObject.NULL)
            .put("speedAccuracyMps", if (loc.hasSpeedAccuracy()) loc.speedAccuracyMetersPerSecond else JSONObject.NULL)
    }

    /** @param gpsOnly true for deciding automatic tests, so a jumpy Wi-Fi/cell estimate can't start extra tests */
    private fun testArea(gpsOnly: Boolean = false): String? = (if (gpsOnly) lastLoc else testLocation()?.first)?.let { loc -> try { h3?.latLngToCellAddress(loc.latitude, loc.longitude, SpeedRules.TEST_AREA_RES) } catch (_: Throwable) { null } }

    /** Called each second: starts an automatic test when the rules allow one. */
    private fun maybeAutomaticTest(now: Long) {
        val budget = ProbeState.speedBudget ?: return
        val sim = dataSim()
        val onSatellite = (sim?.satellite()?.first?.connected == true) || (Build.VERSION.SDK_INT >= 35 && satNetworks.isNotEmpty())
        val area = testArea(gpsOnly = true)
        val blocker = SpeedRules.automaticBlocker(area, testedAreas, now, lastSpeedMs, onSatellite, budget.left, ProbeState.speedBusy)
        if (blocker != null) return
        testedAreas += area!!
        runSpeedTest(spot = false, video = false)
    }

    private fun spotTest(video: Boolean) {
        if (ProbeState.speedBusy) currentCancel?.set(true)   // a Spot Test takes over from an automatic one
        val budget = ProbeState.speedBudget
        if (speedServer == null || budget == null) {
            ProbeState.spotResult = JSONObject().put("connected", false).put("failure", "speed tests are off for this drive")
            return
        }
        if (budget.left <= 0) {
            ProbeState.spotResult = JSONObject().put("connected", false).put("failure", "Data Budget spent")
            return
        }
        ProbeState.spotRunning = if (video) "Video Uplink" else "Standard"
        runSpeedTest(spot = true, video = video)
    }

    /** Runs one Speed Test on its own thread, over the cellular network only, and records it. */
    private fun runSpeedTest(spot: Boolean, video: Boolean) {
        val server = speedServer ?: return
        val budget = ProbeState.speedBudget ?: return
        val startedWall = System.currentTimeMillis()
        lastSpeedMs = SystemClock.elapsedRealtime()
        val sim = dataSim()
        val start = JSONObject()
            .put("kind", if (spot) "spot" else "automatic")
            .put("profile", if (spot) (if (video) "Video Uplink" else "Standard") else JSONObject.NULL)
            .put("time", iso(startedWall))
            .put("inFccHours", SpeedRules.inFccHours(java.util.Calendar.getInstance()))
            .put("environment", if (spot) "stationary" else "in-vehicle")
            .put("phonePlacement", placement ?: JSONObject.NULL)
            .put("testArea", testArea() ?: JSONObject.NULL)
            .put("start", locationJson() ?: JSONObject.NULL)
            .put("dataSim", sim?.snapshot(SystemClock.elapsedRealtime()) ?: JSONObject.NULL)
            .put("network", dataSimNetwork(sim))
            .put("app", "Signal Probe " + packageManager.getPackageInfo(packageName, 0).versionName)
        val network = dataSimNetwork(sim)
        val inService = try { sim?.tm?.serviceState?.state == ServiceState.STATE_IN_SERVICE } catch (_: Throwable) { false }
        val cancel = java.util.concurrent.atomic.AtomicBoolean(false)
        currentCancel = cancel
        speedPending.incrementAndGet()
        ProbeState.speedBusy = true
        speedExec.execute {
            val t0 = SystemClock.elapsedRealtime()
            val result = try {
                if (sim == null || !inService) JSONObject().put("connected", false).put("failure", "no service")
                else withCellular { net ->
                    if (net == null) JSONObject().put("connected", false).put("failure", "no cellular data connection")
                    else SpeedTester(server, speedKey, open = { net.openConnection(it) as HttpURLConnection },
                        onBytes = { budget.add(it) }, shouldStop = { cancel.get() || !ProbeState.running }).run(video)
                }
            } catch (t: Throwable) {
                JSONObject().put("connected", false).put("failure", "error: ${t.javaClass.simpleName}")
            }
            if (cancel.get()) result.put("cancelled", true)
            main.post { finishSpeedTest(start, result, network, SystemClock.elapsedRealtime() - t0, spot) }
        }
    }

    /** Asks Android for the cellular data network even when Wi-Fi is on, runs [work] on it, then lets it go. */
    private fun <T> withCellular(work: (Network?) -> T): T {
        val cm = getSystemService(ConnectivityManager::class.java)
        val found = java.util.concurrent.LinkedBlockingQueue<Any>(1)
        val cb = object : ConnectivityManager.NetworkCallback() {
            override fun onAvailable(network: Network) { found.offer(network) }
            override fun onUnavailable() { found.offer(Unit) }
        }
        val request = NetworkRequest.Builder()
            .addTransportType(NetworkCapabilities.TRANSPORT_CELLULAR)
            .addCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
            .build()
        return try {
            cm.requestNetwork(request, cb, 10_000)
            work(found.poll(12, java.util.concurrent.TimeUnit.SECONDS) as? Network)
        } finally {
            try { cm.unregisterNetworkCallback(cb) } catch (_: Throwable) {}
        }
    }

    private fun finishSpeedTest(start: JSONObject, result: JSONObject, network: String, ms: Long, spot: Boolean) {
        ProbeState.speedBusy = speedPending.decrementAndGet() > 0
        val budget = ProbeState.speedBudget
        val r = SpeedTester.judge(result, network)
        val rec = JSONObject(start.toString())
        r.keys().forEach { k -> rec.put(k, r.get(k)) }
        rec.put("end", locationJson() ?: JSONObject.NULL).put("durationMs", ms)
            .put("budgetUsedBytes", budget?.usedBytes ?: JSONObject.NULL)
        speedOut?.let { write(it, rec) }
        lastSpeed = JSONObject().put("kind", rec.getString("kind")).put("summary", SpeedRules.summary(r))
            .put("connected", r.optBoolean("connected"))
        val at = SimpleDateFormat("h:mm a", Locale.US).format(Date())
        lastSpeedLine = "Last speed test ($at${if (spot) ", Spot Test" else ""}): ${SpeedRules.summary(r)}"
        event("speedTest", JSONObject().put("kind", rec.getString("kind")).put("summary", SpeedRules.summary(r)))
        if (spot) { ProbeState.spotRunning = null; ProbeState.spotResult = rec }
        if (budget?.crossedWarning() == true) {
            getSystemService(NotificationManager::class.java).notify(NOTIF_SPEED, Notification.Builder(this, CHANNEL)
                .setSmallIcon(android.R.drawable.ic_menu_compass)
                .setContentTitle("Speed tests: 80% of the Data Budget used")
                .setContentText(budget.line())
                .setContentIntent(PendingIntent.getActivity(this, 0, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE))
                .build())
        }
    }

    private fun speedLines(): String {
        val b = ProbeState.speedBudget ?: return speedNote
        return buildString {
            append(if (ProbeState.speedBusy) "Speed test running…" else speedNote)
            lastSpeedLine?.let { append("\n").append(it) }
            append("\n").append(b.line())
        }
    }

    // ---------- Per-SIM watcher ----------

    /** @param chosen the carrier the user named at Start, or null to use the phone's name */
    private inner class Sub(val subId: Int, val slot: Int, val carrier: String, val chosen: String?) {
        val tm: TelephonyManager = tmBase.createForSubscriptionId(subId)
        var display: TelephonyDisplayInfo? = null
        var lastSignalCb = 0L
        var lastCellsCb = 0L
        /** The newest registered cell from cell reports, which keep updating when the signal report stalls. */
        @Volatile var lastRegisteredCell: CellInfo? = null
        var signalCbCount = 0
        var cellsCbCount = 0
        /** Android 17+ carrier-satellite reports; null on older phones or if registration failed. */
        var ntn: NtnWatcher? = null
        var ntnError: String? = null
        /** The carrier's own name for its satellite network, from carrier settings (Android 16.1+). */
        val satDisplayName: String? = carrierSatelliteName(subId)

        private val cb = object : TelephonyCallback(),
            TelephonyCallback.SignalStrengthsListener,
            TelephonyCallback.CellInfoListener,
            TelephonyCallback.ServiceStateListener,
            TelephonyCallback.DisplayInfoListener {

            override fun onSignalStrengthsChanged(ss: SignalStrength) {
                lastSignalCb = SystemClock.elapsedRealtime(); signalCbCount++
                event("signal", JSONObject().put("slot", slot).put("signal", Dump.signal(ss)))
            }
            override fun onCellInfoChanged(cells: MutableList<CellInfo>) {
                lastCellsCb = SystemClock.elapsedRealtime(); cellsCbCount++
                cells.firstOrNull { it.isRegistered }?.let { lastRegisteredCell = it }
                event("cellInfo", JSONObject().put("slot", slot).put("count", cells.size)
                    .put("registered", JSONArray(cells.filter { it.isRegistered }.map { Dump.cell(it) })))
            }
            override fun onServiceStateChanged(s: ServiceState) {
                event("service", JSONObject().put("slot", slot).put("service", Dump.service(s)))
            }
            override fun onDisplayInfoChanged(d: TelephonyDisplayInfo) {
                display = d
                event("display", JSONObject().put("slot", slot).put("display", Dump.display(d)))
            }
        }

        fun start() {
            tm.registerTelephonyCallback(mainExecutor, cb)
            if (Build.VERSION.SDK_INT >= 37) {
                try {
                    ntn = NtnWatcher(tm) { field, value ->
                        event("carrierSatellite", JSONObject().put("slot", slot).put(field, value))
                    }.also { it.start(mainExecutor) }
                } catch (t: Throwable) {
                    ntn = null; ntnError = t.toString()
                    event("carrierSatellite", JSONObject().put("slot", slot).put("error", t.toString()))
                }
            }
        }
        fun stop() {
            tm.unregisterTelephonyCallback(cb)
            try { ntn?.stop() } catch (_: Throwable) {}
        }

        /** Ask the modem for fresh cell info; the reply time shows how Android throttles this. */
        fun requestRefresh() {
            val asked = SystemClock.elapsedRealtime()
            try {
                tm.requestCellInfoUpdate(mainExecutor, object : TelephonyManager.CellInfoCallback() {
                    override fun onCellInfo(cells: MutableList<CellInfo>) {
                        cells.firstOrNull { it.isRegistered }?.let { lastRegisteredCell = it }
                        event("refreshReply", JSONObject().put("slot", slot)
                            .put("waitMs", SystemClock.elapsedRealtime() - asked).put("count", cells.size)
                            .put("newestAgeMs", cells.minOfOrNull { SystemClock.elapsedRealtime() - it.timestampMillis }))
                    }
                    override fun onError(errorCode: Int, detail: Throwable?) {
                        event("refreshError", JSONObject().put("slot", slot).put("code", errorCode).put("detail", detail?.toString()))
                    }
                })
            } catch (t: Throwable) {
                event("refreshError", JSONObject().put("slot", slot).put("detail", t.toString()))
            }
        }

        fun snapshot(now: Long): JSONObject {
            val o = JSONObject().put("subId", subId).put("slot", slot).put("carrier", carrier)
            chosen?.let { o.put("carrierChosen", it) }
            try { o.put("signal", Dump.signal(tm.signalStrength)) } catch (t: Throwable) { o.put("signalError", t.toString()) }
            try { o.put("service", Dump.service(tm.serviceState)) } catch (t: Throwable) { o.put("serviceError", t.toString()) }
            o.put("display", Dump.display(display))
            val sat = satellite()
            o.put("satellite", JSONObject().put("connected", sat.first.connected)
                .put("detectedBy", sat.first.detectedBy ?: JSONObject.NULL).put("checks", sat.second))
            o.put("signalCallbackAgeMs", if (lastSignalCb == 0L) JSONObject.NULL else now - lastSignalCb)
            o.put("cellCallbackAgeMs", if (lastCellsCb == 0L) JSONObject.NULL else now - lastCellsCb)
            return o
        }

        /** Checks this SIM for a satellite connection; see Satellite.kt for the rules. */
        fun satellite(): Pair<Satellite.Verdict, JSONObject> {
            val ss = try { tm.serviceState } catch (t: Throwable) { null }
            var androidFlag: Boolean? = null
            var regFlag: Boolean? = null
            if (Build.VERSION.SDK_INT >= 35 && ss != null) {
                androidFlag = try { ss.isUsingNonTerrestrialNetwork } catch (t: Throwable) { null }
                regFlag = try { ss.networkRegistrationInfoList.any { it.isNonTerrestrialNetwork } } catch (t: Throwable) { null }
            }
            val name = Satellite.nameMatch(ss?.operatorAlphaLong, ss?.operatorAlphaShort)
            // From the registration, which stays current; the signal report's type can freeze (see SignalPick).
            val onFiveG = try {
                ss?.networkRegistrationInfoList?.any {
                    it.transportType == 1 && it.isRegistered && it.accessNetworkTechnology == TelephonyManager.NETWORK_TYPE_NR
                } == true
            } catch (t: Throwable) { false }
            val w = ntn
            val checks = JSONObject()
                .put("carrierSatelliteActive", w?.modeActive ?: JSONObject.NULL)
                .put("carrierSatelliteEligible", w?.eligible ?: JSONObject.NULL)
                .put("carrierSatelliteServices", w?.services?.let { JSONArray(it.toList()) } ?: JSONObject.NULL)
                .put("carrierSatelliteSignalLevel", w?.signalLevel ?: JSONObject.NULL)
                .put("carrierSatelliteName", satDisplayName ?: JSONObject.NULL)
                .put("androidFlag", androidFlag ?: JSONObject.NULL)
                .put("registrationFlag", regFlag ?: JSONObject.NULL)
                .put("networkName", ss?.operatorAlphaLong ?: JSONObject.NULL)
                .put("plmn", ss?.operatorNumeric ?: JSONObject.NULL)
                .put("nameMatch", name ?: JSONObject.NULL)
                .put("onFiveG", onFiveG)
            return Satellite.decide(w?.modeActive, androidFlag, regFlag, ss?.operatorAlphaLong, onFiveG) to checks
        }

        /** The signal line, from whichever report is newer: the signal report can stall for minutes with the screen off. */
        private fun freshHeadline(sig: android.telephony.SignalStrength?): String {
            val now = SystemClock.elapsedRealtime()
            val sigAge = sig?.let { now - it.timestampMillis }
            val cell = lastRegisteredCell
            val cellAge = cell?.let { now - it.timestampMillis }
            if (cell != null && cellAge != null && (sigAge == null || cellAge < sigAge) && sigAge?.let { it > 10_000 } != false) {
                return Dump.headline(cell.cellSignalStrength) + " (cell report, ${cellAge / 1000} s old)"
            }
            return Dump.headline(sig) + (sigAge?.takeIf { it > 10_000 }?.let { " (${it / 1000} s old)" } ?: "")
        }

        /** The SIM's block in the live readout. */
        fun headline(): String {
            val ss = try { tm.serviceState } catch (t: Throwable) { null }
            val state = ss?.state?.let { Dump.stateName(it) } ?: "Unknown"
            val sig = try { tm.signalStrength } catch (t: Throwable) { null }
            val hasNr = sig?.cellSignalStrengths?.any { it is android.telephony.CellSignalStrengthNr } == true
            val hasLte = sig?.cellSignalStrengths?.any { it is android.telephony.CellSignalStrengthLte } == true
            val network = GeoJsonExport.networkLabel(Dump.display(display), hasNr, hasLte, null)
            val (verdict, _) = satellite()
            val w = ntn
            val satLine = when {
                verdict.connected -> "Satellite: CONNECTED (${verdict.detectedBy})" +
                    (Satellite.validLevel(w?.signalLevel)?.let { ", signal ${NtnWatcher.levelName(it)}" } ?: "")
                w?.eligible == true -> "Satellite: available here (no towers), not connected"
                w != null -> "Satellite: not connected" + (satDisplayName?.let { " · carrier calls it \"$it\"" } ?: "")
                Build.VERSION.SDK_INT >= 37 -> "Satellite: not connected (Android 17 satellite reports failed: $ntnError)"
                Build.VERSION.SDK_INT >= 35 -> "Satellite: not connected"
                else -> "Satellite: not connected (name check only; Android 15+ checks directly)"
            }
            val name = ss?.operatorAlphaLong?.takeIf { it.isNotBlank() } ?: carrier
            return "SIM ${slot + 1} · $name\n$state · $network\n${freshHeadline(sig)}\n$satLine"
        }
    }

    // ---------- Location ----------

    private val locListener = LocationListener { lastLoc = it }

    private val gnssCallback = object : GnssStatus.Callback() {
        override fun onSatelliteStatusChanged(status: GnssStatus) {
            var used = 0; var cn0 = 0.0
            for (i in 0 until status.satelliteCount) if (status.usedInFix(i)) { used++; cn0 += status.getCn0DbHz(i) }
            gnss = JSONObject().put("visible", status.satelliteCount).put("used", used)
                .put("meanCn0Used", if (used > 0) cn0 / used else JSONObject.NULL)
        }
    }

    // ---------- Satellite data networks (Android 15+) ----------

    private val satNetworks = mutableSetOf<String>()
    private val lastNetDesc = mutableMapOf<String, String>()

    private val netCallback = object : ConnectivityManager.NetworkCallback() {
        override fun onCapabilitiesChanged(network: Network, caps: NetworkCapabilities) {
            val key = network.toString()
            val sat = Build.VERSION.SDK_INT >= 35 && caps.hasTransport(NetworkCapabilities.TRANSPORT_SATELLITE)
            if (sat) satNetworks += key else satNetworks -= key
            val transports = listOf(0 to "cellular", 1 to "wifi", 2 to "bluetooth", 3 to "ethernet", 4 to "vpn",
                8 to "usb", 10 to "satellite").filter { caps.hasTransport(it.first) }.joinToString(",") { it.second }
            val constrained = if (Build.VERSION.SDK_INT >= 36)
                !caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_BANDWIDTH_CONSTRAINED) else null
            val desc = "$transports|$constrained"
            if (lastNetDesc[key] != desc) {
                lastNetDesc[key] = desc
                event("network", JSONObject().put("network", key).put("transports", transports)
                    .put("satellite", sat).put("bandwidthConstrained", constrained ?: JSONObject.NULL))
            }
        }
        override fun onLost(network: Network) {
            val key = network.toString()
            satNetworks -= key; lastNetDesc -= key
            event("networkLost", JSONObject().put("network", key))
        }
    }

    // ---------- Satellite modem (Android 16+) ----------

    private fun startSatelliteWatch() {
        if (Build.VERSION.SDK_INT < 36) { satModemNote = "not available before Android 16"; return }
        try {
            val satManager = getSystemService(android.telephony.satellite.SatelliteManager::class.java)
            if (satManager == null) {
                satModemNote = "this phone doesn't offer it"
                event("satellite", JSONObject().put("available", false)); return
            }
            val l = android.telephony.satellite.SatelliteStateChangeListener { enabled ->
                satEnabled = enabled
                event("satellite", JSONObject().put("modemEnabled", enabled))
            }
            satManager.registerStateChangeListener(mainExecutor, l)
            satListener = l
        } catch (t: Throwable) {
            satModemNote = "error: ${t.javaClass.simpleName}"
            event("satellite", JSONObject().put("error", t.toString()))
        }
    }

    private fun stopSatelliteWatch() {
        if (Build.VERSION.SDK_INT < 36) return
        val l = satListener as? android.telephony.satellite.SatelliteStateChangeListener ?: return
        try { getSystemService(android.telephony.satellite.SatelliteManager::class.java)?.unregisterStateChangeListener(l) } catch (_: Throwable) {}
    }

    // ---------- The once-per-second record ----------

    private val tick = object : Runnable {
        override fun run() {
            if (!ProbeState.running) return
            val now = SystemClock.elapsedRealtime()
            val rec = JSONObject()
                .put("time", iso(System.currentTimeMillis()))
                .put("sinceStartMs", now - t0)
                .put("screenOn", getSystemService(PowerManager::class.java).isInteractive)

            val loc = lastLoc
            if (loc != null) {
                val l = JSONObject().put("lat", loc.latitude).put("lon", loc.longitude)
                    .put("accuracyM", loc.accuracy).put("ageMs", (SystemClock.elapsedRealtimeNanos() - loc.elapsedRealtimeNanos) / 1_000_000)
                if (loc.hasSpeed()) l.put("speedMps", loc.speed)
                if (loc.hasBearing()) l.put("bearing", loc.bearing)
                if (loc.hasAltitude()) l.put("altM", loc.altitude)
                rec.put("location", l)
                h3?.let { core ->
                    try {
                        rec.put("hex", JSONObject()
                            .put("road", core.latLngToCellAddress(loc.latitude, loc.longitude, 10))
                            .put("town", core.latLngToCellAddress(loc.latitude, loc.longitude, 11)))
                    } catch (t: Throwable) { rec.put("hexError", t.toString()) }
                }
            }
            rec.put("gnss", gnss)
            rec.put("satelliteModemEnabled", satEnabled)
            rec.put("satelliteNetwork", if (Build.VERSION.SDK_INT >= 35) satNetworks.isNotEmpty() else JSONObject.NULL)

            rec.put("subs", JSONArray(subs.map { it.snapshot(now) }))
            try {
                rec.put("cells", JSONArray(tmBase.allCellInfo.orEmpty().map { Dump.cell(it) }))
            } catch (t: Throwable) { rec.put("cellsError", t.toString()) }
            lastCheck?.let { rec.put("dataCheck", it); lastCheck = null }
            lastSpeed?.let { rec.put("speedTest", it); lastSpeed = null }

            write(ticks, rec)
            tickCount++
            feedLive(rec)

            // Ask for fresh cell info every 5 s (Android rate-limits this; the events log shows by how much).
            if (tickCount % 5 == 0) subs.forEach { it.requestRefresh() }
            maybeAutomaticTest(now)

            val text = buildString {
                append("Android ${Build.VERSION.RELEASE} (API ${Build.VERSION.SDK_INT}) · ${Build.MODEL}\n\n")
                subs.forEach { append(it.headline()).append("\n\n") }
                if (subs.isEmpty()) append("No active SIMs found.\n\n")
                append(if (loc == null) "GPS: waiting for a fix" else "GPS: ±${loc.accuracy.toInt()} m · ${gnss?.optInt("used") ?: "?"} satellites")
                if (loc == null || PhoneLocation.ageMs(loc) > PhoneLocation.GPS_FRESH_MS) lastFused?.let {
                    append("\nNo GPS: tests use the Wi-Fi/cell location ±${it.accuracy.toInt()} m (drive readings wait for GPS)")
                }
                append("\nSatellite data network: ")
                append(if (Build.VERSION.SDK_INT < 35) "not reported (needs Android 15)" else if (satNetworks.isEmpty()) "none" else "DETECTED")
                append("\nSatellite modem: ")
                append(when (satEnabled) { null -> satModemNote; true -> "ON"; false -> "off" })
                append("\nHexagon library: ${if (h3 != null) "OK" else "FAILED ($h3Error)"}")
                append("\n").append(liveLine())
                append("\n").append(autosaveNote)
                append("\n").append(speedLines())
                val secs = tickCount
                append("\n\nRecording ${"%d:%02d:%02d".format(secs / 3600, secs / 60 % 60, secs % 60)} · $eventCount modem updates")
            }
            ProbeState.status = text
            if (tickCount % 5 == 0) {
                getSystemService(NotificationManager::class.java)
                    .notify(NOTIF_ID, notification(subs.joinToString(" | ") { "SIM ${it.slot + 1}: " + it.headline().lines()[2].trim() } +
                        (if (live != null) " | " + liveLine().substringBefore(" · ") else "")))
            }
            main.postDelayed(this, 1000L - (SystemClock.elapsedRealtime() - now))
        }
    }

    // ---------- Data check every 30 s ----------

    private val dataCheck = object : Runnable {
        override fun run() {
            if (!ProbeState.running) return
            net.execute {
                val start = SystemClock.elapsedRealtime()
                val r = JSONObject()
                try {
                    val c = URL("https://www.gstatic.com/generate_204").openConnection() as HttpURLConnection
                    c.connectTimeout = 5000; c.readTimeout = 10000; c.useCaches = false
                    val code = c.responseCode
                    c.disconnect()
                    r.put("ok", code == 204).put("code", code)
                } catch (t: Throwable) {
                    r.put("ok", false).put("error", t.javaClass.simpleName)
                }
                r.put("ms", SystemClock.elapsedRealtime() - start)
                lastCheck = r
                main.post { event("dataCheck", r) }
            }
            main.postDelayed(this, 30_000L)
        }
    }

    // ---------- Output ----------

    private fun event(type: String, body: JSONObject) {
        if (!ProbeState.running) return
        body.put("event", type).put("time", iso(System.currentTimeMillis()))
            .put("sinceStartMs", SystemClock.elapsedRealtime() - t0)
        write(events, body)
        eventCount++
    }

    private fun write(w: BufferedWriter, o: JSONObject) {
        try { w.write(o.toString()); w.newLine(); w.flush() } catch (_: Throwable) {}
    }

    /**
     * Every carrier setting whose name mentions satellite or NTN, e.g. whether the carrier supports
     * satellite at all, its satellite network codes, which apps may use satellite data. Read once per run.
     */
    private fun carrierSatelliteSettings(subId: Int): JSONObject {
        val o = JSONObject()
        try {
            val bundle = getSystemService(android.telephony.CarrierConfigManager::class.java)?.getConfigForSubId(subId) ?: return o
            bundle.keySet().filter { it.contains("satellite", true) || it.contains("ntn", true) }.sorted().forEach { k ->
                @Suppress("DEPRECATION") o.put(k, jsonValue(bundle.get(k)))
            }
        } catch (t: Throwable) { o.put("error", t.toString()) }
        return o
    }

    private fun jsonValue(v: Any?): Any = when (v) {
        null -> JSONObject.NULL
        is IntArray -> JSONArray(v.toList())
        is LongArray -> JSONArray(v.toList())
        is BooleanArray -> JSONArray(v.toList())
        is Array<*> -> JSONArray(v.map { jsonValue(it) })
        is android.os.PersistableBundle -> JSONObject().also { b ->
            @Suppress("DEPRECATION") v.keySet().forEach { k -> b.put(k, jsonValue(v.get(k))) }
        }
        else -> v
    }

    private fun carrierSatelliteName(subId: Int): String? = try {
        if (Build.VERSION.SDK_INT >= 36) getSystemService(android.telephony.CarrierConfigManager::class.java)
            ?.getConfigForSubId(subId)?.getString("satellite_display_name_string")?.takeIf { it.isNotBlank() }
        else null
    } catch (t: Throwable) { null }

    private fun deviceInfo(infos: List<android.telephony.SubscriptionInfo>): JSONObject {
        val o = JSONObject()
            .put("manufacturer", Build.MANUFACTURER).put("model", Build.MODEL).put("device", Build.DEVICE)
            .put("android", Build.VERSION.RELEASE).put("sdk", Build.VERSION.SDK_INT)
            .put("securityPatch", Build.VERSION.SECURITY_PATCH)
            .put("probeVersion", packageManager.getPackageInfo(packageName, 0).versionName)
            .put("startedAt", iso(System.currentTimeMillis()))
            .put("activeModems", tmBase.activeModemCount)
            .put("defaultDataSubId", SubscriptionManager.getDefaultDataSubscriptionId())
            .put("hexLibrary", if (h3 != null) "loaded" else "failed: $h3Error")
            .put("satelliteChecksAvailable", JSONObject()
                .put("androidFlag", Build.VERSION.SDK_INT >= 35)
                .put("satelliteDataNetwork", Build.VERSION.SDK_INT >= 35)
                .put("satelliteModemState", Build.VERSION.SDK_INT >= 36)
                .put("networkName", true))
        o.put("sims", JSONArray(infos.map {
            JSONObject().put("subId", it.subscriptionId).put("slot", it.simSlotIndex)
                .put("satelliteOnly", if (Build.VERSION.SDK_INT >= 35) it.isOnlyNonTerrestrialNetwork else JSONObject.NULL)
                .put("carrierSatelliteSettings", carrierSatelliteSettings(it.subscriptionId))
                .put("carrier", it.carrierName?.toString()).put("displayName", it.displayName?.toString())
                .put("carrierChosen", CarrierChoice.load(getSharedPreferences("settings", MODE_PRIVATE), it.subscriptionId) ?: JSONObject.NULL)
                .put("mcc", it.mccString).put("mnc", it.mncString)
                .put("eSim", it.isEmbedded).put("opportunistic", it.isOpportunistic)
        }))
        return o
    }

    override fun onDestroy() {
        if (ProbeState.running) {
            event("stop", JSONObject().put("ticks", tickCount))
            // Keeps a rename made during the drive, and the placement chosen at Start.
            ProbeState.runDir?.let { try { RunMeta.load(it).let { m -> m.copy(name = m.name ?: driveName, durationSec = tickCount) }.save(it) } catch (_: Throwable) {} }
            ProbeState.running = false
            main.removeCallbacksAndMessages(null)
            subs.forEach { try { it.stop() } catch (_: Throwable) {} }
            try { lm.removeUpdates(locListener); lm.unregisterGnssStatusCallback(gnssCallback) } catch (_: Throwable) {}
            try { com.google.android.gms.location.LocationServices.getFusedLocationProviderClient(this).removeLocationUpdates(fusedCallback) } catch (_: Throwable) {}
            stopSatelliteWatch()
            try { getSystemService(ConnectivityManager::class.java).unregisterNetworkCallback(netCallback) } catch (_: Throwable) {}
            currentCancel?.set(true)
            ProbeState.speedBusy = false; ProbeState.spotRunning = null; ProbeState.speedBudget = null
            try { ticks.close(); events.close() } catch (_: Throwable) {}
            speedExec.execute { try { speedOut?.close() } catch (_: Throwable) {} }
            liveExec?.let { e -> e.execute { liveLink?.close() }; e.shutdown() }
            if (wake.isHeld) wake.release()
            ProbeState.status = "Stopped after ${tickCount / 60} min ${tickCount % 60} s. Tap it under Recordings to export.\n\nSaving to Downloads/SignalProbe…"
            // The finished drive replaces the last auto-save, so Downloads always holds the whole drive.
            ProbeState.runDir?.let { dir ->
                if (liveMission != null) DriveSync.queue(dir)
                saver.execute {
                    saveZip(dir, finished = true)
                    if (liveMission != null) DriveSync.sendPending(applicationContext)
                }
            }
        }
        net.shutdown()
        saver.shutdown()
        speedExec.shutdown()
        super.onDestroy()
    }

    companion object {
        private const val CHANNEL = "recording"
        private const val NOTIF_ID = 1
        private const val NOTIF_SPEED = 2

        private val isoFmt = SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss.SSS'Z'", Locale.US).apply { timeZone = TimeZone.getTimeZone("UTC") }
        fun iso(ms: Long): String = synchronized(isoFmt) { isoFmt.format(Date(ms)) }

        const val EXTRA_NAME = "name"
        const val EXTRA_LIVE_M = "liveSpacingMeters"
        const val EXTRA_KEEP_MIN = "liveKeepMinutes"
        const val EXTRA_PLACEMENT = "placement"
        const val EXTRA_SPEED_MB = "speedBudgetMb"
        const val EXTRA_VIDEO = "video"
        const val ACTION_SPOT = "spotTest"
        const val ACTION_CANCEL_SPOT = "cancelSpotTest"
        const val ACTION_RAISE_BUDGET = "raiseBudget"
        fun start(ctx: Context, name: String?, liveSpacingM: Int = 0, placement: String? = null, speedBudgetMb: Int = 0, keepMin: Int = LiveFeed.DEFAULT_KEEP_MIN) =
            ctx.startForegroundService(Intent(ctx, ProbeService::class.java).putExtra(EXTRA_NAME, name)
                .putExtra(EXTRA_LIVE_M, liveSpacingM).putExtra(EXTRA_KEEP_MIN, keepMin)
                .putExtra(EXTRA_PLACEMENT, placement).putExtra(EXTRA_SPEED_MB, speedBudgetMb))
        /** The app is on screen when these are sent, so a plain start is allowed. */
        fun spotTest(ctx: Context, video: Boolean) =
            ctx.startService(Intent(ctx, ProbeService::class.java).setAction(ACTION_SPOT).putExtra(EXTRA_VIDEO, video))
        fun cancelSpotTest(ctx: Context) = ctx.startService(Intent(ctx, ProbeService::class.java).setAction(ACTION_CANCEL_SPOT))
        fun raiseBudget(ctx: Context, mb: Int) =
            ctx.startService(Intent(ctx, ProbeService::class.java).setAction(ACTION_RAISE_BUDGET).putExtra(EXTRA_SPEED_MB, mb))
        fun stop(ctx: Context) = ctx.stopService(Intent(ctx, ProbeService::class.java))
    }
}
