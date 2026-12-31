package io.github.bytejuno.thetacore.chat

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.paneTitle
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import io.github.bytejuno.thetacore.R
import io.github.bytejuno.thetacore.ui.theme.*
import io.github.bytejuno.thetacore.uiStrings
import kotlin.math.abs

internal val LocalOpenInspector = compositionLocalOf<(() -> Unit)?> { null }

// Observe the Main pass after child scrollers. Do not consume taps, selection or vertical drags.
internal fun Modifier.dockedInspectorSwipe(open: (() -> Unit)?): Modifier {
    if (open == null) return this
    return pointerInput(open) {
        val edge = 64.dp.toPx()
        val threshold = 52.dp.toPx()
        awaitEachGesture {
            val down = awaitFirstDown(requireUnconsumed = false)
            if (down.position.x < size.width - edge) return@awaitEachGesture
            var dragging = false
            while (true) {
                val change = awaitPointerEvent().changes.singleOrNull() ?: break
                if (change.id != down.id || !change.pressed || change.isConsumed) break
                val dx = down.position.x - change.position.x
                val dy = abs(change.position.y - down.position.y)
                if (!dragging) {
                    if (dy > viewConfiguration.touchSlop || dx < -viewConfiguration.touchSlop) break
                    if (dx <= viewConfiguration.touchSlop || dx < dy * 1.5f) continue
                    dragging = true
                }
                change.consume()
                if (dx >= threshold && dx > dy * 1.5f) { open(); break }
            }
        }
    }
}

private enum class InspectorTab(val label: Int) {
    Trail(R.string.chat_nav_outline), Overview(R.string.inspector_overview), Tasks(R.string.inspector_tasks)
}

