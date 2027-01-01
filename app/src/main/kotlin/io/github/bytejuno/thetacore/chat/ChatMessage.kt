package io.github.bytejuno.thetacore.chat

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.semantics.Role as SemanticsRole
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import java.time.LocalTime
import io.github.bytejuno.thetacore.R
import io.github.bytejuno.thetacore.agent.ledger.SessionGroup
import io.github.bytejuno.thetacore.agent.protocol.*
import io.github.bytejuno.thetacore.chat.markdown.MarkdownText
import io.github.bytejuno.thetacore.provider.ChatModelAccess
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

// Resolve only mounted parts. Hidden tool results should never require a plugin callback.
@Composable
internal fun ChatUiSnapshot.matchPart(part: ContentPart, author: Role = Role.ASSISTANT): MatchedChatPart? {
    if (messagePartRenderers.isEmpty()) return null
    val record = (part as? ContentPart.ToolCall)?.let { chat.records[it.binding.callId] }
    return remember(chat.sessionId, author, part, record, messagePartRenderers) {
        val view = buildChatMessagePartView(chat.sessionId, author, part, record)
        findMatchingPartRenderer(messagePartRenderers, view)?.let { MatchedChatPart(it, view) }
    }
}

@Composable
internal fun ChatUiSnapshot.CustomToolContent(call: ContentPart.ToolCall) {
    matchPart(call)?.let { it.renderer.Render(it.view) }
}

