package io.github.bytejuno.thetacore.chat

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.res.painterResource
import androidx.compose.runtime.saveable.listSaver
import androidx.compose.runtime.saveable.Saver
import io.github.bytejuno.thetacore.R
import io.github.bytejuno.thetacore.agent.ledger.ComposerFollowUp
import io.github.bytejuno.thetacore.agent.ledger.MAX_COMPOSER_FOLLOW_UPS
import io.github.bytejuno.thetacore.agent.run.ChatModelRoute
import io.github.bytejuno.thetacore.settings.SettingsCard
import io.github.bytejuno.thetacore.ui.theme.*
import io.github.bytejuno.thetacore.uiStrings
import java.util.UUID

internal data class QueueRevision(val session: String, val headId: String,
    val before: List<ComposerFollowUp>, val after: List<ComposerFollowUp>,
    val interrupt: Boolean = false, val execution: String? = null)

internal fun ChatState.queueLocksDraft(): Boolean = queued?.let { it.entry == null || it.interrupt } == true

internal fun ChatState.pendingMessages(): List<ComposerFollowUp> {
    val head = queued ?: return emptyList()
    return listOfNotNull(head.entry) + followUps
}

@Composable
internal fun FollowUpSheet(chat: ChatState, actions: ChatUiActions, route: ChatModelRoute? = null,
    canAdd: Boolean = true, close: () -> Unit) {
    val strings = uiStrings()
    val hyper = LocalThetaThemeTokens.current.hyper
    val head = chat.queued
    val items = chat.pendingMessages()
    val fixed = head?.takeIf { it.entry == null }
    val count = items.size + if (fixed == null) 0 else 1
    var text by rememberSaveable(chat.sessionId) { mutableStateOf(String()) }
    var editing by rememberSaveable(chat.sessionId, stateSaver = queueEditSaver) { mutableStateOf<ComposerFollowUp?>(null) }
    var busy by remember { mutableStateOf(false) }
    var failure by remember { mutableStateOf<Int?>(null) }
    val stale = editing != null && editing !in items
    val valid = !busy && !chat.loading && head != null && head.external == null && !head.interrupt
    val over = text.length > 32_000
    val canSaveDraft = (stale || head == null) && actions.appendQueueEdit != null
    fun clear() { editing = null; text = String(); failure = null }
    fun submit(next: List<ComposerFollowUp>, reset: Boolean = false, interrupt: Boolean = false) {
        if (!valid) return
        val change = actions.reviseQueue ?: return
        busy = true
        change(QueueRevision(head.sessionId, head.id, items, next, interrupt, chat.executionId)) { ok ->
            busy = false
            failure = if (ok) null else R.string.queue_conflict
            if (ok && reset) clear()
            if (ok && (interrupt || next.isEmpty() && fixed == null && text.isEmpty())) close()
        }
    }
    val listState = androidx.compose.foundation.lazy.rememberLazyListState()
    LaunchedEffect(items.firstOrNull()?.id) { if (items.isNotEmpty()) listState.scrollToItem(0) }
    ThetaBottomSheet(onDismissRequest = { if (!busy) close() }, skipPartiallyExpanded = true) {
        Column(Modifier.fillMaxWidth().navigationBarsPadding().padding(horizontal = if (hyper) 0.dp else 16.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Text(strings.get(R.string.queue_title, count, MAX_COMPOSER_FOLLOW_UPS), Modifier.weight(1f),
                    style = MaterialTheme.typography.titleLarge)
                ThetaTextButton(close, enabled = !busy) { Text(strings.get(R.string.chat_close)) }
            }
            LazyColumn(Modifier.fillMaxWidth().weight(1f, fill = false), state = listState,
                verticalArrangement = Arrangement.spacedBy(8.dp)) {
                item {
                    Text(strings.get(when {
                        head == null -> R.string.queue_empty
                        head.held && chat.active -> R.string.queue_wait
                        head.held && (chat.queueNeedsRecovery() || head.blockedReason != null) -> chat.queueHoldLabel()
                        head.held -> R.string.queue_paused
                        else -> R.string.queue_order
                    }), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                if (head?.held == true && !chat.active && head.entry != null && valid && editing == null && text.isEmpty()) item {
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        ThetaTextButton(onClick = { close(); actions.sendQueue() }) { Text(strings.get(R.string.queue_next)) }
                        if (chat.followUps.isNotEmpty()) actions.resumeQueue?.let { resume ->
                            ThetaTextButton(onClick = { close(); resume() }) { Text(strings.get(R.string.queue_resume)) }
                        }
                    }
                }
                if (head?.held == true && !chat.active && !chat.pending && chat.recovery != null) item {
                    ChatRecoveryCard(state = chat, recover = { token, action, window, confirmed ->
                        close()
                        actions.recover(token, action, window, confirmed)
                    })
                }
                if (fixed != null) item(key = fixed.id) {
                    SettingsCard {
                        Column(Modifier.fillMaxWidth().padding(12.dp)) {
                            Text(strings.get(R.string.queue_first), style = MaterialTheme.typography.labelMedium,
                                color = MaterialTheme.colorScheme.primary)
                            SelectionContainer { Text(fixed.text.ifBlank { strings.get(R.string.chat_queue_attachments_only,
                                fixed.attachmentCount) }, maxLines = 3, overflow = TextOverflow.Ellipsis) }
                        }
                    }
                }
                itemsIndexed(items, key = { _, it -> it.id }) { index, entry ->
                    val enabled = valid && editing == null && text.isEmpty()
                    val toFront = { listOf(entry) + (items - entry) }
                    SettingsCard {
                        Column(Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 8.dp)) {
                            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                                Text((index + if (fixed == null) 1 else 2).toString(), style = MaterialTheme.typography.titleMedium,
                                    color = MaterialTheme.colorScheme.primary)
                                Column(Modifier.weight(1f)) {
                                    if (entry.text.isNotBlank()) SelectionContainer {
                                        Text(entry.text, maxLines = 3, overflow = TextOverflow.Ellipsis)
                                    }
                                    entry.modelRoute?.let { route ->
                                        Text(strings.get(R.string.quick_model_queued, route.modelId), maxLines = 1,
                                            overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.bodySmall,
                                            color = MaterialTheme.colorScheme.primary)
                                    }
                                    if (entry.attachments > 0) Text(strings.get(R.string.queue_files, entry.images, entry.documents),
                                        style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                }
                                var menu by remember { mutableStateOf(false) }
                                Box {
                                    ThetaIconButton({ menu = true }, enabled = enabled) {
                                        Icon(painterResource(R.drawable.ic_session_more), strings.get(R.string.chat_message_actions),
                                            Modifier.size(20.dp))
                                    }
                                    ThetaDropdownMenu(menu, { menu = false }) {
                                        if (index > 1) ThetaMenuItem(text = { Text(strings.get(R.string.queue_front)) },
                                            onClick = { menu = false; submit(toFront()) })
                                        if (chat.active && fixed == null) ThetaMenuItem(text = { Text(strings.get(R.string.queue_steer)) },
                                            onClick = { menu = false; submit(toFront(), interrupt = true) })
                                        ThetaMenuItem(text = { Text(strings.get(R.string.queue_remove), color = MaterialTheme.colorScheme.error) },
                                            onClick = { menu = false; submit(items - entry) })
                                    }
                                }
                            }
                            FlowRow(horizontalArrangement = Arrangement.spacedBy(2.dp)) {
                                ThetaTextButton({ editing = entry; text = entry.text; failure = null }, enabled = enabled) {
                                    Text(strings.get(R.string.queue_edit))
                                }
                                if (index > 0) ThetaTextButton({
                                    submit(items.toMutableList().apply { add(index - 1, removeAt(index)) })
                                }, enabled = enabled) { Text(strings.get(R.string.queue_up)) }
                                actions.recallEntry?.let { recall ->
                                    ThetaTextButton({
                                        busy = true
                                        recall(entry) { ok ->
                                            busy = false
                                            if (ok) close() else failure = R.string.queue_recall_failed
                                        }
                                    }, enabled = enabled) { Text(strings.get(R.string.queue_recall)) }
                                }
                            }
                        }
                    }
                }
            }
            val issue = when {
                over -> R.string.queue_long
                failure != null -> failure
                stale -> R.string.queue_stale
                else -> null
            }
            issue?.let { Text(strings.get(it), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error) }
            ThetaTextField(text, { text = it; failure = null }, enabled = !busy, modifier = Modifier.fillMaxWidth(),
                placeholder = { Text(strings.get(R.string.queue_hint)) }, maxLines = 4, isError = over)
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                if (editing != null) ThetaTextButton({ clear() }, enabled = !busy) { Text(strings.get(R.string.cancel)) }
                val full = editing == null && count >= MAX_COMPOSER_FOLLOW_UPS
                val content = text.isNotBlank() || !stale && (editing?.attachments ?: 0) > 0
                ThetaTonalButton(onClick = {
                    if (canSaveDraft) {
                        if (actions.appendQueueEdit(text)) close() else failure = R.string.queue_recall_failed
                    } else {
                        val old = editing
                        val next = if (old == null) items + ComposerFollowUp(UUID.randomUUID().toString(), text, modelRoute = route)
                            else items.map { if (it == old) old.copy(text = text) else it }
                        submit(next, reset = true)
                    }
                }, enabled = !busy && !over && content && (canSaveDraft || valid && !stale && !full && (editing != null || canAdd)),
                    modifier = Modifier.weight(1f)) {
                    Text(strings.get(when {
                        canSaveDraft -> R.string.queue_save_draft
                        full -> R.string.queue_full
                        editing == null -> R.string.queue_add
                        else -> R.string.chat_save
                    }))
                }
            }
        }
    }
}

internal val queueEditSaver: Saver<ComposerFollowUp?, Any> = listSaver(
    save = { row -> if (row == null) emptyList() else listOf(row.id, row.text, row.images, row.documents) +
        row.modelRoute?.let { listOf(it.providerId, it.modelId, it.reasoning.orEmpty()) }.orEmpty() },
    restore = { fields -> ComposerFollowUp(fields[0] as String, fields[1] as String, fields[2] as Int, fields[3] as Int,
        if (fields.size < 7) null else ChatModelRoute(fields[4] as String, fields[5] as String, (fields[6] as String).ifEmpty { null })) },
)
