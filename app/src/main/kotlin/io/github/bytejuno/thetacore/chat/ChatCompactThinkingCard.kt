package io.github.bytejuno.thetacore.chat

import androidx.compose.ui.semantics.Role
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.graphicsLayer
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
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.MotionDurationScale
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.github.bytejuno.thetacore.R
import io.github.bytejuno.thetacore.agent.protocol.ContentPart
import io.github.bytejuno.thetacore.ui.theme.Corner
import io.github.bytejuno.thetacore.ui.theme.thetaShape
import io.github.bytejuno.thetacore.uiStrings
import io.github.bytejuno.thetacore.ui.theme.LocalThetaThemeTokens
import io.github.bytejuno.thetacore.ui.theme.ThetaExpandChevron
import io.github.bytejuno.thetacore.ui.theme.ThetaExpandable
import io.github.bytejuno.thetacore.ui.theme.hyperPressScale

private val TimelineRowHeight = 34.dp
private val TimelineGutterWidth = 18.dp
private val TimelineGutterGap = 8.dp
private val TimelineHaloSize = 18.dp
private val TimelineDoneIconSize = 13.5.dp

@Composable
internal fun ChatCompactThinkingCard(indices: List<Int>, snapshot: ChatUiSnapshot, actions: ChatUiActions,
    showAssistantLabel: Boolean = true, qaOnly: Boolean = false, atLiveEdge: Boolean = true,
    activeAssistant: Boolean = false) {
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
        record?.pending != null || record?.recoveryPending == true ||
            id in state.toolInputs || id in state.recoveries || record?.state == Status.WAITING_APPROVAL
    }
    val failures = records.count { it.state.terminal && it.state != Status.SUCCEEDED }
    val timing = state.timelineTiming?.takeIf { t -> records.any { it.input.runId == t.runId } }
    // A finished call is not the end of the work section. Keep it steady between calls,
    // but yield to incoming answer text, even before the run has finished publishing.
    val waitingForNextStep = atLiveEdge && snapshot.stream.isBlank() && timing != null && timing.endedAt == null
    val working = state.active && (current != null || waitingForNextStep)
    val unresolved = current != null && !state.active
    val strings = uiStrings()
    val colors = MaterialTheme.colorScheme
    val tokens = LocalThetaThemeTokens.current
    val onExpandItem = LocalOnChatItemExpand.current
    val currentTitle = current?.let { call ->
        builtinToolTitle(call.name, state.records[call.binding.callId])?.let { strings.get(it) } ?: call.name
    }
    // Completed groups (including historical failures) collapse by default so answers stay primary.
    var manual by rememberSaveable(state.sessionId, state.messageOffset + indices.first(), unresolved) {
        mutableStateOf<Boolean?>(null)
    }
    val expanded = requiresAction || (manual ?: (working || unresolved))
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
    val toggle: () -> Unit = {
        if (!expanded) onExpandItem()
        manual = !expanded
    }
    val hasFailure = failures > 0 && !working && !requiresAction
    val headerIcon = when {
        working -> R.drawable.ic_chat_thinking
        hasFailure -> R.drawable.ic_chat_error
        else -> R.drawable.ic_chat_task
    }
    val headerTint = when {
        working || requiresAction -> colors.primary
        hasFailure -> colors.error
        else -> colors.onSurfaceVariant
    }
    ChatAssistantBody {
        Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
            if (showAssistantLabel) ChatAssistantLabel(state.replyModel(indices.first()), active = (activeAssistant && !requiresAction) || working)
            if (parts.size == 1 && calls.size == 1) {
                ChatStepTimeline(parts, snapshot, actions, inlineSummary = true)
                return@Column
            }
            val headerContent: @Composable () -> Unit = {
                Row(
                    Modifier.fillMaxWidth().heightIn(min = TimelineRowHeight).padding(vertical = 3.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Box(Modifier.width(TimelineGutterWidth), contentAlignment = Alignment.Center) {
                        val pulse = rememberPulseAlpha(working)
                        Icon(
                            painter = painterResource(headerIcon),
                            contentDescription = null,
                            modifier = Modifier.size(14.dp).graphicsLayer { alpha = pulse },
                            tint = headerTint,
                        )
                    }
                    Spacer(Modifier.width(TimelineGutterGap))
                    Column(Modifier.weight(1f)) {
                        Text(
                            summary,
                            style = MaterialTheme.typography.bodyMedium.copy(fontSize = 13.5.sp),
                            color = headerTint,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        if ((working || requiresAction) && failures > 0) {
                            Text(
                                strings.get(R.string.timeline_issues, failures, calls.size),
                                style = MaterialTheme.typography.labelSmall,
                                color = colors.error,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                        if (!expanded && currentTitle != null) {
                            Text(
                                currentTitle,
                                style = MaterialTheme.typography.bodySmall,
                                color = colors.onSurfaceVariant,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                    }
                    if (elapsed != null && elapsed > 0) {
                        Text(
                            strings.get(R.string.timeline_total, elapsed / 1000.0),
                            style = MaterialTheme.typography.labelSmall,
                            color = colors.onSurfaceVariant,
                            modifier = Modifier.padding(start = 8.dp),
                        )
                    }
                    if (!requiresAction) {
                        ThetaExpandChevron(
                            expanded,
                            Modifier.padding(start = 4.dp, end = 4.dp).size(14.dp),
                        )
                    }
                }
            }
            val headerModifier = Modifier.fillMaxWidth().semantics {
                stateDescription = strings.get(if (expanded) R.string.chat_diagnostic_expanded else R.string.chat_diagnostic_collapsed)
            }
            if (requiresAction) {
                Box(headerModifier) { headerContent() }
            } else {
                val source = remember { MutableInteractionSource() }
                Box(
                    headerModifier
                        .clip(thetaShape(Corner.TAG))
                        .hyperPressScale(true, source)
                        .clickable(
                            role = Role.Button,
                            interactionSource = source,
                            indication = if (tokens.hyper) null else ripple(),
                            onClick = toggle,
                        ),
                ) { headerContent() }
            }
            ThetaExpandable(expanded) {
                // A homogeneous batch needs only one disclosure, not another identical header.
                ChatStepTimeline(parts, snapshot, actions, inlineSummary = true, rows = rows)
            }
        }
    }
}

@Composable
private fun rememberPulseAlpha(working: Boolean): Float {
    val motionScale = rememberCoroutineScope().coroutineContext[MotionDurationScale]?.scaleFactor ?: 1f
    if (!working || motionScale <= 0f) return 1f
    val transition = rememberInfiniteTransition()
    val value by transition.animateFloat(
        0.52f, 1f,
        infiniteRepeatable(tween(820, easing = FastOutSlowInEasing), RepeatMode.Reverse),
    )
    return value
}

/** Groups disclose the sequence; each call owns its own arguments and results. */
@Composable
internal fun ChatStepTimeline(
    parts: List<ContentPart>, snapshot: ChatUiSnapshot, actions: ChatUiActions, inlineSummary: Boolean = false,
    rows: List<WorkRow>? = null,
) {
    val state = snapshot.chat
    val colors = MaterialTheme.colorScheme
    val isDark = colors.surface.luminance() < 0.5f
    val railColor = colors.onSurface.copy(alpha = if (isDark) 0.14f else 0.09f)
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
            val hasHalo = active || issue
            val iconRes = when (part) {
                is ContentPart.Reasoning -> R.drawable.ic_chat_thinking
                is ContentPart.ToolCall -> if (issue) R.drawable.ic_chat_error else timelineToolIconRes(record?.input?.definition?.toolKey)
                else -> R.drawable.ic_chat_task
            }
            Row(
                Modifier.fillMaxWidth().drawBehind {
                    val gutterPx = TimelineGutterWidth.toPx()
                    val x = if (layoutDirection == LayoutDirection.Ltr) gutterPx / 2f else size.width - gutterPx / 2f
                    val stroke = 1.dp.toPx()
                    val visualSize = (if (hasHalo) TimelineHaloSize else TimelineDoneIconSize).toPx()
                    val gap = (if (hasHalo) 2.5.dp else 3.5.dp).toPx()
                    val nodeTop = (TimelineRowHeight.toPx() - visualSize) / 2f
                    val nodeBottom = nodeTop + visualSize
                    if (index > 0 && nodeTop - gap > 0f) {
                        drawLine(railColor, Offset(x, 0f), Offset(x, nodeTop - gap), stroke, cap = StrokeCap.Round)
                    }
                    if (index < visibleRows.lastIndex && size.height > nodeBottom + gap) {
                        drawLine(railColor, Offset(x, nodeBottom + gap), Offset(x, size.height), stroke, cap = StrokeCap.Round)
                    }
                },
            ) {
                Box(Modifier.width(TimelineGutterWidth).height(TimelineRowHeight), contentAlignment = Alignment.Center) {
                    val pulse = rememberPulseAlpha(active)
                    when {
                        active -> Box(
                            Modifier.size(TimelineHaloSize).graphicsLayer { alpha = pulse }
                                .clip(CircleShape).background(colors.primary.copy(alpha = 0.12f)),
                            contentAlignment = Alignment.Center,
                        ) {
                            Icon(painterResource(iconRes), null, Modifier.size(12.dp), tint = colors.primary)
                        }
                        issue -> Box(
                            Modifier.size(TimelineHaloSize)
                                .clip(CircleShape).background(colors.error.copy(alpha = 0.10f)),
                            contentAlignment = Alignment.Center,
                        ) {
                            Icon(painterResource(iconRes), null, Modifier.size(12.dp), tint = colors.error)
                        }
                        else -> Icon(
                            painterResource(iconRes),
                            null,
                            Modifier.size(TimelineDoneIconSize),
                            tint = colors.onSurfaceVariant.copy(alpha = 0.72f),
                        )
                    }
                }
                Spacer(Modifier.width(TimelineGutterGap))
                Box(Modifier.weight(1f)) {
                    when (part) {
                        is ContentPart.Text -> Box(Modifier.padding(vertical = 4.dp)) {
                            CompositionLocalProvider(LocalContentColor provides colors.onSurfaceVariant) {
                                Text(
                                    part.text.trim(),
                                    style = MaterialTheme.typography.bodySmall,
                                    color = colors.onSurfaceVariant,
                                )
                            }
                        }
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
    val onExpandItem = LocalOnChatItemExpand.current
    var open by rememberSaveable(snapshot.chat.sessionId, calls.first().binding.callId) { mutableStateOf(false) }
    Column(Modifier.fillMaxWidth()) {
        Row(
            Modifier.fillMaxWidth().clip(thetaShape(Corner.TAG))
                .clickable(role = Role.Button, onClickLabel = strings.get(if (open) R.string.chat_collapse else R.string.chat_expand)) {
                    if (!open) onExpandItem()
                    open = !open
                }
                .heightIn(min = TimelineRowHeight),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Text(
                repeatedTitle(calls.first(), calls.size, snapshot.chat),
                Modifier.weight(1f),
                style = MaterialTheme.typography.bodyMedium.copy(fontSize = 13.5.sp),
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            ThetaExpandChevron(open, Modifier.padding(end = 4.dp).size(13.dp))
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

/** Single-row collapsed reasoning inside the work timeline; full text expands on demand. */
@Composable
private fun InlineThought(summary: String) {
    val strings = uiStrings()
    val colors = MaterialTheme.colorScheme
    val onExpandItem = LocalOnChatItemExpand.current
    var full by rememberSaveable(summary) { mutableStateOf(false) }
    Column(Modifier.fillMaxWidth()) {
        Row(
            Modifier.fillMaxWidth().clip(thetaShape(Corner.TAG))
                .clickable(role = Role.Button) {
                    if (!full) onExpandItem()
                    full = !full
                }
                .heightIn(min = TimelineRowHeight),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Text(
                strings.get(if (full) R.string.chat_hide_reasoning else R.string.chat_show_reasoning),
                Modifier.weight(1f),
                style = MaterialTheme.typography.bodyMedium.copy(fontSize = 13.5.sp),
                color = colors.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            ThetaExpandChevron(full, Modifier.padding(end = 4.dp).size(13.dp))
        }
        ThetaExpandable(full) {
            SelectionContainer {
                Text(
                    summary,
                    style = MaterialTheme.typography.bodySmall,
                    color = colors.onSurfaceVariant,
                    modifier = Modifier.padding(top = 2.dp, bottom = 8.dp),
                )
            }
        }
    }
}
