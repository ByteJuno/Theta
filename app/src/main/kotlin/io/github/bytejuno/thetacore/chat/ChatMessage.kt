package io.github.bytejuno.thetacore.chat

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import io.github.bytejuno.thetacore.R
import io.github.bytejuno.thetacore.uiStrings
import io.github.bytejuno.thetacore.agent.protocol.*
import io.github.bytejuno.thetacore.chat.markdown.MarkdownText
import io.github.bytejuno.thetacore.ui.theme.LocalThetaThemeTokens

internal fun ContentPart.isVisibleReplyContent(): Boolean = when (this) {
    is ContentPart.Text -> text.isNotBlank()
    is ContentPart.Media -> true
    is ContentPart.Reasoning -> !summary.isNullOrBlank()
    is ContentPart.ToolCall, is ContentPart.ToolResult -> false
}

internal fun ContentPart.isTimelineContent(): Boolean = this is ContentPart.ToolCall || isVisibleReplyContent()

@Composable
internal fun ChatMessage(message: Message, snapshot: ChatUiSnapshot, actions: ChatUiActions, showAssistantLabel: Boolean = true) {
    val tokens = LocalThetaThemeTokens.current
    val state = snapshot.chat
    val body: @Composable () -> Unit = {
        Column(verticalArrangement = Arrangement.spacedBy(tokens.smallGap)) {
            message.parts.forEach { part ->
                if (!part.isTimelineContent()) return@forEach
                when (part) {
                    is ContentPart.Text -> if (message.role == Role.USER) SentDocumentText(part.text) else MarkdownText(part.text)
                    is ContentPart.Media -> UserChatImage(part.blob, state.sessionId, actions.userImage)
                    is ContentPart.Reasoning -> part.summary?.let { ChatReasoning(it) }
                    is ContentPart.ToolCall -> ToolCard(part, state.records[part.binding.callId], state.toolProgress[part.binding.callId],
                        state.toolInputs[part.binding.callId], state.recoveries[part.binding.callId], snapshot.approval.allowRootLongTerm, actions)
                    is ContentPart.ToolResult -> Unit
                }
            }
        }
    }
    val showActions = message.parts.any(ContentPart::isVisibleReplyContent)
    if (message.role == Role.USER) Column(
        Modifier.fillMaxWidth(),
        horizontalAlignment = Alignment.End,
        verticalArrangement = Arrangement.spacedBy(2.dp),
    ) {
        Surface(
            color = tokens.userBubbleContainer,
            contentColor = tokens.onUserBubble,
            shape = tokens.bubbleShape,
            modifier = Modifier.widthIn(max = 520.dp).padding(start = 48.dp),
        ) {
            Box(Modifier.padding(horizontal = 15.dp, vertical = 10.dp)) { body() }
        }
        if (showActions) ChatMessageActions(message, snapshot, actions)
    } else ChatAssistantBody {
        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
            if (showAssistantLabel && message.role == Role.ASSISTANT) ChatAssistantLabel()
            body()
            if (showActions) ChatMessageActions(message, snapshot, actions)
        }
    }
}

@Composable
internal fun ChatReasoning(summary: String) {
    val strings = uiStrings()
    val colors = MaterialTheme.colorScheme
    val tokens = LocalThetaThemeTokens.current
    var expanded by rememberSaveable { mutableStateOf(false) }
    Surface(
        onClick = { expanded = !expanded },
        shape = if (tokens.hyper) tokens.cardShape else tokens.statusShape,
        color = tokens.capsuleContainer,
    ) {
        Column(Modifier.heightIn(min = 48.dp).padding(horizontal = 12.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp, Alignment.CenterVertically)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                Text(
                    strings.get(if (expanded) R.string.chat_hide_reasoning else R.string.chat_show_reasoning),
                    style = MaterialTheme.typography.labelMedium,
                    color = tokens.onCapsule,
                )
                Icon(
                    painterResource(if (expanded) R.drawable.ic_chat_chevron_down else R.drawable.ic_settings_chevron),
                    null,
                    Modifier.size(14.dp),
                    tint = tokens.onCapsule,
                )
            }
            if (expanded) {
                Row(Modifier.fillMaxWidth().height(IntrinsicSize.Min), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    Box(Modifier.width(2.5.dp).fillMaxHeight().background(colors.primary.copy(alpha = 0.45f), RoundedCornerShape(2.dp)))
                    SelectionContainer {
                        Text(summary, style = MaterialTheme.typography.bodySmall, color = tokens.onCapsule)
                    }
                }
            }
        }
    }
}

@Composable
internal fun ChatWelcome(needsProvider: Boolean, actions: ChatUiActions) {
    val strings = uiStrings()
    val colors = MaterialTheme.colorScheme
    Column(
        Modifier.fillMaxWidth().padding(horizontal = 24.dp, vertical = 32.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        Image(painterResource(R.drawable.ic_theta_mark), null, Modifier.size(60.dp))
        Text(strings.get(R.string.reading_welcome), style = MaterialTheme.typography.headlineSmall,
            color = colors.onSurface, textAlign = TextAlign.Center)
        Text(strings.get(if (needsProvider) R.string.reading_welcome_setup else R.string.reading_welcome_detail),
            style = MaterialTheme.typography.bodyMedium, color = colors.onSurfaceVariant, textAlign = TextAlign.Center)
        if (needsProvider) Button(
            onClick = actions.providers,
            shape = RoundedCornerShape(14.dp),
            contentPadding = PaddingValues(horizontal = 20.dp, vertical = 12.dp),
        ) {
            Text(strings.get(R.string.providers_connect))
        }
    }
}
