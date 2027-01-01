package io.github.bytejuno.thetacore.chat

import androidx.compose.ui.semantics.Role
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.luminance
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.clickable
import io.github.bytejuno.thetacore.agent.ledger.Status
import io.github.bytejuno.thetacore.agent.ledger.InvocationRecord
import io.github.bytejuno.thetacore.agent.ledger.Source
import androidx.compose.animation.core.*
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import io.github.bytejuno.thetacore.chat.markdown.MarkdownText
import io.github.bytejuno.thetacore.chat.markdown.MarkdownTone
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.MotionDurationScale
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import io.github.bytejuno.thetacore.R
import io.github.bytejuno.thetacore.chat.markdown.chatStepStyle
import io.github.bytejuno.thetacore.agent.protocol.ContentPart
import io.github.bytejuno.thetacore.ui.theme.Corner
import io.github.bytejuno.thetacore.ui.theme.thetaShape
import io.github.bytejuno.thetacore.uiStrings
import io.github.bytejuno.thetacore.ui.theme.LocalThetaThemeTokens
import io.github.bytejuno.thetacore.ui.theme.ThetaExpandChevron
import io.github.bytejuno.thetacore.ui.theme.ThetaExpandable
import io.github.bytejuno.thetacore.ui.theme.thetaPress
import io.github.bytejuno.thetacore.ui.theme.thetaIconPainter

internal val TimelineRowHeight = 32.dp
private val TimelineGutterWidth = 18.dp
private val TimelineGutterGap = 8.dp
private val TimelineHaloSize = 18.dp
private val TimelineDoneIconSize = 13.5.dp

