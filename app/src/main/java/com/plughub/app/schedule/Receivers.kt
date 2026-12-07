package com.plughub.app.schedule

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import androidx.hilt.work.HiltWorker
import androidx.work.CoroutineWorker
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import androidx.work.workDataOf
import com.plughub.app.control.DeviceController
import com.plughub.app.data.AppDatabase
import com.plughub.app.diagnostics.DiagnosticsLog
import com.plughub.core.util.LogDir
import dagger.assisted.Assisted
import dagger.assisted.AssistedInject
import dagger.hilt.android.AndroidEntryPoint
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import java.time.ZonedDateTime
import javax.inject.Inject

/** Shared logic: run one phone-side schedule and re-arm it. */
class ScheduleRunner @Inject constructor(
    @ApplicationContext private val context: Context,
    private val db: AppDatabase,
    private val controller: DeviceController,
    private val scheduler: AppScheduler,
    private val log: DiagnosticsLog,
) {
    /** Returns true if the plug confirmed. */
    suspend fun run(id: Long): Boolean {
        val s = db.schedules().get(id) ?: return true
        if (!s.enabled) return true
        val ok = controller.setPower(s.deviceId, s.turnOn, s.channel, optimistic = false, quiet = true)
        log.log(s.deviceId, LogDir.INFO, "Phone schedule #$id (${if (s.turnOn) "on" else "off"}) ${if (ok) "done" else "failed"}")
        if (s.oneShotAt != null) {
            if (ok) db.schedules().delete(id)
        } else {
            scheduler.arm(s)
        }
        LastRun.mark(context, id)
        return ok
    }
}

/** Tracks the last time each phone schedule ran, so the safety net doesn't double-fire. */
object LastRun {
    private const val PREFS = "schedule_last_run"
    fun mark(context: Context, id: Long) =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putLong(id.toString(), System.currentTimeMillis()).apply()

    fun get(context: Context, id: Long): Long =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getLong(id.toString(), 0L)
}

@AndroidEntryPoint
class ScheduleAlarmReceiver : BroadcastReceiver() {
    @Inject lateinit var runner: ScheduleRunner

    override fun onReceive(context: Context, intent: Intent) {
        val id = intent.getLongExtra(EXTRA_ID, -1)
        if (id < 0) return
        val pending = goAsync()
        CoroutineScope(SupervisorJob() + Dispatchers.IO).launch {
            try {
                val ok = withTimeoutOrNull(8_500) { runner.run(id) } ?: false
                if (!ok) {
                    // Retry from WorkManager, which isn't bound by the receiver's 10 s limit.
                    WorkManager.getInstance(context).enqueue(
                        OneTimeWorkRequestBuilder<ScheduleRetryWorker>().setInputData(workDataOf(EXTRA_ID to id)).build(),
                    )
                }
            } finally {
                pending.finish()
            }
        }
    }

    companion object {
        const val EXTRA_ID = "schedule_id"
    }
}

@AndroidEntryPoint
class BootReceiver : BroadcastReceiver() {
    @Inject lateinit var scheduler: AppScheduler

    override fun onReceive(context: Context, intent: Intent) {
        val pending = goAsync()
        CoroutineScope(SupervisorJob() + Dispatchers.IO).launch {
            try { scheduler.rearmAll() } finally { pending.finish() }
        }
    }
}

@HiltWorker
class ScheduleRetryWorker @AssistedInject constructor(
    @Assisted context: Context,
    @Assisted params: WorkerParameters,
    private val runner: ScheduleRunner,
) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result {
        val id = inputData.getLong(ScheduleAlarmReceiver.EXTRA_ID, -1)
        if (id < 0) return Result.success()
        return if (runner.run(id)) Result.success() else if (runAttemptCount < 3) Result.retry() else Result.failure()
    }
}

/** Every 15 minutes: re-arm alarms and run anything that should have fired but didn't. */
@HiltWorker
class ScheduleSafetyNetWorker @AssistedInject constructor(
    @Assisted context: Context,
    @Assisted params: WorkerParameters,
    private val db: AppDatabase,
    private val scheduler: AppScheduler,
    private val runner: ScheduleRunner,
) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result {
        val now = ZonedDateTime.now()
        for (s in db.schedules().phoneRun()) {
            val dueAt = s.oneShotAt ?: previousFire(s, now)
            if (dueAt != null && dueAt <= now.toInstant().toEpochMilli() &&
                now.toInstant().toEpochMilli() - dueAt < 20 * 60_000 &&
                LastRun.get(applicationContext, s.id) < dueAt
            ) {
                runner.run(s.id)
            }
            scheduler.arm(s)
        }
        return Result.success()
    }

    private fun previousFire(s: com.plughub.app.data.ScheduleEntity, now: ZonedDateTime): Long? {
        val days = s.days.split(",").mapNotNull { it.trim().toIntOrNull() }.toSet()
        val today = now.withHour(s.hour).withMinute(s.minute).withSecond(0).withNano(0)
        return if (today.dayOfWeek.value in days && !today.isAfter(now)) today.toInstant().toEpochMilli() else null
    }
}
