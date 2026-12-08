package io.github.bytejuno.thetacore.chat

import io.github.bytejuno.thetacore.ui.theme.ThetaPageWindow
import androidx.compose.animation.AnimatedContent
import io.github.bytejuno.thetacore.ui.theme.*
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.DpOffset
import androidx.compose.ui.unit.dp
import io.github.bytejuno.thetacore.R
import io.github.bytejuno.thetacore.uiStrings
import top.yukonga.miuix.kmp.squircle.squircleSurface

private val composerButtonSize = 48.dp

internal data class ChatComposerAvailability(val edit: Boolean, val attach: Boolean, val send: Boolean, val stop: Boolean)

internal fun chatComposerAvailability(state: ChatState, savingModel: Boolean, draft: ChatComposerDraft): ChatComposerAvailability {
    return chatComposerAvailability(state, savingModel, ChatDraftSnapshot(draft.input, draft.images, draft.error, draft.documents, draft.importing))
}
internal fun chatComposerAvailability(state: ChatState, savingModel: Boolean, draft: ChatDraftSnapshot): ChatComposerAvailability {
    val edit = !state.loading && state.queued == null && (!state.pending || state.active) &&
        state.recovery?.identity?.unattended != true && !savingModel && !draft.importing
    return ChatComposerAvailability(edit, edit && (draft.images.size < MAX_USER_IMAGES_PER_MESSAGE || draft.documents.size < io.github.bytejuno.thetacore.agent.ledger.DocumentLimits.PER_MESSAGE),
        edit && !state.active && state.sessionId != null && (draft.text.isNotBlank() || draft.images.isNotEmpty() || draft.documents.isNotEmpty()), state.active || state.pending)
}

