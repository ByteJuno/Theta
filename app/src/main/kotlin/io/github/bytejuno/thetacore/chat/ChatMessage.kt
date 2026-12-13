package io.github.bytejuno.thetacore.chat

import io.github.bytejuno.thetacore.ui.theme.hyperPressScale
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.animation.animateContentSize
import androidx.compose.animation.core.tween
import io.github.bytejuno.thetacore.ui.theme.*
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.Role as SemanticsRole
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import io.github.bytejuno.thetacore.R
import io.github.bytejuno.thetacore.uiStrings
import io.github.bytejuno.thetacore.agent.protocol.*
import io.github.bytejuno.thetacore.chat.markdown.MarkdownText
import io.github.bytejuno.thetacore.ui.theme.LocalThetaThemeTokens
import io.github.bytejuno.thetacore.ui.theme.ThetaPrimaryButton
import top.yukonga.miuix.kmp.squircle.squircleSurface

internal fun ContentPart.isVisibleReplyContent(): Boolean = when (this) {
    is ContentPart.Text -> text.isNotBlank()
    is ContentPart.Media -> true
    is ContentPart.Reasoning -> !summary.isNullOrBlank()
    is ContentPart.ToolCall, is ContentPart.ToolResult, is ContentPart.Opaque -> false
}

internal fun ContentPart.isTimelineContent(): Boolean = this is ContentPart.ToolCall || isVisibleReplyContent()

@Composable
internal fun ChatMessage(
    message: Message,
    snapshot: ChatUiSnapshot,
    actions: ChatUiActions,
    showAssistantLabel: Boolean = true,
    hideIntermediateReasoning: Boolean = false,
) {
    val tokens = LocalThetaThemeTokens.current
    val strings = uiStrings()
    val state = snapshot.chat
    val isLongUserText = remember(message) { isLongUserMessage(message) }
    var userExpanded by rememberSaveable(state.sessionId, message.hashCode()) { mutableStateOf(false) }

    val body: @Composable () -> Unit = {
        Column(verticalArrangement = Arrangement.spacedBy(tokens.smallGap)) {
            message.parts.forEach { part ->
                if (!part.isTimelineContent()) return@forEach
                val partRecord = (part as? ContentPart.ToolCall)?.let { state.records[it.binding.callId] }
                val customPartView = if (snapshot.messagePartRenderers.isNotEmpty()) {
                    buildChatMessagePartView(state.sessionId, message, part, partRecord)
                } else null
                val customRenderer = customPartView?.let { findMatchingPartRenderer(snapshot.messagePartRenderers, it) }
                if (customRenderer != null) {
                    customRenderer.Render(customPartView)
                } else when (part) {
                    is ContentPart.Text -> if (message.role == Role.USER) {
                        val displayText = if (isLongUserText && !userExpanded) clipLongUserText(part.text) else part.text
                        SentDocumentText(displayText)
                    } else MarkdownText(part.text)
                    is ContentPart.Media -> UserChatImage(part.blob, state.sessionId, actions.userImage)
                    is ContentPart.Reasoning -> if (!hideIntermediateReasoning) part.summary?.let { ChatReasoning(it) }
                    is ContentPart.ToolCall -> ToolCard(part, state.records[part.binding.callId], state.toolProgress[part.binding.callId],
                        state.toolInputs[part.binding.callId], state.recoveries[part.binding.callId], snapshot.approval.allowRootLongTerm, actions)
                    is ContentPart.ToolResult, is ContentPart.Opaque -> Unit
                }
            }
            if (isLongUserText) {
                Text(
                    strings.get(if (userExpanded) R.string.chat_nav_collapse_message else R.string.chat_nav_expand_message),
                    style = MaterialTheme.typography.labelMedium,
                    color = LocalContentColor.current.copy(alpha = 0.85f),
                    modifier = Modifier
                        .clip(RoundedCornerShape(10.dp))
                        .clickable(role = SemanticsRole.Button) { userExpanded = !userExpanded }
                        .heightIn(min = 44.dp)
                        .padding(horizontal = 4.dp, vertical = 12.dp),
                )
            }
        }
    }
    val showActions = message.parts.any(ContentPart::isVisibleReplyContent)
    if (message.role == Role.USER) {
        var editing by remember(state.sessionId, message) { mutableStateOf(false) }
        Column(Modifier.fillMaxWidth(), horizontalAlignment = Alignment.End) {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End,
                verticalAlignment = Alignment.Bottom) {
                if (showActions) ChatMessageActions(message, snapshot, actions) { editing = true }
                // Reserve the menu target before measuring the bubble. Short prompts wrap to content.
                val bubbleWidth = Modifier.weight(1f, fill = false).widthIn(max = 520.dp)
                if (tokens.hyper) {
                    WithSafeSquircle {
                        Box(
                            bubbleWidth
                                .squircleSurface(
                                    color = tokens.userBubbleContainer,
                                    topStart = tokens.bubbleCorner,
                                    topEnd = tokens.bubbleCorner,
                                    bottomStart = tokens.bubbleCorner,
                                    bottomEnd = (8 * tokens.cornerScale).dp,
                                )
                                .padding(horizontal = 15.dp, vertical = 10.dp),
                        ) {
                            CompositionLocalProvider(LocalContentColor provides tokens.onUserBubble) { body() }
                        }
                    }
                } else {
                    Surface(
                        color = tokens.userBubbleContainer,
                        contentColor = tokens.onUserBubble,
                        shape = tokens.bubbleShape,
                        modifier = bubbleWidth,
                    ) {
                        Box(Modifier.padding(horizontal = 15.dp, vertical = 10.dp)) { body() }
                    }
                }
            }
            if (editing) ChatResendEditor(message, snapshot, actions) { editing = false }
        }
    } else ChatReplyLayout(snapshot, showAssistantLabel && message.role == Role.ASSISTANT) {
        body()
        if (showActions) ChatMessageActions(message, snapshot, actions)
    }
}

