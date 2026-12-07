package com.plughub.core.protocol.shelly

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
import com.plughub.core.model.DeviceConfig
import com.plughub.core.model.DeviceSchedule
import com.plughub.core.model.DiscoveredDevice
import com.plughub.core.model.Ids
import com.plughub.core.model.Needs
import com.plughub.core.model.PlugState
import com.plughub.core.model.ScheduleSpec
import com.plughub.core.net.HttpResult
import com.plughub.core.net.LanHttp
import com.plughub.core.net.exec
import com.plughub.core.net.parseJsonOrNull
import com.plughub.core.protocol.arr
import com.plughub.core.protocol.at
import com.plughub.core.protocol.bool
import com.plughub.core.protocol.dbl
import com.plughub.core.protocol.get
import com.plughub.core.protocol.int
import com.plughub.core.protocol.obj
import com.plughub.core.protocol.str
import com.plughub.core.util.ProtocolLog
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.channelFlow
import kotlinx.coroutines.flow.merge
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonObject
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.util.concurrent.ConcurrentHashMap

/**
 * Shelly Gen1 (HTTP /relay/N, basic auth) and Gen2/Gen3/Plus/Pro (RPC over HTTP,
 * digest auth with user "admin"). Discovery via mDNS _shelly._tcp (Gen2+) and
 * _http._tcp instances named shelly* (Gen1). protocolVersion: "1" or "2".
 */
