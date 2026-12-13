package io.github.bytejuno.thetacore.chat

import top.yukonga.miuix.kmp.squircle.squircleSurface
import io.github.bytejuno.thetacore.ui.theme.hyperPressScale
import io.github.bytejuno.thetacore.ui.theme.WithSafeSquircle
import io.github.bytejuno.thetacore.ui.theme.LocalThetaThemeTokens
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.graphics.luminance
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.clickable
import io.github.bytejuno.thetacore.agent.ledger.Status
import io.github.bytejuno.thetacore.agent.ledger.Effect
import io.github.bytejuno.thetacore.chat.markdown.MarkdownText
import androidx.compose.animation.core.*
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.MotionDurationScale
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import io.github.bytejuno.thetacore.R
import io.github.bytejuno.thetacore.agent.protocol.ContentPart
import io.github.bytejuno.thetacore.uiStrings
import io.github.bytejuno.thetacore.ui.theme.ThetaExpandChevron
import io.github.bytejuno.thetacore.ui.theme.ThetaExpandable

@Composable
internal fun ChatCompactThinkingCard(indices: List<Int>, snapshot: ChatUiSnapshot, actions: ChatUiActions,
    showAssistantLabel: Boolean = true, qaOnly: Boolean = false, atLiveEdge: Boolean = true) {
    val state = snapshot.chat
    val parts = indices.flatMap { state.messages[it].parts }.filter {
        it.isTimelineContent() && (!qaOnly || it !is ContentPart.Reasoning)
    }
    val calls = parts.filterIsInstance<ContentPart.ToolCall>()
    val current = calls.firstOrNull { state.records[it.binding.callId]?.state?.terminal == false }
        ?: calls.firstOrNull { state.records[it.binding.callId] == null }
    val records = calls.mapNotNull { state.records[it.binding.callId] }
    val requiresAction = calls.any { call ->
        val id = call.binding.callId
        val record = state.records[id]
        record?.pending != null || record?.recoveryPending == true || record?.result?.effect == Effect.UNKNOWN ||
            id in state.toolInputs || id in state.recoveries || record?.state == Status.WAITING_APPROVAL
    }
    val failedIds = records.filter { it.state.terminal && it.state != Status.SUCCEEDED }.map { it.callId }
    val failures = failedIds.size
    val timing = state.timelineTiming?.takeIf { t -> records.any { it.input.runId == t.runId } }
    // A finished call is not the end of the work section. Keep it steady between calls,
    // but yield to incoming answer text, even before the run has finished publishing.
    val waitingForNextStep = atLiveEdge && snapshot.stream.isBlank() && timing != null && timing.endedAt == null
    val working = state.active && (current != null || waitingForNextStep)
    val unresolved = current != null && !state.active
    val strings = uiStrings()
    val colors = MaterialTheme.colorScheme
    val tokens = LocalThetaThemeTokens.current
    val isDark = colors.surface.luminance() < 0.5f
    val currentTitle = current?.let { call ->
        builtinToolTitle(call.name, state.records[call.binding.callId])?.let { strings.get(it) } ?: call.name
    }
    // Remember the reader's choice across normal phase changes, not across new issues.
    var manual by rememberSaveable(state.sessionId, state.messageOffset + indices.first(), failedIds, unresolved) {
        mutableStateOf<Boolean?>(null)
    }
    val expanded = requiresAction || (manual ?: (working || failures > 0 || unresolved))
    val rows = remember(parts, state.records, state.toolInputs, state.recoveries) { workRows(parts, state) }
    val repeated = rows.singleOrNull()?.takeIf { it.size > 1 }
    val summary = when {
        requiresAction -> strings.get(R.string.timeline_action, calls.size)
        working -> strings.get(R.string.chat_shell_working, parts.size)
        failures > 0 -> strings.get(R.string.timeline_issues, failures, calls.size)
        unresolved -> strings.get(R.string.chat_tool_pending)
        repeated != null -> repeatedTitle(calls.first(), repeated.size, state)
        parts.all { it is ContentPart.ToolCall } -> strings.get(R.string.chat_tool_steps_completed, calls.size)
        else -> strings.get(R.string.chat_shell_steps, parts.size)
    }
    val elapsed = timing?.let { t -> t.endedAt?.minus(t.startedAt) }
    val toggle: () -> Unit = { manual = !expanded }
    ChatAssistantBody {
        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
            if (showAssistantLabel) ChatAssistantLabel(snapshot.models.catalog.model(snapshot.models.catalog.bindings.activeChatModelRef)?.label)
            if (parts.size == 1 && calls.size == 1) {
                ChatStepTimeline(parts, snapshot, actions, inlineSummary = true)
                return@Column
            }
            val content: @Composable () -> Unit = {
                Row(Modifier.heightIn(min = 48.dp).padding(horizontal = 12.dp, vertical = 6.dp),
                    verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    ThinkingPulse(working)
                    Column(Modifier.weight(1f)) {
                        Text(summary, style = MaterialTheme.typography.labelLarge,
                            color = when {
                                failures > 0 && !working && !requiresAction -> colors.error
                                working || requiresAction -> colors.primary
                                else -> colors.onSurfaceVariant
                            }, maxLines = 2, overflow = TextOverflow.Ellipsis)
                        if ((working || requiresAction) && failures > 0) {
                            Text(strings.get(R.string.timeline_issues, failures, calls.size),
                                style = MaterialTheme.typography.labelSmall, color = colors.error)
                        }
                        if (!expanded && currentTitle != null) {
                            Text(currentTitle, style = MaterialTheme.typography.bodySmall,
                                color = colors.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        }
                    }
                    if (elapsed != null && elapsed > 0) {
                        Text(strings.get(R.string.timeline_total, elapsed / 1000.0),
                            style = MaterialTheme.typography.labelSmall, color = colors.onSurfaceVariant)
                    }
                    if (!requiresAction) ThetaExpandChevron(expanded, Modifier.size(16.dp))
                }
            }
            val cardModifier = Modifier.fillMaxWidth().semantics {
                stateDescription = strings.get(if (expanded) R.string.chat_diagnostic_expanded else R.string.chat_diagnostic_collapsed)
            }
            if (requiresAction) content() else if (tokens.hyper) {
                val source = remember { MutableInteractionSource() }
                WithSafeSquircle {
                    Box(cardModifier.hyperPressScale(true, source)
                        .squircleSurface(color = tokens.capsuleContainer, cornerRadius = tokens.cardCorner)
                        .clickable(role = Role.Button, interactionSource = source, indication = null, onClick = toggle)) {
                        content()
                    }
                }
            } else {
                val container = if (isDark) colors.surfaceContainerLow else colors.surfaceContainerLowest
                Surface(onClick = toggle, color = container,
                    shape = RoundedCornerShape(16.dp), modifier = cardModifier) { content() }
            }
            ThetaExpandable(expanded) {
                // A homogeneous batch needs only one disclosure, not another identical header.
                ChatStepTimeline(parts, snapshot, actions, inlineSummary = true, rows = rows)
            }
        }
    }
}

