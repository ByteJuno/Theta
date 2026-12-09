package io.github.bytejuno.thetacore.entry

import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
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
    val canCapture = !controls.capturing && !controls.receiving &&
        chatComposerAvailability(snapshot.chat, snapshot.models.saving || snapshot.persona.busy, snapshot.draft).edit &&
        snapshot.draft.images.size < MAX_USER_IMAGES_PER_MESSAGE
    val captureLabel = strings.get(if (controls.capturing) R.string.quick_capturing else R.string.quick_capture)
    Column(Modifier.fillMaxSize().imePadding().navigationBarsPadding().padding(horizontal = 12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Row(Modifier.fillMaxWidth().height(48.dp), verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(4.dp)) {
            TextButton(onClick = controls.expand, modifier = Modifier.weight(1f),
                enabled = !controls.capturing && !controls.receiving && !snapshot.draft.importing) {
                Text(strings.get(R.string.quick_expand), maxLines = 1, overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis)
            }
            TextButton(onClick = controls.capture, enabled = canCapture, modifier = Modifier.weight(1f)) {
                Text(captureLabel, maxLines = 1, overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis)
            }
            TextButton(onClick = controls.close, enabled = !controls.capturing, modifier = Modifier.weight(1f)) {
                Text(strings.get(R.string.chat_close), maxLines = 1, overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis)
            }
        }
        // Feedback belongs in the scrollable reading area, leaving the composer usable with IME/large text.
        ChatReadingFlow(if (controls.message != null) snapshot.copy(chat = snapshot.chat.copy(notice = controls.message)) else snapshot, actions,
            entryFeedback = controls.retry?.let { retry -> { FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                TextButton(onClick = retry) { Text(strings.get(R.string.quick_share_retry)) }
                TextButton(onClick = controls.close) { Text(strings.get(R.string.quick_share_dismiss)) }
            } } })
        ChatComposerSurface(true, snapshot, actions, autoStartVoiceToken = autoStartVoiceToken)
    }
}
