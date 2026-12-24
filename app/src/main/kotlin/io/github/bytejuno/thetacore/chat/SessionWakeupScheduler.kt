package io.github.bytejuno.thetacore.chat

import android.app.AlarmManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.work.CoroutineWorker
import androidx.work.ExistingWorkPolicy
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import androidx.work.workDataOf
import io.github.bytejuno.thetacore.ThetaApplication
import io.github.bytejuno.thetacore.automation.TaskAlarm
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

internal interface SessionWakeupScheduler {
    suspend fun schedule(watch: SessionWakeupWatch)
    suspend fun cancel(watchId: String)
}

internal class WorkSessionWakeupScheduler(private val context: Context) : SessionWakeupScheduler {
    private val work by lazy { WorkManager.getInstance(context) }

    override suspend fun schedule(watch: SessionWakeupWatch) = withContext(Dispatchers.IO) {
        val triggerAt = watch.triggerAtMs ?: return@withContext
        val delayMs = (triggerAt - System.currentTimeMillis()).coerceAtLeast(0L)
        val request = OneTimeWorkRequestBuilder<SessionWakeupWorker>()
            .setInputData(workDataOf(WATCH_ID_KEY to watch.id))
            .setInitialDelay(delayMs, TimeUnit.MILLISECONDS)
            .addTag(sessionTag(watch.sessionId))
            .build()
        work.enqueueUniqueWork(uniqueWorkName(watch.id), ExistingWorkPolicy.REPLACE, request).result.get()
        if (watch.exactWakeup && triggerAt > System.currentTimeMillis()) {
            SessionWakeupAlarm.schedule(context, watch.id, triggerAt)
        }
        Unit
    }

    override suspend fun cancel(watchId: String) = withContext(Dispatchers.IO) {
        SessionWakeupAlarm.cancel(context, watchId)
        work.cancelUniqueWork(uniqueWorkName(watchId)).result.get()
        Unit
    }

    private fun uniqueWorkName(watchId: String) = "session-wakeup:$watchId"
    private fun sessionTag(sessionId: String) = "session-wakeup-owner:$sessionId"

    companion object {
        const val WATCH_ID_KEY = "watch_id"
    }
}

internal object SessionWakeupAlarm {
    const val ACTION_WAKE = "io.github.bytejuno.thetacore.SESSION_WAKEUP"

    private fun pendingIntent(context: Context, watchId: String, create: Boolean): PendingIntent? {
        val intent = Intent(context, SessionWakeupAlarmReceiver::class.java)
            .setAction(ACTION_WAKE)
            .setData(Uri.Builder().scheme("theta-session-wakeup").authority("watch").appendPath(watchId).build())
            .putExtra(WorkSessionWakeupScheduler.WATCH_ID_KEY, watchId)
        val mode = if (create) PendingIntent.FLAG_UPDATE_CURRENT else PendingIntent.FLAG_NO_CREATE
        return PendingIntent.getBroadcast(context, 0, intent, mode or PendingIntent.FLAG_IMMUTABLE)
    }

    fun schedule(context: Context, watchId: String, atMs: Long): Boolean {
        if (TaskAlarm.allowed(context) != true) return false
        return try {
            val manager = requireNotNull(context.getSystemService(AlarmManager::class.java))
            manager.setExactAndAllowWhileIdle(
                AlarmManager.RTC_WAKEUP,
                atMs,
                requireNotNull(pendingIntent(context, watchId, create = true)),
            )
            true
        } catch (_: RuntimeException) {
            false
        }
    }

    fun cancel(context: Context, watchId: String) {
        runCatching {
            pendingIntent(context, watchId, create = false)?.let { intent ->
                context.getSystemService(AlarmManager::class.java)?.cancel(intent)
                intent.cancel()
            }
        }
    }
}

class SessionWakeupAlarmReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val host = context.applicationContext as? ThetaApplication ?: return
        val isWake = intent.action == SessionWakeupAlarm.ACTION_WAKE
        if (!isWake && intent.action !in listOf(
                AlarmManager.ACTION_SCHEDULE_EXACT_ALARM_PERMISSION_STATE_CHANGED,
                Intent.ACTION_BOOT_COMPLETED,
                Intent.ACTION_MY_PACKAGE_REPLACED,
            )
        ) return
        val watchId = intent.getStringExtra(WorkSessionWakeupScheduler.WATCH_ID_KEY) ?: intent.data?.lastPathSegment
        if (isWake && watchId.isNullOrBlank()) return
        val pending = goAsync()
        CoroutineScope(SupervisorJob() + Dispatchers.IO).launch {
            try {
                host.sessionWakeups.initialize()
                if (isWake) host.sessionWakeups.onTimerFired(requireNotNull(watchId))
                else host.sessionWakeups.refreshSchedules()
            } catch (_: Exception) {
                android.util.Log.e("ThetaWakeup", "Could not process session wakeup alarm")
            } finally {
                pending.finish()
            }
        }
    }
}

class SessionWakeupWorker(context: Context, parameters: WorkerParameters) : CoroutineWorker(context, parameters) {
    override suspend fun doWork(): Result = withContext(Dispatchers.IO) {
        val host = applicationContext as? ThetaApplication ?: return@withContext Result.failure()
        val watchId = inputData.getString(WorkSessionWakeupScheduler.WATCH_ID_KEY)
            ?.takeIf { it.isNotBlank() } ?: return@withContext Result.failure()
        host.sessionWakeups.initialize()
        host.sessionWakeups.onTimerFired(watchId)
        Result.success()
    }
}
