package io.github.bytejuno.thetacore.chat

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.Image
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.Role as SemanticsRole
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import io.github.bytejuno.thetacore.R
import io.github.bytejuno.thetacore.uiStrings
import io.github.bytejuno.thetacore.agent.ledger.ApprovalMode
import io.github.bytejuno.thetacore.sdk.ExternalSessionGroup
import io.github.bytejuno.thetacore.sdk.ExternalSessionItem
import io.github.bytejuno.thetacore.settings.SettingsCard
import io.github.bytejuno.thetacore.settings.SettingsCardDivider
import io.github.bytejuno.thetacore.ui.theme.LocalThetaThemeTokens
import io.github.bytejuno.thetacore.ui.theme.ThetaConfirmDialog
import io.github.bytejuno.thetacore.ui.theme.ThetaPrimaryButton
import io.github.bytejuno.thetacore.ui.theme.WithSafeSquircle
import io.github.bytejuno.thetacore.ui.theme.hyperPressScale
import top.yukonga.miuix.kmp.icon.MiuixIcons
import top.yukonga.miuix.kmp.icon.basic.ArrowRight
import top.yukonga.miuix.kmp.squircle.squircleSurface
import top.yukonga.miuix.kmp.utils.overScrollVertical
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout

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

private data class ExternalGroupState(
    val loading: Boolean = false,
    val items: List<ExternalSessionItem> = emptyList(),
    val failed: Boolean = false,
)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun DefaultChatSurface(snapshot: ChatUiSnapshot, actions: ChatUiActions, autoStartVoiceToken: Int = 0) {
    val state = snapshot.chat
    val strings = uiStrings()
    val tokens = LocalThetaThemeTokens.current
    val colors = MaterialTheme.colorScheme
    val drawer = rememberDrawerState(DrawerValue.Closed)
    val scope = rememberCoroutineScope()
    val focus = LocalFocusManager.current
    LaunchedEffect(drawer.targetValue) {
        if (drawer.targetValue == DrawerValue.Open) focus.clearFocus()
    }
    LaunchedEffect(state.error) {
        if (state.error != null && drawer.isOpen) drawer.close()
    }
    var query by rememberSaveable { mutableStateOf("") }
    var searching by remember(drawer.isOpen) { mutableStateOf(false) }
    val searchActive = searching || query.isNotEmpty()
    var modelSheet by rememberSaveable { mutableStateOf(false) }
    var deleting by rememberSaveable { mutableStateOf<String?>(null) }
    var externalStates by remember { mutableStateOf<Map<ExternalGroupKey, ExternalGroupState>>(emptyMap()) }
    var externalRefreshSeq by remember { mutableIntStateOf(0) }
    val enabled = !state.active && !state.pending && !state.loading && !snapshot.models.saving && !snapshot.persona.busy
    LaunchedEffect(drawer.isOpen, query) { if (drawer.isOpen) actions.searchSessions(query) }
    LaunchedEffect(drawer.isOpen, snapshot.externalSessionGroups, externalRefreshSeq) {
        if (!drawer.isOpen || snapshot.externalSessionGroups.isEmpty()) return@LaunchedEffect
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
    fun closeDrawer(action: () -> Unit) { scope.launch { drawer.close(); action() } }
    BackHandler(drawer.isOpen && io.github.bytejuno.thetacore.ui.theme.LocalThetaPageActive.current) { scope.launch { drawer.close() } }
    ModalNavigationDrawer(drawerState = drawer, drawerContent = {
        BoxWithConstraints {
            ModalDrawerSheet(
                modifier = Modifier.width(minOf(316.dp, maxWidth * .84f)).fillMaxHeight(),
                drawerContainerColor = if (tokens.hyper) tokens.canvas else colors.surfaceContainerLow,
                drawerShape = RoundedCornerShape(topEnd = tokens.drawerCorner, bottomEnd = tokens.drawerCorner),
            ) {
                Column(Modifier.padding(horizontal = 16.dp, vertical = 12.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    if (!searchActive) {
                        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                            Icon(painterResource(R.drawable.ic_theta_mark), null, Modifier.size(34.dp), tint = Color.Unspecified)
                            Text(strings.get(R.string.app_name), style = MaterialTheme.typography.titleLarge,
                                fontWeight = FontWeight.SemiBold, modifier = Modifier.weight(1f))
                            SessionGroupManager(state.groups, enabled, actions)
                        }
                    }
                    DrawerSearch(
                        query = query,
                        open = drawer.isOpen,
                        editing = searching,
                        onEditingChange = { searching = it },
                        onChange = { if (it.length <= 512) query = it },
                        onCancel = {
                            query = ""
                            searching = false
                            focus.clearFocus()
                        },
                    )
                    if (!searchActive) {
                        if (tokens.hyper) {
                            ThetaPrimaryButton(
                                onClick = { closeDrawer(actions.newSession) },
                                enabled = enabled,
                                cornerRadius = 16.dp,
                                modifier = Modifier.fillMaxWidth(),
                            ) {
                                Icon(painterResource(R.drawable.ic_chat_new), null, Modifier.size(18.dp))
                                Spacer(Modifier.width(8.dp))
                                Text(strings.get(R.string.chat_new), style = MaterialTheme.typography.labelLarge)
                            }
                        } else {
                            FilledTonalButton(
                                onClick = { closeDrawer(actions.newSession) },
                                enabled = enabled,
                                shape = CircleShape,
                                colors = ButtonDefaults.filledTonalButtonColors(
                                    containerColor = colors.primaryContainer,
                                    contentColor = colors.onPrimaryContainer,
                                ),
                                contentPadding = PaddingValues(horizontal = 16.dp, vertical = 10.dp),
                                modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp),
                            ) {
                                Icon(painterResource(R.drawable.ic_chat_new), null, Modifier.size(18.dp))
                                Spacer(Modifier.width(8.dp))
                                Text(strings.get(R.string.chat_new), style = MaterialTheme.typography.labelLarge)
                            }
                        }
                        SessionGroupFilters(state, enabled, actions.selectGroup)
                        if (!enabled) Text(
                            strings.get(if (state.active || state.pending) R.string.chat_new_wait_for_run else R.string.chat_new_wait_for_ready),
                            style = MaterialTheme.typography.bodySmall, color = colors.onSurfaceVariant,
                            modifier = Modifier.padding(horizontal = 4.dp),
                        )
                    }
                }
                val titleCounts = remember(state.sessions) {
                    state.sessions.groupingBy { it.title.orEmpty() }.eachCount()
                }
                LazyColumn(
                    Modifier.weight(1f).then(if (tokens.hyper) Modifier.overScrollVertical() else Modifier),
                    contentPadding = PaddingValues(horizontal = 12.dp, vertical = 4.dp),
                    verticalArrangement = Arrangement.spacedBy(2.dp),
                ) {
                    val filter = query.trim()
                    val externalGroups = snapshot.externalSessionGroups.takeIf {
                        state.selectedGroup == io.github.bytejuno.thetacore.agent.ledger.SessionGroupFilter.All
                    }.orEmpty()
                    externalGroups.forEach { group ->
                        val groupKey = ExternalGroupKey(System.identityHashCode(group), group.id)
                        val groupState = externalStates[groupKey] ?: ExternalGroupState(loading = drawer.isOpen)
                        val visibleItems = groupState.items
                            .distinctBy { it.id }
                            .filter { item ->
                                filter.isEmpty() ||
                                    item.title.contains(filter, ignoreCase = true) ||
                                    item.subtitle.contains(filter, ignoreCase = true)
                            }
                        item(key = externalRowKey(groupKey, ExternalRowKind.HEADER)) {
                            Row(
                                modifier = Modifier.fillMaxWidth().padding(start = 12.dp, end = 4.dp, top = 8.dp, bottom = 2.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.SpaceBetween,
                            ) {
                                Text(
                                    group.groupTitle,
                                    style = MaterialTheme.typography.labelSmall,
                                    fontWeight = FontWeight.SemiBold,
                                    color = colors.primary,
                                )
                                TextButton(
                                    onClick = { externalRefreshSeq++ },
                                    contentPadding = PaddingValues(horizontal = 8.dp, vertical = 0.dp),
                                    modifier = Modifier.heightIn(min = 32.dp),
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
                                    val isDark = colors.surface.luminance() < 0.5f
                                    val source = remember { MutableInteractionSource() }
                                    WithSafeSquircle {
                                        Row(
                                            modifier = Modifier
                                                .fillMaxWidth()
                                                .hyperPressScale(true, source)
                                                .squircleSurface(
                                                    color = if (isDark) colors.surfaceContainerLow else colors.surfaceContainerLowest,
                                                    cornerRadius = 14.dp,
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
                                                Box(Modifier.squircleSurface(color = badgeBg, cornerRadius = 8.dp)) {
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
                                        shape = RoundedCornerShape(14.dp),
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
                            HorizontalDivider(
                                Modifier.padding(horizontal = 8.dp, vertical = 6.dp),
                                color = colors.outlineVariant.copy(alpha = 0.5f),
                            )
                        }
                    }
                    val groups = groupedSessions(state.sessions, query)
                    if (groups.isEmpty() && externalGroups.isEmpty()) item {
                        Text(strings.get(R.string.chat_no_sessions),
                            Modifier.padding(horizontal = 12.dp, vertical = 20.dp),
                            style = MaterialTheme.typography.bodyMedium, color = colors.onSurfaceVariant)
                    }
                    groups.forEach { (day, sessions) ->
                        item(key = day) {
                            Text(
                                strings.get(when (day) {
                                    SessionDay.PINNED -> R.string.session_pinned
                                    SessionDay.TODAY -> R.string.chat_today
                                    SessionDay.YESTERDAY -> R.string.chat_yesterday
                                    SessionDay.EARLIER -> R.string.chat_earlier
                                }),
                                Modifier.padding(start = 12.dp, top = 10.dp, bottom = 4.dp),
                                style = MaterialTheme.typography.labelSmall,
                                color = colors.onSurfaceVariant,
                            )
                        }
                        items(sessions, key = { it.sessionId }) { entry ->
                            val resolvedTitle = entry.title ?: strings.get(R.string.chat_session_number, state.sessions.indexOf(entry) + 1)
                            val duplicateTitle = entry.title != null && (titleCounts[entry.title.orEmpty()] ?: 0) > 1
                            ChatSessionRow(
                                entry = entry,
                                title = resolvedTitle,
                                selected = entry.sessionId == state.sessionId, enabled = enabled, actions = actions,
                                select = { closeDrawer { actions.selectSession(entry.sessionId) } },
                                delete = { deleting = entry.sessionId },
                                groups = state.groups,
                                showGroupName = state.selectedGroup == io.github.bytejuno.thetacore.agent.ledger.SessionGroupFilter.All,
                                duplicateTitle = duplicateTitle,
                            )
                        }
                    }
                    if (state.moreSessionsAvailable) item {
                        TextButton(enabled = enabled, onClick = actions.moreSessions, modifier = Modifier.padding(horizontal = 4.dp)) {
                            Text(strings.get(R.string.chat_more_sessions))
                        }
                    }
                }
                if (!searchActive) {
                    if (tokens.hyper) {
                        Box(Modifier.navigationBarsPadding().padding(horizontal = 12.dp, vertical = 10.dp)) {
                            SettingsCard {
                                HyperDrawerFooterRow(
                                    icon = R.drawable.ic_drawer_plugins,
                                    label = strings.get(R.string.chat_plugins),
                                    badge = snapshot.enabledPlugins.takeIf { it > 0 }?.toString(),
                                    onClick = { closeDrawer(actions.plugins) },
                                )
                                SettingsCardDivider(insetStart = 60.dp)
                                HyperDrawerFooterRow(
                                    icon = R.drawable.ic_drawer_settings,
                                    label = strings.get(R.string.chat_settings),
                                    badge = null,
                                    onClick = { closeDrawer(actions.settings) },
                                )
                            }
                        }
                    } else {
                        HorizontalDivider(Modifier.padding(horizontal = 16.dp), color = colors.outlineVariant.copy(alpha = 0.7f))
                        Column(
                            Modifier.navigationBarsPadding().padding(horizontal = 12.dp, vertical = 8.dp),
                            verticalArrangement = Arrangement.spacedBy(2.dp),
                        ) {
                            NavigationDrawerItem(
                                selected = false,
                                onClick = { closeDrawer(actions.plugins) },
                                shape = RoundedCornerShape(14.dp),
                                icon = { DrawerFooterIcon(R.drawable.ic_drawer_plugins) },
                                label = { Text(strings.get(R.string.chat_plugins)) },
                                badge = {
                                    if (snapshot.enabledPlugins > 0) {
                                        Surface(shape = CircleShape, color = colors.secondaryContainer) {
                                            Text(snapshot.enabledPlugins.toString(),
                                                Modifier.padding(horizontal = 8.dp, vertical = 2.dp),
                                                style = MaterialTheme.typography.labelSmall, color = colors.onSecondaryContainer)
                                        }
                                    }
                                },
                            )
                            NavigationDrawerItem(
                                selected = false,
                                onClick = { closeDrawer(actions.settings) },
                                shape = RoundedCornerShape(14.dp),
                                icon = { DrawerFooterIcon(R.drawable.ic_drawer_settings) },
                                label = { Text(strings.get(R.string.chat_settings)) },
                            )
                        }
                    }
                }
            }
        }
    }) {
        Surface(color = tokens.canvas, modifier = Modifier.fillMaxSize()) {
            ChatWindowLayout(horizontalPadding = false) { compact ->
                ChatReadingTopBar(snapshot, enabled, openDrawer = { scope.launch { drawer.open() } },
                    openModel = { modelSheet = true }, newSession = actions.newSession) {
                    if (compact || state.active || state.pending) {
                        ChatComposerMode(snapshot.approval.mode, actions.approvalSettings)
                    }
                }
                val inset = if (compact) 8.dp else 16.dp
                Column(
                    Modifier.weight(1f).fillMaxWidth().padding(horizontal = inset),
                    verticalArrangement = Arrangement.spacedBy(if (compact) 4.dp else 8.dp),
                ) {
                    ChatReadingFlow(snapshot, actions)
                    Box(Modifier.padding(bottom = if (compact) 4.dp else 8.dp)) {
                        ChatComposerSurface(compact, snapshot, actions, autoStartVoiceToken = autoStartVoiceToken)
                    }
                }
            }
        }
    }
    if (modelSheet) ChatModelSheet(snapshot, actions) { modelSheet = false }
    deleting?.let { id ->
        ThetaConfirmDialog(
            title = strings.get(R.string.chat_delete_session),
            message = strings.get(R.string.chat_delete_session_confirm),
            confirmLabel = strings.get(R.string.chat_delete_session),
            dismissLabel = strings.get(R.string.chat_close),
            confirmEnabled = enabled,
            destructive = true,
            onConfirm = { deleting = null; actions.deleteSession(id) },
            onDismiss = { deleting = null },
        )
    }
}

@Composable
private fun HyperDrawerFooterRow(icon: Int, label: String, badge: String?, onClick: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    val source = remember { MutableInteractionSource() }
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .hyperPressScale(true, source)
            .clickable(role = SemanticsRole.Button, interactionSource = source, indication = null, onClick = onClick)
            .heightIn(min = 54.dp)
            .padding(horizontal = 14.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        DrawerFooterIcon(icon)
        Text(label, Modifier.weight(1f), style = MaterialTheme.typography.bodyLarge, fontWeight = FontWeight.Medium, color = colors.onSurface)
        if (badge != null) {
            WithSafeSquircle {
                Box(Modifier.squircleSurface(color = colors.primary.copy(alpha = 0.14f), cornerRadius = 8.dp)) {
                    Text(badge, Modifier.padding(horizontal = 8.dp, vertical = 2.dp),
                        style = MaterialTheme.typography.labelSmall, fontWeight = FontWeight.SemiBold, color = colors.primary)
                }
            }
        }
        Image(
            imageVector = MiuixIcons.Basic.ArrowRight,
            contentDescription = null,
            colorFilter = ColorFilter.tint(colors.onSurfaceVariant.copy(alpha = 0.6f)),
            modifier = Modifier.size(16.dp),
        )
    }
}

@Composable
private fun DrawerFooterIcon(icon: Int) {
    val tokens = LocalThetaThemeTokens.current
    val colors = MaterialTheme.colorScheme
    if (tokens.hyper) {
        WithSafeSquircle {
            Box(
                Modifier.size(34.dp).squircleSurface(color = colors.primary.copy(alpha = 0.12f), cornerRadius = 11.dp),
                contentAlignment = Alignment.Center,
            ) {
                Icon(painterResource(icon), null, Modifier.size(18.dp), tint = colors.primary)
            }
        }
        return
    }
    Surface(
        shape = RoundedCornerShape(10.dp),
        color = colors.primaryContainer.copy(alpha = 0.55f),
        modifier = Modifier.size(32.dp),
    ) {
        Box(contentAlignment = Alignment.Center) {
            Icon(painterResource(icon), null, Modifier.size(18.dp), tint = colors.primary)
        }
    }
}

@Composable
private fun DrawerSearch(
    query: String,
    open: Boolean,
    editing: Boolean,
    onEditingChange: (Boolean) -> Unit,
    onChange: (String) -> Unit,
    onCancel: () -> Unit,
) {
    val strings = uiStrings()
    val label = strings.get(R.string.chat_search_sessions)
    val tokens = LocalThetaThemeTokens.current
    val colors = MaterialTheme.colorScheme
    val fieldColor = if (tokens.hyper) tokens.composerContainer else colors.surfaceContainerHigh
    if (editing || query.isNotEmpty()) {
        val requester = remember { FocusRequester() }
        Row(
            Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            OutlinedTextField(
                value = query,
                onValueChange = onChange,
                modifier = Modifier.weight(1f).focusRequester(requester),
                placeholder = { Text(label) },
                leadingIcon = { Icon(painterResource(R.drawable.ic_chat_search), null, Modifier.size(18.dp)) },
                trailingIcon = if (query.isNotEmpty()) {
                    {
                        IconButton(onClick = { onChange("") }) {
                            Icon(painterResource(R.drawable.ic_chat_remove_image), strings.get(R.string.chat_search_clear), Modifier.size(18.dp))
                        }
                    }
                } else null,
                shape = if (tokens.hyper) RoundedCornerShape(16.dp) else CircleShape,
                singleLine = true,
                colors = OutlinedTextFieldDefaults.colors(
                    focusedContainerColor = fieldColor,
                    unfocusedContainerColor = fieldColor,
                    focusedBorderColor = if (tokens.hyper) colors.primary else Color.Transparent,
                    unfocusedBorderColor = Color.Transparent,
                ),
            )
            TextButton(onClick = onCancel) {
                Text(strings.get(R.string.cancel))
            }
        }
        LaunchedEffect(requester, editing) { if (editing) requester.requestFocus() }
    } else if (tokens.hyper) {
        WithSafeSquircle {
            Row(
                Modifier
                    .fillMaxWidth()
                    .squircleSurface(color = fieldColor, cornerRadius = 16.dp)
                    .clickable(enabled = open, role = SemanticsRole.Button, onClick = { onEditingChange(true) })
                    .semantics { if (query.isNotEmpty()) contentDescription = label }
                    .heightIn(min = 48.dp)
                    .padding(horizontal = 14.dp, vertical = 10.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Icon(painterResource(R.drawable.ic_chat_search), null, Modifier.size(18.dp), tint = colors.onSurfaceVariant)
                Text(
                    query.ifEmpty { label },
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    style = MaterialTheme.typography.bodyMedium,
                    color = if (query.isEmpty()) colors.onSurfaceVariant else colors.onSurface,
                )
            }
        }
    } else {
        Surface(
            onClick = { onEditingChange(true) },
            enabled = open,
            shape = CircleShape,
            color = fieldColor,
            modifier = Modifier.fillMaxWidth().semantics { if (query.isNotEmpty()) contentDescription = label },
        ) {
            Row(
                Modifier.heightIn(min = 48.dp).padding(horizontal = 14.dp, vertical = 10.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Icon(painterResource(R.drawable.ic_chat_search), null, Modifier.size(18.dp), tint = colors.onSurfaceVariant)
                Text(
                    query.ifEmpty { label },
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    style = MaterialTheme.typography.bodyMedium,
                    color = if (query.isEmpty()) colors.onSurfaceVariant else colors.onSurface,
                )
            }
        }
    }
}
