package io.github.bytejuno.thetacore.chat

import android.content.ClipData
import android.widget.Toast
import androidx.activity.compose.LocalActivity
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.ClipEntry
import androidx.compose.ui.platform.LocalClipboard
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import io.github.bytejuno.thetacore.R
import io.github.bytejuno.thetacore.MainActivity
import io.github.bytejuno.thetacore.browser.BrowserRuntime
import io.github.bytejuno.thetacore.browser.SharedBrowserController
import io.github.bytejuno.thetacore.agent.ledger.InvocationRecord
import io.github.bytejuno.thetacore.chat.markdown.MarkdownDocument
import io.github.bytejuno.thetacore.chat.markdown.openMarkdownLink
import io.github.bytejuno.thetacore.settings.SettingsCard
import io.github.bytejuno.thetacore.ui.theme.*
import io.github.bytejuno.thetacore.uiStrings
import kotlinx.coroutines.*
import kotlinx.serialization.json.JsonObject

@Composable
internal fun ReplySources(session: String?, documents: Map<Int, MarkdownDocument>, records: List<InvocationRecord>,
    archived: (suspend (String, String) -> JsonObject?)?) {
    val web by produceState<List<ReplySource>>(emptyList(), session, records) {
        value = if (session == null || records.isEmpty()) emptyList() else withContext(Dispatchers.Default) {
            webReplySources(session, records, archived)
        }
    }
    val sources by produceState<List<ReplySource>>(emptyList(), documents, web) {
        value = withContext(Dispatchers.Default) {
            mergeReplySources(documents.toSortedMap().values.flatMap { it.replyLinks() }, web)
        }
    }
    if (sources.isEmpty()) return
    var open by rememberSaveable { mutableStateOf(false) }
    ThetaFilterChip(false, { open = true }, uiStrings().get(R.string.sources_count, sources.size),
        leadingIcon = { Icon(painterResource(R.drawable.ic_settings_web), null, Modifier.size(16.dp)) })
    if (open) {
        val context = LocalContext.current
        if (LocalActivity.current is MainActivity) {
            val reader = remember(context) { BrowserRuntime.get(context).controller }
            ReplySourcesReader(sources, reader) { open = false }
        } else ReplySourcesSheet(sources) { open = false }
    }
}

/** The sheet owns a separate window. Hide it while reading, keeping its state and launch scope. */
@Composable
internal fun ReplySourcesReader(sources: List<ReplySource>, reader: SharedBrowserController, close: () -> Unit) {
    val holder = rememberSaveableStateHolder()
    val scope = rememberCoroutineScope()
    val page by reader.state.collectAsState()
    val context = LocalContext.current
    val failure = uiStrings().get(R.string.browser_read_error)
    if (!page.takeoverActive) holder.SaveableStateProvider(0) {
        ReplySourcesSheet(sources, read = if (page.recoverySuspended || page.clearingData) null else { url ->
            scope.launch {
                try { reader.visitFromSource(url) }
                catch (cancelled: CancellationException) { throw cancelled }
                catch (_: Exception) { Toast.makeText(context, failure, Toast.LENGTH_SHORT).show() }
            }
        }, close = close)
    }
}

private val ReplySourceKind.label get() = when (this) {
    ReplySourceKind.ANSWER -> R.string.sources_answer
    ReplySourceKind.FETCH -> R.string.sources_fetch
    ReplySourceKind.SEARCH -> R.string.sources_search
}

