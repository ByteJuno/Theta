package io.github.bytejuno.thetacore.chat

import android.content.ClipData
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.ClipEntry
import androidx.compose.ui.platform.LocalClipboard
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.Role as SemanticsRole
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import io.github.bytejuno.thetacore.R
import io.github.bytejuno.thetacore.agent.protocol.*
import io.github.bytejuno.thetacore.ui.theme.LocalThetaThemeTokens
import io.github.bytejuno.thetacore.ui.theme.ThetaDropdownMenu
import io.github.bytejuno.thetacore.ui.theme.ThetaTextField
import io.github.bytejuno.thetacore.ui.theme.ThetaTonalButton
import io.github.bytejuno.thetacore.ui.theme.WithSafeSquircle
import io.github.bytejuno.thetacore.ui.theme.hyperPressScale
import io.github.bytejuno.thetacore.uiStrings
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import top.yukonga.miuix.kmp.squircle.squircleSurface

@Composable
internal fun ChatQueueStatus(snapshot: ChatUiSnapshot, actions: ChatUiActions, manage: () -> Unit) {
    val item = snapshot.chat.queued ?: return
    val strings = uiStrings()
    val colors = MaterialTheme.colorScheme
    val tokens = LocalThetaThemeTokens.current
    val managed = item.entry != null
    val blocked = managed && item.held && snapshot.chat.queueNeedsRecovery()
    val onRecall = if (item.entry != null) manage else actions.recallQueue ?: actions.cancelQueue
    val attachmentCount = item.attachmentCount
    val preview = remember(item.text) { singleLineQueuePreview(item.text) }
    val previewLabel = when {
        preview.isNotEmpty() -> preview
        attachmentCount > 0 -> strings.get(R.string.chat_queue_attachments_only, attachmentCount)
        else -> String()
    }
    val inner: @Composable () -> Unit = {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 10.dp, vertical = 6.dp),
            verticalArrangement = Arrangement.spacedBy(2.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                Box(
                    modifier = Modifier
                        .size(7.dp)
                        .clip(CircleShape)
                        .background(if (item.held) colors.tertiary else colors.primary),
                )
                Text(
                    text = strings.get(when {
                        managed && item.held -> R.string.queue_paused_short
                        managed -> R.string.queue_active
                        item.held -> R.string.chat_controls_queue_held
                        else -> R.string.chat_controls_queued
                    }),
                    style = MaterialTheme.typography.labelMedium,
                    fontWeight = FontWeight.Medium,
                    color = if (item.held) colors.tertiary else colors.primary,
                    maxLines = 1,
                )
                if (previewLabel.isNotEmpty()) {
                    Row(
                        modifier = Modifier
                            .weight(1f)
                            .clip(RoundedCornerShape(8.dp))
                            .clickable(role = SemanticsRole.Button, onClick = onRecall)
                            .padding(horizontal = 4.dp, vertical = 2.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(4.dp),
                    ) {
                        Text(
                            text = previewLabel,
                            style = MaterialTheme.typography.bodySmall,
                            color = colors.onSurface,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f, fill = false),
                        )
                        if (preview.isNotEmpty() && attachmentCount > 0) {
                            Text(
                                text = strings.get(R.string.chat_queue_attachment_suffix, attachmentCount),
                                style = MaterialTheme.typography.labelSmall,
                                color = colors.onSurfaceVariant,
                            )
                        }
                    }
                } else {
                    Spacer(Modifier.weight(1f))
                }
                if (snapshot.chat.active && !item.interrupt) {
                    val steerDesc = strings.get(R.string.chat_queue_steer_cd)
                    IconButton(
                        onClick = actions.steerQueue,
                        modifier = Modifier
                            .size(36.dp)
                            .semantics { contentDescription = steerDesc },
                    ) {
                        Icon(
                            painter = painterResource(R.drawable.ic_chat_bolt),
                            contentDescription = null,
                            modifier = Modifier.size(16.dp),
                            tint = colors.primary,
                        )
                    }
                }
            }
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(4.dp),
                verticalArrangement = Arrangement.spacedBy(2.dp),
            ) {
                if (actions.reviseQueue != null && item.external == null) TextButton(onClick = manage) {
                    Text(strings.get(R.string.queue_open, 1 + snapshot.chat.followUps.size))
                }
                if (item.entry == null) {
                    TextButton(onClick = actions.cancelQueue) { Text(strings.get(R.string.chat_controls_cancel_queue)) }
                    TextButton(onClick = onRecall) { Text(strings.get(R.string.chat_controls_edit_queue)) }
                }
                if (managed && !item.held && !item.interrupt) actions.pauseQueue?.let { pause ->
                    TextButton(onClick = pause) { Text(strings.get(R.string.queue_pause)) }
                }
                if (item.held && !snapshot.chat.active && !blocked) {
                    TextButton(onClick = actions.sendQueue) {
                        Text(strings.get(if (managed) R.string.queue_next else R.string.chat_controls_send_held))
                    }
                    if (managed && snapshot.chat.followUps.isNotEmpty()) actions.resumeQueue?.let { resume ->
                        TextButton(onClick = resume) { Text(strings.get(R.string.queue_resume)) }
                    }
                }
            }
            if (item.held && (!managed || blocked || snapshot.chat.active)) {
                Text(
                    text = strings.get(when {
                        blocked -> R.string.queue_resolve
                        managed -> R.string.queue_wait
                        else -> R.string.chat_controls_queue_help
                    }),
                    style = MaterialTheme.typography.bodySmall,
                    color = colors.onSurfaceVariant,
                )
            }
        }
    }
    Box(Modifier.fillMaxWidth().padding(horizontal = 6.dp, vertical = 4.dp)) {
        if (tokens.hyper) {
            WithSafeSquircle {
                Box(Modifier.fillMaxWidth().squircleSurface(color = colors.surfaceContainerHighest.copy(alpha = 0.6f), cornerRadius = 14.dp)) {
                    inner()
                }
            }
        } else {
            Surface(
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(14.dp),
                color = colors.surfaceContainerHighest.copy(alpha = 0.52f),
                border = BorderStroke(0.5.dp, colors.outlineVariant.copy(alpha = 0.35f)),
            ) { inner() }
        }
    }
}

