package com.plughub.app.control

import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.LifecycleOwner
import com.plughub.app.data.DeviceRepository
import com.plughub.app.data.SavedDevice
import com.plughub.app.data.SettingsRepository
import com.plughub.app.diagnostics.DiagnosticsLog
import com.plughub.app.discovery.AndroidDiscovery
import com.plughub.core.control.CommandRunner
import com.plughub.core.driver.CountdownSupport
import com.plughub.core.driver.DeviceScheduleSupport
import com.plughub.core.driver.DriverRegistry
import com.plughub.core.driver.LedSupport
import com.plughub.core.driver.PlugDriver
import com.plughub.core.driver.PlugException
import com.plughub.core.driver.PushSupport
import com.plughub.core.driver.RenameSupport
import com.plughub.core.driver.asPlugException
import com.plughub.core.model.Brand
import com.plughub.core.model.Capability
import com.plughub.core.model.Credentials
import com.plughub.core.model.DeviceConfig
import com.plughub.core.model.PlugState
import com.plughub.core.util.LogDir
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.util.concurrent.ConcurrentHashMap
import javax.inject.Inject
import javax.inject.Singleton

enum class Availability { UNKNOWN, ONLINE, OFFLINE, NEEDS_ATTENTION }

data class DeviceStatus(
    val availability: Availability = Availability.UNKNOWN,
    val state: PlugState? = null,
    /** Plain-English problem + next step, when [availability] isn't ONLINE. */
    val problem: String? = null,
    /** Outlets with a command in flight. */
    val pending: Set<Int> = emptySet(),
    val lastSeen: Long? = null,
)

data class PowerSample(val t: Long, val watts: Double)

sealed interface ControllerEvent {
    data class CommandFailed(val deviceId: String, val message: String, val retry: (() -> Unit)?) : ControllerEvent
    data class Info(val message: String) : ControllerEvent
}

/**
 * Single source of truth for live device state. Commands are optimistic: the UI flips at
 * once and rolls back (with a snackbar) if the plug doesn't confirm. While the app is in
 * the foreground it polls (with backoff for offline devices) or holds push connections.
 */
