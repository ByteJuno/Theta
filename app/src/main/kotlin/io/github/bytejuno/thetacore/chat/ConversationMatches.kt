package io.github.bytejuno.thetacore.chat

import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.semantics.Role as SemanticsRole
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import io.github.bytejuno.thetacore.R
import io.github.bytejuno.thetacore.agent.protocol.Role
import io.github.bytejuno.thetacore.agent.run.HistoryMatch
import io.github.bytejuno.thetacore.agent.run.HistoryMatches
import io.github.bytejuno.thetacore.ui.theme.*
import io.github.bytejuno.thetacore.uiStrings
import kotlinx.coroutines.*
import top.yukonga.miuix.kmp.squircle.squircleSurface
import top.yukonga.miuix.kmp.utils.overScrollVertical

@Composable
internal fun ColumnScope.ConversationMatches(
    session: String,
    revision: Long,
    needle: String,
    search: suspend (String, Long, String) -> HistoryMatches,
    read: suspend (HistoryMatch) -> ChatState,
    onMatch: (HistoryMatch, ChatState) -> Unit,
) {
    val strings = uiStrings()
    val colors = MaterialTheme.colorScheme
    val tokens = LocalThetaThemeTokens.current
    var attempt by remember { mutableIntStateOf(0) }
    var results by remember { mutableStateOf<HistoryMatches?>(null) }
    var selected by remember { mutableStateOf<HistoryMatch?>(null) }
    var failure by remember { mutableStateOf<Int?>(null) }
    val reveal by rememberUpdatedState(onMatch)
    val focus = androidx.compose.ui.platform.LocalFocusManager.current
    LaunchedEffect(attempt) {
        delay(220)
        try {
            val found = search(session, revision, needle)
            ensureActive()
            check(found.items.all { it.sessionId == session && it.revision == revision })
            results = found
        } catch (cancel: CancellationException) { throw cancel }
        catch (_: Exception) { failure = R.string.chat_nav_search_error }
    }
    LaunchedEffect(selected) {
        val hit = selected ?: return@LaunchedEffect
        val page = try {
            read(hit).also {
                ensureActive()
                check(it.sessionId == session && it.historyRevision == revision &&
                    hit.absoluteIndex - it.messageOffset in 0L until it.messages.size.toLong())
            }
        } catch (cancel: CancellationException) { throw cancel }
        catch (_: Exception) {
            failure = R.string.chat_nav_match_error
            return@LaunchedEffect
        }
        focus.clearFocus()
        reveal(hit, page)
    }
    val found = results
    val error = failure
    when {
        error != null -> ThetaTextButton(onClick = {
            failure = null
            selected = null
            results = null
            attempt++
        }, modifier = Modifier.align(Alignment.CenterHorizontally)) { Text(strings.get(error)) }
        found == null || selected != null -> Row(
            Modifier.fillMaxWidth().padding(vertical = 14.dp), verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.Center,
        ) {
            ThetaCircularProgress(size = 16.dp, strokeWidth = 2.dp)
            Spacer(Modifier.width(10.dp))
            Text(strings.get(if (found == null) R.string.chat_nav_searching else R.string.chat_nav_search_opening),
                style = MaterialTheme.typography.bodyMedium)
        }
        found.items.isEmpty() -> Text(strings.get(R.string.chat_nav_no_matches),
            Modifier.align(Alignment.CenterHorizontally).padding(vertical = 20.dp), color = colors.onSurfaceVariant)
        else -> {
            Text(pluralStringResource(if (found.truncated) R.plurals.chat_nav_search_more else R.plurals.chat_nav_search_count,
                found.items.size, found.items.size), style = MaterialTheme.typography.labelMedium, color = colors.onSurfaceVariant)
            LazyColumn(
                Modifier.fillMaxWidth().weight(1f)
                    .then(if (tokens.hyper) Modifier.overScrollVertical() else Modifier),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                items(found.items, key = { it.absoluteIndex }) { hit ->
                    MatchCard(hit) { selected = hit }
                }
            }
        }
    }
}

