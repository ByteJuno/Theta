package io.github.bytejuno.thetacore.entry

import android.app.Activity
import android.content.Intent
import androidx.compose.foundation.layout.Column
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.activity.compose.LocalActivity
import io.github.bytejuno.thetacore.MainActivity
import io.github.bytejuno.thetacore.R
import io.github.bytejuno.thetacore.ui.theme.ThetaTextButton
import io.github.bytejuno.thetacore.uiStrings

internal fun fullChatIntent(
    activity: Activity,
    pendingShare: Boolean,
    initialText: String? = null,
    autoSend: Boolean = false,
    autoStartVoice: Boolean = false,
    startNew: Boolean = false,
) = Intent(activity, MainActivity::class.java).setAction(QuickEntryContract.ACTION_FULL_CHAT).apply {
    if (startNew) putExtra(QuickEntryContract.START_NEW, true)
    if (pendingShare) putExtra(QuickEntryContract.PENDING_SHARE, true)
    else addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP)
    // Expanding the assistant stays in Theta, including the return path for a pending share.
    addFlags(Intent.FLAG_ACTIVITY_NO_USER_ACTION)
    if (!initialText.isNullOrEmpty()) putExtra(QuickEntryContract.EXTRA_INITIAL_TEXT, initialText)
    if (autoSend) putExtra(QuickEntryContract.EXTRA_AUTO_SEND, true)
    if (autoStartVoice) putExtra(QuickEntryContract.EXTRA_AUTO_START_VOICE, true)
}

/** Keep the failed share Activity (including URI grants and saved request identity) below this
 * new full-chat surface. Returning is explicit and never retries or consumes a share by itself. */
@Composable
internal fun PendingQuickShareNotice() {
    val activity = LocalActivity.current ?: return
    if (!activity.intent.getBooleanExtra(QuickEntryContract.PENDING_SHARE, false)) return
    val strings = uiStrings()
    Column {
        Text(strings.get(R.string.quick_share_pending_navigation))
        ThetaTextButton(onClick = { activity.finish() }) { Text(strings.get(R.string.quick_share_return)) }
    }
}