@Composable
internal fun ReplySourcesSheet(sources: List<ReplySource>, read: ((String) -> Unit)? = null, close: () -> Unit) {
    val strings = uiStrings()
    val hyper = LocalThetaThemeTokens.current.hyper
    val context = LocalContext.current
    val clipboard = LocalClipboard.current
    val scope = rememberCoroutineScope()
    var query by rememberSaveable { mutableStateOf(String()) }
    var filter by rememberSaveable { mutableStateOf<ReplySourceKind?>(null) }
    val kinds = remember(sources) { ReplySourceKind.entries.filter { kind -> sources.any { kind in it.kinds } } }
    val visible = remember(sources, query, filter) { filterReplySources(sources, filter, query) }
    val list = rememberLazyListState()
    var copied by remember { mutableStateOf<String?>(null) }
    fun select(kind: ReplySourceKind?) {
        filter = kind
        list.requestScrollToItem(0)
    }
    LaunchedEffect(copied) { if (copied != null) { delay(1600); copied = null } }
    fun copy(text: String) {
        scope.launch {
            try {
                clipboard.setClipEntry(ClipEntry(ClipData.newPlainText(String(), text)))
                copied = text
            } catch (cancelled: CancellationException) { throw cancelled }
            catch (_: Exception) { Toast.makeText(context, strings.get(R.string.sources_copy_error), Toast.LENGTH_SHORT).show() }
        }
    }
    ThetaBottomSheet(onDismissRequest = close, skipPartiallyExpanded = true) {
        Column(Modifier.fillMaxWidth().navigationBarsPadding().padding(horizontal = if (hyper) 0.dp else 16.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(strings.get(R.string.sources_count, visible.size), Modifier.weight(1f), style = MaterialTheme.typography.titleLarge)
                ThetaTextButton(onClick = close) { Text(strings.get(R.string.chat_close)) }
            }
            if (sources.size > 5) ThetaSearchField(
                query = query,
                onQueryChange = { query = it; list.requestScrollToItem(0) },
                placeholder = strings.get(R.string.sources_hint),
                modifier = Modifier.fillMaxWidth(),
                onClear = { query = String(); list.requestScrollToItem(0) },
            )
            LazyColumn(Modifier.fillMaxWidth().weight(1f, fill = false), state = list,
                verticalArrangement = Arrangement.spacedBy(8.dp), contentPadding = PaddingValues(bottom = 12.dp)) {
                if (kinds.size > 1) item {
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        ThetaFilterChip(filter == null, { select(null) }, strings.get(R.string.sources_all))
                        kinds.forEach { kind -> ThetaFilterChip(filter == kind, { select(kind) }, strings.get(kind.label)) }
                    }
                }
                if (visible.isEmpty()) item {
                    Text(strings.get(R.string.sources_empty), color = MaterialTheme.colorScheme.onSurfaceVariant)
                    ThetaTextButton({ select(null); query = String() }) { Text(strings.get(R.string.sources_reset)) }
                }
                itemsIndexed(visible, key = { _, item -> item.url }) { index, item ->
                    SettingsCard {
                        Column(Modifier.fillMaxWidth().padding(start = 14.dp, end = 10.dp, top = 12.dp, bottom = 8.dp),
                            verticalArrangement = Arrangement.spacedBy(6.dp)) {
                            Text(strings.get(R.string.sources_number, index + 1, item.host), style = MaterialTheme.typography.labelMedium,
                                color = MaterialTheme.colorScheme.primary, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            if (item.title != item.host && item.title != item.url) Text(item.title,
                                style = MaterialTheme.typography.titleMedium, maxLines = 3, overflow = TextOverflow.Ellipsis)
                            if (item.excerpt.isNotBlank()) Text(item.excerpt, maxLines = 3, overflow = TextOverflow.Ellipsis,
                                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            var expanded by rememberSaveable { mutableStateOf(false) }
                            if (expanded) SelectionContainer { Text(item.url, style = MaterialTheme.typography.bodySmall) }
                            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                item.kinds.forEach { kind -> Text(strings.get(kind.label), style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant) }
                            }
                            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                                ThetaTextButton({ expanded = !expanded }, modifier = Modifier.weight(1f)) {
                                    Text(strings.get(if (expanded) R.string.sources_collapse else R.string.sources_address))
                                }
                                if (read != null) ThetaIconButton({ read(item.url) }) {
                                    Icon(painterResource(R.drawable.ic_settings_web), strings.get(R.string.browser_read_source), Modifier.size(20.dp))
                                }
                                ThetaIconButton({ copy(item.url) }) {
                                    Icon(painterResource(if (copied == item.url) R.drawable.ic_chat_copied else R.drawable.ic_chat_copy),
                                        strings.get(R.string.sources_copy), Modifier.size(19.dp))
                                }
                                ThetaIconButton({
                                    openMarkdownLink(context, item.url, strings.get(R.string.markdown_link_failed))
                                }) {
                                    Icon(painterResource(R.drawable.ic_settings_open_external), strings.get(R.string.sources_open), Modifier.size(20.dp))
                                }
                            }
                        }
                    }
                }
            }
            if (visible.size > 1) {
                val bundle = remember(visible) { replySourceAddresses(visible) }
                ThetaTonalButton({
                    if (bundle.length <= 180_000) copy(bundle)
                    else Toast.makeText(context, strings.get(R.string.sources_copy_error), Toast.LENGTH_SHORT).show()
                }, modifier = Modifier.fillMaxWidth().padding(bottom = 8.dp)) {
                    Text(if (copied == bundle) strings.get(R.string.chat_controls_copied)
                        else strings.get(R.string.sources_copy_list, visible.size))
                }
            }
        }
    }
}
