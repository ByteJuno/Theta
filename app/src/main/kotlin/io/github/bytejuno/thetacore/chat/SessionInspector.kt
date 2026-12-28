package io.github.bytejuno.thetacore.chat

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import io.github.bytejuno.thetacore.R
import io.github.bytejuno.thetacore.provider.availableChatModel
import io.github.bytejuno.thetacore.provider.inferKnownContextWindow
import io.github.bytejuno.thetacore.ui.theme.*
import io.github.bytejuno.thetacore.uiStrings
import kotlin.math.abs

internal val LocalOpenInspector = compositionLocalOf<(() -> Unit)?> { null }

// Observe the Main pass after child scrollers. Do not consume taps, selection or vertical drags.
internal fun Modifier.inspectorSwipe(open: (() -> Unit)?): Modifier {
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

@Composable
internal fun SessionInspector(snapshot: ChatUiSnapshot, actions: ChatUiActions, model: () -> Unit, close: () -> Unit) {
    val state = snapshot.chat
    val strings = uiStrings()
    val colors = MaterialTheme.colorScheme
    val selected = snapshot.models.catalog.availableChatModel()
    val window = state.contextWindowTokens ?: selected?.contextWindow?.toLong() ?: selected?.modelId?.let(::inferKnownContextWindow)?.toLong()
    val stats = if (state.requests.items.isEmpty() && state.usageStats.lastInputTokens == null)
        state.usageStats.copy(lastInputTokens = state.lastInputTokens) else state.usageStats
    val project = state.currentGroup?.takeIf { it.workingDirectory.isNotBlank() }
    val title = state.sessions.firstOrNull { it.sessionId == state.sessionId }?.title ?: strings.get(R.string.chat_new)
    var tab by remember(state.sessionId) { mutableIntStateOf(0) }
    var context by remember(state.sessionId) { mutableStateOf(false) }
    var showSummary by remember(state.sessionId) { mutableStateOf(false) }
    val tabScroll = key(state.sessionId, tab) { rememberScrollState() }
    // The detail sheet owns its own native window. Keep the tab and scroll position here,
    // but never attach a second window to the inspector dialog's composition.
    if (context) {
        ChatContextSheet(state, actions, stats, window,
            !state.active && !state.pending && !state.loading && !state.compacting && state.messages.size >= 2,
            openSummary = showSummary) { context = false }
        return
    }
    Dialog(onDismissRequest = close, properties = DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false)) {
        val board = rememberTaskBoard(state, actions)
        val goal = rememberGoalSheet(state, actions)
        Box(Modifier.fillMaxSize()) {
            Box(Modifier.matchParentSize().clickable(interactionSource = null, indication = null,
                onClickLabel = strings.get(R.string.chat_close), onClick = close))
            Surface(modifier = Modifier.align(Alignment.CenterEnd).fillMaxHeight().widthIn(max = 392.dp).fillMaxWidth(0.94f),
                color = colors.surface, shape = thetaShape(Corner.SHEET), shadowElevation = 8.dp) {
                Column(Modifier.safeDrawingPadding().padding(horizontal = 16.dp, vertical = 10.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(strings.get(R.string.inspector_title), Modifier.weight(1f), style = MaterialTheme.typography.titleLarge)
                        ThetaTextButton(onClick = close) { Text(strings.get(R.string.chat_close)) }
                    }
                    Text(title, style = MaterialTheme.typography.titleMedium, maxLines = 2, overflow = TextOverflow.Ellipsis)
                    ThetaSegmentedTabs(listOf(strings.get(R.string.inspector_overview), strings.get(R.string.inspector_tasks),
                        strings.get(R.string.inspector_tools)), tab, { tab = it }, contentPadding = PaddingValues(0.dp))
                    key(tab) {
                        Column(Modifier.fillMaxWidth().weight(1f).verticalScroll(tabScroll),
                            verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            when (tab) {
                                0 -> {
                                    Column(Modifier.fillMaxWidth().clip(thetaShape(Corner.CARD)).background(colors.primaryContainer.copy(alpha = .4f))
                                        .clickable(role = Role.Button) { showSummary = false; context = true }.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                                        Text(strings.get(R.string.chat_context_usage_title), style = MaterialTheme.typography.labelLarge, color = colors.primary)
                                        if (stats.contextTokens != null) Text(strings.get(R.string.context_last_report),
                                            style = MaterialTheme.typography.labelMedium, color = colors.onSurfaceVariant)
                                        Text(formatContextSummary(stats.contextTokens, window) ?: strings.get(R.string.inspector_no_usage),
                                            style = MaterialTheme.typography.titleMedium)
                                        stats.progress(window)?.let { ratio -> ThetaLinearProgress(Modifier.fillMaxWidth(), progress = { ratio }) }
                                        stats.lastTurnDurationMs?.let { Text(strings.get(R.string.inspector_duration, formatCompactDuration(it)), style = MaterialTheme.typography.bodySmall) }
                                        stats.tokensPerSecond?.let { Text(strings.get(R.string.inspector_speed, formatTurnSpeedValue(it)), style = MaterialTheme.typography.bodySmall) }
                                    }
                                    state.compactionLabel()?.let { label ->
                                        val reduction = state.compactionStatus?.estimatedReduction()?.takeUnless { state.compacting }
                                        InspectorRow(strings.get(label), reduction?.let {
                                            strings.get(R.string.context_estimated_less, formatCompactTokens(it))
                                        } ?: strings.get(R.string.context_view_summary)) { showSummary = true; context = true }
                                    }
                                    InspectorRow(strings.get(R.string.drawer_models), selected?.label,
                                        enabled = !snapshot.models.loading && !snapshot.models.saving && !snapshot.persona.busy) { close(); model() }
                                    InspectorRow(strings.get(R.string.drawer_workspace), project?.workingDirectory) {
                                        close()
                                        if (project != null && actions.openProjectFiles != null) actions.openProjectFiles.invoke(project) else actions.workspace()
                                    }
                                    if (goal != null) InspectorRow(strings.get(R.string.goal_title), state.chatGoal?.objective, click = goal)
                                    if (state.active || state.pendingWakeups.isNotEmpty() || state.taskTrail.isNotEmpty()) {
                                        InspectorRow(strings.get(R.string.inspector_tasks), state.taskTrail.lastOrNull()?.label) { tab = 1 }
                                    }
                                }
                                1 -> {
                                    if (goal != null) InspectorRow(strings.get(R.string.goal_title), state.chatGoal?.objective, click = goal)
                                    if (board != null) InspectorRow(strings.get(R.string.subagents_board), click = board)
                                    ChatWaitingBanner(state.pendingWakeups, state.wakeupLimitReached, actions.triggerWakeupNow,
                                        actions.cancelWakeup, onHold = actions.holdTaskDelivery, useMascot = false)
                                    TaskTrailRows(state.taskTrail)
                                    if (state.taskTrail.isEmpty() && state.pendingWakeups.isEmpty()) Text(strings.get(R.string.inspector_no_tasks),
                                        style = MaterialTheme.typography.bodySmall, color = colors.onSurfaceVariant)
                                }
                                else -> {
                                    if (actions.openTerminal != null || (project != null && actions.openProjectTerminal != null)) {
                                        InspectorRow(strings.get(R.string.inspector_terminal), project?.name) {
                                            close()
                                            if (project != null && actions.openProjectTerminal != null) actions.openProjectTerminal.invoke(project)
                                            else actions.openTerminal?.invoke()
                                        }
                                    }
                                    InspectorRow(strings.get(R.string.inspector_plugins), strings.get(R.string.inspector_enabled, snapshot.enabledPlugins)) { close(); actions.plugins() }
                                    InspectorRow(strings.get(R.string.inspector_permissions)) { close(); actions.devicePermissions() }
                                    InspectorRow(strings.get(R.string.inspector_automation)) { close(); actions.automation() }
                                    InspectorRow(strings.get(R.string.chat_settings)) { close(); actions.settings() }
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun InspectorRow(label: String, value: String? = null, enabled: Boolean = true, click: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    Row(Modifier.fillMaxWidth().clip(thetaShape(Corner.TILE)).background(colors.surfaceContainerLow)
        .clickable(enabled = enabled, role = Role.Button, onClick = click).heightIn(min = 52.dp).padding(12.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Column(Modifier.weight(1f)) {
            Text(label, style = MaterialTheme.typography.titleSmall, color = if (enabled) colors.onSurface else colors.onSurfaceVariant)
            if (!value.isNullOrBlank()) Text(value, style = MaterialTheme.typography.bodySmall, color = colors.onSurfaceVariant,
                maxLines = 2, overflow = TextOverflow.Ellipsis)
        }
        ThetaExpandChevron(false)
    }
}
