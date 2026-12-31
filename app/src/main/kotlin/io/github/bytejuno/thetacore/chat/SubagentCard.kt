package io.github.bytejuno.thetacore.chat

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import io.github.bytejuno.thetacore.R
import io.github.bytejuno.thetacore.agent.ledger.InvocationRecord
import io.github.bytejuno.thetacore.agent.ledger.Status
import io.github.bytejuno.thetacore.settings.SettingsCard
import io.github.bytejuno.thetacore.settings.SettingsCardDivider
import io.github.bytejuno.thetacore.subagent.*
import io.github.bytejuno.thetacore.ui.theme.*
import io.github.bytejuno.thetacore.uiStrings

@Composable
internal fun SubagentCard(title: String, record: InvocationRecord, elapsed: String?, reports: SubagentReports) {
    val session = record.input.sessionId
    val running = record.state == Status.RUNNING
    val strings = uiStrings()
    val colors = MaterialTheme.colorScheme
    var open by rememberSaveable(session, record.callId) { mutableStateOf(false) }
    val background = remember(record.executionArgs, record.input.argsJson) { record.isBackgroundDelegation() }
    val live = if (running || background || (open && !record.hasSubagentReceipt(session))) {
        remember(session, record.callId, reports) { reports.live(session, record.callId) }
            .collectAsState(emptyList()).value
    } else emptyList()
    val label = if (live.isNotEmpty()) strings.get(R.string.subagents_batch, live.count { !it.active }, live.size)
        else strings.get(toolState(record))
    if (!running && live.isEmpty()) {
        Row(
            Modifier.fillMaxWidth().clickable(role = Role.Button) { open = true }
                .heightIn(min = TimelineRowHeight).padding(vertical = 2.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Text(title, style = MaterialTheme.typography.titleSmall, maxLines = 1, softWrap = false,
                overflow = TextOverflow.Ellipsis)
            Text(label, Modifier.weight(1f), style = MaterialTheme.typography.bodySmall,
                color = colors.onSurfaceVariant, maxLines = 1, softWrap = false,
                overflow = TextOverflow.Ellipsis)
            if (elapsed != null) Text(elapsed, style = MaterialTheme.typography.labelSmall, color = colors.onSurfaceVariant)
            ThetaExpandChevron(false, Modifier.padding(end = 4.dp).size(13.dp))
        }
    } else {
        Column(Modifier.fillMaxWidth().clickable(role = Role.Button) { open = true }.heightIn(min = 48.dp)
            .padding(vertical = 8.dp), verticalArrangement = Arrangement.spacedBy(5.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(title, Modifier.weight(1f), style = MaterialTheme.typography.titleSmall,
                    maxLines = 1, softWrap = false, overflow = TextOverflow.Ellipsis)
                if (elapsed != null) Text(elapsed, style = MaterialTheme.typography.labelSmall, color = colors.onSurfaceVariant)
                ThetaExpandChevron(false)
            }
            Text(label, style = MaterialTheme.typography.bodySmall, maxLines = 1, softWrap = false,
                overflow = TextOverflow.Ellipsis, color = if (running) colors.primary else colors.onSurfaceVariant)
            if (live.isNotEmpty()) BatchBar(live)
        }
    }
    if (open) {
        // Older chats can contain many calls. Read only the opened receipt.
        val history by produceState<List<Subtask>?>(null, record.callId, record.revision) {
            if (!running) value = subagentHistory(session, record, reports.read)
        }
        val rows = if (live.isNotEmpty()) live else history.orEmpty()
        SubagentSheet(rows, rows.isEmpty() && (running || history == null), record.result?.text.orEmpty(),
            record.executionArgs ?: record.input.argsJson, close = { open = false },
            stop = reports.stop?.let { cancel -> { index -> cancel(session, record.callId, index); Unit } })
    }
}

@Composable
private fun BatchBar(rows: List<Subtask>) {
    ThetaLinearProgress(progress = { rows.count { !it.active }.toFloat() / rows.size }, modifier = Modifier.fillMaxWidth())
}

private enum class TaskFilter { ALL, ACTIVE, ISSUES }

// A conservative proxy for overflow in the five-line preview, without measuring offscreen rows.
private const val LongTaskResultChars = 512

private fun Subtask.matchesTaskQuery(term: String): Boolean =
    term.isEmpty() || prompt.contains(term, ignoreCase = true) ||
        model?.contains(term, ignoreCase = true) == true || reason.contains(term, ignoreCase = true) ||
        output.contains(term, ignoreCase = true)

@Composable
internal fun SubagentSheet(rows: List<Subtask>, loading: Boolean, raw: String, args: String, close: () -> Unit, stop: ((Int) -> Unit)? = null) {
    val strings = uiStrings()
    val colors = MaterialTheme.colorScheme
    var query by rememberSaveable { mutableStateOf(String()) }
    var selected by rememberSaveable { mutableStateOf(TaskFilter.ALL) }
    val list = rememberLazyListState()
    val active = rows.count { it.active }
    val issues = rows.count { it.problem }
    val filter = when {
        selected == TaskFilter.ACTIVE && active == 0 -> TaskFilter.ALL
        selected == TaskFilter.ISSUES && issues == 0 -> TaskFilter.ALL
        else -> selected
    }
    val visible = remember(rows, filter, query) {
        val term = query.trim()
        rows.indices.filter { index ->
            val row = rows[index]
            val show = when (filter) {
                TaskFilter.ACTIVE -> row.active
                TaskFilter.ISSUES -> row.problem
                TaskFilter.ALL -> true
            }
            show && row.matchesTaskQuery(term)
        }
    }
    fun choose(value: TaskFilter) { selected = value; list.requestScrollToItem(0) }
    ThetaBottomSheet(close, skipPartiallyExpanded = true) {
        Column(Modifier.fillMaxWidth().navigationBarsPadding(),
            verticalArrangement = Arrangement.spacedBy(8.dp)) {
            ThetaSheetHeader(strings.get(R.string.subagents_inspector), close)
            if (rows.isNotEmpty()) {
                Text(strings.get(R.string.subagents_batch, rows.size - active, rows.size),
                    style = MaterialTheme.typography.bodyMedium, color = colors.onSurfaceVariant)
                BatchBar(rows)
            }
            // Keep the clear action available if a live batch shrinks during a search.
            val searchable = query.isNotEmpty() || rows.size > 5 ||
                (rows.size > 1 && rows.any { it.output.length >= LongTaskResultChars })
            if (searchable) ThetaSearchField(
                query = query,
                onQueryChange = { query = it; list.requestScrollToItem(0) },
                placeholder = strings.get(R.string.subagents_find),
                modifier = Modifier.fillMaxWidth(),
                onClear = { query = String(); list.requestScrollToItem(0) },
            )
            LazyColumn(Modifier.fillMaxWidth().weight(1f, fill = false), state = list,
                verticalArrangement = Arrangement.spacedBy(10.dp), contentPadding = PaddingValues(bottom = 14.dp)) {
                if (rows.size > 1 && (active > 0 || issues > 0)) item {
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        ThetaFilterChip(filter == TaskFilter.ALL, { choose(TaskFilter.ALL) }, strings.get(R.string.subagents_all, rows.size))
                        if (active > 0) ThetaFilterChip(filter == TaskFilter.ACTIVE, { choose(TaskFilter.ACTIVE) },
                            strings.get(R.string.subagents_active, active))
                        if (issues > 0) ThetaFilterChip(filter == TaskFilter.ISSUES, { choose(TaskFilter.ISSUES) },
                            strings.get(R.string.subagents_issues, issues))
                    }
                }
                if (loading) item { Text(strings.get(R.string.subagents_pending)) }
                if (!loading && rows.isNotEmpty() && visible.isEmpty()) item { Text(strings.get(R.string.subagents_empty_results)) }
                items(visible, key = { it }) { index ->
                    SubagentTaskRow(index + 1, rows[index], stop?.let { cancel -> { cancel(index) } })
                }
                if (!loading && raw.isNotBlank()) item {
                    var details by rememberSaveable { mutableStateOf(false) }
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        if (rows.isNotEmpty()) Row(Modifier.fillMaxWidth().timelineToggle(details) { details = !details }
                            .heightIn(min = 48.dp), verticalAlignment = Alignment.CenterVertically) {
                            Text(strings.get(R.string.subagents_raw), Modifier.weight(1f), style = MaterialTheme.typography.labelLarge)
                            ThetaExpandChevron(details)
                        }
                        if (details || rows.isEmpty()) {
                            Text(strings.get(R.string.chat_result), style = MaterialTheme.typography.titleSmall)
                            ToolRawDetail(raw)
                            Text(strings.get(R.string.chat_arguments), style = MaterialTheme.typography.titleSmall)
                            ToolRawDetail(args, arguments = true)
                        }
                    }
                }
            }
        }
    }
}