@Composable
internal fun SessionInspector(
    snapshot: ChatUiSnapshot,
    actions: ChatUiActions,
    goal: (() -> Unit)?,
    board: (() -> Unit)?,
    trail: ChatTrailState,
    docked: Boolean,
    close: () -> Unit,
) {
    val state = snapshot.chat
    val strings = uiStrings()
    val style = LocalThetaThemeTokens.current.uiStyle
    val title = snapshot.remote?.state?.title ?: state.sessions.firstOrNull { it.sessionId == state.sessionId }?.title?.takeIf { it.isNotBlank() }
    val panelTitle = strings.get(R.string.inspector_title)
    var tab by rememberSaveable(state.sessionId) { mutableStateOf(InspectorTab.Trail) }
    var context by remember(state.sessionId) { mutableStateOf(false) }
    var showSummary by remember(state.sessionId) { mutableStateOf(false) }
    var archive by remember(state.sessionId) { mutableStateOf(false) }
    fun navigate(action: () -> Unit) {
        close()
        action()
    }

    if (context) ChatContextSheet(state, actions, state.contextStats, snapshot.contextWindow, state.canCompactContext,
        openSummary = showSummary) { context = false }
    if (archive) ReplyArchiveSheet(state, actions) { archive = false }
    ChatDrawerSheet(docked = docked, end = true) {
        Column(Modifier.fillMaxSize().semantics { paneTitle = panelTitle }.padding(horizontal = ChatReadingInset),
            verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(Modifier.chatHeaderRow(), verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text(panelTitle, Modifier.semantics { heading() }, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    if (title != null) Text(title, style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
                val project = state.currentGroup?.takeIf { it.workingDirectory.isNotBlank() }
                val terminal = if (project != null && actions.openProjectTerminal != null) {
                    { actions.openProjectTerminal.invoke(project) }
                } else actions.openTerminal
                if (terminal != null) {
                    ThetaIconButton(onClick = { navigate(terminal) },
                        modifier = Modifier.size(48.dp).semantics { contentDescription = strings.get(R.string.inspector_terminal) }) {
                        Icon(painterResource(R.drawable.ic_theta_terminal), null, Modifier.size(21.dp))
                    }
                    Spacer(Modifier.width(6.dp))
                }
                ThetaIconButton(onClick = close,
                    modifier = Modifier.size(48.dp).semantics { contentDescription = strings.get(R.string.chat_close) }) {
                    Icon(thetaIconPainter(R.drawable.ic_floating_close), null, Modifier.size(18.dp))
                }
            }
            if (snapshot.remote != null) {
                RemoteInspector(snapshot.remote, close)
                return@Column
            }
            InspectorTabs(tab) { tab = it }
            val scroll = InspectorTab.entries.map { key(it) { rememberScrollState() } }
            AnimatedContent(targetState = tab, modifier = Modifier.weight(1f).fillMaxWidth(),
                transitionSpec = { thetaSessionCrossfade(style) }, label = "") { page ->
                ThetaMotionTarget(page == tab) {
                    if (page == InspectorTab.Trail) {
                        if (state.sessionId == null) InspectorEmpty(R.drawable.ic_chat_inspector, R.string.chat_nav_empty_trail)
                        else ChatTrailPanel(state, actions, trail, close)
                    } else Column(Modifier.fillMaxSize().verticalScroll(scroll[page.ordinal]).padding(vertical = 8.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        if (page == InspectorTab.Overview) InspectorOverview(snapshot, actions, ::navigate,
                            openContext = { summary -> showSummary = summary; context = true }, openArchive = { archive = true })
                        else InspectorTasks(state, actions, goal, board, ::navigate)
                    }
                }
            }
        }
    }
}

/** Keep the tab labels still while the active line travels beneath them. */
@Composable
private fun InspectorTabs(tab: InspectorTab, select: (InspectorTab) -> Unit) {
    val colors = MaterialTheme.colorScheme
    val tabs = InspectorTab.entries
    val style = LocalThetaThemeTokens.current.uiStyle
    BoxWithConstraints(Modifier.fillMaxWidth()) {
        val cell = maxWidth / tabs.size
        val offset = animateDpAsState(cell * tab.ordinal, tween(ThetaMotion.EXPAND, easing = ThetaMotion.easing(style)))
        Row(Modifier.selectableGroup().fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            tabs.forEach { item ->
                val selected = item == tab
                Box(Modifier.weight(1f).clip(thetaShape(Corner.CONTROL))
                    .selectable(selected, role = Role.Tab) { select(item) }.heightIn(min = 48.dp).padding(horizontal = 2.dp, vertical = 8.dp),
                    contentAlignment = Alignment.Center) {
                    Text(uiStrings().get(item.label), color = thetaStateColor(if (selected) colors.primary else colors.onSurfaceVariant),
                        style = MaterialTheme.typography.titleSmall, fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium,
                        maxLines = 2, overflow = TextOverflow.Ellipsis, textAlign = TextAlign.Center)
                }
            }
        }
        ThetaDivider(Modifier.align(Alignment.BottomCenter))
        Box(Modifier.align(Alignment.BottomStart).offset { androidx.compose.ui.unit.IntOffset(offset.value.roundToPx(), 0) }
            .width(cell).wrapContentWidth().width(28.dp).height(3.dp).background(colors.primary, CircleShape))
    }
}

@Composable
internal fun InspectorEmpty(icon: Int, message: Int) {
    Column(Modifier.fillMaxWidth().padding(horizontal = 22.dp, vertical = 32.dp),
        horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Box(Modifier.size(44.dp), contentAlignment = Alignment.Center) {
            Icon(thetaIconPainter(icon), null, Modifier.size(28.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        Text(uiStrings().get(message), style = MaterialTheme.typography.bodyMedium,
            textAlign = TextAlign.Center, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

@Composable
private fun InspectorOverview(
    snapshot: ChatUiSnapshot,
    actions: ChatUiActions,
    navigate: (() -> Unit) -> Unit,
    openContext: (Boolean) -> Unit,
    openArchive: () -> Unit,
) {
    val state = snapshot.chat
    val strings = uiStrings()
    val colors = MaterialTheme.colorScheme
    val window = snapshot.contextWindow
    val stats = state.contextStats
    val summary = formatContextSummary(stats.contextTokens, window)
    val duration = stats.lastTurnDurationMs?.let { strings.get(R.string.inspector_duration, formatCompactDuration(it)) }
    val speed = stats.tokensPerSecond?.let { strings.get(R.string.inspector_speed, formatTurnSpeedValue(it)) }
    val metrics = if (duration != null && speed != null) strings.get(R.string.inspector_pair, duration, speed)
        else duration ?: speed
    Column(Modifier.inspectorTile { openContext(false) }.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            ThetaLeadingIcon(R.drawable.ic_chat_model, Modifier.padding(end = 10.dp))
            Text(strings.get(R.string.chat_context_usage_title), Modifier.weight(1f), style = MaterialTheme.typography.titleSmall)
            ThetaRowArrow()
        }
        if (summary != null) {
            Text(strings.get(R.string.context_last_report), style = MaterialTheme.typography.labelMedium, color = colors.onSurfaceVariant)
            Text(summary, style = MaterialTheme.typography.titleLarge.tabularNums(), color = colors.primary)
            stats.progress(window)?.let { ratio -> ThetaLinearProgress(Modifier.fillMaxWidth(), progress = { ratio }) }
        } else if (metrics == null) {
            Text(strings.get(if (state.requests.items.isEmpty()) R.string.inspector_no_usage else R.string.insights_missing),
                style = MaterialTheme.typography.bodySmall, color = colors.onSurfaceVariant)
        }
        if (metrics != null) Text(metrics, style = MaterialTheme.typography.bodySmall, color = colors.onSurfaceVariant)
    }
    state.compactionLabel()?.let { label ->
        val reduction = state.compactionStatus?.estimatedReduction()?.takeUnless { state.compacting }
        InspectorRow(R.drawable.ic_chat_compact, label, reduction?.let {
            strings.get(R.string.context_estimated_less, formatCompactTokens(it))
        } ?: strings.get(R.string.context_view_summary)) { openContext(true) }
    }
    val project = state.currentGroup?.takeIf { it.workingDirectory.isNotBlank() }
    if (project != null && actions.openProjectFiles != null) {
        InspectorRow(R.drawable.ic_project_closed, R.string.project_files, project.workingDirectory) {
            navigate { actions.openProjectFiles.invoke(project) }
        }
    } else {
        InspectorRow(R.drawable.ic_settings_workspace, R.string.drawer_workspace) { navigate(actions.workspace) }
    }
    if (state.hasReplyArchive) InspectorRow(R.drawable.ic_task_archive, R.string.chat_reply_archive, click = openArchive)
}

@Composable
private fun InspectorTasks(
    state: ChatState,
    actions: ChatUiActions,
    goal: (() -> Unit)?,
    board: (() -> Unit)?,
    navigate: (() -> Unit) -> Unit,
) {
    val strings = uiStrings()
    val counts = rememberBoardCounts(state.sessionId, actions.subagentReports)
    var history by rememberSaveable(state.sessionId) { mutableStateOf(false) }
    val trail = state.taskTrail
    val issue = remember(trail) { latestTaskIssue(trail) }
    if (history && trail.isNotEmpty()) {
        ThetaBottomSheet(onDismissRequest = { history = false }, skipPartiallyExpanded = true) {
            ThetaSheetHeader(strings.get(R.string.task_history_title), { history = false })
            Column(Modifier.fillMaxWidth().weight(1f, fill = false).verticalScroll(rememberScrollState())
                .navigationBarsPadding().padding(bottom = 16.dp)) {
                TaskTrailRows(trail, showTitle = false)
            }
        }
    }
    ChatWaitingBanner(state.pendingWakeups, state.wakeupLimitReached, actions.triggerWakeupNow,
        actions.cancelWakeup, onHold = actions.holdTaskDelivery, useMascot = false)
    if (issue != null) {
        InspectorRow(R.drawable.ic_chat_error, issue.phase.taskPhaseLabel(), issue.label, warning = true) { history = true }
    }
    AgentPlanPanel(state, actions.appendQueueEdit, onDraft = { navigate {} })
    if (goal != null) {
        val objective = state.chatGoal?.let {
            if (it.phase == io.github.bytejuno.thetacore.agent.run.GoalPhase.COMPLETED)
                strings.get(R.string.inspector_pair, strings.get(R.string.goal_badge_done), it.objective) else it.objective
        }
        InspectorRow(R.drawable.ic_chat_task, R.string.goal_title, objective) { navigate(goal) }
        val plan = state.chatGoal?.plan.orEmpty()
        if (plan.isNotEmpty()) {
            InspectorGoalPlan(state, actions.appendQueueEdit, onDraft = { navigate {} })
        }
    }
    if (board != null) {
        InspectorRow(R.drawable.ic_theta_agent, R.string.subagents_board,
            if (counts.total > 0) strings.get(R.string.inspector_board_summary, counts.total, counts.active) else null) { navigate(board) }
    }
    if (trail.isNotEmpty() && issue == null) {
        InspectorRow(R.drawable.ic_task_archive, R.string.task_center_history) { history = true }
    }
    if (goal == null && board == null && trail.isEmpty() && state.pendingWakeups.isEmpty() &&
        !state.wakeupLimitReached && state.chatGoal == null && state.agentPlan?.items.isNullOrEmpty() && counts.total == 0) {
        InspectorEmpty(R.drawable.ic_chat_task, R.string.inspector_no_tasks)
    }
}

// A successful retry supersedes older failures in the same task, but not failures of other tasks.
internal fun latestTaskIssue(trail: List<TaskCheckpoint>): TaskCheckpoint? {
    val seen = mutableSetOf<String>()
    return trail.asReversed().firstOrNull {
        seen.add(it.group) && when (it.phase) {
            WakeupTaskPhase.FAILED, WakeupTaskPhase.INTERRUPTED, WakeupTaskPhase.TIMED_OUT -> true
            else -> false
        }
    }
}

@Composable
private fun Modifier.inspectorTile(click: () -> Unit): Modifier {
    return fillMaxWidth().clip(thetaShape(Corner.TILE))
        .background(thetaPanelColor())
        .clickable(role = Role.Button, onClick = click)
}

@Composable
private fun InspectorRow(icon: Int, label: Int, value: String? = null, warning: Boolean = false, click: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    Row(Modifier.inspectorTile(click).heightIn(min = 64.dp).padding(horizontal = 12.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        ThetaLeadingIcon(icon, tint = if (warning) colors.error else colors.onSurfaceVariant)
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(uiStrings().get(label), style = MaterialTheme.typography.titleSmall, color = if (warning) colors.error else colors.onSurface)
            if (!value.isNullOrBlank()) Text(value, style = MaterialTheme.typography.bodySmall, color = colors.onSurfaceVariant,
                maxLines = 2, overflow = TextOverflow.Ellipsis)
        }
        ThetaRowArrow()
    }
}
