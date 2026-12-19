package io.github.bytejuno.thetacore.automation

import android.app.AlarmManager
import android.app.Application
import android.content.Intent
import android.provider.Settings
import androidx.work.Configuration
import androidx.work.WorkManager
import androidx.work.testing.SynchronousExecutor
import androidx.work.testing.WorkManagerTestInitHelper
import io.github.bytejuno.thetacore.provider.ModelRef
import io.github.bytejuno.thetacore.settings.DeviceSection
import io.github.bytejuno.thetacore.settings.deviceSectionFor
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowAlarmManager

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [33])
class TaskAlarmTest {
    private val app get() = RuntimeEnvironment.getApplication()

    @Test fun unavailableSpecialAccessFallsBackAndSearchFindsBothLocales() {
        assertEquals(DeviceSection.ALARMS, deviceSectionFor("精确闹钟"))
        assertEquals(DeviceSection.ALARMS, deviceSectionFor("exact alarms"))
        val intents = mutableListOf<Intent>()
        assertTrue(TaskAlarm.open(app) { intents += it; if (intents.size == 1) throw SecurityException() })
        assertEquals(listOf(Settings.ACTION_REQUEST_SCHEDULE_EXACT_ALARM, Settings.ACTION_APPLICATION_DETAILS_SETTINGS),
            intents.map { it.action })
        assertTrue(intents.all { it.data?.schemeSpecificPart == app.packageName })
        assertFalse(TaskAlarm.open(app) { throw SecurityException() })
    }

    @Test fun permissionAndPerTaskSelectionControlAlarmsButKeepRegularWorkAndDoNotWakeTrials() = runBlocking {
        val alarms = shadowOf(app.getSystemService(AlarmManager::class.java))
        WorkManagerTestInitHelper.initializeTestWorkManager(app, Configuration.Builder().setExecutor(SynchronousExecutor()).build())
        val work = WorkManager.getInstance(app)
        val scheduler = WorkTaskScheduler(app)
        val daily = ScheduledTask(name = "Daily", prompt = "Read", model = ModelRef("p", "m"),
            schedule = TaskSchedule(ScheduleKind.DAILY, "UTC", "09:00"))
        val exact = daily.copy(schedule = daily.schedule.copy(exactWakeup = true))
        val future = System.currentTimeMillis() + 7_200_000L
        try {
            ShadowAlarmManager.setCanScheduleExactAlarms(false)
            scheduler.enqueue(exact, "first", future)
            assertEquals(1, work.getWorkInfosByTag("automation:${daily.id}").get().size)
            assertFalse(alarms.scheduledAlarms.any { it.triggerAtMs == future })
            ShadowAlarmManager.setCanScheduleExactAlarms(true)
            scheduler.enqueue(daily, "ordinary", future)
            scheduler.enqueue(exact, "trial", future, trial = true)
            assertFalse(alarms.scheduledAlarms.any { it.triggerAtMs == future })
            scheduler.enqueue(exact, "first", future)
            scheduler.enqueue(exact, "first", future)
            val alarm = alarms.scheduledAlarms.single { it.triggerAtMs == future }
            assertEquals(AlarmManager.RTC_WAKEUP, alarm.type)
            assertTrue(alarm.isAllowWhileIdle)
            assertEquals(0L, alarm.windowLengthMs)
            scheduler.enqueue(exact, "next", future + 5000)
            assertFalse(alarms.scheduledAlarms.any { it.triggerAtMs == future })
            assertTrue(alarms.scheduledAlarms.any { it.triggerAtMs == future + 5000 })
            scheduler.cancel(daily.id)
            assertFalse(alarms.scheduledAlarms.any { it.triggerAtMs == future + 5000 })
        } finally {
            work.cancelAllWork().result.get()
            WorkManagerTestInitHelper.closeWorkDatabase()
        }
    }
}
