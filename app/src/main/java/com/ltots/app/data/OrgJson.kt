package com.ltots.app.data

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import org.json.JSONArray
import org.json.JSONObject

// Between Android's JSON (what the app uses) and the one the shared code uses.

internal fun JsonObject.toOrgJson(): JSONObject = JSONObject().also { o -> forEach { (k, v) -> o.put(k, v.toOrg()) } }

private fun JsonElement.toOrg(): Any = when (this) {
    is JsonObject -> toOrgJson()
    is JsonArray -> JSONArray().also { a -> forEach { a.put(it.toOrg()) } }
    is JsonNull -> JSONObject.NULL
    is JsonPrimitive -> if (isString) content else content.toBooleanStrictOrNull() ?: content.toLongOrNull() ?: content.toDouble()
}

internal fun JSONObject.toJsonObject(): JsonObject = JsonObject(keys().asSequence().associateWith { get(it).toShared() })

private fun Any.toShared(): JsonElement = when (this) {
    is JSONObject -> toJsonObject()
    is JSONArray -> JsonArray(List(length()) { get(it).toShared() })
    is Boolean -> JsonPrimitive(this)
    is Number -> JsonPrimitive(this)
    JSONObject.NULL -> JsonNull
    else -> JsonPrimitive(toString())
}