@Composable
internal fun ChatCompactThinkingCard(indices: List<Int>, snapshot: ChatUiSnapshot, actions: ChatUiActions,
    showAssistantLabel: Boolean = true, qaOnly: Boolean = false, atLiveEdge: Boolean = true,
    activeAssistant: Boolean = false, answerReasoningIndex: Int? = null, keepOpen: Boolean = false,
    hasAnswer: Boolean = false, recovered: Set<String> = emptySet(),
    replyStarted: Boolean = snapshot.stream.isNotBlank(), assistantOverlay: Boolean = false) {
    val state = snapshot.chat
    val parts = remember(indices, state.messages, answerReasoningIndex, qaOnly, recovered, state.records, state.toolInputs, state.recoveries) {
        buildList {
            indices.forEach { index ->
                if (index != answerReasoningIndex) {
                    state.messages[index].parts.filterTo(this) { part ->
                        part.isTimelineContent() && (!qaOnly || when (part) {
                            is ContentPart.Reasoning -> false
                            is ContentPart.ToolCall -> part.binding.callId !in recovered && !part.canFoldInHistory(state)
                            else -> true
                        })
                    }
                }
            }
            if (answerReasoningIndex != null && !qaOnly) {
                state.messages[answerReasoningIndex].parts.filterTo(this) {
                    it is ContentPart.Reasoning && it.isTimelineContent()
                }
            }
        }
    }
    if (parts.isEmpty()) return
    val calls = parts.filterIsInstance<ContentPart.ToolCall>()
    val current = calls.firstOrNull { state.records[it.binding.callId]?.state == Status.RUNNING }
        ?: calls.firstOrNull { state.records[it.binding.callId]?.state?.terminal == false }
        ?: calls.firstOrNull { state.records[it.binding.callId] == null }
    val records = calls.mapNotNull { state.records[it.binding.callId] }
    val requiresAction = calls.any { call ->
        val id = call.binding.callId
        val record = state.records[id]
        record?.pending != null || record?.recoveryPending == true ||
            id in state.toolInputs || id in state.recoveries || record?.state == Status.WAITING_APPROVAL
    }
    val issues = calls.filter { call ->
        val record = state.records[call.binding.callId]
        record != null && record.state.terminal && !record.isTimelineSuccess() && record.callId !in recovered
    }
    val failures = issues.size
    val completed = records.count(InvocationRecord::isTimelineSuccess)
    // A reply reaches the live edge before its message is saved. Only fold the current
    // group, and let it become live again if the model continues with another tool.
    val streamingReply = atLiveEdge && state.active && !state.interruptedTurn && current == null && replyStarted
    val answered = hasAnswer || streamingReply
    val holdOpen = keepOpen && !streamingReply
    val working = state.active && (current != null || (atLiveEdge && !answered))
    val unresolved = current != null && !state.active
    // A settled failure belongs in the count once there's a reply. Don't fold uncertain
    // execution, a partially applied change or a warning into an ordinary history row.
    val needsReview = unresolved || (failures > 0 && (!answered || holdOpen)) ||
        records.any(InvocationRecord::needsTimelineReview)
    val strings = uiStrings()
    val rows = remember(parts, state.records, state.toolInputs, state.recoveries) { workRows(parts, state) }
    val repeated = rows.singleOrNull()?.takeIf { it.size > 1 }
    // Keep plugin and screenshot-observation work compact in every chat surface.
    // Ordinary host work and narration retain their existing reading behavior.
    val compactWork = calls.any { call ->
        val record = state.records[call.binding.callId]
        record?.input?.definition?.source in setOf(Source.THIRD_PARTY, Source.MCP) ||
            isScreenFrameTool(record?.input?.definition?.builtinToolKey) ||
            record?.isObservationFrame(state) == true
    }
    val compactLive = working && !state.interruptedTurn && (assistantOverlay || compactWork)
    // Keep completed work compact while the assistant is still composing its answer.
    // The current tool and progress remain in the summary row, while approvals and
    // uncertain execution still open through needsReview/requiresAction.
    val openByDefault = needsReview || (!compactLive && holdOpen)
    // Live and settled rows must not restore each other's expansion. A drained stream
    // and the persisted reply are the same settled row, even if saved on different frames.
    var manual by key(openByDefault, working) {
        rememberSaveable(state.sessionId, state.messageOffset + indices.first(),
            working, needsReview, requiresAction, failures) { mutableStateOf<Boolean?>(null) }
    }
    val expanded = requiresAction || (manual ?: openByDefault)
    fun name(call: ContentPart.ToolCall) =
        builtinToolTitle(call.name, state.records[call.binding.callId])?.let { strings.get(it) } ?: call.name
    val taskTitle = if (working && !expanded && current != null) {
        val fraction = state.toolProgress[current.binding.callId]?.fraction
            ?.takeIf { state.records[current.binding.callId]?.state == Status.RUNNING && it in 0f..1f }
        if (fraction == null) name(current)
        else strings.get(R.string.timeline_task_progress, name(current), (fraction * 100).toInt())
    } else null
    val summary = when {
        requiresAction -> strings.get(R.string.timeline_action, calls.size)
        failures > 0 && recovered.isNotEmpty() && !qaOnly -> strings.get(R.string.timeline_partial_recovery, failures, recovered.size)
        failures > 0 -> strings.get(R.string.timeline_issues, failures, calls.size)
        working && completed > 0 -> strings.get(R.string.timeline_finished_calls, completed)
        working -> strings.get(R.string.chat_shell_working, parts.size)
        unresolved -> strings.get(R.string.chat_tool_pending)
        recovered.isNotEmpty() && !qaOnly -> strings.get(R.string.timeline_recovered, calls.size, recovered.size)
        repeated != null -> repeatedTitle(calls.first(), repeated.size, state)
        else -> {
            val notes = indices.count { index -> index != answerReasoningIndex &&
                state.messages[index].parts.any { it is ContentPart.Text && it.text.isNotBlank() } }
            val thoughts = parts.count { it is ContentPart.Reasoning }
            workSummary(calls.size, thoughts, notes)
        }
    }
    val headerIcon = when {
        requiresAction -> R.drawable.ic_chat_task
        working -> R.drawable.ic_chat_thinking
        failures > 0 || needsReview || holdOpen -> R.drawable.ic_chat_task
        else -> R.drawable.ic_chat_check
    }
    ChatAssistantBody {
        Column {
            if (showAssistantLabel) ChatAssistantLabel(snapshot.historicalModel(indices.first()), active = activeAssistant)
            val single = parts.singleOrNull()
            if (single is ContentPart.Reasoning) {
                key(openByDefault, working) {
                    ChatReasoning(single.summary.orEmpty(), custom = snapshot.matchPart(single))
                }
                return@Column
            }
            if (single is ContentPart.ToolCall && !compactWork &&
                (!answered || current != null || needsReview || requiresAction)) {
                ChatStepTimeline(parts, snapshot, actions, rows = rows)
                return@Column
            }
            WorkSummaryRow(taskTitle ?: summary, headerIcon, expanded, working, requiresAction) { manual = !expanded }
            ThetaExpandable(expanded) {
                ChatStepTimeline(parts, snapshot, actions, rows = rows, live = working && !requiresAction,
                    settled = answered && !holdOpen && !working && !needsReview && !requiresAction)
            }
        }
    }
}

