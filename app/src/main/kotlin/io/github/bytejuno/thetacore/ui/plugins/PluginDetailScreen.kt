package io.github.bytejuno.thetacore.ui.plugins

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import io.github.bytejuno.thetacore.HostEntryState
import io.github.bytejuno.thetacore.HostToolSelection
import io.github.bytejuno.thetacore.HostUpdateObservation
import io.github.bytejuno.thetacore.R
import io.github.bytejuno.thetacore.ThetaApplication
import io.github.bytejuno.thetacore.chat.AssistantPromptLimits
import io.github.bytejuno.thetacore.hook.HookHost
import io.github.bytejuno.thetacore.hook.hookStatusBadgeLabel
import io.github.bytejuno.thetacore.plugin.HostEnvironmentStatus
import io.github.bytejuno.thetacore.plugin.ManagedPlugin
import io.github.bytejuno.thetacore.plugin.PluginManager
import io.github.bytejuno.thetacore.plugin.market.MarketVersionEntry
import io.github.bytejuno.thetacore.sdk.HookRuntimeState
import io.github.bytejuno.thetacore.sdk.HookSlotStatus
import io.github.bytejuno.thetacore.sdk.SettingsPage
import io.github.bytejuno.thetacore.settings.LocalSettingsOverscrollCallback
import io.github.bytejuno.thetacore.settings.LocalSettingsTopBarPadding
import io.github.bytejuno.thetacore.settings.Md3SettingsShell
import io.github.bytejuno.thetacore.settings.MiuixSettingsShell
import io.github.bytejuno.thetacore.settings.SettingsBackSurface
import io.github.bytejuno.thetacore.settings.SettingsCardDivider
import io.github.bytejuno.thetacore.settings.SettingsCodeBlock
import io.github.bytejuno.thetacore.settings.SettingsReadingWidth
import io.github.bytejuno.thetacore.settings.SettingsSectionTitle
import io.github.bytejuno.thetacore.settings.SettingsStatusBadge
import io.github.bytejuno.thetacore.settings.UnclippedVerticalScroll
import io.github.bytejuno.thetacore.settings.settingsContentInset
import io.github.bytejuno.thetacore.ui.theme.LocalThetaThemeTokens
import io.github.bytejuno.thetacore.ui.theme.ThetaPrimaryButton
import io.github.bytejuno.thetacore.ui.theme.ThetaRowArrow
import io.github.bytejuno.thetacore.ui.theme.ThetaSecondaryButton
import io.github.bytejuno.thetacore.ui.theme.ThetaSwitch
import io.github.bytejuno.thetacore.ui.theme.ThetaTextButton
import io.github.bytejuno.thetacore.ui.theme.ThetaTextField
import io.github.bytejuno.thetacore.ui.theme.ThetaTonalButton
import io.github.bytejuno.thetacore.ui.theme.UiStyle
import io.github.bytejuno.thetacore.uiStrings
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.launch
import top.yukonga.miuix.kmp.utils.overScrollVertical
import top.yukonga.miuix.kmp.utils.scrollEndHaptic

import io.github.bytejuno.thetacore.plugin.formatSlashCommandLabel
import io.github.bytejuno.thetacore.plugin.pluginCapabilityOwnerKey
import io.github.bytejuno.thetacore.plugin.pluginCapabilityOwnerPrefix

/**
 * Secondary detail page for an installed code/hybrid plugin:
 * overview, settings pages, per-slot Hook controls & logs, fine-grained capability toggles, and environment.
 */
