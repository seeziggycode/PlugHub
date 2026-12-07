package com.plughub.core.protocol.tasmota

import com.plughub.core.driver.DeviceScheduleSupport
import com.plughub.core.driver.DiscoveryEnv
import com.plughub.core.driver.LedSupport
import com.plughub.core.driver.PlugDriver
import com.plughub.core.driver.PlugException
import com.plughub.core.driver.RenameSupport
import com.plughub.core.model.Brand
import com.plughub.core.model.Capability
import com.plughub.core.model.ChannelState
import com.plughub.core.model.DeviceConfig
import com.plughub.core.model.DeviceSchedule
import com.plughub.core.model.DiscoveredDevice
import com.plughub.core.model.Ids
import com.plughub.core.model.Needs
import com.plughub.core.model.PlugState
import com.plughub.core.model.ScheduleSpec
import com.plughub.core.net.LanHttp
import com.plughub.core.net.exec
import com.plughub.core.net.parseJsonOrNull
import com.plughub.core.protocol.at
import com.plughub.core.protocol.bool
import com.plughub.core.protocol.dbl
import com.plughub.core.protocol.get
import com.plughub.core.protocol.int
import com.plughub.core.protocol.obj
import com.plughub.core.protocol.str
import com.plughub.core.util.ProtocolLog
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request

/**
 * Tasmota firmware: HTTP /cm?cmnd=... with optional user/password query parameters.
 * Detected with "Status 0". POWER / POWER1..n for outlets. Tasmota doesn't advertise
 * mDNS by default, so it is found by the subnet sweep (port 80) and [probe].
 */
