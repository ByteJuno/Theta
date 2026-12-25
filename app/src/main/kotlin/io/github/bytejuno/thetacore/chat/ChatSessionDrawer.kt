package io.github.bytejuno.thetacore.chat

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.draw.rotate
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.semantics.Role as SemanticsRole
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import io.github.bytejuno.thetacore.R
import io.github.bytejuno.thetacore.agent.ledger.SessionGroupFilter
import io.github.bytejuno.thetacore.agent.ledger.TaskChannelPreview
import io.github.bytejuno.thetacore.automation.formattedInstant
import io.github.bytejuno.thetacore.ui.theme.Corner
import io.github.bytejuno.thetacore.ui.theme.ThetaBrandMark
import io.github.bytejuno.thetacore.ui.theme.ThetaIconButton
import io.github.bytejuno.thetacore.ui.theme.ThetaRowArrow
import io.github.bytejuno.thetacore.ui.theme.ThetaSearchEntry
import io.github.bytejuno.thetacore.ui.theme.ThetaSearchField
import io.github.bytejuno.thetacore.ui.theme.ThetaTextButton
import io.github.bytejuno.thetacore.ui.theme.thetaCorner
import io.github.bytejuno.thetacore.ui.theme.thetaShape
import io.github.bytejuno.thetacore.uiStrings
import io.github.bytejuno.thetacore.sdk.ExternalSessionItem
import io.github.bytejuno.thetacore.ui.theme.LocalThetaThemeTokens
import io.github.bytejuno.thetacore.ui.theme.ThetaDialog
import io.github.bytejuno.thetacore.ui.theme.WithSafeSquircle
import io.github.bytejuno.thetacore.ui.theme.hyperPressScale
import top.yukonga.miuix.kmp.squircle.squircleSurface
import top.yukonga.miuix.kmp.utils.overScrollVertical
import top.yukonga.miuix.kmp.utils.scrollEndHaptic
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout

import java.time.ZoneId

private data class ExternalGroupKey(val identity: Int, val id: String)
private enum class ExternalRowKind { HEADER, LOADING, FAILED, EMPTY, DIVIDER }

private fun externalRowKey(groupKey: ExternalGroupKey, kind: ExternalRowKind): String = buildString {
    append('@')
    append(groupKey.identity)
    append(':')
    append(kind.ordinal)
    append(':')
    append(groupKey.id)
}

private fun externalItemKey(groupKey: ExternalGroupKey, itemId: String): String = buildString {
    append('#')
    append(groupKey.identity)
    append(':')
    append(groupKey.id)
    append(':')
    append(itemId)
}

private enum class ScheduledDrawerKey { FOLDER }

private fun taskChannelKey(id: String): String = buildString {
    append('%')
    append(':')
    append(id)
}

private fun channelFolderKey(id: String): String = buildString {
    append('&')
    append(':')
    append(id)
}

private data class ExternalGroupState(
    val loading: Boolean = false,
    val items: List<ExternalSessionItem> = emptyList(),
    val failed: Boolean = false,
)

