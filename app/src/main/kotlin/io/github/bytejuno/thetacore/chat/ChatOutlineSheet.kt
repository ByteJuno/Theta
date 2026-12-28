package io.github.bytejuno.thetacore.chat

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.luminance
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
import io.github.bytejuno.thetacore.ui.theme.WithSafeSquircle
import io.github.bytejuno.thetacore.ui.theme.hyperPressScale
import io.github.bytejuno.thetacore.ui.theme.thetaCorner
import io.github.bytejuno.thetacore.ui.theme.thetaShape
import io.github.bytejuno.thetacore.uiStrings
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.ensureActive
import top.yukonga.miuix.kmp.squircle.squircleSurface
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
            Box(Modifier.fillMaxWidth().padding(vertical = 28.dp), contentAlignment = Alignment.Center) {
                Text(
                    strings.get(if (needle.isEmpty()) R.string.chat_nav_empty_trail else R.string.chat_nav_no_matches),
                    style = MaterialTheme.typography.bodyMedium,
                    color = colors.onSurfaceVariant,
                )
            }
        } else {
            LazyColumn(
                state = listState,
                modifier = Modifier
                    .fillMaxWidth()
                    .weight(1f)
                    .then(if (tokens.hyper) Modifier.overScrollVertical() else Modifier),
                verticalArrangement = Arrangement.spacedBy(8.dp),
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
    val isDark = colors.surface.luminance() < 0.5f
    val tokens = LocalThetaThemeTokens.current
    val badgeBg = if (isCurrent) colors.primary else colors.primary.copy(alpha = 0.12f)
    val badgeFg = if (isCurrent) colors.onPrimary else colors.primary
    val content: @Composable () -> Unit = {
        Row(
            Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 11.dp),
            horizontalArrangement = Arrangement.spacedBy(10.dp),
            verticalAlignment = Alignment.Top,
        ) {
            Surface(
                shape = CircleShape,
                color = badgeBg,
                modifier = Modifier.padding(top = 2.dp),
            ) {
                Text(
                    strings.get(R.string.chat_nav_turn_number, turn.turnNumber),
                    Modifier.padding(horizontal = 7.dp, vertical = 2.dp),
                    style = MaterialTheme.typography.labelSmall,
                    color = badgeFg,
                    fontWeight = FontWeight.SemiBold,
                )
            }
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(
                    turn.userPreview.ifBlank { strings.get(R.string.chat_nav_turn_images) },
                    style = MaterialTheme.typography.bodyMedium,
                    fontWeight = if (isCurrent) FontWeight.SemiBold else FontWeight.Medium,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
                if (turn.assistantPreview.isNotBlank()) {
                    Text(
                        turn.assistantPreview,
                        style = MaterialTheme.typography.bodySmall,
                        color = colors.onSurfaceVariant,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                if (turn.toolCount > 0 || turn.hasImages) {
                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        if (turn.toolCount > 0) {
                            Text(
                                strings.get(R.string.chat_nav_turn_tools, turn.toolCount),
                                style = MaterialTheme.typography.labelSmall,
                                color = colors.primary,
                            )
                        }
                        if (turn.hasImages) {
                            Text(
                                strings.get(R.string.chat_nav_turn_images),
                                style = MaterialTheme.typography.labelSmall,
                                color = colors.onSurfaceVariant,
                            )
                        }
                    }
                }
            }
        }
    }
    if (tokens.hyper) {
        val source = remember { MutableInteractionSource() }
        val cardColor = if (isCurrent) {
            colors.primaryContainer.copy(alpha = if (isDark) 0.42f else 0.55f)
        } else {
            tokens.composerContainer
        }
        WithSafeSquircle {
            Box(
                Modifier
                    .fillMaxWidth()
                    .hyperPressScale(enabled, source)
                    .squircleSurface(color = cardColor, cornerRadius = thetaCorner(Corner.TILE))
                    .clickable(enabled = enabled, role = SemanticsRole.Button, interactionSource = source, indication = null, onClick = onClick),
            ) { content() }
        }
    } else {
        val cardColor = if (isCurrent) {
            colors.primaryContainer.copy(alpha = if (isDark) 0.36f else 0.45f)
        } else if (isDark) {
            colors.surfaceContainer
        } else {
            colors.surfaceContainerLowest
        }
        val borderColor = if (isCurrent) {
            colors.primary.copy(alpha = 0.55f)
        } else {
            colors.outlineVariant.copy(alpha = if (isDark) 0.38f else 0.5f)
        }
        Surface(
            enabled = enabled,
            onClick = onClick,
            shape = thetaShape(Corner.TILE),
            color = cardColor,
            border = BorderStroke(if (isCurrent) 1.dp else 0.7.dp, borderColor),
            modifier = Modifier.fillMaxWidth(),
        ) { content() }
    }
}
