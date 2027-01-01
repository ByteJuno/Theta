package io.github.bytejuno.thetacore.ui.plugins

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import io.github.bytejuno.thetacore.*
import io.github.bytejuno.thetacore.R
import io.github.bytejuno.thetacore.plugin.*
import io.github.bytejuno.thetacore.sdk.SettingsPage
import io.github.bytejuno.thetacore.settings.SettingsCard
import io.github.bytejuno.thetacore.settings.SettingsSectionTitle
import io.github.bytejuno.thetacore.settings.SettingsStatusBadge
import io.github.bytejuno.thetacore.ui.theme.Corner
import io.github.bytejuno.thetacore.ui.theme.LocalThetaThemeTokens
import io.github.bytejuno.thetacore.ui.theme.ThetaDropdownMenu
import io.github.bytejuno.thetacore.ui.theme.ThetaIconButton
import io.github.bytejuno.thetacore.ui.theme.ThetaLeadingIcon
import io.github.bytejuno.thetacore.ui.theme.ThetaMenuItem
import io.github.bytejuno.thetacore.ui.theme.ThetaRowArrow
import io.github.bytejuno.thetacore.ui.theme.ThetaSecondaryButton
import io.github.bytejuno.thetacore.ui.theme.ThetaSwitch
import io.github.bytejuno.thetacore.ui.theme.ThetaTextButton
import io.github.bytejuno.thetacore.ui.theme.WithSafeSquircle
import io.github.bytejuno.thetacore.ui.theme.thetaCorner
import io.github.bytejuno.thetacore.ui.theme.thetaIconPainter
import top.yukonga.miuix.kmp.squircle.squircleSurface

@Composable
internal fun DataPackages(
    dataInventory: List<ManagedDataRecord>, dataRecoveryBlocked: Boolean,
    onToggleData: (ManagedDataRecord) -> Unit, onUninstallData: (ManagedDataRecord) -> Unit,
    onOpenData: (ManagedPluginData) -> Unit,
    availableUpdates: Map<String, io.github.bytejuno.thetacore.plugin.market.MarketVersionEntry> = emptyMap(),
    onUpdatePlugin: (String, Long) -> Unit = { _, _ -> },
    marketIcons: Map<String, String> = emptyMap(),
    marketLocales: Map<String, Map<String, io.github.bytejuno.thetacore.plugin.LocalizedPluginText>> = emptyMap(),
) {
    val strings = uiStrings()
    val colors = MaterialTheme.colorScheme
    SettingsSectionTitle(strings.get(R.string.data_packages))
    if (dataInventory.isEmpty()) {
        PluginEmptyState(R.drawable.ic_theta_data, strings.get(R.string.no_data_packages),
            strings.get(R.string.plugin_empty_data_hint))
    } else {
        Text(strings.get(R.string.data_ownership_notice), Modifier.padding(horizontal = 6.dp),
            style = MaterialTheme.typography.bodySmall, color = colors.onSurfaceVariant)
    }
    dataInventory.forEach { plugin ->
        key(plugin.id) {
            PluginEntryCard {
                val manifest = plugin.record.selection?.manifest
                val displayName = manifest?.let {
                    resolvePluginDisplayName(it.name, it.locales, marketLocales[plugin.id], strings.locale)
                }
                val name = displayName ?: plugin.id
                val page = plugin.page?.takeIf { it.active }
                val toggle = strings.get(if (plugin.state.enabled) R.string.disable_data else R.string.enable_data)
                PluginEntryRow(
                    name = name,
                    icon = PluginIconSpec.data(plugin.id, plugin.record.selection, preview = marketIcons[plugin.id]),
                    subtitle = strings.get(R.string.package_name_version, manifest?.version ?: plugin.state.version.toString(),
                        strings.get(plugin.status)),
                    actionLabel = strings.get(R.string.view_data_content),
                    onOpen = page?.let { { onOpenData(it) } },
                ) {
                    ThetaSwitch(
                        checked = plugin.state.enabled,
                        onCheckedChange = { onToggleData(plugin) },
                        enabled = !plugin.state.pendingDelete && (plugin.state.enabled || (!dataRecoveryBlocked && plugin.canEnable)),
                        modifier = Modifier.semantics { contentDescription = strings.get(R.string.toggle_plugin, toggle, name) },
                    )
                    var menu by remember(plugin.id, plugin.state.pendingDelete) { mutableStateOf(false) }
                    if (plugin.state.pendingDelete) {
                        ThetaTextButton(onClick = { onUninstallData(plugin) }, contentColor = colors.error) {
                            Text(strings.get(R.string.retry_data_uninstall))
                        }
                    } else Box {
                        ThetaIconButton(onClick = { menu = true }) {
                            Icon(thetaIconPainter(R.drawable.ic_session_more), strings.get(R.string.plugin_more_actions, name))
                        }
                        ThetaDropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
                            ThetaMenuItem(
                                text = { Text(strings.get(R.string.uninstall_data), color = colors.error) },
                                onClick = { menu = false; onUninstallData(plugin) },
                            )
                        }
                    }
                }
                if (manifest != null && (manifest.provides.isNotEmpty() || manifest.declares.isNotEmpty())) {
                    Text(strings.get(R.string.package_capabilities,
                        manifest.provides.takeIf { it.isNotEmpty() }?.joinToString() ?: strings.get(R.string.none),
                        manifest.declares.takeIf { it.isNotEmpty() }?.joinToString() ?: strings.get(R.string.none)),
                        style = MaterialTheme.typography.bodySmall, color = colors.onSurfaceVariant)
                }
                availableUpdates[plugin.id]?.let { upd ->
                    ThetaSecondaryButton(
                        onClick = { onUpdatePlugin(plugin.id, upd.versionCode) },
                        cornerRadius = thetaCorner(Corner.CONTROL),
                    ) {
                        Text(strings.get(R.string.plugin_update_to_version, upd.version), maxLines = 1, softWrap = false, overflow = TextOverflow.Ellipsis)
                    }
                }
                if (manifest == null) Text(strings.get(R.string.recorded_digest, plugin.state.sha256),
                    style = MaterialTheme.typography.bodySmall, color = colors.onSurfaceVariant)
            }
        }
    }
}