@Composable
internal fun ColumnScope.ChatSessionDrawer(
    snapshot: ChatUiSnapshot, actions: ChatUiActions, open: Boolean,
    closeDrawer: (() -> Unit) -> Unit, delete: (String) -> Unit,
) {
    val state = snapshot.chat
    val strings = uiStrings()
    val tokens = LocalThetaThemeTokens.current
    val colors = MaterialTheme.colorScheme
    val isDark = colors.surface.luminance() < 0.5f
    val dividerAlpha = if (tokens.hyper) { if (isDark) 0.45f else 0.32f } else 0.5f
    val focus = LocalFocusManager.current
    var query by rememberSaveable { mutableStateOf(String()) }
    var searching by remember(open) { mutableStateOf(false) }
    val searchActive = searching || query.isNotEmpty()
    var messages by rememberSaveable { mutableStateOf(false) }
    val messageSearch = searchActive && messages && actions.searchConversations != null && actions.openConversationMatch != null
    var externalStates by remember { mutableStateOf<Map<ExternalGroupKey, ExternalGroupState>>(emptyMap()) }
    var externalRefreshSeq by remember { mutableIntStateOf(0) }
    val enabled = !state.loading && !snapshot.models.saving && !snapshot.persona.busy && !snapshot.draft.importing
    val app = LocalContext.current.applicationContext
    val drawerPrefs = remember(app) { DrawerGroupPreferences(app) }
    // Searching and multi-select temporarily reveal rows without changing folder preferences.
    var collapsedGroups by remember(drawerPrefs, open) {
        mutableStateOf(drawerPrefs.collapsed())
    }
    var tasksSectionCollapsed by rememberSaveable { mutableStateOf(true) }
    var openTimelineTaskId by rememberSaveable { mutableStateOf<String?>(null) }
    var openTimelineTitle by rememberSaveable { mutableStateOf<String?>(null) }
    val groupNames = remember(state.groups) { state.groups.associate { it.id to it.name } }
    if (open && openTimelineTaskId != null && actions.taskArchive != null) {
        val targetId = openTimelineTaskId.orEmpty()
        io.github.bytejuno.thetacore.automation.TaskArchiveSheet(
            read = actions.taskArchive,
            taskId = targetId.ifEmpty { null },
            title = openTimelineTitle.takeIf { targetId.isNotEmpty() },
            channelOnly = targetId.isEmpty(),
            open = { id -> closeDrawer { actions.selectSession(id) } },
            dismiss = { openTimelineTaskId = null; openTimelineTitle = null },
            refresh = state.activeSessionIds,
            channels = if (targetId.isEmpty()) state.taskChannels else emptyList(),
            groupNames = groupNames,
            onFollowUp = { id -> closeDrawer { actions.followUpArchivedSession(id) } },
            onDeleteItem = actions.deleteArchivedSession,
        )
    }
    var selectedIds by remember(open, state.selectedGroup, query) { mutableStateOf(emptySet<String>()) }
    var moving by remember(open, state.selectedGroup, query) { mutableStateOf(false) }
    var deleting by remember(open, state.selectedGroup, query, selectedIds) { mutableStateOf(false) }
    val selecting = selectedIds.isNotEmpty()
    val selectedRows = remember(state.sessions, selectedIds) {
        if (selectedIds.isEmpty()) emptyList() else state.sessions.filter { it.sessionId in selectedIds }
    }
    fun cancelSelection() {
        moving = false
        selectedIds = emptySet()
    }
    // A refresh can replace a page. Never silently act on part of a selection.
    LaunchedEffect(selectedRows.size, selectedIds.size) {
        if (selectedRows.size != selectedIds.size) cancelSelection()
    }
    BackHandler(open && selecting && !moving && !deleting) { cancelSelection() }
    val titleQuery = if (messageSearch) String() else query
    LaunchedEffect(open, titleQuery) { if (open) actions.searchSessions(titleQuery) }
    LaunchedEffect(open, snapshot.externalSessionGroups, externalRefreshSeq) {
        if (!open || snapshot.externalSessionGroups.isEmpty()) return@LaunchedEffect
        snapshot.externalSessionGroups.forEach { group ->
            val key = ExternalGroupKey(System.identityHashCode(group), group.id)
            launch {
                val previous = externalStates[key]
                externalStates = externalStates + (key to (previous?.copy(loading = true, failed = false) ?: ExternalGroupState(loading = true)))
                val loaded = runCatching {
                    withContext(Dispatchers.IO) { withTimeout(10_000L) { group.loadSessions() } }
                }
                externalStates = externalStates + (key to loaded.fold(
                    onSuccess = { ExternalGroupState(loading = false, items = it, failed = false) },
                    onFailure = { ExternalGroupState(loading = false, items = previous?.items.orEmpty(), failed = true) },
                ))
            }
        }
    }
    val drawerHeaderContent: @Composable () -> Unit = {
        if (selecting) {
            Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                Text(pluralStringResource(R.plurals.drawer_selection_count, selectedIds.size, selectedIds.size), Modifier.weight(1f),
                    style = MaterialTheme.typography.titleMedium, color = colors.primary)
                ThetaTextButton(onClick = ::cancelSelection) { Text(strings.get(R.string.cancel)) }
            }
        } else Column(Modifier.padding(horizontal = 16.dp, vertical = 8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                ThetaBrandMark(Modifier.size(28.dp))
                Text(strings.get(R.string.app_name), style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.SemiBold, modifier = Modifier.weight(1f))
                NewConversationButton(enabled, strings.get(R.string.chat_drawer_new_chat)) {
                    closeDrawer(actions.newSession)
                }
            }
            DrawerSearch(
                query = query,
                messages = messageSearch,
                open = open,
                editing = searching,
                onEditingChange = { searching = it },
                onChange = { if (it.length <= 512) query = it },
                onCancel = {
                    query = String()
                    searching = false
                    messages = false
                    focus.clearFocus()
                },
            )
            if (searchActive && actions.searchConversations != null && actions.openConversationMatch != null) {
                io.github.bytejuno.thetacore.ui.theme.ThetaSegmentedTabs(
                    listOf(strings.get(R.string.chat_drawer_match_sessions), strings.get(R.string.chat_drawer_match_messages)),
                    selectedIndex = if (messages) 1 else 0, onSelect = { messages = it == 1 },
                    compact = true, contentPadding = PaddingValues(0.dp))
            }
            // Searching keeps the group filter. Keep the scope and the way back to All visible.
            SessionGroupFilters(state, enabled, actions.selectGroup)
            if (!searchActive && !enabled) Text(
                strings.get(R.string.chat_new_wait_for_ready),
                style = MaterialTheme.typography.bodySmall, color = colors.onSurfaceVariant,
                modifier = Modifier.padding(horizontal = 4.dp),
            )
        }
    }
    drawerHeaderContent()
    if (messageSearch && !selecting) {
        val needle = query.trim()
        if (open) key(state.selectedGroup, needle) {
            DrawerMatches(state.selectedGroup, needle, enabled, requireNotNull(actions.searchConversations)) { hit ->
                focus.clearFocus()
                closeDrawer { actions.openConversationMatch.invoke(state.selectedGroup, needle, hit) }
            }
        }
        return
    }
    val runningIds = remember(state.activeSessionIds, state.sessionId, state.active) {
        val selected = state.sessionId
        if (state.active && selected != null) state.activeSessionIds + selected else state.activeSessionIds
    }
    val titleCounts = remember(state.sessions) {
        state.sessions.groupingBy { it.title.orEmpty() }.eachCount()
    }
    val listState = androidx.compose.foundation.lazy.rememberLazyListState()
    LaunchedEffect(state.selectedGroup, query) { listState.scrollToItem(0) }
    val drawerListContent: @Composable () -> Unit = {
    LazyColumn(
        Modifier.fillMaxSize().then(if (tokens.hyper) Modifier.scrollEndHaptic().overScrollVertical() else Modifier),
        state = listState,
        contentPadding = PaddingValues(start = 12.dp, end = 12.dp, top = 4.dp, bottom = 4.dp),
        verticalArrangement = Arrangement.spacedBy(2.dp),
    ) {
        if (!selecting && !searchActive && state.selectedGroup == SessionGroupFilter.All) item {
            val largeType = androidx.compose.ui.platform.LocalDensity.current.fontScale > 1.2f
            val shortcuts = Modifier.fillMaxWidth().padding(bottom = 6.dp)
            FlowRow(
                modifier = if (tokens.hyper) shortcuts.background(
                    color = colors.surfaceContainerLowest, shape = thetaShape(Corner.TILE),
                ).padding(vertical = 4.dp) else shortcuts,
                maxItemsInEachRow = if (largeType) 3 else 5,
                itemVerticalAlignment = Alignment.CenterVertically) {
                DrawerShortcut(R.drawable.ic_settings_models, strings.get(R.string.drawer_models), Modifier.weight(1f),
                    onClick = { closeDrawer(actions.providers) })
                DrawerShortcut(R.drawable.ic_settings_automation, strings.get(R.string.drawer_tasks), Modifier.weight(1f),
                    onClick = { closeDrawer(actions.automation) })
                DrawerShortcut(R.drawable.ic_settings_workspace,
                    strings.get(if (actions.characters == null) R.string.drawer_workspace else R.string.character_drawer_files), Modifier.weight(1f),
                    onClick = { closeDrawer(actions.workspace) })
                DrawerShortcut(R.drawable.ic_settings_memory, strings.get(R.string.drawer_memory), Modifier.weight(1f),
                    onClick = { closeDrawer(actions.memory) })
                actions.characters?.let { open ->
                    DrawerShortcut(R.drawable.ic_settings_identities, strings.get(R.string.character_shortcut), Modifier.weight(1f),
                        onClick = { closeDrawer(open) })
                }
            }
        }
        val filter = query.trim()
        val zoneIdStr = ZoneId.systemDefault().id
        val groupIds = state.groups.mapTo(mutableSetOf()) { it.id }
        val visibleChannels = if (!selecting && actions.taskArchive != null) {
            state.taskChannels.filter { ch ->
                filter.isEmpty() ||
                    ch.title.contains(filter, true) ||
                    ch.latestExcerpt.contains(filter, true) ||
                    ch.groupId?.let(groupNames::get)?.contains(filter, true) == true
            }
        } else emptyList()
        val boundChannelsByGroup = visibleChannels
            .filter { it.groupId != null && it.groupId in groupIds }
            .groupBy { requireNotNull(it.groupId) }
        val unboundChannels = visibleChannels.filter { it.groupId == null || it.groupId !in groupIds }
        val selectedGroupFilter = state.selectedGroup as? SessionGroupFilter.Group
        val selectedGroupChannels = selectedGroupFilter?.let { boundChannelsByGroup[it.groupId].orEmpty() }.orEmpty()
        val externalGroups = snapshot.externalSessionGroups.takeIf {
            !selecting && state.selectedGroup == SessionGroupFilter.All
        }.orEmpty()
        val sections = drawerSessionSections(state.sessions, state.groups, query,
            System.currentTimeMillis(), ZoneId.systemDefault(), runningIds)
        val sectionGroupIds = sections.mapNotNullTo(mutableSetOf()) { it.groupId }
        val channelOnlyGroups = if (state.selectedGroup == SessionGroupFilter.All) {
            state.groups.filter { it.id !in sectionGroupIds && boundChannelsByGroup[it.id].orEmpty().isNotEmpty() }
        } else emptyList()
        val externalMatch = externalGroups.any { group ->
            val status = externalStates[ExternalGroupKey(System.identityHashCode(group), group.id)]
            status == null || status.loading || status.failed || status.items.any {
                filter.isEmpty() || group.groupTitle.contains(filter, true) ||
                    it.title.contains(filter, true) || it.subtitle.contains(filter, true)
            }
        }
        val hasAnyChannelVisible = selectedGroupChannels.isNotEmpty() || channelOnlyGroups.isNotEmpty() ||
            (state.selectedGroup == SessionGroupFilter.All && unboundChannels.isNotEmpty())
        if (sections.isEmpty() && !externalMatch && !hasAnyChannelVisible) item {
            Text(strings.get(if (filter.isEmpty()) R.string.chat_no_sessions else R.string.chat_search_empty),
                Modifier.padding(horizontal = 12.dp, vertical = 20.dp),
                style = MaterialTheme.typography.bodyMedium, color = colors.onSurfaceVariant)
        }
        if (selectedGroupChannels.isNotEmpty()) {
            items(selectedGroupChannels, key = { taskChannelKey(it.id) }) { ch ->
                DrawerTaskChannelRow(ch, zoneIdStr, enabled) {
                    openTimelineTaskId = ch.id
                    openTimelineTitle = ch.title
                }
            }
        }
        sections.forEach { section ->
            val sessions = section.sessions
            val folder = section.groupId?.takeIf { state.selectedGroup == SessionGroupFilter.All && !searchActive && !selecting }
            val collapsed = folder != null && folder in collapsedGroups
            if (section.title == null || state.selectedGroup == SessionGroupFilter.All) item(key = section.key) {
                val label = if (section.active) strings.get(R.string.drawer_active_section, sessions.size)
                    else section.title ?: strings.get(when {
                    section.pinned -> R.string.session_pinned
                    section.bucket == DrawerTimeBucket.TODAY -> R.string.chat_today
                    section.bucket == DrawerTimeBucket.RECENT -> R.string.chat_recent_days
                    else -> R.string.chat_earlier
                })
                if (folder != null) DrawerGroupHeader(label, collapsed) {
                    collapsedGroups = drawerPrefs.toggle(folder)
                } else Text(label, Modifier.padding(start = 12.dp, end = 4.dp, top = 10.dp, bottom = 4.dp),
                    style = MaterialTheme.typography.labelMedium,
                    color = if (section.active) colors.primary else colors.onSurfaceVariant)
            }
            if (collapsed) return@forEach
            val folderChannels = section.groupId?.takeIf { state.selectedGroup == SessionGroupFilter.All }
                ?.let { boundChannelsByGroup[it].orEmpty() }.orEmpty()
            if (folderChannels.isNotEmpty()) {
                items(folderChannels, key = { taskChannelKey(it.id) }) { ch ->
                    DrawerTaskChannelRow(ch, zoneIdStr, enabled) {
                        openTimelineTaskId = ch.id
                        openTimelineTitle = ch.title
                    }
                }
            }
            items(sessions, key = { it.sessionId }) { entry ->
                val resolvedTitle = entry.title ?: strings.get(R.string.chat_session_number, state.sessions.indexOf(entry) + 1)
                val duplicateTitle = entry.title != null && (titleCounts[entry.title.orEmpty()] ?: 0) > 1
                val isSelected = entry.sessionId == state.sessionId
                val rowRunning = entry.sessionId in runningIds
                val rowNeedsInput = isSelected && (state.toolInputs.isNotEmpty() || state.recoveries.isNotEmpty() ||
                    state.records.values.any { it.pending != null })
                val rowWaiting = rowNeedsInput || (isSelected && state.pending && !rowRunning)
                ChatSessionRow(
                    entry = entry,
                    title = resolvedTitle,
                    selected = if (selecting) entry.sessionId in selectedIds else isSelected, enabled = enabled, actions = actions,
                    selecting = selecting, toggleSelection = {
                        focus.clearFocus()
                        selectedIds = if (entry.sessionId in selectedIds) selectedIds - entry.sessionId else selectedIds + entry.sessionId
                    },
                    select = { closeDrawer { actions.selectSession(entry.sessionId) } },
                    delete = { delete(entry.sessionId) },
                    groups = state.groups,
                    showGroupName = section.title == null && state.selectedGroup == SessionGroupFilter.All,
                    duplicateTitle = duplicateTitle,
                    status = when {
                        rowWaiting -> strings.get(R.string.drawer_waiting)
                        rowRunning -> strings.get(R.string.drawer_running)
                        else -> null
                    },
                    canExport = enabled && !rowRunning && !rowWaiting,
                    canDelete = enabled && !rowRunning && !rowWaiting,
                )
            }
        }
        channelOnlyGroups.forEach { group ->
            val groupChannels = boundChannelsByGroup[group.id].orEmpty()
            val collapsed = !searchActive && group.id in collapsedGroups
            item(key = channelFolderKey(group.id)) {
                DrawerGroupHeader(group.name, collapsed) {
                    collapsedGroups = drawerPrefs.toggle(group.id)
                }
            }
            if (!collapsed) {
                items(groupChannels, key = { taskChannelKey(it.id) }) { ch ->
                    DrawerTaskChannelRow(ch, zoneIdStr, enabled) {
                        openTimelineTaskId = ch.id
                        openTimelineTitle = ch.title
                    }
                }
            }
        }
        if (state.selectedGroup == SessionGroupFilter.All && unboundChannels.isNotEmpty()) {
            val tasksCollapsed = !searchActive && tasksSectionCollapsed
            item(key = ScheduledDrawerKey.FOLDER) {
                DrawerTaskFolderHeader(
                    label = strings.get(R.string.task_timeline_section_count, unboundChannels.size),
                    collapsed = tasksCollapsed,
                ) { tasksSectionCollapsed = !tasksSectionCollapsed }
            }
            if (!tasksCollapsed) {
                items(unboundChannels, key = { taskChannelKey(it.id) }) { ch ->
                    DrawerTaskChannelRow(ch, zoneIdStr, enabled) {
                        openTimelineTaskId = ch.id
                        openTimelineTitle = ch.title
                    }
                }
            }
        }
        if (state.moreSessionsAvailable) item {
            ThetaTextButton(enabled = enabled, onClick = actions.moreSessions, modifier = Modifier.padding(horizontal = 4.dp)) {
                Text(strings.get(R.string.chat_more_sessions))
            }
        }
        externalGroups.forEach { group ->
            val groupKey = ExternalGroupKey(System.identityHashCode(group), group.id)
            val groupState = externalStates[groupKey] ?: ExternalGroupState(loading = open)
            val visibleItems = groupState.items
                .distinctBy { it.id }
                .filter { item ->
                    filter.isEmpty() ||
                        item.title.contains(filter, ignoreCase = true) ||
                        item.subtitle.contains(filter, ignoreCase = true) ||
                        group.groupTitle.contains(filter, ignoreCase = true)
                }
            if (filter.isNotEmpty() && visibleItems.isEmpty() && !groupState.loading && !groupState.failed) return@forEach
            item(key = externalRowKey(groupKey, ExternalRowKind.HEADER)) {
                Row(
                    modifier = Modifier.fillMaxWidth().padding(start = 12.dp, end = 4.dp, top = 10.dp, bottom = 4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Text(
                        group.groupTitle,
                        modifier = Modifier.weight(1f),
                        style = MaterialTheme.typography.labelMedium,
                        color = colors.onSurfaceVariant,
                    )
                    ThetaTextButton(
                        onClick = { externalRefreshSeq++ },
                        contentPadding = PaddingValues(horizontal = 8.dp, vertical = 0.dp),
                        modifier = Modifier.heightIn(min = 44.dp),
                    ) {
                        Text(
                            strings.get(R.string.external_sessions_refresh),
                            style = MaterialTheme.typography.labelSmall,
                        )
                    }
                }
            }
            if (groupState.loading && visibleItems.isEmpty()) {
                item(key = externalRowKey(groupKey, ExternalRowKind.LOADING)) {
                    Text(
                        strings.get(R.string.external_sessions_loading),
                        Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
                        style = MaterialTheme.typography.bodySmall,
                        color = colors.onSurfaceVariant,
                    )
                }
            } else if (groupState.failed && visibleItems.isEmpty()) {
                item(key = externalRowKey(groupKey, ExternalRowKind.FAILED)) {
                    Text(
                        strings.get(R.string.external_sessions_failed),
                        Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
                        style = MaterialTheme.typography.bodySmall,
                        color = colors.error,
                    )
                }
            } else if (visibleItems.isEmpty()) {
                item(key = externalRowKey(groupKey, ExternalRowKind.EMPTY)) {
                    Text(
                        strings.get(R.string.external_sessions_empty),
                        Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
                        style = MaterialTheme.typography.bodySmall,
                        color = colors.onSurfaceVariant,
                    )
                }
            } else {
                items(visibleItems, key = { externalItemKey(groupKey, it.id) }) { entry ->
                    val badgeBg = when {
                        entry.attention -> colors.errorContainer
                        entry.active -> colors.primaryContainer
                        else -> colors.surfaceVariant
                    }
                    val badgeFg = when {
                        entry.attention -> colors.onErrorContainer
                        entry.active -> colors.onPrimaryContainer
                        else -> colors.onSurfaceVariant
                    }
                    if (tokens.hyper) {
                        val source = remember { MutableInteractionSource() }
                        WithSafeSquircle {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .hyperPressScale(true, source)
                                    .squircleSurface(
                                        color = Color.Transparent,
                                        cornerRadius = thetaCorner(Corner.TILE),
                                    )
                                    .clickable(
                                        role = SemanticsRole.Button,
                                        interactionSource = source,
                                        indication = null,
                                        onClick = { closeDrawer { actions.openExternalSession(group, entry.id) } },
                                    )
                                    .heightIn(min = 52.dp)
                                    .padding(horizontal = 14.dp, vertical = 10.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(10.dp),
                            ) {
                                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                                    Text(
                                        entry.title,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                        style = MaterialTheme.typography.bodyMedium,
                                        fontWeight = FontWeight.Medium,
                                        color = colors.onSurface,
                                    )
                                    if (entry.subtitle.isNotBlank()) {
                                        Text(
                                            entry.subtitle,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis,
                                            style = MaterialTheme.typography.labelSmall,
                                            color = colors.onSurfaceVariant,
                                        )
                                    }
                                }
                                if (entry.badge.isNotBlank()) {
                                    Box(Modifier.squircleSurface(color = badgeBg, cornerRadius = thetaCorner(Corner.TAG))) {
                                        Text(
                                            entry.badge,
                                            Modifier.padding(horizontal = 8.dp, vertical = 2.dp),
                                            style = MaterialTheme.typography.labelSmall,
                                            color = badgeFg,
                                        )
                                    }
                                }
                            }
                        }
                    } else {
                        NavigationDrawerItem(
                            selected = false,
                            onClick = { closeDrawer { actions.openExternalSession(group, entry.id) } },
                            shape = thetaShape(Corner.TILE),
                            colors = NavigationDrawerItemDefaults.colors(
                                unselectedContainerColor = Color.Transparent,
                            ),
                            label = {
                                Column {
                                    Text(
                                        entry.title,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                        style = MaterialTheme.typography.bodyMedium,
                                    )
                                    if (entry.subtitle.isNotBlank()) {
                                        Text(
                                            entry.subtitle,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis,
                                            style = MaterialTheme.typography.labelSmall,
                                            color = colors.onSurfaceVariant,
                                        )
                                    }
                                }
                            },
                            badge = {
                                if (entry.badge.isNotBlank()) {
                                    Surface(shape = CircleShape, color = badgeBg) {
                                        Text(
                                            entry.badge,
                                            Modifier.padding(horizontal = 8.dp, vertical = 2.dp),
                                            style = MaterialTheme.typography.labelSmall,
                                            color = badgeFg,
                                        )
                                    }
                                }
                            },
                        )
                    }
                }
            }
            item(key = externalRowKey(groupKey, ExternalRowKind.DIVIDER)) {
                io.github.bytejuno.thetacore.ui.theme.ThetaDivider(
                    Modifier.padding(horizontal = 8.dp, vertical = 6.dp),
                    color = colors.outlineVariant.copy(alpha = dividerAlpha),
                )
            }
        }
    }
    }
    val drawerFooterContent: @Composable () -> Unit = {
        Row(
            Modifier.fillMaxWidth().navigationBarsPadding().padding(horizontal = 12.dp, vertical = 8.dp),
            horizontalArrangement = Arrangement.SpaceEvenly,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            DrawerShortcut(R.drawable.ic_drawer_settings, strings.get(R.string.chat_settings),
                Modifier.weight(1f), onClick = { closeDrawer(actions.settings) })
            DrawerShortcut(R.drawable.ic_drawer_plugins, strings.get(R.string.chat_plugins),
                Modifier.weight(1f), badge = snapshot.enabledPlugins.takeIf { it > 0 },
                onClick = { closeDrawer(actions.plugins) })
            SessionGroupManager(state.groups, enabled, actions) { manage ->
                DrawerShortcut(R.drawable.ic_project_closed, strings.get(R.string.chat_drawer_groups),
                    Modifier.weight(1f).semantics { contentDescription = strings.get(R.string.session_group_manage) },
                    enabled = enabled, onClick = manage)
            }
        }
    }
    // Keep scrolling and overscroll inside the viewport, never behind the fixed controls.
    Box(Modifier.weight(1f).fillMaxWidth().clipToBounds()) { drawerListContent() }
    io.github.bytejuno.thetacore.ui.theme.ThetaDivider(thickness = 0.5.dp, color = colors.outlineVariant.copy(alpha = if (tokens.hyper) dividerAlpha else 0.4f))
    if (selecting) {
        val ready = enabled && selectedRows.size == selectedIds.size
        val allPinned = selectedRows.all { it.pinned }
        val busy = selectedIds.any { it in runningIds } || (state.sessionId in selectedIds &&
            (state.pending || state.toolInputs.isNotEmpty() || state.recoveries.isNotEmpty() || state.records.values.any { it.pending != null }))
        if (busy) Text(strings.get(R.string.drawer_delete_busy), Modifier.padding(horizontal = 16.dp, vertical = 4.dp),
            style = MaterialTheme.typography.bodySmall, color = colors.onSurfaceVariant)
        Row(Modifier.fillMaxWidth().navigationBarsPadding().padding(horizontal = 8.dp, vertical = 8.dp)) {
            DrawerShortcut(R.drawable.ic_session_pin, strings.get(if (allPinned) R.string.session_unpin else R.string.session_pin),
                Modifier.weight(1f), enabled = ready, selectionAction = true) {
                actions.pinSessions(selectedIds, !allPinned)
                cancelSelection()
            }
            DrawerShortcut(R.drawable.ic_project_closed, strings.get(R.string.session_group_move), Modifier.weight(1.4f),
                enabled = ready, selectionAction = true) { moving = true }
            DrawerShortcut(R.drawable.ic_chat_delete, strings.get(R.string.drawer_batch_delete), Modifier.weight(1f),
                enabled = ready && !busy, selectionAction = true, destructive = true) { deleting = true }
        }
        if (deleting && selectedRows.size == selectedIds.size) {
            ThetaDialog(title = pluralStringResource(R.plurals.drawer_delete_count, selectedRows.size, selectedRows.size),
                onDismissRequest = { deleting = false }, dismissLabel = strings.get(R.string.cancel),
                destructive = true, confirmEnabled = ready && !busy,
                confirmLabel = strings.get(R.string.drawer_batch_delete), onConfirm = {
                    deleting = false
                    actions.deleteSessions(selectedIds)
                    cancelSelection()
                }) {
                Text(strings.get(if (busy) R.string.drawer_delete_busy else R.string.drawer_delete_detail),
                    style = MaterialTheme.typography.bodyMedium)
                LazyColumn(Modifier.fillMaxWidth().padding(top = 8.dp).heightIn(max = 192.dp)) {
                    items(selectedRows, key = { it.sessionId }) { row ->
                        Text(row.title ?: strings.get(R.string.chat_session_number, state.sessions.indexOf(row) + 1),
                            Modifier.fillMaxWidth().padding(vertical = 5.dp), style = MaterialTheme.typography.bodyMedium,
                            maxLines = 2, overflow = TextOverflow.Ellipsis)
                    }
                }
            }
        }
        if (moving && selectedRows.size == selectedIds.size) {
            SessionGroupMove(selectedRows, state.groups, enabled, actions, onMoved = ::cancelSelection) { moving = false }
        }
        return
    }
    drawerFooterContent()

}