@Composable
internal fun MixedWorkSummary(parts: List<ContentPart>, snapshot: ChatUiSnapshot, actions: ChatUiActions) {
    val calls = parts.filterIsInstance<ContentPart.ToolCall>()
    val failures = calls.count { snapshot.chat.records[it.binding.callId]?.isTimelineSuccess() != true }
    val summary = if (failures > 0) uiStrings().get(R.string.timeline_issues, failures, calls.size)
        else workSummary(calls.size, parts.count { it is ContentPart.Reasoning },
            notes = if (parts.any { it is ContentPart.Text }) 1 else 0)
    var expanded by rememberSaveable(snapshot.chat.sessionId, calls.first().binding.callId) { mutableStateOf(false) }
    val icon = if (failures > 0) R.drawable.ic_chat_task else R.drawable.ic_chat_check
    WorkSummaryRow(summary, icon, expanded) { expanded = !expanded }
    ThetaExpandable(expanded) { ChatStepTimeline(parts, snapshot, actions, settled = true) }
}

@Composable
internal fun workSummary(toolCount: Int, thoughts: Int, notes: Int = 0): String {
    val strings = uiStrings()
    val tools = if (toolCount == 0) null else strings.get(
        if (toolCount == 1) R.string.timeline_tool else R.string.timeline_tools, toolCount)
    val detail = when {
        notes > 0 -> strings.get(if (notes == 1) R.string.timeline_note else R.string.timeline_notes, notes)
        thoughts > 0 -> strings.get(if (thoughts == 1) R.string.timeline_thought else R.string.timeline_thoughts, thoughts)
        else -> null
    }
    return if (tools != null && detail != null) strings.get(R.string.timeline_pair, tools, detail)
    else tools ?: detail.orEmpty()
}