@Composable
private fun ThinkingPulse(working: Boolean) {
    val motionScale = rememberCoroutineScope().coroutineContext[MotionDurationScale]?.scaleFactor ?: 1f
    val alpha = if (working && motionScale > 0f) {
        val transition = rememberInfiniteTransition()
        val value by transition.animateFloat(0.35f, 0.9f,
            infiniteRepeatable(tween(1100), RepeatMode.Reverse))
        value
    } else 0.5f
    Box(Modifier.size(6.dp).background(MaterialTheme.colorScheme.primary.copy(alpha = alpha), CircleShape))
}

/** Groups disclose the sequence; each call owns its own arguments and results. */
@Composable
internal fun ChatStepTimeline(
    parts: List<ContentPart>, snapshot: ChatUiSnapshot, actions: ChatUiActions, inlineSummary: Boolean = false,
    rows: List<WorkRow>? = null,
) {
    val state = snapshot.chat
    val colors = MaterialTheme.colorScheme
    val steps = if (rows == null) parts.filter(ContentPart::isTimelineContent) else parts
    val groups = rows ?: workRows(steps, state)
    val numbered = groups.singleOrNull()?.let { it.size > 1 } == true
    val visibleRows = if (numbered) steps.indices.map { WorkRow(it) } else groups
    Column(Modifier.fillMaxWidth()) {
        visibleRows.forEachIndexed { index, row ->
            val part = steps[row.first]
            val tool = part as? ContentPart.ToolCall
            val record = tool?.let { state.records[it.binding.callId] }
            val active = tool != null && record?.state?.terminal != true
            val success = record?.state == Status.SUCCEEDED && record.result?.effect != Effect.UNKNOWN &&
                !record.recoveryPending && record.pending == null
            val issue = record != null && record.state.terminal && !success
            Box(Modifier.fillMaxWidth().drawBehind {
                val inset = 8.dp.toPx()
                val x = if (layoutDirection == LayoutDirection.Ltr) inset else size.width - inset
                val y = minOf(size.height / 2, (if (tool == null && inlineSummary) 14.dp else 25.dp).toPx())
                val top = if (index == 0) y else 0f
                val bottom = if (index == visibleRows.lastIndex) y else size.height
                drawLine(colors.outlineVariant, Offset(x, top), Offset(x, bottom), 1.dp.toPx())
                val center = Offset(x, y)
                val unit = 1.dp.toPx()
                val ink = when {
                    issue -> colors.error
                    success -> colors.secondary
                    else -> colors.primary
                }
                if (success || issue) {
                    drawCircle(ink, 7 * unit, center)
                    val mark = if (issue) colors.onError else colors.onSecondary
                    if (success) {
                        val corner = center + Offset(-unit, 2.6f * unit)
                        drawLine(mark, center + Offset(-3.7f * unit, -0.2f * unit), corner, 1.8f * unit)
                        drawLine(mark, corner, center + Offset(3.8f * unit, -2.6f * unit), 1.8f * unit)
                    } else {
                        drawLine(mark, center - Offset(0f, 4 * unit), center + Offset(0f, unit), 2 * unit)
                        drawCircle(mark, unit, center + Offset(0f, 3.5f * unit))
                    }
                } else drawCircle(if (active) ink else colors.onSurfaceVariant, if (active) 5 * unit else 3 * unit, center)
            }.padding(start = 23.dp, top = 1.dp, bottom = 1.dp)) {
                when (part) {
                    is ContentPart.Text -> MarkdownText(part.text)
                    is ContentPart.Reasoning -> if (inlineSummary) InlineThought(part.summary.orEmpty())
                        else ChatReasoning(part.summary.orEmpty())
                    is ContentPart.ToolCall -> key(part.binding.callId) {
                        if (row.size == 1) TimelineCall(part, snapshot, actions, if (numbered) index + 1 else null)
                        else RepeatedCalls(steps.subList(row.first, row.first + row.size)
                            .filterIsInstance<ContentPart.ToolCall>(), snapshot, actions)
                    }
                    else -> Unit
                }
            }
        }
    }
}

