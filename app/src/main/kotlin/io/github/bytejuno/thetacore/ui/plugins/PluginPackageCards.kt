package io.github.bytejuno.thetacore.ui.plugins

import androidx.compose.foundation.LocalIndication
import androidx.compose.foundation.interaction.MutableInteractionSource
import io.github.bytejuno.thetacore.ui.theme.Corner
import io.github.bytejuno.thetacore.ui.theme.ThetaIconButton
import io.github.bytejuno.thetacore.ui.theme.ThetaMenuItem
import io.github.bytejuno.thetacore.ui.theme.ThetaRowArrow
import io.github.bytejuno.thetacore.ui.theme.ThetaTextButton
import androidx.compose.ui.text.style.TextOverflow
import io.github.bytejuno.thetacore.settings.SettingsCardDivider
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.unit.dp
import io.github.bytejuno.thetacore.*
import io.github.bytejuno.thetacore.R
import io.github.bytejuno.thetacore.plugin.*
import io.github.bytejuno.thetacore.sdk.SettingsPage
import io.github.bytejuno.thetacore.settings.SettingsSectionTitle
import io.github.bytejuno.thetacore.settings.SettingsCard
import io.github.bytejuno.thetacore.settings.SettingsEmptyStateCard
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.text.font.FontWeight
import io.github.bytejuno.thetacore.settings.SettingsStatusBadge
import io.github.bytejuno.thetacore.ui.theme.EditorialLineHeightStyle
import io.github.bytejuno.thetacore.ui.theme.LocalThetaThemeTokens
import io.github.bytejuno.thetacore.ui.theme.ThetaDropdownMenu
import io.github.bytejuno.thetacore.ui.theme.ThetaSecondaryButton
import io.github.bytejuno.thetacore.ui.theme.WithSafeSquircle
import io.github.bytejuno.thetacore.ui.theme.hyperPressScale
import io.github.bytejuno.thetacore.ui.theme.thetaCorner
import top.yukonga.miuix.kmp.squircle.squircleSurface