@Composable
internal fun ChatRunningSendActions(snapshot: ChatUiSnapshot, actions: ChatUiActions, editable: Boolean) {
    if ((!snapshot.chat.active && snapshot.chat.queued == null) || snapshot.chat.queueLocksDraft()) return
    val draft = snapshot.draft
    val hasDraft = draft.text.isNotBlank() || draft.images.isNotEmpty() || draft.documents.isNotEmpty()
    if (!hasDraft) return
    val strings = uiStrings()
    FlowRow(
        modifier = Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 2.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        val full = snapshot.chat.followUps.size + 1 >= io.github.bytejuno.thetacore.agent.ledger.MAX_COMPOSER_FOLLOW_UPS
        ThetaTonalButton(onClick = { actions.queue(false) }, enabled = editable && !full, cornerRadius = 12.dp) {
            Text(strings.get(if (full) R.string.queue_full else R.string.chat_controls_queue))
        }
        if (snapshot.chat.active) TextButton(onClick = { actions.queue(true) }, enabled = editable && !full) {
            Icon(painterResource(R.drawable.ic_chat_bolt), null, Modifier.size(15.dp))
            Spacer(Modifier.width(4.dp))
            Text(strings.get(R.string.chat_controls_interrupt))
        }
    }
}

private fun ChatUiSnapshot.canFork(point: ChatForkPoint?): Boolean =
    point != null && !chat.active && !chat.pending && !chat.loading && !chat.forkBlocked &&
        !models.saving && !persona.busy