@Composable
private fun DrawerTaskFolderHeader(label: String, collapsed: Boolean, toggle: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    val source = remember { MutableInteractionSource() }
    val action = uiStrings().get(if (collapsed) R.string.drawer_expand_group else R.string.drawer_collapse_group, label)
    Row(Modifier.fillMaxWidth().hyperPressScale(true, source).clip(thetaShape(Corner.CONTROL))
        .clickable(interactionSource = source, indication = if (LocalThetaThemeTokens.current.hyper) null else ripple(),
            role = SemanticsRole.Button, onClickLabel = action, onClick = toggle)
        .heightIn(min = 48.dp).padding(horizontal = 12.dp), verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Icon(painterResource(R.drawable.ic_task_archive), null, Modifier.size(17.dp), tint = colors.primary)
        Text(label, Modifier.weight(1f), style = MaterialTheme.typography.labelLarge, color = colors.onSurface,
            maxLines = 1, overflow = TextOverflow.Ellipsis)
        Icon(painterResource(R.drawable.ic_chat_chevron_down), null,
            Modifier.size(16.dp).rotate(if (collapsed) -90f else 0f), tint = colors.onSurfaceVariant)
    }
}

@Composable
private fun DrawerTaskChannelRow(
    channel: TaskChannelPreview,
    zone: String,
    enabled: Boolean,
    onClick: () -> Unit,
) {
    val strings = uiStrings()
    val colors = MaterialTheme.colorScheme
    val tokens = LocalThetaThemeTokens.current
    val countLabel = strings.get(R.string.task_archive_count, channel.count)
    val subtitle = channel.latestExcerpt.takeIf { it.isNotBlank() }
        ?: strings.get(R.string.task_archive_newest, countLabel, formattedInstant(channel.lastAt, zone))
    val source = remember { MutableInteractionSource() }
    val rowContent: @Composable () -> Unit = {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = 50.dp)
                .padding(horizontal = 12.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Icon(painterResource(R.drawable.ic_settings_automation), null, Modifier.size(18.dp), tint = colors.primary)
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(
                    channel.title,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    style = MaterialTheme.typography.bodyMedium,
                    fontWeight = FontWeight.Medium,
                    color = colors.onSurface,
                )
                Text(
                    subtitle,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    style = MaterialTheme.typography.labelSmall,
                    color = colors.onSurfaceVariant,
                )
            }
            Surface(shape = thetaShape(Corner.TAG), color = colors.surfaceContainerHigh) {
                Text(
                    channel.count.toString(),
                    Modifier.padding(horizontal = 7.dp, vertical = 2.dp),
                    style = MaterialTheme.typography.labelSmall,
                    color = colors.onSurfaceVariant,
                )
            }
        }
    }
    if (tokens.hyper) {
        WithSafeSquircle {
            Box(
                Modifier
                    .fillMaxWidth()
                    .hyperPressScale(enabled, source)
                    .squircleSurface(color = Color.Transparent, cornerRadius = thetaCorner(Corner.TILE))
                    .clickable(enabled = enabled, role = SemanticsRole.Button, interactionSource = source, indication = null, onClick = onClick),
            ) { rowContent() }
        }
    } else {
        Surface(
            modifier = Modifier.fillMaxWidth(),
            enabled = enabled,
            onClick = onClick,
            shape = thetaShape(Corner.TILE),
            color = Color.Transparent,
        ) { rowContent() }
    }
}

