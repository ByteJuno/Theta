package io.github.bytejuno.thetacore.chat

import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import io.github.bytejuno.thetacore.R
import io.github.bytejuno.thetacore.agent.run.GoalPhase
import io.github.bytejuno.thetacore.agent.run.GoalPlan
import io.github.bytejuno.thetacore.ui.theme.*
import io.github.bytejuno.thetacore.uiStrings
import kotlinx.coroutines.delay

private enum class GoalPanel { DETAILS, DELETE, RESUME, EDIT }

@Composable
internal fun ChatComposerDock(snapshot: ChatUiSnapshot, actions: ChatUiActions, content: @Composable () -> Unit) {
    snapshot.remote?.accessories?.invoke()
    Column(Modifier.fillMaxWidth().wrapContentWidth().widthIn(max = ReadingColumnWidth)
        .navigationBarsPadding().padding(horizontal = ChatComposerInset, vertical = ChatChromeGap)) {
        if (snapshot.remote == null) ChatGoalStrip(snapshot.chat, actions)
        content()
    }
}

@Composable
private fun GoalRunDuration(startedAt: Long) {
    val elapsed by produceState(0L, startedAt) {
        while (true) {
            value = (timelineNowMillis() - startedAt).coerceAtLeast(0L) / 1000 * 1000
            delay(1000)
        }
    }
    Text(formatCompactDuration(elapsed), color = MaterialTheme.colorScheme.onSurfaceVariant,
        style = MaterialTheme.typography.labelSmall, maxLines = 1)
}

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
        state.active -> R.string.goal_running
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
    val status = strings.get(label)
    val leaves = remember(goal.plan) { GoalPlan.leaves(goal.plan) }
    val caption = if (leaves.isNotEmpty() && label == R.string.goal_title)
        strings.get(R.string.goal_card_progress, leaves.count { it.done }, leaves.size) else status

    val corner = thetaCorner(Corner.TILE)
    val shape = RoundedCornerShape(topStart = corner, topEnd = corner)
    val fontScale = LocalDensity.current.fontScale
    BoxWithConstraints(Modifier.fillMaxWidth().padding(horizontal = 14.dp)) {
        val narrow = maxWidth < 144.dp + 230.dp * fontScale
        val showDuration = state.active && !paused && maxWidth >= 440.dp * fontScale
        Surface(color = colors.surfaceContainerLow, shape = shape,
            modifier = Modifier.fillMaxWidth().testTag(CHAT_GOAL_STRIP)
                .border(0.5.dp, colors.outlineVariant.copy(alpha = 0.55f), shape)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Row(Modifier.weight(1f).clip(thetaShape(Corner.TILE))
                    .clickable(role = Role.Button) { panel = GoalPanel.DETAILS }.heightIn(min = 48.dp)
                    .padding(start = 10.dp, end = 4.dp, top = 4.dp, bottom = 4.dp),
                    verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    Icon(thetaIconPainter(R.drawable.ic_goal_target), null, Modifier.size(18.dp), tint = accent)
                    val title: @Composable () -> Unit = {
                        Text(caption, color = if (label == R.string.goal_badge_blocked) accent else colors.onSurface,
                            style = MaterialTheme.typography.labelMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                    val objective: @Composable () -> Unit = {
                        Text(goal.objective, color = colors.onSurfaceVariant, style = MaterialTheme.typography.bodySmall,
                            maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                    if (narrow) Column(Modifier.weight(1f)) { title(); objective() }
                    else {
                        title()
                        Box(Modifier.weight(1f)) { objective() }
                        if (showDuration) state.timelineTiming?.takeIf { it.endedAt == null }
                            ?.let { GoalRunDuration(it.startedAt) }
                    }
                }
                @Composable fun button(icon: Int, labelId: Int, enabled: Boolean, action: () -> Unit) {
                    ThetaIconButton(onClick = action, enabled = enabled, modifier = Modifier.size(48.dp),
                        contentColor = colors.onSurfaceVariant) {
                        Icon(thetaIconPainter(icon), strings.get(labelId), Modifier.size(17.dp))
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
