package com.plughub.core.protocol.sonoff

import com.plughub.core.driver.DiscoveryEnv
import com.plughub.core.driver.MdnsService
import com.plughub.core.driver.PlugDriver
import com.plughub.core.driver.PlugException
import com.plughub.core.model.Brand
import com.plughub.core.model.Capability
import com.plughub.core.model.ChannelState
import com.plughub.core.model.DeviceConfig
import com.plughub.core.model.DiscoveredDevice
import com.plughub.core.model.Ids
import com.plughub.core.model.Needs
import com.plughub.core.model.PlugState
import com.plughub.core.net.LanHttp
import com.plughub.core.net.exec
import com.plughub.core.net.parseJsonOrNull
import com.plughub.core.protocol.arr
import com.plughub.core.protocol.get
import com.plughub.core.protocol.int
import com.plughub.core.protocol.obj
import com.plughub.core.protocol.str
import com.plughub.core.util.ProtocolLog
import com.plughub.core.util.md5
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.channelFlow
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonObject
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.security.SecureRandom
import java.util.Base64
import java.util.concurrent.ConcurrentHashMap
import javax.crypto.Cipher
import javax.crypto.spec.IvParameterSpec
import javax.crypto.spec.SecretKeySpec

/**
 * Sonoff / eWeLink LAN control. DIY mode: mDNS _ewelink._tcp, HTTP 8081
 * /zeroconf/switch (plain JSON). Encrypted LAN mode (stock firmware): same endpoints,
 * "data" is AES-128-CBC with key md5(devicekey) and a random IV (best effort; the
 * device key must be imported). Reference: the eWeLink DIY API v2 and the
 * AlexxIT/SonoffLAN Home Assistant integration.
 */
class SonoffDriver(private val log: ProtocolLog) : PlugDriver {
    override val brands = setOf(Brand.SONOFF)

    override fun discover(env: DiscoveryEnv): Flow<DiscoveredDevice> = channelFlow {
        val seen = ConcurrentHashMap.newKeySet<String>()
        withTimeoutOrNull(env.listenMs) {
            env.mdns.browse("_ewelink._tcp").collect { svc ->
                val d = fromMdns(svc) ?: return@collect
                if (seen.add(d.stableId)) send(d)
            }
        }
    }

    internal fun fromMdns(svc: MdnsService): DiscoveredDevice? {
        val id = svc.txt["id"] ?: svc.name.removePrefix("eWeLink_").ifBlank { return null }
        val type = svc.txt["type"].orEmpty()
        val encrypted = svc.txt["encrypt"] == "true"
        val outlets = when {
            type.contains("strip") -> (svc.txt["data1"]?.parseJsonOrNull()["switches"].arr()?.size ?: 4).coerceAtLeast(2)
            else -> 1
        }
        return DiscoveredDevice(
            stableId = Ids.of(Brand.SONOFF, id),
            brand = Brand.SONOFF,
            host = svc.host,
            port = svc.port.takeIf { it > 0 } ?: 8081,
            name = "Sonoff ${type.ifBlank { "plug" }}",
            model = type.ifBlank { null },
            protocolVersion = if (encrypted) "lan" else "diy",
            channels = outlets,
            capabilities = buildSet { add(Capability.POWER); if (outlets > 1) add(Capability.MULTI_OUTLET) },
            extras = mapOf(EXTRA_ID to id, EXTRA_TYPE to type),
            needs = if (encrypted) Needs.KEY else Needs.NONE,
            source = "mDNS",
        )
    }

    override suspend fun probe(host: String, env: DiscoveryEnv): DiscoveredDevice? {
        val body = """{"deviceid":"","data":{}}"""
        val r = runCatching {
            LanHttp.probeClient.exec(
                Request.Builder().url("http://$host:8081/zeroconf/info").post(body.toRequestBody(JSON)).build(), env.log, null, throwOnAuth = false,
            )
        }.getOrNull() ?: return null
        val j = r.body.parseJsonOrNull() ?: return null
        if (j["error"] == null && j["seq"] == null) return null
        val data = dataObj(j["data"])
        val id = data?.get("deviceid").str() ?: j["deviceid"].str()
        val outlets = data?.get("switches").arr()?.size ?: 1
        return DiscoveredDevice(
            stableId = id?.let { Ids.of(Brand.SONOFF, it) } ?: "sonoff:ip-$host",
            brand = Brand.SONOFF, host = host, port = 8081, name = "Sonoff plug",
            protocolVersion = if (j["encrypt"] != null || j["iv"] != null) "lan" else "diy",
            channels = outlets,
            capabilities = buildSet { add(Capability.POWER); if (outlets > 1) add(Capability.MULTI_OUTLET) },
            extras = buildMap { id?.let { put(EXTRA_ID, it) } },
            needs = if (j["iv"] != null) Needs.KEY else Needs.NONE,
            source = "Network scan",
        )
    }

