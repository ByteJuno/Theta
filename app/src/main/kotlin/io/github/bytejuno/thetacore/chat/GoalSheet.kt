package io.github.bytejuno.thetacore.chat

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.background
import androidx.compose.foundation.shape.CircleShape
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
    resolve: ((GoalCheckpoint, Boolean) -> Unit)? = null, importedPlan: List<GoalItem>? = null,
    initialObjective: String = "", editInitially: Boolean = false, saveAndRun: ((ChatGoal) -> Unit)? = null, close: () -> Unit) {
    val strings = uiStrings()
    val goal = state.chatGoal
    var title by remember { mutableStateOf(goal?.objective ?: initialObjective) }
    var criteria by remember { mutableStateOf(goal?.acceptance.orEmpty()) }
    var progress by remember { mutableStateOf(goal?.progress.orEmpty()) }
    var evidence by remember { mutableStateOf(goal?.evidence.orEmpty()) }
    var outline by remember { mutableStateOf(GoalPlan.render(importedPlan ?: goal?.plan.orEmpty())) }
    val plan = remember(outline) { GoalPlan.parse(outline) }
    var confirm by remember { mutableStateOf(false) }
    var confirmRun by remember { mutableStateOf(false) }
    var editing by remember { mutableStateOf(editInitially || goal == null || importedPlan != null) }
    var details by remember { mutableStateOf(false) }
    val colors = MaterialTheme.colorScheme
    val review = goal?.reviewCandidate?.isNotBlank() == true
    val round = state.goalRound
    val interrupted = state.interruptedGoal
    val editable = !state.active && !state.pending && !state.compacting && !state.goalNeedsRecovery() && !state.loading
    val keepPaused = goal?.phase == GoalPhase.PAUSED && importedPlan == null
    val valid = editable && title.isNotBlank() && criteria.isNotBlank() && plan != null &&
        listOf(title, criteria, progress, evidence).all { ChatGoal.isValidField(it) }
    val verified = valid && evidence.isNotBlank() && plan.all { it.done }
    fun editedGoal(phase: GoalPhase) = ChatGoal(title.trim(), criteria.trim(), progress.trim(),
        evidence.trim(), phase,
        reviewCandidate = goal?.reviewCandidate.orEmpty().takeIf { phase == GoalPhase.PAUSED }.orEmpty(),
        plan = requireNotNull(plan))
    val canRun = state.pendingWakeups.isEmpty() && state.queued == null && state.followUps.isEmpty() &&
        state.character == null && state.archivedTask == null && state.toolInputs.isEmpty() && runGoal != null
    fun commit(phase: GoalPhase) {
        if (!valid || (phase == GoalPhase.COMPLETED && !verified)) return
        save(editedGoal(phase))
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
            ThetaSheetHeader(strings.get(R.string.goal_title), close)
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
            if (review) {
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
                ThetaTextField(outline, { outline = it }, Modifier.fillMaxWidth(),
                    enabled = editable, minLines = 2, maxLines = 6, isError = plan == null,
                    supportingText = {
                        Text(when {
                            outline.length > GoalPlan.MAX_TEXT_LENGTH -> strings.get(R.string.goal_field_limit, outline.length, GoalPlan.MAX_TEXT_LENGTH)
                            plan == null -> strings.get(R.string.goal_plan_invalid)
                            else -> strings.get(R.string.goal_plan_hint)
                        })
                    })
                if (plan != null && plan.isNotEmpty()) GoalTree(plan, editable && interrupted == null) { index ->
                    outline = GoalPlan.render(GoalPlan.toggle(plan, index))
                }
                GoalField(R.string.goal_progress, progress, editable) { progress = it }
            } else if (progress.isNotBlank()) GoalField(R.string.goal_progress, progress, false) {}
            if (editing || review || evidence.isNotBlank()) GoalField(R.string.goal_evidence, evidence, editable && (editing || review)) { evidence = it }
            if (editable && interrupted == null) {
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
                if (goal != null) ThetaActionGroup {
                    if (!editing) ThetaTextButton(onClick = { editing = true }) { Text(strings.get(R.string.goal_edit)) }
                    if (!editing && goal.phase == GoalPhase.ACTIVE) ThetaTextButton(onClick = { commit(GoalPhase.PAUSED) }) {
                        Text(strings.get(R.string.goal_pause))
                    }
                    if (editing && importedPlan == null && goal.phase != GoalPhase.COMPLETED) ThetaTextButton(
                        onClick = { commit(GoalPhase.COMPLETED) }, enabled = verified) {
                        Text(strings.get(R.string.goal_finish))
                    }
                    if (review && !editing) ThetaTextButton(onClick = { commit(GoalPhase.ACTIVE) }, enabled = valid) { Text(strings.get(R.string.goal_resume)) }
                }
            }
            if (state.taskTrail.isNotEmpty()) {
                ThetaDisclosureRow(strings.get(R.string.task_history_title), details) { details = !details }
                if (details) TaskTrailRows(state.taskTrail, showTitle = false)
            }
            if (goal != null && editable && editing && importedPlan == null) {
                ThetaDivider()
                ThetaTextButton(onClick = { confirm = true }, modifier = Modifier.fillMaxWidth(), contentColor = colors.error) { Text(strings.get(R.string.goal_clear)) }
            }
        }
        if (showSave && canRun && saveAndRun != null && goal == null) ThetaTextButton(
            onClick = { confirmRun = true }, enabled = valid, modifier = Modifier.fillMaxWidth(),
        ) { Text(strings.get(R.string.command_goal_start)) }
        if (showSave) ThetaPrimaryButton(
            onClick = { commit(if (keepPaused) GoalPhase.PAUSED else GoalPhase.ACTIVE) }, enabled = valid,
            modifier = Modifier.fillMaxWidth().navigationBarsPadding().padding(vertical = 4.dp).heightIn(min = 48.dp),
        ) { Text(strings.get(if (keepPaused) R.string.command_goal_save_paused else R.string.goal_save)) }
    }
    if (interrupted != null && resolve != null && !state.active && (confirm || confirmRun)) {
        val resume = confirmRun && state.goalCanResume && editable
        val label = strings.get(if (resume) R.string.goal_continue_checkpoint else R.string.goal_dismiss_checkpoint)
        ThetaConfirmDialog(title = label, message = if (resume) strings.get(R.string.goal_resume_cost, interrupted.remaining)
            else strings.get(R.string.goal_dismiss_warning), confirmLabel = label, dismissLabel = strings.get(R.string.cancel),
            destructive = !resume, onConfirm = { resolve(interrupted, resume); close() },
            onDismiss = { confirm = false; confirmRun = false })
    } else if (confirmRun && editable && canRun && interrupted == null &&
        (goal != null || (valid && saveAndRun != null))) ThetaConfirmDialog(
        title = strings.get(R.string.goal_run), message = strings.get(R.string.goal_run_hint),
        confirmLabel = strings.get(R.string.goal_run_confirm), dismissLabel = strings.get(R.string.cancel),
        destructive = false, onConfirm = {
            if (goal == null) saveAndRun?.invoke(editedGoal(GoalPhase.ACTIVE)) else runGoal.invoke(goal)
            close()
        }, onDismiss = { confirmRun = false })
    if (confirm && editable && interrupted == null) ThetaConfirmDialog(title = strings.get(R.string.goal_clear),
        message = strings.get(R.string.goal_clear_hint), confirmLabel = strings.get(R.string.goal_clear),
        dismissLabel = strings.get(R.string.cancel), destructive = true,
        onConfirm = { save(null); close() }, onDismiss = { confirm = false })
}

@Composable
private fun GoalField(label: Int, value: String, editable: Boolean, update: (String) -> Unit) {
    Text(uiStrings().get(label), style = MaterialTheme.typography.labelLarge)
    if (!editable) {
        Text(value, style = MaterialTheme.typography.bodyMedium)
        return
    }
    val error = when {
        value.length > ChatGoal.MAX_FIELD_LENGTH -> uiStrings().get(R.string.goal_field_limit, value.length, ChatGoal.MAX_FIELD_LENGTH)
        !ChatGoal.isValidField(value) -> uiStrings().get(R.string.goal_field_invalid)
        else -> null
    }
    ThetaTextField(value, update, Modifier.fillMaxWidth(), maxLines = 4, isError = error != null,
        supportingText = if (error == null) null else { { Text(error) } })
}
