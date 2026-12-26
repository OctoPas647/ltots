package com.ltots.app.data

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

// Reading a saved file's fields. A field that's missing or of another kind is null, so the reader
// says what it means then; numbers and booleans written as text count too.

internal fun JsonObject.obj(key: String): JsonObject? = get(key) as? JsonObject
internal fun JsonObject.array(key: String): JsonArray? = get(key) as? JsonArray
internal fun JsonObject.text(key: String): String? = primitive(key)?.content
internal fun JsonObject.bool(key: String): Boolean? = text(key)?.lowercase()?.toBooleanStrictOrNull()
internal fun JsonObject.double(key: String): Double? = text(key)?.toDoubleOrNull()
internal fun JsonObject.float(key: String): Float? = double(key)?.toFloat()
internal fun JsonObject.long(key: String): Long? = text(key)?.let { it.toLongOrNull() ?: it.toDoubleOrNull()?.toLong() }
internal fun JsonObject.int(key: String): Int? = long(key)?.toInt()

private fun JsonObject.primitive(key: String): JsonPrimitive? = (get(key) as? JsonPrimitive)?.takeIf { it !is JsonNull }

/** An object of the fields that have a value, in this order. */
internal fun jsonOf(vararg fields: Pair<String, Any?>): JsonObject {
    val out = LinkedHashMap<String, JsonElement>()
    for ((key, value) in fields) out[key] = when (value) {
        null -> continue
        is JsonElement -> value
        is String -> JsonPrimitive(value)
        is Boolean -> JsonPrimitive(value)
        is Number -> JsonPrimitive(value)
        else -> throw IllegalArgumentException("$key: not a JSON value")
    }
    return JsonObject(out)
}
