package io.github.bytejuno.thetacore.notification

import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.Context
import io.github.bytejuno.thetacore.R

/** Delivery and system settings share IDs and initial importance. Users own subsequent changes. */
internal enum class TaskChannel(val id: String, val title: Int, val importance: Int) {
    RUNNING("chat_task", R.string.chat_task_channel, NotificationManager.IMPORTANCE_LOW),
    RESULTS("chat_results", R.string.chat_result_channel, NotificationManager.IMPORTANCE_DEFAULT),
    QUIET("chat_results_quiet", R.string.chat_result_quiet_channel, NotificationManager.IMPORTANCE_LOW),
    ATTENTION("chat_attention", R.string.chat_attention_channel, NotificationManager.IMPORTANCE_DEFAULT),
    SCHEDULES("scheduled_tasks", R.string.automation_title, NotificationManager.IMPORTANCE_DEFAULT);

    fun channel(context: Context) = NotificationChannel(id, context.getString(title), importance)
}