@Composable
internal fun ChatComposerContent(
    compact: Boolean,
    snapshot: ChatUiSnapshot,
    actions: ChatUiActions,
    autoStartVoiceToken: Int = 0,
    layered: Boolean = false,
    openModel: (() -> Unit)? = null,
) {
    val strings = uiStrings()
    val tokens = io.github.bytejuno.thetacore.ui.theme.LocalThetaThemeTokens.current
    val colors = MaterialTheme.colorScheme
    val draft = snapshot.draft
    val state = snapshot.chat
    val available = chatComposerAvailability(state, snapshot.models.saving || snapshot.persona.busy, draft)
    val edit = available.edit
    val attach = available.attach
    val stop = available.stop
    val send = available.send
    var attachments by remember { mutableStateOf(false) }

    val attachmentControl: @Composable () -> Unit = {
        val attachSource = remember { MutableInteractionSource() }
        Box {
            IconButton(
                onClick = { attachments = true },
                enabled = attach,
                interactionSource = attachSource,
                colors = IconButtonDefaults.iconButtonColors(
                    contentColor = colors.onSurfaceVariant,
                ),
                modifier = Modifier.size(composerButtonSize).hyperPressScale(attach, attachSource),
            ) {
                Icon(painterResource(R.drawable.ic_chat_attach), strings.get(R.string.chat_add_attachment), Modifier.size(20.dp))
            }
            ThetaDropdownMenu(
                expanded = attachments && attach,
                onDismissRequest = { attachments = false },
                offset = DpOffset(0.dp, (-8).dp),
            ) {
                DropdownMenuItem(
                    text = { Text(strings.get(R.string.chat_image_add_photo)) },
                    leadingIcon = { Icon(painterResource(R.drawable.ic_chat_gallery), null, Modifier.size(20.dp)) },
                    enabled = draft.images.size < MAX_USER_IMAGES_PER_MESSAGE,
                    onClick = { attachments = false; actions.gallery() },
                )
                DropdownMenuItem(
                    text = { Text(strings.get(R.string.chat_image_take_photo)) },
                    leadingIcon = { Icon(painterResource(R.drawable.ic_chat_camera), null, Modifier.size(20.dp)) },
                    enabled = draft.images.size < MAX_USER_IMAGES_PER_MESSAGE,
                    onClick = { attachments = false; actions.camera() },
                )
                DropdownMenuItem(
                    text = { Text(strings.get(R.string.document_choose)) },
                    leadingIcon = { Icon(painterResource(R.drawable.ic_chat_file), null, Modifier.size(20.dp)) },
                    enabled = draft.documents.size < io.github.bytejuno.thetacore.agent.ledger.DocumentLimits.PER_MESSAGE,
                    onClick = { attachments = false; actions.files() },
                )
            }
        }
    }

    val sendControl: @Composable () -> Unit = {
        AnimatedContent(stop, transitionSpec = { thetaControlMorph(tokens.uiStyle) }) { stopping ->
            ThetaMotionTarget(stopping == stop) {
                if (stopping) {
                    val stopSource = remember { MutableInteractionSource() }
                    Button(
                        onClick = actions.stop,
                        enabled = stop,
                        interactionSource = stopSource,
                        shape = CircleShape,
                        colors = ButtonDefaults.buttonColors(containerColor = colors.error, contentColor = colors.onError),
                        contentPadding = PaddingValues(horizontal = 16.dp, vertical = 8.dp),
                        modifier = Modifier.heightIn(min = composerButtonSize).hyperPressScale(stop, stopSource)
                            .semantics { contentDescription = strings.get(R.string.chat_stop) },
                    ) {
                        Icon(painterResource(R.drawable.ic_chat_stop), null, Modifier.size(18.dp))
                        Spacer(Modifier.width(6.dp))
                        Text(strings.get(R.string.chat_stop), maxLines = 1)
                    }
                } else {
                    val sendSource = remember { MutableInteractionSource() }
                    FilledIconButton(
                        onClick = actions.send,
                        enabled = send,
                        interactionSource = sendSource,
                        shape = CircleShape,
                        colors = IconButtonDefaults.filledIconButtonColors(
                            containerColor = colors.primary,
                            contentColor = colors.onPrimary,
                            disabledContainerColor = colors.surfaceContainerHigh,
                            disabledContentColor = colors.onSurfaceVariant.copy(alpha = 0.5f),
                        ),
                        modifier = Modifier.size(composerButtonSize).hyperPressScale(send, sendSource).semantics { contentDescription = strings.get(R.string.chat_send) },
                    ) {
                        Icon(
                            painterResource(R.drawable.ic_chat_send),
                            null,
                            Modifier.size(20.dp),
                        )
                    }
                }
            }
        }
    }

    val inputColors = TextFieldDefaults.colors(
        focusedContainerColor = Color.Transparent,
        unfocusedContainerColor = Color.Transparent,
        disabledContainerColor = Color.Transparent,
        focusedIndicatorColor = Color.Transparent,
        unfocusedIndicatorColor = Color.Transparent,
        disabledIndicatorColor = Color.Transparent,
    )

    Column(Modifier.padding(horizontal = 8.dp, vertical = 4.dp)) {
            io.github.bytejuno.thetacore.screen.virtualdisplay.VirtualDisplayChatStatus(state.executionId)
            ThetaExpandable(state.queued != null, Modifier.weight(1f, fill = false)) {
                Column(Modifier.heightIn(max = if (compact) 120.dp else 240.dp)
                    .verticalScroll(rememberScrollState())) { ChatQueueStatus(snapshot, actions) }
            }
            ThetaExpandable(draft.images.isNotEmpty() || draft.documents.isNotEmpty() || draft.importing,
                Modifier.weight(1f, fill = false)) {
                // Reserve the input row first; attachment previews scroll within the remaining space.
                Column(Modifier.heightIn(max = if (compact) 120.dp else 240.dp)
                    .verticalScroll(rememberScrollState())) {
                    if (draft.images.isNotEmpty()) LazyRow(Modifier.fillMaxWidth().padding(bottom = 4.dp),
                        horizontalArrangement = Arrangement.spacedBy(tokens.smallGap)) {
                        items(draft.images, key = { it.localId }) { image ->
                            PendingImagePreview(image, edit, compact = true, onRemove = { actions.removeImage(image.localId) })
                        }
                    }
                    DocumentDraftPreview(draft, edit, actions.removeDocument)
                }
            }
            ChatRunningSendActions(snapshot, actions, available.edit)
            val dictation = key(state.sessionId, edit, state.acceptedMessages) {
                io.github.bytejuno.thetacore.voice.rememberDictation(actions.appendSpeech)
            }
            var consumedAutoVoiceToken by androidx.compose.runtime.saveable.rememberSaveable { mutableIntStateOf(0) }
            val composerContext = androidx.compose.ui.platform.LocalContext.current
            LaunchedEffect(autoStartVoiceToken, dictation, edit, state.sessionId) {
                if (autoStartVoiceToken > consumedAutoVoiceToken && edit && state.sessionId != null) {
                    consumedAutoVoiceToken = autoStartVoiceToken
                    if (composerContext.checkSelfPermission(android.Manifest.permission.RECORD_AUDIO) ==
                        android.content.pm.PackageManager.PERMISSION_GRANTED && !dictation.listening
                    ) {
                        dictation.start(true)
                    }
                }
            }
            io.github.bytejuno.thetacore.voice.DictationFeedback(dictation)
            snapshot.pluginNotice?.let { noticeText ->
                Surface(
                    shape = RoundedCornerShape(14.dp),
                    color = colors.secondaryContainer,
                    modifier = Modifier.fillMaxWidth().padding(bottom = 4.dp),
                ) {
                    Row(
                        Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Text(
                            noticeText,
                            style = MaterialTheme.typography.bodySmall,
                            color = colors.onSecondaryContainer,
                            modifier = Modifier.weight(1f),
                        )
                        TextButton(onClick = actions.dismissPluginNotice) {
                            Text(strings.get(R.string.chat_close))
                        }
                    }
                }
            }
            val slashSuggestions = remember(draft.text, snapshot.slashCommands) {
                matchSlashSuggestions(draft.text, snapshot.slashCommands)
            }
            if (edit && slashSuggestions.isNotEmpty()) {
                Surface(
                    shape = RoundedCornerShape(16.dp),
                    color = colors.surfaceContainerHigh,
                    tonalElevation = 2.dp,
                    modifier = Modifier.fillMaxWidth().padding(bottom = 4.dp),
                ) {
                    Column(Modifier.fillMaxWidth().padding(vertical = 4.dp)) {
                        Text(
                            strings.get(R.string.sdk_v2_slash_suggestions_title),
                            style = MaterialTheme.typography.labelSmall,
                            color = colors.onSurfaceVariant,
                            modifier = Modifier.padding(horizontal = 12.dp, vertical = 4.dp),
                        )
                        slashSuggestions.take(6).forEach { cmd ->
                            val labelText = cmd.usageHint?.takeIf { it.isNotBlank() }?.let { hint ->
                                strings.get(R.string.sdk_v2_slash_command_usage, cmd.name, hint)
                            } ?: strings.get(R.string.sdk_v2_slash_command_prefix, cmd.name)
                            Column(
                                Modifier
                                    .fillMaxWidth()
                                    .clickable {
                                        if (cmd.usageHint.isNullOrBlank()) {
                                            actions.runSlashCommand(cmd, "")
                                        } else {
                                            actions.edit(buildSlashDraftText(cmd))
                                        }
                                    }
                                    .padding(horizontal = 12.dp, vertical = 6.dp),
                            ) {
                                Text(labelText, style = MaterialTheme.typography.labelLarge, color = colors.primary)
                                if (cmd.description.isNotBlank()) {
                                    Text(cmd.description, style = MaterialTheme.typography.bodySmall, color = colors.onSurfaceVariant)
                                }
                            }
                        }
                    }
                }
            }
            val actionContext = remember(snapshot, actions) { buildComposerActionContext(snapshot, actions) }
            val visiblePluginActions = remember(snapshot.composerActions, actionContext) {
                visibleComposerActions(snapshot.composerActions, actionContext)
            }
            if (visiblePluginActions.isNotEmpty()) {
                LazyRow(
                    Modifier
                        .fillMaxWidth()
                        .padding(bottom = 4.dp)
                        .semantics { contentDescription = strings.get(R.string.sdk_v2_composer_actions_cd) },
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    items(visiblePluginActions, key = { it.key }) { bound ->
                        val pluginAction = bound.action
                        AssistChip(
                            onClick = { runCatching { pluginAction.onClick(actionContext) } },
                            label = { Text(pluginAction.label) },
                            leadingIcon = { pluginAction.Icon() },
                        )
                    }
                }
            }
            // IME insets can switch layout while editing. Keep the field and controls mounted.
            Box(Modifier.fillMaxWidth()) {
                val gap = if (compact) 4.dp else 6.dp
                val inlineControls = compact && !stop && !layered
                val fieldInset = if (inlineControls)
                    PaddingValues(start = composerButtonSize + gap, end = (composerButtonSize + gap) * 2)
                else PaddingValues(bottom = composerButtonSize + 2.dp)
                TextField(
                    value = draft.text,
                    onValueChange = actions.edit,
                    modifier = Modifier.fillMaxWidth().padding(fieldInset),
                    enabled = edit,
                    textStyle = MaterialTheme.typography.bodyLarge,
                    placeholder = { Text(strings.get(R.string.chat_message), color = colors.onSurfaceVariant) },
                    minLines = 1,
                    maxLines = if (compact) 2 else 6,
                    colors = inputColors,
                )
                Row(
                    Modifier.align(if (inlineControls) Alignment.Center else Alignment.BottomCenter).fillMaxWidth()
                        .padding(if (inlineControls) PaddingValues(0.dp) else PaddingValues(start = 2.dp, end = 2.dp, bottom = 2.dp)),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(gap),
                ) {
                    attachmentControl()
                    if (layered) {
                        val source = remember { MutableInteractionSource() }
                        IconButton(onClick = { actions.edit(strings.get(R.string.chat_shell_command_prefix)) }, enabled = edit,
                            interactionSource = source,
                            modifier = Modifier.size(composerButtonSize).hyperPressScale(edit, source)) {
                            Icon(painterResource(R.drawable.ic_chat_slash), strings.get(R.string.chat_shell_commands), Modifier.size(20.dp))
                        }
                        if (openModel != null && !compact) {
                            val modelSource = remember { MutableInteractionSource() }
                            IconButton(onClick = openModel, enabled = !snapshot.models.saving && !snapshot.persona.busy,
                                interactionSource = modelSource,
                                modifier = Modifier.size(composerButtonSize).hyperPressScale(true, modelSource)) {
                                Icon(painterResource(R.drawable.ic_chat_model), strings.get(R.string.providers_chat_binding), Modifier.size(20.dp))
                            }
                        }
                    }
                    if (!compact && !stop) ChatComposerMode(snapshot.approval.mode, actions.approvalSettings,
                        Modifier.weight(1f, fill = false))
                    Spacer(Modifier.weight(1f))
                    key(dictation) { io.github.bytejuno.thetacore.voice.MicrophoneButton(dictation, edit && state.sessionId != null) }
                    sendControl()
                }
            }
        }
}

