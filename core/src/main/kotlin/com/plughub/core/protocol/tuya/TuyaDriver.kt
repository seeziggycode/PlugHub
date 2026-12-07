package com.plughub.core.protocol.tuya

import com.plughub.core.driver.CountdownSupport
import com.plughub.core.driver.DiscoveryEnv
import com.plughub.core.driver.PlugDriver
import com.plughub.core.driver.PlugException
import com.plughub.core.driver.PushSupport
import com.plughub.core.model.Brand
import com.plughub.core.model.Capability
import com.plughub.core.model.DeviceConfig
import com.plughub.core.model.DiscoveredDevice
import com.plughub.core.model.Ids
import com.plughub.core.model.Needs
import com.plughub.core.model.PlugState
import com.plughub.core.net.LenientJson
import com.plughub.core.net.Tcp
import com.plughub.core.net.Udp
import com.plughub.core.util.LogDir
import com.plughub.core.util.ProtocolLog
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.channelFlow
import kotlinx.coroutines.flow.mapNotNull
import kotlinx.coroutines.flow.merge
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonObject
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.util.concurrent.ConcurrentHashMap

/**
 * Tuya / Smart Life / most no-name plugs. Local protocol 3.1 - 3.5 on TCP 6668,
 * discovery by UDP broadcast on 6666 / 6667 / 7000. Reference: tinytuya.
 *
 * Tuya devices accept very few simultaneous connections (often one), so the driver
 * keeps at most one [TuyaSession] per device. Without observers a session is closed
 * right after each command; while the UI observes the device the session stays open
 * with a heartbeat and pushes STATUS updates.
 */
class TuyaDriver(private val log: ProtocolLog) : PlugDriver, PushSupport, CountdownSupport {
    override val brands = setOf(Brand.TUYA)

    private class Entry(val session: TuyaSession, var observers: Int = 0, var key: String)

    private val entries = ConcurrentHashMap<String, Entry>()
    private val locks = ConcurrentHashMap<String, Mutex>()
    private val lastStates = ConcurrentHashMap<String, PlugState>()

    private fun lockFor(id: String) = locks.getOrPut(id) { Mutex() }

    override fun discover(env: DiscoveryEnv): Flow<DiscoveredDevice> = channelFlow {
        // v3.5 devices only announce after a REQ_DEVINFO broadcast to port 7000.
        val myIp = env.subnet?.address?.hostAddress
        val bcast = env.subnet?.broadcast
        if (myIp != null && bcast != null) launch(Dispatchers.IO) {
            val pkt = TuyaDiscoveryCodec.requestDevInfo(myIp)
            runCatching {
                DatagramSocket().use { s ->
                    s.broadcast = true
                    repeat(3) {
                        s.send(DatagramPacket(pkt, pkt.size, bcast, 7000))
                        delay(env.listenMs / 3)
                    }
                }
            }
        }
        val seen = ConcurrentHashMap.newKeySet<String>()
        merge(
            Udp.listen(6666, env.listenMs),
            Udp.listen(6667, env.listenMs),
            Udp.listen(7000, env.listenMs),
        ).mapNotNull { dg ->
            val b = TuyaDiscoveryCodec.parse(dg.data) ?: return@mapNotNull null
            if (b.gwId == null || !seen.add(b.gwId)) return@mapNotNull null
            env.log.log(Ids.of(Brand.TUYA, b.gwId), LogDir.IN, "UDP broadcast from ${dg.from.hostAddress}: version=${b.version} productKey=${b.productKey}")
            DiscoveredDevice(
                stableId = Ids.of(Brand.TUYA, b.gwId),
                brand = Brand.TUYA,
                host = b.ip ?: dg.from.hostAddress,
                port = 6668,
                name = b.name ?: "Smart plug",
                model = b.productKey,
                mac = Ids.normalizeMac(b.mac),
                protocolVersion = b.version ?: "3.3",
                capabilities = setOf(Capability.POWER, Capability.PUSH_UPDATES),
                extras = mapOf(EXTRA_DEVICE_ID to b.gwId),
                needs = Needs.KEY,
                source = "UDP broadcast",
            )
        }.collect { send(it) }
    }

    override suspend fun probe(host: String, env: DiscoveryEnv): DiscoveredDevice? {
        if (!Tcp.isOpen(host, 6668, 600)) return null
        // The device ID is only learned from its broadcast; until then key it by IP.
        return DiscoveredDevice(
            stableId = "tuya:ip-$host",
            brand = Brand.TUYA,
            host = host,
            port = 6668,
            name = "Smart plug",
            protocolVersion = null,
            needs = Needs.KEY,
            source = "Network scan",
            openPorts = setOf(6668),
        )
    }

    private fun deviceIdOf(device: DeviceConfig): String =
        device.extra(EXTRA_DEVICE_ID) ?: device.id.substringAfter("tuya:")

