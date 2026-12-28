package io.github.bytejuno.thetacore.chat

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import io.github.bytejuno.thetacore.R
import io.github.bytejuno.thetacore.agent.run.GoalItem
import io.github.bytejuno.thetacore.agent.run.GoalPlan
import io.github.bytejuno.thetacore.agent.run.GoalPhase
import io.github.bytejuno.thetacore.ui.theme.ThetaTextButton
import io.github.bytejuno.thetacore.ui.theme.ThetaExpandChevron
import io.github.bytejuno.thetacore.ui.theme.ThetaCheckbox
import io.github.bytejuno.thetacore.ui.theme.ThetaLinearProgress
import io.github.bytejuno.thetacore.uiStrings

/** Show actual checklist progress. A draft is not a command and must not interrupt a tool. */
@Composable
internal fun InspectorGoalPlan(state: ChatState, append: ((String) -> Boolean)?, onDraft: () -> Unit) {
    val goal = state.chatGoal ?: return
    val plan = goal.plan
    val leaves = GoalPlan.leaves(plan)
    if (leaves.isEmpty()) return
    val strings = uiStrings()
    var expanded by remember(state.sessionId, plan) { mutableStateOf(false) }
    var failed by remember(state.sessionId, state.executionId, plan) { mutableStateOf(false) }
    val done = leaves.count { it.done }
    val next = leaves.firstOrNull { !it.done }
    Column(Modifier.fillMaxWidth().padding(horizontal = 12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        ThetaTextButton(onClick = { expanded = !expanded }, modifier = Modifier.fillMaxWidth()) {
            Text(strings.get(R.string.goal_plan_count, done, leaves.size), Modifier.weight(1f))
            ThetaExpandChevron(expanded)
        }
        ThetaLinearProgress(Modifier.fillMaxWidth(), progress = { done.toFloat() / leaves.size })
        if (expanded) GoalTree(plan, editable = false, showHeader = false) {}
        else if (next != null) Text(strings.get(R.string.goal_plan_next, next.title), style = MaterialTheme.typography.bodyMedium)
        if (next != null && append != null && goal.phase == GoalPhase.ACTIVE && state.acceptsTaskSupplement(state.executionId)) {
            val prefix = strings.get(R.string.goal_plan_note, next.title)
            ThetaTextButton(onClick = { if (append(prefix)) onDraft() else failed = true }) {
                Text(strings.get(R.string.goal_plan_draft))
            }
            Text(strings.get(if (failed) R.string.queue_recall_failed else R.string.goal_plan_draft_hint),
                style = MaterialTheme.typography.bodySmall, color = if (failed) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

@Composable
internal fun GoalTree(plan: List<GoalItem>, editable: Boolean, showHeader: Boolean = true, toggle: (Int) -> Unit) {
    val leaves = GoalPlan.leaves(plan)
    if (leaves.isEmpty()) return
    val done = leaves.count { it.done }
    Column(Modifier.fillMaxWidth()) {
        if (showHeader) {
            Text(uiStrings().get(R.string.goal_plan_count, done, leaves.size), style = MaterialTheme.typography.titleSmall)
            ThetaLinearProgress(Modifier.fillMaxWidth().padding(vertical = 8.dp), progress = { done.toFloat() / leaves.size })
        }
        plan.forEachIndexed { index, item ->
            Row(Modifier.fillMaxWidth().padding(start = if (item.child) 24.dp else 0.dp)
                .toggleable(value = item.done, enabled = editable, role = Role.Checkbox) { toggle(index) }
                .heightIn(min = 48.dp), verticalAlignment = Alignment.CenterVertically) {
                ThetaCheckbox(checked = item.done, onCheckedChange = null, enabled = editable)
                Text(item.title, Modifier.weight(1f).padding(start = 8.dp),
                    style = if (item.child) MaterialTheme.typography.bodyMedium else MaterialTheme.typography.titleSmall,
                    color = if (item.done) MaterialTheme.colorScheme.onSurfaceVariant else MaterialTheme.colorScheme.onSurface)
            }
        }
    }
}