@Composable
private fun repeatedTitle(call: ContentPart.ToolCall, count: Int, state: ChatState): String {
    val strings = uiStrings()
    val name = builtinToolTitle(call.name, state.records[call.binding.callId])?.let { strings.get(it) } ?: call.name
    return strings.get(R.string.timeline_repeats, name, count)
}

@Composable
private fun RepeatedCalls(calls: List<ContentPart.ToolCall>, snapshot: ChatUiSnapshot, actions: ChatUiActions) {
    val strings = uiStrings()
    var open by rememberSaveable(snapshot.chat.sessionId, calls.first().binding.callId) { mutableStateOf(false) }
    Column(Modifier.fillMaxWidth()) {
        Row(Modifier.fillMaxWidth().clickable(role = Role.Button,
            onClickLabel = strings.get(if (open) R.string.chat_collapse else R.string.chat_expand)) { open = !open }
            .heightIn(min = 48.dp), verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(repeatedTitle(calls.first(), calls.size, snapshot.chat), Modifier.weight(1f),
                style = MaterialTheme.typography.bodyMedium, maxLines = 2, overflow = TextOverflow.Ellipsis)
            ThetaExpandChevron(open)
        }
        ThetaExpandable(open) {
            calls.forEachIndexed { index, call ->
                key(call.binding.callId) { TimelineCall(call, snapshot, actions, index + 1) }
            }
        }
    }
}

@Composable
private fun TimelineCall(call: ContentPart.ToolCall, snapshot: ChatUiSnapshot, actions: ChatUiActions, number: Int?) {
    val state = snapshot.chat
    val id = call.binding.callId
    ToolCard(call, state.records[id], state.toolProgress[id], state.toolInputs[id],
        state.recoveries[id], snapshot.approval.allowRootLongTerm, actions,
        inTimeline = true, durationMillis = state.timelineTiming?.durations?.get(id), callNumber = number)
}

/** Measure the actual text, so a narrow screen or large font gets the same four-line preview. */
@Composable
private fun InlineThought(summary: String) {
    var full by rememberSaveable(summary) { mutableStateOf(false) }
    var clipped by remember(summary) { mutableStateOf(false) }
    val strings = uiStrings()
    Column {
        SelectionContainer {
            Text(summary, style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = if (full) Int.MAX_VALUE else 4,
                overflow = TextOverflow.Ellipsis,
                onTextLayout = { layout ->
                    if (!full) clipped = layout.hasVisualOverflow ||
                        (layout.lineCount > 0 && layout.isLineEllipsized(layout.lineCount - 1))
                })
        }
        if (clipped || full) {
            Row(Modifier.fillMaxWidth().clickable(role = Role.Button) { full = !full }.heightIn(min = 48.dp),
                verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                Text(strings.get(if (full) R.string.chat_hide_reasoning else R.string.chat_show_reasoning),
                    style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.primary)
                ThetaExpandChevron(full)
            }
        }
    }
}
