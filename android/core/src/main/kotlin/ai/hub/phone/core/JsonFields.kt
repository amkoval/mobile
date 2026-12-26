package ai.hub.phone.core

import java.time.Instant
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.intOrNull

// Lenient reads of the hub's JSON: a missing or mistyped field is null, never an exception.

/** The text as a JSON object, or an [IllegalArgumentException] with [unreadable]. */
internal fun jsonObject(text: String, unreadable: String): JsonObject =
    runCatching { Json.parseToJsonElement(text) as? JsonObject }.getOrNull() ?: throw IllegalArgumentException(unreadable)

internal fun JsonObject.string(name: String) = (this[name] as? JsonPrimitive)?.contentOrNull
internal fun JsonObject.int(name: String) = (this[name] as? JsonPrimitive)?.intOrNull
internal fun JsonObject.double(name: String) = (this[name] as? JsonPrimitive)?.doubleOrNull
internal fun JsonObject.flag(name: String) = (this[name] as? JsonPrimitive)?.booleanOrNull
internal fun JsonObject.time(name: String) = string(name)?.let { runCatching { Instant.parse(it).toEpochMilli() }.getOrNull() }
internal fun JsonObject.objects(name: String) = (this[name] as? JsonArray)?.filterIsInstance<JsonObject>().orEmpty()
