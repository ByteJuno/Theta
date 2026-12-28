package io.github.bytejuno.thetacore.chat

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import io.github.bytejuno.thetacore.R
import io.github.bytejuno.thetacore.ui.theme.*
import io.github.bytejuno.thetacore.uiStrings

@Composable
internal fun AgentPlanPanel(state: ChatState, append: ((String) -> Boolean)?, onDraft: () -> Unit) {
    val items = state.agentPlan?.items ?: return
    val leaves = items.indices.filter { items[it].child || items.getOrNull(it + 1)?.child != true }
    if (leaves.isEmpty()) return
    val strings = uiStrings()
    val colors = MaterialTheme.colorScheme
    val done = leaves.count { items[it].status == PlanStatus.COMPLETED }
    val skipped = leaves.count { items[it].status == PlanStatus.SKIPPED }
    val current = leaves.firstOrNull { items[it].status == PlanStatus.IN_PROGRESS }
        ?: leaves.firstOrNull { items[it].status == PlanStatus.BLOCKED }
        ?: leaves.firstOrNull { items[it].status == PlanStatus.PENDING }
    var expanded by remember(state.sessionId) { mutableStateOf(false) }
    var failed by remember(state.sessionId, state.executionId, items) { mutableStateOf<Int?>(null) }
    val draft = append?.takeIf { state.sessionId != null && state.acceptsTaskSupplement(state.executionId) }
    fun path(index: Int): String {
        val item = items[index]
        val parent = if (item.child) items.take(index).lastOrNull { !it.child } else null
        return if (parent == null) item.title else strings.get(R.string.agent_plan_path, parent.title, item.title)
    }
    Column(Modifier.fillMaxWidth().background(colors.surfaceContainerHigh, thetaShape(Corner.TILE))
        .padding(horizontal = 14.dp, vertical = 8.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Row(Modifier.fillMaxWidth().clip(thetaShape(Corner.CONTROL)).clickable(role = Role.Button) { expanded = !expanded }
            .heightIn(min = 48.dp), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text(strings.get(R.string.agent_plan_title), style = MaterialTheme.typography.titleSmall)
                Text(strings.get(R.string.agent_plan_counts, done, leaves.size, skipped),
                    style = MaterialTheme.typography.bodySmall, color = colors.onSurfaceVariant)
            }
            ThetaExpandChevron(expanded)
        }
        ThetaLinearProgress(Modifier.fillMaxWidth(), progress = { done.toFloat() / leaves.size })
        Text(strings.get(R.string.agent_plan_source), style = MaterialTheme.typography.bodySmall, color = colors.onSurfaceVariant)
        val visible = if (expanded) items.indices.toList() else listOfNotNull(current)
        for (index in visible) {
            val item = items[index]
            val label = when (item.status) {
                PlanStatus.PENDING -> R.string.agent_plan_pending
                PlanStatus.IN_PROGRESS -> R.string.agent_plan_running
                PlanStatus.COMPLETED -> R.string.agent_plan_completed
                PlanStatus.SKIPPED -> R.string.agent_plan_skipped
                PlanStatus.BLOCKED -> R.string.agent_plan_blocked
            }
            val target = path(index)
            Column(Modifier.fillMaxWidth().padding(start = if (expanded && item.child) 16.dp else 0.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text(strings.get(label), style = MaterialTheme.typography.labelMedium,
                            color = if (item.status == PlanStatus.IN_PROGRESS) colors.primary else colors.onSurfaceVariant)
                        Text(if (expanded) item.title else target, style = MaterialTheme.typography.bodyMedium,
                            maxLines = if (expanded) Int.MAX_VALUE else 2, overflow = TextOverflow.Ellipsis)
                    }
                    if (draft != null) ThetaIconButton(onClick = {
                        if (draft(strings.get(R.string.agent_plan_prefix, index + 1, target))) onDraft() else failed = index
                    }) {
                        Icon(painterResource(R.drawable.ic_chat_edit), strings.get(R.string.agent_plan_draft, index + 1, target),
                            Modifier.size(18.dp), tint = colors.primary)
                    }
                }
                if (expanded && item.note.isNotBlank()) SelectionContainer {
                    Text(strings.get(R.string.agent_plan_note, item.note), style = MaterialTheme.typography.bodySmall,
                        color = colors.onSurfaceVariant)
                }
                if (draft != null && failed == index) Text(strings.get(R.string.queue_recall_failed),
                    style = MaterialTheme.typography.bodySmall, color = colors.error)
            }
        }
        if (draft != null && visible.isNotEmpty()) Text(strings.get(R.string.goal_plan_draft_hint),
            style = MaterialTheme.typography.bodySmall, color = colors.onSurfaceVariant)
    }
}
