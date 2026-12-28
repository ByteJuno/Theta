package io.github.bytejuno.thetacore.chat

import io.github.bytejuno.thetacore.settings.SettingsCardDivider
import androidx.compose.ui.graphics.luminance
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.tween
import io.github.bytejuno.thetacore.ui.theme.*
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.gestures.scrollBy
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.ui.unit.Dp
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.Role as SemanticsRole
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import io.github.bytejuno.thetacore.R
import io.github.bytejuno.thetacore.provider.availableChatModel
import io.github.bytejuno.thetacore.provider.chatModelAccess
import io.github.bytejuno.thetacore.agent.protocol.*
import io.github.bytejuno.thetacore.agent.run.RunState
import io.github.bytejuno.thetacore.chat.markdown.MarkdownText
import io.github.bytejuno.thetacore.uiStrings
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.launch
import top.yukonga.miuix.kmp.icon.MiuixIcons
import top.yukonga.miuix.kmp.icon.symbol.ArrowDown
import top.yukonga.miuix.kmp.icon.symbol.ListView
import top.yukonga.miuix.kmp.material.GlassShape
import top.yukonga.miuix.kmp.squircle.squircleBorder
import top.yukonga.miuix.kmp.squircle.squircleSurface
import top.yukonga.miuix.kmp.symbol.rememberSymbolPainter
import top.yukonga.miuix.kmp.utils.overScrollVertical
import top.yukonga.miuix.kmp.utils.scrollEndHaptic

private val ReadingColumnWidth = 760.dp

private fun LazyListScope.readingItem(key: Int, gap: Dp = 8.dp, content: @Composable () -> Unit) {
    item(key = key) {
        Column(Modifier.widthIn(max = ReadingColumnWidth).fillMaxWidth().padding(top = gap)) { content() }
    }
}

private fun ReadingTimelineEntry.isProcess(state: ChatState): Boolean =
    this !is ReadingTimelineEntry.Single || (role == Role.ASSISTANT && state.messages[messageIndex].parts.none {
        it is ContentPart.Media || (it is ContentPart.Text && it.text.isNotBlank())
    })

internal fun timelineGap(previous: ReadingTimelineEntry?, entry: ReadingTimelineEntry, state: ChatState, compact: Boolean): Dp =
    when {
        previous == null -> 0.dp
        entry.role == Role.USER && previous.role != Role.USER -> if (compact) 16.dp else 24.dp
        entry.isProcess(state) && previous.isProcess(state) -> 0.dp
        else -> if (compact) 4.dp else 8.dp
    }

private const val STREAM_ITEM_KEY = -13
private const val WAKEUP_ITEM_KEY = -20
private const val THINKING_ITEM_KEY = -23

internal val LocalOnChatItemExpand = staticCompositionLocalOf<() -> Unit> { {} }

@Composable
internal fun ColumnScope.ChatReadingFlow(snapshot: ChatUiSnapshot, actions: ChatUiActions,
    entryFeedback: (@Composable () -> Unit)? = null,
    listModifier: Modifier = Modifier, chromePadding: PaddingValues = PaddingValues(),
    compact: Boolean = false) {
    val identity = readingMotionIdentity(snapshot)
    val style = LocalThetaThemeTokens.current.uiStyle
    AnimatedContent(snapshot, modifier = Modifier.weight(1f).fillMaxWidth(),
        contentKey = ::readingMotionIdentity, transitionSpec = { thetaSessionCrossfade(style) }) { page ->
        ThetaMotionTarget(readingMotionIdentity(page) == identity, Modifier.fillMaxSize()) {
            CompositionLocalProvider(LocalStoryName provides page.chat.character?.card?.name,
                LocalStoryPortrait provides rememberPortrait(page.chat.characterPortrait)) {
                Column(Modifier.fillMaxSize()) { ChatReadingTimeline(page, actions, entryFeedback, listModifier, chromePadding, compact) }
            }
        }
    }
}

internal fun readingMotionIdentity(snapshot: ChatUiSnapshot) = snapshot.chat.sessionId to
    (!snapshot.chat.loading && snapshot.chat.messages.isEmpty())

