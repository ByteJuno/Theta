package io.github.bytejuno.thetacore.chat

import androidx.compose.animation.animateContentSize
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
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
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.Role as SemanticsRole
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.github.bytejuno.thetacore.R
import io.github.bytejuno.thetacore.agent.ledger.SessionGroup
import io.github.bytejuno.thetacore.provider.ChatModelAccess
import io.github.bytejuno.thetacore.agent.protocol.*
import io.github.bytejuno.thetacore.chat.markdown.MarkdownText
import io.github.bytejuno.thetacore.ui.theme.*
import io.github.bytejuno.thetacore.uiStrings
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
    isLatestAssistant: Boolean = false,
    messageIndex: Int = -1,
    revealText: Boolean = false,
    activeAssistant: Boolean = false,
) {
    val tokens = LocalThetaThemeTokens.current
    val strings = uiStrings()
    val state = snapshot.chat
    val isAnswer = remember(message) { message.role == Role.ASSISTANT && message.parts.none { it is ContentPart.ToolCall } }
    val parsedParts = remember(state.sessionId, message) { mutableStateMapOf<Int, io.github.bytejuno.thetacore.chat.markdown.MarkdownDocument>() }
    // Decode attachments before clipping. A truncated envelope would render as plain JSON.
    val prompts = remember(message) {
        if (message.role == Role.USER) message.parts.filterIsInstance<ContentPart.Text>()
            .associateWith { documentMessagePresentation(it.text) } else emptyMap()
    }
    val isLongUserText = remember(prompts) { prompts.values.any { needsUserPreview(it.text) } }
    val onExpandItem = LocalOnChatItemExpand.current
    val editorialUser = message.role == Role.USER && tokens.messageStyle != MessageStyle.BUBBLE
    var userExpanded by rememberSaveable(state.sessionId, message.hashCode()) { mutableStateOf(false) }
    LaunchedEffect(revealText) { if (revealText && isLongUserText) userExpanded = true }

    val userMediaParts = remember(message) {
        if (message.role == Role.USER) message.parts.filterIsInstance<ContentPart.Media>() else emptyList()
    }
    val userNonMediaParts = remember(message) {
        if (message.role == Role.USER) message.parts.filter { it !is ContentPart.Media && it.isTimelineContent() }
        else emptyList()
    }

    val renderParts: @Composable (List<ContentPart>) -> Unit = { parts ->
        Column(verticalArrangement = Arrangement.spacedBy(tokens.smallGap),
            horizontalAlignment = if (editorialUser) Alignment.End else Alignment.Start) {
            parts.forEachIndexed { index, part ->
                if (!part.isTimelineContent()) return@forEachIndexed
                val partRecord = (part as? ContentPart.ToolCall)?.let { state.records[it.binding.callId] }
                val customPartView = if (snapshot.messagePartRenderers.isNotEmpty()) {
                    buildChatMessagePartView(state.sessionId, message, part, partRecord)
                } else null
                val customRenderer = customPartView?.let { findMatchingPartRenderer(snapshot.messagePartRenderers, it) }
                if (customRenderer != null) {
                    customRenderer.Render(customPartView)
                } else when (part) {
                    is ContentPart.Text -> if (message.role == Role.USER) {
                        SentDocumentText(prompts.getValue(part), collapsed = !userExpanded)
                    } else if (isAnswer) MarkdownText(part.text) { parsedParts[index] = it }
                    else MarkdownText(part.text)
                    is ContentPart.Media -> UserChatImage(part.blob, state.sessionId, actions.attachFromHistory, actions.userImage)
                    is ContentPart.Reasoning -> if (!hideIntermediateReasoning) part.summary?.let { ChatReasoning(it) }
                    is ContentPart.ToolCall -> ToolCard(
                        part,
                        state.records[part.binding.callId],
                        state.toolProgress[part.binding.callId],
                        state.toolInputs[part.binding.callId],
                        state.recoveries[part.binding.callId],
                        snapshot.approval.allowRootLongTerm,
                        actions,
                    )
                    is ContentPart.ToolResult, is ContentPart.Opaque -> Unit
                }
            }
            if (isLongUserText && message.role == Role.USER) {
                Text(
                    strings.get(if (userExpanded) R.string.chat_nav_collapse_message else R.string.chat_nav_expand_message),
                    style = MaterialTheme.typography.labelMedium,
                    color = if (editorialUser) MaterialTheme.colorScheme.primary else LocalContentColor.current.copy(alpha = 0.85f),
                    modifier = Modifier
                        .clip(thetaShape(Corner.CONTROL))
                        .clickable(role = SemanticsRole.Button) {
                            if (!userExpanded) onExpandItem()
                            userExpanded = !userExpanded
                        }
                        .heightIn(min = 44.dp)
                        .padding(horizontal = 4.dp, vertical = 12.dp),
                )
            }
        }
    }
    val showActions = message.parts.any(ContentPart::isVisibleReplyContent)
    if (message.role == Role.USER) {
        var editing by remember(state.sessionId, message) { mutableStateOf(false) }
        Column(
            Modifier.fillMaxWidth(),
            horizontalAlignment = Alignment.End,
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            if (editorialUser) {
                val colors = MaterialTheme.colorScheme
                val accent = colors.primary.copy(alpha = 0.48f)
                Column(
                    Modifier.widthIn(max = 560.dp).padding(start = 24.dp),
                    horizontalAlignment = Alignment.End,
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        if (showActions) ChatMessageActions(message, snapshot, actions) { editing = true }
                        Text(strings.get(R.string.chat_you), style = MaterialTheme.typography.labelMedium,
                            color = colors.primary, fontWeight = FontWeight.SemiBold)
                    }
                    userMediaParts.forEach { media ->
                        UserChatImage(media.blob, state.sessionId, actions.attachFromHistory, actions.userImage)
                    }
                    if (userNonMediaParts.isNotEmpty()) Box(Modifier.drawBehind {
                        val stroke = 2.dp.toPx()
                        val x = if (layoutDirection == LayoutDirection.Ltr) size.width - stroke / 2 else stroke / 2
                        drawLine(accent, Offset(x, 0f), Offset(x, size.height), stroke)
                    }.padding(end = 12.dp)) {
                        CompositionLocalProvider(LocalContentColor provides colors.onSurface) { renderParts(userNonMediaParts) }
                    }
                }
            } else if (userMediaParts.isNotEmpty() && userNonMediaParts.isNotEmpty()) {
                Column(
                    modifier = Modifier.widthIn(max = 520.dp).padding(start = 48.dp),
                    horizontalAlignment = Alignment.End,
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    userMediaParts.forEach { media ->
                        UserChatImage(media.blob, state.sessionId, actions.attachFromHistory, actions.userImage)
                    }
                }
            }
            if (!editorialUser) Row(
                Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.End,
                verticalAlignment = Alignment.Bottom,
            ) {
                if (showActions) ChatMessageActions(message, snapshot, actions) { editing = true }
                // Reserve the menu target before measuring the bubble. Short prompts wrap to content.
                val bubbleWidth = Modifier.weight(1f, fill = false).widthIn(max = if (tokens.hyper) 316.dp else 520.dp)
                if (userNonMediaParts.isNotEmpty()) {
                    if (tokens.hyper) {
                        WithSafeSquircle {
                            Box(
                                bubbleWidth
                                    .squircleSurface(
                                        color = tokens.userBubbleContainer,
                                        topStart = tokens.bubbleCorner,
                                        topEnd = tokens.bubbleCorner,
                                        bottomStart = tokens.bubbleCorner,
                                        bottomEnd = tokens.bubbleTail,
                                    )
                                    .padding(horizontal = 16.dp, vertical = 10.dp),
                            ) {
                                CompositionLocalProvider(
                                    LocalContentColor provides tokens.onUserBubble,
                                    LocalTextStyle provides MaterialTheme.typography.bodyLarge.copy(
                                        lineHeight = 23.sp,
                                        lineHeightStyle = EditorialLineHeightStyle,
                                    ),
                                ) {
                                    renderParts(userNonMediaParts)
                                }
                            }
                        }
                    } else {
                        Surface(
                            color = tokens.userBubbleContainer,
                            contentColor = tokens.onUserBubble,
                            shape = tokens.bubbleShape,
                            modifier = bubbleWidth,
                        ) {
                            Box(Modifier.padding(horizontal = 15.dp, vertical = 10.dp)) {
                                renderParts(userNonMediaParts)
                            }
                        }
                    }
                } else if (userMediaParts.isNotEmpty()) {
                    Column(
                        modifier = bubbleWidth,
                        horizontalAlignment = Alignment.End,
                        verticalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        userMediaParts.forEach { media ->
                            UserChatImage(media.blob, state.sessionId, actions.attachFromHistory, actions.userImage)
                        }
                    }
                }
            }
            if (editing) ChatResendEditor(message, snapshot, actions) { editing = false }
        }
    } else ChatAssistantBody {
        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
            if (showAssistantLabel && message.role == Role.ASSISTANT) ChatAssistantLabel(
                state.replyModel(messageIndex),
                active = activeAssistant,
            )
            renderParts(message.parts)
            if (isAnswer && showActions) key(state.sessionId, message) {
                val web = remember(state.messages, state.records, state.sessionId, messageIndex) {
                    webRecordsForAnswer(state, messageIndex)
                }
                ReplySources(state.sessionId, parsedParts.toMap(), web, actions.readWebResult)
            }
            if (showActions) ChatMessageActions(message, snapshot, actions, showTurnStats = isLatestAssistant)
        }
    }
}