@Composable
private fun DrawerGroupHeader(label: String, collapsed: Boolean, toggle: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    val source = remember { MutableInteractionSource() }
    val action = uiStrings().get(if (collapsed) R.string.drawer_expand_group else R.string.drawer_collapse_group, label)
    Row(Modifier.fillMaxWidth().hyperPressScale(true, source).clip(thetaShape(Corner.CONTROL))
        .clickable(interactionSource = source, indication = if (LocalThetaThemeTokens.current.hyper) null else ripple(),
            role = SemanticsRole.Button, onClickLabel = action, onClick = toggle)
        .heightIn(min = 48.dp).padding(horizontal = 12.dp), verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        val folderIcon = if (collapsed) R.drawable.ic_project_closed else R.drawable.ic_project_open
        Icon(painterResource(folderIcon), null, Modifier.size(19.dp), tint = colors.onSurfaceVariant)
        Text(label, Modifier.weight(1f), style = MaterialTheme.typography.labelLarge, color = colors.onSurface,
            maxLines = 1, overflow = TextOverflow.Ellipsis)
        Icon(painterResource(R.drawable.ic_chat_chevron_down), null,
            Modifier.size(16.dp).rotate(if (collapsed) -90f else 0f), tint = colors.onSurfaceVariant)
    }
}

