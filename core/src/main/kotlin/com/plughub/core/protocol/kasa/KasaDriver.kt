package com.plughub.core.protocol.kasa

import com.plughub.core.driver.CountdownSupport
import com.plughub.core.driver.DeviceScheduleSupport
import com.plughub.core.driver.DiscoveryEnv
import com.plughub.core.driver.LedSupport
import com.plughub.core.driver.PlugDriver
import com.plughub.core.driver.PlugException
import com.plughub.core.driver.RenameSupport
import com.plughub.core.model.Brand
import com.plughub.core.model.Capability
import com.plughub.core.model.ChannelState
import com.plughub.core.model.Credentials
import com.plughub.core.model.DeviceConfig
import com.plughub.core.model.DeviceSchedule
import com.plughub.core.model.DiscoveredDevice
import com.plughub.core.model.Ids
import com.plughub.core.model.Needs
import com.plughub.core.model.PlugState
import com.plughub.core.model.ScheduleSpec
import com.plughub.core.net.LenientJson
import com.plughub.core.net.Tcp
import com.plughub.core.net.Tcp.readExactly
import com.plughub.core.net.Udp
import com.plughub.core.util.LogDir
import com.plughub.core.util.ProtocolLog
import com.plughub.core.util.Redactor
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.channelFlow
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonObject
import java.net.InetAddress
import java.nio.ByteBuffer
import java.security.KeyPairGenerator
import java.util.Base64
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.zip.CRC32

/**
 * TP-Link Kasa (IOT protocol: legacy XOR on TCP 9999, or KLAP over HTTP on newer
 * firmware) and Tapo (SMART protocol over KLAP v2). Discovery: UDP 9999 (XOR
 * get_sysinfo) and UDP 20002 (TDP probe). Reference: python-kasa.
 *
 * DeviceConfig.protocolVersion: "xor", "klap1" or "klap2". extras["kasa.family"]:
 * "IOT" (Kasa JSON) or "SMART" (Tapo methods).
 */
