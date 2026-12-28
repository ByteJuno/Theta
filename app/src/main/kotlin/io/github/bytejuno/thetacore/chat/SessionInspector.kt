package io.github.bytejuno.thetacore.chat

import androidx.compose.animation.AnimatedContent
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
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
import androidx.compose.ui.semantics.paneTitle
import androidx.compose.ui.semantics.semantics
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
    Overview(R.string.inspector_overview), Tasks(R.string.inspector_tasks), Tools(R.string.inspector_tools)
}

@Composable
internal fun SessionInspector(
    snapshot: ChatUiSnapshot,
    actions: ChatUiActions,
    goal: (() -> Unit)?,
    board: (() -> Unit)?,
    docked: Boolean,
    close: () -> Unit,
) {
    val state = snapshot.chat
    val strings = uiStrings()
    val style = LocalThetaThemeTokens.current.uiStyle
    val title = state.sessions.firstOrNull { it.sessionId == state.sessionId }?.title?.takeIf { it.isNotBlank() }
    val heading = strings.get(R.string.inspector_title)
    var tab by rememberSaveable(state.sessionId) { mutableStateOf(InspectorTab.Overview) }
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
        Column(Modifier.fillMaxSize().semantics { paneTitle = heading }.padding(horizontal = ChatReadingInset),
            verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(Modifier.fillMaxWidth().heightIn(min = ChatDrawerHeaderHeight), verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text(heading, style = MaterialTheme.typography.titleMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    if (title != null) Text(title, style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
                DrawerCircleIconButton(strings.get(R.string.chat_close), enabled = true, size = 44.dp, onClick = close) {
                    Icon(painterResource(R.drawable.ic_chat_remove_image), null, Modifier.size(20.dp))
                }
            }
            ThetaSegmentedTabs(InspectorTab.entries.map { strings.get(it.label) }, tab.ordinal,
                { tab = InspectorTab.entries[it] }, compact = true, contentPadding = PaddingValues(0.dp))
            val scroll = InspectorTab.entries.map { key(it) { rememberScrollState() } }
            AnimatedContent(targetState = tab, modifier = Modifier.weight(1f).fillMaxWidth(),
                transitionSpec = { thetaSessionCrossfade(style) }, label = "") { page ->
                ThetaMotionTarget(page == tab) {
                    Column(Modifier.fillMaxSize().verticalScroll(scroll[page.ordinal]).padding(vertical = 8.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        when (page) {
                            InspectorTab.Overview -> InspectorOverview(snapshot, actions, ::navigate,
                                openContext = { summary -> showSummary = summary; context = true }, openArchive = { archive = true })
                            InspectorTab.Tasks -> InspectorTasks(state, actions, goal, board, ::navigate)
                            InspectorTab.Tools -> InspectorTools(snapshot, actions, ::navigate)
                        }
                    }
                }
            }
        }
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
            Text(strings.get(R.string.chat_context_usage_title), Modifier.weight(1f), style = MaterialTheme.typography.titleSmall)
            ThetaRowArrow()
        }
        if (summary != null) {
            Text(strings.get(R.string.context_last_report), style = MaterialTheme.typography.labelMedium, color = colors.onSurfaceVariant)
            Text(summary, style = MaterialTheme.typography.titleMedium, color = colors.primary)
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
    ChatWaitingBanner(state.pendingWakeups, state.wakeupLimitReached, actions.triggerWakeupNow,
        actions.cancelWakeup, onHold = actions.holdTaskDelivery, useMascot = false)
    if (state.taskTrail.isNotEmpty()) {
        Column(Modifier.fillMaxWidth().padding(top = 8.dp)) { TaskTrailRows(state.taskTrail) }
    } else if (state.pendingWakeups.isEmpty() && !state.wakeupLimitReached && state.chatGoal == null && counts.total == 0) {
        Text(strings.get(R.string.inspector_no_tasks), Modifier.padding(vertical = 8.dp),
            style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

@Composable
private fun InspectorTools(snapshot: ChatUiSnapshot, actions: ChatUiActions, navigate: (() -> Unit) -> Unit) {
    val strings = uiStrings()
    val project = snapshot.chat.currentGroup?.takeIf { it.workingDirectory.isNotBlank() }
    if (project != null && actions.openProjectFiles != null) {
        InspectorRow(R.drawable.ic_settings_workspace, R.string.drawer_workspace) { navigate(actions.workspace) }
    }
    if (project != null && actions.openProjectTerminal != null) {
        InspectorRow(R.drawable.ic_theta_terminal, R.string.inspector_terminal, project.name) {
            navigate { actions.openProjectTerminal.invoke(project) }
        }
    } else if (actions.openTerminal != null) {
        InspectorRow(R.drawable.ic_theta_terminal, R.string.inspector_terminal) { navigate(actions.openTerminal) }
    }
    InspectorRow(R.drawable.ic_drawer_plugins, R.string.inspector_plugins,
        strings.get(R.string.inspector_enabled, snapshot.enabledPlugins)) { navigate(actions.plugins) }
    InspectorRow(R.drawable.ic_settings_automation, R.string.inspector_automation) { navigate(actions.automation) }
    InspectorRow(R.drawable.ic_settings_device, R.string.inspector_permissions) { navigate(actions.devicePermissions) }
    InspectorRow(R.drawable.ic_drawer_settings, R.string.chat_settings) { navigate(actions.settings) }
}

@Composable
private fun Modifier.inspectorTile(click: () -> Unit): Modifier {
    val source = remember { MutableInteractionSource() }
    return fillMaxWidth().hyperPressScale(true, source).clip(thetaShape(Corner.TILE))
        .background(MaterialTheme.colorScheme.surfaceContainerHigh)
        .clickable(interactionSource = source, role = Role.Button, onClick = click)
}

@Composable
private fun InspectorRow(icon: Int, label: Int, value: String? = null, click: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    Row(Modifier.inspectorTile(click).heightIn(min = 56.dp).padding(horizontal = 16.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        Icon(painterResource(icon), null, Modifier.size(20.dp), tint = colors.onSurfaceVariant)
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(uiStrings().get(label), style = MaterialTheme.typography.titleSmall)
            if (!value.isNullOrBlank()) Text(value, style = MaterialTheme.typography.bodySmall, color = colors.onSurfaceVariant,
                maxLines = 2, overflow = TextOverflow.Ellipsis)
        }
        ThetaRowArrow()
    }
}