@Composable
private fun ColumnScope.ChatReadingTimeline(live: ChatUiSnapshot, actions: ChatUiActions,
    entryFeedback: (@Composable () -> Unit)?, listModifier: Modifier, chromePadding: PaddingValues, compact: Boolean) {
    val strings = uiStrings()
    val current = live.chat
    var window by remember(current.sessionId, current.acceptedMessages, live.tailAnchorToken) { mutableStateOf<ChatState?>(null) }
    var target by remember(current.sessionId, current.acceptedMessages, live.tailAnchorToken) { mutableStateOf<Long?>(null) }
    var query by remember(current.sessionId) { mutableStateOf(String()) }
    val snapshot = window?.let { page ->
        live.copy(chat = page.copy(forkBlocked = current.forkBlocked || current.active || current.pending ||
            current.historyRevision != page.historyRevision, character = current.character),
            stream = String(), liveReasoning = String())
    } ?: live
    val state = snapshot.chat
    val pageActive = LocalThetaPageActive.current
    val layoutDirection = androidx.compose.ui.platform.LocalLayoutDirection.current
    val colors = MaterialTheme.colorScheme
    val tokens = io.github.bytejuno.thetacore.ui.theme.LocalThetaThemeTokens.current
    val scope = rememberCoroutineScope()
    val focus = androidx.compose.ui.platform.LocalFocusManager.current

    var qaOnly by rememberSaveable(state.sessionId) { mutableStateOf(false) }
    var showOutline by rememberSaveable(state.sessionId) { mutableStateOf(false) }
    var inspectSummary by remember(state.sessionId) { mutableStateOf(false) }
    val activeModel = snapshot.models.catalog.availableChatModel()
    if (inspectSummary && pageActive) {
        ChatContextSheet(state, actions, state.contextStats, snapshot.contextWindow,
            canCompact = state.canCompactContext,
            openSummary = true) { inspectSummary = false }
    }
    var highlightedAbsoluteIndex by remember(state.sessionId) { mutableStateOf<Long?>(null) }

    LaunchedEffect(highlightedAbsoluteIndex) {
        if (highlightedAbsoluteIndex != null) {
            delay(1400L)
            highlightedAbsoluteIndex = null
        }
    }

    // Equal history pages can contain fresh message instances used to locate fork points.
    val visibleIndices = remember(state.messages) {
        state.messages.indices.filter { state.messages[it].taskEventId == null && state.messages[it].parts.any(ContentPart::isTimelineContent) }
    }
    val timelineEntries = remember(state.messages, visibleIndices, state.records, state.toolInputs, state.recoveries, qaOnly, tokens.uiStyle, snapshot.messagePartRenderers, state.showingOlder) {
        buildTimelineEntries(visibleIndices, state, qaOnly,
            compactThinking = !state.showingOlder && snapshot.messagePartRenderers.isEmpty())
    }
    var fullOutline by remember(current.sessionId) { mutableStateOf<io.github.bytejuno.thetacore.agent.run.HistoryOutline?>(null) }
    LaunchedEffect(current.sessionId, current.historyRevision, current.loading, actions.readOutline) {
        val reader = actions.readOutline ?: return@LaunchedEffect
        val sessionId = current.sessionId ?: return@LaunchedEffect
        if (current.loading) return@LaunchedEffect
        try {
            val loaded = reader(sessionId, current.historyRevision)
            if (loaded.sessionId == current.sessionId) {
                fullOutline = loaded
            }
        } catch (cancel: kotlinx.coroutines.CancellationException) {
            throw cancel
        } catch (_: Exception) {
            // Keep prior outline snapshot if a transient refresh fails.
        }
    }
    val hasFullOutline = fullOutline?.let {
        it.sessionId == current.sessionId && it.revision == current.historyRevision
    } == true
    val turns = remember(fullOutline, current.sessionId, state.messages, state.messageOffset) {
        val cached = fullOutline
        if (cached != null && cached.sessionId == current.sessionId) {
            cached.turns.map { it.toConversationTurnSummary() }
        } else {
            buildConversationTurns(state.messages, state.messageOffset)
        }
    }
    val stream = snapshot.stream
    val liveReasoning = snapshot.liveReasoning
    val listState = rememberLazyListState()
    val latestAssistantEntryIndex = remember(timelineEntries, state.messages) {
        timelineEntries.indexOfLast { entry ->
            entry is ReadingTimelineEntry.Single &&
                state.messages[entry.messageIndex].role == Role.ASSISTANT &&
                state.messages[entry.messageIndex].parts.any(ContentPart::isVisibleReplyContent)
        }
    }
    val activeAssistantTurnStart = remember(timelineEntries, state.active, state.showingOlder) {
        if (!state.active || state.showingOlder) -1
        else {
            val lastUser = timelineEntries.indexOfLast { it.role == Role.USER }
            val start = if (lastUser >= 0) lastUser + 1 else 0
            val offset = timelineEntries.subList(start, timelineEntries.size).indexOfFirst { it.role == Role.ASSISTANT }
            if (offset >= 0) start + offset else -1
        }
    }

    var initialScrollDone by remember(state.sessionId) { mutableStateOf(false) }
    val latestClearFocus by rememberUpdatedState { focus.clearFocus() }
    val tail = remember(state.sessionId) { ChatTailAnchor(onUserVerticalDrag = { latestClearFocus() }) }
    var pendingTailJump by remember(state.sessionId) { mutableIntStateOf(0) }
    var lastTailAnchorToken by remember(state.sessionId) { mutableLongStateOf(live.tailAnchorToken) }
    var lastAcceptedMessages by remember(state.sessionId) { mutableLongStateOf(current.acceptedMessages) }
    LaunchedEffect(live.tailAnchorToken, current.acceptedMessages, pageActive) {
        if (!pageActive) return@LaunchedEffect
        val tokenChanged = live.tailAnchorToken > lastTailAnchorToken
        val acceptedChanged = current.acceptedMessages > lastAcceptedMessages
        lastTailAnchorToken = live.tailAnchorToken
        lastAcceptedMessages = current.acceptedMessages
        if (tokenChanged || acceptedChanged) {
            target = null
            highlightedAbsoluteIndex = null
            if (window != null) window = null
            tail.following = true
            pendingTailJump++
        }
    }
    LaunchedEffect(live.conversationJump, pageActive, current.sessionId, current.loading) {
        val jump = live.conversationJump ?: return@LaunchedEffect
        if (!pageActive || current.loading) return@LaunchedEffect
        if (jump.hit.sessionId == current.sessionId && jump.hit.revision == current.historyRevision) {
            tail.following = false
            qaOnly = false
            window = jump.page
            query = jump.query
            target = jump.hit.absoluteIndex
            showOutline = false
        }
        actions.consumeConversationJump(jump)
    }
    fun returnToLatest() {
        target = null
        highlightedAbsoluteIndex = null
        tail.following = true
        pendingTailJump++
        if (window != null) window = null else actions.latest()
    }
    androidx.activity.compose.BackHandler(enabled = window != null && !showOutline && pageActive) { returnToLatest() }
    val historyEnd = state.messageOffset + state.messages.size
    var previousEnd by remember(state.sessionId) { mutableLongStateOf(historyEnd) }
    val isAtBottom = !listState.canScrollForward

    // LazyColumn already preserves the first visible stable key on prepend. Adding the
    // number of rows again would skip over the reader's original position.
    LaunchedEffect(listState, tail) {
        snapshotFlow { !listState.canScrollForward && !listState.isScrollInProgress }
            .collect { atRest -> if (atRest) tail.following = true }
    }
    LaunchedEffect(pendingTailJump, pageActive, state.loading, state.showingOlder) {
        if (pendingTailJump == 0 || !pageActive || state.loading || state.showingOlder) return@LaunchedEffect
        tail.following = true
        withFrameNanos { }
        if (tail.following) listState.revealChatTail(animated = false)
        // Settle a second frame in case composer/clearance padding or newly composed items finished measuring.
        withFrameNanos { }
        if (tail.following && listState.canScrollForward) listState.revealChatTail(animated = false)
        initialScrollDone = true
    }
    LaunchedEffect(tail, historyEnd, state.showingOlder, state.loading, pageActive,
        state.active, state.notice, state.error, snapshot.draft.error, state.pending,
        stream.isNotEmpty(), liveReasoning.isNotBlank(),
        state.pendingWakeups.size, state.pendingWakeups.firstOrNull()?.id, state.wakeupLimitReached) {
        if (!pageActive || state.loading || state.showingOlder) return@LaunchedEffect
        val userTurnAdded = appendedUserTurn(previousEnd, state)
        previousEnd = historyEnd
        if (userTurnAdded) {
            tail.following = true
            pendingTailJump++
            return@LaunchedEffect
        }
        withFrameNanos { }
        if (tail.following && !listState.isScrollInProgress) listState.revealChatTail()
        initialScrollDone = true
    }

    // Follow *any* tail growth while anchored: streaming text, live reasoning, expanding
    // tool timelines, async MarkdownText parsing after commit/open, and clearance changes.
    LaunchedEffect(listState, tail, pageActive, state.loading, state.showingOlder) {
        if (!pageActive || state.loading || state.showingOlder) return@LaunchedEffect
        snapshotFlow {
            if (!tail.following || listState.isScrollInProgress || !listState.canScrollForward) {
                null
            } else {
                val info = listState.layoutInfo
                val last = info.visibleItemsInfo.lastOrNull()
                TailViewportSnapshot(
                    totalItems = info.totalItemsCount,
                    lastIndex = last?.index ?: -1,
                    lastBottom = if (last != null) last.offset + last.size else 0,
                    afterPadding = info.afterContentPadding,
                )
            }
        }.distinctUntilChanged().collect { snap ->
            if (snap != null && tail.following && !listState.isScrollInProgress && listState.canScrollForward) {
                listState.revealChatTail()
            }
        }
    }

    // Automatically prepend earlier messages when the user scrolls to the top of the list.
    LaunchedEffect(listState, state.sessionId, state.older, state.loadingOlder, state.loading, initialScrollDone, pageActive) {
        if (!pageActive || !initialScrollDone || state.older == null || state.loadingOlder || state.loading) return@LaunchedEffect
        snapshotFlow { listState.firstVisibleItemIndex }
            .distinctUntilChanged()
            .collect { firstIndex ->
                if (firstIndex <= 1) {
                    actions.older()
                }
            }
    }

    val archivedTask = state.archivedTask
    var showArchivedTimeline by rememberSaveable(archivedTask?.key?.taskId) { mutableStateOf(false) }
    val showGreeting = state.character != null && state.messages.isNotEmpty() && state.messageOffset == 0L &&
        state.character.greeting.isNotBlank()
    val headerItemCount = listOf(state.personaUnavailable, state.personaRecovered, archivedTask != null,
        state.older != null || state.loadingOlder, showGreeting).count { it }
    LaunchedEffect(target, headerItemCount, state.messageOffset, pageActive, timelineEntries) {
        val absolute = target ?: return@LaunchedEffect
        if (!pageActive) return@LaunchedEffect
        val index = timelineEntries.indexOfFirst { it.containsMessageIndex((absolute - state.messageOffset).toInt()) }
        if (index >= 0) {
            tail.following = false
            withFrameNanos { }
            listState.scrollToItem(headerItemCount + index)
            highlightedAbsoluteIndex = absolute
        }
        target = null
    }

    if (state.loading) ThetaLinearProgress(Modifier.fillMaxWidth())
    // A shrinking viewport is not a user scroll. Avoid briefly inserting the jump pill
    // (and its extra bottom padding) in the middle of the IME animation.
    val readingHistory = !isAtBottom && !tail.following
    val showOutlinePill = qaOnly || state.showingOlder || state.older != null || turns.size >= 2
    val showJumpBottom = state.showingOlder || (readingHistory && (timelineEntries.isNotEmpty() || stream.isNotEmpty()))
    val bottomChrome = chromePadding.calculateBottomPadding()
    val navigationClearance = if (showOutlinePill || showJumpBottom) 56.dp else 12.dp

    LaunchedEffect(listState, tail, pageActive, state.showingOlder) {
        if (!pageActive || state.showingOlder) return@LaunchedEffect
        var previous = listState.layoutInfo.viewportSize.height
        snapshotFlow { listState.layoutInfo.viewportSize.height }.collect { height ->
            val delta = chatViewportFollowDelta(previous, height, initialScrollDone && tail.following,
                listState.isScrollInProgress)
            previous = height
            // Never seek to an item here. A frame may shrink by only a few pixels, or the
            // entire list may still fit; scrollBy clamps that delta to the actual overflow.
            if (delta > 0 && listState.canScrollForward) listState.scrollBy(delta.toFloat())
        }
    }

    LaunchedEffect(bottomChrome, state.showingOlder, pageActive) {
        withFrameNanos { }
        if (pageActive && tail.following && !state.showingOlder && !listState.isScrollInProgress) {
            listState.revealChatTail()
        }
    }

    Box(Modifier.weight(1f).fillMaxWidth()) {
        CompositionLocalProvider(LocalOnChatItemExpand provides { tail.following = false }) {
        LazyColumn(
            Modifier.fillMaxSize().nestedScroll(tail).then(listModifier).then(if (tokens.hyper) Modifier.scrollEndHaptic().overScrollVertical() else Modifier),
            state = listState,
            contentPadding = PaddingValues(
                top = chromePadding.calculateTopPadding() + if (qaOnly) 48.dp else 8.dp,
                bottom = bottomChrome + navigationClearance,
                start = chromePadding.calculateStartPadding(androidx.compose.ui.platform.LocalLayoutDirection.current),
                end = chromePadding.calculateEndPadding(androidx.compose.ui.platform.LocalLayoutDirection.current)),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            if (state.personaUnavailable) item(key = -1) { TimelineNotice(strings.get(R.string.chat_persona_unavailable)) }
            if (state.personaRecovered) item(key = -2) { TimelineNotice(strings.get(R.string.chat_persona_recovered)) }
            if (archivedTask != null) item(key = -4) {
                val boundGroupName = archivedTask.key.groupId?.let { gid ->
                    state.groups.firstOrNull { it.id == gid }?.name
                }
                ArchivedTaskPreviewBanner(
                    taskName = archivedTask.key.name,
                    groupName = boundGroupName,
                    canOpenTimeline = actions.taskArchive != null,
                    onOpenTimeline = { showArchivedTimeline = true },
                    onPromote = { actions.promoteArchivedSession(archivedTask.sessionId) },
                )
            }
            if (state.older != null || state.loadingOlder) item(key = -3) {
                Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
                    if (state.loadingOlder) {
                        Row(
                            Modifier.padding(vertical = 8.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            ThetaCircularProgress(size = 14.dp, strokeWidth = 2.dp)
                            Text(
                                strings.get(R.string.chat_nav_loading_older),
                                style = MaterialTheme.typography.labelMedium,
                                color = colors.onSurfaceVariant,
                            )
                        }
                    } else {
                        ThetaTextButton(onClick = { actions.older() }) { Text(strings.get(R.string.chat_older)) }
                    }
                }
            }
            if (!state.loading && !snapshot.models.loading && state.messages.isEmpty()) item(key = -5) {
                Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
                    // Center in a tall viewport, but let the entire welcome page scroll in a short one.
                    Spacer(Modifier.fillParentMaxHeight(0.85f))
                    var choosing by remember { mutableStateOf(false) }
                    if (choosing) ChatModelSheet(snapshot, actions) { choosing = false }
                    val draft = snapshot.draft
                    ChatWelcome(remember(snapshot.models.catalog) { snapshot.models.catalog.chatModelAccess() },
                        actions, compact, showSuggestions = draft.text.isBlank() && draft.images.isEmpty() &&
                            draft.documents.isEmpty() && !draft.importing && !state.active && !state.pending,
                        chooseModel = { choosing = true }, project = state.currentGroup, character = state.character,
                        active = state.active)
                }
            }
            if (showGreeting) item(key = -40) {
                CharacterOpening(state.character, compact = false)
            }
            itemsIndexed(
                items = timelineEntries,
                key = { _, entry -> entry.stableKey(state.messageOffset) },
            ) { position, entry ->
                val previous = timelineEntries.getOrNull(position - 1)
                val previousRole = previous?.role
                val isHighlighted = highlightedAbsoluteIndex != null &&
                    entry is ReadingTimelineEntry.Single &&
                    (state.messageOffset + entry.messageIndex) == highlightedAbsoluteIndex
                val highlightBg by animateColorAsState(
                    targetValue = if (isHighlighted) colors.primary.copy(alpha = 0.12f) else Color.Transparent,
                )
                val topSpacing = if (previous == null && headerItemCount > 0) 12.dp
                    else timelineGap(previous, entry, state, tokens.messageStyle == MessageStyle.COMPACT)
                Box(
                    Modifier.widthIn(max = ReadingColumnWidth)
                        .fillMaxWidth()
                        .padding(top = topSpacing)
                        .background(highlightBg, thetaShape(Corner.TILE)),
                ) {
                    when (entry) {
                        is ReadingTimelineEntry.WorkGroup -> ChatCompactThinkingCard(entry.messageIndices, snapshot, actions,
                            showAssistantLabel = previousRole != Role.ASSISTANT, qaOnly = qaOnly,
                            atLiveEdge = position == timelineEntries.lastIndex && !state.showingOlder,
                            activeAssistant = position == activeAssistantTurnStart)
                        is ReadingTimelineEntry.Single -> ChatMessage(
                            state.messages[entry.messageIndex],
                            snapshot,
                            actions,
                            showAssistantLabel = previousRole != Role.ASSISTANT,
                            hideIntermediateReasoning = qaOnly,
                            isLatestAssistant = !state.showingOlder && position == latestAssistantEntryIndex,
                            revealText = isHighlighted,
                            messageIndex = entry.messageIndex,
                            activeAssistant = position == activeAssistantTurnStart,
                        )
                        is ReadingTimelineEntry.CompletedToolGroup -> CompletedToolGroupRow(
                            entry = entry,
                            snapshot = snapshot,
                            actions = actions,
                            showAssistantLabel = previousRole != Role.ASSISTANT,
                            activeAssistant = position == activeAssistantTurnStart,
                        )
                    }
                }
            }
            if (state.recoveries.isNotEmpty()) readingItem(key = -10, gap = 12.dp) { io.github.bytejuno.thetacore.entry.QuickCaptureRecoveryCards(snapshot, actions) }

            val showUnifiedErrorCard = !state.active && !state.pending && (
                state.checkpoint != null ||
                    state.reconciliation != null ||
                    state.result?.state in setOf(RunState.PAUSED, RunState.FAILED) ||
                    state.error != null
                )
            if (showUnifiedErrorCard) readingItem(key = -12, gap = 12.dp) {
                if (state.journal.lastOrNull()?.historyRevision == state.historyRevision) {
                    var archive by remember(state.sessionId) { mutableStateOf(false) }
                    if (archive) ReplyArchiveSheet(state, actions) { archive = false }
                    ThetaTextButton(onClick = { archive = true }) { Text(strings.get(R.string.chat_reply_archive)) }
                }
                var picking by remember(state.sessionId) { mutableStateOf(false) }
                if (picking) ChatModelSheet(snapshot, actions) { picking = false }
                ChatRecoveryCard(
                    state = state,
                    switchModel = { picking = true },
                    openProviders = actions.providers,
                    onCompact = actions.compactContext,
                    onNewSession = actions.newSession,
                    configuredContextWindow = activeModel?.contextWindow,
                    onApplyContextWindow = actions.applyDetectedContextWindow,
                ) { token, action, window, confirmed ->
                    actions.recover(token, action, window, confirmed)
                }
            }
            if (state.active && liveReasoning.isNotBlank() && stream.isEmpty()) readingItem(key = THINKING_ITEM_KEY) {
                ChatThinkingTail(
                    reasoningText = liveReasoning,
                    modelLabel = state.streamingModel,
                    showAssistantLabel = timelineEntries.lastOrNull()?.role != Role.ASSISTANT,
                )
            }
            if (stream.isNotEmpty()) readingItem(key = STREAM_ITEM_KEY) {
                if (timelineEntries.lastOrNull()?.role != Role.ASSISTANT) ChatAssistantLabel(state.streamingModel, active = state.active)
                ChatAssistantBody { MarkdownText(stream) }
            }
            if (!state.active && state.scheduledRecoveries.isNotEmpty()) readingItem(key = -14, gap = 12.dp) { ScheduledRecoveryCards(state, actions.resolve) }
            state.reasoningAdjustment?.let { adjustment -> readingItem(key = -15) { ChatReasoningNotice(adjustment) } }
            val visibleNotice = state.notice?.takeUnless { n ->
                n == R.string.chat_complete ||
                    (showUnifiedErrorCard && n in setOf(R.string.chat_model_failed, R.string.chat_paused, R.string.chat_stopped))
            }
            if (visibleNotice != null || (!showUnifiedErrorCard && chatDiagnostic(state) != null)) readingItem(key = -16, gap = 4.dp) {
                Column {
                    if (visibleNotice == R.string.chat_context_compacted && actions.readSummary != null) {
                        ThetaFilterChip(false, { inspectSummary = true }, strings.get(R.string.insights_open_summary),
                            leadingIcon = { Icon(painterResource(R.drawable.ic_chat_compact), null, Modifier.size(16.dp)) })
                    } else visibleNotice?.let { TimelineNotice(strings.get(it)) }
                    if (!showUnifiedErrorCard) ChatDiagnostics(state)
                }
            }
            if (!state.showingOlder && entryFeedback != null) readingItem(key = -17) { entryFeedback() }
            chatRunIndicatorLabel(state)?.takeUnless { state.active && (liveReasoning.isNotBlank() || stream.isNotEmpty()) }?.let { label ->
                readingItem(key = -18) { ChatRunIndicator(label, useMascot = activeAssistantTurnStart < 0) }
            }
            if (!state.showingOlder && (state.pendingWakeups.isNotEmpty() || state.wakeupLimitReached)) {
                readingItem(key = WAKEUP_ITEM_KEY, gap = 12.dp) {
                    ChatAssistantBody {
                        ChatWaitingBanner(
                            wakeups = state.pendingWakeups,
                            limitReached = state.wakeupLimitReached,
                            onCheckNow = actions.triggerWakeupNow,
                            onCancel = actions.cancelWakeup,
                            trail = state.taskTrail,
                            onHold = actions.holdTaskDelivery,
                            useMascot = !state.active && activeAssistantTurnStart < 0,
                        )
                    }
                }
            }
            if (!showUnifiedErrorCard) state.error?.let { error -> readingItem(key = -19) { TimelineNotice(strings.get(error), error = true) } }
            snapshot.draft.error?.let { error -> readingItem(key = -21) {
                TimelineNotice(if (error == R.string.chat_image_limit) strings.get(error, MAX_USER_IMAGES_PER_MESSAGE) else strings.get(error), error = true)
            } }
        }
        }

        // Top Q&A-only mode indicator pill (1-tap exit back to full timeline)
        QaOnlyTopBanner(
            visible = qaOnly,
            text = strings.get(R.string.chat_nav_qa_only_banner),
            onExit = { qaOnly = false },
            modifier = Modifier.align(Alignment.TopCenter).padding(top = chromePadding.calculateTopPadding()).padding(top = 6.dp),
        )

        // Bottom-end floating quick-navigation controls: Outline / Search + Jump-to-Bottom
        if (showOutlinePill || showJumpBottom) {
            Row(
                Modifier
                    .align(Alignment.BottomEnd).padding(bottom = chromePadding.calculateBottomPadding())
                    .padding(end = maxOf(16.dp, chromePadding.calculateEndPadding(layoutDirection)), bottom = 8.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                if (showOutlinePill) {
                    val outlineLabel = if (turns.isNotEmpty() && (hasFullOutline || !state.showingOlder)) {
                        strings.get(R.string.chat_nav_outline_count, turns.size)
                    } else {
                        strings.get(R.string.chat_nav_outline)
                    }
                    ReadingNavigationPill(
                        onClick = {
                            focus.clearFocus()
                            showOutline = true
                        },
                    ) {
                        Row(
                            Modifier.height(34.dp).padding(horizontal = 10.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(5.dp),
                        ) {
                            if (tokens.hyper) {
                                Icon(
                                    painter = rememberSymbolPainter(MiuixIcons.Symbol.ListView),
                                    contentDescription = null,
                                    modifier = Modifier.size(15.dp),
                                    tint = colors.onSurfaceVariant,
                                )
                            } else {
                                Icon(painterResource(R.drawable.ic_chat_menu), null, Modifier.size(14.dp), tint = colors.onSurfaceVariant)
                            }
                            Text(outlineLabel, style = MaterialTheme.typography.labelSmall)
                        }
                    }
                }
                AnimatedVisibility(visible = showJumpBottom, enter = thetaFloatingEnter(tokens.uiStyle), exit = thetaFloatingExit(tokens.uiStyle)) {
                    val jumpDesc = strings.get(R.string.chat_nav_jump_bottom)
                    Box {
                        ReadingNavigationPill(
                            onClick = {
                                if (state.showingOlder) returnToLatest() else scope.launch {
                                    tail.following = true
                                    listState.revealChatTail(animated = true)
                                    if (tail.following && listState.canScrollForward) {
                                        listState.revealChatTail(animated = false)
                                    }
                                }
                            },
                            modifier = Modifier.height(34.dp).semantics { contentDescription = jumpDesc },
                        ) {
                            Row(
                                Modifier.padding(horizontal = 8.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(2.dp),
                            ) {
                                if (state.showingOlder) Text(strings.get(R.string.chat_nav_latest), style = MaterialTheme.typography.labelSmall)
                                if (tokens.hyper) {
                                    Icon(
                                        painter = rememberSymbolPainter(MiuixIcons.Symbol.ArrowDown),
                                        contentDescription = null,
                                        modifier = Modifier.size(16.dp),
                                    )
                                } else {
                                    Icon(painterResource(R.drawable.ic_chat_chevron_down), null, Modifier.size(16.dp))
                                }
                            }
                        }
                        if (current.active || live.stream.isNotEmpty() || current.pendingWakeups.isNotEmpty()) {
                            Box(
                                Modifier
                                    .align(Alignment.TopEnd)
                                    .offset(x = 1.dp, y = (-1).dp)
                                    .size(9.dp)
                                    .background(tokens.canvas, CircleShape)
                                    .padding(1.5.dp)
                                    .background(colors.primary, CircleShape),
                            )
                        }
                    }
                }
            }
        }
    }

    val currentTurnNumber by remember(turns, timelineEntries, state.messageOffset, headerItemCount, state.showingOlder) {
        derivedStateOf {
            if (turns.isEmpty()) return@derivedStateOf null
            if (!listState.canScrollForward && !state.showingOlder) {
                return@derivedStateOf turns.last().turnNumber
            }
            val firstTimeline = listState.layoutInfo.visibleItemsInfo
                .firstOrNull { it.index in headerItemCount until (headerItemCount + timelineEntries.size) }
                ?: return@derivedStateOf turns.last().turnNumber
            val entry = timelineEntries[firstTimeline.index - headerItemCount]
            val msgIndex = when (entry) {
                is ReadingTimelineEntry.Single -> entry.messageIndex
                is ReadingTimelineEntry.CompletedToolGroup -> entry.messageIndices.first()
                is ReadingTimelineEntry.WorkGroup -> entry.messageIndices.first()
            }
            resolveCurrentTurnNumber(turns, state.messageOffset + msgIndex)
        }
    }
    val loadedRange = state.messageOffset until (state.messageOffset + state.messages.size.toLong())

    if (showOutline && pageActive) {
        ChatOutlineSheet(
            session = current.sessionId,
            revision = current.historyRevision,
            query = query,
            onQuery = { query = it },
            search = actions.searchHistory,
            read = actions.readMatch,
            onMatch = { hit, page ->
                if (hit.sessionId == current.sessionId && hit.revision == current.historyRevision) {
                    tail.following = false
                    window = page
                    target = hit.absoluteIndex
                    showOutline = false
                }
            },
            turns = turns,
            qaOnly = qaOnly,
            hasOlder = !hasFullOutline && state.older != null,
            loadingOlder = state.loadingOlder,
            onToggleQaOnly = { qaOnly = !qaOnly },
            onLoadOlder = { actions.older() },
            onSelectTurn = { selected ->
                tail.following = false
                target = selected.absoluteIndex
            },
            currentTurnNumber = currentTurnNumber,
            loadedRange = loadedRange,
            readTurn = actions.readOutlineTurn,
            onTurnPage = { selected, page ->
                tail.following = false
                window = page
                target = selected.absoluteIndex
                showOutline = false
            },
            onDismiss = { showOutline = false },
        )
    }
    if (showArchivedTimeline && pageActive && archivedTask != null && actions.taskArchive != null) {
        io.github.bytejuno.thetacore.automation.TaskArchiveSheet(
            read = actions.taskArchive,
            taskId = archivedTask.key.taskId,
            title = archivedTask.key.name,
            channelOnly = false,
            open = { id ->
                showArchivedTimeline = false
                if (id != state.sessionId) actions.selectSession(id)
            },
            dismiss = { showArchivedTimeline = false },
            refresh = state.activeSessionIds,
            groupNames = state.groups.associate { it.id to it.name },
            onFollowUp = { id ->
                showArchivedTimeline = false
                actions.followUpArchivedSession(id)
            },
            onDeleteItem = actions.deleteArchivedSession,
        )
    }
}

@Composable
private fun ArchivedTaskPreviewBanner(
    taskName: String,
    groupName: String?,
    canOpenTimeline: Boolean,
    onOpenTimeline: () -> Unit,
    onPromote: () -> Unit,
) {
    val strings = uiStrings()
    val colors = MaterialTheme.colorScheme
    Surface(
        modifier = Modifier.fillMaxWidth().padding(bottom = 4.dp),
        shape = thetaShape(Corner.CARD),
        color = colors.surfaceContainerLow,
    ) {
        Column(
            Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 10.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Icon(painterResource(R.drawable.ic_task_archive), null, Modifier.size(18.dp), tint = colors.primary)
                Text(
                    strings.get(R.string.task_timeline_preview_banner, taskName),
                    Modifier.weight(1f),
                    style = MaterialTheme.typography.titleSmall,
                    color = colors.onSurface,
                )
            }
            Text(
                if (groupName != null) strings.get(R.string.task_timeline_preview_hint_group, groupName)
                else strings.get(R.string.task_timeline_preview_hint),
                style = MaterialTheme.typography.bodySmall,
                color = colors.onSurfaceVariant,
            )
            Row(
                Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.End,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                if (canOpenTimeline) {
                    ThetaTextButton(onClick = onOpenTimeline) {
                        Text(strings.get(R.string.task_timeline_open_timeline))
                    }
                }
                ThetaTextButton(onClick = onPromote) {
                    Text(strings.get(R.string.task_timeline_promote))
                }
            }
        }
    }
}

@Composable
private fun CompletedToolGroupRow(
    entry: ReadingTimelineEntry.CompletedToolGroup,
    snapshot: ChatUiSnapshot,
    actions: ChatUiActions,
    showAssistantLabel: Boolean,
    activeAssistant: Boolean = false,
) {
    val strings = uiStrings()
    val colors = MaterialTheme.colorScheme
    val isDark = colors.surface.luminance() < 0.5f
    val tokens = io.github.bytejuno.thetacore.ui.theme.LocalThetaThemeTokens.current
    val state = snapshot.chat
    var expanded by rememberSaveable(state.sessionId, state.messageOffset + entry.messageIndices.first()) { mutableStateOf(false) }
    ChatAssistantBody {
        Column(verticalArrangement = Arrangement.spacedBy(tokens.smallGap)) {
            if (showAssistantLabel) ChatAssistantLabel(snapshot.historicalModel(entry.messageIndices.first()), active = activeAssistant)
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
                val source = remember { MutableInteractionSource() }
                WithSafeSquircle {
                    Box(
                        Modifier.hyperPressScale(true, source)
                            .squircleSurface(color = tokens.capsuleContainer, cornerRadius = tokens.statusCorner)
                            .clickable(role = SemanticsRole.Button, interactionSource = source, indication = null, onClick = { expanded = !expanded }),
                    ) {
                        CompositionLocalProvider(LocalContentColor provides tokens.onCapsule) { summaryRow() }
                    }
                }
            } else {
                Surface(
                    onClick = { expanded = !expanded },
                    shape = tokens.capsule,
                    color = if (isDark) colors.surfaceContainerLow else colors.surfaceContainerLowest,
                    border = BorderStroke(0.7.dp, colors.outlineVariant.copy(alpha = if (isDark) 0.36f else 0.5f)),
                    contentColor = tokens.onCapsule,
                ) { summaryRow() }
            }
            ThetaExpandable(expanded, spacing = tokens.smallGap) {
                ChatStepTimeline(entry.messageIndices.flatMap { state.messages[it].parts }, snapshot, actions)
            }
        }
    }
}

