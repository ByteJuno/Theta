package io.github.bytejuno.thetacore.chat

import io.github.bytejuno.thetacore.ui.theme.hyperPressScale
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalClipboard
import androidx.compose.ui.platform.ClipEntry
import androidx.compose.ui.unit.dp
import android.content.ClipData
import io.github.bytejuno.thetacore.R
import io.github.bytejuno.thetacore.agent.protocol.*
import io.github.bytejuno.thetacore.ui.theme.ThetaDropdownMenu
import io.github.bytejuno.thetacore.ui.theme.ThetaTextField
import io.github.bytejuno.thetacore.ui.theme.ThetaTonalButton
import io.github.bytejuno.thetacore.uiStrings
import kotlinx.coroutines.launch

@Composable
internal fun ChatQueueStatus(snapshot: ChatUiSnapshot, actions: ChatUiActions) {
    val item = snapshot.chat.queued ?: return
    val strings = uiStrings()
    Column(Modifier.fillMaxWidth().padding(horizontal = 6.dp, vertical = 4.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
        Text(strings.get(if (item.held) R.string.chat_controls_queue_held else R.string.chat_controls_queued),
            style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary)
        // The original draft remains visible below and on disk until actual send.
        FlowRow(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
            TextButton(onClick = actions.cancelQueue) { Text(strings.get(R.string.chat_controls_cancel_queue)) }
            TextButton(onClick = actions.cancelQueue) { Text(strings.get(R.string.chat_controls_edit_queue)) }
            if (item.held && !snapshot.chat.active) TextButton(onClick = actions.sendQueue) {
                Text(strings.get(R.string.chat_controls_send_held))
            }
        }
        if (item.held) Text(strings.get(R.string.chat_controls_queue_help), style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

@Composable
internal fun ChatRunningSendActions(snapshot: ChatUiSnapshot, actions: ChatUiActions, editable: Boolean) {
    if (!snapshot.chat.active || snapshot.chat.queued != null) return
    val draft = snapshot.draft
    val hasDraft = draft.text.isNotBlank() || draft.images.isNotEmpty() || draft.documents.isNotEmpty()
    if (!hasDraft) return
    val strings = uiStrings()
    FlowRow(Modifier.fillMaxWidth().padding(horizontal = 4.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        ThetaTonalButton(onClick = { actions.queue(false) }, enabled = editable, cornerRadius = 12.dp) {
            Text(strings.get(R.string.chat_controls_queue))
        }
        TextButton(onClick = { actions.queue(true) }, enabled = editable) { Text(strings.get(R.string.chat_controls_interrupt)) }
    }
}

private fun ChatUiSnapshot.canFork(point: ChatForkPoint?): Boolean =
    point != null && !chat.active && !chat.pending && !chat.loading && !chat.forkBlocked &&
        !models.saving && !persona.busy

@Composable
internal fun ChatMessageActions(message: Message, snapshot: ChatUiSnapshot, actions: ChatUiActions,
    onEdit: (() -> Unit)? = null) {
    if (message.role !in setOf(Role.USER, Role.ASSISTANT)) return
    val strings = uiStrings()
    val colors = MaterialTheme.colorScheme
    val clipboard = LocalClipboard.current
    val scope = rememberCoroutineScope()
    val text = remember(message) { messageCopyText(message) }
    val point = chatForkPoint(snapshot.chat, message)
    val enabled = snapshot.canFork(point)
    var copied by remember(message) { mutableStateOf(false) }
    var menu by remember(message) { mutableStateOf(false) }
    LaunchedEffect(copied) {
        if (copied) {
            kotlinx.coroutines.delay(1800)
            copied = false
        }
    }
    val copyLabel = strings.get(if (copied) R.string.chat_controls_copied else R.string.chat_controls_copy)
    val copySource = remember { MutableInteractionSource() }
    val moreSource = remember { MutableInteractionSource() }
    val subtleIconTint = colors.onSurfaceVariant.copy(alpha = 0.72f)
    fun copyText() {
        scope.launch { clipboard.setClipEntry(ClipEntry(ClipData.newPlainText(String(), text))); copied = true }
    }
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(2.dp)) {
        if (message.role == Role.ASSISTANT && text.isNotEmpty()) IconButton(
            onClick = ::copyText,
            interactionSource = copySource,
            modifier = Modifier.size(48.dp).hyperPressScale(true, copySource),
        ) {
            Icon(painterResource(if (copied) R.drawable.ic_chat_copied else R.drawable.ic_chat_copy),
                copyLabel, Modifier.size(18.dp), tint = if (copied) colors.primary else subtleIconTint)
        }
        if (message.role == Role.ASSISTANT) io.github.bytejuno.thetacore.voice.ReadAloudAction(message)
        Box {
            IconButton(onClick = { menu = true }, interactionSource = moreSource,
                modifier = Modifier.size(48.dp).hyperPressScale(true, moreSource)) {
                Icon(painterResource(R.drawable.ic_session_more), strings.get(R.string.chat_message_actions),
                    Modifier.size(18.dp), tint = subtleIconTint)
            }
            ThetaDropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
                if (message.role == Role.USER) DropdownMenuItem(text = { Text(copyLabel) }, enabled = text.isNotEmpty(),
                    onClick = { menu = false; copyText() })
                DropdownMenuItem(enabled = enabled, text = {
                    Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                        Text(strings.get(if (message.role == Role.USER) R.string.chat_controls_edit_resend else R.string.chat_controls_regenerate))
                        if (!enabled && (snapshot.chat.active || snapshot.chat.forkBlocked || snapshot.chat.pending)) {
                            Text(
                                strings.get(if (snapshot.chat.active) R.string.chat_controls_wait_for_run else R.string.chat_controls_recovery_required),
                                style = MaterialTheme.typography.bodySmall,
                                color = colors.onSurfaceVariant,
                            )
                        }
                    }
                }, onClick = {
                    menu = false
                    if (message.role == Role.USER) onEdit?.invoke() else actions.fork(requireNotNull(point), null)
                })
            }
        }
    }
}

@Composable
internal fun ChatResendEditor(message: Message, snapshot: ChatUiSnapshot, actions: ChatUiActions, close: () -> Unit) {
    val strings = uiStrings()
    val colors = MaterialTheme.colorScheme
    val point = chatForkPoint(snapshot.chat, message)
    val enabled = snapshot.canFork(point)
    var edited by remember(message) { mutableStateOf(messageCopyText(message)) }
    Column(Modifier.fillMaxWidth().padding(top = 8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(strings.get(R.string.chat_controls_fork_hint), style = MaterialTheme.typography.bodySmall, color = colors.onSurfaceVariant)
        ThetaTextField(edited, { if (it.length <= 32_000) edited = it }, Modifier.fillMaxWidth(),
            shape = RoundedCornerShape(14.dp),
            label = { Text(strings.get(R.string.chat_message)) }, maxLines = 8)
        FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            ThetaTonalButton(enabled = enabled && (edited.isNotBlank() || message.parts.any { it is ContentPart.Media } ||
                message.parts.filterIsInstance<ContentPart.Text>().any { documentMessageBlobIds(it.text).isNotEmpty() }),
                cornerRadius = 12.dp,
                onClick = { close(); actions.fork(requireNotNull(point), edited) }) {
                Text(strings.get(R.string.chat_controls_fork_send))
            }
            TextButton(onClick = close) { Text(strings.get(R.string.chat_close)) }
        }
    }
}
