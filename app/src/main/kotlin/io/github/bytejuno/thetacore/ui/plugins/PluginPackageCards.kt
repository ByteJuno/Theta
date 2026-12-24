package io.github.bytejuno.thetacore.ui.plugins

import androidx.compose.foundation.LocalIndication
import androidx.compose.foundation.interaction.MutableInteractionSource
import io.github.bytejuno.thetacore.ui.theme.hyperPressScale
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
import io.github.bytejuno.thetacore.ui.theme.LocalThetaThemeTokens
import io.github.bytejuno.thetacore.ui.theme.ThetaDropdownMenu
import io.github.bytejuno.thetacore.ui.theme.ThetaSecondaryButton
import io.github.bytejuno.thetacore.ui.theme.WithSafeSquircle
import io.github.bytejuno.thetacore.ui.theme.disabledContentColor
import top.yukonga.miuix.kmp.squircle.squircleSurface

@Composable
internal fun DataPackages(
    dataInventory: List<ManagedDataRecord>, dataRecoveryBlocked: Boolean,
    onToggleData: (ManagedDataRecord) -> Unit, onUninstallData: (ManagedDataRecord) -> Unit,
    onOpenData: (ManagedPluginData) -> Unit,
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
            PluginPackageHeading(
                manifest?.let { strings.get(R.string.package_name_version, it.name, it.version) }
                    ?: strings.get(R.string.recorded_version, plugin.id, plugin.state.version),
                plugin.id,
            )
            if (manifest != null) {
                Text(strings.get(
                    R.string.package_capabilities,
                    manifest.provides.takeIf { it.isNotEmpty() }?.joinToString() ?: strings.get(R.string.none),
                    manifest.declares.takeIf { it.isNotEmpty() }?.joinToString() ?: strings.get(R.string.none),
                ), style = MaterialTheme.typography.bodySmall, color = colors.onSurfaceVariant)
                PluginBadge(strings.get(R.string.plugin_env_none_required))
            }
            PluginBadge(strings.get(plugin.status))
            if (manifest == null) Text(strings.get(R.string.recorded_digest, plugin.state.sha256),
                style = MaterialTheme.typography.bodySmall, color = colors.onSurfaceVariant)
            SettingsCardDivider(insetStart = 0.dp)
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                TextButton(enabled = !plugin.state.pendingDelete && (plugin.state.enabled || (!dataRecoveryBlocked && plugin.canEnable)),
                    colors = ButtonDefaults.textButtonColors(disabledContentColor = colors.disabledContentColor),
                    onClick = { onToggleData(plugin) }) {
                    Text(if (plugin.state.enabled) strings.get(R.string.disable_data) else strings.get(R.string.enable_data))
                }
                TextButton(onClick = { onUninstallData(plugin) }, colors = ButtonDefaults.textButtonColors(contentColor = colors.error)) {
                    Text(if (plugin.state.pendingDelete) strings.get(R.string.retry_data_uninstall) else strings.get(R.string.uninstall_data))
                }
            }
            plugin.page?.takeIf { it.active }?.let { page ->
                TextButton(onClick = { onOpenData(page) }) { Text(strings.get(R.string.view_data_content)) }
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
) {
    val strings = uiStrings()
    SettingsSectionTitle(strings.get(R.string.code_packages))
    val actionColors = ButtonDefaults.textButtonColors(disabledContentColor = MaterialTheme.colorScheme.disabledContentColor)
    val statusesById = remember(hookStatuses) { hookStatuses.groupBy { it.id } }
    if (plugins.isEmpty()) {
        SettingsEmptyStateCard(R.drawable.ic_drawer_plugins, strings.get(R.string.no_plugins),
            strings.get(R.string.plugin_empty_code_hint))
    }
    plugins.forEach { plugin ->
        PluginCard {
            PluginPackageHeading(strings.get(R.string.package_name_version, plugin.manifest.name, plugin.manifest.version), plugin.manifest.id)
            PluginManifestEnvironmentSummary(
                manifest = plugin.manifest,
                environment = hostEnvironment,
                onOpenAccessibility = onOpenAccessibility,
                showAdvisoryNotice = false,
            )
            PluginBadge(strings.get(plugin.status))
            plugin.embeddedHook?.let { hook ->
                val slotStatuses = statusesById[hook.id].orEmpty()
                val unhealthyStates = setOf(
                    io.github.bytejuno.thetacore.sdk.HookRuntimeState.QUARANTINED,
                    io.github.bytejuno.thetacore.sdk.HookRuntimeState.CIRCUIT_OPEN,
                    io.github.bytejuno.thetacore.sdk.HookRuntimeState.ERROR,
                )
                val hookStatus = slotStatuses.firstOrNull { it.state in unhealthyStates }
                    ?: slotStatuses.firstOrNull { it.state == io.github.bytejuno.thetacore.sdk.HookRuntimeState.SCOPE_MISSING }
                    ?: slotStatuses.firstOrNull { it.state == io.github.bytejuno.thetacore.sdk.HookRuntimeState.PENDING_RESTART }
                    ?: slotStatuses.firstOrNull { it.state == io.github.bytejuno.thetacore.sdk.HookRuntimeState.ACTIVE }
                    ?: slotStatuses.firstOrNull()
                val hookLabel = io.github.bytejuno.thetacore.hook.hookStatusBadgeLabel(
                    strings = strings,
                    status = hookStatus,
                    enabled = hookStatus?.enabled ?: false,
                    publishedVersion = hookStatus?.publishedVersionCode ?: hook.version,
                )
                val scopeName = hook.displayScopes
                SettingsCardDivider(insetStart = 0.dp)
                Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Row(
                        Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            strings.get(R.string.plugin_embedded_hook_section),
                            Modifier.weight(1f),
                            style = MaterialTheme.typography.titleSmall,
                        )
                        PluginBadge(hookLabel)
                    }
                    Text(
                        strings.get(R.string.plugin_embedded_hook_metadata, hook.id, hook.version, hook.displayTargets, scopeName),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    if (slotStatuses.size > 1) {
                        slotStatuses.forEach { slot ->
                            Row(
                                Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Text(
                                    slot.target,
                                    Modifier.weight(1f),
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                                PluginBadge(
                                    io.github.bytejuno.thetacore.hook.hookStatusBadgeLabel(
                                        strings = strings,
                                        status = slot,
                                        enabled = slot.enabled,
                                        publishedVersion = slot.publishedVersionCode,
                                    ),
                                )
                            }
                        }
                    }
                    hookStatus?.lastError?.takeIf { it.isNotBlank() }?.let { err ->
                        Text(err, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
                    }
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        ThetaSecondaryButton(
                            enabled = !plugin.busy && !plugin.pendingDelete,
                            onClick = { onPublishEmbeddedHook(plugin) },
                        ) {
                            Text(
                                strings.get(
                                    if (slotStatuses.isEmpty()) R.string.plugin_embedded_hook_publish_action
                                    else R.string.plugin_embedded_hook_update_action,
                                ),
                            )
                        }
                        if (hookStatus != null && hookStatus.state in unhealthyStates) {
                            ThetaSecondaryButton(
                                enabled = !plugin.busy && !plugin.pendingDelete,
                                onClick = { onResetHookQuarantine(hookStatus.target) },
                            ) {
                                Text(strings.get(R.string.hook_reset_quarantine))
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
                TextButton(
                    onClick = { onToggle(plugin) },
                    modifier = Modifier.weight(1f, fill = false),
                    colors = actionColors,
                    enabled = !plugin.busy && !plugin.pendingDelete,
                ) { Text(strings.get(R.string.toggle_plugin, if (plugin.enabled) strings.get(R.string.disable) else strings.get(R.string.enable), plugin.manifest.name), maxLines = 2, overflow = TextOverflow.Ellipsis) }
                Box {
                    IconButton(
                        onClick = { moreMenu = true },
                        enabled = !plugin.busy && !plugin.pendingDelete,
                    ) {
                        Icon(
                            painterResource(R.drawable.ic_session_more),
                            strings.get(R.string.plugin_more_actions, plugin.manifest.name),
                        )
                    }
                    ThetaDropdownMenu(
                        expanded = moreMenu,
                        onDismissRequest = { moreMenu = false },
                    ) {
                        if (plugin.canRollback) {
                            DropdownMenuItem(
                                text = { Text(strings.get(R.string.rollback_plugin_named, plugin.manifest.name), maxLines = 2, overflow = TextOverflow.Ellipsis) },
                                onClick = { moreMenu = false; onRollback(plugin) },
                            )
                        }
                        DropdownMenuItem(
                            text = {
                                Text(
                                    strings.get(R.string.uninstall_plugin_named, plugin.manifest.name),
                                    color = MaterialTheme.colorScheme.error,
                                )
                            },
                            onClick = { moreMenu = false; onUninstall(plugin) },
                        )
                    }
                }
            }
            plugin.updateObservation?.let { HostUpdateObservation(it) }
            if (plugin.entryCapacityExceeded) Text(strings.get(R.string.entry_capacity_notice))
            val entries = plugin.entries
            if (entries.isNotEmpty()) Text(strings.get(R.string.entry_backend_notice))
            entries.forEachIndexed { index, entry -> HostEntryState(entry, index) }
            val registered = plugin.registeredTools
            val toolPairs = if (registered.size == plugin.tools.size) registered else plugin.tools.map { "" to it }
            var toolsExpanded by remember(plugin.manifest.id) { mutableStateOf(false) }
            if (toolPairs.size > 1) {
                TextButton(onClick = { toolsExpanded = !toolsExpanded }) {
                    Text(strings.get(if (toolsExpanded) R.string.plugin_hide_tools else R.string.plugin_show_tools, toolPairs.size))
                }
            }
            if (toolPairs.size == 1 || (toolPairs.isNotEmpty() && toolsExpanded)) {
                FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    toolPairs.forEachIndexed { index, (toolId, tool) ->
                        // Never call Tool.id/spec (or any plugin getter) on Main; toolId is captured by the host during registration.
                        val label = toolId.takeIf { it.isNotBlank() } ?: strings.get(R.string.invoke_tool, index + 1)
                        ThetaSecondaryButton(
                            enabled = !plugin.busy && !plugin.pendingDelete,
                            onClick = { onTool(HostToolSelection(plugin.manifest.id, index, tool)) },
                        ) {
                            Text(label)
                        }
                    }
                }
            }
            plugin.pages.forEach { page ->
                SettingsCardDivider(insetStart = 0.dp)
                val tokens = LocalThetaThemeTokens.current
                val source = remember { MutableInteractionSource() }
                Row(Modifier.fillMaxWidth().heightIn(min = 48.dp).hyperPressScale(true, source)
                    .clickable(interactionSource = source, indication = if (tokens.hyper) null else LocalIndication.current) { onOpen(page) }
                    .padding(vertical = tokens.contentGap),
                    verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(page.title, Modifier.weight(1f), style = MaterialTheme.typography.titleMedium)
                    Icon(painterResource(R.drawable.ic_settings_chevron), null, Modifier.size(20.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
        }
    }
}

@Composable
internal fun PluginPackageHeading(title: String, subtitle: String) {
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(2.dp)) {
        Text(title, style = MaterialTheme.typography.titleMedium, maxLines = 2, overflow = TextOverflow.Ellipsis)
        Text(subtitle, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
            maxLines = 1, overflow = TextOverflow.Ellipsis)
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
            Box(Modifier.squircleSurface(color = bg, cornerRadius = 8.dp)) {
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
