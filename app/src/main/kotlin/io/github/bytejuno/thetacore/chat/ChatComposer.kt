package io.github.bytejuno.thetacore.chat

import androidx.compose.foundation.BorderStroke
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
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.unit.dp
import io.github.bytejuno.thetacore.R
import io.github.bytejuno.thetacore.uiStrings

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
internal fun ChatComposerSurface(compact: Boolean, snapshot: ChatUiSnapshot, actions: ChatUiActions) {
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
        Box {
            FilledTonalIconButton(
                onClick = { attachments = true },
                enabled = attach,
                shape = CircleShape,
                colors = IconButtonDefaults.filledTonalIconButtonColors(
                    containerColor = colors.surfaceContainerHigh,
                    contentColor = colors.onSurfaceVariant,
                ),
                modifier = Modifier.size(40.dp),
            ) {
                Icon(painterResource(R.drawable.ic_chat_attach), strings.get(R.string.chat_add_attachment), Modifier.size(20.dp))
            }
            DropdownMenu(
                expanded = attachments && attach,
                onDismissRequest = { attachments = false },
                shape = RoundedCornerShape(16.dp),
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
        FilledIconButton(
            onClick = if (stop) actions.stop else actions.send,
            enabled = stop || send,
            shape = CircleShape,
            colors = IconButtonDefaults.filledIconButtonColors(
                containerColor = if (stop) colors.error else colors.primary,
                contentColor = if (stop) colors.onError else colors.onPrimary,
                disabledContainerColor = colors.surfaceContainerHigh,
                disabledContentColor = colors.onSurfaceVariant.copy(alpha = 0.5f),
            ),
            modifier = Modifier.size(40.dp),
        ) {
            Icon(
                painterResource(if (stop) R.drawable.ic_chat_stop else R.drawable.ic_chat_send),
                strings.get(if (stop) R.string.chat_stop else R.string.chat_send),
                Modifier.size(18.dp),
            )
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

    Surface(
        color = tokens.composerContainer,
        shape = tokens.capsule,
        shadowElevation = 2.dp,
        border = BorderStroke(0.8.dp, colors.outlineVariant.copy(alpha = 0.75f)),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(Modifier.padding(horizontal = if (compact) 8.dp else 10.dp, vertical = if (compact) 4.dp else 6.dp)) {
            if (state.queued != null) Column(Modifier.weight(1f, fill = false).heightIn(max = if (compact) 120.dp else 240.dp)
                .verticalScroll(rememberScrollState())) { ChatQueueStatus(snapshot, actions) }
            if (draft.images.isNotEmpty() || draft.documents.isNotEmpty() || draft.importing) {
                // Reserve the input row first; attachment previews scroll within the remaining space.
                Column(Modifier.weight(1f, fill = false).heightIn(max = if (compact) 120.dp else 240.dp)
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
            io.github.bytejuno.thetacore.voice.DictationFeedback(dictation)
            if (compact) {
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                    attachmentControl()
                    TextField(
                        value = draft.text,
                        onValueChange = actions.edit,
                        modifier = Modifier.weight(1f),
                        enabled = edit,
                        textStyle = MaterialTheme.typography.bodyLarge,
                        placeholder = { Text(strings.get(R.string.chat_message), color = colors.onSurfaceVariant) },
                        minLines = 1,
                        maxLines = 2,
                        colors = inputColors,
                    )
                    key(dictation) { io.github.bytejuno.thetacore.voice.MicrophoneButton(dictation, edit && state.sessionId != null) }
                    sendControl()
                }
            } else {
                TextField(
                    value = draft.text,
                    onValueChange = actions.edit,
                    modifier = Modifier.fillMaxWidth(),
                    enabled = edit,
                    textStyle = MaterialTheme.typography.bodyLarge,
                    placeholder = { Text(strings.get(R.string.chat_message), color = colors.onSurfaceVariant) },
                    minLines = 1,
                    maxLines = 6,
                    colors = inputColors,
                )
                Row(
                    Modifier.fillMaxWidth().padding(start = 2.dp, end = 2.dp, bottom = 2.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    attachmentControl()
                    Spacer(Modifier.weight(1f))
                    key(dictation) { io.github.bytejuno.thetacore.voice.MicrophoneButton(dictation, edit && state.sessionId != null) }
                    sendControl()
                }
            }
        }
    }
}
