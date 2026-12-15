package io.github.bytejuno.thetacore.chat

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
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
        error != null -> TextButton(onClick = {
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
                Modifier.fillMaxWidth().weight(1f, fill = false).heightIn(max = 420.dp)
                    .then(if (tokens.hyper) Modifier.overScrollVertical() else Modifier),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                items(found.items, key = { it.absoluteIndex }) { hit ->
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
                            Text(label, style = MaterialTheme.typography.labelMedium, color = colors.primary)
                            Text(body, style = MaterialTheme.typography.bodyMedium, maxLines = 4, overflow = TextOverflow.Ellipsis)
                        }
                    }
                    if (tokens.hyper) WithSafeSquircle {
                        Box(Modifier.squircleSurface(color = tokens.composerContainer, cornerRadius = 16.dp)
                            .clickable(role = SemanticsRole.Button) { selected = hit }) { card() }
                    } else Surface(onClick = { selected = hit }, shape = RoundedCornerShape(16.dp),
                        color = if (colors.surface.luminance() < 0.5f) colors.surfaceContainer else colors.surfaceContainerLowest,
                    ) { card() }
                }
            }
        }
    }
}
