package io.github.bytejuno.thetacore.chat

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.animateContentSize
import androidx.compose.animation.core.tween
import io.github.bytejuno.thetacore.ui.theme.*
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.Role as SemanticsRole
import androidx.compose.ui.unit.dp
import io.github.bytejuno.thetacore.R
import io.github.bytejuno.thetacore.uiStrings
import io.github.bytejuno.thetacore.agent.ledger.Status
import io.github.bytejuno.thetacore.agent.protocol.*
import io.github.bytejuno.thetacore.agent.run.RunState
import io.github.bytejuno.thetacore.chat.markdown.MarkdownText
import top.yukonga.miuix.kmp.squircle.squircleSurface
import top.yukonga.miuix.kmp.utils.overScrollVertical

private sealed interface ReadingTimelineEntry {
    val role: Role
    data class Single(val messageIndex: Int, override val role: Role) : ReadingTimelineEntry
    data class CompletedToolGroup(val messageIndices: List<Int>, val toolCount: Int) : ReadingTimelineEntry {
        override val role: Role get() = Role.ASSISTANT
    }
}

private fun isCollapsibleCompletedToolMessage(message: Message, state: ChatState): Boolean {
    if (message.role != Role.ASSISTANT) return false
    val timelineParts = message.parts.filter(ContentPart::isTimelineContent)
    if (timelineParts.isEmpty() || timelineParts.any { it !is ContentPart.ToolCall }) return false
    return timelineParts.filterIsInstance<ContentPart.ToolCall>().all { call ->
        val record = state.records[call.binding.callId]
        record != null &&
            record.state == Status.SUCCEEDED &&
            !forceToolExpanded(record, state.toolInputs[call.binding.callId] != null) &&
            state.recoveries[call.binding.callId] == null &&
            record.input.definition?.toolKey != IMAGE_TOOL_KEY
    }
}

private fun buildTimelineEntries(visibleIndices: List<Int>, state: ChatState): List<ReadingTimelineEntry> = buildList {
    var cursor = 0
    while (cursor < visibleIndices.size) {
        val start = cursor
        var tools = 0
        while (cursor < visibleIndices.size && isCollapsibleCompletedToolMessage(state.messages[visibleIndices[cursor]], state)) {
            tools += state.messages[visibleIndices[cursor]].parts.count { it is ContentPart.ToolCall }
            cursor++
        }
        val runLen = cursor - start
        if (runLen >= 2) {
            add(ReadingTimelineEntry.CompletedToolGroup(visibleIndices.subList(start, cursor), tools))
        } else if (runLen == 1) {
            val idx = visibleIndices[start]
            add(ReadingTimelineEntry.Single(idx, state.messages[idx].role))
        } else {
            val idx = visibleIndices[cursor]
            add(ReadingTimelineEntry.Single(idx, state.messages[idx].role))
            cursor++
        }
    }
}

@Composable
internal fun ColumnScope.ChatReadingFlow(snapshot: ChatUiSnapshot, actions: ChatUiActions,
    entryFeedback: (@Composable () -> Unit)? = null) {
    val identity = readingMotionIdentity(snapshot)
    AnimatedContent(snapshot, modifier = Modifier.weight(1f).fillMaxWidth(),
        contentKey = ::readingMotionIdentity, transitionSpec = { thetaSessionCrossfade() }) { page ->
        ThetaMotionTarget(readingMotionIdentity(page) == identity, Modifier.fillMaxSize()) {
            Column(Modifier.fillMaxSize()) { ChatReadingTimeline(page, actions, entryFeedback) }
        }
    }
}

internal fun readingMotionIdentity(snapshot: ChatUiSnapshot) = snapshot.chat.sessionId to
    (!snapshot.chat.loading && snapshot.chat.messages.isEmpty())