@Composable
internal fun SubagentTaskRow(number: Int, row: Subtask, stop: (() -> Unit)?,
    appendDraft: ((String) -> Boolean)? = null, inspect: ((String) -> Unit)? = null,
    sendNote: ((String) -> Boolean)? = null, lesson: TaskLessonTarget? = null) {
    val strings = uiStrings()
    val colors = MaterialTheme.colorScheme
    val status = when (row.stage) {
        TaskStage.RUNNING -> R.string.chat_tool_running
        TaskStage.QUEUED -> R.string.subagents_queue
        TaskStage.COMPLETED -> R.string.chat_tool_complete
        TaskStage.CANCELLED -> R.string.subagents_cancelled
        TaskStage.PAUSED -> R.string.subagents_paused
        TaskStage.FAILED -> if (row.blockedBy != null) R.string.subagent_not_started else R.string.subagents_failure
    }
    val tint = when {
        row.blockedBy != null -> colors.onSurfaceVariant
        row.problem -> colors.error
        row.stage == TaskStage.QUEUED -> colors.onSurfaceVariant
        row.active -> colors.primary
        else -> colors.secondary
    }
    val summary = buildList {
        row.readonly?.let { add(strings.get(if (it) R.string.delegate_readonly_applied else R.string.delegate_normal_applied)) }
        row.inheritedTurns?.let { add(strings.get(R.string.delegate_turns, it)) }
        row.model?.takeIf { it.isNotBlank() }?.let { add(it) }
        if (row.steps > 0) add(if (row.active && row.limit != null) strings.get(R.string.subagents_budget, row.steps, row.limit)
            else strings.get(R.string.subagents_step, row.steps))
        if (row.tools > 0) add(strings.get(R.string.subagents_calls, row.tools))
        if (row.elapsedMs > 0) add(strings.get(R.string.subagents_elapsed_seconds, row.elapsedMs / 1000))
        row.tokens?.let { add(strings.get(R.string.subagents_tokens, it)) }
    }
    SettingsCard {
        Column(Modifier.fillMaxWidth().padding(14.dp), verticalArrangement = Arrangement.spacedBy(7.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(strings.get(R.string.subagents_number, number), Modifier.weight(1f), style = MaterialTheme.typography.labelLarge)
                Surface(shape = CircleShape, color = tint.copy(alpha = 0.10f), contentColor = tint) {
                    val waiting = row.waitingForTask?.takeIf { row.stage == TaskStage.QUEUED }
                    Text(if (waiting == null) strings.get(status) else strings.get(R.string.subagent_waiting_for_task, waiting),
                        Modifier.padding(horizontal = 10.dp, vertical = 4.dp), style = MaterialTheme.typography.labelMedium)
                }
            }
            if (row.promptTruncated) Text(strings.get(R.string.subagent_prompt_preview),
                style = MaterialTheme.typography.labelMedium, color = colors.onSurfaceVariant)
            val description = row.receiptPrompt ?: row.prompt
            if (description.isNotBlank()) SelectionContainer {
                Text(description, style = MaterialTheme.typography.bodyLarge,
                    maxLines = if (inspect == null && row.childId.isNotBlank()) Int.MAX_VALUE else 4, overflow = TextOverflow.Ellipsis)
            }
            if (summary.isNotEmpty()) FlowRow(horizontalArrangement = Arrangement.spacedBy(12.dp),
                verticalArrangement = Arrangement.spacedBy(3.dp)) {
                summary.forEach { field ->
                    Text(field, style = MaterialTheme.typography.bodySmall, color = colors.onSurfaceVariant)
                }
            }
            row.currentTool?.let { tool ->
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    Box(Modifier.size(6.dp).background(tint, CircleShape))
                    Text(builtinTitleForKey(tool)?.let { strings.get(it) } ?: tool,
                        style = MaterialTheme.typography.labelMedium, color = colors.onSurfaceVariant,
                        maxLines = 2, overflow = TextOverflow.Ellipsis)
                }
            }
            if (row.problem && row.reasonTruncated) {
                Text(strings.get(R.string.subagent_reason_preview), style = MaterialTheme.typography.labelMedium,
                    color = colors.onSurfaceVariant)
            }
            if (row.blockedBy != null) {
                val explanation = when (row.blockedBy.status) {
                    io.github.bytejuno.thetacore.sdk.SubagentStatus.PAUSED -> R.string.subagent_dependency_paused
                    io.github.bytejuno.thetacore.sdk.SubagentStatus.CANCELLED -> R.string.subagent_dependency_cancelled
                    else -> R.string.subagent_dependency_failed
                }
                Text(strings.get(explanation, row.blockedBy.number), style = MaterialTheme.typography.bodyMedium,
                    color = colors.onSurfaceVariant)
            } else if (row.problem && row.reason.isNotBlank()) SelectionContainer {
                Text(row.reason, style = MaterialTheme.typography.bodyMedium, color = colors.onSurface)
            }
            if (row.outputTruncated || row.output.isNotBlank()) {
                SettingsCardDivider(0.dp)
                SubagentResultBody(row.output, row.outputTruncated)
                if (lesson != null && row.canExtractLesson()) TaskLessonAction(number, row, lesson)
            }
            if (row.childId.isNotBlank()) {
                if (inspect != null) {
                    ThetaTextButton({ inspect(row.childId) }, modifier = Modifier.fillMaxWidth(), contentColor = colors.onSurface) {
                        Column(Modifier.weight(1f)) {
                            Text(strings.get(R.string.subagents_child_tasks))
                            Text(strings.get(R.string.subagents_child_id, row.childId), maxLines = 1,
                                overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.labelSmall, color = colors.onSurfaceVariant)
                        }
                        ThetaRowArrow()
                    }
                } else SelectionContainer {
                    Text(strings.get(R.string.subagents_child_id, row.childId),
                        style = MaterialTheme.typography.labelSmall, color = colors.onSurfaceVariant)
                }
            }
            key(number, row.prompt) { TaskControls(row, sendNote, stop?.takeIf { row.active }) }
            if (appendDraft != null && row.canDraftContinuation()) {
                var failed by remember(row.childId) { mutableStateOf(false) }
                var followUp by rememberSaveable(row.childId, inspect == null) { mutableStateOf("") }
                if (inspect == null) ThetaTextField(followUp, { followUp = it; failed = false },
                    Modifier.fillMaxWidth(), maxLines = 5, placeholder = { Text(strings.get(R.string.subagents_follow_up)) })
                ThetaTonalButton(modifier = Modifier.fillMaxWidth(), onClick = {
                    val resume = strings.get(R.string.subagents_resume_prompt, row.childId)
                    val prompt = if (row.readonly == true) strings.get(R.string.delegate_readonly_request) + '\n' + resume else resume
                    failed = !appendDraft(if (inspect != null || followUp.isBlank()) prompt else prompt + '\n' + followUp.trim())
                }) {
                    ThetaActionLabel(strings.get(R.string.subagents_resume_draft), R.drawable.ic_chat_edit)
                }
                if (failed) Text(strings.get(R.string.subagents_draft_failed),
                    style = MaterialTheme.typography.bodySmall, color = colors.error)
            }
        }
    }
}

