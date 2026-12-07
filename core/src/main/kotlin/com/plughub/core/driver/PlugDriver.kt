package com.plughub.core.driver

import com.plughub.core.model.Brand
import com.plughub.core.model.DeviceConfig
import com.plughub.core.model.DeviceSchedule
import com.plughub.core.model.DiscoveredDevice
import com.plughub.core.model.PlugState
import com.plughub.core.model.ScheduleSpec
import kotlinx.coroutines.flow.Flow

/**
 * One protocol family. Drivers are stateless from the caller's point of view: the app
 * passes a [DeviceConfig] on every call. Callers must serialise calls per device
 * (see [com.plughub.core.control.CommandRunner]); drivers may assume that.
 */
interface PlugDriver {
    /** Brands this driver handles. The first one is its primary brand. */
    val brands: Set<Brand>

    /**
     * Passive/active discovery for this protocol family. The flow completes when the
     * driver's discovery window is over (a few seconds); it must not run forever.
     */
    fun discover(env: DiscoveryEnv): Flow<DiscoveredDevice>

    /** Checks whether [host] speaks this protocol. Returns null if it doesn't. */
    suspend fun probe(host: String, env: DiscoveryEnv): DiscoveredDevice?

    suspend fun getState(device: DeviceConfig): PlugState

    /** Switches one outlet. [channel] is 0-based. Returns the new state if the device reported it. */
    suspend fun setPower(device: DeviceConfig, on: Boolean, channel: Int = 0): PlugState?

    /**
     * Completes a configuration once the device can be reached with its credentials:
     * real name, outlet count, metering, DP layout... Returns [device] unchanged if there
     * is nothing to learn.
     */
    suspend fun refine(device: DeviceConfig): DeviceConfig = device

    /** Releases any persistent connection to the device. */
    suspend fun disconnect(device: DeviceConfig) {}
}

/** The plug can run a countdown by itself ("Off in 30 min"). */
interface CountdownSupport {
    suspend fun setCountdown(device: DeviceConfig, channel: Int, seconds: Int, turnOn: Boolean)
    suspend fun cancelCountdown(device: DeviceConfig, channel: Int)
}

/** The plug stores weekly schedules itself. */
interface DeviceScheduleSupport {
    /** Max schedules the device can hold, or null if unknown. */
    val maxSchedules: Int? get() = null
    suspend fun listSchedules(device: DeviceConfig): List<DeviceSchedule>
    /** Returns the device's identifier for the new rule. */
    suspend fun addSchedule(device: DeviceConfig, spec: ScheduleSpec): String
    suspend fun deleteSchedule(device: DeviceConfig, deviceRuleId: String)
}

interface LedSupport {
    suspend fun setLed(device: DeviceConfig, on: Boolean)
}

interface RenameSupport {
    suspend fun renameOnDevice(device: DeviceConfig, name: String)
}

/** The device pushes state changes over a long-lived connection. */
interface PushSupport {
    /** Emits states while collected. Cancel collection to close the connection. */
    fun observe(device: DeviceConfig): Flow<PlugState>
}