@Composable
private fun DrawerSearch(
    query: String,
    messages: Boolean,
    open: Boolean,
    editing: Boolean,
    onEditingChange: (Boolean) -> Unit,
    onChange: (String) -> Unit,
    onCancel: () -> Unit,
) {
    val strings = uiStrings()
    val label = strings.get(if (messages) R.string.chat_drawer_match_hint else R.string.chat_search_sessions)
    if (!editing && query.isEmpty()) {
        ThetaSearchEntry(label, onClick = { onEditingChange(true) }, enabled = open, elevatedOnSurface = true)
        return
    }
    val requester = remember { FocusRequester() }
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
        ThetaSearchField(query, onChange, label, Modifier.weight(1f).focusRequester(requester), elevatedOnSurface = true)
        ThetaTextButton(onClick = onCancel) { Text(strings.get(R.string.cancel)) }
    }
    LaunchedEffect(requester, editing) { if (editing) requester.requestFocus() }
}

@Composable
private fun DrawerShortcut(icon: Int, label: String, modifier: Modifier, badge: Int? = null, enabled: Boolean = true,
    selectionAction: Boolean = false, destructive: Boolean = false, onClick: () -> Unit) {
    val source = remember { MutableInteractionSource() }
    val tokens = LocalThetaThemeTokens.current
    val colors = MaterialTheme.colorScheme
    val tint = (if (destructive) colors.error else colors.onSurfaceVariant).copy(alpha = if (enabled) 1f else 0.38f)
    Column(modifier.hyperPressScale(enabled, source).clip(thetaShape(Corner.CONTROL)).clickable(
        enabled = enabled, role = SemanticsRole.Button, interactionSource = source,
        indication = if (tokens.hyper) null else ripple(), onClick = onClick,
    ).heightIn(min = 48.dp).padding(horizontal = 2.dp, vertical = 4.dp),
        horizontalAlignment = Alignment.CenterHorizontally) {
        Box(Modifier.fillMaxWidth().height(24.dp), contentAlignment = Alignment.Center) {
            Icon(painterResource(icon), null, Modifier.size(20.dp), tint = tint)
            if (badge != null) Surface(Modifier.align(Alignment.TopEnd).padding(end = 6.dp),
                shape = CircleShape, color = colors.surfaceContainerHigh) {
                Text(badge.toString(), Modifier.padding(horizontal = 5.dp, vertical = 1.dp),
                    style = MaterialTheme.typography.labelSmall, color = tint)
            }
        }
        Text(label, style = if (selectionAction) MaterialTheme.typography.labelMedium else MaterialTheme.typography.labelSmall,
            maxLines = if (selectionAction) 2 else 1, textAlign = androidx.compose.ui.text.style.TextAlign.Center,
            overflow = TextOverflow.Ellipsis, color = tint)
    }
}