@Composable
internal fun CodePackages(
    plugins: List<ManagedPlugin>, hostEnvironment: HostEnvironmentStatus,
    onOpenAccessibility: () -> Unit, onToggle: (ManagedPlugin) -> Unit,
    onUninstall: (ManagedPlugin) -> Unit, onRollback: (ManagedPlugin) -> Unit,
    onOpen: (SettingsPage) -> Unit,
    hookStatuses: List<io.github.bytejuno.thetacore.sdk.HookSlotStatus> = emptyList(),
    onPublishEmbeddedHook: (ManagedPlugin) -> Unit = {},
    onResetHookQuarantine: (String) -> Unit = {},
    availableUpdates: Map<String, io.github.bytejuno.thetacore.plugin.market.MarketVersionEntry> = emptyMap(),
    onUpdatePlugin: (String, Long) -> Unit = { _, _ -> },
    onOpenDetail: ((ManagedPlugin) -> Unit)? = null,
    marketIcons: Map<String, String> = emptyMap(),
    marketLocales: Map<String, Map<String, io.github.bytejuno.thetacore.plugin.LocalizedPluginText>> = emptyMap(),
) {
    val strings = uiStrings()
    SettingsSectionTitle(strings.get(R.string.code_packages))
    val statusesById = remember(hookStatuses) { hookStatuses.groupBy { it.id } }
    if (plugins.isEmpty()) {
        PluginEmptyState(R.drawable.ic_drawer_plugins, strings.get(R.string.no_plugins),
            strings.get(R.string.plugin_empty_code_hint))
    }
    plugins.forEach { plugin ->
        key(plugin.manifest.id) {
            PluginEntryCard {
                val displayName = resolvePluginDisplayName(
                    plugin.manifest.name, plugin.manifest.locales, marketLocales[plugin.manifest.id], strings.locale,
                )
                val page = plugin.pages.singleOrNull()
                val canChange = !plugin.busy && !plugin.pendingDelete
                val open: (() -> Unit)? = when {
                    page != null -> ({ onOpen(page) })
                    onOpenDetail != null -> ({ onOpenDetail(plugin) })
                    else -> null
                }
                val toggle = strings.get(if (plugin.enabled) R.string.disable else R.string.enable)
                PluginEntryRow(
                    name = displayName,
                    icon = PluginIconSpec.code(plugin, preview = marketIcons[plugin.manifest.id]),
                    subtitle = strings.get(R.string.package_name_version, plugin.manifest.version, strings.get(plugin.status)),
                    actionLabel = page?.title ?: strings.get(R.string.plugin_page_manage, displayName),
                    onOpen = open,
                ) {
                    ThetaSwitch(
                        checked = plugin.enabled, enabled = canChange, onCheckedChange = { onToggle(plugin) },
                        modifier = Modifier.semantics { contentDescription = strings.get(R.string.toggle_plugin, toggle, displayName) },
                    )
                    var moreMenu by remember(plugin.manifest.id) { mutableStateOf(false) }
                    Box {
                        ThetaIconButton(onClick = { moreMenu = true }, enabled = canChange) {
                            Icon(thetaIconPainter(R.drawable.ic_session_more), strings.get(R.string.plugin_more_actions, displayName))
                        }
                        ThetaDropdownMenu(expanded = moreMenu, onDismissRequest = { moreMenu = false }) {
                            if (onOpenDetail != null && page != null) {
                                ThetaMenuItem(
                                    text = { Text(strings.get(R.string.plugin_details_action)) },
                                    leadingIcon = { ThetaLeadingIcon(R.drawable.ic_chat_file) },
                                    onClick = { moreMenu = false; onOpenDetail(plugin) },
                                )
                            }
                            if (plugin.canRollback) {
                                ThetaMenuItem(
                                    text = { Text(strings.get(R.string.rollback_plugin_named, displayName)) },
                                    leadingIcon = { ThetaLeadingIcon(R.drawable.ic_chat_refresh) },
                                    enabled = canChange,
                                    onClick = { moreMenu = false; onRollback(plugin) },
                                )
                            }
                            ThetaMenuItem(
                                text = { Text(strings.get(R.string.uninstall_plugin_named, displayName), color = MaterialTheme.colorScheme.error) },
                                leadingIcon = { ThetaLeadingIcon(R.drawable.ic_chat_delete, tint = MaterialTheme.colorScheme.error) },
                                enabled = canChange,
                                onClick = { moreMenu = false; onUninstall(plugin) },
                            )
                        }
                    }
                }
                if (plugin.enabled && !plugin.pendingDelete) {
                    val requirements = plugin.manifest.requires.evaluate(hostEnvironment)
                    PluginRequirementWarnings(
                        requirements.checks.filter { it.readiness != EnvironmentReadiness.READY }, onOpenAccessibility,
                    )
                }
                val unhealthyStates = setOf(
                    io.github.bytejuno.thetacore.sdk.HookRuntimeState.QUARANTINED,
                    io.github.bytejuno.thetacore.sdk.HookRuntimeState.CIRCUIT_OPEN,
                    io.github.bytejuno.thetacore.sdk.HookRuntimeState.ERROR,
                )
                val hookStatusesForPlugin = plugin.embeddedHook?.let { statusesById[it.id].orEmpty() }.orEmpty()
                val representativeHook = hookStatusesForPlugin.firstOrNull { it.state in unhealthyStates }
                    ?: hookStatusesForPlugin.firstOrNull { it.state == io.github.bytejuno.thetacore.sdk.HookRuntimeState.SCOPE_MISSING }
                    ?: hookStatusesForPlugin.firstOrNull { it.state == io.github.bytejuno.thetacore.sdk.HookRuntimeState.PENDING_RESTART }
                    ?: hookStatusesForPlugin.firstOrNull { it.state == io.github.bytejuno.thetacore.sdk.HookRuntimeState.ACTIVE }
                    ?: hookStatusesForPlugin.firstOrNull()
                plugin.embeddedHook?.takeUnless {
                    representativeHook?.state == io.github.bytejuno.thetacore.sdk.HookRuntimeState.ACTIVE
                }?.let { hook ->
                    SettingsStatusBadge(
                        label = io.github.bytejuno.thetacore.hook.hookStatusBadgeLabel(
                            strings = strings,
                            status = representativeHook,
                            enabled = representativeHook?.enabled ?: false,
                            publishedVersion = representativeHook?.publishedVersionCode ?: hook.version,
                        ),
                        positive = false,
                    )
                }
                availableUpdates[plugin.manifest.id]?.let { upd ->
                    ThetaSecondaryButton(
                        enabled = !plugin.busy && !plugin.pendingDelete,
                        onClick = { onUpdatePlugin(plugin.manifest.id, upd.versionCode) },
                        cornerRadius = thetaCorner(Corner.CONTROL),
                    ) {
                        Text(strings.get(R.string.plugin_update_to_version, upd.version), maxLines = 1, softWrap = false, overflow = TextOverflow.Ellipsis)
                    }
                }
                // Show concise warning / quick action only if embedded Hook is missing or unhealthy.
                plugin.embeddedHook?.let { hook ->
                    val needsHookAttention = hookStatusesForPlugin.isEmpty() ||
                        representativeHook?.state in unhealthyStates ||
                        representativeHook?.state == io.github.bytejuno.thetacore.sdk.HookRuntimeState.SCOPE_MISSING
                    if (needsHookAttention) {
                        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                            ThetaSecondaryButton(
                                enabled = !plugin.busy && !plugin.pendingDelete,
                                onClick = { onPublishEmbeddedHook(plugin) },
                                cornerRadius = thetaCorner(Corner.CONTROL),
                            ) {
                                Text(
                                    strings.get(
                                        if (hookStatusesForPlugin.isEmpty()) R.string.plugin_embedded_hook_publish_action
                                        else R.string.plugin_embedded_hook_update_action,
                                    ),
                                    maxLines = 1,
                                    softWrap = false,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                            if (representativeHook != null && representativeHook.state in unhealthyStates) {
                                ThetaSecondaryButton(
                                    enabled = !plugin.busy && !plugin.pendingDelete,
                                    onClick = { onResetHookQuarantine(representativeHook.target) },
                                    cornerRadius = thetaCorner(Corner.CONTROL),
                                ) {
                                    Text(strings.get(R.string.hook_reset_quarantine), maxLines = 1, softWrap = false, overflow = TextOverflow.Ellipsis)
                                }
                            }
                        }
                    }
                }
                plugin.updateObservation?.let { HostUpdateObservation(it) }
                if (plugin.entryCapacityExceeded) Text(strings.get(R.string.entry_capacity_notice))
            }
        }
    }
}

/** The main navigation target and the trailing action have separate touch and accessibility bounds. */
@Composable
internal fun PluginEntryRow(
    name: String,
    icon: PluginIconSpec,
    subtitle: String?,
    actionLabel: String? = null,
    onOpen: (() -> Unit)? = null,
    trailing: @Composable RowScope.() -> Unit = {},
) {
    val colors = MaterialTheme.colorScheme
    val identity: @Composable (Modifier) -> Unit = { modifier ->
        Row(
            modifier.heightIn(min = 52.dp)
                .then(if (onOpen == null) Modifier else Modifier.clickable(
                    role = Role.Button, onClickLabel = actionLabel, onClick = onOpen,
                )).padding(vertical = 4.dp, horizontal = 2.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            PluginIcon(icon)
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                Text(name, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold,
                    color = colors.onSurface, maxLines = 2, overflow = TextOverflow.Ellipsis)
                if (!subtitle.isNullOrBlank()) Text(subtitle, style = MaterialTheme.typography.bodySmall,
                    color = colors.onSurfaceVariant, maxLines = 2, overflow = TextOverflow.Ellipsis)
            }
            if (onOpen != null) ThetaRowArrow()
        }
    }
    BoxWithConstraints(Modifier.fillMaxWidth()) {
        if (maxWidth / LocalDensity.current.fontScale < 264.dp) {
            Column {
                identity(Modifier.fillMaxWidth())
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End,
                    verticalAlignment = Alignment.CenterVertically, content = trailing)
            }
        } else {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                identity(Modifier.weight(1f))
                trailing()
            }
        }
    }
}

