package io.github.bytejuno.thetacore.chat

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.clickable
import androidx.compose.foundation.background
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.ui.draw.clip
import androidx.compose.ui.Alignment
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
import io.github.bytejuno.thetacore.agent.run.GoalCheckpoint
import io.github.bytejuno.thetacore.agent.run.GoalItem
import io.github.bytejuno.thetacore.agent.run.GoalPhase
import io.github.bytejuno.thetacore.agent.run.GoalPlan
import io.github.bytejuno.thetacore.chat.markdown.MarkdownDocument
import io.github.bytejuno.thetacore.ui.theme.*
import io.github.bytejuno.thetacore.uiStrings

@Composable
internal fun ReplyChecklist(state: ChatState, documents: Map<Int, MarkdownDocument>, save: (ChatGoal?) -> Unit) {
    if (!state.canImportChecklist()) return
    val goal = state.chatGoal
    val plan = remember(documents, goal) { replyChecklist(documents, goal?.plan.orEmpty()) } ?: return
    var open by remember(state.sessionId, goal, plan) { mutableStateOf(false) }
    val added = plan.size - goal?.plan.orEmpty().size
    ThetaFilterChip(false, { open = true }, uiStrings().get(R.string.reply_task_import, added))
    if (open) GoalSheet(state, save, runGoal = null, stop = {}, importedPlan = plan) { open = false }
}

