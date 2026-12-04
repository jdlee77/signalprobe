package gov.oregon.odem.signalprobe

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlin.math.floor

/*
 * Small readers for recorded JSON. A key that is missing and a key set to null both read as null,
 * so a recording from any app version reads the same on the phone and in the viewer.
 */

fun JsonObject?.obj(key: String): JsonObject? = this?.get(key) as? JsonObject
fun JsonObject?.arr(key: String): JsonArray? = this?.get(key) as? JsonArray
private fun JsonObject?.prim(key: String): JsonPrimitive? = (this?.get(key) as? JsonPrimitive)?.takeIf { it !is JsonNull }
fun JsonObject?.str(key: String): String? = prim(key)?.content
// Recorded whole numbers (times, ages, dBm) fit a Double exactly, and reading them as a Double first
// is far faster in a browser, where Kotlin's Long is slow to parse. Bigger values take the exact path.
fun JsonObject?.long(key: String): Long? = prim(key)?.content?.let { s ->
    val d = s.toDoubleOrNull()
    if (d != null && d == floor(d) && d > -9.0e15 && d < 9.0e15) d.toLong() else s.toLongOrNull() ?: d?.toLong()
}
fun JsonObject?.int(key: String): Int? = long(key)?.toInt()
fun JsonObject?.double(key: String): Double? = prim(key)?.content?.toDoubleOrNull()
fun JsonObject?.bool(key: String): Boolean? = when (prim(key)?.content?.lowercase()) { "true" -> true; "false" -> false; else -> null }

/** A text value, or JSON null. */
internal fun js(s: String?): JsonElement = if (s == null) JsonNull else JsonPrimitive(s)
internal fun js(n: Long?): JsonElement = if (n == null) JsonNull else JsonPrimitive(n)
internal fun js(n: Int?): JsonElement = if (n == null) JsonNull else JsonPrimitive(n)

/** A number written the same on the phone and in a browser: whole numbers without ".0". */
internal fun num(d: Double): JsonElement =
    if (d == floor(d) && d > -1e15 && d < 1e15) JsonPrimitive(d.toLong()) else JsonPrimitive(d)
