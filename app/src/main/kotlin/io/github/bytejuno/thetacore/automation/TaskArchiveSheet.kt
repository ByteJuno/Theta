package io.github.bytejuno.thetacore.automation

import android.icu.text.DateFormat
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import io.github.bytejuno.thetacore.R
import io.github.bytejuno.thetacore.agent.ledger.TaskArchiveItem
import io.github.bytejuno.thetacore.agent.ledger.TaskArchivePage
import io.github.bytejuno.thetacore.agent.ledger.TaskChannelPreview
import io.github.bytejuno.thetacore.chat.markdown.keepChineseEnding
import io.github.bytejuno.thetacore.settings.SettingsFilterBar
import io.github.bytejuno.thetacore.settings.SettingsListItem
import io.github.bytejuno.thetacore.settings.SettingsHintText
import io.github.bytejuno.thetacore.settings.SettingsLink
import io.github.bytejuno.thetacore.ui.theme.*
import io.github.bytejuno.thetacore.uiStrings
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay

internal typealias ReadTaskArchive = suspend (String?, Boolean, String, Long?) -> TaskArchivePage

private val archiveClock = DateTimeFormatter.ofLocalizedTime(FormatStyle.SHORT)

@Composable
internal fun timelineClockLabel(millis: Long, zone: ZoneId): String =
    Instant.ofEpochMilli(millis).atZone(zone).format(archiveClock.withLocale(LocalConfiguration.current.locales[0]))