    private suspend fun <T> withSession(device: DeviceConfig, block: suspend (TuyaSession) -> T): T {
        val key = device.credentials.localKey?.trim()
        if (key.isNullOrEmpty()) throw PlugException.NeedsKey()
        if (key.length != 16) throw PlugException.BadKey("Local key must be 16 characters, got ${key.length}")
        val version = TuyaVersion.parse(device.protocolVersion)
        val session = lockFor(device.id).withLock {
            val existing = entries[device.id]
            if (existing != null && existing.session.isOpen && existing.key == key &&
                existing.session.protocol.version == version
            ) {
                existing.session
            } else {
                existing?.session?.close()
                val s = TuyaSession(device.id, device.host, device.port ?: 6668, version, key, log)
                s.device22 = device.extra(EXTRA_DEV22) == "1" || deviceIdOf(device).length == 22 && version.number < 3.4
                s.open()
                entries[device.id] = Entry(s, existing?.observers ?: 0, key)
                s
            }
        }
        try {
            return block(session)
        } finally {
            lockFor(device.id).withLock {
                val e = entries[device.id]
                if (e != null && e.session === session && e.observers == 0) {
                    session.close()
                    entries.remove(device.id)
                }
            }
        }
    }

    private fun ts() = (System.currentTimeMillis() / 1000).toString()

    private suspend fun queryDps(s: TuyaSession, device: DeviceConfig): Map<String, JsonElement> {
        val id = deviceIdOf(device)
        val v = s.protocol.version
        repeat(2) {
            val resp = when {
                v.number >= 3.4 -> s.request(TuyaCmd.DP_QUERY_NEW, "{}") { it.text.contains("dps") || it.cmd == TuyaCmd.DP_QUERY_NEW && it.text.isNotEmpty() }
                s.device22 -> {
                    val dpsReq = TuyaDpMap.fromExtras(device.extras).switchDps.associateWith { JsonNull }
                    val json = buildJsonObject {
                        put("devId", id); put("uid", id); put("t", ts())
                        put("dps", TuyaDpMap.dpsObject(dpsReq))
                    }.toString()
                    s.request(TuyaCmd.CONTROL_NEW, json) { it.text.contains("dps") }
                }
                else -> {
                    val json = buildJsonObject { put("gwId", id); put("devId", id); put("uid", id); put("t", ts()) }.toString()
                    s.request(TuyaCmd.DP_QUERY, json) { it.text.contains("dps") || it.text.contains("data unvalid") || it.cmd == TuyaCmd.DP_QUERY }
                }
            } ?: throw PlugException.Offline("No status reply")
            if (resp.text.contains("data unvalid")) {
                log.log(device.id, LogDir.INFO, "Device answered 'data unvalid'; switching to device22 mode")
                s.device22 = true
                return@repeat
            }
            if (resp.text.isEmpty() && !resp.msg.integrityOk) throw PlugException.BadKey("Status reply failed its checksum")
            val json = runCatching { LenientJson.parseToJsonElement(resp.text) }.getOrNull()
                ?: throw if (!resp.msg.integrityOk) PlugException.BadKey("Undecodable reply (wrong key?)")
                else PlugException.Protocol("Unparseable status: ${resp.text.take(80)}")
            return TuyaDpMap.extractDps(json) ?: throw PlugException.Protocol("No dps in reply")
        }
        throw PlugException.Protocol("Device kept rejecting status queries")
    }

    override suspend fun getState(device: DeviceConfig): PlugState = withSession(device) { s ->
        val dps = queryDps(s, device)
        TuyaDpMap.fromExtras(device.extras).toState(dps, lastStates[device.id]).also { lastStates[device.id] = it }
    }

    /** Reads a live snapshot and fills in DP layout / capabilities if they weren't imported. */
    override suspend fun refine(device: DeviceConfig): DeviceConfig = withSession(device) { s ->
        val dps = queryDps(s, device)
        val map = if (device.extras.containsKey(TuyaDpMap.K_SWITCH)) TuyaDpMap.fromExtras(device.extras) else TuyaDpMap.infer(dps)
        val extras = device.extras + map.toExtras() + (if (s.device22) mapOf(EXTRA_DEV22 to "1") else emptyMap())
        device.copy(extras = extras, channels = map.switchDps.size, capabilities = map.capabilities())
    }

    private suspend fun control(s: TuyaSession, device: DeviceConfig, dps: Map<String, JsonElement>): Map<String, JsonElement>? {
        val id = deviceIdOf(device)
        val v = s.protocol.version
        val (cmd, json) = if (v.number >= 3.4) {
            TuyaCmd.CONTROL_NEW to buildJsonObject {
                put("protocol", 5)
                put("t", System.currentTimeMillis() / 1000)
                putJsonObject("data") { put("dps", TuyaDpMap.dpsObject(dps)) }
            }.toString()
        } else {
            TuyaCmd.CONTROL to buildJsonObject {
                put("devId", id); put("uid", id); put("t", ts())
                put("dps", TuyaDpMap.dpsObject(dps))
            }.toString()
        }
        val mark = s.mark()
        val first = s.request(cmd, json) { it.cmd == TuyaCmd.STATUS || it.cmd == cmd }
            ?: throw PlugException.Offline("No reply to command")
        if (first.msg.retcode != null && first.msg.retcode != 0 && first.text.isEmpty()) {
            throw PlugException.Protocol("Device returned error code ${first.msg.retcode}")
        }
        val statusEvent = if (first.text.contains("dps")) first
        else s.awaitFrame(mark, 1500) { it.cmd == TuyaCmd.STATUS && it.text.contains("dps") }
        return statusEvent?.let { TuyaDpMap.extractDps(runCatching { LenientJson.parseToJsonElement(it.text) }.getOrNull()) }
    }

