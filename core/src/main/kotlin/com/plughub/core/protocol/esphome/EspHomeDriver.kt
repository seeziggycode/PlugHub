package com.plughub.core.protocol.esphome

import com.plughub.core.driver.DiscoveryEnv
import com.plughub.core.driver.PlugDriver
import com.plughub.core.driver.PlugException
import com.plughub.core.driver.PushSupport
import com.plughub.core.model.Brand
import com.plughub.core.model.Capability
import com.plughub.core.model.ChannelState
import com.plughub.core.model.DeviceConfig
import com.plughub.core.model.DiscoveredDevice
import com.plughub.core.model.Ids
import com.plughub.core.model.Needs
import com.plughub.core.model.PlugState
import com.plughub.core.net.LanHttp
import com.plughub.core.net.await
import com.plughub.core.net.exec
import com.plughub.core.net.parseJsonOrNull
import com.plughub.core.protocol.bool
import com.plughub.core.protocol.dbl
import com.plughub.core.protocol.get
import com.plughub.core.protocol.str
import com.plughub.core.util.LogDir
import com.plughub.core.util.ProtocolLog
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.channelFlow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.isActive
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.JsonElement
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.net.URLEncoder
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit

/**
 * ESPHome devices with the `web_server` component: REST (/switch/<id>/turn_on) plus the
 * /events server-sent-event stream for push. Discovery via mDNS _esphomelib._tcp.
 *
 * Entity ids: web_server v1/v2 use "switch-<object_id>"; newer releases may use
 * "switch/<name>". Both are accepted. extras["esphome.switches"] holds the URL ids,
 * extras["esphome.power"] an optional power sensor id.
 * TODO(esphome): devices without web_server only speak the native API (port 6053,
 *  protobuf + Noise encryption), which isn't implemented.
 */
class EspHomeDriver(private val log: ProtocolLog) : PlugDriver, PushSupport {
    override val brands = setOf(Brand.ESPHOME)

    private val streamClient: OkHttpClient by lazy { LanHttp.client.newBuilder().readTimeout(0, TimeUnit.MILLISECONDS).callTimeout(0, TimeUnit.MILLISECONDS).build() }
    private val lastStates = ConcurrentHashMap<String, PlugState>()

    private fun client(device: DeviceConfig) = LanHttp.withBasicAuth(device.credentials.username, device.credentials.password)
    private fun base(d: DeviceConfig) = "http://${d.host}${d.port?.takeIf { it != 80 }?.let { ":$it" } ?: ""}"

    override fun discover(env: DiscoveryEnv): Flow<DiscoveredDevice> = channelFlow {
        val seen = ConcurrentHashMap.newKeySet<String>()
        withTimeoutOrNull(env.listenMs) {
            env.mdns.browse("_esphomelib._tcp").collect { svc ->
                if (!seen.add(svc.host)) return@collect
                val mac = Ids.normalizeMac(svc.txt["mac"])
                val name = svc.txt["friendly_name"]?.ifBlank { null } ?: svc.name
                val probed = probe(svc.host, env)
                send(
                    probed?.copy(source = "mDNS", name = name, mac = mac ?: probed.mac, stableId = mac?.let { Ids.of(Brand.ESPHOME, it) } ?: probed.stableId)
                        ?: DiscoveredDevice(
                            stableId = Ids.of(Brand.ESPHOME, mac ?: svc.name), brand = Brand.ESPHOME, host = svc.host,
                            name = name, mac = mac, needs = Needs.IDENTIFY, source = "mDNS",
                            extras = mapOf("esphome.noWebServer" to "1"),
                        ),
                )
            }
        }
    }

    /** Reads the first burst of SSE "state" events to enumerate entities. */
    private suspend fun snapshot(host: String, port: Int?, client: OkHttpClient, timeoutMs: Long = 2500): Map<String, JsonElement> {
        val out = linkedMapOf<String, JsonElement>()
        withTimeoutOrNull(timeoutMs) {
            sseEvents("http://$host${port?.takeIf { it != 80 }?.let { ":$it" } ?: ""}/events", client).collect { (event, data) ->
                if (event == "state") {
                    val j = data.parseJsonOrNull() ?: return@collect
                    j["id"].str()?.let { out[it] = j }
                }
            }
        }
        return out
    }

    override suspend fun probe(host: String, env: DiscoveryEnv): DiscoveredDevice? {
        // Cheap check first: the web UI page mentions ESPHome.
        val r = runCatching { LanHttp.probeClient.exec(Request.Builder().url("http://$host/").build(), env.log, null, throwOnAuth = false) }.getOrNull()
            ?: return null
        val looksEsp = r.body.contains("esphome", true) || r.headers.entries.any { it.value.contains("esphome", true) }
        if (!looksEsp && r.code != 401) return null
        if (r.code == 401) {
            return DiscoveredDevice(stableId = "esphome:ip-$host", brand = Brand.ESPHOME, host = host, name = "ESPHome device", needs = Needs.LOGIN, source = "Network scan")
        }
        val entities = runCatching { snapshot(host, null, LanHttp.client) }.getOrDefault(emptyMap())
        val switches = entities.keys.filter { isSwitch(it) }
        if (switches.isEmpty()) return null
        val power = entities.keys.firstOrNull { isSensor(it) && it.contains("power", true) && !it.contains("factor", true) }
        return DiscoveredDevice(
            stableId = "esphome:ip-$host", brand = Brand.ESPHOME, host = host, name = "ESPHome plug",
            channels = switches.size,
            capabilities = buildSet {
                add(Capability.POWER); add(Capability.PUSH_UPDATES)
                if (switches.size > 1) add(Capability.MULTI_OUTLET)
                if (power != null) add(Capability.METERING)
            },
            extras = buildMap {
                put(EXTRA_SWITCHES, switches.joinToString("|") { urlId(it) })
                put(EXTRA_SWITCH_NAMES, switches.joinToString("|") { (entities[it]?.get("name").str() ?: urlId(it)) })
                power?.let { put(EXTRA_POWER, urlId(it)) }
            },
            source = "Network scan",
        )
    }