@Composable
internal fun PluginEntryCard(modifier: Modifier = Modifier, content: @Composable ColumnScope.() -> Unit) {
    SettingsCard(modifier) {
        Column(Modifier.fillMaxWidth().padding(horizontal = 10.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(LocalThetaThemeTokens.current.smallGap), content = content)
    }
}

@Composable
internal fun PluginCard(modifier: Modifier = Modifier, content: @Composable ColumnScope.() -> Unit) {
    val tokens = LocalThetaThemeTokens.current
    SettingsCard(modifier) {
        Column(Modifier.fillMaxWidth().padding(tokens.pageInset), verticalArrangement = Arrangement.spacedBy(tokens.smallGap), content = content)
    }
}

@Composable
internal fun PluginBadge(label: String) {
    val tokens = LocalThetaThemeTokens.current
    val colors = MaterialTheme.colorScheme
    if (tokens.hyper) {
        val isDark = colors.surface.luminance() < 0.5f
        val bg = if (isDark) colors.surfaceContainerHighest else colors.surfaceContainerHigh
        WithSafeSquircle {
            Box(Modifier.squircleSurface(color = bg, cornerRadius = thetaCorner(Corner.TAG))) {
                Text(label, Modifier.padding(horizontal = 10.dp, vertical = 4.dp),
                    style = MaterialTheme.typography.labelSmall, color = colors.onSurfaceVariant)
            }
        }
        return
    }
    Surface(shape = CircleShape, color = colors.surfaceContainerHigh, contentColor = colors.onSurfaceVariant) {
        Text(label, Modifier.padding(horizontal = 10.dp, vertical = 4.dp), style = MaterialTheme.typography.labelSmall)
    }
}