@Composable
private fun ColumnScope.ChatReadingTimeline(snapshot: ChatUiSnapshot, actions: ChatUiActions,
    entryFeedback: (@Composable () -> Unit)?) {
    val strings = uiStrings()
    val state = snapshot.chat
    // Equal history pages can contain fresh message instances used to locate fork points.
    val visibleIndices = remember(state.messages) {
        state.messages.indices.filter { state.messages[it].parts.any(ContentPart::isTimelineContent) }
    }
    val timelineEntries = remember(visibleIndices, state.records, state.toolInputs, state.recoveries) {
        buildTimelineEntries(visibleIndices, state)
    }
    val stream = snapshot.stream
    val listState = rememberLazyListState()
    val tokens = io.github.bytejuno.thetacore.ui.theme.LocalThetaThemeTokens.current
    LaunchedEffect(state.messages.size, stream.isNotEmpty(), state.active, state.error, snapshot.draft.error, state.pending) {
        if (!state.showingOlder && listState.layoutInfo.totalItemsCount > 0)
            listState.animateScrollToItem(listState.layoutInfo.totalItemsCount - 1)
    }
    if (state.loading) LinearProgressIndicator(Modifier.fillMaxWidth())
    LazyColumn(
        Modifier.weight(1f).fillMaxWidth().then(if (tokens.hyper) Modifier.overScrollVertical() else Modifier),
        state = listState,
        contentPadding = PaddingValues(top = 8.dp, bottom = 12.dp),
        verticalArrangement = Arrangement.spacedBy(tokens.messageGap),
    ) {
        if (state.personaUnavailable) item { Text(strings.get(R.string.chat_persona_unavailable)) }
        if (state.personaRecovered) item { Text(strings.get(R.string.chat_persona_recovered)) }
        if (state.older != null && !state.active && !state.pending) item {
            TextButton(onClick = { actions.older() }) { Text(strings.get(R.string.chat_older)) }
        }
        if (state.showingOlder) item {
            TextButton(onClick = { actions.latest() }) { Text(strings.get(R.string.chat_latest)) }
        }
        if (!state.loading && state.messages.isEmpty()) item {
            Box(Modifier.fillMaxWidth(), contentAlignment = androidx.compose.ui.Alignment.Center) {
                // Center in a tall viewport, but let the entire welcome page scroll in a short one.
                Spacer(Modifier.fillParentMaxHeight(0.85f))
                ChatWelcome(snapshot.models.catalog.bindings.activeChatModelRef == null, actions)
            }
        }
        itemsIndexed(timelineEntries) { position, entry ->
            val previousRole = timelineEntries.getOrNull(position - 1)?.role
            when (entry) {
                is ReadingTimelineEntry.Single -> ChatMessage(
                    state.messages[entry.messageIndex],
                    snapshot,
                    actions,
                    showAssistantLabel = previousRole != Role.ASSISTANT,
                )
                is ReadingTimelineEntry.CompletedToolGroup -> CompletedToolGroupRow(
                    entry = entry,
                    snapshot = snapshot,
                    actions = actions,
                    showAssistantLabel = previousRole != Role.ASSISTANT,
                )
            }
        }
        if (state.recoveries.isNotEmpty()) item { io.github.bytejuno.thetacore.entry.QuickCaptureRecoveryCards(snapshot, actions) }

        if (state.journal.isNotEmpty() || state.olderJournal != null) item {
            ChatReplyArchiveCard(state, actions)
        }
        if (!state.active && !state.pending && (state.checkpoint != null || state.reconciliation != null ||
                state.result?.state in setOf(RunState.PAUSED, RunState.FAILED))) item {
            ChatRecoveryCard(state) { token, action, window, confirmed ->
                actions.recover(token, action, window, confirmed)
            }
        }
        if (stream.isNotEmpty()) item {
            if (visibleIndices.lastOrNull()?.let { state.messages[it].role } != Role.ASSISTANT) ChatAssistantLabel()
            ChatAssistantBody { MarkdownText(stream) }
        }
        if (!state.active && state.scheduledRecoveries.isNotEmpty()) item { ScheduledRecoveryCards(state, actions.resolve) }
        state.reasoningAdjustment?.let { adjustment -> item { ChatReasoningNotice(adjustment) } }
        if (state.notice != null || chatDiagnostic(state) != null) item {
            Column {
                state.notice?.let { Text(strings.get(it), style = MaterialTheme.typography.bodyMedium) }
                ChatDiagnostics(state)
            }
        }
        if (entryFeedback != null) item { entryFeedback() }
        chatRunIndicatorLabel(state)?.let { label -> item { ChatRunIndicator(label) } }
        state.error?.let { error -> item { Text(strings.get(error), color = MaterialTheme.colorScheme.error) } }
        if (state.pending && !state.active && state.records.values.none { it.pending != null }) item {
            if (state.pendingUnattended) Text(strings.get(R.string.automation_pending_session))
            else TextButton(onClick = { actions.continueSavedStep() }) { Text(strings.get(R.string.chat_finish_saved)) }
        }
        snapshot.draft.error?.let { error -> item {
            Text(if (error == R.string.chat_image_limit) strings.get(error, MAX_USER_IMAGES_PER_MESSAGE) else strings.get(error),
                color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
        } }
    }
}

@Composable
private fun CompletedToolGroupRow(
    entry: ReadingTimelineEntry.CompletedToolGroup,
    snapshot: ChatUiSnapshot,
    actions: ChatUiActions,
    showAssistantLabel: Boolean,
) {
    val strings = uiStrings()
    val tokens = io.github.bytejuno.thetacore.ui.theme.LocalThetaThemeTokens.current
    val state = snapshot.chat
    var expanded by rememberSaveable(state.sessionId, entry.messageIndices.first()) { mutableStateOf(false) }
    ChatAssistantBody {
        Column(verticalArrangement = Arrangement.spacedBy(tokens.smallGap)) {
            if (showAssistantLabel) ChatAssistantLabel()
            val summaryRow: @Composable () -> Unit = {
                Row(
                    Modifier.heightIn(min = 48.dp).padding(horizontal = if (tokens.hyper) 14.dp else 12.dp, vertical = 8.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Icon(painterResource(R.drawable.ic_chat_task), null, Modifier.size(15.dp), tint = tokens.onCapsule)
                    Text(
                        strings.get(R.string.chat_tool_steps_completed, entry.toolCount),
                        style = MaterialTheme.typography.labelMedium,
                    )
                    ThetaExpandChevron(expanded, Modifier.size(14.dp))
                }
            }
            if (tokens.hyper) {
                Box(
                    Modifier
                        .squircleSurface(color = tokens.capsuleContainer, cornerRadius = tokens.statusCorner)
                        .clickable(role = SemanticsRole.Button, onClick = { expanded = !expanded }),
                ) {
                    CompositionLocalProvider(LocalContentColor provides tokens.onCapsule) { summaryRow() }
                }
            } else {
                Surface(
                    onClick = { expanded = !expanded },
                    shape = tokens.capsule,
                    color = tokens.capsuleContainer,
                    contentColor = tokens.onCapsule,
                ) { summaryRow() }
            }
            ThetaExpandable(expanded, spacing = tokens.smallGap) {
                Column(verticalArrangement = Arrangement.spacedBy(tokens.smallGap)) {
                    entry.messageIndices.forEach { messageIndex ->
                        state.messages[messageIndex].parts.filterIsInstance<ContentPart.ToolCall>().forEach { call ->
                            ToolCard(
                                call,
                                state.records[call.binding.callId],
                                state.toolProgress[call.binding.callId],
                                state.toolInputs[call.binding.callId],
                                state.recoveries[call.binding.callId],
                                snapshot.approval.allowRootLongTerm,
                                actions,
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun ChatReplyArchiveCard(state: ChatState, actions: ChatUiActions) {
    val strings = uiStrings()
    val colors = MaterialTheme.colorScheme
    var expanded by rememberSaveable(state.sessionId) { mutableStateOf(false) }
    Surface(
        onClick = { expanded = !expanded },
        shape = RoundedCornerShape(24.dp),
        color = colors.surfaceContainerLow,
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(Modifier.animateContentSize(tween(ThetaMotion.EXPAND)).padding(horizontal = 14.dp, vertical = 10.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(
                Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Text(
                    strings.get(R.string.chat_reply_archive),
                    style = MaterialTheme.typography.labelLarge,
                    color = colors.onSurfaceVariant,
                    modifier = Modifier.weight(1f),
                )
                if (state.journal.isNotEmpty()) {
                    Surface(shape = CircleShape, color = colors.surfaceContainerHigh) {
                        Text(
                            state.journal.size.toString(),
                            Modifier.padding(horizontal = 8.dp, vertical = 2.dp),
                            style = MaterialTheme.typography.labelSmall,
                            color = colors.onSurfaceVariant,
                        )
                    }
                }
                ThetaExpandChevron(expanded, Modifier.size(16.dp))
            }
            ThetaExpandable(expanded, spacing = 8.dp) {
                Text(
                    strings.get(R.string.chat_reply_archive_notice),
                    style = MaterialTheme.typography.bodySmall,
                    color = colors.onSurfaceVariant,
                )
                if (state.olderJournal != null && !state.active) {
                    TextButton(onClick = { actions.olderReplies() }) {
                        Text(strings.get(R.string.chat_reply_older))
                    }
                }
                state.journal.forEachIndexed { index, reply ->
                    if (index > 0) HorizontalDivider(color = colors.outlineVariant.copy(alpha = 0.55f))
                    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        Text(
                            strings.get(replyReason(reply.reason)),
                            style = MaterialTheme.typography.labelMedium,
                            color = colors.onSurfaceVariant,
                        )
                        reply.partial.parts.forEach { part ->
                            when (part) {
                                is ContentPart.Text -> ChatAssistantBody { MarkdownText(part.text) }
                                is ContentPart.Reasoning -> part.summary?.let { ChatReasoning(it) }
                                else -> Unit
                            }
                        }
                    }
                }
            }
        }
    }
}