@Composable
internal fun DataPackages(
    dataInventory: List<ManagedDataRecord>, dataRecoveryBlocked: Boolean,
    onToggleData: (ManagedDataRecord) -> Unit, onUninstallData: (ManagedDataRecord) -> Unit,
    onOpenData: (ManagedPluginData) -> Unit,
    availableUpdates: Map<String, io.github.bytejuno.thetacore.plugin.market.MarketVersionEntry> = emptyMap(),
    onUpdatePlugin: (String, Long) -> Unit = { _, _ -> },
    marketIcons: Map<String, String> = emptyMap(),
    marketLocales: Map<String, Map<String, io.github.bytejuno.thetacore.plugin.market.LocalizedPluginText>> = emptyMap(),
) {
    val strings = uiStrings()
    val colors = MaterialTheme.colorScheme
    SettingsSectionTitle(strings.get(R.string.data_packages))
    if (dataInventory.isEmpty()) {
        SettingsEmptyStateCard(R.drawable.ic_drawer_plugins, strings.get(R.string.no_data_packages),
            strings.get(R.string.plugin_empty_data_hint))
    } else {
        Text(strings.get(R.string.data_ownership_notice), Modifier.padding(horizontal = 6.dp),
            style = MaterialTheme.typography.bodySmall, color = colors.onSurfaceVariant)
    }
    dataInventory.forEach { plugin ->
        PluginCard {
            val manifest = plugin.record.selection?.manifest
            val displayName = manifest?.let {
                resolvePluginDisplayName(it.name, it.locales, marketLocales[plugin.id], strings.locale)
            }
            val displaySummary = manifest?.let {
                resolvePluginDisplaySummary(it.summary, it.locales, marketLocales[plugin.id], strings.locale)
            }
            PluginPackageHeading(
                title = manifest?.let { strings.get(R.string.package_name_version, displayName ?: it.name, it.version) }
                    ?: strings.get(R.string.recorded_version, plugin.id, plugin.state.version),
                subtitle = manifest?.let {
                    strings.get(
                        R.string.package_capabilities,
                        it.provides.takeIf { p -> p.isNotEmpty() }?.joinToString() ?: strings.get(R.string.none),
                        it.declares.takeIf { d -> d.isNotEmpty() }?.joinToString() ?: strings.get(R.string.none),
                    )
                },
                icon = PluginIconSpec.data(plugin.id, plugin.record.selection, preview = marketIcons[plugin.id]),
                trailing = {
                    SettingsStatusBadge(strings.get(plugin.status), positive = plugin.state.enabled && !plugin.state.pendingDelete)
                },
            )
            if (!displaySummary.isNullOrBlank()) {
                Text(
                    displaySummary,
                    style = MaterialTheme.typography.bodySmall.copy(lineHeightStyle = EditorialLineHeightStyle),
                    color = colors.onSurfaceVariant,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            if (manifest != null) {
                PluginBadge(strings.get(R.string.plugin_env_none_required))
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
            SettingsCardDivider(insetStart = 0.dp)
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                ThetaTextButton(enabled = !plugin.state.pendingDelete && (plugin.state.enabled || (!dataRecoveryBlocked && plugin.canEnable)),
                    onClick = { onToggleData(plugin) }) {
                    Text(if (plugin.state.enabled) strings.get(R.string.disable_data) else strings.get(R.string.enable_data))
                }
                ThetaTextButton(onClick = { onUninstallData(plugin) }, contentColor = colors.error) {
                    Text(if (plugin.state.pendingDelete) strings.get(R.string.retry_data_uninstall) else strings.get(R.string.uninstall_data))
                }
            }
            plugin.page?.takeIf { it.active }?.let { page ->
                ThetaTextButton(onClick = { onOpenData(page) }) { Text(strings.get(R.string.view_data_content)) }
            }
        }
    }
}

@Composable
internal fun CodePackages(
    plugins: List<ManagedPlugin>, hostEnvironment: HostEnvironmentStatus,
    onOpenAccessibility: () -> Unit, onToggle: (ManagedPlugin) -> Unit,
    onUninstall: (ManagedPlugin) -> Unit, onRollback: (ManagedPlugin) -> Unit,
    onTool: (HostToolSelection) -> Unit, onOpen: (SettingsPage) -> Unit,
    hookStatuses: List<io.github.bytejuno.thetacore.sdk.HookSlotStatus> = emptyList(),
    onPublishEmbeddedHook: (ManagedPlugin) -> Unit = {},
    onResetHookQuarantine: (String) -> Unit = {},
    availableUpdates: Map<String, io.github.bytejuno.thetacore.plugin.market.MarketVersionEntry> = emptyMap(),
    onUpdatePlugin: (String, Long) -> Unit = { _, _ -> },
    onOpenDetail: ((ManagedPlugin) -> Unit)? = null,
    marketIcons: Map<String, String> = emptyMap(),
    marketLocales: Map<String, Map<String, io.github.bytejuno.thetacore.plugin.market.LocalizedPluginText>> = emptyMap(),
) {
    val strings = uiStrings()
    SettingsSectionTitle(strings.get(R.string.code_packages))
    val statusesById = remember(hookStatuses) { hookStatuses.groupBy { it.id } }
    if (plugins.isEmpty()) {
        SettingsEmptyStateCard(R.drawable.ic_drawer_plugins, strings.get(R.string.no_plugins),
            strings.get(R.string.plugin_empty_code_hint))
    }
    plugins.forEach { plugin ->
        PluginCard {
            val displayName = resolvePluginDisplayName(
                plugin.manifest.name, plugin.manifest.locales, marketLocales[plugin.manifest.id], strings.locale,
            )
            val displaySummary = resolvePluginDisplaySummary(
                plugin.manifest.summary, plugin.manifest.locales, marketLocales[plugin.manifest.id], strings.locale,
            )
            val summaryParts = listOfNotNull(
                plugin.tools.size.takeIf { it > 0 }?.let { strings.get(R.string.plugin_capabilities_summary_tools, it) },
                plugin.agentHooks.size.takeIf { it > 0 }?.let { strings.get(R.string.plugin_capabilities_summary_hooks, it) },
                plugin.slashCommands.size.takeIf { it > 0 }?.let { strings.get(R.string.plugin_capabilities_summary_commands, it) },
                plugin.chatSurfaces.size.takeIf { it > 0 }?.let { strings.get(R.string.plugin_capabilities_summary_surfaces, it) },
                plugin.externalSessionGroups.size.takeIf { it > 0 }?.let { strings.get(R.string.plugin_capabilities_summary_sessions, it) },
                plugin.modelProviders.size.takeIf { it > 0 }?.let { strings.get(R.string.plugin_capabilities_summary_providers, it) },
            )
            val summarySubtitle = summaryParts.takeIf { it.isNotEmpty() }
                ?.let { io.github.bytejuno.thetacore.plugin.formatCapabilitySummary(it) }
            PluginPackageHeading(
                title = strings.get(R.string.package_name_version, displayName, plugin.manifest.version),
                subtitle = summarySubtitle,
                icon = PluginIconSpec.code(plugin, preview = marketIcons[plugin.manifest.id]),
                trailing = {
                    SettingsStatusBadge(
                        label = strings.get(plugin.status),
                        positive = plugin.enabled && !plugin.pendingDelete,
                    )
                },
            )
            if (!displaySummary.isNullOrBlank()) {
                Text(
                    displaySummary,
                    style = MaterialTheme.typography.bodySmall.copy(lineHeightStyle = EditorialLineHeightStyle),
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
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
            plugin.embeddedHook?.let { hook ->
                SettingsStatusBadge(
                    label = io.github.bytejuno.thetacore.hook.hookStatusBadgeLabel(
                        strings = strings,
                        status = representativeHook,
                        enabled = representativeHook?.enabled ?: false,
                        publishedVersion = representativeHook?.publishedVersionCode ?: hook.version,
                    ),
                    positive = representativeHook?.state == io.github.bytejuno.thetacore.sdk.HookRuntimeState.ACTIVE,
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
            // Promote primary settings entry right below the status so it is one tap away.
            plugin.pages.forEach { page ->
                SettingsCardDivider(insetStart = 0.dp)
                val tokens = LocalThetaThemeTokens.current
                val source = remember { MutableInteractionSource() }
                Row(
                    Modifier.fillMaxWidth().heightIn(min = 48.dp)
                        .hyperPressScale(true, source)
                        .clickable(interactionSource = source, indication = if (tokens.hyper) null else LocalIndication.current) { onOpen(page) }
                        .padding(vertical = 4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                        Text(
                            page.title,
                            style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.Medium, lineHeightStyle = EditorialLineHeightStyle),
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        page.summary?.takeIf { it.isNotBlank() }?.let { summary ->
                            Text(
                                summary,
                                style = MaterialTheme.typography.bodySmall.copy(lineHeightStyle = EditorialLineHeightStyle),
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                    }
                    ThetaRowArrow()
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
            SettingsCardDivider(insetStart = 0.dp)
            var moreMenu by remember(plugin.manifest.id) { mutableStateOf(false) }
            Row(
                Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                ThetaTextButton(
                    onClick = { onToggle(plugin) },
                    modifier = Modifier.weight(1f, fill = false),
                    enabled = !plugin.busy && !plugin.pendingDelete,
                    contentColor = if (plugin.enabled) MaterialTheme.colorScheme.onSurfaceVariant else MaterialTheme.colorScheme.primary,
                ) {
                    Text(
                        strings.get(R.string.toggle_plugin, if (plugin.enabled) strings.get(R.string.disable) else strings.get(R.string.enable), displayName),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                Row(verticalAlignment = Alignment.CenterVertically) {
                    if (onOpenDetail != null) {
                        ThetaTextButton(onClick = { onOpenDetail(plugin) }) {
                            Text(strings.get(R.string.plugin_details_action))
                        }
                    }
                    Box {
                        ThetaIconButton(
                            onClick = { moreMenu = true },
                            enabled = !plugin.busy && !plugin.pendingDelete,
                        ) {
                            Icon(
                                painterResource(R.drawable.ic_session_more),
                                strings.get(R.string.plugin_more_actions, displayName),
                            )
                        }
                        ThetaDropdownMenu(
                            expanded = moreMenu,
                            onDismissRequest = { moreMenu = false },
                        ) {
                            if (plugin.canRollback) {
                                ThetaMenuItem(
                                    text = { Text(strings.get(R.string.rollback_plugin_named, displayName), maxLines = 2, overflow = TextOverflow.Ellipsis) },
                                    onClick = { moreMenu = false; onRollback(plugin) },
                                )
                            }
                            ThetaMenuItem(
                                text = {
                                    Text(
                                        strings.get(R.string.uninstall_plugin_named, displayName),
                                        color = MaterialTheme.colorScheme.error,
                                    )
                                },
                                onClick = { moreMenu = false; onUninstall(plugin) },
                            )
                        }
                    }
                }
            }
            plugin.updateObservation?.let { HostUpdateObservation(it) }
            if (plugin.entryCapacityExceeded) Text(strings.get(R.string.entry_capacity_notice))
        }
    }
}

@Composable
internal fun PluginPackageHeading(
    title: String,
    subtitle: String?,
    icon: PluginIconSpec,
    trailing: (@Composable () -> Unit)? = null,
) {
    Row(
        Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        PluginIcon(icon, framed = true)
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(
                title,
                style = MaterialTheme.typography.titleMedium.copy(
                    fontWeight = FontWeight.SemiBold,
                    lineHeightStyle = EditorialLineHeightStyle,
                ),
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
            if (!subtitle.isNullOrBlank()) {
                Text(
                    subtitle,
                    style = MaterialTheme.typography.labelSmall.copy(lineHeightStyle = EditorialLineHeightStyle),
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
        trailing?.invoke()
    }
}

@Composable
internal fun PluginCard(content: @Composable ColumnScope.() -> Unit) {
    val tokens = LocalThetaThemeTokens.current
    SettingsCard {
        Column(Modifier.padding(tokens.pageInset), verticalArrangement = Arrangement.spacedBy(tokens.smallGap), content = content)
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