@Composable
internal fun PluginDetailScreen(
    manager: PluginManager,
    plugin: ManagedPlugin,
    hostEnvironment: HostEnvironmentStatus,
    hookStatuses: List<HookSlotStatus>,
    availableUpdate: MarketVersionEntry?,
    onBack: () -> Unit,
    onOpenAccessibility: () -> Unit,
    onToggle: (ManagedPlugin) -> Unit,
    onUninstall: (ManagedPlugin) -> Unit,
    onRollback: (ManagedPlugin) -> Unit,
    onTool: (HostToolSelection) -> Unit,
    onOpenPage: (SettingsPage) -> Unit,
    onPublishEmbeddedHook: (ManagedPlugin) -> Unit,
    onResetHookQuarantine: (String) -> Unit,
    onUpdatePlugin: (String, Long) -> Unit,
    marketIcons: Map<String, String> = emptyMap(),
    marketLocales: Map<String, Map<String, io.github.bytejuno.thetacore.plugin.market.LocalizedPluginText>> = emptyMap(),
) {
    val strings = uiStrings()
    val tokens = LocalThetaThemeTokens.current
    val context = LocalContext.current.applicationContext
    val scope = rememberCoroutineScope()
    val scrollState = rememberScrollState()
    var expandedHookLogs by remember { mutableStateOf<Set<String>>(emptySet()) }
    val displayName = remember(plugin.manifest, marketLocales, strings.locale) {
        io.github.bytejuno.thetacore.plugin.resolvePluginDisplayName(
            plugin.manifest.name, plugin.manifest.locales, marketLocales[plugin.manifest.id], strings.locale,
        )
    }
    val displaySummary = remember(plugin.manifest, marketLocales, strings.locale) {
        io.github.bytejuno.thetacore.plugin.resolvePluginDisplaySummary(
            plugin.manifest.summary, plugin.manifest.locales, marketLocales[plugin.manifest.id], strings.locale,
        )
    }

    val capabilities = manager.capabilities
    capabilities.revision // Subscribe to preference updates so switches recompute immediately.

    val innerBody: @Composable () -> Unit = {
        val sidePadding = settingsContentInset()
        Column(
            Modifier.fillMaxWidth()
                .padding(start = sidePadding, end = sidePadding, top = 10.dp, bottom = 24.dp),
            verticalArrangement = Arrangement.spacedBy(tokens.contentGap),
        ) {
                // 1. Overview
                SettingsSectionTitle(strings.get(R.string.plugin_detail_overview))
                PluginCard {
                    PluginPackageHeading(
                        title = strings.get(R.string.package_name_version, displayName, plugin.manifest.version),
                        subtitle = strings.get(
                            R.string.plugin_detail_meta,
                            plugin.manifest.version,
                            plugin.manifest.versionCode,
                            plugin.manifest.apiLevel,
                        ),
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
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    plugin.updateObservation?.let { HostUpdateObservation(it) }
                    if (availableUpdate != null) {
                        ThetaPrimaryButton(
                            enabled = !plugin.busy && !plugin.pendingDelete,
                            onClick = { onUpdatePlugin(plugin.manifest.id, availableUpdate.versionCode) },
                        ) {
                            Text(strings.get(R.string.plugin_update_to_version, availableUpdate.version))
                        }
                    }
                    SettingsCardDivider(insetStart = 0.dp)
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        ThetaTonalButton(
                            enabled = !plugin.busy && !plugin.pendingDelete,
                            onClick = { onToggle(plugin) },
                        ) {
                            Text(
                                strings.get(
                                    if (plugin.enabled) R.string.disable else R.string.enable,
                                ),
                            )
                        }
                        if (plugin.canRollback) {
                            ThetaSecondaryButton(
                                enabled = !plugin.busy && !plugin.pendingDelete,
                                onClick = { onRollback(plugin) },
                            ) {
                                Text(strings.get(R.string.rollback_plugin_named, displayName))
                            }
                        }
                        ThetaTextButton(
                            enabled = !plugin.busy && !plugin.pendingDelete,
                            contentColor = MaterialTheme.colorScheme.error,
                            onClick = { onUninstall(plugin) },
                        ) {
                            Text(strings.get(R.string.uninstall_plugin_named, displayName))
                        }
                    }
                }

                // 1.5 Assistant routing note
                val assistantSettings = remember(context) { (context as? ThetaApplication)?.assistantSettings }
                if (assistantSettings != null) {
                    val assistantConfig by assistantSettings.state.collectAsState()
                    val savedHint = assistantConfig.routingHint(plugin.manifest.id)
                    var hintDraft by remember(plugin.manifest.id, savedHint) { mutableStateOf(savedHint) }
                    var hintBusy by remember(plugin.manifest.id) { mutableStateOf(false) }
                    var hintSaved by remember(plugin.manifest.id) { mutableStateOf(false) }
                    var hintError by remember(plugin.manifest.id) { mutableStateOf(false) }
                    val hintDirty = hintDraft.trim() != savedHint.trim()
                    SettingsSectionTitle(strings.get(R.string.assistant_routing_hint_section))
                    PluginCard {
                        Text(
                            strings.get(R.string.assistant_routing_hint_desc),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        ThetaTextField(
                            value = hintDraft,
                            onValueChange = { next ->
                                if (next.length <= AssistantPromptLimits.MAX_ROUTING_HINT_CHARS) {
                                    hintDraft = next
                                    hintSaved = false
                                }
                            },
                            modifier = Modifier.fillMaxWidth(),
                            enabled = !hintBusy && !plugin.pendingDelete,
                            minLines = 2,
                            maxLines = 4,
                            label = { Text(strings.get(R.string.assistant_routing_hint_label)) },
                            placeholder = { Text(strings.get(R.string.assistant_routing_hint_plugin_placeholder)) },
                        )
                        Row(
                            Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween,
                        ) {
                            Text(
                                strings.get(
                                    R.string.assistant_default_prompt_count,
                                    hintDraft.length,
                                    AssistantPromptLimits.MAX_ROUTING_HINT_CHARS,
                                ),
                                style = MaterialTheme.typography.labelMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                if (hintDraft.isNotEmpty() || savedHint.isNotEmpty()) {
                                    ThetaTextButton(
                                        enabled = !hintBusy && !plugin.pendingDelete,
                                        onClick = {
                                            hintDraft = String()
                                            scope.launch {
                                                hintBusy = true; hintError = false; hintSaved = false
                                                try {
                                                    assistantSettings.removeRoutingHint(plugin.manifest.id)
                                                    hintSaved = true
                                                } catch (c: CancellationException) { throw c }
                                                catch (_: Exception) { hintError = true }
                                                finally { hintBusy = false }
                                            }
                                        },
                                    ) { Text(strings.get(R.string.assistant_routing_hint_clear)) }
                                }
                                ThetaTonalButton(
                                    enabled = !hintBusy && hintDirty && !plugin.pendingDelete,
                                    onClick = {
                                        scope.launch {
                                            hintBusy = true; hintError = false; hintSaved = false
                                            try {
                                                assistantSettings.setRoutingHint(plugin.manifest.id, hintDraft)
                                                hintSaved = true
                                            } catch (c: CancellationException) { throw c }
                                            catch (_: Exception) { hintError = true }
                                            finally { hintBusy = false }
                                        }
                                    },
                                ) { Text(strings.get(R.string.assistant_routing_hint_save)) }
                            }
                        }
                        if (hintSaved && !hintDirty) {
                            Text(
                                strings.get(R.string.assistant_routing_hint_saved),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.primary,
                            )
                        }
                        if (hintError) {
                            Text(
                                strings.get(R.string.assistant_default_prompt_save_failed),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.error,
                            )
                        }
                    }
                }

                // 2. Settings pages
                if (plugin.pages.isNotEmpty()) {
                    SettingsSectionTitle(strings.get(R.string.plugin_detail_settings_pages))
                    PluginCard {
                        plugin.pages.forEachIndexed { idx, page ->
                            if (idx > 0) SettingsCardDivider(insetStart = 0.dp)
                            Row(
                                Modifier.fillMaxWidth().heightIn(min = 48.dp)
                                    .clickable { onOpenPage(page) }
                                    .padding(vertical = tokens.smallGap),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                            ) {
                                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                                    Text(page.title, style = MaterialTheme.typography.titleSmall)
                                    page.summary?.takeIf { it.isNotBlank() }?.let { summary ->
                                        Text(
                                            summary,
                                            style = MaterialTheme.typography.bodySmall,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        )
                                    }
                                }
                                ThetaRowArrow()
                            }
                        }
                    }
                }

                // 3. Embedded Hook slots & diagnostics
                plugin.embeddedHook?.let { hook ->
                    val slotByTarget = hookStatuses.filter { it.id == hook.id }.associateBy { it.target }
                    SettingsSectionTitle(strings.get(R.string.plugin_detail_hook_slots))
                    PluginCard {
                        Text(
                            strings.get(
                                R.string.plugin_embedded_hook_metadata,
                                hook.id,
                                hook.version,
                                hook.displayTargets,
                                hook.displayScopes,
                            ),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        hook.targets.forEach { target ->
                            val slotStatus = slotByTarget[target]
                            val badgeLabel = hookStatusBadgeLabel(
                                strings = strings,
                                status = slotStatus,
                                enabled = slotStatus?.enabled ?: false,
                                publishedVersion = slotStatus?.publishedVersionCode ?: hook.version,
                            )
                            val positive = slotStatus?.enabled == true && slotStatus.state == HookRuntimeState.ACTIVE
                            val logs = slotStatus?.diagnosticLogs.orEmpty()
                            val logsOpen = target in expandedHookLogs
                            SettingsCardDivider(insetStart = 0.dp)
                            Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                Row(
                                    Modifier.fillMaxWidth(),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                                ) {
                                    Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                        Text(target, style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.Medium)
                                        SettingsStatusBadge(badgeLabel, positive = positive)
                                    }
                                    if (slotStatus != null) {
                                        ThetaSwitch(
                                            checked = slotStatus.enabled,
                                            onCheckedChange = { enable ->
                                                val action = HookHost.beginAction()
                                                scope.launch(start = CoroutineStart.UNDISPATCHED) {
                                                    HookHost.runAction(action) {
                                                        if (enable) HookHost.enableTarget(context, target, action)
                                                        else HookHost.disableTarget(context, target, action)
                                                    }
                                                }
                                            },
                                        )
                                    }
                                }
                                slotStatus?.lastError?.takeIf { it.isNotBlank() }?.let { err ->
                                    Text(err, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
                                }
                                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                    if (slotStatus?.state in setOf(
                                            HookRuntimeState.QUARANTINED,
                                            HookRuntimeState.CIRCUIT_OPEN,
                                            HookRuntimeState.ERROR,
                                        )
                                    ) {
                                        ThetaSecondaryButton(onClick = { onResetHookQuarantine(target) }) {
                                            Text(strings.get(R.string.hook_reset_quarantine))
                                        }
                                    }
                                    if (logs.isNotEmpty()) {
                                        ThetaTextButton(onClick = {
                                            expandedHookLogs = if (logsOpen) expandedHookLogs - target else expandedHookLogs + target
                                        }) {
                                            Text(strings.get(R.string.hook_runtime_logs_title, logs.size))
                                        }
                                    }
                                }
                                if (logsOpen) {
                                    SettingsCodeBlock(text = io.github.bytejuno.thetacore.plugin.joinDiagnosticsLines(logs))
                                }
                            }
                        }
                        SettingsCardDivider(insetStart = 0.dp)
                        FlowRow(
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            ThetaPrimaryButton(
                                enabled = !plugin.busy && !plugin.pendingDelete,
                                onClick = { onPublishEmbeddedHook(plugin) },
                            ) {
                                Text(
                                    strings.get(
                                        if (slotByTarget.isEmpty()) R.string.plugin_embedded_hook_publish_action
                                        else R.string.plugin_embedded_hook_update_action,
                                    ),
                                )
                            }
                            ThetaSecondaryButton(
                                onClick = {
                                    scope.launch { runCatching { HookHost.refreshRuntimeStatus(context) } }
                                },
                            ) {
                                Text(strings.get(R.string.hook_refresh_status))
                            }
                        }
                    }
                }

                // 4. Capabilities & Fine-Grained Controls
                val toolPairs = if (plugin.registeredTools.size == plugin.tools.size) {
                    plugin.registeredTools
                } else plugin.tools.mapIndexed { idx, t -> strings.get(R.string.plugin_detail_tool_fallback, idx + 1) to t }
                val hookPairs = plugin.registeredAgentHooks
                val cmdPairs = plugin.registeredSlashCommands
                val surfacePairs = plugin.registeredChatSurfaces
                val otherProviders = plugin.modelProviders.size
                val otherSubagents = plugin.subagentTemplates.size
                val otherSessions = plugin.externalSessionGroups.size
                val otherComposer = plugin.composerActions.size
                val otherRenderers = plugin.messagePartRenderers.size
                val otherEntries = plugin.entries.size
                val hasAny = toolPairs.isNotEmpty() || hookPairs.isNotEmpty() || cmdPairs.isNotEmpty() ||
                    surfacePairs.isNotEmpty() || otherProviders > 0 || otherSubagents > 0 ||
                    otherSessions > 0 || otherComposer > 0 || otherRenderers > 0 || otherEntries > 0

                SettingsSectionTitle(strings.get(R.string.plugin_detail_capabilities))
                PluginCard {
                    if (!hasAny) {
                        Text(
                            strings.get(R.string.plugin_detail_no_capabilities),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    if (toolPairs.isNotEmpty()) {
                        Text(strings.get(R.string.plugin_detail_tools), style = MaterialTheme.typography.titleSmall)
                        toolPairs.forEachIndexed { idx, (toolId, tool) ->
                            val enabled = capabilities.isToolEnabled(plugin.manifest.id, toolId)
                            Row(
                                Modifier.fillMaxWidth().heightIn(min = 48.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                            ) {
                                Text(toolId, Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium)
                                ThetaTextButton(
                                    enabled = !plugin.busy && !plugin.pendingDelete,
                                    onClick = { onTool(HostToolSelection(plugin.manifest.id, idx, tool)) },
                                ) {
                                    Text(strings.get(R.string.plugin_detail_test_tool))
                                }
                                ThetaSwitch(
                                    checked = enabled,
                                    onCheckedChange = { manager.setPluginToolEnabled(plugin.manifest.id, toolId, it) },
                                )
                            }
                        }
                    }
                    if (hookPairs.isNotEmpty()) {
                        if (toolPairs.isNotEmpty()) SettingsCardDivider(insetStart = 0.dp)
                        Text(strings.get(R.string.plugin_detail_agent_hooks), style = MaterialTheme.typography.titleSmall)
                        hookPairs.forEach { (hookId, _) ->
                            val enabled = capabilities.isAgentHookEnabled(plugin.manifest.id, hookId)
                            Row(
                                Modifier.fillMaxWidth().heightIn(min = 48.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                            ) {
                                Text(hookId, Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium)
                                ThetaSwitch(
                                    checked = enabled,
                                    onCheckedChange = { capabilities.setAgentHookEnabled(plugin.manifest.id, hookId, it) },
                                )
                            }
                        }
                    }
                    if (cmdPairs.isNotEmpty()) {
                        if (toolPairs.isNotEmpty() || hookPairs.isNotEmpty()) SettingsCardDivider(insetStart = 0.dp)
                        Text(strings.get(R.string.plugin_detail_slash_commands), style = MaterialTheme.typography.titleSmall)
                        cmdPairs.forEach { (cmdId, cmd) ->
                            val enabled = capabilities.isSlashCommandEnabled(plugin.manifest.id, cmdId)
                            val ownerKey = pluginCapabilityOwnerKey(plugin.manifest.id, cmdId)
                            val cmdName = runCatching { cmd.name }.getOrDefault(cmdId)
                            val isPreferred = capabilities.preferredSlashCommandOwner(cmdName) == ownerKey
                            val hasConflict = manager.plugins.sumOf { p ->
                                p.registeredSlashCommands.count { (_, c) -> runCatching { c.name }.getOrNull() == cmdName }
                            } > 1
                            Row(
                                Modifier.fillMaxWidth().heightIn(min = 48.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                            ) {
                                Text(formatSlashCommandLabel(cmdName), Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium)
                                if (hasConflict) {
                                    ThetaTextButton(
                                        onClick = {
                                            capabilities.setPreferredSlashCommandOwner(cmdName, if (isPreferred) null else ownerKey)
                                        },
                                    ) {
                                        Text(
                                            strings.get(
                                                if (isPreferred) R.string.plugin_detail_is_default
                                                else R.string.plugin_detail_set_default,
                                            ),
                                        )
                                    }
                                }
                                ThetaSwitch(
                                    checked = enabled,
                                    onCheckedChange = { capabilities.setSlashCommandEnabled(plugin.manifest.id, cmdId, it) },
                                )
                            }
                        }
                    }
                    if (surfacePairs.isNotEmpty()) {
                        if (toolPairs.isNotEmpty() || hookPairs.isNotEmpty() || cmdPairs.isNotEmpty()) {
                            SettingsCardDivider(insetStart = 0.dp)
                        }
                        Text(strings.get(R.string.plugin_detail_chat_surfaces), style = MaterialTheme.typography.titleSmall)
                        val preferredSurface = capabilities.preferredChatSurfaceKey()
                        surfacePairs.forEach { (surfaceId, surface) ->
                            val surfaceKey = pluginCapabilityOwnerKey(plugin.manifest.id, surfaceId)
                            val isPreferred = preferredSurface == surfaceKey
                            Row(
                                Modifier.fillMaxWidth().heightIn(min = 48.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                            ) {
                                Text(
                                    runCatching { surface.displayName }.getOrDefault(surfaceId),
                                    Modifier.weight(1f),
                                    style = MaterialTheme.typography.bodyMedium,
                                )
                                ThetaSecondaryButton(
                                    onClick = {
                                        capabilities.setPreferredChatSurfaceKey(if (isPreferred) null else surfaceKey)
                                    },
                                ) {
                                    Text(
                                        strings.get(
                                            if (isPreferred) R.string.plugin_detail_is_default
                                            else R.string.plugin_detail_set_default,
                                        ),
                                    )
                                }
                            }
                        }
                        if (preferredSurface != null && preferredSurface.startsWith(pluginCapabilityOwnerPrefix(plugin.manifest.id))) {
                            ThetaTextButton(onClick = { capabilities.setPreferredChatSurfaceKey(null) }) {
                                Text(strings.get(R.string.plugin_detail_auto_priority))
                            }
                        }
                    }
                    val counts = listOfNotNull(
                        otherProviders.takeIf { it > 0 }?.let { strings.get(R.string.plugin_detail_providers_count, it) },
                        otherSubagents.takeIf { it > 0 }?.let { strings.get(R.string.plugin_detail_subagents_count, it) },
                        otherSessions.takeIf { it > 0 }?.let { strings.get(R.string.plugin_detail_sessions_count, it) },
                        otherComposer.takeIf { it > 0 }?.let { strings.get(R.string.plugin_detail_composer_count, it) },
                        otherRenderers.takeIf { it > 0 }?.let { strings.get(R.string.plugin_detail_renderers_count, it) },
                        otherEntries.takeIf { it > 0 }?.let { strings.get(R.string.plugin_detail_entries_count, it) },
                    )
                    if (counts.isNotEmpty()) {
                        SettingsCardDivider(insetStart = 0.dp)
                        Text(strings.get(R.string.plugin_detail_other_capabilities), style = MaterialTheme.typography.titleSmall)
                        FlowRow(
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalArrangement = Arrangement.spacedBy(6.dp),
                        ) {
                            counts.forEach { PluginBadge(it) }
                        }
                    }
                    if (plugin.entryCapacityExceeded) {
                        Text(strings.get(R.string.entry_capacity_notice), style = MaterialTheme.typography.bodySmall)
                    }
                    plugin.entries.forEachIndexed { idx, entry -> HostEntryState(entry, idx) }
                }

                // 5. Environment & requirements
                SettingsSectionTitle(strings.get(R.string.plugin_detail_environment))
                PluginCard {
                    PluginManifestEnvironmentSummary(
                        manifest = plugin.manifest,
                        environment = hostEnvironment,
                        onOpenAccessibility = onOpenAccessibility,
                        showAdvisoryNotice = true,
                    )
                }
        }
    }

    SettingsBackSurface(onBack = onBack) {
        when (tokens.uiStyle) {
            UiStyle.HYPER -> MiuixSettingsShell(
                title = displayName,
                subtitle = plugin.manifest.id,
                onBack = onBack,
                contentUnderTopBar = true,
            ) {
                val topPadding = LocalSettingsTopBarPadding.current.calculateTopPadding()
                val onOverscroll = LocalSettingsOverscrollCallback.current
                Box(Modifier.fillMaxSize().scrollEndHaptic().overScrollVertical(onOffsetChanged = { onOverscroll?.invoke(it) })) {
                    UnclippedVerticalScroll(Modifier.fillMaxSize().padding(top = topPadding)) {
                        innerBody()
                    }
                }
            }
            UiStyle.MATERIAL3 -> Md3SettingsShell(
                title = displayName,
                subtitle = plugin.manifest.id,
                onBack = onBack,
                scroll = scrollState,
            ) {
                Column(Modifier.fillMaxSize().verticalScroll(scrollState)) {
                    innerBody()
                }
            }
        }
    }
}