@Composable
private fun TaskControls(row: Subtask, send: ((String) -> Boolean)?, stop: (() -> Unit)?) {
    val strings = uiStrings()
    val colors = MaterialTheme.colorScheme
    val queuedStatus = when (row.supplement) {
        null -> null
        SupplementState.INCLUDED -> R.string.child_note_included
        SupplementState.DISCARDED -> R.string.child_note_discarded
        SupplementState.QUEUED -> R.string.child_note_pending
        SupplementState.AVAILABLE -> null
    }
    val liveStatus = when (row.liveNote) {
        LiveNoteState.WAITING -> R.string.live_note_waiting
        LiveNoteState.SUBMITTED -> R.string.live_note_submitted
        LiveNoteState.DISCARDED -> R.string.live_note_discarded
        else -> null
    }
    for (status in listOfNotNull(queuedStatus, liveStatus)) {
        Text(strings.get(status), style = MaterialTheme.typography.bodySmall, color = colors.onSurfaceVariant)
    }
    val live = row.stage == TaskStage.RUNNING && row.liveNote == LiveNoteState.AVAILABLE
    val canSend = send != null && (live || row.stage == TaskStage.QUEUED && row.supplement == SupplementState.AVAILABLE)
    // The board keys rows by batch and task index. Never carry an unsent queue note into
    // a live model request: preserve it locally for copying until the user dismisses it.
    var editingStage by remember { mutableStateOf<TaskStage?>(null) }
    var note by remember { mutableStateOf("") }
    var attempted by remember { mutableStateOf<Boolean?>(null) }
    var retiredDraft by remember { mutableStateOf(false) }
    fun clearEditor() {
        editingStage = null
        note = ""
        attempted = null
        retiredDraft = false
    }
    val retired = editingStage != null && (retiredDraft || editingStage != row.stage || !canSend || attempted == false)
    if (retired && (attempted == true || note.isBlank())) {
        SideEffect { clearEditor() }
    } else if (retired) {
        SideEffect { retiredDraft = true }
        Text(strings.get(when {
            attempted != false -> R.string.child_note_unsent
            editingStage == TaskStage.RUNNING -> R.string.live_note_rejected
            else -> R.string.child_note_rejected
        }), style = MaterialTheme.typography.bodySmall,
            color = colors.onSurfaceVariant)
        ThetaTextField(note, {}, Modifier.fillMaxWidth(), readOnly = true, maxLines = 4)
        ThetaTextButton(onClick = ::clearEditor) { Text(strings.get(R.string.child_note_dismiss)) }
    } else if (editingStage != null && send != null) {
        val tooLong = note.length > SUBAGENT_NOTE_LIMIT
        Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(strings.get(if (live) R.string.live_note_hint else R.string.child_note_hint, SUBAGENT_NOTE_LIMIT),
                style = MaterialTheme.typography.bodySmall, color = colors.onSurfaceVariant)
            // Reject the send, not the edit: a rejected paste could leave an old draft sendable.
            ThetaTextField(note, { note = it }, Modifier.fillMaxWidth(),
                enabled = attempted == null, maxLines = 4, isError = tooLong)
            if (tooLong) Text(strings.get(R.string.child_note_too_long, note.length, SUBAGENT_NOTE_LIMIT),
                style = MaterialTheme.typography.bodySmall, color = colors.error)
            if (attempted == null) ThetaPairedActions(listOf(strings.get(R.string.cancel), strings.get(R.string.child_note_send))) { button ->
                ThetaTonalButton({ clearEditor() }, button) { Text(strings.get(R.string.cancel)) }
                ThetaPrimaryButton(onClick = {
                    if (!retiredDraft && editingStage == row.stage && attempted == null && note.length <= SUBAGENT_NOTE_LIMIT && note.isNotBlank()) {
                        attempted = send(note.trim())
                        if (attempted == true) note = ""
                    }
                }, modifier = button, enabled = !tooLong && note.isNotBlank()) {
                    Text(strings.get(R.string.child_note_send))
                }
            } else Text(strings.get(when {
                live -> R.string.live_note_waiting
                else -> R.string.child_note_pending
            }),
                style = MaterialTheme.typography.bodySmall, color = colors.onSurfaceVariant)
        }
    }
    val add = strings.get(if (live) R.string.live_note_open else R.string.child_note_open).takeIf { canSend && editingStage == null }
    val halt = strings.get(R.string.subagents_stop_one).takeIf { stop != null }
    if (add == null && halt == null) return
    val inset = PaddingValues(horizontal = 6.dp, vertical = 8.dp)
    ThetaPairedActions(listOfNotNull(add, halt), horizontalPadding = 19.dp,
        labelStyle = MaterialTheme.typography.titleSmall) { button ->
        if (add != null) ThetaTextButton({ editingStage = row.stage }, button, contentColor = colors.primary, contentPadding = inset) {
            ThetaActionLabel(add, R.drawable.ic_chat_edit)
        }
        if (stop != null) ThetaTextButton(stop, button, contentColor = colors.error, contentPadding = inset) {
            ThetaActionLabel(strings.get(R.string.subagents_stop_one), R.drawable.ic_chat_stop)
        }
    }
}
