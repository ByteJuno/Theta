package io.github.bytejuno.thetacore.automation

import android.Manifest
import android.app.*
import android.content.*
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.os.Build
import androidx.work.ForegroundInfo
import io.github.bytejuno.thetacore.MainActivity
import io.github.bytejuno.thetacore.R
import io.github.bytejuno.thetacore.entry.QuickEntryContract
import io.github.bytejuno.thetacore.notification.TaskChannel

internal const val AUTOMATION_SESSION = "automation_session"

internal enum class TaskDelivery(val title: Int) {
    ALWAYS(R.string.task_center_delivery_always),
    CHANGED(R.string.task_center_delivery_changed),
    IMPORTANT(R.string.task_notebook_important),
    REVIEW(R.string.task_center_delivery_review),
    SILENT(R.string.task_center_delivery_silent);

    fun shouldNotify(previous: ScheduledOutcome?, result: ScheduledTask, report: TaskReport? = null): Boolean = when (this) {
        ALWAYS -> true
        CHANGED -> previous == null || previous.status != result.status || previous.summary.trim() != result.summary.trim()
        IMPORTANT -> when {
            result.needsReview || previous == null || previous.status != result.status -> true
            result.status == ScheduledStatus.COMPLETE && report != null -> report.changed
            else -> CHANGED.shouldNotify(previous, result)
        }
        REVIEW -> result.needsReview
        SILENT -> false
    }
}

internal fun scheduledStatusLabel(status: ScheduledStatus): Int = when (status) {
    ScheduledStatus.READY -> R.string.automation_ready
    ScheduledStatus.RUNNING -> R.string.automation_running
    ScheduledStatus.COMPLETE -> R.string.automation_complete
    ScheduledStatus.ATTENTION -> R.string.automation_attention
    ScheduledStatus.FAILED -> R.string.automation_failed
    ScheduledStatus.SAFE_MODE -> R.string.automation_safe_mode
    ScheduledStatus.BUSY -> R.string.automation_busy
    ScheduledStatus.QUIET -> R.string.task_timing_quiet_skipped
    ScheduledStatus.MISSED -> R.string.task_timing_late_skipped
    ScheduledStatus.INTERRUPTED -> R.string.automation_interrupted
    ScheduledStatus.STOPPED -> R.string.task_stop_done
    ScheduledStatus.NO_MODEL -> R.string.task_route_missing
}

internal fun automationSessionIntent(context: Context, session: String?) = Intent(context, MainActivity::class.java)
    .setAction(QuickEntryContract.ACTION_FULL_CHAT).putExtra(AUTOMATION_SESSION, session)
    .addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP)

private fun automationNotification(context: Context, task: ScheduledTask, running: Boolean, executionId: String? = null): Notification {
    val manager = context.getSystemService(NotificationManager::class.java)
    manager.createNotificationChannel(TaskChannel.SCHEDULES.channel(context))
    val status = context.getString(scheduledStatusLabel(if (running) ScheduledStatus.RUNNING else task.status))
    val text = listOf(status, task.summary).filter { it.isNotBlank() }.joinToString("\n")
    val intent = automationSessionIntent(context, task.sessionId).setData(android.net.Uri.parse("theta-automation:${task.id}"))
    // A later silent execution must not retarget a previously delivered result to its live session.
    val pending = PendingIntent.getActivity(context, if (running) 1 else 0, intent,
        PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
    return Notification.Builder(context, TaskChannel.SCHEDULES.id).setSmallIcon(R.drawable.ic_chat_task)
        .setContentTitle(task.name).setContentText(status).setStyle(Notification.BigTextStyle().bigText(text))
        .setContentIntent(pending).setVisibility(Notification.VISIBILITY_PRIVATE).setOnlyAlertOnce(running)
        .setOngoing(running).setAutoCancel(!running).setCategory(if (running) Notification.CATEGORY_SERVICE else Notification.CATEGORY_STATUS)
        .apply { executionId?.let { token -> addAction(io.github.bytejuno.thetacore.chat.chatTaskStopAction(context, token)) } }
        .build()
}

internal fun automationForeground(context: Context, task: ScheduledTask, executionId: String): ForegroundInfo {
    val notification = automationNotification(context, task, true, executionId)
    return if (Build.VERSION.SDK_INT >= 34) ForegroundInfo(18201, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
        else ForegroundInfo(18201, notification)
}

internal fun notifyAutomation(context: Context, task: ScheduledTask) {
    if (context.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) return
    context.getSystemService(NotificationManager::class.java).notify("automation:${task.id}", 18202,
        automationNotification(context, task, false))
}
