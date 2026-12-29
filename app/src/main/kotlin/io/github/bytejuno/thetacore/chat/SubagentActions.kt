package io.github.bytejuno.thetacore.chat

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import io.github.bytejuno.thetacore.R
import io.github.bytejuno.thetacore.subagent.Subtask
import io.github.bytejuno.thetacore.ui.theme.*
import io.github.bytejuno.thetacore.uiStrings
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map

internal data class BoardCounts(val total: Int = 0, val active: Int = 0) {
    @Composable
    fun description() = uiStrings().get(R.string.subagents_board_count, total, active)
}

// Subscribe only to this conversation. Changes in task output do not redraw the toolbar.
@Composable
internal fun rememberBoardCounts(session: String?, reports: SubagentReports?): BoardCounts {
    val board = reports?.board ?: return BoardCounts()
    if (session == null) return BoardCounts()
    return key(session, reports) {
        remember {
            board(session).map { batches ->
                BoardCounts(batches.values.sumOf { it.size }, batches.values.sumOf { it.count(Subtask::active) })
            }.distinctUntilChanged()
        }.collectAsState(BoardCounts()).value
    }
}

@Composable
internal fun DelegationDraft(append: (String) -> Boolean, back: () -> Unit) {
    val strings = uiStrings()
    var task by remember { mutableStateOf("") }
    var parallel by remember { mutableStateOf(false) }
    var readonly by remember { mutableStateOf(false) }
    var fork by remember { mutableStateOf(false) }
    var failed by remember { mutableStateOf(false) }
    Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(strings.get(R.string.subagents_delegate), Modifier.weight(1f), style = MaterialTheme.typography.titleLarge)
            ThetaTextButton(back) { Text(strings.get(R.string.back)) }
        }
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            ThetaFilterChip(!parallel, { parallel = false }, strings.get(R.string.subagents_single))
            ThetaFilterChip(parallel, { parallel = true }, strings.get(R.string.subagents_split))
        }
        ThetaTextField(task, { task = it; failed = false }, Modifier.fillMaxWidth(), minLines = 3, maxLines = 6,
            placeholder = { Text(strings.get(if (parallel) R.string.subagents_split_hint else R.string.subagents_single_hint)) })
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            ThetaFilterChip(readonly, { readonly = !readonly; failed = false }, strings.get(R.string.delegate_readonly))
            ThetaFilterChip(fork, { fork = !fork; failed = false }, strings.get(R.string.delegate_fork))
        }
        if (readonly) Text(strings.get(R.string.delegate_readonly_hint), style = MaterialTheme.typography.bodySmall)
        if (fork) Text(strings.get(R.string.delegate_fork_hint), style = MaterialTheme.typography.bodySmall)
        Text(strings.get(R.string.subagents_review), style = MaterialTheme.typography.bodySmall)
        ThetaTextButton(onClick = {
            val template = if (parallel) R.string.subagents_split_prompt else R.string.subagents_single_prompt
            val instructions = buildList {
                if (readonly) add(strings.get(R.string.delegate_readonly_request))
                add(strings.get(if (fork) R.string.delegate_fork_request else R.string.delegate_private_request))
                add(strings.get(template, task.trim()))
            }
            failed = !append(instructions.joinToString('\n'.toString()))
        }, enabled = task.isNotBlank()) { Text(strings.get(R.string.subagents_add)) }
        if (failed) Text(strings.get(R.string.subagents_draft_failed), color = MaterialTheme.colorScheme.error)
    }
}
