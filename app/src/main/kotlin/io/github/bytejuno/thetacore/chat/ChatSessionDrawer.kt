package io.github.bytejuno.thetacore.chat

import io.github.bytejuno.thetacore.ui.theme.ThetaSelectionFade
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.semantics.Role as SemanticsRole
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.github.bytejuno.thetacore.R
import io.github.bytejuno.thetacore.agent.ledger.SessionGroupFilter
import io.github.bytejuno.thetacore.agent.ledger.TaskChannelPreview
import io.github.bytejuno.thetacore.automation.archiveDateLabel
import io.github.bytejuno.thetacore.automation.taskPreview
import io.github.bytejuno.thetacore.sdk.ExternalSessionItem
import io.github.bytejuno.thetacore.ui.theme.Corner
import io.github.bytejuno.thetacore.ui.theme.LocalThetaThemeTokens
import io.github.bytejuno.thetacore.ui.theme.MascotSpot
import io.github.bytejuno.thetacore.ui.theme.PlayfulThetaMascot
import io.github.bytejuno.thetacore.ui.theme.ThetaDialog
import io.github.bytejuno.thetacore.ui.theme.ThetaMascot
import io.github.bytejuno.thetacore.ui.theme.ThetaSearchEntry
import io.github.bytejuno.thetacore.ui.theme.ThetaSearchField
import io.github.bytejuno.thetacore.ui.theme.ThetaTextButton
import io.github.bytejuno.thetacore.ui.theme.WithSafeSquircle
import io.github.bytejuno.thetacore.ui.theme.tabularNums
import io.github.bytejuno.thetacore.ui.theme.thetaCorner
import io.github.bytejuno.thetacore.ui.theme.thetaDisclosureAngle
import io.github.bytejuno.thetacore.ui.theme.thetaPanelColor
import io.github.bytejuno.thetacore.ui.theme.thetaPress
import io.github.bytejuno.thetacore.ui.theme.thetaSelectionMotion
import io.github.bytejuno.thetacore.ui.theme.thetaShape
import io.github.bytejuno.thetacore.ui.theme.thetaStateColor
import io.github.bytejuno.thetacore.ui.theme.thetaIconPainter
import io.github.bytejuno.thetacore.uiStrings
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import top.yukonga.miuix.kmp.icon.MiuixIcons
import top.yukonga.miuix.kmp.icon.symbol.NewMessage
import top.yukonga.miuix.kmp.icon.symbol.Settings
import top.yukonga.miuix.kmp.squircle.squircleSurface
import top.yukonga.miuix.kmp.symbol.rememberSymbolPainter
import top.yukonga.miuix.kmp.utils.overScrollVertical
import top.yukonga.miuix.kmp.utils.scrollEndHaptic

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
    navigateFromDrawer: (() -> Unit) -> Unit = closeDrawer,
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
    val selectedGroup = LocalRemoteRoute.current?.provider
    var expandedExternalGroups by remember(drawerPrefs, open, selectedGroup) {
        mutableStateOf(drawerPrefs.expandedExternalGroups() + listOfNotNull(selectedGroup?.id))
    }
    var enabledShortcuts by remember(drawerPrefs, open) {
        mutableStateOf(drawerPrefs.enabledShortcuts())
    }
    var customizingShortcuts by remember(open) { mutableStateOf(false) }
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
    val runningIds = remember(state.activeSessionIds, state.sessionId, state.active,
        state.monitoringSessionIds, state.pendingWakeups) { state.runningSessionIds }
    val runningRows = remember(state.sessions, runningIds) { state.sessions.filter { it.sessionId in runningIds } }
    val delegating = remember(state.monitorSessions) {
        state.monitorSessions.filterKeys(::isDelegationPresence).values.toSet()
    }
    // Keep the filter local to this drawer and group. Never persist forced-open folders.
    var filterRunning by remember(open, state.selectedGroup, searchActive) { mutableStateOf(false) }
    val runningOnly = filterRunning && !searchActive && !selecting && runningRows.isNotEmpty()
    LaunchedEffect(runningRows.isEmpty(), selecting) {
        if (runningRows.isEmpty() || selecting) filterRunning = false
    }
    BackHandler(open && runningOnly) { filterRunning = false }
    val drawerHeaderContent: @Composable () -> Unit = {
        if (selecting) {
            Row(Modifier.chatHeaderRow().padding(horizontal = ChatReadingInset), verticalAlignment = Alignment.CenterVertically) {
                Text(pluralStringResource(R.plurals.drawer_selection_count, selectedIds.size, selectedIds.size), Modifier.weight(1f),
                    style = MaterialTheme.typography.titleMedium, color = colors.primary)
                ThetaTextButton(onClick = ::cancelSelection) { Text(strings.get(R.string.cancel)) }
            }
        } else Column(Modifier.padding(horizontal = ChatReadingInset).padding(bottom = 8.dp)) {
            Row(
                Modifier.chatHeaderRow(),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                if (open) PlayfulThetaMascot(MascotSpot.DRAWER, Modifier.size(38.dp), active = runningIds.isNotEmpty())
                else ThetaMascot(Modifier.size(38.dp))
                val brand = strings.get(R.string.app_name)
                val brandStyle = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold)
                val brandWidth = rememberTextMeasurer().measure(brand, brandStyle, softWrap = false).size.width
                BoxWithConstraints(Modifier.weight(1f).padding(start = 10.dp, end = 8.dp)) {
                    // On compact screens the mascot can stand alone without a truncated wordmark.
                    if (brandWidth <= constraints.maxWidth) Text(brand, style = brandStyle, maxLines = 1)
                }
                // Keep the input wide enough for a query, the clear action and large type.
                ThetaSelectionFade(searchActive) {
                    if (searchActive) {
                        ThetaTextButton(onClick = {
                            query = String()
                            searching = false
                            messages = false
                            focus.clearFocus()
                        }) { Text(strings.get(R.string.cancel)) }
                    } else {
                        DrawerCircleIconButton(strings.get(R.string.drawer_shortcuts_dialog_title), enabled = true,
                            size = 44.dp, onClick = { customizingShortcuts = true }) {
                            Icon(thetaIconPainter(R.drawable.ic_chat_edit), null, Modifier.size(19.dp), tint = colors.onSurfaceVariant)
                        }
                    }
                }
                Spacer(Modifier.width(4.dp))
                DrawerCircleIconButton(
                    description = strings.get(R.string.chat_drawer_new_chat),
                    accent = true,
                    enabled = enabled,
                    size = 44.dp,
                    onClick = { closeDrawer(actions.newSession) },
                ) {
                    if (tokens.hyper) {
                        Icon(
                            rememberSymbolPainter(MiuixIcons.Symbol.NewMessage),
                            null,
                            Modifier.size(22.dp),
                            tint = if (enabled) colors.onPrimary else colors.onSurfaceVariant,
                        )
                    } else {
                        Icon(
                            thetaIconPainter(R.drawable.ic_chat_new),
                            null,
                            Modifier.size(22.dp),
                            tint = if (enabled) colors.onPrimary else colors.onSurfaceVariant,
                        )
                    }
                }
            }
        }
    }
    val drawerFooterContent: @Composable () -> Unit = {
        Column(
            Modifier.fillMaxWidth().navigationBarsPadding().imePadding().padding(horizontal = 16.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            if (searchActive && actions.searchConversations != null && actions.openConversationMatch != null) {
                io.github.bytejuno.thetacore.ui.theme.ThetaSegmentedTabs(
                    listOf(strings.get(R.string.chat_drawer_match_sessions), strings.get(R.string.chat_drawer_match_messages)),
                    selectedIndex = if (messages) 1 else 0, onSelect = { messages = it == 1 },
                    compact = true, contentPadding = PaddingValues(0.dp))
            }
            Row(
                Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Box(Modifier.weight(1f)) {
                    DrawerSearch(
                        query = query,
                        messages = messageSearch,
                        open = open,
                        editing = searching,
                        onEditingChange = { searching = it },
                        onChange = { if (it.length <= 512) query = it },
                    )
                }
                DrawerCircleIconButton(
                    description = strings.get(R.string.chat_settings),
                    enabled = true,
                    size = 48.dp,
                    onClick = { navigateFromDrawer(actions.settings) },
                ) {
                    if (tokens.hyper) {
                        Icon(rememberSymbolPainter(MiuixIcons.Symbol.Settings), null, Modifier.size(22.dp), tint = colors.onSurface)
                    } else {
                        Icon(thetaIconPainter(R.drawable.ic_drawer_settings), null, Modifier.size(22.dp), tint = colors.onSurface)
                    }
                }
            }
        }
    }
    drawerHeaderContent()
    if (messageSearch && !selecting) {
        val needle = query.trim()
        Column(Modifier.weight(1f).fillMaxWidth().clipToBounds()) {
            // Searching keeps the group filter. Keep the scope and the way back to All visible.
            if (state.groups.isNotEmpty()) {
                Box(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp)) {
                    SessionGroupFilters(state, enabled, actions, runningIds)
                }
            }
            if (open) key(state.selectedGroup, needle) {
                DrawerMatches(state.selectedGroup, needle, enabled, requireNotNull(actions.searchConversations)) { hit ->
                    focus.clearFocus()
                    closeDrawer { actions.openConversationMatch.invoke(state.selectedGroup, needle, hit) }
                }
            }
        }
        drawerFooterContent()
        return
    }
    val listState = androidx.compose.foundation.lazy.rememberLazyListState()
    LaunchedEffect(state.selectedGroup, query, runningOnly) { listState.scrollToItem(0) }
    val drawerListContent: @Composable () -> Unit = {
    LazyColumn(
        Modifier.fillMaxSize().then(if (tokens.hyper) Modifier.scrollEndHaptic().overScrollVertical() else Modifier),
        state = listState,
        contentPadding = PaddingValues(horizontal = 16.dp, vertical = 2.dp),
        verticalArrangement = Arrangement.spacedBy(1.dp),
    ) {
        if (!runningOnly && !selecting && !searchActive && state.selectedGroup == SessionGroupFilter.All) {
            val activeShortcuts = drawerShortcutActions(actions).filter { it.shortcut.id in enabledShortcuts }
            if (activeShortcuts.isNotEmpty()) item(key = DrawerNavKey.SHORTCUTS) {
                BoxWithConstraints(Modifier.fillMaxWidth().padding(bottom = 8.dp)) {
                    val density = LocalDensity.current
                    val measurer = rememberTextMeasurer()
                    val labelStyle = MaterialTheme.typography.titleSmall
                    val badgeStyle = MaterialTheme.typography.labelSmall.tabularNums()
                    val labelRoom = (maxWidth - DrawerShortcutColumnGap) / 2 -
                        DrawerShortcutPadding * 2 - DrawerShortcutIconSize - DrawerShortcutContentGap
                    val fits = density.fontScale <= 1.3f && labelRoom >= 56.dp && activeShortcuts.all { entry ->
                        val count = snapshot.enabledPlugins.takeIf { entry.shortcut == DrawerShortcutItem.PLUGINS && it > 0 }
                        val badgeWidth = if (count == null) 0 else with(density) {
                            measurer.measure(count.coerceAtMost(99).toString(), badgeStyle).size.width +
                                DrawerShortcutContentGap.roundToPx()
                        }
                        val width = (with(density) { labelRoom.roundToPx() } - badgeWidth).coerceAtLeast(1)
                        !measurer.measure(strings.get(entry.shortcut.labelRes), labelStyle,
                            maxLines = 2, constraints = Constraints(maxWidth = width)).hasVisualOverflow
                    }
                    val columns = if (fits) 2 else 1
                    Column {
                        activeShortcuts.chunked(columns).forEach { entries ->
                            Row(
                                Modifier.fillMaxWidth().height(IntrinsicSize.Min),
                                horizontalArrangement = Arrangement.spacedBy(DrawerShortcutColumnGap),
                            ) {
                                entries.forEach { entry ->
                                    key(entry.shortcut) {
                                        DrawerShortcutRow(
                                            icon = entry.shortcut.iconRes,
                                            label = strings.get(entry.shortcut.labelRes),
                                            modifier = Modifier.weight(1f).fillMaxHeight(),
                                            badge = if (entry.shortcut == DrawerShortcutItem.PLUGINS) snapshot.enabledPlugins.takeIf { it > 0 } else null,
                                            onClick = { navigateFromDrawer(entry.action) },
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
        val filter = query.trim()
        val zoneIdStr = ZoneId.systemDefault().id
        val groupIds = state.groups.mapTo(mutableSetOf()) { it.id }
        val visibleChannels = if (!runningOnly && !selecting && actions.taskArchive != null) {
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
            !runningOnly && !selecting && state.selectedGroup == SessionGroupFilter.All
        }.orEmpty()
        val sections = drawerSessionSections(if (runningOnly) runningRows else state.sessions, state.groups, query,
            System.currentTimeMillis(), ZoneId.systemDefault(), runningIds)
        val showRunningFilter = !searchActive && runningRows.isNotEmpty()
        val showWaitHint = !searchActive && !enabled
        if (!selecting) item(key = DrawerNavKey.HISTORY_HEADING) {
            Column(Modifier.fillMaxWidth()) {
                SessionGroupFilters(state, enabled, actions, runningIds, runningOnly, clearRunning = { filterRunning = false },
                    runningFilter = if (!showRunningFilter) null else ({
                        RunningChatsFilter(runningRows.size, runningOnly) { filterRunning = it }
                    }))
                if (showWaitHint) {
                    Text(
                        strings.get(R.string.chat_new_wait_for_ready),
                        style = MaterialTheme.typography.bodySmall,
                        color = colors.onSurfaceVariant,
                        modifier = Modifier.padding(start = 12.dp, end = 4.dp, bottom = 4.dp),
                    )
                }
            }
        }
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
            if (filter.isEmpty() && selectedGroupFilter != null) {
                Column(
                    Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 20.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    Text(
                        strings.get(R.string.session_group_empty),
                        style = MaterialTheme.typography.bodyMedium,
                        fontWeight = FontWeight.Medium,
                        color = colors.onSurfaceVariant,
                    )
                    ThetaTextButton(
                        enabled = enabled,
                        onClick = { closeDrawer(actions.newSession) },
                        contentPadding = PaddingValues(horizontal = 4.dp, vertical = 0.dp),
                    ) {
                        Text(strings.get(R.string.session_group_empty_new_chat))
                    }
                }
            } else {
                Text(strings.get(if (filter.isEmpty()) R.string.chat_no_sessions else R.string.chat_search_empty),
                    Modifier.padding(horizontal = 12.dp, vertical = 24.dp),
                    style = MaterialTheme.typography.bodyMedium,
                    fontWeight = FontWeight.Medium,
                    color = colors.onSurfaceVariant)
            }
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
            val folder = section.groupId?.takeIf { state.selectedGroup == SessionGroupFilter.All && !searchActive && !selecting && !runningOnly }
            val collapsed = folder != null && folder in collapsedGroups
            val folderChannels = section.groupId?.takeIf { state.selectedGroup == SessionGroupFilter.All }
                ?.let { boundChannelsByGroup[it].orEmpty() }.orEmpty()
            if (section.title == null || state.selectedGroup == SessionGroupFilter.All) item(key = section.key) {
                val label = section.title ?: strings.get(when {
                    section.pinned -> R.string.session_pinned
                    section.bucket == DrawerTimeBucket.TODAY -> R.string.chat_today
                    section.bucket == DrawerTimeBucket.RECENT -> R.string.chat_recent_days
                    else -> R.string.chat_earlier
                })
                if (folder != null) DrawerGroupHeader(
                    label = label,
                    collapsed = collapsed,
                    itemCount = sessions.size + folderChannels.size,
                    runningCount = section.runningCount,
                ) {
                    collapsedGroups = drawerPrefs.toggle(folder)
                } else Text(
                    label,
                    Modifier.padding(start = 12.dp, end = 4.dp, top = 10.dp, bottom = 4.dp),
                    style = MaterialTheme.typography.labelMedium,
                    color = colors.onSurfaceVariant,
                )
            }
            if (collapsed) return@forEach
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
                val isSelected = LocalRemoteRoute.current == null && entry.sessionId == state.sessionId
                val rowRunning = entry.sessionId in runningIds
                val rowNeedsInput = isSelected && (state.toolInputs.isNotEmpty() || state.recoveries.isNotEmpty() ||
                    state.records.values.any { it.pending != null })
                val executing = state.isExecuting(entry.sessionId)
                val rowWaiting = rowNeedsInput || (isSelected && state.pending && !executing)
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
                    status = when {
                        rowWaiting -> SessionActivity.WAITING
                        executing -> SessionActivity.RUNNING
                        entry.sessionId in delegating -> SessionActivity.DELEGATING
                        rowRunning -> SessionActivity.MONITORING
                        else -> null
                    },
                    canExport = enabled && !executing && !rowWaiting,
                    canDelete = enabled && !executing && !rowWaiting,
                )
            }
        }
        channelOnlyGroups.forEach { group ->
            val groupChannels = boundChannelsByGroup[group.id].orEmpty()
            val collapsed = !searchActive && group.id in collapsedGroups
            item(key = channelFolderKey(group.id)) {
                DrawerGroupHeader(
                    label = group.name,
                    collapsed = collapsed,
                    itemCount = groupChannels.size,
                ) {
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
        if (!runningOnly && state.moreSessionsAvailable) item {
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
            val collapsed = !searchActive && group.id !in expandedExternalGroups
            val activeCount = visibleItems.count { it.active || it.attention }
            val hasAttention = visibleItems.any { it.attention }
            item(key = externalRowKey(groupKey, ExternalRowKind.HEADER)) {
                DrawerExternalGroupHeader(
                    label = group.groupTitle,
                    collapsed = collapsed,
                    itemCount = visibleItems.size,
                    activeCount = activeCount,
                    hasAttention = hasAttention,
                    onRefresh = { externalRefreshSeq++ },
                    toggle = { expandedExternalGroups = drawerPrefs.toggleExternalGroup(group.id) },
                )
            }
            if (collapsed) return@forEach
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
                    val selectedRemote = LocalRemoteRoute.current?.let { it.provider === group && it.id == entry.id } == true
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
                                    .thetaPress(true, source)
                                    .squircleSurface(
                                        color = if (selectedRemote) colors.secondaryContainer else Color.Transparent,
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
                        val source = remember { MutableInteractionSource() }
                        NavigationDrawerItem(
                            interactionSource = source,
                            modifier = Modifier.thetaPress(true, source),
                            selected = selectedRemote,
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
    // Keep scrolling and overscroll inside the viewport, never behind the fixed controls.
    Box(Modifier.weight(1f).fillMaxWidth().clipToBounds().thetaSelectionMotion(messages)) { drawerListContent() }
    if (selecting) {
        val ready = enabled && selectedRows.size == selectedIds.size
        val allPinned = selectedRows.all { it.pinned }
        val busy = selectedIds.any(state::isExecuting) || (state.sessionId in selectedIds &&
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
    if (open && customizingShortcuts) {
        val available = drawerShortcutActions(actions)
        ThetaDialog(
            title = strings.get(R.string.drawer_shortcuts_dialog_title),
            onDismissRequest = { customizingShortcuts = false },
            confirmLabel = strings.get(R.string.chat_close),
            onConfirm = { customizingShortcuts = false },
            dismissLabel = strings.get(R.string.drawer_shortcuts_reset),
            onDismiss = { enabledShortcuts = drawerPrefs.resetShortcuts() },
        ) {
            Text(
                strings.get(R.string.drawer_shortcuts_dialog_hint),
                style = MaterialTheme.typography.bodySmall,
                color = colors.onSurfaceVariant,
                modifier = Modifier.padding(bottom = 8.dp),
            )
            LazyColumn(
                Modifier.fillMaxWidth().heightIn(max = 320.dp),
                verticalArrangement = Arrangement.spacedBy(2.dp),
            ) {
                items(available, key = { it.shortcut.id }) { entry ->
                    val checked = entry.shortcut.id in enabledShortcuts
                    val rowSource = remember { MutableInteractionSource() }
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .thetaPress(true, rowSource)
                            .clip(thetaShape(Corner.CONTROL))
                            .clickable(
                                role = SemanticsRole.Checkbox,
                                interactionSource = rowSource,
                                indication = if (tokens.hyper) null else ripple(),
                            ) {
                                enabledShortcuts = drawerPrefs.toggleShortcut(entry.shortcut.id)
                            }
                            .heightIn(min = 48.dp)
                            .padding(horizontal = 8.dp, vertical = 6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        Icon(
                            thetaIconPainter(entry.shortcut.iconRes),
                            null,
                            Modifier.size(20.dp),
                            tint = if (checked) colors.primary else colors.onSurfaceVariant,
                        )
                        Text(
                            strings.get(entry.shortcut.labelRes),
                            style = MaterialTheme.typography.bodyLarge,
                            color = colors.onSurface,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f),
                        )
                        io.github.bytejuno.thetacore.ui.theme.ThetaCheckbox(checked = checked, onCheckedChange = null)
                    }
                }
            }
        }
    }
}

private data class DrawerShortcutAction(
    val shortcut: DrawerShortcutItem,
    val action: () -> Unit,
)

private fun drawerShortcutActions(actions: ChatUiActions): List<DrawerShortcutAction> = buildList {
    add(DrawerShortcutAction(DrawerShortcutItem.TASKS, actions.automation))
    add(DrawerShortcutAction(DrawerShortcutItem.PLUGINS, actions.plugins))
    add(DrawerShortcutAction(DrawerShortcutItem.MODELS, actions.providers))
    actions.characters?.let { add(DrawerShortcutAction(DrawerShortcutItem.CHARACTERS, it)) }
    add(DrawerShortcutAction(DrawerShortcutItem.PERSONAS, actions.personas))
    add(DrawerShortcutAction(DrawerShortcutItem.WORKSPACE, actions.workspace))
    add(DrawerShortcutAction(DrawerShortcutItem.MEMORY, actions.memory))
    actions.generatedGallery?.let { add(DrawerShortcutAction(DrawerShortcutItem.GALLERY, it)) }
}

@Composable
private fun DrawerTaskFolderHeader(label: String, collapsed: Boolean, toggle: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    val source = remember { MutableInteractionSource() }
    val action = uiStrings().get(if (collapsed) R.string.drawer_expand_group else R.string.drawer_collapse_group, label)
    Row(Modifier.fillMaxWidth().thetaPress(true, source).clip(thetaShape(Corner.CONTROL))
        .clickable(interactionSource = source, indication = if (LocalThetaThemeTokens.current.hyper) null else ripple(),
            role = SemanticsRole.Button, onClickLabel = action, onClick = toggle)
        .heightIn(min = 48.dp).padding(horizontal = 12.dp), verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Icon(thetaIconPainter(R.drawable.ic_task_archive), null, Modifier.size(17.dp), tint = colors.primary)
        Text(label, Modifier.weight(1f), style = MaterialTheme.typography.labelLarge, color = colors.onSurface,
            maxLines = 1, overflow = TextOverflow.Ellipsis)
        Icon(thetaIconPainter(R.drawable.ic_chat_chevron_down), null,
            Modifier.size(16.dp).rotate(thetaDisclosureAngle(collapsed)), tint = colors.onSurfaceVariant)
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
        ?: archiveDateLabel(channel.lastAt, ZoneId.of(zone))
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
            Icon(thetaIconPainter(R.drawable.ic_settings_automation), null, Modifier.size(18.dp), tint = colors.primary)
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(
                    channel.title,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    style = MaterialTheme.typography.bodyMedium.copy(fontSize = 15.sp, lineHeight = 21.sp),
                    fontWeight = FontWeight.Medium,
                    color = colors.onSurface,
                )
                Text(
                    taskPreview(subtitle),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    style = MaterialTheme.typography.bodySmall,
                    color = colors.onSurfaceVariant,
                )
            }
            Text(channel.count.toString(), Modifier.semantics { contentDescription = countLabel },
                style = MaterialTheme.typography.bodySmall.tabularNums(), color = colors.onSurfaceVariant)
        }
    }
    if (tokens.hyper) {
        WithSafeSquircle {
            Box(
                Modifier
                    .fillMaxWidth()
                    .thetaPress(enabled, source)
                    .squircleSurface(color = Color.Transparent, cornerRadius = thetaCorner(Corner.TILE))
                    .clickable(enabled = enabled, role = SemanticsRole.Button, interactionSource = source, indication = null, onClick = onClick),
            ) { rowContent() }
        }
    } else {
        Surface(
            modifier = Modifier.fillMaxWidth().thetaPress(enabled, source),
            interactionSource = source,
            enabled = enabled,
            onClick = onClick,
            shape = thetaShape(Corner.TILE),
            color = Color.Transparent,
        ) { rowContent() }
    }
}

@Composable
private fun DrawerGroupHeader(
    label: String,
    collapsed: Boolean,
    itemCount: Int = 0,
    runningCount: Int = 0,
    toggle: () -> Unit,
) {
    val strings = uiStrings()
    val colors = MaterialTheme.colorScheme
    val source = remember { MutableInteractionSource() }
    val action = strings.get(if (collapsed) R.string.drawer_expand_group else R.string.drawer_collapse_group, label)
    val runningState = if (runningCount > 0) strings.get(R.string.drawer_group_running_state, runningCount) else null
    Row(
        Modifier
            .fillMaxWidth()
            .thetaPress(true, source)
            .clip(thetaShape(Corner.CONTROL))
            .clickable(
                interactionSource = source,
                indication = if (LocalThetaThemeTokens.current.hyper) null else ripple(),
                role = SemanticsRole.Button,
                onClickLabel = action,
                onClick = toggle,
            )
            .semantics {
                if (runningState != null) stateDescription = runningState
            }
            .heightIn(min = 48.dp)
            .padding(horizontal = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        val folderIcon = if (collapsed) R.drawable.ic_project_closed else R.drawable.ic_project_open
        Icon(
            thetaIconPainter(folderIcon),
            null,
            Modifier.size(19.dp),
            tint = if (runningCount > 0) colors.primary else colors.onSurfaceVariant,
        )
        Text(
            label,
            Modifier.weight(1f),
            style = MaterialTheme.typography.labelLarge,
            color = colors.onSurface,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
        if (runningCount > 0) {
            Box(Modifier.size(6.dp).background(colors.primary, CircleShape))
        }
        if (itemCount > 0) {
            Text(
                itemCount.toString(),
                style = MaterialTheme.typography.labelSmall.tabularNums(),
                color = if (runningCount > 0) colors.primary else colors.onSurfaceVariant,
            )
        }
        Icon(
            thetaIconPainter(R.drawable.ic_chat_chevron_down),
            null,
            Modifier.size(16.dp).rotate(thetaDisclosureAngle(collapsed)),
            tint = colors.onSurfaceVariant,
        )
    }
}

@Composable
private fun DrawerExternalGroupHeader(
    label: String,
    collapsed: Boolean,
    itemCount: Int,
    activeCount: Int,
    hasAttention: Boolean,
    onRefresh: () -> Unit,
    toggle: () -> Unit,
) {
    val strings = uiStrings()
    val colors = MaterialTheme.colorScheme
    val source = remember { MutableInteractionSource() }
    val action = strings.get(if (collapsed) R.string.drawer_expand_group else R.string.drawer_collapse_group, label)
    val runningState = if (activeCount > 0) strings.get(R.string.drawer_group_running_state, activeCount) else null
    Row(
        Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Row(
            Modifier
                .weight(1f)
                .thetaPress(true, source)
                .clip(thetaShape(Corner.CONTROL))
                .clickable(
                    interactionSource = source,
                    indication = if (LocalThetaThemeTokens.current.hyper) null else ripple(),
                    role = SemanticsRole.Button,
                    onClickLabel = action,
                    onClick = toggle,
                )
                .semantics {
                    if (runningState != null) stateDescription = runningState
                }
                .heightIn(min = 48.dp)
                .padding(horizontal = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            val accentColor = when {
                hasAttention -> colors.error
                activeCount > 0 -> colors.primary
                else -> colors.onSurfaceVariant
            }
            Icon(
                thetaIconPainter(R.drawable.ic_drawer_plugins),
                null,
                Modifier.size(19.dp),
                tint = accentColor,
            )
            Text(
                label,
                Modifier.weight(1f),
                style = MaterialTheme.typography.labelLarge,
                color = colors.onSurface,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            if (hasAttention || activeCount > 0) {
                Box(Modifier.size(6.dp).background(accentColor, CircleShape))
            }
            if (itemCount > 0) {
                Text(
                    itemCount.toString(),
                    style = MaterialTheme.typography.labelSmall.tabularNums(),
                    color = accentColor,
                )
            }
            Icon(
                thetaIconPainter(R.drawable.ic_chat_chevron_down),
                null,
                Modifier.size(16.dp).rotate(thetaDisclosureAngle(collapsed)),
                tint = colors.onSurfaceVariant,
            )
        }
        if (!collapsed) {
            ThetaTextButton(
                onClick = onRefresh,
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
}

@Composable
private fun DrawerSearch(
    query: String,
    messages: Boolean,
    open: Boolean,
    editing: Boolean,
    onEditingChange: (Boolean) -> Unit,
    onChange: (String) -> Unit,
) {
    val strings = uiStrings()
    val label = strings.get(if (messages) R.string.chat_drawer_match_hint else R.string.chat_search_sessions)
    if (!editing && query.isEmpty()) {
        ThetaSearchEntry(label, onClick = { onEditingChange(true) }, enabled = open, elevatedOnSurface = true)
        return
    }
    val requester = remember { FocusRequester() }
    ThetaSearchField(query, onChange, label, Modifier.fillMaxWidth().focusRequester(requester), elevatedOnSurface = true)
    LaunchedEffect(requester, editing) { if (editing) requester.requestFocus() }
}

private enum class DrawerNavKey { SHORTCUTS, HISTORY_HEADING }

@Composable
internal fun DrawerCircleIconButton(
    description: String,
    enabled: Boolean,
    size: androidx.compose.ui.unit.Dp,
    onClick: () -> Unit,
    accent: Boolean = false,
    content: @Composable BoxScope.() -> Unit,
) {
    val source = remember { MutableInteractionSource() }
    val colors = MaterialTheme.colorScheme
    val tokens = LocalThetaThemeTokens.current
    Box(
        modifier = Modifier
            .size(maxOf(48.dp, size))
            .thetaPress(enabled, source)
            .clip(CircleShape)
            .clickable(
                enabled = enabled,
                role = SemanticsRole.Button,
                interactionSource = source,
                indication = if (tokens.hyper) null else ripple(),
                onClick = onClick,
            )
            .semantics { contentDescription = description },
        contentAlignment = Alignment.Center,
    ) {
        Box(Modifier.size(size).background(thetaStateColor(if (accent && enabled) colors.primary else thetaPanelColor()), CircleShape),
            contentAlignment = Alignment.Center, content = content)
    }
}

private val DrawerShortcutColumnGap = 8.dp
private val DrawerShortcutPadding = 8.dp
private val DrawerShortcutIconSize = 20.dp
private val DrawerShortcutContentGap = 10.dp

@Composable
private fun DrawerShortcutRow(
    icon: Int,
    label: String,
    modifier: Modifier,
    badge: Int? = null,
    onClick: () -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    Row(
        modifier
            .clip(thetaShape(Corner.CONTROL))
            .clickable(role = SemanticsRole.Button, onClick = onClick)
            .heightIn(min = 48.dp)
            .padding(horizontal = DrawerShortcutPadding, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(DrawerShortcutContentGap),
    ) {
        Icon(thetaIconPainter(icon), contentDescription = null,
            modifier = Modifier.size(DrawerShortcutIconSize), tint = colors.primary)
        Text(label, Modifier.weight(1f), style = MaterialTheme.typography.titleSmall, color = colors.onSurface,
            maxLines = 2, overflow = TextOverflow.Ellipsis)
        if (badge != null) Text(badge.coerceAtMost(99).toString(),
            style = MaterialTheme.typography.labelSmall.tabularNums(), color = colors.onSurfaceVariant)
    }
}

@Composable
private fun DrawerShortcut(icon: Int, label: String, modifier: Modifier, badge: Int? = null, enabled: Boolean = true,
    selectionAction: Boolean = false, destructive: Boolean = false, onClick: () -> Unit) {
    val source = remember { MutableInteractionSource() }
    val tokens = LocalThetaThemeTokens.current
    val colors = MaterialTheme.colorScheme
    val tint = (if (destructive) colors.error else colors.onSurfaceVariant).copy(alpha = if (enabled) 1f else 0.38f)
    Column(modifier.thetaPress(enabled, source).clip(thetaShape(Corner.CONTROL)).clickable(
        enabled = enabled, role = SemanticsRole.Button, interactionSource = source,
        indication = if (tokens.hyper) null else ripple(), onClick = onClick,
    ).heightIn(min = 48.dp).padding(horizontal = 2.dp, vertical = 4.dp),
        horizontalAlignment = Alignment.CenterHorizontally) {
        Box(Modifier.fillMaxWidth().height(24.dp), contentAlignment = Alignment.Center) {
            Icon(thetaIconPainter(icon), null, Modifier.size(20.dp), tint = tint)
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

@Composable
private fun RunningChatsFilter(count: Int, selected: Boolean, onChange: (Boolean) -> Unit) {
    val colors = MaterialTheme.colorScheme
    val compact = androidx.compose.ui.platform.LocalDensity.current.fontScale > 1.25f
    val label = uiStrings().get(if (compact) R.string.drawer_running_compact else R.string.drawer_running_short, count)
    val tint = thetaStateColor(if (selected) colors.onPrimary else colors.primary)
    Box(
        Modifier.clip(CircleShape).toggleable(selected, role = SemanticsRole.Checkbox, onValueChange = onChange)
            .heightIn(min = 48.dp).padding(horizontal = 2.dp),
        contentAlignment = Alignment.Center,
    ) {
        Row(
            Modifier.background(thetaStateColor(if (selected) colors.primary else colors.primary.copy(alpha = .09f)), CircleShape)
                .padding(horizontal = 6.dp, vertical = 5.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(5.dp),
        ) {
            Box(Modifier.size(6.dp).background(tint, CircleShape))
            Text(label, style = MaterialTheme.typography.labelMedium.tabularNums(), color = tint, maxLines = 1,
                overflow = TextOverflow.Ellipsis)
        }
    }
}