// Keep the first line in place when a streaming answer becomes a saved message.
@Composable
internal fun ChatReplyLayout(snapshot: ChatUiSnapshot, showLabel: Boolean, content: @Composable () -> Unit) {
    ChatAssistantBody {
        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
            if (showLabel) ChatAssistantLabel(
                snapshot.models.catalog.model(snapshot.models.catalog.bindings.activeChatModelRef)?.label)
            content()
        }
    }
}

@Composable
internal fun ChatReasoning(summary: String) {
    val strings = uiStrings()
    val colors = MaterialTheme.colorScheme
    val isDark = colors.surface.luminance() < 0.5f
    val tokens = LocalThetaThemeTokens.current
    var expanded by rememberSaveable { mutableStateOf(false) }
    val inner: @Composable () -> Unit = {
        Column(Modifier.animateContentSize(thetaContentSizeSpec(tokens.uiStyle)).heightIn(min = 48.dp).padding(horizontal = 14.dp, vertical = 10.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp, Alignment.CenterVertically)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                Text(
                    strings.get(if (expanded) R.string.chat_hide_reasoning else R.string.chat_show_reasoning),
                    style = MaterialTheme.typography.labelMedium,
                    color = tokens.onCapsule,
                )
                ThetaExpandChevron(expanded, Modifier.size(14.dp))
            }
            ThetaExpandable(expanded) {
                Row(Modifier.fillMaxWidth().height(IntrinsicSize.Min), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    Box(Modifier.width(2.5.dp).fillMaxHeight().background(colors.primary.copy(alpha = 0.45f), RoundedCornerShape(2.dp)))
                    SelectionContainer {
                        Text(summary, style = MaterialTheme.typography.bodySmall, color = tokens.onCapsule)
                    }
                }
            }
        }
    }
    if (tokens.hyper) {
        val source = remember { MutableInteractionSource() }
        WithSafeSquircle {
            Box(
                Modifier.hyperPressScale(true, source)
                    .squircleSurface(color = tokens.capsuleContainer, cornerRadius = tokens.cardCorner)
                    .clickable(role = SemanticsRole.Button, interactionSource = source, indication = null, onClick = { expanded = !expanded }),
            ) {
                CompositionLocalProvider(LocalContentColor provides tokens.onCapsule) { inner() }
            }
        }
    } else {
        Surface(
            onClick = { expanded = !expanded },
            shape = tokens.capsule,
            color = if (isDark) colors.surfaceContainerLow else colors.surfaceContainerLowest,
            border = BorderStroke(0.7.dp, colors.outlineVariant.copy(alpha = if (isDark) 0.36f else 0.5f)),
        ) { inner() }
    }
}

@Composable
internal fun ChatWelcome(needsProvider: Boolean, actions: ChatUiActions) {
    val strings = uiStrings()
    val colors = MaterialTheme.colorScheme
    val tokens = LocalThetaThemeTokens.current
    val isDark = colors.surface.luminance() < 0.5f
    Column(
        Modifier.fillMaxWidth().padding(horizontal = 24.dp, vertical = 36.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        if (tokens.hyper) {
            WithSafeSquircle {
                Box(
                    Modifier.size(76.dp).squircleSurface(
                        color = if (isDark) colors.surfaceContainerLow else colors.surfaceContainerLowest,
                        cornerRadius = 22.dp,
                    ),
                    contentAlignment = Alignment.Center,
                ) {
                    Image(painterResource(R.drawable.ic_theta_mark), null, Modifier.size(48.dp))
                }
            }
        } else {
            Surface(
                shape = RoundedCornerShape(24.dp),
                color = if (isDark) colors.surfaceContainerLow else colors.surfaceContainerLowest,
                border = BorderStroke(0.8.dp, colors.outlineVariant.copy(alpha = if (isDark) 0.35f else 0.45f)),
                shadowElevation = if (isDark) 0.dp else 2.dp,
                modifier = Modifier.size(76.dp),
            ) {
                Box(contentAlignment = Alignment.Center) {
                    Image(painterResource(R.drawable.ic_theta_mark), null, Modifier.size(48.dp))
                }
            }
        }
        Text(strings.get(R.string.reading_welcome), style = MaterialTheme.typography.headlineSmall,
            color = colors.onSurface, textAlign = TextAlign.Center)
        Text(
            strings.get(if (needsProvider) R.string.reading_welcome_setup else R.string.reading_welcome_detail),
            modifier = Modifier.widthIn(max = 300.dp),
            style = MaterialTheme.typography.bodyMedium,
            color = colors.onSurfaceVariant,
            textAlign = TextAlign.Center,
        )
        if (needsProvider) ThetaPrimaryButton(
            onClick = actions.providers,
            cornerRadius = 16.dp,
        ) {
            Text(strings.get(R.string.providers_connect))
        }
    }
}
