package mayday.shared.infrastructure.json

import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull

fun JsonObject.text(key: String): String? = (this[key] as? JsonPrimitive)?.contentOrNull

fun JsonObject.flag(key: String): Boolean = (this[key] as? JsonPrimitive)?.booleanOrNull == true

/** The object at [key], or an empty one. */
fun JsonObject.child(key: String): JsonObject = this[key] as? JsonObject ?: JsonObject(emptyMap())