@Composable
internal fun ChatReasoning(summary: String) {
    val strings = uiStrings()
    val colors = MaterialTheme.colorScheme
    val tokens = LocalThetaThemeTokens.current
    val onExpandItem = LocalOnChatItemExpand.current
    var expanded by rememberSaveable { mutableStateOf(false) }
    val source = remember { MutableInteractionSource() }
    Column(Modifier.fillMaxWidth().animateContentSize(thetaContentSizeSpec(tokens.uiStyle))) {
        Row(
            Modifier.fillMaxWidth()
                .clip(thetaShape(Corner.TAG))
                .hyperPressScale(true, source)
                .clickable(
                    role = SemanticsRole.Button,
                    interactionSource = source,
                    indication = if (tokens.hyper) null else ripple(),
                ) {
                    if (!expanded) onExpandItem()
                    expanded = !expanded
                }
                .heightIn(min = 34.dp)
                .padding(vertical = 3.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Icon(
                painter = painterResource(R.drawable.ic_chat_thinking),
                contentDescription = null,
                modifier = Modifier.size(14.dp),
                tint = colors.onSurfaceVariant,
            )
            Text(
                strings.get(if (expanded) R.string.chat_hide_reasoning else R.string.chat_show_reasoning),
                style = MaterialTheme.typography.bodyMedium.copy(fontSize = 13.5.sp),
                color = colors.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            ThetaExpandChevron(expanded, Modifier.size(13.dp))
        }
        ThetaExpandable(expanded) {
            Row(
                Modifier.fillMaxWidth().height(IntrinsicSize.Min).padding(start = 6.dp, top = 4.dp, bottom = 6.dp),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Box(
                    Modifier.width(2.dp).fillMaxHeight()
                        .background(colors.outlineVariant.copy(alpha = 0.55f), CircleShape),
                )
                SelectionContainer {
                    Text(
                        summary,
                        style = MaterialTheme.typography.bodySmall.copy(lineHeightStyle = EditorialLineHeightStyle),
                        color = colors.onSurfaceVariant,
                    )
                }
            }
        }
    }
}

@Composable
internal fun ChatWelcome(access: ChatModelAccess, actions: ChatUiActions, compact: Boolean,
    showSuggestions: Boolean, chooseModel: () -> Unit, project: SessionGroup? = null,
    character: io.github.bytejuno.thetacore.agent.ledger.CharacterChat? = null,
    active: Boolean = false) {
    val strings = uiStrings()
    val colors = MaterialTheme.colorScheme
    val hyper = LocalThetaThemeTokens.current.hyper
    val dark = colors.surface.luminance() < 0.5f
    val focus = LocalFocusManager.current
    val haptic = LocalHapticFeedback.current
    Column(
        Modifier.widthIn(max = 460.dp).fillMaxWidth().padding(horizontal = 4.dp, vertical = if (compact) 8.dp else 20.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(if (compact) 8.dp else 16.dp),
    ) {
        if (character != null) {
            CharacterOpening(character, compact)
        } else if (project != null && actions.saveProject != null) {
            ProjectWelcome(project, compact, actions.openProjectFiles, actions.openProjectTerminal, actions.saveProject)
        } else {
            if (!compact) ThetaMascot(Modifier.size(56.dp), active = active)
            Text(strings.get(R.string.reading_welcome),
                style = if (compact) MaterialTheme.typography.titleMedium else MaterialTheme.typography.titleLarge,
                fontWeight = FontWeight.SemiBold, textAlign = TextAlign.Center)
        }
        if (access != ChatModelAccess.READY) {
            val connect = access == ChatModelAccess.CONNECT
            if (!compact) Text(
                strings.get(if (connect) R.string.reading_welcome_setup else R.string.chat_choose_available),
                style = MaterialTheme.typography.bodyMedium, color = colors.onSurfaceVariant, textAlign = TextAlign.Center,
            )
            ThetaPrimaryButton(onClick = if (connect) actions.providers else chooseModel) {
                Text(strings.get(if (connect) R.string.providers_connect else R.string.chat_profile_unconfigured))
            }
        } else if (!compact && showSuggestions && character == null) {
            val suggestions = listOf(
                Triple(R.drawable.ic_chat_task, R.string.chat_welcome_card_1_title, R.string.chat_welcome_card_1_prompt),
                Triple(R.drawable.ic_chat_edit, R.string.chat_welcome_card_2_title, R.string.chat_welcome_card_2_prompt),
                Triple(R.drawable.ic_chat_search, R.string.chat_welcome_card_3_title, R.string.chat_welcome_card_3_prompt),
                Triple(R.drawable.ic_chat_bolt, R.string.chat_welcome_card_4_title, R.string.chat_welcome_card_4_prompt),
            )
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                suggestions.chunked(2).forEach { pair ->
                    Row(Modifier.fillMaxWidth().height(IntrinsicSize.Max), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        pair.forEach { (icon, titleRes, promptRes) ->
                            val prompt = strings.get(promptRes)
                            val source = remember { MutableInteractionSource() }
                            val modifier = Modifier.weight(1f).fillMaxHeight().hyperPressScale(true, source)
                            val panel = if (hyper) modifier.squircleSurface(color = if (dark) colors.surfaceContainerLow else colors.surfaceContainerLowest, cornerRadius = thetaCorner(Corner.TILE))
                                else modifier.clip(thetaShape(Corner.TILE)).background(colors.surfaceContainerLow)
                            Row(panel.clickable(role = SemanticsRole.Button, interactionSource = source,
                                indication = if (hyper) null else ripple()) {
                                haptic.performHapticFeedback(HapticFeedbackType.Confirm)
                                focus.clearFocus()
                                actions.sendSuggestion(prompt)
                            }
                                .heightIn(min = 60.dp).padding(horizontal = 12.dp, vertical = 10.dp),
                                verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                Icon(painterResource(icon), null, Modifier.size(18.dp), tint = colors.primary)
                                Text(strings.get(titleRes), style = MaterialTheme.typography.labelLarge,
                                    fontWeight = FontWeight.Medium, color = colors.onSurface)
                            }
                        }
                    }
                }
            }
        }
    }
}
