package io.github.bytejuno.thetacore.automation

import android.app.AlarmManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.Settings
import io.github.bytejuno.thetacore.ThetaApplication
import kotlinx.coroutines.*

/** A second wakeup for a user-selected occurrence. WorkManager remains the durable fallback. */
internal object TaskAlarm {
    const val WAKE = "io.github.bytejuno.thetacore.TASK_WAKE"

    fun allowed(context: Context): Boolean? = runCatching {
        context.getSystemService(AlarmManager::class.java)?.canScheduleExactAlarms()
    }.getOrNull()

    fun open(context: Context, launch: (Intent) -> Unit = context::startActivity): Boolean {
        val app = Uri.fromParts("package", context.packageName, null)
        return listOf(Settings.ACTION_REQUEST_SCHEDULE_EXACT_ALARM, Settings.ACTION_APPLICATION_DETAILS_SETTINGS).any {
            runCatching { launch(Intent(it, app).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }.isSuccess
        }
    }

    private fun operation(context: Context, id: String, token: String?): PendingIntent? {
        val intent = Intent(context, TaskAlarmReceiver::class.java).setAction(WAKE)
            .setData(Uri.Builder().scheme("theta-scheduled").authority("task").appendPath(id).build())
        if (token != null) intent.putExtra("token", token)
        val mode = if (token == null) PendingIntent.FLAG_NO_CREATE else PendingIntent.FLAG_UPDATE_CURRENT
        return PendingIntent.getBroadcast(context, 0, intent, mode or PendingIntent.FLAG_IMMUTABLE)
    }

    fun schedule(context: Context, id: String, token: String, at: Long): Boolean {
        if (allowed(context) != true) return false
        return try {
            val manager = requireNotNull(context.getSystemService(AlarmManager::class.java))
            manager.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, at, requireNotNull(operation(context, id, token)))
            true
        } catch (_: RuntimeException) { false }
    }

    fun cancel(context: Context, id: String) {
        runCatching { operation(context, id, null)?.let { intent ->
            context.getSystemService(AlarmManager::class.java)?.cancel(intent)
            intent.cancel()
        } }
    }
}

class TaskAlarmReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val host = context.applicationContext as? ThetaApplication ?: return
        val wake = intent.action == TaskAlarm.WAKE
        if (!wake && intent.action !in listOf(AlarmManager.ACTION_SCHEDULE_EXACT_ALARM_PERMISSION_STATE_CHANGED,
                Intent.ACTION_BOOT_COMPLETED, Intent.ACTION_MY_PACKAGE_REPLACED)) return
        val id = intent.data?.lastPathSegment
        val token = intent.getStringExtra("token")
        if (wake && (id == null || token == null)) return
        val pending = goAsync()
        CoroutineScope(SupervisorJob() + Dispatchers.IO).launch {
            try {
                val tasks = host.automation.tasks
                tasks.initialize()
                if (wake) tasks.wake(requireNotNull(id), requireNotNull(token))
                else if (TaskAlarm.allowed(host) == true) tasks.refreshAlarms()
            } catch (_: Exception) {
                android.util.Log.e("ThetaAutomation", "Could not refresh task wakeup")
            } finally { pending.finish() }
        }
    }
}
