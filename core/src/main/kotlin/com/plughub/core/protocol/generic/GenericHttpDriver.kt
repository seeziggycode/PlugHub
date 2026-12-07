package com.plughub.core.protocol.generic

import com.plughub.core.driver.DiscoveryEnv
import com.plughub.core.driver.PlugDriver
import com.plughub.core.driver.PlugException
import com.plughub.core.model.Brand
import com.plughub.core.model.Capability
import com.plughub.core.model.DeviceConfig
import com.plughub.core.model.DiscoveredDevice
import com.plughub.core.model.PlugState
import com.plughub.core.net.LanHttp
import com.plughub.core.net.exec
import com.plughub.core.net.parseJsonOrNull
import com.plughub.core.protocol.at
import com.plughub.core.protocol.dbl
import com.plughub.core.util.ProtocolLog
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import okhttp3.MediaType.Companion.toMediaTypeOrNull
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.util.UUID

/**
 * The escape hatch: user-defined URLs. extras:
 *  generic.onUrl, generic.offUrl, generic.statusUrl  (required: on/off)
 *  generic.method          GET (default) | POST | PUT
 *  generic.onBody, generic.offBody, generic.contentType
 *  generic.statePath       JSON path to the on/off value, e.g. "POWER" or "relays.0.ison"
 *  generic.stateRegex      alternative: regex whose first group (or match) means "on"
 *  generic.onValue         what counts as on (default: true|on|1, case-insensitive)
 *  generic.powerPath       optional JSON path to watts
 */
class GenericHttpDriver(private val log: ProtocolLog) : PlugDriver {
    override val brands = setOf(Brand.GENERIC_HTTP)

    override fun discover(env: DiscoveryEnv): Flow<DiscoveredDevice> = emptyFlow()
    override suspend fun probe(host: String, env: DiscoveryEnv): DiscoveredDevice? = null

    private fun client(d: DeviceConfig) = LanHttp.withBasicAuth(d.credentials.username, d.credentials.password)

    private suspend fun call(d: DeviceConfig, url: String, body: String?): String {
        val method = d.extra(K_METHOD)?.uppercase() ?: "GET"
        val req = Request.Builder().url(url).apply {
            if (method == "GET" && body.isNullOrEmpty()) get()
            else method(if (method == "GET") "POST" else method, (body ?: "").toRequestBody((d.extra(K_CONTENT_TYPE) ?: "application/json").toMediaTypeOrNull()))
        }.build()
        val r = client(d).exec(req, log, d.id, d.credentials.secretValues())
        if (!r.ok) throw PlugException.Protocol("HTTP ${r.code} from $url")
        return r.body
    }

    override suspend fun getState(device: DeviceConfig): PlugState {
        val url = device.extra(K_STATUS) ?: throw PlugException.Unsupported("No status URL set")
        val body = call(device, url, null)
        return PlugState.single(parseOn(device, body), device.extra(K_POWER_PATH)?.let { body.parseJsonOrNull().at(it).dbl() })
    }

    override suspend fun setPower(device: DeviceConfig, on: Boolean, channel: Int): PlugState? {
        val url = device.extra(if (on) K_ON else K_OFF) ?: throw PlugException.Unsupported("No ${if (on) "on" else "off"} URL set")
        val body = call(device, url, device.extra(if (on) K_ON_BODY else K_OFF_BODY))
        // Many devices echo their new state; use it if the parser recognises it.
        return runCatching { PlugState.single(parseOn(device, body)) }.getOrNull()?.takeIf { device.extra(K_STATUS) == url }
    }

    companion object {
        const val K_ON = "generic.onUrl"
        const val K_OFF = "generic.offUrl"
        const val K_STATUS = "generic.statusUrl"
        const val K_METHOD = "generic.method"
        const val K_ON_BODY = "generic.onBody"
        const val K_OFF_BODY = "generic.offBody"
        const val K_CONTENT_TYPE = "generic.contentType"
        const val K_STATE_PATH = "generic.statePath"
        const val K_STATE_REGEX = "generic.stateRegex"
        const val K_ON_VALUE = "generic.onValue"
        const val K_POWER_PATH = "generic.powerPath"

        fun newConfig(name: String, host: String, extras: Map<String, String>): DeviceConfig = DeviceConfig(
            id = "generic_http:${UUID.randomUUID()}", brand = Brand.GENERIC_HTTP, host = host, name = name,
            capabilities = buildSet { add(Capability.POWER); if (!extras[K_POWER_PATH].isNullOrBlank()) add(Capability.METERING) },
            extras = extras,
        )

        fun parseOn(d: DeviceConfig, body: String): Boolean {
            val onValue = Regex("^(${d.extra(K_ON_VALUE)?.ifBlank { null } ?: "true|on|1"})$", RegexOption.IGNORE_CASE)
            d.extra(K_STATE_PATH)?.takeIf { it.isNotBlank() }?.let { path ->
                val v = body.parseJsonOrNull().at(path) as? JsonPrimitive ?: throw PlugException.Protocol("Path '$path' not found in reply")
                return onValue.matches(v.contentOrNull ?: "")
            }
            d.extra(K_STATE_REGEX)?.takeIf { it.isNotBlank() }?.let { rx ->
                val m = Regex(rx, RegexOption.IGNORE_CASE).find(body) ?: return false
                val g = m.groups.drop(1).firstOrNull()?.value ?: return true
                return onValue.matches(g)
            }
            return onValue.matches(body.trim())
        }
    }
}
