package com.plughub.app.data

import com.plughub.app.control.DeviceController
import com.plughub.app.schedule.AppScheduler
import com.plughub.core.model.Capability
import com.plughub.core.model.ScheduleSpec
import kotlinx.coroutines.flow.Flow
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Schedules are stored on the plug whenever its protocol supports it (they keep working
 * with the phone off). Otherwise they run from the phone with exact alarms.
 */
@Singleton
class ScheduleRepository @Inject constructor(
    private val db: AppDatabase,
    private val repo: DeviceRepository,
    private val controller: DeviceController,
    private val scheduler: AppScheduler,
) {
    private val dao get() = db.schedules()

    fun observe(deviceId: String): Flow<List<ScheduleEntity>> = dao.observeFor(deviceId)

    suspend fun storesOnDevice(deviceId: String): Boolean =
        repo.get(deviceId)?.config?.has(Capability.DEVICE_SCHEDULES) == true

    /** Refreshes the local mirror of schedules stored on the plug. */
    suspend fun syncFromDevice(deviceId: String): Result<Unit> {
        if (!storesOnDevice(deviceId)) return Result.success(Unit)
        return controller.deviceSchedules(deviceId) { cfg, drv -> drv.listSchedules(cfg) }.map { list ->
            dao.clearDeviceMirror(deviceId)
            list.forEach { s ->
                dao.upsert(
                    ScheduleEntity(
                        deviceId = deviceId, channel = s.spec.channel, hour = s.spec.hour, minute = s.spec.minute,
                        days = s.spec.days.sorted().joinToString(","), turnOn = s.spec.turnOn, enabled = s.spec.enabled,
                        onDevice = true, deviceRuleId = s.deviceRuleId,
                    ),
                )
            }
        }
    }

    suspend fun add(deviceId: String, spec: ScheduleSpec): Result<ScheduleEntity> {
        if (storesOnDevice(deviceId)) {
            return controller.deviceSchedules(deviceId) { cfg, drv -> drv.addSchedule(cfg, spec) }.map { ruleId ->
                val e = ScheduleEntity(
                    deviceId = deviceId, channel = spec.channel, hour = spec.hour, minute = spec.minute,
                    days = spec.days.sorted().joinToString(","), turnOn = spec.turnOn, enabled = true,
                    onDevice = true, deviceRuleId = ruleId,
                )
                e.copy(id = dao.upsert(e))
            }
        }
        val e = ScheduleEntity(
            deviceId = deviceId, channel = spec.channel, hour = spec.hour, minute = spec.minute,
            days = spec.days.sorted().joinToString(","), turnOn = spec.turnOn, enabled = true,
            onDevice = false, deviceRuleId = null,
        )
        val saved = e.copy(id = dao.upsert(e))
        scheduler.arm(saved)
        scheduler.ensureSafetyNet()
        return Result.success(saved)
    }

    suspend fun delete(s: ScheduleEntity): Result<Unit> {
        if (s.onDevice && s.deviceRuleId != null) {
            val r = controller.deviceSchedules(s.deviceId) { cfg, drv -> drv.deleteSchedule(cfg, s.deviceRuleId) }
            if (r.isFailure) return r.map { }
        } else {
            scheduler.cancel(s.id)
        }
        dao.delete(s.id)
        return Result.success(Unit)
    }

    suspend fun setEnabled(s: ScheduleEntity, enabled: Boolean) {
        if (s.onDevice) return // toggling on-device rules = delete/re-add; kept simple
        val updated = s.copy(enabled = enabled)
        dao.upsert(updated)
        scheduler.arm(updated)
    }

    /** A phone-run countdown, for plugs that can't count down themselves. */
    suspend fun addOneShot(deviceId: String, channel: Int, turnOn: Boolean, atMillis: Long): ScheduleEntity {
        val e = ScheduleEntity(
            deviceId = deviceId, channel = channel, hour = 0, minute = 0, days = "", turnOn = turnOn,
            enabled = true, onDevice = false, deviceRuleId = null, oneShotAt = atMillis,
        )
        val saved = e.copy(id = dao.upsert(e))
        scheduler.arm(saved)
        scheduler.ensureSafetyNet()
        return saved
    }
}
