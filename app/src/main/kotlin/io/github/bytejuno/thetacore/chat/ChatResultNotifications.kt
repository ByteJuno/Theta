package io.github.bytejuno.thetacore.chat

import android.Manifest
import android.app.KeyguardManager
import android.app.Notification
import io.github.bytejuno.thetacore.notification.TaskChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.pm.PackageManager
import android.net.Uri
import android.os.PowerManager
import io.github.bytejuno.thetacore.R
import io.github.bytejuno.thetacore.agent.protocol.Role
import io.github.bytejuno.thetacore.overlay.floatingTaskIntent
import io.github.bytejuno.thetacore.overlay.primaryDisplayOptions

/** Accessed on the main thread, including notification delivery and activity lifecycle events. */
internal object ChatResultNotifications {
    private val views = mutableMapOf<Any, String>()

    private fun unlocked(context: Context) =
        context.getSystemService(PowerManager::class.java).isInteractive &&
            !context.getSystemService(KeyguardManager::class.java).isKeyguardLocked

    fun viewing(context: Context, view: Any, session: String?) {
        if (session == null) {
            views.remove(view)
            return
        }
        views[view] = session
        if (!unlocked(context)) return
        val manager = context.getSystemService(NotificationManager::class.java)
        val tag = "chat-result:$session"
        manager.activeNotifications.filter { it.tag == tag }.forEach { manager.cancel(tag, it.id) }
    }

    fun post(context: Context, session: String, execution: String, state: ChatState, notice: Int, attention: Boolean) {
        if (context.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) return
        val unlocked = unlocked(context)
        if (unlocked && session in views.values) return
        val manager = context.getSystemService(NotificationManager::class.java)
        manager.createNotificationChannels(listOf(
            TaskChannel.RESULTS.channel(context), TaskChannel.QUIET.channel(context),
        ))
        val channel = if (attention && unlocked) TaskChannel.QUIET.id else TaskChannel.RESULTS.id
        val resultIcon = if (notice == R.string.chat_complete && !attention && state.error == null)
            R.drawable.ic_theta_done else R.drawable.ic_chat_task
        val title = context.getString(when (notice) {
            R.string.chat_complete -> R.string.chat_result_success
            R.string.chat_model_failed -> R.string.chat_result_failure
            R.string.chat_stopped -> R.string.chat_result_stopped
            else -> R.string.chat_result_paused
        })
        val summary = when {
            state.error != null -> context.getString(state.error)
            notice == R.string.chat_complete && !state.showingOlder ->
                state.messages.lastOrNull()?.takeIf { it.role == Role.ASSISTANT }?.let(::messageCopyText)
            notice == R.string.chat_model_failed -> state.result?.let { context.getString(chatOutcome(it)) }
            else -> null
        }.orEmpty().take(600).ifBlank { context.getString(R.string.chat_result_open) }
        val intent = floatingTaskIntent(context, session)
            .setData(Uri.fromParts("theta-chat-result", session, null))
        val open = PendingIntent.getActivity(context, 0, intent,
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT, primaryDisplayOptions())
        val brandColor = io.github.bytejuno.thetacore.overlay.resolveOverlayThemePalette(context).primary
        val public = Notification.Builder(context, channel).setSmallIcon(resultIcon)
            .setColor(brandColor)
            .setContentTitle(title).build()
        val notification = Notification.Builder(context, channel).setSmallIcon(resultIcon)
            .setColor(brandColor)
            .setContentTitle(title).setContentText(summary).setStyle(Notification.BigTextStyle().bigText(summary))
            .setContentIntent(open).setVisibility(Notification.VISIBILITY_PRIVATE).setPublicVersion(public)
            .setAutoCancel(true).build()
        manager.notify("chat-result:$session", execution.hashCode(), notification)
    }
}