@Composable
private fun MatchCard(hit: HistoryMatch, title: String? = null, enabled: Boolean = true, onClick: () -> Unit) {
    val strings = uiStrings()
    val colors = MaterialTheme.colorScheme
    val tokens = LocalThetaThemeTokens.current
    val body = remember(hit, colors.primaryContainer, colors.onPrimaryContainer) {
        buildAnnotatedString {
            hit.excerpt.forEach { append(if (it.isWhitespace()) ' ' else it) }
            addStyle(SpanStyle(background = colors.primaryContainer, color = colors.onPrimaryContainer,
                fontWeight = FontWeight.Bold), hit.start, hit.end)
        }
    }
    val label = strings.get(if (hit.role == Role.USER) R.string.chat_nav_search_user
        else R.string.chat_nav_search_assistant, hit.absoluteIndex + 1)
    val card: @Composable () -> Unit = {
        Column(Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 11.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp)) {
            if (title != null) Text(title, style = MaterialTheme.typography.titleSmall, maxLines = 1,
                overflow = TextOverflow.Ellipsis)
            Text(label, style = MaterialTheme.typography.labelMedium, color = colors.primary)
            Text(body, style = MaterialTheme.typography.bodyMedium, maxLines = 4, overflow = TextOverflow.Ellipsis)
        }
    }
    if (tokens.hyper) WithSafeSquircle {
        Box(Modifier.squircleSurface(color = tokens.composerContainer, cornerRadius = thetaCorner(Corner.TILE))
            .clickable(enabled = enabled, role = SemanticsRole.Button, onClick = onClick)) { card() }
    } else {
        val source = remember { MutableInteractionSource() }
        Surface(onClick = onClick, enabled = enabled, shape = thetaShape(Corner.TILE),
            interactionSource = source, modifier = Modifier.thetaPress(enabled, source),
            color = if (colors.surface.luminance() < 0.5f) colors.surfaceContainer else colors.surfaceContainerLowest,
        ) { card() }
    }
}

@Composable
internal fun ColumnScope.DrawerMatches(group: io.github.bytejuno.thetacore.agent.ledger.SessionGroupFilter,
    query: String, enabled: Boolean, search: SearchConversations, open: (HistoryMatch) -> Unit) {
    val strings = uiStrings()
    val tokens = LocalThetaThemeTokens.current
    val colors = MaterialTheme.colorScheme
    var attempt by remember { mutableIntStateOf(0) }
    var result by remember(attempt) { mutableStateOf(ConversationResults(emptyList(), 0)) }
    var failed by remember(attempt) { mutableStateOf(false) }
    LaunchedEffect(attempt) {
        if (query.isEmpty()) return@LaunchedEffect
        delay(260)
        try {
            search(group, query).collect { ensureActive(); result = it }
        } catch (cancel: CancellationException) { throw cancel }
        catch (_: Exception) { failed = true }
    }
    val found = result
    LazyColumn(
        Modifier.fillMaxWidth().weight(1f).navigationBarsPadding().imePadding()
            .then(if (tokens.hyper) Modifier.overScrollVertical() else Modifier),
        verticalArrangement = Arrangement.spacedBy(8.dp),
        contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 4.dp, bottom = 16.dp),
    ) {
        item {
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                if (failed || found.partial) ThetaTextButton(onClick = { attempt++ }) {
                    Text(strings.get(if (failed) R.string.chat_nav_search_error else R.string.chat_drawer_match_partial))
                }
                if (!failed && query.isNotEmpty() && !found.complete) Row(verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    ThetaCircularProgress(size = 16.dp, strokeWidth = 2.dp)
                    Text(strings.get(R.string.chat_drawer_match_progress), style = MaterialTheme.typography.bodySmall)
                }
                val label = when {
                    query.isEmpty() -> strings.get(R.string.chat_drawer_match_prompt)
                    found.limited -> strings.get(R.string.chat_drawer_match_limited)
                    found.items.isNotEmpty() -> pluralStringResource(R.plurals.chat_drawer_match_count,
                        found.items.size, found.items.size)
                    found.complete && !found.partial -> strings.get(R.string.chat_nav_no_matches)
                    else -> null
                }
                if (label != null) Text(label, style = MaterialTheme.typography.bodySmall, color = colors.onSurfaceVariant)
            }
        }
        items(found.items, key = { it.hit.sessionId }) { item ->
            MatchCard(item.hit, item.preview.title ?: strings.get(R.string.chat_session_number, item.number), enabled) {
                open(item.hit)
            }
        }
    }
}