@Composable
internal fun ChatMessageActions(
    message: Message,
    snapshot: ChatUiSnapshot,
    actions: ChatUiActions,
    showTurnStats: Boolean = false,
    onEdit: (() -> Unit)? = null,
) {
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
    val story = snapshot.chat.character
    val session = snapshot.chat.sessionId
    var addingNote by remember(session, message, story?.characterId) { mutableStateOf(false) }
    val canAddNote = story != null && session != null && actions.saveStory != null && text.isNotBlank()
    if (addingNote && story != null && session != null && actions.saveStory != null) {
        CharacterStoryEditor(session, story, actions.saveStory, append = text) { addingNote = false }
    }
    LaunchedEffect(copied) {
        if (copied) {
            delay(1800)
            copied = false
        }
    }
    val copyLabel = strings.get(if (copied) R.string.chat_controls_copied else R.string.chat_controls_copy)
    val copySource = remember { MutableInteractionSource() }
    val regenSource = remember { MutableInteractionSource() }
    val moreSource = remember { MutableInteractionSource() }
    val isAssistant = message.role == Role.ASSISTANT
    val subtleIconTint = colors.onSurfaceVariant.copy(alpha = if (isAssistant) 0.62f else 0.42f)
    fun copyText() {
        scope.launch { clipboard.setClipEntry(ClipEntry(ClipData.newPlainText(String(), text))); copied = true }
    }
    Row(
        modifier = if (isAssistant) Modifier.offset(x = (-10).dp) else Modifier,
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(0.dp),
    ) {
        if (isAssistant && text.isNotEmpty()) IconButton(
            onClick = ::copyText,
            interactionSource = copySource,
            modifier = Modifier.size(width = 36.dp, height = 40.dp).hyperPressScale(true, copySource),
        ) {
            Icon(painterResource(if (copied) R.drawable.ic_chat_copied else R.drawable.ic_chat_copy),
                copyLabel, Modifier.size(16.dp), tint = if (copied) colors.primary else subtleIconTint)
        }
        if (isAssistant) io.github.bytejuno.thetacore.voice.ReadAloudAction(message)
        if (isAssistant && enabled && point != null) {
            IconButton(
                onClick = { actions.fork(point, null) },
                interactionSource = regenSource,
                modifier = Modifier.size(width = 36.dp, height = 40.dp).hyperPressScale(true, regenSource),
            ) {
                Icon(
                    painter = painterResource(R.drawable.ic_chat_refresh),
                    contentDescription = strings.get(R.string.chat_controls_regenerate),
                    modifier = Modifier.size(16.dp),
                    tint = subtleIconTint,
                )
            }
        }
        Box {
            IconButton(
                onClick = { menu = true },
                interactionSource = moreSource,
                modifier = Modifier.size(width = if (isAssistant) 36.dp else 32.dp, height = 40.dp)
                    .hyperPressScale(true, moreSource),
            ) {
                Icon(
                    painterResource(R.drawable.ic_session_more),
                    strings.get(R.string.chat_message_actions),
                    Modifier.size(if (isAssistant) 16.dp else 15.dp),
                    tint = subtleIconTint,
                )
            }
            ThetaDropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
                if (message.role == Role.USER) DropdownMenuItem(
                    text = { Text(copyLabel) },
                    enabled = text.isNotEmpty(),
                    onClick = { menu = false; copyText() },
                )
                if (canAddNote) DropdownMenuItem(
                    text = { Text(strings.get(R.string.character_story_add)) },
                    onClick = { menu = false; addingNote = true },
                )
                DropdownMenuItem(
                    enabled = enabled,
                    text = {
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
                    },
                    onClick = {
                        menu = false
                        if (message.role == Role.USER) onEdit?.invoke() else actions.fork(requireNotNull(point), null)
                    },
                )
            }
        }
        if (message.role == Role.ASSISTANT && showTurnStats && !snapshot.chat.active && snapshot.chat.usageStats.hasPerformanceStats) {
            ChatTurnStatsPill(
                stats = snapshot.chat.usageStats,
                modifier = Modifier.padding(start = 2.dp),
            )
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
        ThetaTextField(
            edited,
            { if (it.length <= 32_000) edited = it },
            Modifier.fillMaxWidth(),
            shape = RoundedCornerShape(14.dp),
            label = { Text(strings.get(R.string.chat_message)) },
            maxLines = 8,
        )
        FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            ThetaTonalButton(
                enabled = enabled && (edited.isNotBlank() || message.parts.any { it is ContentPart.Media } ||
                    message.parts.filterIsInstance<ContentPart.Text>().any { documentMessageBlobIds(it.text).isNotEmpty() }),
                cornerRadius = 12.dp,
                onClick = { close(); actions.fork(requireNotNull(point), edited) },
            ) {
                Text(strings.get(R.string.chat_controls_fork_send))
            }
            TextButton(onClick = close) { Text(strings.get(R.string.chat_close)) }
        }
    }
}
