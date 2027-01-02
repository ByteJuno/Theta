package io.github.bytejuno.thetacore.chat

import android.content.ClipData
import android.content.Intent
import android.widget.Toast
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import io.github.bytejuno.thetacore.chat.markdown.MarkdownFocusReader
import io.github.bytejuno.thetacore.chat.markdown.chatBodyStyle
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.ClipEntry
import androidx.compose.ui.platform.LocalClipboard
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.Role as SemanticsRole
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import io.github.bytejuno.thetacore.R
import io.github.bytejuno.thetacore.agent.protocol.*
import io.github.bytejuno.thetacore.ui.theme.Corner
import io.github.bytejuno.thetacore.ui.theme.LocalThetaThemeTokens
import io.github.bytejuno.thetacore.ui.theme.ThetaAbovePopupMenu
import io.github.bytejuno.thetacore.ui.theme.ThetaMenuItem
import io.github.bytejuno.thetacore.ui.theme.ThetaActionGroup
import io.github.bytejuno.thetacore.ui.theme.ThetaIconButton
import io.github.bytejuno.thetacore.ui.theme.ThetaTextButton
import io.github.bytejuno.thetacore.ui.theme.ThetaTextField
import io.github.bytejuno.thetacore.ui.theme.ThetaTonalButton
import io.github.bytejuno.thetacore.ui.theme.WithSafeSquircle
import io.github.bytejuno.thetacore.ui.theme.thetaCorner
import io.github.bytejuno.thetacore.ui.theme.thetaShape
import io.github.bytejuno.thetacore.uiStrings
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import androidx.compose.ui.graphics.luminance
import top.yukonga.miuix.kmp.icon.MiuixIcons
import top.yukonga.miuix.kmp.icon.symbol.Add
import top.yukonga.miuix.kmp.icon.symbol.Copy
import top.yukonga.miuix.kmp.icon.symbol.File
import top.yukonga.miuix.kmp.icon.symbol.More
import top.yukonga.miuix.kmp.icon.symbol.NewMessage
import top.yukonga.miuix.kmp.icon.symbol.Refresh
import top.yukonga.miuix.kmp.squircle.squircleSurface
import top.yukonga.miuix.kmp.symbol.rememberSymbolPainter