class KasaDriver(private val log: ProtocolLog) :
    PlugDriver, CountdownSupport, LedSupport, RenameSupport, DeviceScheduleSupport {

    override val brands = setOf(Brand.KASA, Brand.TAPO)
    private val transports = ConcurrentHashMap<String, KlapTransport>()
    private val terminalUuid = Base64.getEncoder().encodeToString(UUID.randomUUID().toString().toByteArray())

    // ---------------- discovery ----------------

    override fun discover(env: DiscoveryEnv): Flow<DiscoveredDevice> = channelFlow {
        val bcast = env.subnet?.broadcast ?: InetAddress.getByName("255.255.255.255")
        val seen = ConcurrentHashMap.newKeySet<String>()
        val legacyQuery = KasaXor.encrypt(SYSINFO, withLengthPrefix = false)
        val tdp = tdpProbe()
        // One socket: XOR query to 9999 and TDP probe to 20002; replies come back to it.
        Udp.query(bcast, 9999, legacyQuery, env.listenMs, repeats = 3, extraPayloads = listOf(20002 to tdp)).collect { dg ->
            val ip = dg.from.hostAddress
            val dev = when (dg.fromPort) {
                9999 -> parseLegacyDiscovery(ip, dg.data)
                20002 -> parseTdpDiscovery(ip, dg.data)
                else -> null
            } ?: return@collect
            if (seen.add(dev.stableId)) {
                env.log.log(dev.stableId, LogDir.IN, "Discovered ${dev.brand.displayName} at $ip via UDP ${dg.fromPort} (${dev.protocolVersion})")
                send(dev)
            }
        }
    }

    internal fun parseLegacyDiscovery(ip: String, data: ByteArray): DiscoveredDevice? {
        val obj = runCatching { LenientJson.parseToJsonElement(KasaXor.decrypt(data)) as JsonObject }.getOrNull() ?: return null
        val info = obj.path("system", "get_sysinfo") as? JsonObject ?: return null
        return sysinfoToDiscovered(ip, info, "xor", "UDP broadcast")
    }

    private fun sysinfoToDiscovered(ip: String, info: JsonObject, proto: String, source: String): DiscoveredDevice? {
        val type = (info.s("type") ?: info.s("mic_type")).orEmpty()
        if (!type.contains("PLUG", true) && !type.contains("SWITCH", true) && info["relay_state"] == null && info["children"] == null) return null
        val mac = Ids.normalizeMac(info.s("mac") ?: info.s("mic_mac"))
        val idKey = mac ?: info.s("deviceId") ?: return null
        val children = (info["children"] as? JsonArray)?.size ?: 0
        val feature = info.s("feature").orEmpty()
        return DiscoveredDevice(
            stableId = Ids.of(Brand.KASA, idKey),
            brand = Brand.KASA,
            host = ip,
            port = if (proto == "xor") 9999 else 80,
            name = info.s("alias") ?: "Kasa plug",
            model = info.s("model"),
            mac = mac,
            protocolVersion = proto,
            channels = children.coerceAtLeast(1),
            capabilities = iotCapabilities(feature.contains("ENE"), children),
            extras = mapOf(EXTRA_FAMILY to "IOT"),
            needs = Needs.NONE,
            source = source,
        )
    }

    private fun iotCapabilities(energy: Boolean, children: Int) = buildSet {
        add(Capability.POWER); add(Capability.LED); add(Capability.RENAME_ON_DEVICE)
        add(Capability.DEVICE_COUNTDOWN); add(Capability.DEVICE_SCHEDULES)
        if (energy) add(Capability.METERING)
        if (children > 1) add(Capability.MULTI_OUTLET)
    }

    /** The 20002 "TDP" probe python-kasa sends (version 2, op_code 1, RSA key payload). */
    private fun tdpProbe(): ByteArray {
        val kp = KeyPairGenerator.getInstance("RSA").apply { initialize(2048) }.generateKeyPair()
        val pem = "-----BEGIN PUBLIC KEY-----\n" +
            Base64.getMimeEncoder(64, "\n".toByteArray()).encodeToString(kp.public.encoded) +
            "\n-----END PUBLIC KEY-----\n"
        val payload = buildJsonObject { putJsonObject("params") { put("rsa_key", pem) } }.toString().toByteArray()
        val header = ByteBuffer.allocate(16)
            .put(2).put(0).putShort(1).putShort(payload.size.toShort()).put(17).put(0)
            .putInt((Math.random() * Int.MAX_VALUE).toInt()).putInt(0x5A6B7C8D).array()
        val query = header + payload
        val crc = CRC32().apply { update(query) }.value.toInt()
        ByteBuffer.wrap(query).putInt(12, crc)
        return query
    }

    internal fun parseTdpDiscovery(ip: String, data: ByteArray): DiscoveredDevice? {
        if (data.size <= 16) return null
        val obj = runCatching { LenientJson.parseToJsonElement(String(data, 16, data.size - 16)) as JsonObject }.getOrNull() ?: return null
        val r = obj["result"] as? JsonObject ?: return null
        val type = r.s("device_type").orEmpty()
        if (!type.contains("PLUG") && !type.contains("SWITCH")) return null // bulbs, cameras, hubs: not ours
        val mac = Ids.normalizeMac(r.s("mac"))
        val schm = r["mgt_encrypt_schm"] as? JsonObject
        val encType = schm?.s("encrypt_type").orEmpty()
        val lv = (schm?.get("lv") as? JsonPrimitive)?.intOrNull
        val port = (schm?.get("http_port") as? JsonPrimitive)?.intOrNull ?: 80
        val https = (schm?.get("is_support_https") as? JsonPrimitive)?.booleanOrNull == true
        val isSmart = type.startsWith("SMART.")
        val brand = if (type.contains("TAPO")) Brand.TAPO else Brand.KASA
        val proto = when {
            encType == "KLAP" && (isSmart || (lv ?: 1) >= 2) -> "klap2"
            encType == "KLAP" -> "klap1"
            encType == "AES" -> "aes"
            else -> "klap2"
        }
        val idKey = mac ?: r.s("device_id") ?: return null
        return DiscoveredDevice(
            stableId = Ids.of(brand, idKey),
            brand = brand,
            host = r.s("ip") ?: ip,
            port = port,
            name = r.s("device_model")?.let { "$it plug" } ?: "${brand.displayName} plug",
            model = r.s("device_model"),
            mac = mac,
            protocolVersion = proto,
            capabilities = if (isSmart) smartCapabilities(r.s("device_model")) else iotCapabilities(false, 0),
            extras = mapOf(EXTRA_FAMILY to if (isSmart) "SMART" else "IOT") + if (https) mapOf("kasa.https" to "1") else emptyMap(),
            // Unbound devices accept the setup defaults; we only know after a handshake.
            needs = if (proto == "aes" || https) Needs.IDENTIFY else Needs.LOGIN,
            source = "UDP broadcast",
        )
    }

    private fun smartCapabilities(model: String?) = buildSet {
        add(Capability.POWER); add(Capability.LED); add(Capability.RENAME_ON_DEVICE); add(Capability.DEVICE_COUNTDOWN)
        // P110/P115/KP125M meter energy.
        if (model != null && Regex("P11\\d|KP125|EP25|P304|P316").containsMatchIn(model)) add(Capability.METERING)
    }

    override suspend fun probe(host: String, env: DiscoveryEnv): DiscoveredDevice? {
        // Legacy first: one TCP exchange on 9999.
        if (Tcp.isOpen(host, 9999, 600)) {
            val resp = runCatching { xorRequest("probe:$host", host, 9999, SYSINFO) }.getOrNull()
            val info = resp?.let { runCatching { LenientJson.parseToJsonElement(it) as JsonObject }.getOrNull() }
                ?.path("system", "get_sysinfo") as? JsonObject
            if (info != null) return sysinfoToDiscovered(host, info, "xor", "Network scan")
        }
        // Newer firmware: ask 20002 directly.
        val reply = runCatching { Udp.request(host, 20002, tdpProbe(), 1200) }.getOrNull() ?: return null
        return parseTdpDiscovery(host, reply)
    }

    // ---------------- transport ----------------

    private suspend fun xorRequest(deviceId: String, host: String, port: Int, json: String, secrets: List<String> = emptyList()): String =
        withContext(Dispatchers.IO) {
            log.log(deviceId, LogDir.OUT, Redactor.redact(json, secrets))
            val text = Tcp.connect(host, port).use { s ->
                s.getOutputStream().apply { write(KasaXor.encrypt(json)); flush() }
                val input = s.getInputStream()
                val len = ByteBuffer.wrap(input.readExactly(4)).int
                if (len < 0 || len > 64 * 1024) throw PlugException.Protocol("Bad length $len")
                KasaXor.decrypt(input.readExactly(len))
            }
            log.log(deviceId, LogDir.IN, Redactor.redact(text.take(2000), secrets))
            text
        }

    private fun klapFor(device: DeviceConfig): KlapTransport {
        val version = if (device.protocolVersion == "klap1") KlapVersion.V1 else KlapVersion.V2
        val key = "${device.id}|${device.host}|${device.credentials.username}|${device.credentials.password.hashCode()}|$version"
        transports.keys.filter { it.startsWith(device.id + "|") && it != key }.forEach { transports.remove(it) }
        return transports.getOrPut(key) {
            KlapTransport(device.id, device.host, device.port ?: 80, version, device.credentials, log)
        }
    }

    private fun isSmart(device: DeviceConfig) = device.extra(EXTRA_FAMILY) == "SMART" || device.brand == Brand.TAPO

    /** IOT-family request (Kasa JSON), over XOR or KLAP. */
    private suspend fun iot(device: DeviceConfig, json: JsonObject): JsonObject {
        val text = when (device.protocolVersion) {
            "klap1", "klap2" -> klapFor(device).send(json.toString())
            "aes" -> throw PlugException.Unsupported("TP-Link AES/securePassthrough transport")
            else -> xorRequest(device.id, device.host, device.port ?: 9999, json.toString(), device.credentials.secretValues())
        }
        val obj = LenientJson.parseToJsonElement(text) as? JsonObject ?: throw PlugException.Protocol("Not JSON")
        // Each module reply may carry err_code; surface the first non-zero.
        obj.values.forEach { module ->
            (module as? JsonObject)?.values?.forEach { m ->
                val err = ((m as? JsonObject)?.get("err_code") as? JsonPrimitive)?.intOrNull
                if (err != null && err != 0) throw PlugException.Protocol("Kasa err_code $err: ${(m as JsonObject).s("err_msg")}")
            }
        }
        return obj
    }

    /** SMART-family (Tapo) method call. */
    private suspend fun smart(device: DeviceConfig, method: String, params: JsonObject? = null): JsonObject {
        if (device.protocolVersion == "aes") {
            // TODO(tapo): Older Tapo firmware uses the RSA + AES "securePassthrough" transport
            //  (python-kasa AesTransport). Not implemented; such devices need a firmware update.
            throw PlugException.Unsupported("Tapo AES transport")
        }
        val req = buildJsonObject {
            put("method", method)
            if (params != null) put("params", params)
            put("request_time_milis", System.currentTimeMillis())
            put("terminal_uuid", terminalUuid)
        }
        val text = klapFor(device).send(req.toString())
        val obj = LenientJson.parseToJsonElement(text) as? JsonObject ?: throw PlugException.Protocol("Not JSON")
        val code = (obj["error_code"] as? JsonPrimitive)?.intOrNull ?: 0
        if (code != 0) {
            if (code == -1501 || code == 1002) throw PlugException.AuthFailed("Tapo error $code")
            throw PlugException.Protocol("Tapo error_code $code for $method")
        }
        return obj["result"] as? JsonObject ?: JsonObject(emptyMap())
    }

    // ---------------- state & control ----------------

    override suspend fun getState(device: DeviceConfig): PlugState {
        if (isSmart(device)) {
            val info = smart(device, "get_device_info")
            val on = (info["device_on"] as? JsonPrimitive)?.booleanOrNull ?: false
            var power: Double? = null
            if (device.has(Capability.METERING)) {
                power = runCatching { smart(device, "get_energy_usage") }.getOrNull()
                    ?.let { (it["current_power"] as? JsonPrimitive)?.doubleOrNull?.div(1000.0) }
            }
            return PlugState(listOf(ChannelState(0, on)), powerW = power)
        }
        val req = buildJsonObject {
            putJsonObject("system") { putJsonObject("get_sysinfo") {} }
            if (device.has(Capability.METERING)) putJsonObject("emeter") { putJsonObject("get_realtime") {} }
        }
        val resp = iot(device, req)
        val info = resp.path("system", "get_sysinfo") as? JsonObject ?: throw PlugException.Protocol("No sysinfo")
        val children = info["children"] as? JsonArray
        val channels = if (children != null && children.size > 0) {
            children.mapIndexed { i, c ->
                val co = c as JsonObject
                ChannelState(i, (co["state"] as? JsonPrimitive)?.intOrNull == 1, co.s("alias"))
            }
        } else listOf(ChannelState(0, (info["relay_state"] as? JsonPrimitive)?.intOrNull == 1))
        val rt = resp.path("emeter", "get_realtime") as? JsonObject
        fun d(k: String) = (rt?.get(k) as? JsonPrimitive)?.doubleOrNull
        return PlugState(
            channels = channels,
            powerW = d("power_mw")?.div(1000) ?: d("power"),
            voltageV = d("voltage_mv")?.div(1000) ?: d("voltage"),
            currentA = d("current_ma")?.div(1000) ?: d("current"),
            energyKwh = d("total_wh")?.div(1000) ?: d("total"),
            ledOn = (info["led_off"] as? JsonPrimitive)?.intOrNull?.let { it == 0 },
        )
    }

    /** Child IDs for strips (HS300, KP303...). */
    private suspend fun childIds(device: DeviceConfig): List<String> {
        device.extra(EXTRA_CHILD_IDS)?.let { return it.split(",") }
        val info = iot(device, buildJsonObject { putJsonObject("system") { putJsonObject("get_sysinfo") {} } })
            .path("system", "get_sysinfo") as? JsonObject
        val devId = info?.s("deviceId").orEmpty()
        return (info?.get("children") as? JsonArray)?.map { c ->
            val id = (c as JsonObject).s("id").orEmpty()
            if (id.length <= 2) devId + id else id
        } ?: emptyList()
    }

    private suspend fun iotWithContext(device: DeviceConfig, channel: Int, body: JsonObject.() -> JsonObject): JsonObject {
        val ctx = if (device.channels > 1) childIds(device).getOrNull(channel) else null
        val payload = JsonObject(
            buildMap {
                if (ctx != null) put("context", buildJsonObject { put("child_ids", buildJsonArray { add(JsonPrimitive(ctx)) }) })
                putAll(JsonObject(emptyMap()).body())
            },
        )
        return iot(device, payload)
    }

    override suspend fun setPower(device: DeviceConfig, on: Boolean, channel: Int): PlugState? {
        if (isSmart(device)) {
            smart(device, "set_device_info", buildJsonObject { put("device_on", on) })
            return null
        }
        iotWithContext(device, channel) {
            buildJsonObject { putJsonObject("system") { putJsonObject("set_relay_state") { put("state", if (on) 1 else 0) } } }
        }
        return null
    }

    /** After adding: learns the real name, model, outlet count and metering from the device. */
    override suspend fun refine(device: DeviceConfig): DeviceConfig {
        if (isSmart(device)) {
            val info = smart(device, "get_device_info")
            val nick = info.s("nickname")?.let { runCatching { String(Base64.getDecoder().decode(it)) }.getOrNull() }
            return device.copy(
                name = nick?.ifBlank { null } ?: device.name,
                model = info.s("model") ?: device.model,
                mac = Ids.normalizeMac(info.s("mac")) ?: device.mac,
                capabilities = smartCapabilities(info.s("model") ?: device.model),
            )
        }
        val info = iot(device, buildJsonObject { putJsonObject("system") { putJsonObject("get_sysinfo") {} } })
            .path("system", "get_sysinfo") as? JsonObject ?: return device
        val children = (info["children"] as? JsonArray)?.size ?: 0
        val ids = if (children > 0) childIds(device.copy(channels = children)) else emptyList()
        return device.copy(
            name = info.s("alias") ?: device.name,
            model = info.s("model") ?: device.model,
            channels = children.coerceAtLeast(1),
            capabilities = iotCapabilities(info.s("feature").orEmpty().contains("ENE"), children),
            extras = device.extras + if (ids.isNotEmpty()) mapOf(EXTRA_CHILD_IDS to ids.joinToString(",")) else emptyMap(),
        )
    }

    override suspend fun setCountdown(device: DeviceConfig, channel: Int, seconds: Int, turnOn: Boolean) {
        if (isSmart(device)) {
            smart(device, "add_countdown_rule", buildJsonObject {
                put("delay", seconds); put("remain", seconds); put("enable", true)
                putJsonObject("desired_states") { put("on", turnOn) }
            })
            return
        }
        iotWithContext(device, channel) { buildJsonObject { putJsonObject("count_down") { putJsonObject("delete_all_rules") {} } } }
        iotWithContext(device, channel) {
            buildJsonObject {
                putJsonObject("count_down") {
                    putJsonObject("add_rule") {
                        put("enable", 1); put("delay", seconds); put("act", if (turnOn) 1 else 0); put("name", "PlugHub")
                    }
                }
            }
        }
    }

    override suspend fun cancelCountdown(device: DeviceConfig, channel: Int) {
        if (isSmart(device)) {
            // TODO(tapo): python-kasa edits the existing rule via edit_countdown_rule; we disable by re-adding a 0 delay.
            runCatching { smart(device, "edit_countdown_rule", buildJsonObject { put("id", "C1"); put("enable", false) }) }
            return
        }
        iotWithContext(device, channel) { buildJsonObject { putJsonObject("count_down") { putJsonObject("delete_all_rules") {} } } }
    }

    override suspend fun setLed(device: DeviceConfig, on: Boolean) {
        if (isSmart(device)) {
            val current = runCatching { smart(device, "get_led_info") }.getOrNull()
            val params = JsonObject((current ?: JsonObject(emptyMap())) + mapOf("led_rule" to JsonPrimitive(if (on) "always" else "never")))
            smart(device, "set_led_info", params)
            return
        }
        iot(device, buildJsonObject { putJsonObject("system") { putJsonObject("set_led_off") { put("off", if (on) 0 else 1) } } })
    }

    override suspend fun renameOnDevice(device: DeviceConfig, name: String) {
        if (isSmart(device)) {
            smart(device, "set_device_info", buildJsonObject { put("nickname", Base64.getEncoder().encodeToString(name.toByteArray())) })
            return
        }
        iot(device, buildJsonObject { putJsonObject("system") { putJsonObject("set_dev_alias") { put("alias", name) } } })
    }

    // ---------------- on-device schedules (IOT only) ----------------

    override val maxSchedules: Int = 32

    override suspend fun listSchedules(device: DeviceConfig): List<DeviceSchedule> {
        if (isSmart(device)) throw PlugException.Unsupported("Tapo schedules") // TODO(tapo): get_schedule_rules
        val r = iot(device, buildJsonObject { putJsonObject("schedule") { putJsonObject("get_rules") {} } })
        val list = (r.path("schedule", "get_rules") as? JsonObject)?.get("rule_list") as? JsonArray ?: return emptyList()
        return list.mapNotNull { el ->
            val o = el as? JsonObject ?: return@mapNotNull null
            val id = o.s("id") ?: return@mapNotNull null
            val wday = (o["wday"] as? JsonArray)?.map { (it as JsonPrimitive).intOrNull == 1 } ?: return@mapNotNull null
            val smin = (o["smin"] as? JsonPrimitive)?.intOrNull ?: 0
            val sact = (o["sact"] as? JsonPrimitive)?.intOrNull ?: 0
            DeviceSchedule(id, ScheduleSpec(smin / 60, smin % 60, wdayToIso(wday), sact == 1, enabled = (o["enable"] as? JsonPrimitive)?.intOrNull == 1))
        }
    }

    override suspend fun addSchedule(device: DeviceConfig, spec: ScheduleSpec): String {
        if (isSmart(device)) throw PlugException.Unsupported("Tapo schedules")
        val r = iotWithContext(device, spec.channel) {
            buildJsonObject {
                putJsonObject("schedule") {
                    putJsonObject("add_rule") {
                        put("stime_opt", 0); put("smin", spec.hour * 60 + spec.minute)
                        put("wday", buildJsonArray { isoToWday(spec.days).forEach { add(JsonPrimitive(if (it) 1 else 0)) } })
                        put("sact", if (spec.turnOn) 1 else 0); put("enable", if (spec.enabled) 1 else 0); put("repeat", 1)
                        put("etime_opt", -1); put("emin", 0); put("eact", -1); put("name", "PlugHub")
                        put("year", 0); put("month", 0); put("day", 0); put("force", 0); put("latitude", 0); put("longitude", 0)
                    }
                    putJsonObject("set_overall_enable") { put("enable", 1) }
                }
            }
        }
        return (r.path("schedule", "add_rule") as? JsonObject)?.s("id") ?: throw PlugException.Protocol("No rule id returned")
    }

    override suspend fun deleteSchedule(device: DeviceConfig, deviceRuleId: String) {
        iot(device, buildJsonObject { putJsonObject("schedule") { putJsonObject("delete_rule") { put("id", deviceRuleId) } } })
    }

    override suspend fun disconnect(device: DeviceConfig) {
        transports.keys.filter { it.startsWith(device.id + "|") }.forEach { transports.remove(it)?.reset() }
    }

    companion object {
        const val SYSINFO = """{"system":{"get_sysinfo":{}}}"""
        const val EXTRA_FAMILY = "kasa.family"
        const val EXTRA_CHILD_IDS = "kasa.childIds"

        /** Kasa wday arrays start on Sunday. */
        fun wdayToIso(wday: List<Boolean>): Set<Int> = wday.mapIndexedNotNull { i, on -> if (on) (if (i == 0) 7 else i) else null }.toSet()
        fun isoToWday(days: Set<Int>): List<Boolean> = (0..6).map { i -> (if (i == 0) 7 else i) in days }

        fun withCredentials(device: DeviceConfig, creds: Credentials) = device.copy(credentials = creds)
    }
}

internal fun JsonObject.s(k: String): String? = (this[k] as? JsonPrimitive)?.contentOrNull
internal fun JsonObject.path(vararg keys: String): JsonElement? {
    var cur: JsonElement? = this
    for (k in keys) cur = (cur as? JsonObject)?.get(k)
    return cur
}