@Composable
internal fun WorkSummaryRow(title: String, headerIcon: Int, expanded: Boolean, working: Boolean = false,
    requiresAction: Boolean = false, onToggle: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    val tint = if (requiresAction || working) colors.primary else colors.onSurfaceVariant
    val toggle = if (requiresAction) Modifier else Modifier.timelineToggle(expanded) { onToggle() }
    Row(Modifier.fillMaxWidth().then(toggle).heightIn(min = TimelineRowHeight).padding(vertical = 2.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(TimelineGutterGap)) {
        val pulse = rememberPulseAlpha(working && !requiresAction)
        Box(Modifier.width(TimelineGutterWidth), contentAlignment = Alignment.Center) {
            Icon(thetaIconPainter(headerIcon), null, Modifier.size(15.dp).graphicsLayer { alpha = pulse }, tint = tint)
        }
        Text(title, Modifier.weight(1f),
            style = MaterialTheme.typography.bodyMedium.chatStepStyle(),
            color = tint, maxLines = 1, softWrap = false, overflow = TextOverflow.Ellipsis)
        if (!requiresAction) ThetaExpandChevron(expanded, Modifier.padding(end = 4.dp).size(14.dp))
    }
}

@Composable
internal fun Modifier.timelineToggle(expanded: Boolean, onClick: () -> Unit): Modifier {
    val strings = uiStrings()
    val source = remember { MutableInteractionSource() }
    val onExpandItem = LocalOnChatItemExpand.current
    return clip(thetaShape(Corner.TAG)).thetaPress(true, source)
        .semantics {
            stateDescription = strings.get(if (expanded) R.string.chat_diagnostic_expanded else R.string.chat_diagnostic_collapsed)
        }
        .clickable(
            role = Role.Button,
            onClickLabel = strings.get(if (expanded) R.string.chat_collapse else R.string.chat_expand),
            interactionSource = source,
            indication = if (LocalThetaThemeTokens.current.hyper) null else ripple(),
        ) {
            if (!expanded) onExpandItem()
            onClick()
        }
}

@Composable
internal fun rememberPulseAlpha(working: Boolean): Float {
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
    parts: List<ContentPart>, snapshot: ChatUiSnapshot, actions: ChatUiActions,
    rows: List<WorkRow>? = null, live: Boolean = false, settled: Boolean = false,
) {
    val state = snapshot.chat
    val colors = MaterialTheme.colorScheme
    val isDark = colors.surface.luminance() < 0.5f
    val railColor = colors.onSurface.copy(alpha = if (isDark) 0.14f else 0.09f)
    val steps = if (rows == null) parts.filter(ContentPart::isTimelineContent) else parts
    // Track explicit disclosures only, never tool text. A new result must not fold a row
    // the reader has open into a repeat or the automatically hidden earlier steps.
    var reading by rememberSaveable(state.sessionId) { mutableStateOf(arrayListOf<String>()) }
    var openGroups by rememberSaveable(state.sessionId) { mutableStateOf(arrayListOf<String>()) }
    val pinned = remember(reading, openGroups) { (reading + openGroups).toSet() }
    val groups = if (live && reading.isNotEmpty()) remember(steps, rows, reading, state.records, state.toolInputs, state.recoveries) {
        workRows(steps, state, reading.toSet())
    } else rows ?: workRows(steps, state)
    val numbered = !live && groups.singleOrNull()?.let { it.size > 1 } == true
    val allRows = if (numbered) steps.indices.map { WorkRow(it) } else groups
    val earlier = if (live) earlierWorkRows(allRows, steps, state, pinned) else 0
    var showEarlier by rememberSaveable(state.sessionId) { mutableStateOf(false) }
    val skipped = if (showEarlier) 0 else earlier
    val visibleRows = allRows.subList(skipped, allRows.size)
    Column(Modifier.fillMaxWidth()) {
        if (earlier > 0) {
            val strings = uiStrings()
            Row(
                Modifier.fillMaxWidth().timelineToggle(showEarlier) { showEarlier = !showEarlier }
                    .heightIn(min = TimelineRowHeight),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(TimelineGutterGap),
            ) {
                ThetaExpandChevron(showEarlier, Modifier.width(TimelineGutterWidth).height(14.dp))
                Text(strings.get(R.string.timeline_earlier, allRows[earlier].first),
                    style = MaterialTheme.typography.labelMedium, color = colors.onSurfaceVariant)
            }
        }
        visibleRows.forEachIndexed { index, row ->
            val part = steps[row.first]
            val tool = part as? ContentPart.ToolCall
            val record = tool?.let { state.records[it.binding.callId] }
            val active = state.active && tool != null && record?.state?.terminal != true
            val success = record?.isTimelineSuccess() == true
            val issue = record != null && record.state.terminal && !success
            val alert = issue && !settled
            val segment = when {
                alert -> colors.error.copy(alpha = 0.55f)
                active -> colors.primary.copy(alpha = 0.65f)
                success -> colors.primary.copy(alpha = 0.28f)
                else -> railColor
            }
            val hasHalo = active || alert
            val iconRes = when (part) {
                is ContentPart.Reasoning -> R.drawable.ic_chat_thinking
                is ContentPart.ToolCall -> if (alert) R.drawable.ic_chat_error else timelineToolIconRes(record?.input?.definition?.toolKey)
                else -> R.drawable.ic_chat_task
            }
            key(tool?.binding?.callId ?: row.first) {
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
                        drawLine(segment, Offset(x, 0f), Offset(x, nodeTop - gap), stroke, cap = StrokeCap.Round)
                    }
                    if (index < visibleRows.lastIndex && size.height > nodeBottom + gap) {
                        drawLine(segment, Offset(x, nodeBottom + gap), Offset(x, size.height), stroke, cap = StrokeCap.Round)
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
                            Icon(thetaIconPainter(iconRes), null, Modifier.size(12.dp), tint = colors.primary)
                        }
                        alert -> Box(
                            Modifier.size(TimelineHaloSize)
                                .clip(CircleShape).background(colors.error.copy(alpha = 0.10f)),
                            contentAlignment = Alignment.Center,
                        ) {
                            Icon(thetaIconPainter(iconRes), null, Modifier.size(12.dp), tint = colors.error)
                        }
                        else -> Icon(
                            thetaIconPainter(iconRes),
                            null,
                            Modifier.size(TimelineDoneIconSize),
                            tint = colors.onSurfaceVariant.copy(alpha = 0.72f),
                        )
                    }
                }
                Spacer(Modifier.width(TimelineGutterGap))
                Box(Modifier.weight(1f)) {
                    when (part) {
                        is ContentPart.Text -> Box(Modifier.heightIn(min = TimelineRowHeight).padding(vertical = 5.dp)) {
                            val custom = snapshot.matchPart(part)
                            if (custom != null) custom.renderer.Render(custom.view) else MarkdownText(part.text.trim(), MarkdownTone.Thinking)
                        }
                        is ContentPart.Reasoning -> ChatReasoning(part.summary.orEmpty(), inline = true, custom = snapshot.matchPart(part))
                        is ContentPart.ToolCall -> {
                            val id = part.binding.callId
                            if (row.size == 1) TimelineCall(part, snapshot, actions, if (numbered) row.first + 1 else null,
                                settledIssue = settled && issue, onDisclosure = { open ->
                                    reading = reading.withDisclosure(id, open)
                                })
                            else RepeatedCalls(steps.subList(row.first, row.first + row.size)
                                .filterIsInstance<ContentPart.ToolCall>(), snapshot, actions, id in openGroups) { open ->
                                openGroups = openGroups.withDisclosure(id, open)
                            }
                        }
                        else -> Unit
                    }
                }
            }
            }
        }
    }
}

