package io.github.bytejuno.thetacore.chat

import android.app.Notification
import android.app.PendingIntent
import android.app.RemoteInput
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import io.github.bytejuno.thetacore.R
import io.github.bytejuno.thetacore.ThetaApplication

private const val SUPPLEMENT_TEXT = "theta.task.supplement"

internal fun chatTaskSupplementAction(context: Context, token: String): Notification.Action {
    // RemoteInput needs a mutable intent. Bind it to a private receiver and one execution.
    val target = Intent(context, ChatTaskSupplementReceiver::class.java).setAction(token)
    val reply = PendingIntent.getBroadcast(context, 84, target, PendingIntent.FLAG_MUTABLE)
    val input = RemoteInput.Builder(SUPPLEMENT_TEXT)
        .setLabel(context.getString(R.string.floating_progress_supplement_hint)).build()
    return Notification.Action.Builder(null, context.getString(R.string.floating_progress_supplement), reply)
        .addRemoteInput(input)
        .setSemanticAction(Notification.Action.SEMANTIC_ACTION_REPLY)
        .setAllowGeneratedReplies(false)
        .setAuthenticationRequired(true)
        .build()
}

// A pending history step is normal during a running tool, not necessarily a user decision.
internal fun ChatState.acceptsTaskSupplement(token: String?): Boolean =
    token != null && token == executionId && active && !loading &&
        (queued == null || queued.entry != null && !queued.held && !queued.interrupt &&
            1 + followUps.size < io.github.bytejuno.thetacore.agent.ledger.MAX_COMPOSER_FOLLOW_UPS) &&
        !pendingUnattended && toolInputs.isEmpty() && recoveries.isEmpty() &&
        (!pending || records.values.any { it.state == io.github.bytejuno.thetacore.agent.ledger.Status.RUNNING }) &&
        records.values.none { it.pending != null || it.recoveryPending }

internal fun taskSupplement(intent: Intent, current: ChatState): String? {
    if (!current.acceptsTaskSupplement(intent.action)) return null
    return RemoteInput.getResultsFromIntent(intent)?.getCharSequence(SUPPLEMENT_TEXT)?.toString()
        ?.trim()?.takeIf { it.isNotEmpty() && it.length <= 32_000 }
}

class ChatTaskSupplementReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val owner = (context.applicationContext as ThetaApplication).chat
        val current = owner.state.value
        val session = current.sessionId ?: return
        val text = taskSupplement(intent, current) ?: return
        owner.controls.enqueue(session, text, emptyList(), emptyList(), null,
            interrupt = true, expectedExecution = current.executionId)
    }
}
