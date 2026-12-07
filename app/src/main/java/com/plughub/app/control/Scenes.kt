package com.plughub.app.control

import com.plughub.core.net.LenientJson
import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.ListSerializer

/** One step of a scene: switch [deviceId] (outlet [channel], or all outlets if -1) [on]/off. */
@Serializable
data class SceneAction(val deviceId: String, val channel: Int = -1, val on: Boolean)

object SceneCodec {
    private val ser = ListSerializer(SceneAction.serializer())
    fun encode(actions: List<SceneAction>): String = LenientJson.encodeToString(ser, actions)
    fun decode(json: String): List<SceneAction> = runCatching { LenientJson.decodeFromString(ser, json) }.getOrDefault(emptyList())
}