private fun List<String>.withDisclosure(id: String, open: Boolean) =
    ArrayList(filterNot { it == id }).apply { if (open) add(id) }

@Composable
private fun repeatedTitle(call: ContentPart.ToolCall, count: Int, state: ChatState): String {
    val strings = uiStrings()
    val name = builtinToolTitle(call.name, state.records[call.binding.callId])?.let { strings.get(it) } ?: call.name
    return strings.get(R.string.timeline_repeats, name, count)
}

@Composable
private fun RepeatedCalls(calls: List<ContentPart.ToolCall>, snapshot: ChatUiSnapshot, actions: ChatUiActions,
    open: Boolean, onDisclosure: (Boolean) -> Unit) {
    val strings = uiStrings()
    Column(Modifier.fillMaxWidth()) {
        Row(
            Modifier.fillMaxWidth().timelineToggle(open) { onDisclosure(!open) }
                .heightIn(min = TimelineRowHeight),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Text(
                repeatedTitle(calls.first(), calls.size, snapshot.chat),
                Modifier.weight(1f),
                style = MaterialTheme.typography.bodyMedium.chatStepStyle(),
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
private fun TimelineCall(call: ContentPart.ToolCall, snapshot: ChatUiSnapshot, actions: ChatUiActions, number: Int?,
    settledIssue: Boolean = false, onDisclosure: ((Boolean) -> Unit)? = null) {
    val state = snapshot.chat
    val id = call.binding.callId
    ToolCard(call, state.records[id], state.toolProgress[id], state.toolInputs[id],
        state.recoveries[id], snapshot.approval.allowRootLongTerm, actions,
        inTimeline = true, durationMillis = state.timelineTiming?.durations?.get(id), callNumber = number,
        settledIssue = settledIssue, onDisclosure = onDisclosure, renderCustom = { snapshot.CustomToolContent(call) })
}
