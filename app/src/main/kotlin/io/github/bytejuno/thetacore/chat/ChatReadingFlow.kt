package io.github.bytejuno.thetacore.chat

import androidx.compose.foundation.BorderStroke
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
import androidx.compose.ui.unit.dp
import io.github.bytejuno.thetacore.R
import io.github.bytejuno.thetacore.uiStrings
import io.github.bytejuno.thetacore.agent.protocol.*
import io.github.bytejuno.thetacore.agent.run.RunState
import io.github.bytejuno.thetacore.chat.markdown.MarkdownText

@Composable
internal fun ColumnScope.ChatReadingFlow(snapshot: ChatUiSnapshot, actions: ChatUiActions,
    entryFeedback: (@Composable () -> Unit)? = null) {
    val strings = uiStrings()
    val state = snapshot.chat
    // Equal history pages can contain fresh message instances used to locate fork points.
    val visibleIndices = remember(state.messages) {
        state.messages.indices.filter { state.messages[it].parts.any(ContentPart::isTimelineContent) }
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
        Modifier.weight(1f).fillMaxWidth(),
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
        itemsIndexed(visibleIndices) { position, index ->
            val previous = visibleIndices.getOrNull(position - 1)?.let { state.messages[it] }
            ChatMessage(state.messages[index], snapshot, actions, showAssistantLabel = previous?.role != Role.ASSISTANT)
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
        if (state.active) item { Text(strings.get(if (state.records.values.any { it.pending != null })
            R.string.chat_tool_approval else R.string.chat_running)) }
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
private fun ChatReplyArchiveCard(state: ChatState, actions: ChatUiActions) {
    val strings = uiStrings()
    val colors = MaterialTheme.colorScheme
    var expanded by rememberSaveable(state.sessionId) { mutableStateOf(false) }
    Surface(
        onClick = { expanded = !expanded },
        shape = RoundedCornerShape(16.dp),
        color = colors.surfaceContainerLow,
        border = BorderStroke(0.7.dp, colors.outlineVariant.copy(alpha = 0.7f)),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(Modifier.padding(horizontal = 14.dp, vertical = 10.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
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
                Icon(
                    painterResource(if (expanded) R.drawable.ic_chat_chevron_down else R.drawable.ic_settings_chevron),
                    null,
                    Modifier.size(16.dp),
                    tint = colors.onSurfaceVariant,
                )
            }
            if (expanded) {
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
