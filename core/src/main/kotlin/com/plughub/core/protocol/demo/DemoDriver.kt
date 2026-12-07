package com.plughub.core.protocol.demo

import com.plughub.core.driver.CountdownSupport
import com.plughub.core.driver.DeviceScheduleSupport
import com.plughub.core.driver.DiscoveryEnv
import com.plughub.core.driver.LedSupport
import com.plughub.core.driver.PlugDriver
import com.plughub.core.driver.PlugException
import com.plughub.core.driver.PushSupport
import com.plughub.core.driver.RenameSupport
import com.plughub.core.model.Brand
import com.plughub.core.model.Capability
import com.plughub.core.model.ChannelState
import com.plughub.core.model.DeviceConfig
import com.plughub.core.model.DeviceSchedule
import com.plughub.core.model.DiscoveredDevice
import com.plughub.core.model.Needs
import com.plughub.core.model.PlugState
import com.plughub.core.model.ScheduleSpec
import com.plughub.core.util.LogDir
import com.plughub.core.util.ProtocolLog
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import java.util.concurrent.ConcurrentHashMap
import kotlin.math.max
import kotlin.random.Random

/**
 * Simulated plugs so the whole app can be used, demoed and screenshotted without
 * hardware. Behaves like a real driver: latency, metering noise, countdowns, schedules,
 * an always-offline device and one that needs a key.
 */
