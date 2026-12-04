@file:OptIn(ExperimentalJsExport::class)

package gov.oregon.odem.signalprobe

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

/**
 * What the Drive Test Viewer calls: a recording's ticks.jsonl text in, its Map Layers out as JSON
 * text, {"skippedNoGps": n, "layers": [{"title", "slot", "link", "features": [...]}]}, each feature
 * a GeoJSON Feature exactly as the app exports it.
 */
@JsExport
fun mapLayers(ticksJsonl: String, deviceJson: String?, drive: String, minSpacingM: Double): String {
    val c = MapPoints.collect(ticksJsonl.lineSequence(), drive, MapPoints.homePlmns(deviceJson), minSpacingM)
    return JsonObject(mapOf(
        "skippedNoGps" to JsonPrimitive(c.skippedNoGps),
        "layers" to JsonArray(c.layers.map { l ->
            JsonObject(mapOf(
                "title" to JsonPrimitive(l.title),
                "slot" to JsonPrimitive(l.slot),
                "link" to JsonPrimitive(l.link.label),
                "features" to JsonArray(l.points.map { it.feature }),
            ))
        }),
    )).toString()
}