    override suspend fun setPower(device: DeviceConfig, on: Boolean, channel: Int): PlugState? = withSession(device) { s ->
        val map = TuyaDpMap.fromExtras(device.extras)
        val dp = map.switchDps.getOrNull(channel) ?: throw PlugException.Unsupported("No outlet $channel")
        val reported = control(s, device, mapOf(dp to JsonPrimitive(on)))
        val base = lastStates[device.id] ?: map.toState(emptyMap())
        val state = if (reported != null) map.toState(reported, base.withChannel(channel, on)) else base.withChannel(channel, on)
        lastStates[device.id] = state
        state
    }

    override suspend fun setCountdown(device: DeviceConfig, channel: Int, seconds: Int, turnOn: Boolean) {
        val map = TuyaDpMap.fromExtras(device.extras)
        val dp = map.countdownDps.getOrNull(channel) ?: throw PlugException.Unsupported("No countdown DP")
        // Tuya countdowns toggle the outlet when they expire, so make sure the outlet is in
        // the opposite state first.
        withSession(device) { s ->
            val sw = map.switchDps.getOrNull(channel) ?: "1"
            control(s, device, mapOf(sw to JsonPrimitive(!turnOn), dp to JsonPrimitive(seconds)))
        }
    }

    override suspend fun cancelCountdown(device: DeviceConfig, channel: Int) {
        val map = TuyaDpMap.fromExtras(device.extras)
        val dp = map.countdownDps.getOrNull(channel) ?: throw PlugException.Unsupported("No countdown DP")
        withSession(device) { s -> control(s, device, mapOf(dp to JsonPrimitive(0))) }
    }

    override fun observe(device: DeviceConfig): Flow<PlugState> = channelFlow {
        val map = TuyaDpMap.fromExtras(device.extras)
        while (true) {
            // Open (or join) the persistent connection.
            val entry = try {
                withSession(device) { s ->
                    lockFor(device.id).withLock { entries[device.id]?.also { it.observers++ } }
                    s
                }
                entries[device.id]
            } catch (e: PlugException) {
                if (e is PlugException.NeedsKey || e is PlugException.BadKey) throw e
                null
            }
            if (entry == null) { delay(15_000); continue }
            val s = entry.session
            try {
                // Initial snapshot, then pushes.
                runCatching { queryDps(s, device) }.getOrNull()?.let { dps ->
                    send(map.toState(dps, lastStates[device.id]).also { lastStates[device.id] = it })
                }
                val hb = launch {
                    val id = deviceIdOf(device)
                    while (s.isOpen) {
                        delay(HEARTBEAT_MS)
                        runCatching { s.send(TuyaCmd.HEART_BEAT, buildJsonObject { put("gwId", id); put("devId", id) }.toString()) }
                        if (device.has(Capability.METERING)) {
                            // Ask metering DPs to refresh; the device answers with a STATUS push.
                            runCatching { s.send(TuyaCmd.UPDATEDPS, """{"dpId":[18,19,20]}""") }
                        }
                    }
                }
                var mark = s.mark()
                while (s.isOpen) {
                    val ev = s.awaitFrame(mark, HEARTBEAT_MS * 3) { it.cmd == TuyaCmd.STATUS || it.text.contains("dps") }
                    if (ev == null) {
                        if (System.currentTimeMillis() - s.lastActivity > HEARTBEAT_MS * 3) break // dead link
                        continue
                    }
                    mark = ev.index
                    val dps = TuyaDpMap.extractDps(runCatching { LenientJson.parseToJsonElement(ev.text) }.getOrNull()) ?: continue
                    val st = map.toState(dps, lastStates[device.id])
                    lastStates[device.id] = st
                    send(st)
                }
                hb.cancel()
            } finally {
                withContext(kotlinx.coroutines.NonCancellable) {
                    lockFor(device.id).withLock {
                        val e = entries[device.id]
                        if (e != null && e.session === s) {
                            e.observers--
                            if (e.observers <= 0) { s.close(); entries.remove(device.id) }
                        }
                    }
                }
            }
            delay(3_000) // reconnect after a drop
        }
    }

    override suspend fun disconnect(device: DeviceConfig) {
        lockFor(device.id).withLock { entries.remove(device.id)?.session?.close() }
    }

    companion object {
        const val EXTRA_DEVICE_ID = "tuya.deviceId"
        const val EXTRA_DEV22 = "tuya.device22"
        const val HEARTBEAT_MS = 10_000L
    }
}