@Singleton
class DeviceController @Inject constructor(
    private val repo: DeviceRepository,
    private val registry: DriverRegistry,
    private val runner: CommandRunner,
    private val log: DiagnosticsLog,
    private val discovery: AndroidDiscovery,
    private val settings: SettingsRepository,
) : DefaultLifecycleObserver {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    private val _statuses = MutableStateFlow<Map<String, DeviceStatus>>(emptyMap())
    val statuses: StateFlow<Map<String, DeviceStatus>> = _statuses.asStateFlow()

    private val _power = MutableStateFlow<Map<String, List<PowerSample>>>(emptyMap())
    val powerHistory: StateFlow<Map<String, List<PowerSample>>> = _power.asStateFlow()

    private val _events = MutableSharedFlow<ControllerEvent>(extraBufferCapacity = 16)
    val events: SharedFlow<ControllerEvent> = _events.asSharedFlow()

    private var devices: List<SavedDevice> = emptyList()
    private var loopJob: Job? = null
    private val pushJobs = ConcurrentHashMap<String, Job>()
    private val pollJobs = ConcurrentHashMap<String, Job>()
    private val lastPoll = ConcurrentHashMap<String, Long>()
    private val lastRelocate = ConcurrentHashMap<String, Long>()
    /** Devices whose UI is open: polled faster for live wattage. */
    private val focused = ConcurrentHashMap.newKeySet<String>()

    init {
        scope.launch { repo.observeDevices().collect { devices = it; pruneRemoved(it) } }
    }

    fun driverFor(d: DeviceConfig): PlugDriver? = registry.forBrand(d.brand)
    fun status(id: String): DeviceStatus = _statuses.value[id] ?: DeviceStatus()

    private fun setStatus(id: String, f: (DeviceStatus) -> DeviceStatus) =
        _statuses.update { it + (id to f(it[id] ?: DeviceStatus())) }

    private fun pruneRemoved(current: List<SavedDevice>) {
        val ids = current.map { it.id }.toSet()
        _statuses.update { m -> m.filterKeys { it in ids } }
        pushJobs.keys.filter { it !in ids }.forEach { pushJobs.remove(it)?.cancel() }
    }

    // ---------------- lifecycle: foreground polling ----------------

    override fun onStart(owner: LifecycleOwner) = startForeground()
    override fun onStop(owner: LifecycleOwner) = stopForeground()

    fun startForeground() {
        if (loopJob?.isActive == true) return
        discovery.bindToWifiIfNeeded()
        loopJob = scope.launch {
            while (isActive) {
                val base = settings.current().pollSeconds * 1000L
                for (d in devices) {
                    val cfg = d.config
                    if (cfg.brand == Brand.MATTER || cfg.brand == Brand.UNKNOWN) continue
                    val driver = driverFor(cfg) ?: continue
                    if (driver is PushSupport && cfg.has(Capability.PUSH_UPDATES) && status(cfg.id).availability != Availability.NEEDS_ATTENTION) {
                        ensurePush(d, driver)
                        continue
                    }
                    val interval = if (cfg.id in focused) minOf(base, 3_000L) else base
                    if (pollJobs[cfg.id]?.isActive != true && runner.pollDue(cfg.id, interval, lastPoll[cfg.id] ?: 0L)) {
                        lastPoll[cfg.id] = System.currentTimeMillis()
                        pollJobs[cfg.id] = scope.launch { refresh(cfg.id) }
                    }
                }
                delay(1_000)
            }
        }
    }

    fun stopForeground() {
        loopJob?.cancel(); loopJob = null
        pushJobs.values.forEach { it.cancel() }; pushJobs.clear()
        scope.launch { devices.forEach { d -> runCatching { driverFor(d.config)?.disconnect(d.config) } } }
    }

    fun focus(id: String, on: Boolean) { if (on) focused.add(id) else focused.remove(id) }

    private fun ensurePush(d: SavedDevice, driver: PushSupport) {
        if (pushJobs[d.id]?.isActive == true) return
        pushJobs[d.id] = scope.launch {
            driver.observe(d.config)
                .catch { e ->
                    onFailure(d.id, e.asPlugException())
                    delay(15_000) // fall back to a pause, then the loop re-subscribes
                }
                .collect { st -> onState(d.id, st) }
        }
    }

    // ---------------- state updates ----------------

    private fun onState(id: String, st: PlugState) {
        val now = System.currentTimeMillis()
        setStatus(id) { it.copy(availability = Availability.ONLINE, state = st, problem = null, lastSeen = now) }
        st.powerW?.let { w ->
            _power.update { m -> m + (id to ((m[id] ?: emptyList()) + PowerSample(now, w)).takeLast(180)) }
        }
    }

    private fun onFailure(id: String, e: PlugException) {
        val attention = e is PlugException.NeedsKey || e is PlugException.BadKey || e is PlugException.NeedsLogin ||
            e is PlugException.AuthFailed || e is PlugException.Unsupported
        setStatus(id) {
            it.copy(availability = if (attention) Availability.NEEDS_ATTENTION else Availability.OFFLINE, problem = e.userMessage)
        }
        if (e is PlugException.Offline) maybeRelocate(id)
    }

    /** After a DHCP change the plug has a new IP: look it up by its stable ID. */
    private fun maybeRelocate(id: String) {
        val d = devices.firstOrNull { it.id == id } ?: return
        if (d.config.brand == Brand.DEMO || d.config.brand == Brand.GENERIC_HTTP || d.id.contains(":ip-")) return
        val now = System.currentTimeMillis()
        if (now - (lastRelocate[id] ?: 0L) < 120_000) return
        lastRelocate[id] = now
        scope.launch {
            val found = runCatching { discovery.locate(d.id, d.config.brand) }.getOrNull() ?: return@launch
            if (found.host != d.config.host) {
                log.log(id, LogDir.INFO, "Device moved from ${d.config.host} to ${found.host}; updating")
                repo.updateHost(id, found.host, found.port ?: d.config.port)
                driverFor(d.config)?.disconnect(d.config)
                lastPoll.remove(id)
            }
        }
    }

    private suspend fun config(id: String): DeviceConfig? = devices.firstOrNull { it.id == id }?.config ?: repo.get(id)?.config

    suspend fun refresh(id: String): PlugState? {
        val cfg = config(id) ?: return null
        val driver = driverFor(cfg) ?: return null
        if (cfg.brand == Brand.GENERIC_HTTP && cfg.extra(com.plughub.core.protocol.generic.GenericHttpDriver.K_STATUS).isNullOrBlank()) {
            // No status address: we only know what we last told it.
            setStatus(id) { it.copy(availability = Availability.ONLINE, problem = null) }
            return status(id).state
        }
        return try {
            val st = runner.run(id, "Read state", attempts = 1) { driver.getState(cfg) }
            onState(id, st)
            st
        } catch (e: PlugException) {
            onFailure(id, e)
            null
        }
    }

    // ---------------- commands ----------------

    /** Optimistic switch. Returns true on success. */
    suspend fun setPower(id: String, on: Boolean, channel: Int = 0, optimistic: Boolean = true, quiet: Boolean = false): Boolean {
        val cfg = config(id) ?: return false
        val driver = driverFor(cfg) ?: return false
        val before = status(id).state
        if (optimistic) setStatus(id) { s ->
            val base = s.state ?: PlugState((0 until cfg.channels).map { com.plughub.core.model.ChannelState(it, false) })
            s.copy(state = base.withChannel(channel, on), pending = s.pending + channel)
        }
        return try {
            val reported = runner.run(id, "Turn ${if (on) "on" else "off"}") { driver.setPower(cfg, on, channel) }
            val st = reported ?: (status(id).state ?: PlugState.single(on)).withChannel(channel, on)
            onState(id, st)
            setStatus(id) { it.copy(pending = it.pending - channel) }
            true
        } catch (e: PlugException) {
            setStatus(id) { it.copy(state = before, pending = it.pending - channel) }
            onFailure(id, e)
            if (!quiet) {
                val name = devices.firstOrNull { it.id == id }?.name ?: cfg.name
                _events.tryEmit(
                    ControllerEvent.CommandFailed(id, "Couldn't turn $name ${if (on) "on" else "off"}. ${e.userMessage}") {
                        scope.launch { setPower(id, on, channel) }
                    },
                )
            }
            false
        }
    }

    /** Flips one outlet, or (channel = null) the whole device. */
    fun toggle(id: String, channel: Int? = null) = scope.launch {
        val st = status(id).state
        if (channel != null) {
            setPower(id, !(st?.isOn(channel) ?: false), channel)
        } else {
            val cfg = config(id) ?: return@launch
            val target = !(st?.anyOn ?: false)
            if (cfg.channels <= 1) setPower(id, target, 0)
            else (0 until cfg.channels).forEach { setPower(id, target, it) }
        }
    }

    /** Turns everything in [ids] off, in parallel across devices. */
    suspend fun allOff(ids: Collection<String>): Int = kotlinx.coroutines.coroutineScope {
        ids.map { id ->
            async {
                val cfg = config(id) ?: return@async 0
                if (cfg.brand == Brand.MATTER) return@async 0
                (0 until cfg.channels.coerceAtLeast(1)).count { ch -> setPower(id, false, ch, quiet = true) }
            }
        }.awaitAll().sum()
    }

    /** Runs a list of actions in parallel across devices; returns names that failed. */
    suspend fun runActions(actions: List<SceneAction>): List<String> = kotlinx.coroutines.coroutineScope {
        actions.groupBy { it.deviceId }.map { (id, acts) ->
            async {
                val ok = acts.all { a ->
                    val cfg = config(id) ?: return@all false
                    val channels = if (a.channel < 0) (0 until cfg.channels.coerceAtLeast(1)).toList() else listOf(a.channel)
                    channels.all { setPower(id, a.on, it, quiet = true) }
                }
                if (ok) null else (devices.firstOrNull { it.id == id }?.name ?: id)
            }
        }.awaitAll().filterNotNull()
    }

    // ---------------- optional capabilities ----------------

    private suspend fun <T> withCap(id: String, label: String, block: suspend (DeviceConfig, PlugDriver) -> T): Result<T> {
        val cfg = config(id) ?: return Result.failure(PlugException.Unsupported("Unknown device"))
        val driver = driverFor(cfg) ?: return Result.failure(PlugException.Unsupported("No driver"))
        return try {
            Result.success(runner.run(id, label) { block(cfg, driver) })
        } catch (e: PlugException) {
            Result.failure(e)
        }
    }

    suspend fun setCountdown(id: String, channel: Int, seconds: Int, turnOn: Boolean) = withCap(id, "Countdown") { c, d ->
        (d as? CountdownSupport ?: throw PlugException.Unsupported("countdown")).setCountdown(c, channel, seconds, turnOn)
    }.also { if (it.isSuccess) refresh(id) }

    suspend fun cancelCountdown(id: String, channel: Int) = withCap(id, "Cancel countdown") { c, d ->
        (d as? CountdownSupport ?: throw PlugException.Unsupported("countdown")).cancelCountdown(c, channel)
    }

    suspend fun setLed(id: String, on: Boolean) = withCap(id, "LED") { c, d ->
        (d as? LedSupport ?: throw PlugException.Unsupported("led")).setLed(c, on)
    }.also { if (it.isSuccess) setStatus(id) { s -> s.copy(state = s.state?.copy(ledOn = on)) } }

    suspend fun renameOnDevice(id: String, name: String) = withCap(id, "Rename") { c, d ->
        (d as? RenameSupport ?: throw PlugException.Unsupported("rename")).renameOnDevice(c, name)
    }

    fun scheduleDriver(cfg: DeviceConfig): DeviceScheduleSupport? =
        if (cfg.has(Capability.DEVICE_SCHEDULES)) driverFor(cfg) as? DeviceScheduleSupport else null

    suspend fun <T> deviceSchedules(id: String, block: suspend (DeviceConfig, DeviceScheduleSupport) -> T): Result<T> =
        withCap(id, "Schedules") { c, d -> block(c, d as? DeviceScheduleSupport ?: throw PlugException.Unsupported("schedules")) }

    // ---------------- adding devices ----------------

    /**
     * Completes and saves a newly found device: asks the plug for its real name, outlet
     * count and features. Saved even if the plug needs a key/login first.
     */
    suspend fun addDevice(
        config: DeviceConfig,
        room: String,
        icon: com.plughub.app.data.DeviceIcon?,
        replacingId: String? = null,
    ): Result<SavedDevice> {
        val driver = driverFor(config)
        var cfg = config
        var problem: PlugException? = null
        if (driver != null && config.brand != Brand.MATTER) {
            try {
                cfg = runner.run(config.id, "Set up", attempts = 2, timeoutMs = 15_000) { driver.refine(config) }
            } catch (e: PlugException) {
                problem = e
            }
        }
        val existing = repo.get(cfg.id)
        val saved = SavedDevice(
            config = cfg,
            room = room.ifBlank { existing?.room ?: "Home" },
            icon = icon ?: existing?.icon ?: com.plughub.app.data.DeviceIcon.guess(cfg.name, cfg.channels),
            favorite = existing?.favorite ?: false,
            sortOrder = existing?.sortOrder ?: (devices.maxOfOrNull { it.sortOrder } ?: 0) + 1,
            channelNames = existing?.channelNames ?: emptyList(),
        )
        repo.replaceId(replacingId ?: cfg.id, saved)
        if (problem != null) onFailure(cfg.id, problem) else refresh(cfg.id)
        return if (problem != null && problem !is PlugException.NeedsKey && problem !is PlugException.NeedsLogin) Result.failure(problem)
        else Result.success(saved)
    }

    /** Saves new credentials and re-runs setup. */
    suspend fun updateCredentials(id: String, credentials: Credentials): Result<SavedDevice> {
        val d = repo.get(id) ?: return Result.failure(PlugException.Unsupported("Unknown device"))
        driverFor(d.config)?.disconnect(d.config)
        val updated = d.config.copy(credentials = credentials)
        repo.save(d.copy(config = updated))
        return addDevice(updated, d.room, d.icon)
    }

    suspend fun remove(id: String) {
        config(id)?.let { cfg -> runCatching { driverFor(cfg)?.disconnect(cfg) } }
        pushJobs.remove(id)?.cancel()
        repo.remove(id)
    }
}
