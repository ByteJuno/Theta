package io.github.bytejuno.thetacore.entry

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import io.github.bytejuno.thetacore.R
import io.github.bytejuno.thetacore.chat.ChatComposerContent
import io.github.bytejuno.thetacore.chat.ChatModelSheet
import io.github.bytejuno.thetacore.chat.ChatReadingFlow
import io.github.bytejuno.thetacore.chat.ChatState
import io.github.bytejuno.thetacore.chat.ChatUiActions
import io.github.bytejuno.thetacore.chat.ChatUiSnapshot
import io.github.bytejuno.thetacore.chat.MAX_USER_IMAGES_PER_MESSAGE
import io.github.bytejuno.thetacore.chat.chatComposerAvailability
import io.github.bytejuno.thetacore.provider.availableChatModel
import io.github.bytejuno.thetacore.ui.theme.ThetaIconButton
import io.github.bytejuno.thetacore.ui.theme.Corner
import io.github.bytejuno.thetacore.ui.theme.thetaShape
import io.github.bytejuno.thetacore.ui.theme.ThetaCircularProgress
import io.github.bytejuno.thetacore.ui.theme.ThetaDivider
import io.github.bytejuno.thetacore.ui.theme.ThetaMascot
import io.github.bytejuno.thetacore.ui.theme.ThetaTextButton
import io.github.bytejuno.thetacore.uiStrings
import io.github.bytejuno.thetacore.voice.LocalVoiceListeningState
import io.github.bytejuno.thetacore.voice.geminiAccentBrush

internal data class QuickEntryControls(
    val expand: () -> Unit,
    val close: () -> Unit,
    val capture: () -> Unit,
    val capturing: Boolean,
    val message: Int? = null,
    val retry: (() -> Unit)? = null,
    val receiving: Boolean = false,
)

internal fun quickEntryExpanded(state: ChatState): Boolean =
    state.messages.isNotEmpty() ||
        state.active ||
        state.pending ||
        state.recovery != null ||
        state.error != null ||
        state.records.values.any { it.pending != null } ||
        state.toolInputs.isNotEmpty()

