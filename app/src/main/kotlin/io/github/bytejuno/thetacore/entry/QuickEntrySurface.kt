package io.github.bytejuno.thetacore.entry

import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import io.github.bytejuno.thetacore.R
import io.github.bytejuno.thetacore.chat.*
import io.github.bytejuno.thetacore.uiStrings

internal data class QuickEntryControls(val expand: () -> Unit, val close: () -> Unit,
    val capture: () -> Unit, val capturing: Boolean, val message: Int? = null,
    val retry: (() -> Unit)? = null, val receiving: Boolean = false)

@Composable
internal fun QuickEntrySurface(
    snapshot: ChatUiSnapshot,
    actions: ChatUiActions,
    controls: QuickEntryControls,
    autoStartVoiceToken: Int = 0,
) {
    val strings = uiStrings()
    Column(Modifier.fillMaxSize().imePadding().padding(horizontal = 12.dp)) {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
            TextButton(onClick = controls.expand, enabled = !controls.capturing && !controls.receiving && !snapshot.draft.importing) { Text(strings.get(R.string.quick_expand)) }
            TextButton(onClick = controls.close, enabled = !controls.capturing) { Text(strings.get(R.string.chat_close)) }
        }
        AssistChip(onClick = controls.capture, enabled = !controls.capturing && !controls.receiving &&
            chatComposerAvailability(snapshot.chat, snapshot.models.saving || snapshot.persona.busy, snapshot.draft).edit &&
            snapshot.draft.images.size < MAX_USER_IMAGES_PER_MESSAGE,
            label = { Text(strings.get(if (controls.capturing) R.string.quick_capturing else R.string.quick_capture)) })
        if (snapshot.approval.mode == io.github.bytejuno.thetacore.agent.ledger.ApprovalMode.FULL_AUTO)
            ChatFullAutoBanner(actions.approvalSettings, actions.balanced)
        // Feedback belongs in the scrollable reading area, leaving the composer usable with IME/large text.
        ChatReadingFlow(if (controls.message != null) snapshot.copy(chat = snapshot.chat.copy(notice = controls.message)) else snapshot, actions,
            entryFeedback = controls.retry?.let { retry -> { FlowRow {
                TextButton(onClick = retry) { Text(strings.get(R.string.quick_share_retry)) }
                TextButton(onClick = controls.close) { Text(strings.get(R.string.quick_share_dismiss)) }
            } } })
        ChatComposerSurface(true, snapshot, actions, autoStartVoiceToken = autoStartVoiceToken)
    }
}
