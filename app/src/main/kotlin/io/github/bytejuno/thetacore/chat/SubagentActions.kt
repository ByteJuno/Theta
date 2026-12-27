package io.github.bytejuno.thetacore.chat

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.unit.dp
import io.github.bytejuno.thetacore.R
import io.github.bytejuno.thetacore.subagent.Subtask
import io.github.bytejuno.thetacore.ui.theme.*
import io.github.bytejuno.thetacore.uiStrings
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map

// Count current and recent tasks, not historical receipts or other chats. Do not redraw on every pulse.
@Composable
internal fun SubagentBoardButton(session: String?, reports: SubagentReports?, open: () -> Unit) {
    val board = reports?.board ?: return
    if (session == null) return
    key(session, reports) {
        val counts by remember {
            board(session).map { batches ->
                batches.values.sumOf { it.size } to batches.values.sumOf { it.count(Subtask::active) }
            }.distinctUntilChanged()
        }.collectAsState(0 to 0)
        val (total, active) = counts
        val strings = uiStrings()
        val label = if (total == 0) strings.get(R.string.subagents_board)
            else strings.get(R.string.subagents_board_count, total, active)
        val colors = MaterialTheme.colorScheme
        ThetaIconButton(onClick = open) {
            Box(Modifier.size(36.dp).clearAndSetSemantics { contentDescription = label }, contentAlignment = Alignment.Center) {
                Icon(painterResource(R.drawable.ic_theta_agent), null, Modifier.size(22.dp))
                if (total > 0) Text(if (total > 99) strings.get(R.string.subagents_many) else total.toString(),
                    Modifier.align(Alignment.TopEnd).background(if (active > 0) colors.primary else colors.surfaceVariant, CircleShape)
                        .padding(horizontal = 4.dp), maxLines = 1, style = MaterialTheme.typography.labelSmall,
                    color = if (active > 0) colors.onPrimary else colors.onSurfaceVariant)
                if (active > 0) Box(Modifier.align(Alignment.BottomEnd).size(7.dp).background(colors.primary, CircleShape))
            }
        }
    }
}

@Composable
internal fun DelegationDraft(append: (String) -> Boolean, back: () -> Unit) {
    val strings = uiStrings()
    var task by remember { mutableStateOf("") }
    var parallel by remember { mutableStateOf(false) }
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
        Text(strings.get(R.string.subagents_review), style = MaterialTheme.typography.bodySmall)
        ThetaTextButton(onClick = {
            val template = if (parallel) R.string.subagents_split_prompt else R.string.subagents_single_prompt
            failed = !append(strings.get(template, task.trim()))
        }, enabled = task.isNotBlank()) { Text(strings.get(R.string.subagents_add)) }
        if (failed) Text(strings.get(R.string.subagents_draft_failed), color = MaterialTheme.colorScheme.error)
    }
}