class TasmotaDriver(private val log: ProtocolLog, private val http: OkHttpClient = LanHttp.client) :
    PlugDriver, LedSupport, RenameSupport, DeviceScheduleSupport {

    override val brands = setOf(Brand.TASMOTA)

    override fun discover(env: DiscoveryEnv): Flow<DiscoveredDevice> = emptyFlow()

    private fun url(host: String, port: Int?, cmnd: String, user: String?, pass: String?) =
        "http://$host${port?.takeIf { it != 80 }?.let { ":$it" } ?: ""}/cm".toHttpUrl().newBuilder().apply {
            if (!pass.isNullOrEmpty()) {
                addQueryParameter("user", user?.ifEmpty { null } ?: "admin")
                addQueryParameter("password", pass)
            }
            addQueryParameter("cmnd", cmnd)
        }.build()

    private suspend fun cmnd(device: DeviceConfig, cmnd: String): JsonElement {
        val c = device.credentials
        val r = http.exec(Request.Builder().url(url(device.host, device.port, cmnd, c.username, c.password)).build(), log, device.id, c.secretValues(), throwOnAuth = false)
        val json = r.body.parseJsonOrNull()
        if (r.code == 401 || json?.get("WARNING").str()?.contains("Need user", true) == true) {
            throw if (c.password.isNullOrEmpty()) PlugException.NeedsLogin("Tasmota web password set")
            else PlugException.AuthFailed("Tasmota rejected the password")
        }
        if (!r.ok || json == null) throw PlugException.Protocol("Tasmota HTTP ${r.code}: ${r.body.take(100)}")
        json["Command"].str()?.let { if (it == "Unknown") throw PlugException.Unsupported("Tasmota: unknown command $cmnd") }
        return json
    }

    override suspend fun probe(host: String, env: DiscoveryEnv): DiscoveredDevice? {
        val r = runCatching {
            LanHttp.probeClient.exec(Request.Builder().url(url(host, null, "Status 0", null, null)).build(), env.log, null, throwOnAuth = false)
        }.getOrNull() ?: return null
        val j = r.body.parseJsonOrNull()
        if (j?.get("WARNING").str()?.contains("Need user", true) == true || (r.code == 401 && r.body.contains("Tasmota", true))) {
            return DiscoveredDevice(
                stableId = "tasmota:ip-$host", brand = Brand.TASMOTA, host = host, name = "Tasmota device",
                needs = Needs.LOGIN, source = "Network scan", protocolVersion = "1",
            )
        }
        if (j == null || j["StatusNET"] == null || j["Status"] == null) return null
        return statusToDiscovered(host, j)
    }

    private fun statusToDiscovered(host: String, j: JsonElement): DiscoveredDevice? {
        val mac = Ids.normalizeMac(j.at("StatusNET.Mac").str()) ?: return null
        val outputs = powerKeys(j["StatusSTS"].obj()).size
        if (outputs == 0) return null // sensor-only device
        val name = j.at("Status.DeviceName").str()?.ifBlank { null }
            ?: (j.at("Status.FriendlyName") as? kotlinx.serialization.json.JsonArray)?.firstOrNull().str()
            ?: "Tasmota"
        val metering = j.at("StatusSNS.ENERGY") != null
        return DiscoveredDevice(
            stableId = Ids.of(Brand.TASMOTA, mac),
            brand = Brand.TASMOTA,
            host = host,
            name = name,
            model = j.at("StatusFWR.Hardware").str() ?: j.at("Status.Module").str(),
            mac = mac,
            protocolVersion = j.at("StatusFWR.Version").str(),
            channels = outputs,
            capabilities = caps(outputs, metering),
            source = "Network scan",
        )
    }

    private fun caps(outputs: Int, metering: Boolean) = buildSet {
        add(Capability.POWER); add(Capability.LED); add(Capability.RENAME_ON_DEVICE); add(Capability.DEVICE_SCHEDULES)
        if (outputs > 1) add(Capability.MULTI_OUTLET)
        if (metering) add(Capability.METERING)
    }

    override suspend fun refine(device: DeviceConfig): DeviceConfig {
        val j = cmnd(device, "Status 0")
        val d = statusToDiscovered(device.host, j) ?: return device
        return device.copy(
            id = if (device.id.contains(":ip-")) d.stableId else device.id,
            name = if (device.name == "Tasmota device") d.name else device.name,
            mac = d.mac, model = d.model, channels = d.channels, capabilities = d.capabilities,
        )
    }

    override suspend fun getState(device: DeviceConfig): PlugState {
        val sts = cmnd(device, "Status 11")
        val sns = if (device.has(Capability.METERING)) runCatching { cmnd(device, "Status 10") }.getOrNull() else null
        val keys = powerKeys(sts["StatusSTS"].obj())
        val channels = keys.mapIndexed { i, k -> ChannelState(i, sts.at("StatusSTS.$k").bool() == true) }
        val energy = sns.at("StatusSNS.ENERGY")
        return PlugState(
            channels = channels.ifEmpty { listOf(ChannelState(0, false)) },
            powerW = energy["Power"].let { it.dbl() ?: (it as? kotlinx.serialization.json.JsonArray)?.sumOf { p -> p.dbl() ?: 0.0 } },
            voltageV = energy["Voltage"].dbl(),
            currentA = energy["Current"].dbl(),
            energyKwh = energy["Total"].dbl(),
        )
    }

    override suspend fun setPower(device: DeviceConfig, on: Boolean, channel: Int): PlugState? {
        val key = if (device.channels > 1) "Power${channel + 1}" else "Power"
        val r = cmnd(device, "$key ${if (on) "On" else "Off"}")
        val reported = r.obj()?.entries?.firstOrNull { it.key.startsWith("POWER") }?.value.bool()
        if (reported != null && reported != on) throw PlugException.Protocol("Tasmota reported ${if (reported) "ON" else "OFF"}")
        return null
    }

    override suspend fun setLed(device: DeviceConfig, on: Boolean) {
        cmnd(device, "LedState ${if (on) 1 else 0}")
    }

    override suspend fun renameOnDevice(device: DeviceConfig, name: String) {
        cmnd(device, "DeviceName $name")
    }

    // Tasmota has 16 timer slots; Days string starts with Sunday ("SMTWTFS").
    override val maxSchedules: Int = 16

    override suspend fun listSchedules(device: DeviceConfig): List<DeviceSchedule> {
        val j = cmnd(device, "Timers")
        return (1..16).mapNotNull { n ->
            val t = j["Timer$n"].obj() ?: return@mapNotNull null
            if (t["Enable"].int() != 1 || t["Mode"].int() != 0) return@mapNotNull null
            val time = t["Time"].str() ?: return@mapNotNull null
            val (h, m) = time.split(":").map { it.toIntOrNull() ?: 0 }
            val days = t["Days"].str()?.let { tasmotaDaysToIso(it) } ?: return@mapNotNull null
            val action = t["Action"].int() ?: 0
            if (action > 1) return@mapNotNull null
            DeviceSchedule(n.toString(), ScheduleSpec(h, m, days, action == 1, (t["Output"].int() ?: 1) - 1))
        }
    }

    override suspend fun addSchedule(device: DeviceConfig, spec: ScheduleSpec): String {
        val j = cmnd(device, "Timers")
        val slot = (1..16).firstOrNull { n -> j["Timer$n"].obj()?.get("Enable").int() != 1 }
            ?: throw PlugException.Unsupported("All 16 timers on this plug are in use")
        val payload = """{"Enable":1,"Mode":0,"Time":"%02d:%02d","Window":0,"Days":"%s","Repeat":1,"Output":%d,"Action":%d}"""
            .format(spec.hour, spec.minute, isoToTasmotaDays(spec.days), spec.channel + 1, if (spec.turnOn) 1 else 0)
        cmnd(device, "Timers 1")
        cmnd(device, "Timer$slot $payload")
        return slot.toString()
    }

    override suspend fun deleteSchedule(device: DeviceConfig, deviceRuleId: String) {
        cmnd(device, """Timer$deviceRuleId {"Enable":0}""")
    }

    companion object {
        fun powerKeys(sts: JsonObject?): List<String> =
            sts?.keys?.filter { it == "POWER" || Regex("POWER\\d+").matches(it) }
                ?.sortedBy { it.removePrefix("POWER").toIntOrNull() ?: 0 } ?: emptyList()

        fun tasmotaDaysToIso(days: String): Set<Int> = days.take(7).mapIndexedNotNull { i, c ->
            if (c == '1' || c.isLetter() && c != '-') (if (i == 0) 7 else i) else null
        }.toSet()

        fun isoToTasmotaDays(days: Set<Int>): String = (0..6).joinToString("") { i -> if ((if (i == 0) 7 else i) in days) "1" else "0" }
    }
}
