package io.github.bytejuno.thetacore.chat

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.*
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import io.github.bytejuno.thetacore.R
import io.github.bytejuno.thetacore.agent.ledger.InvocationRecord
import io.github.bytejuno.thetacore.agent.ledger.SessionGroup
import io.github.bytejuno.thetacore.subagent.*
import io.github.bytejuno.thetacore.ui.theme.*
import io.github.bytejuno.thetacore.uiStrings
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

@Composable
internal fun rememberTaskBoard(chat: ChatState, actions: ChatUiActions): (() -> Unit)? {
    val session = chat.sessionId ?: return null
    val reports = actions.subagentReports ?: return null
    if (reports.board == null) return null
    var open by remember(session) { mutableStateOf(false) }
    if (open) key(session) {
        SubagentBoard(session, chat.records, reports, actions.appendQueueEdit,
            project = chat.lessonTarget(), saveLesson = actions.saveLesson) { open = false }
    }
    return { open = true }
}

@Composable
internal fun SubagentBoard(session: String, records: Map<String, InvocationRecord>, reports: SubagentReports,
    appendDraft: ((String) -> Boolean)?, project: SessionGroup? = null, saveLesson: SaveLesson? = null, close: () -> Unit) {
    val strings = uiStrings()
    val colors = MaterialTheme.colorScheme
    val current by remember(session, reports) { requireNotNull(reports.board)(session) }.collectAsState(emptyMap())
    val receipts by produceState<List<InvocationRecord>?>(null, session, records) {
        value = withContext(Dispatchers.Default) {
            records.values.filter { it.isTaskReceipt(session) }.asReversed()
        }
    }
    // Recent batches can have a short monitor copy and a full receipt. Share one on-demand
    // decoder with history, without duplicating the batch or changing its task indices.
    val available = remember(receipts, records) {
        receipts.orEmpty().filter { records[it.callId] == it }.associateBy { it.callId }
    }
    val older = available.values.filter { it.callId !in current }
    var showHistory by rememberSaveable(session) { mutableStateOf(false) }
    var selected by remember(session) { mutableStateOf<String?>(null) }
    val record = selected?.let { available[it] }?.takeIf {
        it.callId !in current || current[it.callId].orEmpty().any { row -> row.hasReceiptPreview }
    }
    val history = if (record == null) null else key(session, record.callId, record.revision) {
        produceState<List<Subtask>?>(null) { value = subagentHistory(session, record, reports.read) }.value
    }
    val rows = current.values.flatten()
    val busy = rows.filter { it.active }
    val running = busy.count { it.stage == TaskStage.RUNNING }
    val issues = rows.count { it.problem }
    var onlyIssues by remember(session, issues > 0) { mutableStateOf(false) }
    val enabled = reports.preferences?.collectAsState()?.value?.enabled != false
    val resume: ((String) -> Boolean)? = appendDraft?.takeIf { enabled }?.let { append ->
        { text -> (reports.preferences?.value?.enabled != false && append(text)).also { if (it) close() } }
    }
    var composing by remember { mutableStateOf(false) }
    var child by remember { mutableStateOf<String?>(null) }
    val filtering = onlyIssues && child == null
    val boardList = rememberLazyListState()
    fun back() {
        if (composing) composing = false else if (child != null) child = null else close()
    }
    val inspect: ((String) -> Unit)? = if (child == null) ({ id -> child = id }) else null
    // Keep the list compact. Only the inspected child's own, fully visible result can be a source.
    val lesson = if (child != null && project != null && saveLesson != null && busy.none { it.childId == child }) {
        TaskLessonTarget(session, project, saveLesson)
    } else null
    LaunchedEffect(enabled) { if (!enabled) composing = false }
    ThetaBottomSheet(::back, skipPartiallyExpanded = true) {
        Column(Modifier.fillMaxWidth().navigationBarsPadding(),
            verticalArrangement = Arrangement.spacedBy(8.dp)) {
            if (composing && resume != null) {
                DelegationDraft(resume, ::back)
                return@Column
            }
            ThetaSheetHeader(strings.get(if (child == null) R.string.subagents_board else R.string.subagents_child_tasks),
                ::back, back = child != null)
            ThetaExpandable(child == null && rows.isNotEmpty(), spacing = 6.dp) {
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(strings.get(R.string.subagents_activity, running, busy.size - running), Modifier.weight(1f),
                        style = MaterialTheme.typography.bodyMedium, color = colors.onSurfaceVariant)
                    if (issues > 0) ThetaFilterChip(onlyIssues, {
                        onlyIssues = !onlyIssues
                        if (onlyIssues && older.any { it.callId == selected }) selected = null
                        boardList.requestScrollToItem(0)
                    }, strings.get(R.string.subagents_issues, issues))
                }
                ThetaLinearProgress(progress = { (rows.size - busy.size).toFloat() / rows.size.coerceAtLeast(1) }, modifier = Modifier.fillMaxWidth())
            }
            LazyColumn(Modifier.fillMaxWidth().weight(1f, fill = false), state = if (child == null) boardList else rememberLazyListState(),
                verticalArrangement = Arrangement.spacedBy(10.dp), contentPadding = PaddingValues(vertical = 4.dp)) {
                if (child == null && !enabled && (current.isNotEmpty() || older.isNotEmpty())) item {
                    Text(strings.get(R.string.subagents_off_hint), style = MaterialTheme.typography.bodyMedium,
                        color = colors.onSurfaceVariant)
                }
                if (child != null && (rows + history.orEmpty()).none { it.childId == child }) item {
                    Text(strings.get(R.string.subagents_unavailable))
                }
                if (child == null && current.isEmpty() && older.isEmpty()) item {
                    Column(Modifier.fillMaxWidth().padding(vertical = 12.dp),
                        horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(10.dp)) {
                        TaskBoardIllustration()
                        Text(strings.get(when {
                            !enabled -> R.string.subagents_off_hint
                            receipts == null -> R.string.subagents_pending
                            else -> R.string.subagents_board_empty
                        }), style = MaterialTheme.typography.bodyMedium, color = colors.onSurfaceVariant, textAlign = TextAlign.Center)
                    }
                }
                current.entries.toList().asReversed().sortedByDescending { batch -> batch.value.any { it.active } }
                    .forEach { (call, tasks) ->
                        val indices = tasks.indices.filter { index ->
                            when {
                                child != null -> tasks[index].childId == child
                                filtering -> tasks[index].problem
                                else -> true
                            }
                        }
                        if (indices.isEmpty()) return@forEach
                        item(key = BoardItemKey.BATCH to call) {
                            Text(if (child != null) strings.get(R.string.subagents_receipt, call.take(8)) else
                                strings.get(R.string.subagents_group, call.take(8), tasks.count { !it.active }, tasks.size),
                                style = MaterialTheme.typography.labelLarge, color = colors.onSurfaceVariant)
                            val previews = if (call in available) indices.mapNotNull { index ->
                                tasks[index].takeIf { it.hasReceiptPreview }
                            } else emptyList()
                            if (previews.isNotEmpty()) {
                                val opened = record?.callId == call
                                ThetaDisclosureRow(strings.get(if (previews.any { it.reasonTruncated || it.promptTruncated }) R.string.subagent_saved_receipt
                                    else R.string.subagent_saved_results), opened) {
                                    selected = if (opened) null else call
                                }
                                if (opened && history == null) Text(strings.get(R.string.subagents_pending))
                            }
                        }
                        items(indices, key = { Triple(BoardItemKey.TASK, call, it) }) { index ->
                            val preview = tasks[index]
                            val loaded = record?.callId == call && history != null && preview.hasReceiptPreview
                            val row = if (loaded) preview.withReceiptOutput(history.takeIf { it.size == tasks.size }?.get(index)) else preview
                            var stopFailed by remember { mutableStateOf(false) }
                            SubagentTaskRow(index + 1, row, reports.stop?.let { cancel ->
                                { stopFailed = !cancel(session, call, index) }
                            }, resume?.takeUnless { busy.any { it.childId == row.childId } }, inspect,
                                sendNote = (if (row.stage == TaskStage.RUNNING) reports.sendLiveNote else reports.sendNote)
                                    ?.takeIf { enabled }?.let { send ->
                                    { note -> send(session, call, index + 1, note) }
                                }, lesson = lesson)
                            if (row.active && stopFailed) Text(strings.get(R.string.subagents_stop_failed),
                                style = MaterialTheme.typography.bodySmall, color = colors.error)
                            if (loaded && row === preview) Text(strings.get(R.string.subagent_saved_unavailable),
                                style = MaterialTheme.typography.bodySmall, color = colors.onSurfaceVariant)
                        }
                    }
                // Older receipts are outside the recent-task filter.
                if (filtering) return@LazyColumn
                if (child == null && older.isNotEmpty()) item(key = BoardItemKey.HISTORY) {
                    ThetaDisclosureRow(strings.get(R.string.subagents_history), showHistory) {
                        showHistory = !showHistory
                        if (!showHistory && older.any { it.callId == selected }) selected = null
                    }
                }
                if (showHistory || child != null) older.forEach { receipt ->
                    val call = receipt.callId
                    if (child == null) item(key = BoardItemKey.RECEIPT to call) {
                        ThetaDisclosureRow(strings.get(R.string.subagents_receipt, call.take(8)), selected == call) {
                            selected = if (selected == call) null else call
                        }
                    }
                    if (record?.callId == call) {
                        if (history.isNullOrEmpty()) item {
                            Text(strings.get(if (history == null) R.string.subagents_pending else R.string.subagents_unavailable))
                        } else items(history.indices.filter { child == null || history[it].childId == child },
                            key = { Triple(BoardItemKey.SAVED, call, it) }) { index ->
                            val row = history[index]
                            SubagentTaskRow(index + 1, row, null, resume?.takeUnless { busy.any { it.childId == row.childId } }, inspect,
                                lesson = lesson)
                        }
                    }
                }
            }
            if (child == null) {
                val button = Modifier.fillMaxWidth().padding(vertical = 4.dp).heightIn(min = 50.dp)
                if (resume != null) ThetaPrimaryButton(onClick = { composing = true }, modifier = button) {
                    ThetaActionLabel(strings.get(R.string.subagents_delegate), R.drawable.ic_chat_attach)
                }
                if (!enabled) reports.settings?.let { open ->
                    ThetaTonalButton(onClick = { close(); open() }, modifier = button) {
                        ThetaActionLabel(strings.get(R.string.subagents_settings), R.drawable.ic_drawer_settings)
                    }
                }
            }
        }
    }
}

/** A small stack of task sheets. The palette follows the current accent and contrast. */
@Composable
private fun TaskBoardIllustration() {
    val colors = MaterialTheme.colorScheme
    val shape = thetaShape(Corner.TILE)
    Box(Modifier.size(width = 104.dp, height = 68.dp), contentAlignment = Alignment.Center) {
        for (side in listOf(-1, 1)) {
            Box(Modifier.offset(x = (side * 18).dp, y = 3.dp).rotate(side * 15f)
                .size(48.dp, 52.dp).background(colors.primary.copy(alpha = 0.12f), shape))
        }
        Box(Modifier.size(54.dp).background(colors.primary, shape), contentAlignment = Alignment.Center) {
            Icon(painterResource(R.drawable.ic_theta_agent), null, Modifier.size(30.dp), tint = colors.onPrimary)
        }
    }
}
