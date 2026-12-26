package io.github.bytejuno.thetacore.chat

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.*
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import io.github.bytejuno.thetacore.R
import io.github.bytejuno.thetacore.agent.ledger.InvocationRecord
import io.github.bytejuno.thetacore.subagent.*
import io.github.bytejuno.thetacore.ui.theme.*
import io.github.bytejuno.thetacore.uiStrings
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

private val childIdPattern = Regex("[A-Za-z0-9._-]{1,96}")

// Only prepare a draft. The host still checks ownership when executing resume_session_id.
internal fun Subtask.canDraftContinuation() =
    (stage == TaskStage.COMPLETED || stage == TaskStage.PAUSED) && childId.matches(childIdPattern)

@Composable
internal fun rememberTaskBoard(chat: ChatState, actions: ChatUiActions): (() -> Unit)? {
    val session = chat.sessionId ?: return null
    val reports = actions.subagentReports ?: return null
    if (reports.board == null) return null
    var open by remember(session) { mutableStateOf(false) }
    if (open) key(session) {
        SubagentBoard(session, chat.records, reports, actions.appendQueueEdit) { open = false }
    }
    return { open = true }
}

@Composable
internal fun SubagentBoard(session: String, records: Map<String, InvocationRecord>, reports: SubagentReports,
    appendDraft: ((String) -> Boolean)?, close: () -> Unit) {
    val strings = uiStrings()
    val colors = MaterialTheme.colorScheme
    val hyper = LocalThetaThemeTokens.current.hyper
    val current by remember(session, reports) { requireNotNull(reports.board)(session) }.collectAsState(emptyMap())
    val receipts by produceState<List<InvocationRecord>?>(null, session, records) {
        value = withContext(Dispatchers.Default) {
            records.values.filter { it.isTaskReceipt(session) }.asReversed()
        }
    }
    // Recent results may also have ledger entries. Decode at most one older blob, only on demand.
    val older = receipts.orEmpty().filter { records[it.callId] == it && it.callId !in current }
    var selected by remember { mutableStateOf<String?>(null) }
    val record = older.firstOrNull { it.callId == selected }
    val history = if (record == null) null else key(record.callId, record.revision) {
        produceState<List<Subtask>?>(null) { value = subagentHistory(session, record, reports.read) }.value
    }
    val rows = current.values.flatten()
    val busy = rows.filter { it.active }
    val running = busy.count { it.stage == TaskStage.RUNNING }
    val resume: ((String) -> Boolean)? = appendDraft?.let { append ->
        { text -> append(text).also { if (it) close() } }
    }
    ThetaBottomSheet(close, skipPartiallyExpanded = true) {
        Column(Modifier.fillMaxWidth().navigationBarsPadding().padding(horizontal = if (hyper) 0.dp else 16.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(strings.get(R.string.subagents_board), Modifier.weight(1f), style = MaterialTheme.typography.titleLarge)
                ThetaTextButton(close) { Text(strings.get(R.string.chat_close)) }
            }
            if (rows.isNotEmpty()) {
                Text(strings.get(R.string.subagents_activity, running, busy.size - running),
                    style = MaterialTheme.typography.bodyMedium, color = colors.onSurfaceVariant)
                ThetaLinearProgress(progress = { (rows.size - busy.size).toFloat() / rows.size }, modifier = Modifier.fillMaxWidth())
            }
            LazyColumn(Modifier.fillMaxWidth().weight(1f, fill = false),
                verticalArrangement = Arrangement.spacedBy(10.dp), contentPadding = PaddingValues(bottom = 14.dp)) {
                if (current.isEmpty() && older.isEmpty()) item {
                    Text(strings.get(if (receipts == null) R.string.subagents_pending else R.string.subagents_board_empty))
                }
                current.entries.toList().asReversed().sortedByDescending { batch -> batch.value.any { it.active } }
                    .forEach { (call, tasks) ->
                        item(key = "batch:$call") {
                            Text(strings.get(R.string.subagents_group, call.take(8), tasks.count { !it.active }, tasks.size),
                                style = MaterialTheme.typography.titleSmall)
                        }
                        itemsIndexed(tasks, key = { index, _ -> "task:$call:$index" }) { index, row ->
                            var stopFailed by remember { mutableStateOf(false) }
                            SubagentTaskRow(index + 1, row, reports.stop?.let { cancel ->
                                { stopFailed = !cancel(session, call, index) }
                            }, resume?.takeUnless { busy.any { it.childId == row.childId } })
                            if (row.active && stopFailed) Text(strings.get(R.string.subagents_stop_failed),
                                style = MaterialTheme.typography.bodySmall, color = colors.error)
                        }
                    }
                if (older.isNotEmpty()) item { Text(strings.get(R.string.subagents_history), style = MaterialTheme.typography.titleMedium) }
                older.forEach { receipt ->
                    val call = receipt.callId
                    item(key = "receipt:$call") {
                        ThetaTextButton({ selected = if (selected == call) null else call }) {
                            Text(strings.get(R.string.subagents_receipt, call.take(8)))
                            ThetaExpandChevron(selected == call)
                        }
                    }
                    if (record?.callId == call) {
                        if (history.isNullOrEmpty()) item {
                            Text(strings.get(if (history == null) R.string.subagents_pending else R.string.subagents_unavailable))
                        } else itemsIndexed(history, key = { index, _ -> "saved:$call:$index" }) { index, row ->
                            SubagentTaskRow(index + 1, row, null, resume?.takeUnless { busy.any { it.childId == row.childId } })
                        }
                    }
                }
            }
        }
    }
}