@Composable
internal fun ChatGoalStrip(state: ChatState, actions: ChatUiActions) {
    val goal = state.chatGoal ?: return
    val open = rememberGoalSheet(state, actions) ?: return
    val strings = uiStrings()
    val label = when {
        state.interruptedGoal != null -> R.string.goal_interrupted
        goal.phase == GoalPhase.COMPLETED -> R.string.goal_badge_done
        goal.reviewCandidate.isNotBlank() -> R.string.goal_review
        goal.phase == GoalPhase.PAUSED -> R.string.goal_badge_paused
        state.pending || state.recovery != null || state.toolInputs.isNotEmpty() -> R.string.goal_badge_blocked
        state.active -> R.string.goal_badge_running
        state.pendingWakeups.isNotEmpty() -> R.string.goal_badge_waiting
        else -> R.string.goal_title
    }
    val colors = MaterialTheme.colorScheme
    val accent = if (label == R.string.goal_badge_blocked) colors.error else colors.primary
    Row(Modifier.fillMaxWidth().padding(vertical = 3.dp).clip(thetaShape(Corner.TILE))
        .background(accent.copy(alpha = 0.08f)).clickable(role = Role.Button, onClick = open)
        .heightIn(min = 48.dp).padding(horizontal = 12.dp, vertical = 6.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.size(7.dp).background(accent, CircleShape))
        Text(state.goalRound?.let { strings.get(R.string.goal_round, it) } ?: strings.get(label),
            color = accent, style = MaterialTheme.typography.labelMedium, maxLines = 1)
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
    if (open) key(session, state.chatGoal, state.interruptedGoal) {
        GoalSheet(state, save, actions.runGoal, actions.stop, actions.resolveGoal) { open = false }
    }
    return { open = true }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun GoalSheet(state: ChatState, save: (ChatGoal?) -> Unit, runGoal: ((ChatGoal) -> Unit)?, stop: () -> Unit,
    resolve: ((GoalCheckpoint, Boolean) -> Unit)? = null, importedPlan: List<GoalItem>? = null, close: () -> Unit) {
    val strings = uiStrings()
    val goal = state.chatGoal
    var title by remember { mutableStateOf(goal?.objective.orEmpty()) }
    var criteria by remember { mutableStateOf(goal?.acceptance.orEmpty()) }
    var progress by remember { mutableStateOf(goal?.progress.orEmpty()) }
    var evidence by remember { mutableStateOf(goal?.evidence.orEmpty()) }
    var outline by remember { mutableStateOf(GoalPlan.render(importedPlan ?: goal?.plan.orEmpty())) }
    val plan = remember(outline) { GoalPlan.parse(outline) }
    var confirm by remember { mutableStateOf(false) }
    var confirmRun by remember { mutableStateOf(false) }
    var editing by remember { mutableStateOf(goal == null || importedPlan != null) }
    var details by remember { mutableStateOf(false) }
    val colors = MaterialTheme.colorScheme
    val review = goal?.reviewCandidate?.isNotBlank() == true
    val round = state.goalRound
    val interrupted = state.interruptedGoal
    val editable = !state.active && !state.pending && !state.compacting && state.recovery == null && !state.loading
    val valid = editable && title.isNotBlank() && criteria.isNotBlank() && plan != null
    val verified = valid && evidence.isNotBlank() && plan?.all { it.done } == true
    fun commit(phase: GoalPhase) {
        save(ChatGoal(title.trim(), criteria.trim(), progress.trim(), evidence.trim(), phase, plan = requireNotNull(plan)))
        close()
    }
    ThetaBottomSheet(onDismissRequest = close, skipPartiallyExpanded = true) {
        val showSave = editable && interrupted == null && editing
        Column(
            Modifier.fillMaxWidth().weight(1f, fill = false)
                .then(if (showSave) Modifier else Modifier.navigationBarsPadding())
                .verticalScroll(rememberScrollState()).padding(vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(strings.get(R.string.goal_title), Modifier.weight(1f), style = MaterialTheme.typography.titleLarge)
                ThetaTextButton(onClick = close) { Text(strings.get(R.string.chat_close)) }
            }
            Column(Modifier.fillMaxWidth().background(colors.primaryContainer.copy(alpha = 0.42f), thetaShape(Corner.CARD))
                .padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(when {
                    interrupted != null -> strings.get(R.string.goal_interrupted)
                    round != null -> strings.get(R.string.goal_round, round)
                    review -> strings.get(R.string.goal_review)
                    else -> strings.get(when (goal?.phase) {
                        null -> R.string.goal_new
                        GoalPhase.ACTIVE -> R.string.goal_active
                        GoalPhase.PAUSED -> R.string.goal_paused
                        GoalPhase.COMPLETED -> R.string.goal_done
                    })
                }, style = MaterialTheme.typography.labelLarge, color = colors.primary)
                if (round != null) Row(horizontalArrangement = Arrangement.spacedBy(5.dp)) {
                    repeat(4) { index ->
                        Box(Modifier.weight(1f).height(5.dp).background(
                            if (index < round) colors.primary else colors.primary.copy(alpha = 0.16f), CircleShape))
                    }
                }
                if (goal != null && !editing) {
                    Text(title, style = MaterialTheme.typography.titleMedium)
                    GoalField(R.string.goal_criteria, criteria, false) {}
                } else Text(strings.get(R.string.goal_hint), style = MaterialTheme.typography.bodySmall)
                if (importedPlan != null) Text(strings.get(R.string.reply_task_review),
                    style = MaterialTheme.typography.bodyMedium, color = colors.primary)
            }
            if (!editing && plan != null && plan.isNotEmpty()) GoalTree(plan, editable && interrupted == null &&
                !review && goal?.phase == GoalPhase.ACTIVE) { index ->
                outline = GoalPlan.render(GoalPlan.toggle(plan, index))
                editing = true
            }
            if (interrupted != null) {
                Column(Modifier.fillMaxWidth().background(colors.surfaceContainerHigh, thetaShape(Corner.TILE)).padding(14.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(strings.get(R.string.goal_round, interrupted.round), style = MaterialTheme.typography.titleSmall)
                    Text(strings.get(R.string.goal_checkpoint_time, strings.dateTime(interrupted.startedAt)), style = MaterialTheme.typography.labelMedium)
                    Text(strings.get(if (state.goalCanResume) R.string.goal_checkpoint_ready else R.string.goal_checkpoint_uncertain))
                    if (state.goalCanResume && resolve != null) ThetaPrimaryButton(onClick = { confirmRun = true },
                        enabled = editable && state.pendingWakeups.isEmpty() && state.queued == null && state.followUps.isEmpty(),
                        modifier = Modifier.fillMaxWidth()) { Text(strings.get(R.string.goal_next_round, interrupted.round + 1)) }
                    if (resolve != null) ThetaTextButton(onClick = { confirm = true }, enabled = !state.active) {
                        Text(strings.get(R.string.goal_dismiss_checkpoint))
                    }
                }
            }
            if (round != null) ThetaPrimaryButton(onClick = { stop(); close() }, modifier = Modifier.fillMaxWidth(),
                containerColor = colors.errorContainer, contentColor = colors.onErrorContainer) { Text(strings.get(R.string.goal_stop)) }
            if (review && goal != null) {
                Column(Modifier.fillMaxWidth().background(colors.surfaceContainerHigh, thetaShape(Corner.TILE)).padding(14.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text(strings.get(R.string.goal_review_note), style = MaterialTheme.typography.labelLarge, color = colors.primary)
                    Text(goal.reviewCandidate, style = MaterialTheme.typography.bodyMedium)
                }
            }
            if (!editable) Text(strings.get(R.string.goal_locked), style = MaterialTheme.typography.bodySmall)
            if (editing) {
                GoalField(R.string.goal_objective, title, editable) { title = it }
                GoalField(R.string.goal_criteria, criteria, editable) { criteria = it }
                Text(strings.get(R.string.goal_plan_title), style = MaterialTheme.typography.labelLarge)
                ThetaTextField(outline, { if (it.length <= 3400) outline = it }, Modifier.fillMaxWidth(),
                    enabled = editable, minLines = 2, maxLines = 6, isError = plan == null,
                    supportingText = { Text(strings.get(if (plan == null) R.string.goal_plan_invalid else R.string.goal_plan_hint)) })
                if (plan != null && plan.isNotEmpty()) GoalTree(plan, editable && interrupted == null) { index ->
                    outline = GoalPlan.render(GoalPlan.toggle(plan, index))
                }
                GoalField(R.string.goal_progress, progress, editable) { progress = it }
            } else if (progress.isNotBlank()) GoalField(R.string.goal_progress, progress, false) {}
            if (editing || review || evidence.isNotBlank()) GoalField(R.string.goal_evidence, evidence, editable && (editing || review)) { evidence = it }
            if (editable && interrupted == null) {
                val canRun = state.pendingWakeups.isEmpty() && state.queued == null && state.followUps.isEmpty() &&
                    state.character == null && state.archivedTask == null && runGoal != null
                if (!editing) when {
                    review -> ThetaPrimaryButton(onClick = { commit(GoalPhase.COMPLETED) }, modifier = Modifier.fillMaxWidth(),
                        enabled = verified) { Text(strings.get(R.string.goal_finish)) }
                    goal?.phase == GoalPhase.ACTIVE -> {
                        ThetaPrimaryButton(onClick = { confirmRun = true }, modifier = Modifier.fillMaxWidth(), enabled = canRun) {
                            Text(strings.get(R.string.goal_run))
                        }
                        if (!canRun) Text(strings.get(R.string.goal_run_unavailable), style = MaterialTheme.typography.bodySmall)
                    }
                    else -> ThetaPrimaryButton(onClick = { commit(GoalPhase.ACTIVE) }, modifier = Modifier.fillMaxWidth(), enabled = valid) {
                        Text(strings.get(R.string.goal_resume))
                    }
                }
                if (goal != null) FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    if (!editing) ThetaTextButton(onClick = { editing = true }) { Text(strings.get(R.string.goal_edit)) }
                    if (!editing && goal.phase == GoalPhase.ACTIVE) ThetaTextButton(onClick = { commit(GoalPhase.PAUSED) }) {
                        Text(strings.get(R.string.goal_pause))
                    }
                    if (editing && importedPlan == null && goal.phase != GoalPhase.COMPLETED) ThetaTextButton(
                        onClick = { commit(GoalPhase.COMPLETED) }, enabled = verified) {
                        Text(strings.get(R.string.goal_finish))
                    }
                    if (review && !editing) ThetaTextButton(onClick = { commit(GoalPhase.ACTIVE) }) { Text(strings.get(R.string.goal_resume)) }
                }
            }
            if (state.taskTrail.isNotEmpty()) {
                ThetaTextButton(onClick = { details = !details }) {
                    Text(strings.get(R.string.task_history_title)); ThetaExpandChevron(details)
                }
                if (details) TaskTrailRows(state.taskTrail, showTitle = false)
            }
            if (goal != null && editable && editing && importedPlan == null) {
                ThetaDivider()
                ThetaTextButton(onClick = { confirm = true }, contentColor = colors.error) { Text(strings.get(R.string.goal_clear)) }
            }
        }
        if (showSave) ThetaPrimaryButton(
            onClick = { commit(GoalPhase.ACTIVE) }, enabled = valid,
            modifier = Modifier.fillMaxWidth().navigationBarsPadding().padding(vertical = 4.dp).heightIn(min = 48.dp),
        ) { Text(strings.get(R.string.goal_save)) }
    }
    if (interrupted != null && resolve != null && !state.active && (confirm || confirmRun)) {
        val resume = confirmRun && state.goalCanResume && editable
        val label = strings.get(if (resume) R.string.goal_continue_checkpoint else R.string.goal_dismiss_checkpoint)
        ThetaConfirmDialog(title = label, message = if (resume) strings.get(R.string.goal_resume_cost, interrupted.remaining)
            else strings.get(R.string.goal_dismiss_warning), confirmLabel = label, dismissLabel = strings.get(R.string.cancel),
            destructive = !resume, onConfirm = { resolve(interrupted, resume); close() },
            onDismiss = { confirm = false; confirmRun = false })
    } else if (confirmRun && editable && goal != null && runGoal != null && interrupted == null) ThetaConfirmDialog(
        title = strings.get(R.string.goal_run), message = strings.get(R.string.goal_run_hint),
        confirmLabel = strings.get(R.string.goal_run_confirm), dismissLabel = strings.get(R.string.cancel),
        destructive = false, onConfirm = { runGoal(goal); close() }, onDismiss = { confirmRun = false })
    if (confirm && editable && interrupted == null) ThetaConfirmDialog(title = strings.get(R.string.goal_clear),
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
