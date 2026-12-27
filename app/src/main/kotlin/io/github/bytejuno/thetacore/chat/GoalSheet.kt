package io.github.bytejuno.thetacore.chat

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.clickable
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import io.github.bytejuno.thetacore.R
import io.github.bytejuno.thetacore.agent.run.ChatGoal
import io.github.bytejuno.thetacore.agent.run.GoalPhase
import io.github.bytejuno.thetacore.ui.theme.*
import io.github.bytejuno.thetacore.uiStrings

@Composable
internal fun ChatGoalStrip(state: ChatState, actions: ChatUiActions) {
    val goal = state.chatGoal ?: return
    val open = rememberGoalSheet(state, actions) ?: return
    val strings = uiStrings()
    val label = when {
        goal.phase == GoalPhase.COMPLETED -> R.string.goal_badge_done
        goal.phase == GoalPhase.PAUSED -> R.string.goal_badge_paused
        state.pending || state.recovery != null || state.toolInputs.isNotEmpty() -> R.string.goal_badge_blocked
        state.active -> R.string.goal_badge_running
        state.pendingWakeups.isNotEmpty() -> R.string.goal_badge_waiting
        else -> R.string.goal_title
    }
    Row(Modifier.fillMaxWidth().clickable(role = Role.Button, onClick = open).padding(horizontal = 8.dp, vertical = 8.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
        Text(strings.get(label), color = MaterialTheme.colorScheme.primary, style = MaterialTheme.typography.labelMedium)
        Text(goal.objective, Modifier.weight(1f), maxLines = 1, overflow = TextOverflow.Ellipsis,
            style = MaterialTheme.typography.bodySmall)
        ThetaExpandChevron(false)
    }
}

@Composable
internal fun rememberGoalSheet(state: ChatState, actions: ChatUiActions): (() -> Unit)? {
    val session = state.sessionId ?: return null
    val save = actions.saveGoal ?: return null
    var open by remember(session) { mutableStateOf(false) }
    if (open) key(session, state.chatGoal) {
        GoalSheet(state, save) { open = false }
    }
    return { open = true }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun GoalSheet(state: ChatState, save: (ChatGoal?) -> Unit, close: () -> Unit) {
    val strings = uiStrings()
    val goal = state.chatGoal
    var title by remember { mutableStateOf(goal?.objective.orEmpty()) }
    var criteria by remember { mutableStateOf(goal?.acceptance.orEmpty()) }
    var progress by remember { mutableStateOf(goal?.progress.orEmpty()) }
    var evidence by remember { mutableStateOf(goal?.evidence.orEmpty()) }
    var confirm by remember { mutableStateOf(false) }
    val editable = !state.active && !state.pending && !state.compacting && state.recovery == null && !state.loading
    val valid = editable && title.isNotBlank() && criteria.isNotBlank()
    fun commit(phase: GoalPhase) {
        save(ChatGoal(title.trim(), criteria.trim(), progress.trim(), evidence.trim(), phase))
        close()
    }
    ThetaBottomSheet(onDismissRequest = close, skipPartiallyExpanded = true) {
        Column(Modifier.fillMaxWidth().navigationBarsPadding().imePadding().verticalScroll(rememberScrollState())
            .padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Text(strings.get(R.string.goal_title), style = MaterialTheme.typography.titleLarge)
            Text(strings.get(when (goal?.phase) {
                null -> R.string.goal_new
                GoalPhase.ACTIVE -> R.string.goal_active
                GoalPhase.PAUSED -> R.string.goal_paused
                GoalPhase.COMPLETED -> R.string.goal_done
            }), color = MaterialTheme.colorScheme.primary)
            Text(strings.get(if (editable) R.string.goal_hint else R.string.goal_locked), style = MaterialTheme.typography.bodySmall)
            GoalField(R.string.goal_objective, title, editable) { title = it }
            GoalField(R.string.goal_criteria, criteria, editable) { criteria = it }
            GoalField(R.string.goal_progress, progress, editable) { progress = it }
            GoalField(R.string.goal_evidence, evidence, editable) { evidence = it }
            FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                ThetaPrimaryButton(onClick = { commit(GoalPhase.ACTIVE) }, enabled = valid) {
                    Text(strings.get(if (goal == null || goal.phase == GoalPhase.ACTIVE) R.string.goal_save else R.string.goal_resume))
                }
                if (goal?.phase == GoalPhase.ACTIVE) ThetaTextButton(onClick = { commit(GoalPhase.PAUSED) }, enabled = valid) {
                    Text(strings.get(R.string.goal_pause))
                }
                if (goal != null && goal.phase != GoalPhase.COMPLETED) ThetaTextButton(
                    onClick = { commit(GoalPhase.COMPLETED) }, enabled = valid && evidence.isNotBlank()) {
                    Text(strings.get(R.string.goal_finish))
                }
                if (goal != null) ThetaTextButton(onClick = { confirm = true }, enabled = editable) { Text(strings.get(R.string.goal_clear)) }
            }
            TaskTrailRows(state.taskTrail)
        }
    }
    if (confirm && editable) ThetaConfirmDialog(title = strings.get(R.string.goal_clear),
        message = strings.get(R.string.goal_clear_hint), confirmLabel = strings.get(R.string.goal_clear),
        dismissLabel = strings.get(R.string.cancel), destructive = true,
        onConfirm = { save(null); close() }, onDismiss = { confirm = false })
}

@Composable
private fun GoalField(label: Int, value: String, editable: Boolean, update: (String) -> Unit) {
    Text(uiStrings().get(label), style = MaterialTheme.typography.labelLarge)
    if (editable) ThetaTextField(value, { if (it.length <= 1024) update(it) }, Modifier.fillMaxWidth(), maxLines = 4)
    else Text(value, style = MaterialTheme.typography.bodyMedium)
}
