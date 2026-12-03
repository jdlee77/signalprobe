package gov.oregon.odem.signalprobe

import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import kotlin.math.cos
import kotlin.math.sqrt

/**
 * Turns a recording's ticks.jsonl into one GeoJSON file per SIM, for SARTopo/CalTopo or ArcGIS.
 *
 * Each point carries its color in "marker-color" (which CalTopo reads), a short "title", a
 * human-readable "description" (shown in CalTopo pop-ups), and every value as its own property
 * (shown in ArcGIS pop-ups).
 *
 * To keep the map responsive, a point is written only when the phone has moved [minSpacingM]
 * since the last point for that SIM, or the color/status changed. Dead zone edges are never thinned.
 */
object GeoJsonExport {

    data class Result(val files: List<File>, val pointsPerFile: List<Int>, val skippedNoGps: Int)

    /** One SIM's map points, already thinned. Each feature's "properties" hold every value. */
    class Layer(val slot: Int, val carrier: String, val features: JSONArray)
    class Collected(val layers: List<Layer>, val skippedNoGps: Int)

    fun export(runDir: File, outDir: File, minSpacingM: Double = 50.0): Result {
        outDir.mkdirs()
        val c = collect(runDir, minSpacingM)
        val files = c.layers.map { layer ->
            File(outDir, "${baseName(runDir, layer)}.geojson").apply {
                writeText(JSONObject().put("type", "FeatureCollection").put("features", layer.features).toString())
            }
        }
        return Result(files, c.layers.map { it.features.length() }, c.skippedNoGps)
    }

    /** File name shared by every export format, without extension. */
    fun baseName(runDir: File, layer: Layer) = "${runBaseName(runDir)}-SIM${layer.slot + 1}-${safe(layer.carrier)}"

    /** "SignalProbe-Hwy-20-Sisters-20261203-190000" when named, else "SignalProbe-20261203-190000". */
    fun runBaseName(runDir: File): String {
        val label = RunMeta.load(runDir).name?.let { RunMeta.safe(it) }?.takeIf { it.isNotEmpty() }
        return if (label == null) "SignalProbe-${runDir.name}" else "SignalProbe-$label-${runDir.name}"
    }

    /** Reads ticks.jsonl into per-SIM point layers, used by both the GeoJSON and KMZ exports. */
    fun collect(runDir: File, minSpacingM: Double = 50.0): Collected {
        val bySim = linkedMapOf<Int, SimLayer>()   // key: SIM slot
        var skippedNoGps = 0
        val drive = RunMeta.displayName(runDir)

        File(runDir, "ticks.jsonl").forEachLine { line ->
            val tick = try { JSONObject(line) } catch (_: Exception) { return@forEachLine }
            val loc = tick.optJSONObject("location")
            if (loc == null || loc.optLong("ageMs", 0) > 10_000) { skippedNoGps++; return@forEachLine }
            val lat = loc.getDouble("lat"); val lon = loc.getDouble("lon")
            val subs = tick.optJSONArray("subs") ?: return@forEachLine
            for (i in 0 until subs.length()) {
                val sub = subs.getJSONObject(i)
                val slot = sub.optInt("slot")
                val layer = bySim.getOrPut(slot) { SimLayer(slot, sub.optString("carrier", "SIM")) }
                val f = feature(tick, sub, lat, lon, drive) ?: continue
                layer.offer(f, lat, lon, minSpacingM)
            }
        }
        return Collected(bySim.values.map { Layer(it.slot, it.carrier, it.features) }, skippedNoGps)
    }

    private class SimLayer(val slot: Int, val carrier: String) {
        val features = JSONArray()
        private var lastLat = Double.NaN
        private var lastLon = Double.NaN
        private var lastBand: String? = null

        fun offer(f: JSONObject, lat: Double, lon: Double, minSpacingM: Double) {
            val band = f.getJSONObject("properties").getString("marker-color")
            val moved = lastLat.isNaN() || metersBetween(lastLat, lastLon, lat, lon) >= minSpacingM
            if (moved || band != lastBand) {
                features.put(f); lastLat = lat; lastLon = lon; lastBand = band
            }
        }
    }