    private fun dataObj(el: JsonElement?): JsonObject? = el.obj() ?: el.str()?.parseJsonOrNull().obj()

    private suspend fun call(device: DeviceConfig, path: String, data: JsonObject): JsonObject? {
        val id = device.extra(EXTRA_ID).orEmpty()
        val encrypted = device.protocolVersion == "lan"
        val body = if (encrypted) {
            val key = device.credentials.deviceKey ?: throw PlugException.NeedsKey("Sonoff LAN mode needs the device key")
            val (iv, ct) = encrypt(key, data.toString())
            buildJsonObject {
                put("sequence", System.currentTimeMillis().toString()); put("deviceid", id); put("selfApikey", "123")
                put("iv", iv); put("encrypt", true); put("data", ct)
            }
        } else buildJsonObject { put("deviceid", id); put("data", data) }
        val req = Request.Builder().url("http://${device.host}:${device.port ?: 8081}$path").post(body.toString().toRequestBody(JSON)).build()
        val r = LanHttp.client.exec(req, log, device.id, device.credentials.secretValues())
        val j = r.body.parseJsonOrNull() ?: throw PlugException.Protocol("Sonoff HTTP ${r.code}")
        val err = j["error"].int() ?: 0
        if (err != 0) {
            throw when (err) {
                401 -> PlugException.BadKey("Sonoff error 401 (wrong device key)")
                400 -> PlugException.Protocol("Sonoff error 400 (bad request)")
                else -> PlugException.Protocol("Sonoff error $err")
            }
        }
        val d = j["data"] ?: return null
        return if (encrypted && j["iv"] != null && d.str() != null) {
            decrypt(device.credentials.deviceKey!!, j["iv"].str()!!, d.str()!!).parseJsonOrNull().obj()
        } else dataObj(d)
    }

    override suspend fun getState(device: DeviceConfig): PlugState {
        val d = call(device, "/zeroconf/info", JsonObject(emptyMap())) ?: throw PlugException.Protocol("No data")
        val switches = d["switches"].arr()
        val channels = if (switches != null) switches.map { s ->
            ChannelState(s["outlet"].int() ?: 0, s["switch"].str() == "on")
        }.sortedBy { it.index }.take(device.channels.coerceAtLeast(1)) else listOf(ChannelState(0, d["switch"].str() == "on"))
        return PlugState(channels)
    }

    override suspend fun setPower(device: DeviceConfig, on: Boolean, channel: Int): PlugState? {
        val v = if (on) "on" else "off"
        if (device.channels > 1) {
            call(device, "/zeroconf/switches", buildJsonObject {
                put("switches", buildJsonArray { add(buildJsonObject { put("switch", v); put("outlet", channel) }) })
            })
        } else {
            call(device, "/zeroconf/switch", buildJsonObject { put("switch", v) })
        }
        return null
    }

    companion object {
        const val EXTRA_ID = "sonoff.deviceId"
        const val EXTRA_TYPE = "sonoff.type"
        private val JSON = "application/json".toMediaType()

        fun encrypt(deviceKey: String, plain: String, iv: ByteArray = ByteArray(16).also { SecureRandom().nextBytes(it) }): Pair<String, String> {
            val c = Cipher.getInstance("AES/CBC/PKCS5Padding")
            c.init(Cipher.ENCRYPT_MODE, SecretKeySpec(md5(deviceKey.toByteArray()), "AES"), IvParameterSpec(iv))
            val b64 = Base64.getEncoder()
            return b64.encodeToString(iv) to b64.encodeToString(c.doFinal(plain.toByteArray()))
        }

        fun decrypt(deviceKey: String, ivB64: String, dataB64: String): String {
            val d = Base64.getDecoder()
            val c = Cipher.getInstance("AES/CBC/PKCS5Padding")
            c.init(Cipher.DECRYPT_MODE, SecretKeySpec(md5(deviceKey.toByteArray()), "AES"), IvParameterSpec(d.decode(ivB64)))
            return String(c.doFinal(d.decode(dataB64)))
        }
    }
}
