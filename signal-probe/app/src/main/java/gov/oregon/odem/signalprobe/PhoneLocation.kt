package gov.oregon.odem.signalprobe

import android.annotation.SuppressLint
import android.content.Context
import android.location.Location
import android.os.SystemClock
import com.google.android.gms.location.LocationServices
import com.google.android.gms.location.Priority
import com.google.android.gms.tasks.CancellationTokenSource
import com.google.android.gms.tasks.Tasks
import java.util.concurrent.TimeUnit

/**
 * Where the phone is for one-off points (TAK test point, Spot Tests, speed tests): a recent GPS fix
 * when there is one, otherwise Google's fused location, which uses Wi-Fi and cell towers and works
 * indoors but is often 10-50 m off (issue #37). Drive readings never use this: they stay GPS-only,
 * so a guess can't put a dead zone on the wrong road.
 */
object PhoneLocation {
    /** A GPS fix older than this is no longer "here". */
    const val GPS_FRESH_MS = 30_000L
    const val SOURCE_GPS = "gps"
    const val SOURCE_FUSED = "fused"

    fun ageMs(loc: Location) = (SystemClock.elapsedRealtimeNanos() - loc.elapsedRealtimeNanos) / 1_000_000

    /** Plain words for a location's source, e.g. "Wi-Fi/cell estimate ±40 m". */
    fun label(source: String?, accuracyM: Double?): String {
        val acc = accuracyM?.let { " ±${it.toInt()} m" } ?: ""
        return if (source == SOURCE_FUSED) "Wi-Fi/cell estimate$acc" else "GPS$acc"
    }

    /**
     * Google's best current position, waiting up to [timeoutMs]; null if Google Play services can't
     * give one. Blocking: call off the main thread. Needs location permission.
     */
    @SuppressLint("MissingPermission")
    fun fusedNow(ctx: Context, timeoutMs: Long = 10_000): Location? = try {
        val token = CancellationTokenSource()
        val task = LocationServices.getFusedLocationProviderClient(ctx)
            .getCurrentLocation(Priority.PRIORITY_HIGH_ACCURACY, token.token)
        try { Tasks.await(task, timeoutMs, TimeUnit.MILLISECONDS) } finally { token.cancel() }
    } catch (_: Exception) { null }
}