@Composable
internal fun ChatMessage(
    message: Message,
    snapshot: ChatUiSnapshot,
    actions: ChatUiActions,
    showAssistantLabel: Boolean = true,
    hideIntermediateReasoning: Boolean = false,
    mixedWork: List<IntRange> = emptyList(),
    isLatestAssistant: Boolean = false,
    showReplyActions: Boolean = true,
    messageIndex: Int = -1,
    revealText: Boolean = false,
    activeAssistant: Boolean = false,
    timeSelection: MutableState<Long?> = remember(snapshot.chat.sessionId) { mutableStateOf(null) },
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
    var userExpanded by rememberSaveable(state.sessionId, message.hashCode()) { mutableStateOf(false) }
    LaunchedEffect(revealText) { if (revealText && isLongUserText) userExpanded = true }

    val userMediaParts = remember(message) {
        if (message.role == Role.USER) message.parts.filterIsInstance<ContentPart.Media>() else emptyList()
    }
    val userNonMediaParts = remember(message) {
        if (message.role == Role.USER) message.parts.filter { it !is ContentPart.Media && it.isTimelineContent() }
        else emptyList()
    }

    val showActions = showReplyActions && message.hasAnswerBody()
    val renderParts: @Composable (List<ContentPart>, Modifier) -> Unit = { parts, modifier ->
        Column(modifier, verticalArrangement = Arrangement.spacedBy(tokens.smallGap)) {
            fun visible(part: ContentPart) = part.isTimelineContent() &&
                !(hideIntermediateReasoning && part is ContentPart.Reasoning)
            var group = 0
            parts.forEachIndexed { index, part ->
                // Collapsing neighboring steps must not reset an open preview or its controls.
                key(index) {
                    val range = mixedWork.getOrNull(group)
                    if (range != null && index in range) {
                        if (index == range.first) {
                            val steps = parts.subList(index, range.last + 1).filter(::visible)
                            MixedWorkSummary(steps, snapshot, actions)
                        }
                        if (index == range.last) group++
                    } else if (visible(part)) {
                        val custom = if (part is ContentPart.ToolCall) null else snapshot.matchPart(part, message.role)
                        if (custom != null && part !is ContentPart.Reasoning) {
                            custom.renderer.Render(custom.view)
                        } else when (part) {
                            is ContentPart.Text -> if (message.role == Role.USER) {
                                SentDocumentText(prompts.getValue(part), collapsed = !userExpanded)
                            } else if (isAnswer) MarkdownText(part.text, selectable = !showActions) { parsedParts[index] = it }
                            else MarkdownText(part.text)
                            is ContentPart.Media -> UserChatImage(part.blob, state.sessionId, actions.attachFromHistory, actions.userImage)
                            is ContentPart.Reasoning -> part.summary?.let { ChatReasoning(it, custom = custom) }
                            is ContentPart.ToolCall -> ToolCard(
                                part,
                                state.records[part.binding.callId],
                                state.toolProgress[part.binding.callId],
                                state.toolInputs[part.binding.callId],
                                state.recoveries[part.binding.callId],
                                snapshot.approval.allowRootLongTerm,
                                actions, renderCustom = { snapshot.CustomToolContent(part) },
                            )
                            is ContentPart.ToolResult, is ContentPart.Opaque -> Unit
                        }
                    }
                }
            }
            if (isLongUserText && message.role == Role.USER) {
                Text(
                    strings.get(if (userExpanded) R.string.chat_nav_collapse_message else R.string.chat_nav_expand_message),
                    style = MaterialTheme.typography.labelMedium,
                    color = LocalContentColor.current.copy(alpha = 0.85f),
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
    val absoluteIndex = state.messageOffset + messageIndex
    if (message.role == Role.USER) {
        var editing by remember(state.sessionId, message) { mutableStateOf(false) }
        val you = strings.get(R.string.chat_you)
        val promptWidth = Modifier.fillMaxWidth(.82f).wrapContentWidth(Alignment.End).widthIn(max = 560.dp)
        Column(
            Modifier.fillMaxWidth(),
            horizontalAlignment = Alignment.End,
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            if (userMediaParts.isNotEmpty()) Row(
                Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.End,
                verticalAlignment = Alignment.Bottom,
            ) {
                // A photo's own tap target opens its preview. Keep a menu for photo-only messages.
                if (userNonMediaParts.isEmpty()) ChatMessageActions(message, snapshot, actions,
                    absoluteIndex, timeSelection, onEdit = { editing = true })
                Column(promptWidth, horizontalAlignment = Alignment.End, verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    userMediaParts.forEach { media ->
                        UserChatImage(media.blob, state.sessionId, actions.attachFromHistory, actions.userImage)
                    }
                }
            }
            if (userNonMediaParts.isNotEmpty()) Box(promptWidth) {
                ChatMessageActions(message, snapshot, actions, absoluteIndex, timeSelection,
                    onEdit = { editing = true }) { gesture ->
                    Box(
                        Modifier.clip(tokens.bubbleShape)
                            .background(tokens.userBubbleContainer)
                            .semantics { stateDescription = you }
                            .then(gesture)
                            .heightIn(min = 40.dp)
                            .padding(horizontal = 16.dp, vertical = 8.dp),
                        contentAlignment = Alignment.CenterStart,
                    ) {
                        CompositionLocalProvider(LocalContentColor provides tokens.onUserBubble) { renderParts(userNonMediaParts, Modifier) }
                    }
                }
            }
            if (editing) ChatResendEditor(message, snapshot, actions) { editing = false }
        }
    } else ChatAssistantBody {
        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
            if (showAssistantLabel && message.role == Role.ASSISTANT) ChatAssistantLabel(
                snapshot.historicalModel(messageIndex),
                active = activeAssistant,
            )
            if (!showActions) renderParts(message.parts, Modifier)
            else ChatMessageActions(message, snapshot, actions, absoluteIndex, timeSelection,
                showTurnStats = isLatestAssistant, extras = { key(state.sessionId, message) {
                    val web = remember(state.messages, state.records, state.sessionId, messageIndex) {
                        webRecordsForAnswer(state, messageIndex)
                    }
                    val documents = parsedParts.toMap()
                    ReplySources(state.sessionId, documents, web, actions.readWebResult)
                    if (isLatestAssistant && actions.saveGoal != null && documents.isNotEmpty() &&
                        message.parts.withIndex().all { (index, part) ->
                            part !is ContentPart.Text || part.text.isBlank() || documents[index]?.source == part.text
                        }) {
                        ReplyChecklist(state, documents, actions.saveGoal)
                    }
                } }) { gesture -> renderParts(message.parts, gesture) }
        }
    }
}

internal fun homeGreeting(hour: Int): Int = when (hour) {
    in 6..8 -> R.string.reading_early
    in 9..11 -> R.string.reading_morning
    in 12..13 -> R.string.reading_noon
    in 14..17 -> R.string.reading_afternoon
    in 18..22 -> R.string.reading_evening
    else -> R.string.reading_night
}

@Composable
private fun WelcomeHeader(compact: Boolean, active: Boolean) {
    val strings = uiStrings()
    if (!LocalThetaThemeTokens.current.hyper) {
        if (!compact) PlayfulThetaMascot(MascotSpot.WELCOME, Modifier.size(56.dp), active = active)
        Text(strings.get(R.string.reading_welcome),
            style = if (compact) MaterialTheme.typography.titleMedium else MaterialTheme.typography.titleLarge,
            fontWeight = FontWeight.SemiBold, textAlign = TextAlign.Center)
        return
    }

    var hour by remember { mutableIntStateOf(LocalTime.now().hour) }
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) { hour = LocalTime.now().hour }
    Column(
        Modifier.padding(horizontal = 28.dp),
        verticalArrangement = Arrangement.spacedBy(if (compact) 10.dp else 16.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        PlayfulThetaMascot(MascotSpot.WELCOME, Modifier.size(if (compact) 52.dp else 72.dp), active = active)
        Text(
            text = strings.get(homeGreeting(hour)),
            style = MaterialTheme.typography.titleLarge.copy(
                fontSize = if (compact) 19.sp else 21.sp,
                lineHeight = if (compact) 25.sp else 28.sp,
                letterSpacing = (-0.2).sp,
            ),
            fontWeight = FontWeight.Medium,
            color = MaterialTheme.colorScheme.onSurface.copy(alpha = .88f),
            textAlign = TextAlign.Center,
        )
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
        Modifier.widthIn(max = 520.dp).fillMaxWidth().padding(horizontal = 4.dp, vertical = if (compact) 12.dp else 20.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(if (compact) 8.dp else 16.dp),
    ) {
        if (character != null) {
            CharacterOpening(character, compact)
        } else if (project != null && actions.saveProject != null) {
            ProjectWelcome(project, compact, actions.openProjectFiles, actions.openProjectTerminal, actions.saveProject)
        } else {
            WelcomeHeader(compact, active)
            if (showSuggestions && project == null && !active && !compact) {
                io.github.bytejuno.thetacore.memory.HomeBriefing(actions.edit)
            }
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
            // Keep Theta's one-tap prompts available without filling an idle home with cards.
            var expanded by rememberSaveable { mutableStateOf(false) }
            if (hyper) {
                ThetaTextButton(onClick = { expanded = !expanded }) {
                    Text(strings.get(R.string.reading_prompts), color = colors.onSurfaceVariant)
                    Spacer(Modifier.width(4.dp))
                    ThetaExpandChevron(expanded)
                }
            }
            if (hyper && !expanded) return@Column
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
                            val modifier = Modifier.weight(1f).fillMaxHeight().thetaPress(true, source)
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
                                Icon(thetaIconPainter(icon), null, Modifier.size(18.dp), tint = colors.primary)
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
