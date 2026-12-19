package io.github.bytejuno.thetacore.automation

import android.app.Application
import androidx.work.*
import androidx.work.testing.WorkManagerTestInitHelper
import androidx.work.testing.SynchronousExecutor
import io.github.bytejuno.thetacore.provider.ModelRef
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [33])
class WorkTaskSchedulerTest {
    @Test fun actualWorkManagerKeepsUniqueOccurrenceAndCancelsAllTaskWork() = runBlocking {
        val context = RuntimeEnvironment.getApplication()
        WorkManagerTestInitHelper.initializeTestWorkManager(context, Configuration.Builder().setExecutor(SynchronousExecutor()).build())
        val work = WorkManager.getInstance(context)
        try {
        val scheduler = WorkTaskScheduler(context)
        val task = ScheduledTask(name = "Schedule", prompt = "Read", model = ModelRef("p", "m"),
            schedule = TaskSchedule(ScheduleKind.DAILY, "UTC", "09:00"))
        val future = System.currentTimeMillis() + 86_400_000
        scheduler.enqueue(task, "one", future)
        scheduler.enqueue(task, "one", future)
        scheduler.enqueue(task, "two", future)
        val infos = work.getWorkInfosByTag("automation:${task.id}").get()
        assertEquals(2, infos.size)
        assertTrue(infos.all { it.state == WorkInfo.State.ENQUEUED })
        scheduler.enqueue(task, "trial-target", future, trial = true)
        scheduler.cancelTrial(task.id, "trial-target")
        assertEquals(WorkInfo.State.CANCELLED,
            work.getWorkInfosForUniqueWork("automation:${task.id}:trial-target").get().single().state)
        assertTrue(infos.all { work.getWorkInfoById(it.id).get()?.state == WorkInfo.State.ENQUEUED })
        scheduler.cancel(task.id)
        assertTrue(work.getWorkInfosByTag("automation:${task.id}").get().all { it.state == WorkInfo.State.CANCELLED })
        } finally {
            work.cancelAllWork().result.get()
            WorkManagerTestInitHelper.closeWorkDatabase()
        }
    }
}
