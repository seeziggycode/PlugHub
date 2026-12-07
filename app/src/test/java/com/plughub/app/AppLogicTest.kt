package com.plughub.app

import com.plughub.app.control.SceneAction
import com.plughub.app.control.SceneCodec
import com.plughub.app.data.ScheduleEntity
import com.plughub.app.schedule.AppScheduler
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import java.time.ZoneId
import java.time.ZonedDateTime

class AppLogicTest {
    private val zone = ZoneId.of("America/New_York")
    private fun sched(hour: Int, minute: Int, days: String, oneShot: Long? = null) = ScheduleEntity(
        deviceId = "d", channel = 0, hour = hour, minute = minute, days = days,
        turnOn = true, enabled = true, onDevice = false, deviceRuleId = null, oneShotAt = oneShot,
    )

    // 2026-12-07 is a Monday.
    private val mondayNoon = ZonedDateTime.of(2026, 12, 7, 12, 0, 0, 0, zone)

    @Test fun laterToday() {
        val next = AppScheduler.nextFire(sched(18, 30, "1,2,3,4,5,6,7"), mondayNoon)
        assertEquals(ZonedDateTime.of(2026, 12, 7, 18, 30, 0, 0, zone).toInstant().toEpochMilli(), next)
    }

    @Test fun alreadyPassedTodayGoesToNextMatchingDay() {
        val next = AppScheduler.nextFire(sched(7, 0, "1,3"), mondayNoon)
        assertEquals(ZonedDateTime.of(2026, 12, 9, 7, 0, 0, 0, zone).toInstant().toEpochMilli(), next)
    }

    @Test fun sameDayNextWeek() {
        val next = AppScheduler.nextFire(sched(7, 0, "1"), mondayNoon)
        assertEquals(ZonedDateTime.of(2026, 12, 14, 7, 0, 0, 0, zone).toInstant().toEpochMilli(), next)
    }

    @Test fun noDaysNeverFires() {
        assertNull(AppScheduler.nextFire(sched(7, 0, ""), mondayNoon))
    }

    @Test fun oneShotInPastIsDropped() {
        val past = mondayNoon.minusHours(1).toInstant().toEpochMilli()
        assertNull(AppScheduler.nextFire(sched(0, 0, "", past), mondayNoon))
        val future = mondayNoon.plusMinutes(30).toInstant().toEpochMilli()
        assertEquals(future, AppScheduler.nextFire(sched(0, 0, "", future), mondayNoon))
    }

    @Test fun describesCommonDaySets() {
        assertEquals("Every day", AppScheduler.describeDays((1..7).toSet()))
        assertEquals("Weekdays", AppScheduler.describeDays(setOf(1, 2, 3, 4, 5)))
        assertEquals("Weekends", AppScheduler.describeDays(setOf(6, 7)))
    }

    @Test fun sceneCodecRoundTrip() {
        val actions = listOf(SceneAction("tuya:abc", -1, true), SceneAction("shelly:aa", 1, false))
        assertEquals(actions, SceneCodec.decode(SceneCodec.encode(actions)))
        assertEquals(emptyList<SceneAction>(), SceneCodec.decode("not json"))
    }
}