class DemoDriver(
    private val log: ProtocolLog,
    private val latencyMs: LongRange = 120L..450L,
    private val random: Random = Random.Default,
) : PlugDriver, CountdownSupport, DeviceScheduleSupport, LedSupport, RenameSupport, PushSupport {

    override val brands = setOf(Brand.DEMO)

    private class Sim(
        var channels: MutableList<Boolean>,
        val loadW: List<Double>,
        var led: Boolean = true,
        var countdownEndsAt: Long? = null,
        var countdownTurnsOn: Boolean = false,
        val schedules: MutableMap<String, ScheduleSpec> = linkedMapOf(),
    )

    private val sims = ConcurrentHashMap<String, Sim>()
    private var nextRule = 1

    private fun sim(d: DeviceConfig): Sim = sims.getOrPut(d.id) {
        val load = when (d.extra("demo.kind")) {
            "heater" -> listOf(1450.0)
            "lamp" -> listOf(9.5)
            "tv" -> listOf(85.0, 12.0, 6.0, 2.5)
            "fan" -> listOf(38.0)
            "coffee" -> listOf(950.0)
            else -> List(d.channels) { 20.0 }
        }
        Sim(MutableList(d.channels) { it == 0 && d.extra("demo.kind") == "lamp" }, load)
    }

    private suspend fun latency(d: DeviceConfig) {
        delay(random.nextLong(latencyMs.first, latencyMs.last + 1))
        when (d.extra("demo.behaviour")) {
            "offline" -> throw PlugException.Offline("Demo: this plug is unplugged on purpose")
            "needsKey" -> if (d.credentials.localKey.isNullOrEmpty()) throw PlugException.NeedsKey()
        }
    }

    private fun tick(d: DeviceConfig, s: Sim) {
        val ends = s.countdownEndsAt ?: return
        if (System.currentTimeMillis() >= ends) {
            s.channels[0] = s.countdownTurnsOn
            s.countdownEndsAt = null
        }
    }

    private fun snapshot(d: DeviceConfig, s: Sim): PlugState {
        tick(d, s)
        val metering = d.has(Capability.METERING)
        val watts = if (metering) s.channels.indices.sumOf { i ->
            if (s.channels[i]) s.loadW.getOrElse(i) { 10.0 } * (0.94 + random.nextDouble() * 0.12) else 0.0
        } else null
        return PlugState(
            channels = s.channels.mapIndexed { i, on -> ChannelState(i, on, if (s.channels.size > 1) listOf("TV", "Soundbar", "Console", "Lamp").getOrNull(i) else null) },
            powerW = watts?.let { Math.round(it * 10) / 10.0 },
            voltageV = if (metering) 229.0 + random.nextDouble() * 3 else null,
            currentA = watts?.let { it / 230.0 },
            ledOn = s.led,
            countdownSeconds = s.countdownEndsAt?.let { max(0, ((it - System.currentTimeMillis()) / 1000).toInt()) },
        )
    }

    override fun discover(env: DiscoveryEnv): Flow<DiscoveredDevice> = flow {
        for (d in demoDevices()) {
            delay(random.nextLong(150, 600))
            emit(
                DiscoveredDevice(
                    stableId = d.id, brand = Brand.DEMO, host = d.host, name = d.name, model = d.model, mac = d.mac,
                    channels = d.channels, capabilities = d.capabilities, extras = d.extras,
                    needs = if (d.extra("demo.behaviour") == "needsKey") Needs.KEY else Needs.NONE, source = "Demo",
                ),
            )
        }
    }

    override suspend fun probe(host: String, env: DiscoveryEnv): DiscoveredDevice? = null

    override suspend fun getState(device: DeviceConfig): PlugState {
        latency(device)
        val s = sim(device)
        log.log(device.id, LogDir.OUT, "demo get_state")
        return snapshot(device, s).also { log.log(device.id, LogDir.IN, "demo state on=${it.channels.map { c -> c.on }} power=${it.powerW}") }
    }

    override suspend fun setPower(device: DeviceConfig, on: Boolean, channel: Int): PlugState? {
        latency(device)
        if (device.extra("demo.behaviour") == "flaky" && random.nextInt(4) == 0) {
            throw PlugException.Offline("Demo: simulated dropped command (this plug fails 1 in 4 times)")
        }
        val s = sim(device)
        log.log(device.id, LogDir.OUT, "demo set_power ch=$channel on=$on")
        s.channels[channel] = on
        return snapshot(device, s)
    }

    override suspend fun setCountdown(device: DeviceConfig, channel: Int, seconds: Int, turnOn: Boolean) {
        latency(device)
        val s = sim(device)
        s.channels[channel] = !turnOn
        s.countdownTurnsOn = turnOn
        s.countdownEndsAt = System.currentTimeMillis() + seconds * 1000L
    }

    override suspend fun cancelCountdown(device: DeviceConfig, channel: Int) {
        latency(device)
        sim(device).countdownEndsAt = null
    }

    override suspend fun listSchedules(device: DeviceConfig): List<DeviceSchedule> {
        latency(device)
        return sim(device).schedules.map { (id, spec) -> DeviceSchedule(id, spec) }
    }

    override suspend fun addSchedule(device: DeviceConfig, spec: ScheduleSpec): String {
        latency(device)
        val id = "demo-${nextRule++}"
        sim(device).schedules[id] = spec
        return id
    }

    override suspend fun deleteSchedule(device: DeviceConfig, deviceRuleId: String) {
        latency(device)
        sim(device).schedules.remove(deviceRuleId)
    }

    override suspend fun setLed(device: DeviceConfig, on: Boolean) {
        latency(device); sim(device).led = on
    }

    override suspend fun renameOnDevice(device: DeviceConfig, name: String) {
        latency(device)
    }

    override fun observe(device: DeviceConfig): Flow<PlugState> = flow {
        while (true) {
            if (device.extra("demo.behaviour") == "offline") throw PlugException.Offline("Demo offline")
            emit(snapshot(device, sim(device)))
            delay(2_000)
        }
    }

    companion object {
        private fun demo(
            id: String, name: String, kind: String, room: String, channels: Int = 1,
            caps: Set<Capability>, behaviour: String? = null,
        ) = DeviceConfig(
            id = "demo:$id", brand = Brand.DEMO, host = "demo.local", name = name, model = "Demo $kind",
            mac = null, channels = channels,
            capabilities = caps + Capability.POWER + Capability.PUSH_UPDATES + (if (channels > 1) setOf(Capability.MULTI_OUTLET) else emptySet()),
            extras = buildMap {
                put("demo.kind", kind); put("demo.room", room)
                behaviour?.let { put("demo.behaviour", it) }
            },
        )

        private val ALL = setOf(Capability.METERING, Capability.DEVICE_COUNTDOWN, Capability.DEVICE_SCHEDULES, Capability.LED, Capability.RENAME_ON_DEVICE)

        fun demoDevices(): List<DeviceConfig> = listOf(
            demo("lamp", "Reading lamp", "lamp", "Living room", caps = ALL),
            demo("tv", "TV corner", "tv", "Living room", channels = 4, caps = setOf(Capability.METERING, Capability.LED)),
            demo("heater", "Space heater", "heater", "Bedroom", caps = ALL),
            demo("fan", "Desk fan", "fan", "Office", caps = setOf(Capability.DEVICE_COUNTDOWN), behaviour = "flaky"),
            demo("coffee", "Coffee maker", "coffee", "Kitchen", caps = setOf(Capability.METERING, Capability.DEVICE_SCHEDULES)),
            demo("garage", "Garage freezer", "freezer", "Garage", caps = setOf(Capability.METERING), behaviour = "offline"),
            demo("xmas", "Holiday lights", "lights", "Living room", caps = emptySet(), behaviour = "needsKey"),
        )
    }
}
