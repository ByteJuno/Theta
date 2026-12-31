package io.github.bytejuno.thetacore.chat

import androidx.compose.foundation.background
import androidx.compose.ui.draw.clip
import io.github.bytejuno.thetacore.ui.theme.thetaStateColor
import io.github.bytejuno.thetacore.ui.theme.thetaPanelColor
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role as SemanticsRole
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import io.github.bytejuno.thetacore.R
import io.github.bytejuno.thetacore.agent.run.HistoryOutline
import io.github.bytejuno.thetacore.ui.theme.Corner
import io.github.bytejuno.thetacore.ui.theme.LocalThetaThemeTokens
import androidx.compose.runtime.saveable.rememberSaveable
import io.github.bytejuno.thetacore.ui.theme.LocalThetaPageActive
import io.github.bytejuno.thetacore.ui.theme.ThetaCircularProgress
import io.github.bytejuno.thetacore.ui.theme.ThetaFilterChip
import io.github.bytejuno.thetacore.ui.theme.ThetaSearchField
import io.github.bytejuno.thetacore.ui.theme.ThetaTextButton
import io.github.bytejuno.thetacore.ui.theme.thetaShape
import io.github.bytejuno.thetacore.uiStrings
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.ensureActive
import top.yukonga.miuix.kmp.utils.overScrollVertical

/** Shared by the reader and its inspector. Only the display preference survives recreation. */
internal class ChatTrailState(val qaOnly: MutableState<Boolean>) {
    val window = mutableStateOf<ChatState?>(null)
    val target = mutableStateOf<Long?>(null)
    val searchMatch = mutableStateOf<Long?>(null)
    var visibleIndex by mutableStateOf<Long?>(null)
    var query by mutableStateOf("")
}

@Composable
internal fun rememberChatTrail(sessionId: String?): ChatTrailState {
    val qaOnly = rememberSaveable(sessionId) { mutableStateOf(false) }
    return remember(sessionId) { ChatTrailState(qaOnly) }
}

