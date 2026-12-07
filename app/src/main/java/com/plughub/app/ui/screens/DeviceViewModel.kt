package com.plughub.app.ui.screens

import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.plughub.app.control.DeviceController
import com.plughub.app.control.PowerSample
import com.plughub.app.data.DeviceIcon
import com.plughub.app.data.DeviceRepository
import com.plughub.app.data.ScheduleEntity
import com.plughub.app.data.ScheduleRepository
import com.plughub.app.data.SettingsRepository
import com.plughub.app.schedule.AppScheduler
import com.plughub.core.driver.PlugException
import com.plughub.core.model.Capability
import com.plughub.core.model.ScheduleSpec
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import javax.inject.Inject

@HiltViewModel
class DeviceViewModel @Inject constructor(
    savedState: SavedStateHandle,
    private val repo: DeviceRepository,
    private val schedules: ScheduleRepository,
    private val settings: SettingsRepository,
    val scheduler: AppScheduler,
    val controller: DeviceController,
) : ViewModel() {
    val id: String = checkNotNull(savedState.get<String>("id"))

    val device = repo.observe(id).stateIn(viewModelScope, SharingStarted.Eagerly, null)
    val status = controller.statuses.map { it[id] ?: com.plughub.app.control.DeviceStatus() }
        .stateIn(viewModelScope, SharingStarted.Eagerly, com.plughub.app.control.DeviceStatus())
    val power: StateFlow<List<PowerSample>> = controller.powerHistory.map { it[id].orEmpty() }
        .stateIn(viewModelScope, SharingStarted.Eagerly, emptyList())
    val scheduleList = schedules.observe(id).stateIn(viewModelScope, SharingStarted.Eagerly, emptyList())
    val rooms = repo.observeDevices().map { l -> l.map { it.room }.distinct() }.stateIn(viewModelScope, SharingStarted.Eagerly, emptyList())
    val tileDevice = settings.settings.map { it.tileDeviceId }.stateIn(viewModelScope, SharingStarted.Eagerly, null)

    private val _messages = MutableSharedFlow<String>(extraBufferCapacity = 4)
    val messages = _messages.asSharedFlow()

    init {
        controller.focus(id, true)
        viewModelScope.launch { controller.refresh(id) }
        viewModelScope.launch { schedules.syncFromDevice(id) }
    }

    override fun onCleared() { controller.focus(id, false) }

    private fun say(m: String) { _messages.tryEmit(m) }
    private fun Throwable.user() = (this as? PlugException)?.userMessage ?: "Something went wrong. Try again."

    fun toggleChannel(ch: Int) = controller.toggle(id, ch)
    fun toggleAll() = controller.toggle(id)
    fun retry() = viewModelScope.launch { controller.refresh(id) }

    fun rename(name: String) = viewModelScope.launch {
        val trimmed = name.trim().ifEmpty { return@launch }
        repo.update(id) { it.copy(config = it.config.copy(name = trimmed)) }
        if (device.value?.config?.has(Capability.RENAME_ON_DEVICE) == true) {
            controller.renameOnDevice(id, trimmed).onFailure { say("Renamed in PlugHub. The plug's own name couldn't be changed: ${it.user()}") }
        }
    }

    fun setIcon(icon: DeviceIcon) = viewModelScope.launch { repo.update(id) { it.copy(icon = icon) } }
    fun setRoom(room: String) = viewModelScope.launch { repo.update(id) { it.copy(room = room.trim().ifEmpty { "Home" }) } }
    fun setFavorite(f: Boolean) = viewModelScope.launch { repo.update(id) { it.copy(favorite = f) } }
    fun setTile(on: Boolean) = viewModelScope.launch { settings.setTileDevice(if (on) id else null) }
    fun setChannelName(ch: Int, name: String) = viewModelScope.launch {
        repo.update(id) { d ->
            val names = (0 until d.config.channels).map { i -> if (i == ch) name.trim() else d.channelNames.getOrElse(i) { "" } }
            d.copy(channelNames = names)
        }
    }

    fun setLed(on: Boolean) = viewModelScope.launch {
        controller.setLed(id, on).onFailure { say("Couldn't change the light. ${it.user()}") }
    }

    /** Uses the plug's own timer when it has one, otherwise a phone-run one-shot. */
    fun startCountdown(minutes: Int, channel: Int, turnOn: Boolean) = viewModelScope.launch {
        val d = device.value ?: return@launch
        if (d.config.has(Capability.DEVICE_COUNTDOWN)) {
            controller.setCountdown(id, channel, minutes * 60, turnOn)
                .onSuccess { say("${if (turnOn) "On" else "Off"} in ${minutes} min. Saved on the plug.") }
                .onFailure { say("Couldn't start the timer. ${it.user()}") }
        } else {
            schedules.addOneShot(id, channel, turnOn, System.currentTimeMillis() + minutes * 60_000L)
            say("${if (turnOn) "On" else "Off"} in ${minutes} min. This timer runs from this phone.")
        }
    }

    fun cancelCountdown(channel: Int) = viewModelScope.launch {
        controller.cancelCountdown(id, channel).onFailure { say("Couldn't cancel the timer. ${it.user()}") }
        controller.refresh(id)
    }

    fun deletePhoneTimer(s: ScheduleEntity) = viewModelScope.launch { schedules.delete(s) }

    fun addSchedule(spec: ScheduleSpec) = viewModelScope.launch {
        schedules.add(id, spec)
            .onSuccess { say(if (it.onDevice) "Schedule saved on the plug. It works even when your phone is off." else "Schedule saved. It runs from this phone.") }
            .onFailure { say("Couldn't save the schedule. ${it.user()}") }
    }

    fun deleteSchedule(s: ScheduleEntity) = viewModelScope.launch {
        schedules.delete(s).onFailure { say("Couldn't delete the schedule from the plug. ${it.user()}") }
    }

    fun setScheduleEnabled(s: ScheduleEntity, on: Boolean) = viewModelScope.launch { schedules.setEnabled(s, on) }

    fun remove(then: () -> Unit) = viewModelScope.launch { controller.remove(id); then() }
}
