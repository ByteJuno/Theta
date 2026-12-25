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
import io.github.bytejuno.thetacore.settings.SettingsCardDivider
import io.github.bytejuno.thetacore.settings.SettingsHintText
import io.github.bytejuno.thetacore.settings.SettingsLink
import io.github.bytejuno.thetacore.ui.theme.*
import io.github.bytejuno.thetacore.uiStrings
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay

internal typealias ReadTaskArchive = suspend (String?, Boolean, String, Long?) -> TaskArchivePage

private val archiveDayFormatter: DateTimeFormatter = DateTimeFormatter.ISO_LOCAL_DATE

@Composable
internal fun TaskArchiveSheet(
    read: ReadTaskArchive,
    taskId: String?,
    title: String?,
    channelOnly: Boolean,
    open: (String) -> Unit,
    dismiss: () -> Unit,
    refresh: Any?,
    channels: List<TaskChannelPreview> = emptyList(),
    groupNames: Map<String, String> = emptyMap(),
    onFollowUp: ((String) -> Unit)? = null,
    onDeleteItem: ((String) -> Unit)? = null,
) {
    val strings = uiStrings()
    val colors = MaterialTheme.colorScheme
    val zoneId = remember { ZoneId.systemDefault() }
    val zone = zoneId.id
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
    var promotedOnly by rememberSaveable(chosen, taskId) { mutableStateOf(false) }
    var deletingItem by remember { mutableStateOf<TaskArchiveItem?>(null) }
    val search = if (directory) directoryQuery else text
    val channelList = rememberLazyListState()
    ThetaBottomSheet(onDismissRequest = dismiss, skipPartiallyExpanded = true) {
        Column(Modifier.fillMaxWidth().navigationBarsPadding().imePadding()
            .padding(horizontal = if (LocalThetaThemeTokens.current.hyper) 0.dp else 16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                if (chosen != null) ThetaIconButton(onClick = ::back) {
                    Icon(painterResource(R.drawable.ic_settings_back), strings.get(R.string.task_archive_channels))
                }
                Text(heading, Modifier.weight(1f), style = MaterialTheme.typography.titleLarge,
                    maxLines = 2, overflow = TextOverflow.Ellipsis)
                ThetaTextButton(dismiss) { Text(strings.get(R.string.close)) }
            }
            ThetaSearchField(search, {
                if (directory) { directoryQuery = it.take(256); channelList.requestScrollToItem(0) }
                else text = it.take(256)
            }, strings.get(if (directory) R.string.task_archive_search_channels else R.string.task_archive_hint))
            if (directory) {
                val matches = channels.filter {
                    val q = directoryQuery.trim()
                    q.isEmpty() || it.title.contains(q, ignoreCase = true) ||
                        it.latestExcerpt.contains(q, ignoreCase = true) ||
                        it.groupId?.let(groupNames::get)?.contains(q, ignoreCase = true) == true
                }
                LazyColumn(Modifier.weight(1f, fill = false), state = channelList,
                    verticalArrangement = Arrangement.spacedBy(8.dp), contentPadding = PaddingValues(bottom = 12.dp)) {
                    item { SettingsCard { SettingsLink(strings.get(R.string.task_archive_all), null) { chosen = String() } } }
                    if (matches.isEmpty()) item { SettingsHintText(strings.get(R.string.task_history_none)) }
                    items(matches, key = { it.id }) { entry ->
                        SettingsCard {
                            val count = strings.get(R.string.task_archive_count, entry.count)
                            val newest = strings.get(R.string.task_archive_newest, count, formattedInstant(entry.lastAt, zone))
                            val groupName = entry.groupId?.let(groupNames::get)
                            val subtitle = if (groupName != null) strings.get(R.string.task_center_run_info, groupName, newest) else newest
                            SettingsLink(entry.title, subtitle) { chosen = entry.id }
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
                val hasPromoted = rows.any { it.opened }
                if (hasPromoted || promotedOnly) {
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        ThetaFilterChip(!promotedOnly, { promotedOnly = false }, strings.get(R.string.task_timeline_filter_all))
                        ThetaFilterChip(promotedOnly, { promotedOnly = true }, strings.get(R.string.task_timeline_filter_promoted))
                    }
                }
                val visibleRows = if (promotedOnly) rows.filter { it.opened } else rows
                val today = remember { LocalDate.now(zoneId) }
                if (loading) ThetaLinearProgress(Modifier.fillMaxWidth())
                LazyColumn(Modifier.weight(1f, fill = false), verticalArrangement = Arrangement.spacedBy(8.dp),
                    contentPadding = PaddingValues(bottom = 12.dp)) {
                    if (visibleRows.isNotEmpty()) item { SettingsHintText(strings.get(R.string.task_archive_note)) }
                    if (visibleRows.isEmpty() && !loading && !failure) item {
                        SettingsHintText(strings.get(if (query.isBlank() && !promotedOnly) R.string.task_archive_empty else R.string.task_history_none))
                    }
                    var previousDate: LocalDate? = null
                    visibleRows.forEach { item ->
                        val itemDate = runCatching {
                            Instant.ofEpochMilli(item.key.startedAt).atZone(zoneId).toLocalDate()
                        }.getOrNull()
                        if (itemDate != null && itemDate != previousDate) {
                            previousDate = itemDate
                            val dateLabel = when (itemDate) {
                                today -> strings.get(R.string.task_date_today)
                                today.minusDays(1) -> strings.get(R.string.task_date_yesterday)
                                else -> itemDate.format(archiveDayFormatter)
                            }
                            item(key = -(item.seq + 1L)) {
                                Text(
                                    dateLabel,
                                    Modifier.padding(start = 4.dp, top = 4.dp),
                                    style = MaterialTheme.typography.labelMedium,
                                    color = colors.onSurfaceVariant,
                                )
                            }
                        }
                        item(key = item.seq) {
                            TaskTimelineCard(
                                item = item,
                                heading = heading,
                                zone = zone,
                                groupName = item.key.groupId?.let(groupNames::get),
                                onOpen = { dismiss(); open(item.sessionId) },
                                onFollowUp = onFollowUp?.let { follow -> { dismiss(); follow(item.sessionId) } },
                                onRequestDelete = onDeleteItem?.let { { deletingItem = item } },
                            )
                        }
                    }
                    if (failure) item { ThetaTextButton({ retry++ }) { Text(strings.get(R.string.task_archive_retry)) } }
                    else if (!loading && next != null) item {
                        ThetaTextButton({ cursor = next }, Modifier.fillMaxWidth()) { Text(strings.get(R.string.task_archive_more)) }
                    }
                }
                deletingItem?.let { target ->
                    ThetaConfirmDialog(
                        title = strings.get(R.string.task_timeline_delete_item),
                        message = strings.get(R.string.task_timeline_delete_confirm),
                        confirmLabel = strings.get(R.string.automation_delete),
                        dismissLabel = strings.get(R.string.cancel),
                        destructive = true,
                        onConfirm = {
                            deletingItem = null
                            rows.removeAll { it.sessionId == target.sessionId }
                            onDeleteItem?.invoke(target.sessionId)
                        },
                        onDismiss = { deletingItem = null },
                    )
                }
            }
        }
    }
}

@Composable
private fun TaskTimelineCard(
    item: TaskArchiveItem,
    heading: String,
    zone: String,
    groupName: String?,
    onOpen: () -> Unit,
    onFollowUp: (() -> Unit)?,
    onRequestDelete: (() -> Unit)?,
) {
    val strings = uiStrings()
    val colors = MaterialTheme.colorScheme
    val status = remember(item.status) {
        item.status.takeIf { it.isNotBlank() }?.let { runCatching { ScheduledStatus.valueOf(it) }.getOrNull() }
    }
    var expanded by rememberSaveable(item.seq) { mutableStateOf(false) }
    var truncated by remember(item.excerpt) { mutableStateOf(false) }
    SettingsCard {
        Column(
            Modifier.fillMaxWidth().clickable(onClick = onOpen).padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            if (heading != item.key.name) {
                Text(
                    item.key.name,
                    style = MaterialTheme.typography.titleMedium,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                Text(
                    dispatchTime(item.key.startedAt, zone),
                    Modifier.weight(1f),
                    style = MaterialTheme.typography.bodySmall,
                    color = colors.primary,
                )
                ThetaRowArrow()
            }
            val badges = buildList<Pair<String, Boolean>> {
                status?.let { s ->
                    add(strings.get(s.runLabel()) to (s == ScheduledStatus.ATTENTION || s == ScheduledStatus.FAILED))
                }
                if (item.changed == true) add(strings.get(R.string.task_timeline_changed_badge) to false)
                if (item.opened) add(strings.get(R.string.task_timeline_promoted_badge) to false)
                if (groupName != null && heading != item.key.name) add(groupName to false)
            }
            if (badges.isNotEmpty()) {
                FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    badges.forEach { (label, alert) ->
                        Surface(
                            shape = thetaShape(Corner.TAG),
                            color = if (alert) colors.errorContainer else colors.surfaceContainerHigh,
                        ) {
                            Text(
                                label,
                                Modifier.padding(horizontal = 8.dp, vertical = 2.dp),
                                style = MaterialTheme.typography.labelSmall,
                                color = if (alert) colors.onErrorContainer else colors.onSurfaceVariant,
                            )
                        }
                    }
                }
            }
            Text(
                item.excerpt.ifBlank { strings.get(R.string.task_archive_placeholder) },
                style = MaterialTheme.typography.bodyMedium,
                maxLines = if (expanded) Int.MAX_VALUE else 5,
                overflow = TextOverflow.Ellipsis,
                onTextLayout = { if (!expanded) truncated = it.hasVisualOverflow },
            )
            if (truncated || expanded) {
                ThetaTextButton({ expanded = !expanded }, contentPadding = PaddingValues(horizontal = 6.dp, vertical = 0.dp)) {
                    Text(strings.get(if (expanded) R.string.chat_nav_collapse_message else R.string.chat_nav_expand_message))
                }
            }
        }
        if (onFollowUp != null || onRequestDelete != null) {
            SettingsCardDivider()
            Row(
                Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 2.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.End,
            ) {
                if (onFollowUp != null && !item.opened) {
                    ThetaTextButton(onClick = onFollowUp) {
                        Text(strings.get(R.string.task_timeline_follow_up))
                    }
                }
                if (onRequestDelete != null) {
                    ThetaIconButton(onClick = onRequestDelete) {
                        Icon(
                            painterResource(R.drawable.ic_chat_delete),
                            strings.get(R.string.task_timeline_delete_item),
                            tint = colors.onSurfaceVariant,
                        )
                    }
                }
            }
        }
    }
}
