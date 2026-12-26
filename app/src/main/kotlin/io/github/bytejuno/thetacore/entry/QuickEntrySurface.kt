package io.github.bytejuno.thetacore.entry

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.ripple
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.disabled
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
import io.github.bytejuno.thetacore.provider.LlmBrandBadge
import io.github.bytejuno.thetacore.provider.availableChatModel
import io.github.bytejuno.thetacore.provider.resolveModelBrand
import io.github.bytejuno.thetacore.ui.theme.Corner
import io.github.bytejuno.thetacore.ui.theme.LocalThetaThemeTokens
import io.github.bytejuno.thetacore.ui.theme.ThetaIconButton
import io.github.bytejuno.thetacore.ui.theme.ThetaMascot
import io.github.bytejuno.thetacore.ui.theme.ThetaTextButton
import io.github.bytejuno.thetacore.ui.theme.hyperPressScale
import io.github.bytejuno.thetacore.ui.theme.thetaShape
import io.github.bytejuno.thetacore.uiStrings
import io.github.bytejuno.thetacore.voice.GeminiAuraGlow
import io.github.bytejuno.thetacore.voice.GeminiLuminousHaloBar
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

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun QuickEntrySurface(
    snapshot: ChatUiSnapshot,
    actions: ChatUiActions,
    controls: QuickEntryControls,
    autoStartVoiceToken: Int = 0,
) {
    val strings = uiStrings()
    val colors = MaterialTheme.colorScheme
    val tokens = LocalThetaThemeTokens.current
    val isDark = colors.surface.luminance() < 0.5f
    var choosing by rememberSaveable(snapshot.chat.sessionId) { mutableStateOf(false) }
    if (choosing) ChatModelSheet(snapshot, actions) { choosing = false }
    val voiceListening = remember { mutableStateOf(false) }
    val activeRef = snapshot.models.catalog.bindings.activeChatModelRef
    val model = snapshot.models.catalog.availableChatModel()
    val modelEnabled = !snapshot.models.saving && !snapshot.models.loading && !snapshot.persona.busy
    val canCapture = !controls.capturing && !controls.receiving &&
        chatComposerAvailability(snapshot.chat, snapshot.models.saving || snapshot.persona.busy, snapshot.draft).edit &&
        snapshot.draft.images.size < MAX_USER_IMAGES_PER_MESSAGE
    val captureLabel = strings.get(if (controls.capturing) R.string.quick_capturing else R.string.quick_capture)
    val showConversation = quickEntryExpanded(snapshot.chat) ||
        snapshot.stream.isNotEmpty() ||
        snapshot.liveReasoning.isNotEmpty()
    val activeGlow = voiceListening.value || snapshot.chat.active || controls.capturing
    val pillBg = if (isDark) {
        colors.surfaceContainerHigh.copy(alpha = 0.94f)
    } else {
        colors.surfaceContainerLowest.copy(alpha = 0.96f)
    }
    val sheetBg = if (isDark) colors.surfaceContainerHigh else colors.surfaceContainerLowest
    val pillBorder = BorderStroke(0.5.dp, colors.outlineVariant.copy(alpha = if (isDark) 0.30f else 0.22f))
    val sheetBorder = BorderStroke(
        if (activeGlow) 1.4.dp else 1.dp,
        geminiAccentBrush(active = activeGlow, alpha = if (activeGlow) 0.86f else 0.48f),
    )

    CompositionLocalProvider(LocalVoiceListeningState provides voiceListening) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .then(if (showConversation) Modifier.fillMaxHeight() else Modifier)
                .imePadding()
                .navigationBarsPadding(),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            // Layer 1 (Gemini style): Floating contextual pills hovering above the bottom sheet.
            Row(
                modifier = Modifier.fillMaxWidth().padding(horizontal = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                val captureSource = remember { MutableInteractionSource() }
                val captureAlpha = if (canCapture) 1f else 0.38f
                Surface(
                    modifier = Modifier
                        .weight(1f, fill = false)
                        .hyperPressScale(canCapture, captureSource),
                    shape = CircleShape,
                    color = pillBg,
                    border = pillBorder,
                    shadowElevation = 4.dp,
                ) {
                    Row(
                        modifier = Modifier
                            .clickable(
                                enabled = canCapture,
                                role = Role.Button,
                                interactionSource = captureSource,
                                indication = if (tokens.hyper) null else ripple(),
                                onClick = controls.capture,
                            )
                            .semantics {
                                contentDescription = captureLabel
                                if (!canCapture) disabled()
                            }
                            .heightIn(min = 34.dp)
                            .padding(horizontal = 12.dp, vertical = 6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        Icon(
                            painterResource(R.drawable.ic_quick_capture),
                            null,
                            Modifier.size(16.dp),
                            tint = colors.primary.copy(alpha = captureAlpha),
                        )
                        Text(
                            text = captureLabel,
                            style = MaterialTheme.typography.labelMedium,
                            color = colors.onSurface.copy(alpha = captureAlpha),
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
                val modelSource = remember { MutableInteractionSource() }
                Surface(
                    modifier = Modifier
                        .weight(1f, fill = false)
                        .hyperPressScale(modelEnabled, modelSource),
                    shape = CircleShape,
                    color = pillBg,
                    border = pillBorder,
                    shadowElevation = 4.dp,
                ) {
                    Row(
                        modifier = Modifier
                            .clickable(
                                enabled = modelEnabled,
                                role = Role.Button,
                                interactionSource = modelSource,
                                indication = if (tokens.hyper) null else ripple(),
                                onClick = { choosing = true },
                            )
                            .heightIn(min = 34.dp)
                            .padding(horizontal = 12.dp, vertical = 6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.Center,
                    ) {
                        QuickModelChipContent(snapshot, activeRef, model, strings.get(R.string.quick_model_choose), strings.get(R.string.quick_model_title))
                    }
                }
            }

            // Layer 2 (Gemini style): Single unified glowing floating bottom sheet (no nested box-in-box).
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .then(if (showConversation) Modifier.weight(1f) else Modifier),
            ) {
                GeminiAuraGlow(
                    active = activeGlow,
                    modifier = Modifier.align(Alignment.TopCenter),
                )
                Surface(
                    modifier = Modifier
                        .fillMaxWidth()
                        .then(if (showConversation) Modifier.fillMaxHeight() else Modifier)
                        .padding(top = 4.dp),
                    shape = thetaShape(Corner.DOCK),
                    color = sheetBg,
                    border = sheetBorder,
                    tonalElevation = 4.dp,
                    shadowElevation = 12.dp,
                ) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .then(if (showConversation) Modifier.fillMaxHeight() else Modifier),
                    ) {
                        GeminiLuminousHaloBar(active = activeGlow)
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .then(if (showConversation) Modifier.weight(1f) else Modifier)
                                .padding(start = 10.dp, end = 10.dp, top = 6.dp, bottom = 6.dp),
                            verticalArrangement = Arrangement.spacedBy(4.dp),
                        ) {
                            Row(
                                modifier = Modifier.fillMaxWidth().heightIn(min = 36.dp).padding(horizontal = 4.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                            ) {
                                ThetaMascot(Modifier.size(22.dp), active = activeGlow)
                                Text(
                                    text = strings.get(if (voiceListening.value) R.string.voice_listening else R.string.quick_label),
                                    style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold),
                                    color = if (voiceListening.value) colors.primary else colors.onSurface,
                                    modifier = Modifier.weight(1f),
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                                ThetaIconButton(
                                    onClick = controls.expand,
                                    enabled = !controls.capturing && !controls.receiving && !snapshot.draft.importing,
                                    modifier = Modifier.size(34.dp),
                                ) {
                                    Icon(painterResource(R.drawable.ic_quick_expand), strings.get(R.string.quick_expand), Modifier.size(19.dp))
                                }
                                ThetaIconButton(
                                    onClick = controls.close,
                                    enabled = !controls.capturing,
                                    modifier = Modifier.size(34.dp),
                                ) {
                                    Icon(painterResource(R.drawable.ic_chat_remove_image), strings.get(R.string.chat_close), Modifier.size(18.dp))
                                }
                            }
                            if (showConversation) {
                                ChatReadingFlow(
                                    if (controls.message != null) snapshot.copy(chat = snapshot.chat.copy(notice = controls.message)) else snapshot,
                                    actions,
                                    entryFeedback = controls.retry?.let { retry ->
                                        {
                                            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                                ThetaTextButton(onClick = retry) { Text(strings.get(R.string.quick_share_retry)) }
                                                ThetaTextButton(onClick = controls.close) { Text(strings.get(R.string.quick_share_dismiss)) }
                                            }
                                        }
                                    },
                                )
                            } else if (controls.message != null || controls.retry != null) {
                                Surface(
                                    modifier = Modifier.fillMaxWidth().padding(horizontal = 4.dp),
                                    shape = RoundedCornerShape(14.dp),
                                    color = colors.secondaryContainer.copy(alpha = if (isDark) 0.72f else 0.84f),
                                ) {
                                    Column(
                                        modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 8.dp),
                                        verticalArrangement = Arrangement.spacedBy(4.dp),
                                    ) {
                                        controls.message?.let { messageRes ->
                                            Text(
                                                text = strings.get(messageRes),
                                                style = MaterialTheme.typography.bodySmall,
                                                color = colors.onSecondaryContainer,
                                            )
                                        }
                                        controls.retry?.let { retry ->
                                            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                                ThetaTextButton(onClick = retry) { Text(strings.get(R.string.quick_share_retry)) }
                                                ThetaTextButton(onClick = controls.close) { Text(strings.get(R.string.quick_share_dismiss)) }
                                            }
                                        }
                                    }
                                }
                            }
                            // Seamless integrated composer directly inside the Gemini bottom sheet.
                            ChatComposerContent(
                                compact = true,
                                snapshot = snapshot,
                                actions = actions,
                                autoStartVoiceToken = autoStartVoiceToken,
                                layered = false,
                                openModel = { choosing = true },
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun RowScope.QuickModelChipContent(
    snapshot: ChatUiSnapshot,
    activeRef: io.github.bytejuno.thetacore.provider.ModelRef?,
    model: io.github.bytejuno.thetacore.provider.EnabledModel?,
    fallbackLabel: String,
    modelTitleDesc: String,
) {
    val colors = MaterialTheme.colorScheme
    if (model != null) {
        LlmBrandBadge(resolveModelBrand(snapshot.models.catalog, activeRef), size = 14.dp, framed = false)
        Spacer(Modifier.width(5.dp))
    }
    Text(
        text = model?.label ?: fallbackLabel,
        modifier = Modifier.weight(1f, fill = false),
        style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.Medium),
        color = colors.onSurface,
        maxLines = 1,
        overflow = TextOverflow.Ellipsis,
    )
    Spacer(Modifier.width(2.dp))
    Icon(
        painterResource(R.drawable.ic_chat_chevron_down),
        modelTitleDesc,
        Modifier.size(14.dp),
        tint = colors.onSurfaceVariant,
    )
}