internal val ChatState.hasReplyArchive: Boolean get() = journal.isNotEmpty() || olderJournal != null

@Composable
internal fun ReplyArchiveSheet(state: ChatState, actions: ChatUiActions, close: () -> Unit) {
    val strings = uiStrings()
    val enabled = !state.active && !state.loading && !state.pending
    var confirming by remember(state.sessionId) { mutableStateOf(false) }
    var target by remember(state.sessionId) { mutableStateOf<Long?>(null) }
    LaunchedEffect(state.hasReplyArchive) { if (!state.hasReplyArchive) close() }
    ThetaBottomSheet(onDismissRequest = close, skipPartiallyExpanded = true) {
        Column(Modifier.fillMaxWidth().navigationBarsPadding().padding(horizontal = 16.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(strings.get(R.string.chat_reply_archive), Modifier.weight(1f), style = MaterialTheme.typography.titleMedium)
                ThetaTextButton(enabled = enabled, onClick = { target = null; confirming = true }) {
                    Text(strings.get(R.string.chat_reply_clear), color = MaterialTheme.colorScheme.error)
                }
            }
            LazyColumn(Modifier.fillMaxWidth().weight(1f, fill = false), contentPadding = PaddingValues(bottom = 16.dp)) {
                item {
                    Text(strings.get(R.string.chat_reply_archive_notice), style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                itemsIndexed(state.journal.asReversed(), key = { _, reply -> reply.sequence }) { index, reply ->
                    if (index > 0) SettingsCardDivider(insetStart = 0.dp)
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(strings.get(replyReason(reply.reason)), Modifier.weight(1f), style = MaterialTheme.typography.labelMedium)
                        ThetaTextButton(enabled = enabled, onClick = { target = reply.sequence; confirming = true }) {
                            Text(strings.get(R.string.chat_reply_delete))
                        }
                    }
                    reply.partial.parts.forEach { part ->
                        when (part) {
                            is ContentPart.Text -> ChatAssistantBody { MarkdownText(part.text) }
                            is ContentPart.Reasoning -> part.summary?.let { ChatReasoning(it) }
                            else -> Unit
                        }
                    }
                }
                if (state.olderJournal != null) item {
                    ThetaTextButton(enabled = enabled, onClick = actions.olderReplies) { Text(strings.get(R.string.chat_reply_older)) }
                }
            }
        }
    }
    if (confirming) {
        val label = strings.get(if (target == null) R.string.chat_reply_clear else R.string.chat_reply_delete)
        ThetaConfirmDialog(
            title = label,
            message = strings.get(if (target == null) R.string.chat_reply_confirm_all else R.string.chat_reply_confirm_one),
            confirmLabel = label, dismissLabel = strings.get(R.string.cancel), destructive = true,
            confirmEnabled = enabled,
            onConfirm = { confirming = false; actions.deleteReplies(target) },
            onDismiss = { confirming = false },
        )
    }
}

@Composable
private fun QaOnlyTopBanner(
    visible: Boolean,
    text: String,
    onExit: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = MaterialTheme.colorScheme
    val tokens = LocalThetaThemeTokens.current
    Box(modifier) {
        AnimatedVisibility(
            visible = visible,
            enter = thetaFloatingEnter(tokens.uiStyle),
            exit = thetaFloatingExit(tokens.uiStyle),
        ) {
            val source = remember { MutableInteractionSource() }
            if (tokens.hyper) {
                WithSafeSquircle {
                    Box(Modifier.heightIn(min = 48.dp).hyperPressScale(true, source)
                        .squircleSurface(color = colors.primary, cornerRadius = thetaCorner(Corner.TILE))
                        .clickable(role = SemanticsRole.Button, interactionSource = source, indication = null, onClick = onExit)
                        .padding(horizontal = 14.dp, vertical = 7.dp), contentAlignment = Alignment.Center) {
                        Text(text, style = MaterialTheme.typography.labelMedium, color = colors.onPrimary)
                    }
                }
            } else {
                Surface(onClick = onExit, shape = CircleShape, color = colors.primaryContainer,
                    contentColor = colors.onPrimaryContainer, tonalElevation = 2.dp) {
                    Box(Modifier.heightIn(min = 48.dp).padding(horizontal = 14.dp, vertical = 6.dp),
                        contentAlignment = Alignment.Center) {
                        Text(text, style = MaterialTheme.typography.labelMedium)
                    }
                }
            }
        }
    }
}

@Composable
private fun ReadingNavigationPill(onClick: () -> Unit, modifier: Modifier = Modifier, content: @Composable () -> Unit) {
    val tokens = LocalThetaThemeTokens.current
    val colors = MaterialTheme.colorScheme
    val isDark = colors.surface.luminance() < 0.5f
    val borderColor = colors.outlineVariant.copy(alpha = 0.32f)
    if (tokens.hyper) {
        val source = remember { MutableInteractionSource() }
        val pillCorner = thetaCorner(Corner.TILE)
        val shape = remember(pillCorner) { GlassShape(pillCorner) }
        val fallback = Modifier
            .squircleSurface(color = tokens.composerContainer.copy(alpha = 0.90f), cornerRadius = pillCorner)
            .squircleBorder(0.5.dp, borderColor, cornerRadius = pillCorner)
        WithSafeSquircle {
            Box(modifier.padding(2.dp).sizeIn(minWidth = 34.dp, minHeight = 34.dp).hyperPressScale(true, source)
                .thetaGlassPanel(backdrop = LocalGlassPageBackdrop.current, shape = shape, isDark = isDark, fallback = fallback)
                .clickable(role = SemanticsRole.Button, interactionSource = source, indication = null, onClick = onClick),
                contentAlignment = Alignment.Center) { content() }
        }
    } else Surface(onClick = onClick, modifier = modifier.sizeIn(minWidth = 34.dp, minHeight = 34.dp), shape = CircleShape,
        color = colors.surfaceContainerHigh.copy(alpha = 0.90f), contentColor = colors.onSurface,
        border = BorderStroke(0.5.dp, borderColor), shadowElevation = 1.dp) { content() }
}

@Composable
private fun TimelineNotice(text: String, error: Boolean = false) {
    val colors = MaterialTheme.colorScheme
    val tokens = LocalThetaThemeTokens.current
    val background = if (error) colors.errorContainer.copy(alpha = 0.35f) else colors.surfaceContainerHigh.copy(alpha = 0.65f)
    val content: @Composable () -> Unit = {
        Text(text, Modifier.wrapContentWidth().padding(horizontal = 12.dp, vertical = 6.dp),
            style = MaterialTheme.typography.bodySmall, color = if (error) colors.error else colors.onSurfaceVariant)
    }
    if (tokens.hyper) {
        WithSafeSquircle {
            Box(Modifier.squircleSurface(color = background, cornerRadius = thetaCorner(Corner.CONTROL))) { content() }
        }
    } else Surface(color = background, shape = thetaShape(Corner.CONTROL), modifier = Modifier.wrapContentWidth(), content = content)
}
