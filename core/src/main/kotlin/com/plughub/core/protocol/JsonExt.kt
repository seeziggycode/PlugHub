package com.plughub.core.protocol

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.intOrNull

fun JsonElement?.obj(): JsonObject? = this as? JsonObject
fun JsonElement?.arr(): JsonArray? = this as? JsonArray
fun JsonElement?.str(): String? = (this as? JsonPrimitive)?.contentOrNull
fun JsonElement?.int(): Int? = (this as? JsonPrimitive)?.intOrNull ?: (this as? JsonPrimitive)?.doubleOrNull?.toInt()
fun JsonElement?.dbl(): Double? = (this as? JsonPrimitive)?.doubleOrNull
fun JsonElement?.bool(): Boolean? = (this as? JsonPrimitive)?.let { p ->
    p.booleanOrNull ?: when (p.contentOrNull?.lowercase()) {
        "on", "1", "true" -> true
        "off", "0", "false" -> false
        else -> null
    }
}

operator fun JsonElement?.get(key: String): JsonElement? = (this as? JsonObject)?.get(key)

/**
 * Dotted path lookup: "StatusSNS.ENERGY.Power", "relays.0.ison", "data[0].on".
 */
fun JsonElement?.at(path: String): JsonElement? {
    var cur: JsonElement? = this
    for (raw in path.replace("[", ".").replace("]", "").split('.').filter { it.isNotEmpty() }) {
        cur = when (cur) {
            is JsonObject -> cur[raw]
            is JsonArray -> raw.toIntOrNull()?.let { cur.getOrNull(it) }
            else -> null
        }
    }
    return cur
}