@Composable
internal fun ChatQueueStatus(snapshot: ChatUiSnapshot, actions: ChatUiActions, manage: () -> Unit) {
    val item = snapshot.chat.queued ?: return
    val strings = uiStrings()
    val colors = MaterialTheme.colorScheme
    val tokens = LocalThetaThemeTokens.current
    val managed = item.entry != null
    val blocked = item.held && (item.blockedReason != null || managed && snapshot.chat.queueNeedsRecovery())
    val onRecall: () -> Unit = if (item.entry != null && actions.recallEntry != null) {
        { actions.recallEntry(item.entry) { ok -> if (!ok) manage() } }
    } else if (item.entry != null) manage else actions.recallQueue ?: actions.cancelQueue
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
                        item.steering -> R.string.queue_steering
                        item.priority -> R.string.queue_priority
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
                            .clip(thetaShape(Corner.TAG))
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
                if (snapshot.chat.active && managed && !item.priority && !item.interrupt) {
                    val steerDesc = strings.get(R.string.chat_queue_steer_cd)
                    ThetaIconButton(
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
            ThetaActionGroup {
                if (actions.reviseQueue != null && item.external == null) ThetaTextButton(onClick = manage) {
                    Text(strings.get(R.string.queue_open, 1 + snapshot.chat.followUps.size))
                }
                if (item.entry == null) {
                    ThetaTextButton(onClick = actions.cancelQueue, contentColor = MaterialTheme.colorScheme.error) { Text(strings.get(R.string.chat_controls_cancel_queue)) }
                    ThetaTextButton(onClick = onRecall) { Text(strings.get(R.string.chat_controls_edit_queue)) }
                }
                if (blocked && item.entry != null) actions.recallEntry?.let { recall ->
                    ThetaTextButton(onClick = { recall(item.entry) { ok -> if (!ok) manage() } }) {
                        Text(strings.get(R.string.queue_recall))
                    }
                }
                if (managed && !item.held && !item.interrupt) actions.pauseQueue?.let { pause ->
                    ThetaTextButton(onClick = pause) { Text(strings.get(R.string.queue_pause)) }
                }
                if (item.held && !snapshot.chat.active && !snapshot.chat.loading) {
                    ThetaTextButton(onClick = actions.sendQueue) {
                        Text(strings.get(if (blocked) R.string.queue_retry_next else if (managed) R.string.queue_next else R.string.chat_controls_send_held))
                    }
                    if (managed && snapshot.chat.followUps.isNotEmpty()) actions.resumeQueue?.let { resume ->
                        ThetaTextButton(onClick = resume) { Text(strings.get(R.string.queue_resume)) }
                    }
                }
            }
            if (item.held && (!managed || blocked || snapshot.chat.active)) {
                Text(
                    text = strings.get(when {
                        blocked -> snapshot.chat.queueHoldLabel()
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
                Box(Modifier.fillMaxWidth().squircleSurface(color = colors.surfaceContainerHighest.copy(alpha = 0.6f), cornerRadius = thetaCorner(Corner.TILE))) {
                    inner()
                }
            }
        } else {
            Surface(
                modifier = Modifier.fillMaxWidth(),
                shape = thetaShape(Corner.TILE),
                color = colors.surfaceContainerHighest.copy(alpha = 0.52f),
                border = BorderStroke(0.5.dp, colors.outlineVariant.copy(alpha = 0.35f)),
            ) { inner() }
        }
    }
}

@Composable
internal fun ComposerFollowUpButton(snapshot: ChatUiSnapshot, actions: ChatUiActions, editable: Boolean, boundary: Int) {
    val strings = uiStrings()
    val colors = MaterialTheme.colorScheme
    val focus = LocalFocusManager.current
    val haptic = LocalHapticFeedback.current
    val full = snapshot.chat.followUps.size + 1 >= io.github.bytejuno.thetacore.agent.ledger.MAX_COMPOSER_FOLLOW_UPS
    val enabled = editable && !full
    val label = strings.get(when {
        full -> R.string.queue_full
        snapshot.chat.active -> R.string.chat_follow_up_options
        else -> R.string.chat_controls_queue
    })
    // Streaming updates keep the menu open. A new run must not inherit a pending choice.
    var expanded by remember(snapshot.chat.sessionId, snapshot.chat.executionId, snapshot.chat.active, enabled) {
        mutableStateOf(false)
    }
    fun submit(interrupt: Boolean) {
        expanded = false
        if (!enabled) return
        haptic.performHapticFeedback(HapticFeedbackType.Confirm)
        focus.clearFocus()
        actions.queue(interrupt)
    }
    Box {
        ThetaIconButton(
            onClick = { if (snapshot.chat.active) expanded = true else submit(false) },
            enabled = enabled,
            modifier = Modifier.size(48.dp).semantics { contentDescription = label },
        ) {
            Box(Modifier.size(32.dp).background(if (enabled) colors.primary else colors.surfaceVariant, CircleShape),
                contentAlignment = Alignment.Center) {
                Icon(painterResource(R.drawable.ic_composer_up), null, Modifier.size(19.dp),
                    tint = if (enabled) colors.onPrimary else colors.onSurfaceVariant)
            }
        }
        ThetaAbovePopupMenu(expanded && enabled && snapshot.chat.active, { expanded = false }, boundary) {
            ThetaMenuItem(text = { Text(strings.get(R.string.chat_controls_queue)) },
                leadingIcon = { Icon(painterResource(R.drawable.ic_composer_up), null, Modifier.size(18.dp)) },
                onClick = { submit(false) })
            ThetaMenuItem(text = { Text(strings.get(R.string.chat_controls_interrupt)) },
                leadingIcon = { Icon(painterResource(R.drawable.ic_chat_bolt), null, Modifier.size(18.dp)) },
                onClick = { submit(true) })
        }
    }
}

private fun ChatUiSnapshot.canFork(point: ChatForkPoint?): Boolean =
    point != null && !chat.active && !chat.pending && !chat.loading && !chat.forkBlocked &&
        !models.saving && !persona.busy

private enum class MessageMenuAnchor { BODY, BUTTON }

@Composable
internal fun ChatMessageActions(
    message: Message,
    snapshot: ChatUiSnapshot,
    actions: ChatUiActions,
    absoluteIndex: Long,
    timeSelection: MutableState<Long?>,
    showTurnStats: Boolean = false,
    onEdit: (() -> Unit)? = null,
    extras: (@Composable () -> Unit)? = null,
    body: (@Composable (Modifier) -> Unit)? = null,
) {
    if (message.role !in setOf(Role.USER, Role.ASSISTANT)) return
    val strings = uiStrings()
    val colors = MaterialTheme.colorScheme
    val clipboard = LocalClipboard.current
    val haptic = LocalHapticFeedback.current
    val scope = rememberCoroutineScope()
    val text = remember(message) { messageCopyText(message) }
    val point = if (snapshot.remote == null) chatForkPoint(snapshot.chat, message) else null
    val enabled = snapshot.canFork(point)
    var copied by remember(message) { mutableStateOf(false) }
    var menu by remember(snapshot.chat.sessionId, message) { mutableStateOf<MessageMenuAnchor?>(null) }
    var selecting by remember(snapshot.chat.sessionId, message) { mutableStateOf(false) }
    val story = snapshot.chat.character
    val session = snapshot.chat.sessionId
    val project = snapshot.chat.lessonTarget()?.takeIf { actions.saveLesson != null && text.isNotBlank() &&
        message.taskEventId == null && (message.role == Role.USER || message.hasAnswerBody()) }
    var lesson by remember(session, message, project?.id) { mutableStateOf(false) }
    if (lesson && session != null && project != null && actions.saveLesson != null) {
        ProjectLessonSheet(session, project, text, actions.saveLesson) { lesson = false }
    }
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
    val context = LocalContext.current
    val hyper = LocalThetaThemeTokens.current.hyper
    val isDark = colors.surface.luminance() < 0.5f
    val isAssistant = message.role == Role.ASSISTANT
    val share = isAssistant && message.hasAnswerBody() && text.isNotBlank()
    val branch = actions.branchReply?.takeIf { isAssistant && message.hasAnswerBody() && enabled }
    fun shareText() {
        menu = null
        val intent = Intent(Intent.ACTION_SEND).setType(android.content.ClipDescription.MIMETYPE_TEXT_PLAIN).putExtra(Intent.EXTRA_TEXT, text)
        try {
            context.startActivity(Intent.createChooser(intent, strings.get(R.string.reply_share_text)))
        } catch (_: RuntimeException) {
            Toast.makeText(context, strings.get(R.string.reply_share_failed), Toast.LENGTH_SHORT).show()
        }
    }
    fun branchHere() {
        menu = null
        if (branch != null && point != null) branch(point)
    }
    val subtleIconTint = colors.onSurfaceVariant.copy(alpha = if (isDark) 0.86f else 0.80f)
    fun copyText() {
        haptic.performHapticFeedback(HapticFeedbackType.Confirm)
        scope.launch { clipboard.setClipEntry(ClipEntry(ClipData.newPlainText(String(), text))); copied = true }
    }
    val selectLabel = strings.get(R.string.chat_controls_select_text)
    if (selecting) MarkdownFocusReader(selectLabel, copyLabel, { text }, { selecting = false }) {
        Text(text, Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(16.dp),
            style = MaterialTheme.typography.bodyLarge.chatBodyStyle())
    }
    val menuContent: @Composable ColumnScope.() -> Unit = {
        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(2.dp),
            verticalArrangement = Arrangement.spacedBy(2.dp),
        ) {
            if (text.isNotEmpty()) {
                val copyIcon = if (hyper && !copied) rememberSymbolPainter(MiuixIcons.Symbol.Copy)
                    else painterResource(if (copied) R.drawable.ic_chat_copied else R.drawable.ic_chat_copy)
                MessageMenuAction(
                    label = copyLabel,
                    icon = copyIcon,
                    iconTint = if (copied) colors.primary else colors.onSurface,
                ) { menu = null; copyText() }
                val selectIcon = if (hyper) rememberSymbolPainter(MiuixIcons.Symbol.File)
                    else painterResource(R.drawable.ic_chat_file)
                MessageMenuAction(label = selectLabel, icon = selectIcon) { menu = null; selecting = true }
                if (share) MessageMenuAction(label = strings.get(R.string.reply_share_text),
                    icon = painterResource(R.drawable.ic_chat_share)) { shareText() }
            }
            if (branch != null) MessageMenuAction(label = strings.get(R.string.reply_branch),
                icon = painterResource(R.drawable.ic_chat_branch)) { branchHere() }
            val forkIcon = if (isAssistant) {
                if (hyper) rememberSymbolPainter(MiuixIcons.Symbol.Refresh)
                else painterResource(R.drawable.ic_chat_refresh)
            } else {
                if (hyper) rememberSymbolPainter(MiuixIcons.Symbol.NewMessage)
                else painterResource(R.drawable.ic_chat_edit)
            }
            if (snapshot.remote == null) MessageMenuAction(
                label = strings.get(if (isAssistant) R.string.chat_controls_regenerate else R.string.chat_controls_edit_resend),
                icon = forkIcon,
                enabled = enabled,
            ) {
                menu = null
                if (isAssistant) actions.fork(requireNotNull(point), null) else onEdit?.invoke()
            }
            if (project != null) MessageMenuAction(
                label = strings.get(R.string.lesson_add),
                icon = painterResource(R.drawable.ic_chat_task),
            ) { menu = null; lesson = true }
            if (canAddNote) {
                val addNoteIcon = if (hyper) rememberSymbolPainter(MiuixIcons.Symbol.Add)
                    else painterResource(R.drawable.ic_chat_new)
                MessageMenuAction(
                    label = strings.get(R.string.character_story_add),
                    icon = addNoteIcon,
                ) { menu = null; addingNote = true }
            }
        }
        if (snapshot.remote == null && !enabled && (snapshot.chat.active || snapshot.chat.forkBlocked || snapshot.chat.pending)) {
            io.github.bytejuno.thetacore.ui.theme.ThetaDivider(
                Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
                thickness = 0.5.dp,
                color = colors.outlineVariant.copy(alpha = 0.35f),
            )
            Text(
                strings.get(if (snapshot.chat.active) R.string.chat_controls_wait_for_run else R.string.chat_controls_recovery_required),
                Modifier.padding(horizontal = 10.dp, vertical = 2.dp),
                style = MaterialTheme.typography.labelSmall,
                color = colors.onSurfaceVariant,
            )
        }
    }
    if (body != null) {
        if (!isAssistant) {
            Column(horizontalAlignment = Alignment.End) {
                MessageGestureTarget(
                    absoluteIndex,
                    timeSelection,
                    menu == MessageMenuAnchor.BODY,
                    { menu = if (it) MessageMenuAnchor.BODY else null },
                    menuContent,
                    body,
                )
                MessageSentTimeFooter(
                    absoluteIndex,
                    snapshot.chat.messageTimes[absoluteIndex],
                    timeSelection,
                    Modifier.padding(top = 4.dp, end = 6.dp),
                )
            }
            return
        }
        MessageGestureTarget(
            absoluteIndex,
            timeSelection,
            menu == MessageMenuAnchor.BODY,
            { menu = if (it) MessageMenuAnchor.BODY else null },
            menuContent,
            body,
        )
        extras?.invoke()
    }
    FlowRow(
        modifier = if (isAssistant) Modifier.fillMaxWidth() else Modifier,
        itemVerticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        if (isAssistant && text.isNotEmpty()) ThetaIconButton(
            onClick = ::copyText,
            modifier = Modifier.size(40.dp),
        ) {
            if (hyper && !copied) {
                Icon(
                    painter = rememberSymbolPainter(MiuixIcons.Symbol.Copy),
                    contentDescription = copyLabel,
                    modifier = Modifier.size(16.dp),
                    tint = subtleIconTint,
                )
            } else {
                Icon(
                    painterResource(if (copied) R.drawable.ic_chat_copied else R.drawable.ic_chat_copy),
                    copyLabel,
                    Modifier.size(16.dp),
                    tint = if (copied) colors.primary else subtleIconTint,
                )
            }
        }
        if (isAssistant) io.github.bytejuno.thetacore.voice.ReadAloudAction(message)
        if (share) ThetaIconButton(onClick = ::shareText, modifier = Modifier.size(40.dp)) {
            Icon(painterResource(R.drawable.ic_chat_share), strings.get(R.string.reply_share_text),
                Modifier.size(17.dp), tint = subtleIconTint)
        }
        if (branch != null) ThetaIconButton(onClick = ::branchHere, modifier = Modifier.size(40.dp)) {
            Icon(painterResource(R.drawable.ic_chat_branch), strings.get(R.string.reply_branch),
                Modifier.size(17.dp), tint = subtleIconTint)
        }
        if (isAssistant && enabled && point != null) {
            ThetaIconButton(
                onClick = {
                    haptic.performHapticFeedback(HapticFeedbackType.Confirm)
                    actions.fork(point, null)
                },
                modifier = Modifier.size(40.dp),
            ) {
                if (hyper) {
                    Icon(
                        painter = rememberSymbolPainter(MiuixIcons.Symbol.Refresh),
                        contentDescription = strings.get(R.string.chat_controls_regenerate),
                        modifier = Modifier.size(16.dp),
                        tint = subtleIconTint,
                    )
                } else {
                    Icon(
                        painter = painterResource(R.drawable.ic_chat_refresh),
                        contentDescription = strings.get(R.string.chat_controls_regenerate),
                        modifier = Modifier.size(16.dp),
                        tint = subtleIconTint,
                    )
                }
            }
        }
        // Regenerate already has a direct button. Keep overflow only when it adds an action or explains a lock.
        if (!isAssistant || !enabled || canAddNote || project != null) Box {
            ThetaIconButton(
                onClick = { timeSelection.value = null; menu = MessageMenuAnchor.BUTTON },
                modifier = Modifier.size(40.dp),
            ) {
                if (hyper) {
                    Icon(
                        painter = rememberSymbolPainter(MiuixIcons.Symbol.More),
                        contentDescription = strings.get(R.string.chat_message_actions),
                        modifier = Modifier.size(if (isAssistant) 16.dp else 15.dp),
                        tint = subtleIconTint,
                    )
                } else {
                    Icon(
                        painterResource(R.drawable.ic_session_more),
                        strings.get(R.string.chat_message_actions),
                        Modifier.size(if (isAssistant) 16.dp else 15.dp),
                        tint = subtleIconTint,
                    )
                }
            }
            MessageActionPopup(expanded = menu == MessageMenuAnchor.BUTTON, onDismissRequest = { menu = null }, content = menuContent)
        }
        if (message.role == Role.ASSISTANT && showTurnStats && !snapshot.chat.active && snapshot.chat.usageStats.hasPerformanceStats) {
            // FlowRow probes weighted items before breaking lines. Give it a footprint
            // without querying the pill's BoxWithConstraints for intrinsic measurements.
            // The final weighted width still expands to the rest of the line.
            Box(Modifier.weight(1f).size(width = 96.dp, height = 40.dp), contentAlignment = Alignment.CenterEnd) {
                ChatTurnStatsPill(stats = snapshot.chat.usageStats)
            }
        }
    }
    if (body != null && isAssistant) {
        MessageSentTimeFooter(
            absoluteIndex,
            snapshot.chat.messageTimes[absoluteIndex],
            timeSelection,
            Modifier.padding(start = 10.dp, top = 2.dp),
        )
    }
}

@Composable
internal fun ChatResendEditor(message: Message, snapshot: ChatUiSnapshot, actions: ChatUiActions, close: () -> Unit) {
    val strings = uiStrings()
    val colors = MaterialTheme.colorScheme
    val focus = LocalFocusManager.current
    val haptic = LocalHapticFeedback.current
    val point = if (snapshot.remote == null) chatForkPoint(snapshot.chat, message) else null
    val enabled = snapshot.canFork(point)
    var edited by remember(snapshot.chat.sessionId, point?.index, message) { mutableStateOf(messageCopyText(message)) }
    // Keep a rejected paste editable rather than leaving the previous prompt ready to send.
    fun tooLong() = edited.length > 32_000
    fun canResend() = enabled && !tooLong() && (edited.isNotBlank() || message.parts.any {
        it is ContentPart.Media || it is ContentPart.Text && documentMessageBlobIds(it.text).isNotEmpty()
    })
    Column(Modifier.fillMaxWidth().padding(top = 8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(strings.get(R.string.chat_controls_fork_hint), style = MaterialTheme.typography.bodySmall, color = colors.onSurfaceVariant)
        ThetaTextField(
            edited,
            { edited = it },
            Modifier.fillMaxWidth(),
            shape = thetaShape(Corner.TILE),
            label = { Text(strings.get(R.string.chat_message)) },
            isError = tooLong(),
            maxLines = 8,
        )
        if (tooLong()) Text(strings.get(R.string.queue_long), style = MaterialTheme.typography.bodySmall, color = colors.error)
        ThetaActionGroup {
            ThetaTonalButton(
                enabled = canResend(),
                cornerRadius = thetaCorner(Corner.CONTROL),
                onClick = {
                    if (!canResend()) return@ThetaTonalButton
                    haptic.performHapticFeedback(HapticFeedbackType.Confirm)
                    focus.clearFocus()
                    close()
                    actions.fork(requireNotNull(point), edited)
                },
            ) {
                Text(strings.get(R.string.chat_controls_fork_send))
            }
            ThetaTextButton(onClick = close) { Text(strings.get(R.string.chat_close)) }
        }
    }
}
