package io.github.bytejuno.thetacore.chat

import android.app.Notification
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import io.github.bytejuno.thetacore.R

/** Identity is in both PendingIntent matching and the receiver payload. An old action never
 * targets a successor, even when the system keeps a notification after its run finishes. */
internal fun chatTaskStopAction(context: Context, executionId: String): Notification.Action {
    val stop = PendingIntent.getBroadcast(context, 83,
        Intent(context, ChatTaskStopReceiver::class.java).setAction(executionId).putExtra(EXECUTION_ID, executionId),
        PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
    return Notification.Action.Builder(null, context.getString(R.string.chat_stop), stop).build()
}
