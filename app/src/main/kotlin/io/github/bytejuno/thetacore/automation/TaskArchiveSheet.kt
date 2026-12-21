package io.github.bytejuno.thetacore.automation

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import io.github.bytejuno.thetacore.R
import io.github.bytejuno.thetacore.agent.ledger.TaskArchiveItem
import io.github.bytejuno.thetacore.agent.ledger.TaskArchivePage
import io.github.bytejuno.thetacore.agent.ledger.TaskChannelPreview
import io.github.bytejuno.thetacore.settings.SettingsCard
import io.github.bytejuno.thetacore.settings.SettingsHintText
import io.github.bytejuno.thetacore.settings.SettingsLink
import io.github.bytejuno.thetacore.ui.theme.*
import io.github.bytejuno.thetacore.uiStrings
import java.time.ZoneId
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay

internal typealias ReadTaskArchive = suspend (String?, Boolean, String, Long?) -> TaskArchivePage

@Composable
internal fun TaskArchiveSheet(read: ReadTaskArchive, taskId: String?, title: String?, channelOnly: Boolean,
    open: (String) -> Unit, dismiss: () -> Unit, refresh: Any?, channels: List<TaskChannelPreview> = emptyList()) {
    val strings = uiStrings()
    val zone = remember { ZoneId.systemDefault().id }
    var chosen by rememberSaveable { mutableStateOf<String?>(null) }
    val selected = channels.firstOrNull { it.id == chosen }
    val directory = channels.isNotEmpty() && chosen == null
    val all = chosen == String()
    val heading = when {
        directory -> strings.get(R.string.task_archive_channels)
        selected != null -> selected.title
        else -> title ?: strings.get(R.string.task_archive_title)
    }
    fun back() { if (chosen != null) chosen = null else dismiss() }
    val latestRead by rememberUpdatedState(read)
    var directoryQuery by rememberSaveable { mutableStateOf(String()) }
    var text by rememberSaveable(chosen, taskId) { mutableStateOf(String()) }
    val search = if (directory) directoryQuery else text
    val channelList = rememberLazyListState()
    ThetaBottomSheet(onDismissRequest = dismiss, skipPartiallyExpanded = true) {
        Column(Modifier.fillMaxWidth().navigationBarsPadding().imePadding()
            .padding(horizontal = if (LocalThetaThemeTokens.current.hyper) 0.dp else 16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                if (chosen != null) IconButton(onClick = ::back) {
                    Icon(painterResource(R.drawable.ic_settings_back), strings.get(R.string.task_archive_channels))
                }
                Text(heading, Modifier.weight(1f), style = MaterialTheme.typography.titleLarge,
                    maxLines = 2, overflow = TextOverflow.Ellipsis)
                TextButton(dismiss) { Text(strings.get(R.string.close)) }
            }
            ThetaTextField(search, {
                if (directory) { directoryQuery = it.take(256); channelList.requestScrollToItem(0) }
                else text = it.take(256)
            }, Modifier.fillMaxWidth(), singleLine = true, leadingIcon = {
                Icon(painterResource(R.drawable.ic_chat_search), null)
            }, placeholder = {
                Text(strings.get(if (directory) R.string.task_archive_search_channels else R.string.task_archive_hint),
                    maxLines = 1, overflow = TextOverflow.Ellipsis)
            }, trailingIcon = if (search.isEmpty()) null else ({
                IconButton({ if (directory) directoryQuery = String() else text = String() }) {
                    Icon(painterResource(R.drawable.ic_chat_remove_image), strings.get(R.string.chat_search_clear))
                }
            }))
            if (directory) {
                val matches = channels.filter { it.title.contains(directoryQuery.trim(), ignoreCase = true) }
                LazyColumn(Modifier.weight(1f, fill = false), state = channelList,
                    verticalArrangement = Arrangement.spacedBy(8.dp), contentPadding = PaddingValues(bottom = 12.dp)) {
                    item { SettingsCard { SettingsLink(strings.get(R.string.task_archive_all), null) { chosen = String() } } }
                    if (matches.isEmpty()) item { SettingsHintText(strings.get(R.string.task_history_none)) }
                    items(matches, key = { it.id }) { entry ->
                        SettingsCard {
                            val count = strings.get(R.string.task_archive_count, entry.count)
                            SettingsLink(entry.title, strings.get(R.string.task_archive_newest, count,
                                formattedInstant(entry.lastAt, zone))) { chosen = entry.id }
                        }
                    }
                }
            } else key(taskId, chosen, text.trim()) {
                val query = text.trim()
                val rows = remember { mutableStateListOf<TaskArchiveItem>() }
                var cursor by remember { mutableStateOf<Long?>(null) }
                var next by remember { mutableStateOf<Long?>(null) }
                var retry by remember { mutableIntStateOf(0) }
                var loading by remember { mutableStateOf(true) }
                var failure by remember { mutableStateOf(false) }
                LaunchedEffect(refresh, cursor, retry) {
                    loading = true
                    failure = false
                    val start = cursor
                    try {
                        if (query.isNotEmpty() && start == null) delay(180)
                        val page = latestRead(if (all) null else chosen ?: taskId, channelOnly && !all, query, start)
                        if (start == null) rows.clear()
                        rows.addAll(page.items)
                        next = page.next
                    } catch (cancelled: CancellationException) { throw cancelled }
                    catch (_: Exception) { failure = true }
                    finally { loading = false }
                }
                if (loading) ThetaLinearProgress(Modifier.fillMaxWidth())
                LazyColumn(Modifier.weight(1f, fill = false), verticalArrangement = Arrangement.spacedBy(8.dp),
                    contentPadding = PaddingValues(bottom = 12.dp)) {
                    if (rows.isNotEmpty()) item { SettingsHintText(strings.get(R.string.task_archive_note)) }
                    if (rows.isEmpty() && !loading && !failure) item {
                        SettingsHintText(strings.get(if (query.isBlank()) R.string.task_archive_empty else R.string.task_history_none))
                    }
                    items(rows, key = { it.seq }) { item ->
                        SettingsCard {
                            Column(Modifier.fillMaxWidth().clickable { dismiss(); open(item.sessionId) }.padding(14.dp),
                                verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                if (heading != item.key.name) Text(item.key.name, style = MaterialTheme.typography.titleMedium,
                                    maxLines = 2, overflow = TextOverflow.Ellipsis)
                                Row(verticalAlignment = Alignment.CenterVertically) {
                                    Text(dispatchTime(item.key.startedAt, zone), Modifier.weight(1f),
                                        style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.primary)
                                    Icon(painterResource(R.drawable.ic_settings_chevron), null, Modifier.size(16.dp),
                                        tint = MaterialTheme.colorScheme.onSurfaceVariant)
                                }
                                Text(item.excerpt.ifBlank { strings.get(R.string.task_archive_placeholder) },
                                    style = MaterialTheme.typography.bodyMedium, maxLines = 5, overflow = TextOverflow.Ellipsis)
                            }
                        }
                    }
                    if (failure) item { TextButton({ retry++ }) { Text(strings.get(R.string.task_archive_retry)) } }
                    else if (!loading && next != null) item {
                        TextButton({ cursor = next }, Modifier.fillMaxWidth()) { Text(strings.get(R.string.task_archive_more)) }
                    }
                }
            }
        }
    }
}
