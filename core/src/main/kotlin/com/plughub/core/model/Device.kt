package com.plughub.core.model

import kotlinx.serialization.Serializable
import java.time.DayOfWeek

/**
 * Secrets for one device. Never written to disk in plain text: the app encrypts this
 * with Tink before it is stored, and it is redacted from every log line.
 */
@Serializable
data class Credentials(
    /** Tuya local_key (16 chars). */
    val localKey: String? = null,
    /** Login for Kasa/Tapo (TP-Link account), Shelly, Tasmota, Generic HTTP. */
    val username: String? = null,
    val password: String? = null,
    /** Sonoff eWeLink LAN-mode device key. */
    val deviceKey: String? = null,
) {
    val isEmpty: Boolean get() = localKey.isNullOrEmpty() && username.isNullOrEmpty() &&
        password.isNullOrEmpty() && deviceKey.isNullOrEmpty()

    /** All non-empty secret values, used by the log redactor. */
    fun secretValues(): List<String> = listOfNotNull(localKey, password, deviceKey).filter { it.length >= 3 }
}

/**
 * Everything a driver needs to talk to one device.
 *
 * [id] is the stable identity: it is built from the MAC address or the vendor device
 * ID, never from the IP address. [host] is only where the device was last seen and is
 * updated automatically when DHCP hands out a new address.
 */
@Serializable
data class DeviceConfig(
    val id: String,
    val brand: Brand,
    val host: String,
    val port: Int? = null,
    val name: String,
    val model: String? = null,
    val mac: String? = null,
    /** Driver-specific protocol flavour, e.g. Tuya "3.4", Kasa "klap2", Shelly "2". */
    val protocolVersion: String? = null,
    val channels: Int = 1,
    val capabilities: Set<Capability> = setOf(Capability.POWER),
    /** Driver-specific, non-secret settings (e.g. Tuya DP numbers, Generic HTTP URLs). */
    val extras: Map<String, String> = emptyMap(),
    val credentials: Credentials = Credentials(),
) {
    fun has(c: Capability) = c in capabilities
    fun extra(key: String): String? = extras[key]
}

data class ChannelState(val index: Int, val on: Boolean, val name: String? = null)

/** A snapshot of a device. */
data class PlugState(
    val channels: List<ChannelState>,
    val powerW: Double? = null,
    val voltageV: Double? = null,
    val currentA: Double? = null,
    val energyKwh: Double? = null,
    val ledOn: Boolean? = null,
    /** Seconds left on an on-device countdown, if one is running. */
    val countdownSeconds: Int? = null,
    val timestampMs: Long = System.currentTimeMillis(),
) {
    val anyOn: Boolean get() = channels.any { it.on }
    fun isOn(channel: Int) = channels.firstOrNull { it.index == channel }?.on ?: false

    fun withChannel(channel: Int, on: Boolean): PlugState {
        val exists = channels.any { it.index == channel }
        val updated = if (exists) channels.map { if (it.index == channel) it.copy(on = on) else it }
        else channels + ChannelState(channel, on)
        return copy(channels = updated.sortedBy { it.index }, timestampMs = System.currentTimeMillis())
    }

    companion object {
        fun single(on: Boolean, powerW: Double? = null) = PlugState(listOf(ChannelState(0, on)), powerW = powerW)
    }
}

/** A device found on the network that may or may not be configured yet. */
data class DiscoveredDevice(
    /** Same format as [DeviceConfig.id]; for unknown hosts it is "unknown:<ip>". */
    val stableId: String,
    val brand: Brand,
    val host: String,
    val port: Int? = null,
    val name: String,
    val model: String? = null,
    val mac: String? = null,
    val protocolVersion: String? = null,
    val channels: Int = 1,
    val capabilities: Set<Capability> = setOf(Capability.POWER),
    val extras: Map<String, String> = emptyMap(),
    val needs: Needs = Needs.NONE,
    /** How it was found: "mDNS", "SSDP", "UDP broadcast", "Network scan", "Manual". */
    val source: String,
    /** For unknown hosts: which ports answered, used for identification tips. */
    val openPorts: Set<Int> = emptySet(),
) {
    fun toConfig(credentials: Credentials = Credentials(), name: String = this.name) = DeviceConfig(
        id = stableId, brand = brand, host = host, port = port, name = name, model = model, mac = mac,
        protocolVersion = protocolVersion, channels = channels, capabilities = capabilities,
        extras = extras, credentials = credentials,
    )
}

/** A weekly schedule entry, stored on the plug where supported. */
@Serializable
data class ScheduleSpec(
    val hour: Int,
    val minute: Int,
    /** ISO day numbers: 1 = Monday ... 7 = Sunday. */
    val days: Set<Int>,
    val turnOn: Boolean,
    val channel: Int = 0,
    val enabled: Boolean = true,
) {
    val dayOfWeeks: List<DayOfWeek> get() = days.sorted().map { DayOfWeek.of(it) }
    val everyDay: Boolean get() = days.size == 7
}

/** A schedule as read back from a device, with the device's own identifier. */
data class DeviceSchedule(val deviceRuleId: String, val spec: ScheduleSpec)

object Ids {
    /** Normalises a MAC to lower-case colon form, or null if it doesn't look like one. */
    fun normalizeMac(raw: String?): String? {
        if (raw == null) return null
        val hex = raw.filter { it.isLetterOrDigit() }.lowercase()
        if (hex.length != 12 || hex.any { it !in "0123456789abcdef" }) return null
        if (hex == "000000000000") return null
        return hex.chunked(2).joinToString(":")
    }

    fun of(brand: Brand, macOrDeviceId: String): String {
        val key = normalizeMac(macOrDeviceId) ?: macOrDeviceId.trim()
        return "${brand.name.lowercase()}:$key"
    }
}
