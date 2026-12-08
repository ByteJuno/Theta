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

import java.time.ZoneId
import top.yukonga.miuix.kmp.basic.SmallTitle as MiuixSmallTitle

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

@Composable
internal fun ColumnScope.ChatSessionDrawer(
    snapshot: ChatUiSnapshot, actions: ChatUiActions, open: Boolean,
    closeDrawer: (() -> Unit) -> Unit, delete: (String) -> Unit,
) {
    val state = snapshot.chat
    val strings = uiStrings()
    val tokens = LocalThetaThemeTokens.current
    val colors = MaterialTheme.colorScheme
    val focus = LocalFocusManager.current
    var query by rememberSaveable { mutableStateOf(String()) }
    var searching by remember(open) { mutableStateOf(false) }
    val searchActive = searching || query.isNotEmpty()
    var externalStates by remember { mutableStateOf<Map<ExternalGroupKey, ExternalGroupState>>(emptyMap()) }
    var externalRefreshSeq by remember { mutableIntStateOf(0) }
    val enabled = !state.active && !state.pending && !state.loading && !snapshot.models.saving && !snapshot.persona.busy
    LaunchedEffect(open, query) { if (open) actions.searchSessions(query) }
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
    Column(Modifier.padding(horizontal = 16.dp, vertical = 12.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        if (!searchActive) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                Icon(painterResource(R.drawable.ic_theta_mark), null, Modifier.size(34.dp), tint = Color.Unspecified)
                Text(strings.get(R.string.app_name), style = MaterialTheme.typography.titleLarge,
                    fontWeight = FontWeight.SemiBold, modifier = Modifier.weight(1f))
            }
        }
        DrawerSearch(
            query = query,
            open = open,
            editing = searching,
            onEditingChange = { searching = it },
            onChange = { if (it.length <= 512) query = it },
            onCancel = {
                query = String()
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
        val sections = drawerSessionSections(state.sessions, state.groups, query,
            System.currentTimeMillis(), ZoneId.systemDefault())
        val externalMatch = externalGroups.any { group ->
            val status = externalStates[ExternalGroupKey(System.identityHashCode(group), group.id)]
            status == null || status.loading || status.failed || status.items.any {
                filter.isEmpty() || group.groupTitle.contains(filter, true) ||
                    it.title.contains(filter, true) || it.subtitle.contains(filter, true)
            }
        }
        if (sections.isEmpty() && !externalMatch) item {
            Text(strings.get(if (filter.isEmpty()) R.string.chat_no_sessions else R.string.chat_search_empty),
                Modifier.padding(horizontal = 12.dp, vertical = 20.dp),
                style = MaterialTheme.typography.bodyMedium, color = colors.onSurfaceVariant)
        }
        sections.forEach { section ->
            val sessions = section.sessions
            if (section.title == null || state.selectedGroup == io.github.bytejuno.thetacore.agent.ledger.SessionGroupFilter.All) item(key = section.key) {
                val label = section.title ?: strings.get(when {
                    section.pinned -> R.string.session_pinned
                    section.bucket == DrawerTimeBucket.TODAY -> R.string.chat_today
                    section.bucket == DrawerTimeBucket.RECENT -> R.string.chat_recent_days
                    else -> R.string.chat_earlier
                })
                if (tokens.hyper) MiuixSmallTitle(text = label, textColor = colors.onSurfaceVariant,
                    insideMargin = PaddingValues(start = 12.dp, top = 10.dp, bottom = 4.dp))
                else Text(label, Modifier.padding(start = 12.dp, top = 10.dp, bottom = 4.dp),
                    style = MaterialTheme.typography.labelMedium, color = colors.onSurfaceVariant)
            }
            items(sessions, key = { it.sessionId }) { entry ->
                val resolvedTitle = entry.title ?: strings.get(R.string.chat_session_number, state.sessions.indexOf(entry) + 1)
                val duplicateTitle = entry.title != null && (titleCounts[entry.title.orEmpty()] ?: 0) > 1
                ChatSessionRow(
                    entry = entry,
                    title = resolvedTitle,
                    selected = entry.sessionId == state.sessionId, enabled = enabled, actions = actions,
                    select = { closeDrawer { actions.selectSession(entry.sessionId) } },
                    delete = { delete(entry.sessionId) },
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
        SessionGroupManager(state.groups, enabled, actions)
        IconButton(enabled = enabled, onClick = { closeDrawer(actions.newSession) }) {
            Icon(painterResource(R.drawable.ic_chat_new), strings.get(R.string.chat_drawer_new_chat))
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
                        IconButton(onClick = { onChange(String()) }) {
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

@Composable
private fun DrawerShortcut(icon: Int, label: String, modifier: Modifier, badge: Int? = null, onClick: () -> Unit) {
    val source = remember { MutableInteractionSource() }
    Column(modifier.hyperPressScale(true, source).clickable(
        role = SemanticsRole.Button, interactionSource = source, indication = null, onClick = onClick,
    ).heightIn(min = 48.dp).padding(horizontal = 2.dp, vertical = 4.dp),
        horizontalAlignment = Alignment.CenterHorizontally) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Icon(painterResource(icon), null, Modifier.size(20.dp))
            if (badge != null) Text(badge.toString(), Modifier.padding(start = 4.dp), style = MaterialTheme.typography.labelSmall)
        }
        Text(label, style = MaterialTheme.typography.labelSmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}