    override suspend fun refine(device: DeviceConfig): DeviceConfig {
        val probed = probe(device.host, DiscoveryEnv(log = log)) ?: return device
        return device.copy(channels = probed.channels, capabilities = probed.capabilities, extras = device.extras + probed.extras)
    }

    private fun switchIds(device: DeviceConfig) = device.extra(EXTRA_SWITCHES)?.split("|")?.filter { it.isNotBlank() }
        ?: throw PlugException.Protocol("No switches known; remove and re-add the device")

    override suspend fun getState(device: DeviceConfig): PlugState {
        val ids = switchIds(device)
        val names = device.extra(EXTRA_SWITCH_NAMES)?.split("|")
        val channels = ids.mapIndexed { i, id ->
            val r = client(device).exec(Request.Builder().url("${base(device)}/switch/${enc(id)}").build(), log, device.id, device.credentials.secretValues())
            if (!r.ok) throw PlugException.Protocol("ESPHome HTTP ${r.code}")
            val j = r.body.parseJsonOrNull()
            ChannelState(i, j["value"].bool() ?: j["state"].bool() ?: false, names?.getOrNull(i)?.takeIf { ids.size > 1 })
        }
        val power = device.extra(EXTRA_POWER)?.let { p ->
            runCatching {
                client(device).exec(Request.Builder().url("${base(device)}/sensor/${enc(p)}").build(), log, device.id).body.parseJsonOrNull()["value"].dbl()
            }.getOrNull()
        }
        return PlugState(channels, powerW = power).also { lastStates[device.id] = it }
    }

    override suspend fun setPower(device: DeviceConfig, on: Boolean, channel: Int): PlugState? {
        val id = switchIds(device).getOrNull(channel) ?: throw PlugException.Unsupported("No outlet $channel")
        val req = Request.Builder().url("${base(device)}/switch/${enc(id)}/${if (on) "turn_on" else "turn_off"}")
            .post(ByteArray(0).toRequestBody("text/plain".toMediaType())).build()
        val r = client(device).exec(req, log, device.id, device.credentials.secretValues())
        if (!r.ok) throw PlugException.Protocol("ESPHome HTTP ${r.code}")
        return null
    }

    override fun observe(device: DeviceConfig): Flow<PlugState> = channelFlow {
        val ids = switchIds(device)
        val power = device.extra(EXTRA_POWER)
        var state = lastStates[device.id] ?: runCatching { getState(device) }.getOrNull() ?: PlugState(ids.indices.map { ChannelState(it, false) })
        send(state)
        while (currentCoroutineContext().isActive) {
            try {
                sseEvents("${base(device)}/events", streamClient, device.credentials.username, device.credentials.password).collect { (event, data) ->
                    if (event != "state") return@collect
                    val j = data.parseJsonOrNull() ?: return@collect
                    val id = j["id"].str() ?: return@collect
                    val uid = urlId(id)
                    val idx = ids.indexOf(uid)
                    if (idx >= 0) {
                        state = state.withChannel(idx, j["value"].bool() ?: j["state"].bool() ?: false)
                        send(state)
                    } else if (uid == power) {
                        state = state.copy(powerW = j["value"].dbl())
                        send(state)
                    }
                }
            } catch (e: Exception) {
                log.log(device.id, LogDir.INFO, "Event stream ended: ${e.javaClass.simpleName}")
            }
            delay(5_000)
        }
    }

    /** Minimal SSE reader: emits (event, data) pairs. */
    private fun sseEvents(url: String, client: OkHttpClient, user: String? = null, pass: String? = null): Flow<Pair<String, String>> = flow {
        val c = if (user.isNullOrEmpty() && pass.isNullOrEmpty()) client else client.newBuilder().addInterceptor { ch ->
            ch.proceed(ch.request().newBuilder().header("Authorization", okhttp3.Credentials.basic(user ?: "", pass ?: "")).build())
        }.build()
        c.newCall(Request.Builder().url(url).header("Accept", "text/event-stream").build()).await().use { resp ->
            if (!resp.isSuccessful) throw PlugException.Protocol("SSE HTTP ${resp.code}")
            val source = resp.body.source()
            var event = "message"
            val data = StringBuilder()
            while (currentCoroutineContext().isActive) {
                val line = source.readUtf8Line() ?: break
                when {
                    line.isEmpty() -> {
                        if (data.isNotEmpty()) emit(event to data.toString())
                        event = "message"; data.clear()
                    }
                    line.startsWith("event:") -> event = line.substringAfter(":").trim()
                    line.startsWith("data:") -> { if (data.isNotEmpty()) data.append('\n'); data.append(line.substringAfter(":").trim()) }
                }
            }
        }
    }.flowOn(Dispatchers.IO)

    companion object {
        const val EXTRA_SWITCHES = "esphome.switches"
        const val EXTRA_SWITCH_NAMES = "esphome.switchNames"
        const val EXTRA_POWER = "esphome.power"

        fun isSwitch(id: String) = id.startsWith("switch-") || id.startsWith("switch/")
        fun isSensor(id: String) = id.startsWith("sensor-") || id.startsWith("sensor/")

        /** "switch-relay" -> "relay", "switch/Relay" -> "Relay". */
        fun urlId(id: String) = id.substringAfter('-').let { if (id.contains('/')) id.substringAfter('/') else it }

        private fun enc(s: String) = URLEncoder.encode(s, "UTF-8").replace("+", "%20")
    }
}
