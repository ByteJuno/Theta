package io.github.bytejuno.thetacore.entry

import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import io.github.bytejuno.thetacore.R
import io.github.bytejuno.thetacore.chat.*
import io.github.bytejuno.thetacore.ui.theme.LocalThetaThemeTokens
import io.github.bytejuno.thetacore.ui.theme.WithSafeSquircle
import io.github.bytejuno.thetacore.ui.theme.disabledContentColor
import io.github.bytejuno.thetacore.ui.theme.hyperPressScale
import io.github.bytejuno.thetacore.uiStrings
import top.yukonga.miuix.kmp.squircle.squircleSurface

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
    val tokens = LocalThetaThemeTokens.current
    val colors = MaterialTheme.colorScheme
    val canCapture = !controls.capturing && !controls.receiving &&
        chatComposerAvailability(snapshot.chat, snapshot.models.saving || snapshot.persona.busy, snapshot.draft).edit &&
        snapshot.draft.images.size < MAX_USER_IMAGES_PER_MESSAGE
    val captureLabel = strings.get(if (controls.capturing) R.string.quick_capturing else R.string.quick_capture)
    Column(Modifier.fillMaxSize().imePadding().navigationBarsPadding().padding(horizontal = 12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
            TextButton(onClick = controls.expand, enabled = !controls.capturing && !controls.receiving && !snapshot.draft.importing) { Text(strings.get(R.string.quick_expand)) }
            TextButton(onClick = controls.close, enabled = !controls.capturing) { Text(strings.get(R.string.chat_close)) }
        }
        if (tokens.hyper) {
            val isDark = colors.surface.luminance() < 0.5f
            val bg = if (isDark) colors.surfaceContainerLow else colors.surfaceContainerHigh
            val source = remember { MutableInteractionSource() }
            WithSafeSquircle {
                Box(
                    Modifier
                        .hyperPressScale(canCapture, source)
                        .squircleSurface(color = if (canCapture) bg else bg.copy(alpha = 0.55f), cornerRadius = 14.dp)
                        .clickable(enabled = canCapture, role = Role.Button, interactionSource = source, indication = null, onClick = controls.capture)
                        .heightIn(min = 48.dp)
                        .padding(horizontal = 14.dp, vertical = 8.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    Text(captureLabel, style = MaterialTheme.typography.labelLarge,
                        color = if (canCapture) colors.onSurface else colors.disabledContentColor)
                }
            }
        } else {
            AssistChip(onClick = controls.capture, enabled = canCapture, label = { Text(captureLabel) })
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