@Composable
internal fun TimelineDayHeader(millis: Long, zone: ZoneId) {
    val colors = MaterialTheme.colorScheme
    Row(Modifier.fillMaxWidth().padding(top = 12.dp, bottom = 4.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        Text(archiveDateLabel(millis, zone), Modifier.semantics { heading() },
            style = MaterialTheme.typography.titleSmall, color = colors.onSurface)
        ThetaDivider(Modifier.weight(1f), color = colors.onSurface.copy(alpha = 0.12f))
    }
}

@Composable
internal fun archiveDateLabel(millis: Long, zone: ZoneId = ZoneId.systemDefault()): String {
    val strings = uiStrings()
    val date = Instant.ofEpochMilli(millis).atZone(zone).toLocalDate()
    val today = LocalDate.now(zone)
    if (date == today) return strings.get(R.string.task_date_today)
    if (date == today.minusDays(1)) return strings.get(R.string.task_date_yesterday)
    val locale = LocalConfiguration.current.locales[0]
    val sameYear = today.year == date.year
    val formatter = remember(locale, sameYear) {
        val pattern = android.text.format.DateFormat.getBestDateTimePattern(locale, if (sameYear) DateFormat.ABBR_MONTH_DAY else DateFormat.YEAR_ABBR_MONTH_DAY)
        DateTimeFormatter.ofPattern(pattern, locale)
    }
    return date.format(formatter)
}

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
    ThetaBottomSheet(onDismissRequest = dismiss, skipPartiallyExpanded = true, horizontalInset = if (LocalThetaThemeTokens.current.hyper) 0.dp else 16.dp) {
        Column(Modifier.fillMaxWidth().navigationBarsPadding().imePadding(),
            verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                if (chosen != null) ThetaIconButton(onClick = ::back) {
                    Icon(painterResource(R.drawable.ic_settings_back), strings.get(R.string.task_archive_channels))
                }
                Text(heading, Modifier.weight(1f).semantics { heading() }, style = MaterialTheme.typography.titleLarge,
                    maxLines = 2, overflow = TextOverflow.Ellipsis)
                ThetaIconButton(dismiss) {
                    Icon(painterResource(R.drawable.ic_chat_remove_image), strings.get(R.string.close), Modifier.size(20.dp))
                }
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
                    contentPadding = PaddingValues(bottom = 12.dp)) {
                    item {
                        SettingsListItem(0, matches.size + 1) {
                            SettingsLink(strings.get(R.string.task_archive_all), null) { chosen = String() }
                        }
                    }
                    if (matches.isEmpty()) item { SettingsHintText(strings.get(R.string.task_history_none)) }
                    itemsIndexed(matches, key = { _, entry -> entry.id }) { index, entry ->
                        SettingsListItem(index + 1, matches.size + 1) {
                            val count = strings.get(R.string.task_archive_count, entry.count)
                            val date = archiveDateLabel(entry.lastAt, zoneId)
                            val newest = strings.get(R.string.task_archive_newest, count, date)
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
                    SettingsFilterBar(listOf(false, true), promotedOnly, {
                        strings.get(if (it) R.string.task_timeline_filter_promoted else R.string.task_timeline_filter_all)
                    }) { promotedOnly = it }
                }
                val visibleRows = if (promotedOnly) rows.filter { it.opened } else rows
                if (loading) ThetaLinearProgress(Modifier.fillMaxWidth())
                LazyColumn(Modifier.weight(1f, fill = false), contentPadding = PaddingValues(bottom = 12.dp)) {
                    if (visibleRows.isEmpty() && !loading && !failure) item {
                        SettingsHintText(strings.get(if (query.isBlank() && !promotedOnly) R.string.task_archive_empty else R.string.task_history_none))
                    }
                    fun dateAt(index: Int) = visibleRows.getOrNull(index)?.let {
                        Instant.ofEpochMilli(it.key.startedAt).atZone(zoneId).toLocalDate()
                    }
                    itemsIndexed(visibleRows, key = { _, entry -> entry.seq }) { index, item ->
                        val date = dateAt(index)
                        val first = dateAt(index - 1) != date
                        if (first) TimelineDayHeader(item.key.startedAt, zoneId)
                        TaskTimelineRow(
                            item = item,
                            first = first,
                            last = dateAt(index + 1) != date,
                            heading = heading,
                            zone = zoneId,
                            groupName = item.key.groupId?.let(groupNames::get),
                            onOpen = { dismiss(); open(item.sessionId) },
                            onFollowUp = onFollowUp?.let { follow -> { dismiss(); follow(item.sessionId) } },
                            onRequestDelete = onDeleteItem?.let { { deletingItem = item } },
                        )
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
private fun TaskTimelineRow(
    item: TaskArchiveItem,
    first: Boolean,
    last: Boolean,
    heading: String,
    zone: ZoneId,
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
    val marker = when {
        status?.needsReview == true -> colors.error
        item.changed == true || status == ScheduledStatus.RUNNING -> colors.primary
        else -> colors.onSurfaceVariant
    }
    val timestamp = dispatchTime(item.key.startedAt, zone.id)
    TaskTimelineEntry(first, last, marker, Modifier.clickable(onClick = onOpen)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            FlowRow(Modifier.weight(1f), horizontalArrangement = Arrangement.spacedBy(10.dp),
                itemVerticalAlignment = Alignment.CenterVertically) {
                Text(timelineClockLabel(item.key.startedAt, zone),
                    Modifier.semantics { contentDescription = timestamp },
                    style = MaterialTheme.typography.titleSmall.tabularNums(), color = colors.onSurface)
                if (status != null) Text(strings.get(status.runLabel()), style = MaterialTheme.typography.labelMedium, color = marker)
                if (item.changed == true) Text(strings.get(R.string.task_timeline_changed_badge),
                    style = MaterialTheme.typography.labelMedium, color = colors.primary)
                if (item.opened) Text(strings.get(R.string.task_timeline_promoted_badge),
                    style = MaterialTheme.typography.bodySmall, color = colors.onSurfaceVariant)
            }
            if (onRequestDelete == null) ThetaRowArrow() else Box {
                var menu by remember { mutableStateOf(false) }
                ThetaIconButton({ menu = true }, Modifier.width(40.dp).height(28.dp)) {
                    Icon(painterResource(R.drawable.ic_session_more), strings.get(R.string.item_actions, item.key.name),
                        Modifier.size(18.dp), tint = colors.onSurfaceVariant)
                }
                ThetaDropdownMenu(menu, { menu = false }) {
                    ThetaMenuItem(
                        text = { Text(strings.get(R.string.task_timeline_delete_item), color = colors.error) },
                        leadingIcon = { Icon(painterResource(R.drawable.ic_chat_delete), null, tint = colors.error) },
                        onClick = { menu = false; onRequestDelete() },
                    )
                }
            }
        }
        if (heading != item.key.name) {
            Text(item.key.name, Modifier.padding(top = 4.dp), style = MaterialTheme.typography.titleMedium,
                maxLines = 2, overflow = TextOverflow.Ellipsis)
            if (groupName != null) Text(groupName, style = MaterialTheme.typography.bodySmall, color = colors.onSurfaceVariant)
        }
        val preview = taskPreview(item.excerpt.ifBlank { strings.get(R.string.task_archive_placeholder) })
        Text(
            preview,
            Modifier.padding(top = 4.dp).keepChineseEnding(preview, MaterialTheme.typography.bodyMedium),
            style = MaterialTheme.typography.bodyMedium,
            color = colors.onSurface,
            maxLines = if (expanded) Int.MAX_VALUE else 4,
            overflow = TextOverflow.Ellipsis,
            onTextLayout = { if (!expanded) truncated = it.hasVisualOverflow },
        )
        if (truncated || expanded || (onFollowUp != null && !item.opened)) {
            FlowRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(16.dp),
                itemVerticalAlignment = Alignment.CenterVertically) {
                if (truncated || expanded) {
                    ThetaTextButton({ expanded = !expanded }, contentPadding = PaddingValues(0.dp)) {
                        Text(strings.get(if (expanded) R.string.chat_nav_collapse_message else R.string.chat_nav_expand_message))
                    }
                }
                if (onFollowUp != null && !item.opened) {
                    ThetaTextButton(onFollowUp, contentPadding = PaddingValues(0.dp)) {
                        Text(strings.get(R.string.task_timeline_follow_up))
                    }
                }
            }
        }
    }
}