@Composable
internal fun QuickEntrySurface(
    snapshot: ChatUiSnapshot,
    actions: ChatUiActions,
    controls: QuickEntryControls,
    autoStartVoiceToken: Int = 0,
) {
    val strings = uiStrings()
    val colors = MaterialTheme.colorScheme
    val dark = colors.surface.luminance() < 0.5f
    var choosing by rememberSaveable(snapshot.chat.sessionId) { mutableStateOf(false) }
    if (choosing) ChatModelSheet(snapshot, actions) { choosing = false }
    val listening = remember { mutableStateOf(false) }
    val model = snapshot.models.catalog.availableChatModel()
    val modelEnabled = !snapshot.models.saving && !snapshot.models.loading && !snapshot.persona.busy
    val canCapture = !controls.capturing && !controls.receiving &&
        chatComposerAvailability(snapshot.chat, snapshot.models.saving || snapshot.persona.busy, snapshot.draft).edit &&
        snapshot.draft.images.size < MAX_USER_IMAGES_PER_MESSAGE
    val expanded = quickEntryExpanded(snapshot.chat) || snapshot.stream.isNotEmpty() || snapshot.liveReasoning.isNotEmpty()
    val active = listening.value || snapshot.chat.active || controls.capturing || controls.receiving
    val tint = colors.primary.copy(alpha = if (active) 0.14f else if (dark) 0.08f else 0.055f)
    val edge = geminiAccentBrush(active, alpha = if (active) 0.95f else 0.32f)
    val hint = strings.get(when {
        listening.value -> R.string.voice_listening
        snapshot.draft.images.isNotEmpty() || snapshot.draft.documents.isNotEmpty() -> R.string.quick_dock_attached
        expanded -> R.string.quick_dock_follow_up
        else -> R.string.quick_dock_hint
    })
    CompositionLocalProvider(LocalVoiceListeningState provides listening) {
        Surface(
            modifier = Modifier.fillMaxWidth().imePadding().navigationBarsPadding()
                .then(if (expanded) Modifier.fillMaxHeight() else Modifier),
            shape = thetaShape(Corner.DOCK),
            color = if (dark) colors.surfaceContainer else colors.surfaceContainerLowest,
            border = BorderStroke(if (active) 1.5.dp else 1.dp, edge),
            shadowElevation = 8.dp,
        ) {
            Column(Modifier.fillMaxWidth().background(Brush.verticalGradient(listOf(tint, Color.Transparent)))
                .padding(start = 6.dp, end = 6.dp, top = 6.dp, bottom = 4.dp)) {
                Row(Modifier.fillMaxWidth().padding(start = 6.dp, end = 2.dp),
                    verticalAlignment = Alignment.CenterVertically) {
                    val modelTitle = strings.get(R.string.quick_model_title)
                    Row(Modifier.weight(1f).clip(CircleShape)
                        .clickable(enabled = modelEnabled, role = Role.Button, onClick = { choosing = true })
                        .semantics { contentDescription = modelTitle }
                        .heightIn(min = 48.dp).padding(horizontal = 6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(7.dp)) {
                        ThetaMascot(Modifier.size(28.dp), active = active)
                        Text(model?.label ?: strings.get(R.string.quick_model_choose),
                            modifier = Modifier.weight(1f, fill = false),
                            style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.SemiBold),
                            color = if (modelEnabled) colors.onSurface else colors.onSurfaceVariant,
                            maxLines = 1, overflow = TextOverflow.Ellipsis)
                        Icon(painterResource(R.drawable.ic_chat_chevron_down), null, Modifier.size(16.dp), tint = colors.onSurfaceVariant)
                    }
                    ThetaIconButton(onClick = controls.expand,
                        enabled = !controls.capturing && !controls.receiving && !snapshot.draft.importing,
                        modifier = Modifier.size(48.dp), contentColor = colors.onSurfaceVariant) {
                        Icon(painterResource(R.drawable.ic_quick_expand), strings.get(R.string.quick_expand), Modifier.size(20.dp))
                    }
                    ThetaIconButton(onClick = controls.close, enabled = !controls.capturing,
                        modifier = Modifier.size(48.dp), contentColor = colors.onSurfaceVariant) {
                        Icon(painterResource(R.drawable.ic_chat_remove_image), strings.get(R.string.chat_close), Modifier.size(19.dp))
                    }
                }
                if (expanded) {
                    ChatReadingFlow(
                        if (controls.message != null) snapshot.copy(chat = snapshot.chat.copy(notice = controls.message)) else snapshot,
                        actions,
                        entryFeedback = controls.retry?.let { retry -> { QuickRetry(retry, controls.close) } },
                        compact = true,
                    )
                    ThetaDivider(Modifier.padding(horizontal = 14.dp), color = colors.outlineVariant.copy(alpha = 0.5f))
                } else if (controls.message != null || controls.retry != null) {
                    Column(Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 4.dp)) {
                        controls.message?.let { Text(strings.get(it), style = MaterialTheme.typography.bodySmall, color = colors.onSurfaceVariant) }
                        controls.retry?.let { QuickRetry(it, controls.close) }
                    }
                }
                // Keep one composer mounted as the result area grows; preserve IME, drafts and dictation.
                ChatComposerContent(
                    compact = true, snapshot = snapshot, actions = actions,
                    autoStartVoiceToken = autoStartVoiceToken, openModel = { choosing = true },
                    quickHint = hint,
                    quickScreenAction = { QuickScreenAction(controls, canCapture) },
                )
            }
        }
    }
}

@Composable
private fun QuickScreenAction(controls: QuickEntryControls, enabled: Boolean) {
    val strings = uiStrings()
    val colors = MaterialTheme.colorScheme
    val label = strings.get(if (controls.capturing) R.string.quick_capturing else R.string.quick_capture)
    val foreground = colors.onSecondaryContainer.copy(alpha = if (enabled || controls.capturing) 1f else 0.45f)
    Box(Modifier.clip(CircleShape).clickable(enabled = enabled, role = Role.Button, onClick = controls.capture)
        .semantics { contentDescription = label }.heightIn(min = 48.dp), contentAlignment = Alignment.Center) {
        Row(Modifier.background(colors.secondaryContainer, CircleShape).padding(horizontal = 10.dp, vertical = 7.dp),
            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(5.dp)) {
            if (controls.capturing) ThetaCircularProgress(size = 16.dp, color = foreground)
            else Icon(painterResource(R.drawable.ic_quick_capture), null, Modifier.size(16.dp), tint = foreground)
            Text(strings.get(R.string.quick_dock_screen), style = MaterialTheme.typography.labelMedium, color = foreground, maxLines = 1)
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun QuickRetry(retry: () -> Unit, close: () -> Unit) {
    val strings = uiStrings()
    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        ThetaTextButton(onClick = retry) { Text(strings.get(R.string.quick_share_retry)) }
        ThetaTextButton(onClick = close) { Text(strings.get(R.string.quick_share_dismiss)) }
    }
}
