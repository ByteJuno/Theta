package io.github.bytejuno.thetacore.chat

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import io.github.bytejuno.thetacore.R
import io.github.bytejuno.thetacore.agent.run.GoalPhase
import io.github.bytejuno.thetacore.agent.run.GoalPlan
import io.github.bytejuno.thetacore.ui.theme.*
import io.github.bytejuno.thetacore.uiStrings

private enum class GoalPanel { DETAILS, DELETE, RESUME, EDIT }

/** A sibling of the input, outside both the message list and the scrolling accessory row. */
@Composable
internal fun ChatGoalStrip(state: ChatState, actions: ChatUiActions) {
    val session = state.sessionId ?: return
    val goal = state.chatGoal ?: return
    val save = actions.saveGoal ?: return
    val strings = uiStrings()
    val colors = MaterialTheme.colorScheme
    val paused = goal.phase != GoalPhase.ACTIVE
    val interrupted = state.interruptedGoal != null
    val editable = !state.active && !state.pending && !state.compacting && !state.loading &&
        !state.goalNeedsRecovery() && !interrupted && state.toolInputs.isEmpty()
    val canPauseRun = state.active && state.goalRound != null && actions.pauseGoalRun != null && !paused
    val label = when {
        interrupted -> R.string.goal_interrupted
        goal.phase == GoalPhase.COMPLETED -> R.string.goal_badge_done
        goal.reviewCandidate.isNotBlank() -> R.string.goal_review
        paused -> R.string.goal_badge_paused
        state.pending || state.goalNeedsRecovery() || state.toolInputs.isNotEmpty() -> R.string.goal_badge_blocked
        state.active -> R.string.goal_badge_running
        state.pendingWakeups.isNotEmpty() -> R.string.goal_badge_waiting
        else -> R.string.goal_title
    }
    val accent = when {
        label == R.string.goal_badge_blocked -> colors.error
        paused -> colors.onSurfaceVariant
        else -> colors.primary
    }
    var panel by remember(session, goal, state.interruptedGoal) { mutableStateOf<GoalPanel?>(null) }
    val canRun = editable && state.pendingWakeups.isEmpty() && state.queued == null && state.followUps.isEmpty() &&
        state.character == null && state.archivedTask == null && actions.resumeGoalRun != null
    val status = state.goalRound?.let { strings.get(R.string.goal_round, it) } ?: strings.get(label)
    val leaves = remember(goal.plan) { GoalPlan.leaves(goal.plan) }
    val caption = if (leaves.isNotEmpty() && label == R.string.goal_title)
        strings.get(R.string.goal_card_progress, leaves.count { it.done }, leaves.size) else status

    Box(Modifier.fillMaxWidth().wrapContentWidth().widthIn(max = ReadingColumnWidth)
        .padding(horizontal = ChatComposerInset, vertical = 2.dp)) {
        Row(Modifier.fillMaxWidth().clip(thetaShape(Corner.TILE)).background(colors.surfaceContainer)
            .padding(start = 4.dp, end = 2.dp), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f).clip(thetaShape(Corner.TILE))
                .clickable(role = Role.Button) { panel = GoalPanel.DETAILS }.heightIn(min = 52.dp)
                .padding(horizontal = 10.dp, vertical = 7.dp), verticalArrangement = Arrangement.Center) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    Box(Modifier.size(6.dp).background(accent, CircleShape))
                    Text(caption, color = accent, style = MaterialTheme.typography.labelSmall,
                        maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
                Text(goal.objective, color = colors.onSurface, style = MaterialTheme.typography.bodyMedium,
                    maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
            @Composable fun button(icon: Int, labelId: Int, enabled: Boolean, action: () -> Unit) {
                ThetaIconButton(onClick = action, enabled = enabled, modifier = Modifier.size(48.dp),
                    contentColor = colors.onSurfaceVariant) {
                    Icon(painterResource(icon), strings.get(labelId), Modifier.size(19.dp))
                }
            }
            button(R.drawable.ic_chat_delete, R.string.goal_card_delete, editable) { panel = GoalPanel.DELETE }
            val resume = paused || interrupted
            button(if (resume) R.drawable.ic_floating_resume else R.drawable.ic_floating_pause,
                if (resume) R.string.goal_card_continue else R.string.goal_pause,
                editable || canPauseRun || interrupted && !state.active) {
                when {
                    interrupted || goal.reviewCandidate.isNotBlank() || goal.phase == GoalPhase.COMPLETED -> panel = GoalPanel.DETAILS
                    canPauseRun -> actions.pauseGoalRun.invoke()
                    paused && canRun -> panel = GoalPanel.RESUME
                    editable -> save(goal.copy(phase = if (paused) GoalPhase.ACTIVE else GoalPhase.PAUSED))
                }
            }
            button(R.drawable.ic_chat_edit, R.string.goal_card_edit, editable) { panel = GoalPanel.EDIT }
        }
    }
    val close = { panel = null }
    when (panel) {
        GoalPanel.DELETE -> if (editable) ThetaConfirmDialog(title = strings.get(R.string.goal_card_delete),
            message = strings.get(R.string.goal_clear_hint), confirmLabel = strings.get(R.string.goal_card_delete),
            dismissLabel = strings.get(R.string.cancel), destructive = true, onConfirm = { close(); save(null) }, onDismiss = close)
        GoalPanel.RESUME -> if (canRun) ThetaConfirmDialog(title = strings.get(R.string.goal_card_continue),
            message = strings.get(R.string.goal_run_hint), confirmLabel = strings.get(R.string.goal_run_confirm),
            dismissLabel = strings.get(R.string.cancel), destructive = false,
            onConfirm = { close(); actions.resumeGoalRun.invoke() }, onDismiss = close)
        GoalPanel.EDIT, GoalPanel.DETAILS -> GoalSheet(state, save, actions.runGoal, actions.stop,
            actions.resolveGoal, editInitially = panel == GoalPanel.EDIT, close = close)
        null -> Unit
    }
    LaunchedEffect(editable, canRun) {
        if ((!editable && panel == GoalPanel.DELETE) || (!canRun && panel == GoalPanel.RESUME)) close()
    }
}