    private fun feature(tick: JSONObject, sub: JSONObject, lat: Double, lon: Double, drive: String): JSONObject? {
        val service = sub.optJSONObject("service")
        val state = service?.let { if (it.has("state")) it.getInt("state") else null }
        var lte: JSONObject? = null; var nr: JSONObject? = null; var legacyRat: String? = null
        sub.optJSONObject("signal")?.optJSONArray("parts")?.let { parts ->
            for (i in 0 until parts.length()) {
                val p = parts.getJSONObject(i)
                when (p.optString("rat")) { "LTE" -> lte = p; "NR" -> nr = p; else -> legacyRat = p.optString("rat") }
            }
        }
        val c = ColorBand.classify(state, lte.int("rsrp"), nr.int("ssRsrp")) ?: return null
        val satObj = sub.optJSONObject("satellite")
        val satellite = satObj?.optBoolean("connected", false) == true || service?.optBoolean("nonTerrestrial", false) == true
        // With no service, the last-seen network type would be misleading.
        val network = if (c.status == ServiceStatus.NO_SERVICE) "None"
            else networkLabel(sub.optJSONObject("display"), nr != null, lte != null, legacyRat)
        val carrier = service?.optString("operator").orEmpty().ifEmpty { sub.optString("carrier") }

        val p = JSONObject()
            .put("drive", drive)
            .put("time", tick.optString("time"))
            .put("sim", sub.optInt("slot") + 1)
            .put("carrier", carrier)
            .put("network", network)
            .put("linkType", if (satellite) "Satellite" else "Terrestrial")
            .put("satelliteDetectedBy", satObj?.optString("detectedBy")?.takeIf { satellite && it.isNotEmpty() && it != "null" }
                ?: if (satellite) "Android flag" else JSONObject.NULL)
            .put("satelliteSignal", satObj?.optJSONObject("checks")?.let { ch ->
                if (!satellite || ch.isNull("carrierSatelliteSignalLevel")) null
                else NtnWatcher.levelName(ch.getInt("carrierSatelliteSignalLevel"))
            } ?: JSONObject.NULL)
            .put("serviceStatus", c.status.label)
            .put("colorBand", c.band.label)
            .put("signalMetric", c.metric ?: JSONObject.NULL)
            .put("signalDbm", c.value ?: JSONObject.NULL)
            .put("lteRsrp", lte.int("rsrp") ?: JSONObject.NULL)
            .put("lteRsrq", lte.int("rsrq") ?: JSONObject.NULL)
            .put("lteSinr", lte.int("rssnr") ?: JSONObject.NULL)
            .put("nrSsRsrp", nr.int("ssRsrp") ?: JSONObject.NULL)
            .put("nrSsSinr", nr.int("ssSinr") ?: JSONObject.NULL)
            .put("signalAgeMs", sub.optJSONObject("signal")?.opt("ageMs") ?: JSONObject.NULL)
            .put("gpsAccuracyM", tick.getJSONObject("location").opt("accuracyM"))
            .put("speedMph", tick.getJSONObject("location").optDouble("speedMps", Double.NaN)
                .let { if (it.isNaN()) JSONObject.NULL else Math.round(it * 2.23694) })
            .put("roadHex", tick.optJSONObject("hex")?.optString("road") ?: JSONObject.NULL)
            .put("townHex", tick.optJSONObject("hex")?.optString("town") ?: JSONObject.NULL)
        tick.optJSONObject("dataCheck")?.let {
            p.put("dataCheckOk", it.optBoolean("ok")).put("dataCheckMs", it.optLong("ms"))
        }

        val dbm = c.value?.let { "$it dBm" } ?: c.status.label
        p.put("title", "${if (satellite) "SAT " else ""}$dbm $carrier")
        p.put("description", buildString {
            append("$drive\n${p.getString("time")}\n")
            append("SIM ${p.getInt("sim")}: $carrier, $network, ${p.getString("linkType")}\n")
            append("Status: ${c.status.label} (${c.band.label})\n")
            if (lte != null) append("LTE RSRP ${v(lte.int("rsrp"))}, RSRQ ${v(lte.int("rsrq"))}, SINR ${v(lte.int("rssnr"))}\n")
            if (nr != null) append("5G SS-RSRP ${v(nr.int("ssRsrp"))}, SINR ${v(nr.int("ssSinr"))}\n")
            append("GPS ±${p.opt("gpsAccuracyM")} m")
            if (p.has("dataCheckOk")) append("\nData check: ${if (p.getBoolean("dataCheckOk")) "OK" else "FAILED"} (${p.getLong("dataCheckMs")} ms)")
        })
        p.put("marker-color", c.band.hex)
        p.put("marker-symbol", "point")

        return JSONObject().put("type", "Feature")
            .put("geometry", JSONObject().put("type", "Point").put("coordinates", JSONArray().put(lon).put(lat)))
            .put("properties", p)
    }

    /** TelephonyManager network types: 13 LTE, 20 NR; display override 3 = 5G NSA, 5 = 5G+ / mmWave. */
    fun networkLabel(display: JSONObject?, hasNr: Boolean, hasLte: Boolean, legacy: String?): String {
        val type = display?.optInt("networkType", 0) ?: 0
        val override = display?.optInt("override", 0) ?: 0
        return when {
            type == 20 -> "5G SA"
            override == 5 -> "5G+ (NSA)"
            override == 3 -> "5G NSA"
            type == 13 || hasLte -> if (hasNr) "5G NSA" else "LTE"
            hasNr -> "5G"
            type in listOf(3, 8, 9, 10, 15) || legacy == "WCDMA" -> "3G"
            type in listOf(1, 2, 16) || legacy == "GSM" -> "2G"
            else -> "Unknown"
        }
    }

    private fun JSONObject?.int(key: String): Int? =
        if (this == null || !has(key) || isNull(key)) null else optInt(key)

    private fun v(x: Int?) = x?.toString() ?: "--"

    private fun safe(s: String) = s.replace(Regex("[^A-Za-z0-9]+"), "-").trim('-').ifEmpty { "SIM" }

    private fun metersBetween(lat1: Double, lon1: Double, lat2: Double, lon2: Double): Double {
        val r = 6_371_000.0
        val dLat = Math.toRadians(lat2 - lat1)
        val dLon = Math.toRadians(lon2 - lon1) * cos(Math.toRadians((lat1 + lat2) / 2))
        return r * sqrt(dLat * dLat + dLon * dLon)
    }
}