class ShellyDriver(private val log: ProtocolLog) :
    PlugDriver, CountdownSupport, DeviceScheduleSupport, LedSupport, RenameSupport {

    override val brands = setOf(Brand.SHELLY)
    private val clients = ConcurrentHashMap<String, OkHttpClient>()

    private fun client(device: DeviceConfig): OkHttpClient {
        val c = device.credentials
        if (c.password.isNullOrEmpty()) return LanHttp.client
        val key = "${device.id}|${device.protocolVersion}|${c.username}|${c.password.hashCode()}"
        return clients.getOrPut(key) {
            if (device.protocolVersion == "1") LanHttp.withBasicAuth(c.username ?: "admin", c.password)
            else LanHttp.withDigestAuth("admin", c.password!!)
        }
    }

    private fun base(host: String, port: Int?) = "http://$host${port?.takeIf { it != 80 }?.let { ":$it" } ?: ""}"

    private suspend fun get(device: DeviceConfig, path: String): JsonElement {
        val r = client(device).exec(Request.Builder().url(base(device.host, device.port) + path).build(), log, device.id, device.credentials.secretValues(), throwOnAuth = false)
        return parse(r)
    }

    private fun parse(r: HttpResult): JsonElement {
        if (r.code == 401) throw PlugException.NeedsLogin("Shelly HTTP 401")
        if (!r.ok) throw PlugException.Protocol("Shelly HTTP ${r.code}: ${r.body.take(120)}")
        return r.body.parseJsonOrNull() ?: throw PlugException.Protocol("Shelly: not JSON")
    }

    private suspend fun rpc(device: DeviceConfig, method: String, params: JsonObject = JsonObject(emptyMap())): JsonElement {
        val body = buildJsonObject { put("id", 1); put("method", method); put("params", params) }.toString()
        val req = Request.Builder().url(base(device.host, device.port) + "/rpc")
            .post(body.toRequestBody("application/json".toMediaType())).build()
        val r = client(device).exec(req, log, device.id, device.credentials.secretValues(), throwOnAuth = false)
        if (r.code == 401) {
            throw if (device.credentials.password.isNullOrEmpty()) PlugException.NeedsLogin("Shelly auth")
            else PlugException.AuthFailed("Shelly rejected the password")
        }
        val json = parse(r)
        json["error"]?.let { err -> throw PlugException.Protocol("Shelly RPC error ${err["code"].int()}: ${err["message"].str()}") }
        return json["result"] ?: json
    }

    // ---------- discovery ----------

    override fun discover(env: DiscoveryEnv): Flow<DiscoveredDevice> = channelFlow {
        val seen = ConcurrentHashMap.newKeySet<String>()
        withTimeoutOrNull(env.listenMs) {
            merge(env.mdns.browse("_shelly._tcp"), env.mdns.browse("_http._tcp")).collect { svc ->
                if (svc.serviceType.startsWith("_http") && !svc.name.startsWith("shelly", ignoreCase = true)) return@collect
                if (!seen.add(svc.host)) return@collect
                probe(svc.host, env)?.let { send(it.copy(source = "mDNS")) }
            }
        }
    }

    override suspend fun probe(host: String, env: DiscoveryEnv): DiscoveredDevice? {
        val r = runCatching {
            LanHttp.probeClient.exec(Request.Builder().url("http://$host/shelly").build(), env.log, null, throwOnAuth = false)
        }.getOrNull() ?: return null
        if (!r.ok) return null
        val j = r.body.parseJsonOrNull() ?: return null
        val gen = j["gen"].int() ?: if (j["type"] != null) 1 else return null
        val mac = Ids.normalizeMac(j["mac"].str()) ?: return null
        val model = if (gen == 1) j["type"].str() else j["model"].str() ?: j["app"].str()
        val authNeeded = if (gen == 1) j["auth"].bool() == true else j["auth_en"].bool() == true
        val name = j["name"].str()?.ifBlank { null } ?: (j["id"].str() ?: model ?: "Shelly")
        // Output count: we refine after adding; Gen1 /shelly has num_outputs.
        val outputs = j["num_outputs"].int() ?: 1
        val isPlugOrRelay = model == null || !Regex("(?i)bulb|dimmer|rgbw|duo|vintage|ht|dw|flood|motion|button|i3|i4|gas|smoke|trv|blu").containsMatchIn(model)
        if (!isPlugOrRelay) return null
        return DiscoveredDevice(
            stableId = Ids.of(Brand.SHELLY, mac),
            brand = Brand.SHELLY,
            host = host,
            name = name,
            model = model,
            mac = mac,
            protocolVersion = if (gen == 1) "1" else "2",
            channels = outputs,
            capabilities = caps(gen, outputs, metering = true),
            needs = if (authNeeded) Needs.LOGIN else Needs.NONE,
            source = "Network scan",
        )
    }

    private fun caps(gen: Int, outputs: Int, metering: Boolean) = buildSet {
        add(Capability.POWER); add(Capability.DEVICE_COUNTDOWN); add(Capability.DEVICE_SCHEDULES); add(Capability.RENAME_ON_DEVICE)
        if (metering) add(Capability.METERING)
        if (outputs > 1) add(Capability.MULTI_OUTLET)
        if (gen == 1) add(Capability.LED)
    }

    /** Reads the real output count and metering support. */
    override suspend fun refine(device: DeviceConfig): DeviceConfig {
        return if (device.protocolVersion == "1") {
            val st = get(device, "/status")
            val relays = st["relays"].arr()?.size ?: 1
            val hasMeter = st["meters"].arr()?.isNotEmpty() == true
            val settings = runCatching { get(device, "/settings") }.getOrNull()
            device.copy(
                channels = relays,
                name = settings?.get("name").str()?.ifBlank { null } ?: device.name,
                capabilities = caps(1, relays, hasMeter),
            )
        } else {
            val st = rpc(device, "Shelly.GetStatus").obj() ?: return device
            val switches = st.keys.filter { it.startsWith("switch:") }
            val hasMeter = switches.any { st[it]["apower"] != null }
            val info = runCatching { rpc(device, "Shelly.GetDeviceInfo") }.getOrNull()
            device.copy(
                channels = switches.size.coerceAtLeast(1),
                name = info?.get("name").str()?.ifBlank { null } ?: device.name,
                model = info?.get("model").str() ?: device.model,
                capabilities = caps(2, switches.size, hasMeter),
            )
        }
    }

    // ---------- state & control ----------

    override suspend fun getState(device: DeviceConfig): PlugState {
        if (device.protocolVersion == "1") {
            val st = get(device, "/status")
            val relays = st["relays"].arr() ?: throw PlugException.Protocol("No relays in /status")
            val meters = st["meters"].arr()
            val emeters = st["emeters"].arr()
            val power = (meters?.mapNotNull { it["power"].dbl() } ?: emptyList()) + (emeters?.mapNotNull { it["power"].dbl() } ?: emptyList())
            return PlugState(
                channels = relays.mapIndexed { i, r -> ChannelState(i, r["ison"].bool() == true) },
                powerW = power.takeIf { it.isNotEmpty() }?.sum(),
                voltageV = emeters?.firstOrNull()?.get("voltage").dbl(),
                countdownSeconds = relays.firstOrNull()?.let { if (it["has_timer"].bool() == true) it["timer_remaining"].int() else null },
            )
        }
        val st = rpc(device, "Shelly.GetStatus").obj() ?: throw PlugException.Protocol("Bad status")
        val switches = st.keys.filter { it.startsWith("switch:") }.sortedBy { it.substringAfter(':').toIntOrNull() ?: 0 }
        if (switches.isEmpty()) throw PlugException.Unsupported("This Shelly has no switch outputs")
        val powers = switches.mapNotNull { st[it]["apower"].dbl() }
        val first = st[switches.first()]
        return PlugState(
            channels = switches.mapIndexed { i, k -> ChannelState(i, st[k]["output"].bool() == true) },
            powerW = powers.takeIf { it.isNotEmpty() }?.sum(),
            voltageV = first["voltage"].dbl(),
            currentA = first["current"].dbl(),
            energyKwh = first.at("aenergy.total").dbl()?.div(1000),
            countdownSeconds = first["timer_duration"].dbl()?.let { d ->
                first["timer_started_at"].dbl()?.let { s -> (d - (System.currentTimeMillis() / 1000.0 - s)).toInt().coerceAtLeast(0) }
            },
        )
    }

    override suspend fun setPower(device: DeviceConfig, on: Boolean, channel: Int): PlugState? {
        if (device.protocolVersion == "1") {
            get(device, "/relay/$channel?turn=${if (on) "on" else "off"}")
        } else {
            rpc(device, "Switch.Set", buildJsonObject { put("id", channel); put("on", on) })
        }
        return null
    }

    override suspend fun setCountdown(device: DeviceConfig, channel: Int, seconds: Int, turnOn: Boolean) {
        // Shelly timers "flip back" after N seconds: to end ON we start OFF, and vice versa.
        if (device.protocolVersion == "1") {
            get(device, "/relay/$channel?turn=${if (turnOn) "off" else "on"}&timer=$seconds")
        } else {
            rpc(device, "Switch.Set", buildJsonObject { put("id", channel); put("on", !turnOn); put("toggle_after", seconds) })
        }
    }

    override suspend fun cancelCountdown(device: DeviceConfig, channel: Int) {
        // Re-issuing the current state without a timer clears it.
        val on = getState(device).isOn(channel)
        setPower(device, on, channel)
    }

    override suspend fun setLed(device: DeviceConfig, on: Boolean) {
        if (device.protocolVersion == "1") get(device, "/settings?led_status_disable=${!on}")
        else {
            // TODO(shelly): Gen2 plugs expose LEDs via PLUGS_UI.SetConfig; other Gen2 devices have no LED.
            rpc(device, "PLUGS_UI.SetConfig", buildJsonObject { putJsonObject("config") { putJsonObject("leds") { put("mode", if (on) "switch" else "off") } } })
        }
    }

    override suspend fun renameOnDevice(device: DeviceConfig, name: String) {
        if (device.protocolVersion == "1") {
            val url: HttpUrl = (base(device.host, device.port) + "/settings").toHttpUrl().newBuilder().addQueryParameter("name", name).build()
            parse(client(device).exec(Request.Builder().url(url).build(), log, device.id, throwOnAuth = false))
        } else {
            rpc(device, "Sys.SetConfig", buildJsonObject { putJsonObject("config") { putJsonObject("device") { put("name", name) } } })
        }
    }

    // ---------- schedules ----------

    override val maxSchedules: Int = 20

    override suspend fun listSchedules(device: DeviceConfig): List<DeviceSchedule> {
        if (device.protocolVersion == "1") {
            val s = get(device, "/settings/relay/0")
            return s["schedule_rules"].arr()?.mapNotNull { r -> r.str()?.let { rule -> gen1Parse(rule)?.let { DeviceSchedule(rule, it) } } } ?: emptyList()
        }
        val jobs = rpc(device, "Schedule.List")["jobs"].arr() ?: return emptyList()
        return jobs.mapNotNull { j ->
            val id = j["id"].int() ?: return@mapNotNull null
            val call = j["calls"].arr()?.firstOrNull() ?: return@mapNotNull null
            if (call["method"].str() != "Switch.Set") return@mapNotNull null
            val spec = cronParse(j["timespec"].str() ?: return@mapNotNull null, call.at("params.on").bool() == true, call.at("params.id").int() ?: 0)
                ?: return@mapNotNull null
            DeviceSchedule(id.toString(), spec.copy(enabled = j["enable"].bool() != false))
        }
    }

    override suspend fun addSchedule(device: DeviceConfig, spec: ScheduleSpec): String {
        if (device.protocolVersion == "1") {
            val existing = listSchedules(device).map { it.deviceRuleId }
            val rule = gen1Format(spec)
            val all = (existing + rule).distinct().joinToString(",")
            get(device, "/settings/relay/${spec.channel}?schedule=true&schedule_rules=$all")
            return rule
        }
        val r = rpc(device, "Schedule.Create", buildJsonObject {
            put("enable", spec.enabled)
            put("timespec", cronFormat(spec))
            put("calls", buildJsonArray {
                add(buildJsonObject { put("method", "Switch.Set"); putJsonObject("params") { put("id", spec.channel); put("on", spec.turnOn) } })
            })
        })
        return r["id"].int()?.toString() ?: throw PlugException.Protocol("No schedule id")
    }

    override suspend fun deleteSchedule(device: DeviceConfig, deviceRuleId: String) {
        if (device.protocolVersion == "1") {
            val remaining = listSchedules(device).map { it.deviceRuleId }.filter { it != deviceRuleId }
            get(device, "/settings/relay/0?schedule=${remaining.isNotEmpty()}&schedule_rules=${remaining.joinToString(",")}")
            return
        }
        rpc(device, "Schedule.Delete", buildJsonObject { put("id", deviceRuleId.toInt()) })
    }

    companion object {
        private val CRON_DAYS = listOf("MON", "TUE", "WED", "THU", "FRI", "SAT", "SUN")

        /** Gen2 timespec: "ss mm hh DOM MON DOW". */
        fun cronFormat(s: ScheduleSpec): String {
            val dow = if (s.everyDay) "*" else s.days.sorted().joinToString(",") { CRON_DAYS[it - 1] }
            return "0 ${s.minute} ${s.hour} * * $dow"
        }

        fun cronParse(spec: String, on: Boolean, channel: Int): ScheduleSpec? {
            val p = spec.trim().split(Regex("\\s+"))
            if (p.size != 6) return null
            val minute = p[1].toIntOrNull() ?: return null
            val hour = p[2].toIntOrNull() ?: return null
            val days = if (p[5] == "*") (1..7).toSet() else p[5].split(",").mapNotNull { d ->
                CRON_DAYS.indexOf(d.uppercase().take(3)).takeIf { it >= 0 }?.plus(1) ?: d.toIntOrNull()?.let { if (it == 0) 7 else it }
            }.toSet()
            return ScheduleSpec(hour, minute, days, on, channel)
        }

        /** Gen1 rule: "HHMM-0123456-on", days 0 = Monday. */
        fun gen1Format(s: ScheduleSpec): String =
            "%02d%02d-%s-%s".format(s.hour, s.minute, s.days.sorted().joinToString("") { (it - 1).toString() }, if (s.turnOn) "on" else "off")

        fun gen1Parse(rule: String): ScheduleSpec? {
            val m = Regex("(\\d{2})(\\d{2})-(\\d+)-(on|off)").matchEntire(rule) ?: return null
            return ScheduleSpec(
                m.groupValues[1].toInt(), m.groupValues[2].toInt(),
                m.groupValues[3].map { it.digitToInt() + 1 }.toSet(), m.groupValues[4] == "on",
            )
        }
    }
}
