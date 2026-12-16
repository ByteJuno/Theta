package io.github.bytejuno.thetacore.entry

import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.style.TextOverflow
import io.github.bytejuno.thetacore.provider.availableChatModel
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
    var choosing by rememberSaveable(snapshot.chat.sessionId) { mutableStateOf(false) }
    if (choosing) ChatModelSheet(snapshot, actions) { choosing = false }
    val model = snapshot.models.catalog.availableChatModel()
    val canCapture = !controls.capturing && !controls.receiving &&
        chatComposerAvailability(snapshot.chat, snapshot.models.saving || snapshot.persona.busy, snapshot.draft).edit &&
        snapshot.draft.images.size < MAX_USER_IMAGES_PER_MESSAGE
    val captureLabel = strings.get(if (controls.capturing) R.string.quick_capturing else R.string.quick_capture)
    Column(Modifier.fillMaxSize().imePadding().navigationBarsPadding()
        .padding(start = 12.dp, end = 12.dp, top = 6.dp, bottom = 12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Row(Modifier.fillMaxWidth().height(48.dp), verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(4.dp)) {
            IconButton(onClick = controls.expand,
                enabled = !controls.capturing && !controls.receiving && !snapshot.draft.importing) {
                Icon(painterResource(R.drawable.ic_quick_expand), strings.get(R.string.quick_expand), Modifier.size(22.dp))
            }
            FilledTonalButton(onClick = { choosing = true }, modifier = Modifier.weight(1f),
                contentPadding = PaddingValues(horizontal = 8.dp), enabled = !snapshot.models.saving && !snapshot.models.loading && !snapshot.persona.busy) {
                Text(model?.label ?: strings.get(R.string.quick_model_choose), Modifier.weight(1f, fill = false),
                    maxLines = 1, overflow = TextOverflow.Ellipsis)
                Icon(painterResource(R.drawable.ic_chat_chevron_down), strings.get(R.string.quick_model_title), Modifier.size(16.dp))
            }
            IconButton(onClick = controls.capture, enabled = canCapture) {
                Icon(painterResource(R.drawable.ic_quick_capture), captureLabel, Modifier.size(22.dp))
            }
            IconButton(onClick = controls.close, enabled = !controls.capturing) {
                Icon(painterResource(R.drawable.ic_chat_remove_image), strings.get(R.string.chat_close), Modifier.size(20.dp))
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
