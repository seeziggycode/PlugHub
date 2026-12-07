package com.plughub.app.schedule

import android.app.AlarmManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.os.Build
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import com.plughub.app.data.AppDatabase
import com.plughub.app.data.ScheduleEntity
import dagger.hilt.android.qualifiers.ApplicationContext
import java.time.DayOfWeek
import java.time.ZonedDateTime
import java.util.concurrent.TimeUnit
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Phone-run schedules ("Runs from this phone"): used only when the plug can't store
 * schedules itself. Each one gets an exact alarm; a 15-minute WorkManager job re-arms
 * alarms and catches anything an aggressive battery manager (Samsung One UI) swallowed.
 */
@Singleton
class AppScheduler @Inject constructor(
    @ApplicationContext private val context: Context,
    private val db: AppDatabase,
) {
    private val alarms = context.getSystemService(AlarmManager::class.java)

    fun canScheduleExact(): Boolean =
        Build.VERSION.SDK_INT < Build.VERSION_CODES.S || alarms.canScheduleExactAlarms()

    private fun intent(id: Long): PendingIntent = PendingIntent.getBroadcast(
        context, id.toInt(),
        Intent(context, ScheduleAlarmReceiver::class.java).putExtra(ScheduleAlarmReceiver.EXTRA_ID, id),
        PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
    )

    fun arm(s: ScheduleEntity) {
        if (s.onDevice || !s.enabled) { cancel(s.id); return }
        val at = nextFire(s, ZonedDateTime.now()) ?: return
        val pi = intent(s.id)
        if (canScheduleExact()) {
            alarms.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, at, pi)
        } else {
            alarms.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, at, pi)
        }
    }

    fun cancel(id: Long) = alarms.cancel(intent(id))

    suspend fun rearmAll() {
        db.schedules().phoneRun().forEach { arm(it) }
        ensureSafetyNet()
    }

    fun ensureSafetyNet() {
        WorkManager.getInstance(context).enqueueUniquePeriodicWork(
            "schedule-safety-net",
            ExistingPeriodicWorkPolicy.KEEP,
            PeriodicWorkRequestBuilder<ScheduleSafetyNetWorker>(15, TimeUnit.MINUTES).build(),
        )
    }

    companion object {
        /** Next fire time in epoch millis, or null if it can't fire again. */
        fun nextFire(s: ScheduleEntity, now: ZonedDateTime): Long? {
            s.oneShotAt?.let { return if (it > now.toInstant().toEpochMilli() - 60_000) it else null }
            val days = s.days.split(",").mapNotNull { it.trim().toIntOrNull() }.toSet()
            if (days.isEmpty()) return null
            for (offset in 0..7) {
                val day = now.plusDays(offset.toLong())
                if (day.dayOfWeek.value !in days) continue
                val candidate = day.withHour(s.hour).withMinute(s.minute).withSecond(0).withNano(0)
                if (candidate.isAfter(now)) return candidate.toInstant().toEpochMilli()
            }
            return null
        }

        fun describeDays(days: Set<Int>): String = when {
            days.size == 7 -> "Every day"
            days == setOf(1, 2, 3, 4, 5) -> "Weekdays"
            days == setOf(6, 7) -> "Weekends"
            else -> days.sorted().joinToString(", ") {
                DayOfWeek.of(it).getDisplayName(java.time.format.TextStyle.SHORT, java.util.Locale.getDefault())
            }
        }
    }
}