@Composable
internal fun ChatTrailPanel(current: ChatState, actions: ChatUiActions, trail: ChatTrailState, onDismiss: () -> Unit) {
    val session = current.sessionId ?: return
    val revision = current.historyRevision
    val state = trail.window.value ?: current
    val query = trail.query
    val active = LocalThetaPageActive.current
    val search = actions.searchHistory
    val read = actions.readMatch
    val readTurn = actions.readOutlineTurn
    var outline by remember(session, revision) { mutableStateOf<HistoryOutline?>(null) }
    LaunchedEffect(session, revision, active) {
        if (!active || actions.readOutline == null || readTurn == null) return@LaunchedEffect
        try {
            outline = actions.readOutline.invoke(session, revision).takeIf { it.sessionId == session && it.revision == revision }
        } catch (cancel: CancellationException) { throw cancel }
        catch (_: Exception) { /* The loaded page remains navigable offline. */ }
    }
    val turns = remember(outline, state.messages, state.messageOffset) {
        outline?.turns?.map { it.toConversationTurnSummary() } ?: buildConversationTurns(state.messages, state.messageOffset)
    }
    val currentTurnNumber = resolveCurrentTurnNumber(turns, trail.visibleIndex) ?: turns.lastOrNull()?.turnNumber
    val loadedRange = state.messageOffset until (state.messageOffset + state.messages.size)
    val strings = uiStrings()
    val colors = MaterialTheme.colorScheme
    val tokens = LocalThetaThemeTokens.current
    val needle = query.trim()
    val listState = rememberLazyListState()
    var openingTurn by remember(session, revision, query) { mutableStateOf<ConversationTurnSummary?>(null) }
    var openError by remember(session, revision, query) { mutableStateOf<Int?>(null) }
    val latestOnDismiss by rememberUpdatedState(onDismiss)

    LaunchedEffect(openingTurn, active) {
        if (!active) return@LaunchedEffect
        val selected = openingTurn ?: return@LaunchedEffect
        val outlineTurn = selected.outlineTurn ?: run {
            openingTurn = null
            return@LaunchedEffect
        }
        val reader = readTurn ?: run {
            openingTurn = null
            return@LaunchedEffect
        }
        try {
            val page = reader(outlineTurn)
            ensureActive()
            check(
                page.sessionId == outlineTurn.sessionId &&
                    page.historyRevision == outlineTurn.revision &&
                    outlineTurn.absoluteIndex - page.messageOffset in 0L until page.messages.size.toLong(),
            )
            trail.searchMatch.value = null
            trail.window.value = page
            trail.target.value = selected.absoluteIndex
            openingTurn = null
            latestOnDismiss()
        } catch (cancel: CancellationException) {
            throw cancel
        } catch (_: Exception) {
            openError = R.string.chat_nav_match_error
            openingTurn = null
        }
    }

    // A paged conversation may have searchable history even when this window has no turns.
    if (state.messages.isEmpty() && turns.isEmpty() && state.messageOffset == 0L && state.older == null &&
        !state.loading && !state.showingOlder && query.isEmpty() && !trail.qaOnly.value) {
        InspectorEmpty(R.drawable.ic_chat_inspector, R.string.chat_nav_empty_trail)
        return
    }

    Column(Modifier.fillMaxSize().padding(vertical = 6.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Row(
            Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            if (currentTurnNumber != null && turns.isNotEmpty()) {
                Surface(
                    shape = CircleShape,
                    color = colors.primary.copy(alpha = 0.12f),
                ) {
                    Text(
                        strings.get(R.string.chat_nav_outline_progress, currentTurnNumber, turns.size),
                        Modifier.padding(horizontal = 8.dp, vertical = 2.dp),
                        style = MaterialTheme.typography.labelSmall,
                        color = colors.primary,
                        fontWeight = FontWeight.SemiBold,
                    )
                }
            }
            Spacer(Modifier.weight(1f))
            ThetaFilterChip(
                selected = trail.qaOnly.value,
                onClick = { trail.qaOnly.value = !trail.qaOnly.value },
                label = strings.get(R.string.chat_nav_qa_only),
            )
        }

        ThetaSearchField(query, { if (it.length <= 512) trail.query = it }, strings.get(R.string.chat_nav_search_hint))

        if (needle.isNotEmpty() && search != null && read != null) {
            key(session, revision, needle) {
                if (active) ConversationMatches(session, revision, needle, search, read) { hit, page ->
                    trail.qaOnly.value = false
                    trail.searchMatch.value = hit.absoluteIndex
                    trail.window.value = page
                    trail.target.value = hit.absoluteIndex
                    onDismiss()
                }
            }
            return@Column
        }
        val filtered = remember(turns, query) { filterConversationTurns(turns, query) }
        LaunchedEffect(filtered, currentTurnNumber, needle.isEmpty()) {
            if (needle.isEmpty() && currentTurnNumber != null) {
                val currentIdx = filtered.indexOfFirst { it.turnNumber == currentTurnNumber }
                if (currentIdx >= 0) {
                    listState.scrollToItem((currentIdx - 2).coerceAtLeast(0))
                }
            }
        }

        if (openingTurn != null) {
            Row(
                Modifier.fillMaxWidth().padding(vertical = 10.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.Center,
            ) {
                ThetaCircularProgress(size = 16.dp, strokeWidth = 2.dp)
                Spacer(Modifier.width(10.dp))
                Text(strings.get(R.string.chat_nav_search_opening), style = MaterialTheme.typography.bodyMedium)
            }
        }
        openError?.let { errorRes ->
            ThetaTextButton(
                onClick = { openError = null },
                modifier = Modifier.align(Alignment.CenterHorizontally),
            ) {
                Text(strings.get(errorRes), style = MaterialTheme.typography.labelMedium, color = colors.error)
            }
        }

        if (outline == null && state.older != null) {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.Center) {
                ThetaTextButton(enabled = !state.loadingOlder, onClick = actions.older) {
                    if (state.loadingOlder) {
                        ThetaCircularProgress(size = 14.dp, strokeWidth = 2.dp)
                        Spacer(Modifier.width(6.dp))
                    }
                    Text(
                        strings.get(if (state.loadingOlder) R.string.chat_nav_loading_older else R.string.chat_nav_load_older_search),
                        style = MaterialTheme.typography.labelMedium,
                    )
                }
            }
        }

        if (filtered.isEmpty()) {
            InspectorEmpty(if (needle.isEmpty()) R.drawable.ic_chat_inspector else R.drawable.ic_chat_search,
                if (needle.isEmpty()) R.string.chat_nav_empty_trail else R.string.chat_nav_no_matches)
        } else {
            LazyColumn(
                state = listState,
                modifier = Modifier
                    .fillMaxWidth()
                    .weight(1f)
                    .then(if (tokens.hyper) Modifier.overScrollVertical() else Modifier),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                items(filtered, key = { it.absoluteIndex }) { turn ->
                    val isCurrent = currentTurnNumber != null && turn.turnNumber == currentTurnNumber
                    OutlineTurnRow(
                        turn = turn,
                        isCurrent = isCurrent,
                        enabled = openingTurn == null,
                        onClick = {
                            openError = null
                            val canCrossPage = turn.absoluteIndex !in loadedRange &&
                                turn.outlineTurn != null &&
                                readTurn != null
                            if (canCrossPage) {
                                openingTurn = turn
                            } else {
                                trail.target.value = turn.absoluteIndex
                                onDismiss()
                            }
                        },
                    )
                }
            }
        }
    }
}

@Composable
private fun OutlineTurnRow(
    turn: ConversationTurnSummary,
    isCurrent: Boolean = false,
    enabled: Boolean = true,
    onClick: () -> Unit,
) {
    val strings = uiStrings()
    val colors = MaterialTheme.colorScheme
    val badgeBg = thetaStateColor(if (isCurrent) colors.primary else colors.onSurface.copy(alpha = .06f))
    val badgeFg = thetaStateColor(if (isCurrent) colors.onPrimary else colors.onSurfaceVariant)
    val content: @Composable () -> Unit = {
        Row(
            Modifier.fillMaxWidth().heightIn(min = 48.dp).padding(horizontal = 12.dp, vertical = 10.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Surface(
                shape = CircleShape,
                color = badgeBg,
            ) {
                Text(
                    strings.get(R.string.chat_nav_turn_number, turn.turnNumber),
                    Modifier.padding(horizontal = 7.dp, vertical = 2.dp),
                    style = MaterialTheme.typography.labelSmall,
                    color = badgeFg,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1,
                    softWrap = false,
                )
            }
            Text(
                turn.userPreview.ifBlank { strings.get(R.string.chat_nav_turn_images) },
                Modifier.weight(1f),
                style = MaterialTheme.typography.bodyMedium,
                fontWeight = if (isCurrent) FontWeight.SemiBold else FontWeight.Medium,
                maxLines = 2,
                softWrap = true,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
    val background = thetaStateColor(if (isCurrent) colors.primary.copy(alpha = .105f) else thetaPanelColor())
    Box(Modifier.fillMaxWidth().clip(thetaShape(Corner.TILE)).background(background)
        .clickable(enabled = enabled, role = SemanticsRole.Button, onClick = onClick)) {
        content()
    }
}
