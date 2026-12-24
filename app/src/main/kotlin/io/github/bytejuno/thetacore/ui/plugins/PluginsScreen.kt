package io.github.bytejuno.thetacore.ui.plugins

import androidx.compose.foundation.LocalIndication
import androidx.compose.foundation.interaction.MutableInteractionSource
import io.github.bytejuno.thetacore.ui.theme.hyperPressScale
import top.yukonga.miuix.kmp.squircle.squircleSurface
import io.github.bytejuno.thetacore.ui.theme.WithSafeSquircle
import io.github.bytejuno.thetacore.ui.theme.ThetaSelectionFade
import io.github.bytejuno.thetacore.ui.theme.ThetaExpandable
import io.github.bytejuno.thetacore.ui.theme.ThetaExpandChevron
import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.activity.compose.BackHandler
import androidx.compose.ui.zIndex
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.draw.shadow
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import io.github.bytejuno.thetacore.*
import io.github.bytejuno.thetacore.R
import io.github.bytejuno.thetacore.plugin.*
import io.github.bytejuno.thetacore.sdk.SettingsPage
import dev.chrisbanes.haze.hazeSource
import io.github.bytejuno.thetacore.settings.LocalMiuixHazeState
import io.github.bytejuno.thetacore.settings.SettingsCardDivider
import io.github.bytejuno.thetacore.settings.SettingsStatusBadge
import io.github.bytejuno.thetacore.ui.theme.LocalThetaThemeTokens
import io.github.bytejuno.thetacore.ui.theme.ThetaSegmentedTabs
import io.github.bytejuno.thetacore.ui.theme.disabledContentColor

/** Host-owned presentation only. Import, recovery, admission and confirmations stay in the host. */
@Composable
internal fun PluginsScreen(
    manager: PluginManager, onMarketStage: (String, Long) -> Unit,
    plugins: List<ManagedPlugin>, dataInventory: List<ManagedDataRecord>,
    failures: List<String>, rejectedIds: List<String>,
    restorePolicy: PluginRestorePolicy, resumeRequested: Boolean,
    error: UiText?, recovery: Boolean, staging: Boolean, dataRecoveryBlocked: Boolean,
    hostEnvironment: HostEnvironmentStatus,
    onBack: () -> Unit, onResume: () -> Unit,
    onRefreshEnvironment: () -> Unit, onOpenAccessibility: () -> Unit,
    onTool: (HostToolSelection) -> Unit, onCancelReading: () -> Unit, onRetryCleanup: () -> Unit,
    onOpen: (SettingsPage) -> Unit, onPick: () -> Unit, onPickData: () -> Unit,
    onOpenData: (ManagedPluginData) -> Unit, onToggleData: (ManagedDataRecord) -> Unit,
    onUninstallData: (ManagedDataRecord) -> Unit, onToggle: (ManagedPlugin) -> Unit,
    onUninstall: (ManagedPlugin) -> Unit, onRollback: (ManagedPlugin) -> Unit,
    onRemoveRejected: (String) -> Unit,
    onReenableHook: (String) -> Unit = {},
    onReenableScript: (String) -> Unit = {},
    onPublishEmbeddedHook: (ManagedPlugin) -> Unit = {},
    onResetHookQuarantine: (String) -> Unit = {},
    scrollState: ScrollState = rememberScrollState(),
    initialFilter: PluginFilter = PluginFilter.ALL,
) {
    val strings = uiStrings()
    val tokens = LocalThetaThemeTokens.current
    val colors = MaterialTheme.colorScheme
    // A new route starts on the caller's requested filter (All by default, Data from Persona & Skills).
    var discovering by rememberSaveable { mutableStateOf(false) }
    var filter by rememberSaveable(initialFilter) { mutableStateOf(initialFilter) }
    var environmentExpanded by rememberSaveable { mutableStateOf(false) }
    var hookExpanded by rememberSaveable { mutableStateOf(false) }
    var importing by rememberSaveable { mutableStateOf(false) }
    val shellContent: @Composable ColumnScope.(Modifier) -> Unit = { scrollModifier ->
        val context = androidx.compose.ui.platform.LocalContext.current.applicationContext
        val scriptRuntime = remember(context) { io.github.bytejuno.thetacore.plugin.script.ScriptRuntime.get(context) }
        val scriptEntries by scriptRuntime.manager.entries.collectAsState()
        val publishedHooks by io.github.bytejuno.thetacore.hook.HookHost.publishedHooks.collectAsState()
        val hookStatuses by io.github.bytejuno.thetacore.hook.HookHost.hookStatuses.collectAsState()
        LaunchedEffect(context) {
            kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                io.github.bytejuno.thetacore.hook.HookHost.loadRegistry(context)
            }
            runCatching { io.github.bytejuno.thetacore.hook.HookHost.refreshRuntimeStatus(context) }
        }
        val inventory = marketInventory(plugins, dataInventory, dataRecoveryBlocked, publishedHooks, scriptEntries)
        val notices = marketNotices(manager, inventory)
        val reenable: (MarketInventoryItem) -> Unit = { item ->
            when (item.type) {
                io.github.bytejuno.thetacore.plugin.market.MarketPluginType.CODE ->
                    plugins.find { it.manifest.id == item.id && !it.enabled }?.let(onToggle)
                io.github.bytejuno.thetacore.plugin.market.MarketPluginType.DATA ->
                    dataInventory.find { it.id == item.id && !it.state.enabled }?.let(onToggleData)
                io.github.bytejuno.thetacore.plugin.market.MarketPluginType.HOOK ->
                    onReenableHook(item.id)
                io.github.bytejuno.thetacore.plugin.market.MarketPluginType.SCRIPT ->
                    onReenableScript(item.id)
            }
        }
        Box(Modifier.weight(1f).fillMaxWidth()) {
            ThetaSelectionFade(discovering to filter, Modifier.fillMaxSize()) {
                if (discovering) {
                    Column(Modifier.fillMaxSize()) {
                        MarketDiscoverRoute(manager.market, inventory, notices, reenable, staging, dataRecoveryBlocked,
                            error, onMarketStage, onCancelReading)
                    }
                } else {
                    // Exactly one vertical scroll owner; filters wrap instead of creating a second scroll node.
                    val hazeState = LocalMiuixHazeState.current
                    Column(Modifier.fillMaxSize().then(scrollModifier).verticalScroll(scrollState)) {
                    Column(Modifier.fillMaxWidth()
                        .then(if (hazeState != null) Modifier.hazeSource(hazeState) else Modifier)
                        .padding(horizontal = tokens.pageInset, vertical = 10.dp),
                        verticalArrangement = Arrangement.spacedBy(tokens.contentGap)) {
                        MarketNotices(notices, reenable)
                        PluginRecoveryBanner(restorePolicy, recovery, resumeRequested, onResume)
                        if (dataRecoveryBlocked) Text(strings.get(R.string.data_recovery_notice), style = MaterialTheme.typography.bodySmall, color = colors.onSurfaceVariant)
                        error?.let { Text(strings.get(it), color = colors.error, style = MaterialTheme.typography.bodySmall) }
                        if (failures.isNotEmpty()) {
                            LaunchedEffect(failures.toList()) { failures.forEach(::logUiDiagnostic) }
                            Text(strings.get(R.string.plugin_diagnostics_failed, failures.size), color = colors.error, style = MaterialTheme.typography.bodySmall)
                        }
                        // Safety recovery controls are not hidden by a presentation filter.
                        rejectedIds.forEach { id ->
                            TextButton(onClick = { onRemoveRejected(id) }) { Text(strings.get(R.string.rejected_uninstall, id)) }
                        }
                        FlowRow(
                            Modifier.selectableGroup(),
                            horizontalArrangement = Arrangement.spacedBy(tokens.smallGap),
                            verticalArrangement = Arrangement.spacedBy(tokens.smallGap),
                        ) {
                            PluginFilter.entries.forEach { item ->
                                val selected = filter == item
                                PluginFilterItem(selected, strings.get(item.label)) { filter = item }
                            }
                        }
                        val codeFirst = filter == PluginFilter.ALL && plugins.isNotEmpty() && dataInventory.isEmpty()
                        if (codeFirst) {
                            if (filter.code) CodePackages(plugins, hostEnvironment, onOpenAccessibility, onToggle, onUninstall,
                                onRollback, onTool, onOpen, hookStatuses, onPublishEmbeddedHook, onResetHookQuarantine)
                            if (filter.data) DataPackages(dataInventory, dataRecoveryBlocked, onToggleData, onUninstallData, onOpenData)
                        } else {
                            if (filter.data) DataPackages(dataInventory, dataRecoveryBlocked, onToggleData, onUninstallData, onOpenData)
                            if (filter.code) CodePackages(plugins, hostEnvironment, onOpenAccessibility, onToggle, onUninstall,
                                onRollback, onTool, onOpen, hookStatuses, onPublishEmbeddedHook, onResetHookQuarantine)
                        }
                        if (filter.code) {
                            ScriptPluginsSection(
                                entries = scriptEntries,
                                onToggle = { entry ->
                                    if (entry.isZipPackage) scriptRuntime.manager.setPackageEnabled(entry.id, !entry.enabled)
                                    else scriptRuntime.manager.setLocalScriptEnabled(entry.path, !entry.enabled)
                                },
                                onRefresh = { scriptRuntime.manager.refreshNow() },
                                onDelete = { entry ->
                                    if (entry.isZipPackage) scriptRuntime.manager.uninstallPackage(entry.id)
                                    else scriptRuntime.manager.deleteLocalScript(entry.path)
                                },
                            )
                        }
                        if (filter.environment) {
                            EnvironmentCard(hostEnvironment, environmentExpanded, { environmentExpanded = !environmentExpanded },
                                onRefreshEnvironment, onOpenAccessibility)
                            PluginCard {
                                val state = strings.get(if (hookExpanded) R.string.plugins_expanded else R.string.plugins_collapsed)
                                val hookSource = remember { MutableInteractionSource() }
                                Row(
                                    Modifier.fillMaxWidth()
                                        .hyperPressScale(true, hookSource)
                                        .clickable(interactionSource = hookSource, indication = if (tokens.hyper) null else LocalIndication.current) { hookExpanded = !hookExpanded }
                                        .heightIn(min = 48.dp)
                                        .semantics { stateDescription = state },
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                                ) {
                                    Text(
                                        strings.get(if (hookExpanded) R.string.plugins_hide_hook else R.string.plugins_show_hook),
                                        Modifier.weight(1f),
                                        style = MaterialTheme.typography.bodyLarge,
                                        fontWeight = FontWeight.Medium,
                                    )
                                    ThetaExpandChevron(hookExpanded)
                                }
                                ThetaExpandable(hookExpanded, spacing = tokens.smallGap) {
                                    SettingsCardDivider(insetStart = 0.dp)
                                    io.github.bytejuno.thetacore.hook.HookDiagnosticsPanel()
                                }
                            }
                        }
                        Text(strings.get(R.string.plugin_env_advisory_notice), Modifier.padding(horizontal = 4.dp),
                            style = MaterialTheme.typography.bodySmall, color = colors.onSurfaceVariant)
                    }
                    }
                }
            }
            // An anchored in-tree dropdown keeps the list stationary and its scroll owner intact.
            if (!discovering && (importing || staging)) {
                BackHandler(enabled = importing) { importing = false }
                val menuModifier = Modifier.align(Alignment.TopEnd).padding(horizontal = tokens.pageInset, vertical = 4.dp)
                    .widthIn(max = 320.dp).fillMaxWidth().zIndex(1f)
                if (tokens.hyper) WithSafeSquircle {
                    Box(menuModifier.shadow(4.dp, RoundedCornerShape(16.dp))
                        .squircleSurface(
                            color = if (colors.surface.luminance() < 0.5f) colors.surfaceContainer else colors.surfaceContainerLowest,
                            cornerRadius = 16.dp,
                        )) {
                        Column {
                            DropdownMenuItem(text = { Text(strings.get(R.string.import_code)) }, onClick = onPick,
                                enabled = !staging, modifier = Modifier.heightIn(min = 48.dp))
                            SettingsCardDivider(insetStart = 0.dp)
                            DropdownMenuItem(text = { Text(strings.get(R.string.import_data)) }, onClick = onPickData,
                                enabled = !staging && !dataRecoveryBlocked, modifier = Modifier.heightIn(min = 48.dp))
                            SettingsCardDivider(insetStart = 0.dp)
                            if (staging) DropdownMenuItem(text = { Text(strings.get(R.string.cancel_reading)) }, onClick = onCancelReading)
                            DropdownMenuItem(text = { Text(strings.get(R.string.retry_import_cleanup)) }, onClick = onRetryCleanup)
                        }
                    }
                } else Surface(
                    menuModifier,
                    shape = RoundedCornerShape(16.dp),
                    color = colors.surfaceContainerHigh,
                    shadowElevation = 6.dp,
                ) {
                    Column {
                        DropdownMenuItem(text = { Text(strings.get(R.string.import_code)) }, onClick = onPick,
                            enabled = !staging, modifier = Modifier.heightIn(min = 48.dp))
                        SettingsCardDivider(insetStart = 0.dp)
                        DropdownMenuItem(text = { Text(strings.get(R.string.import_data)) }, onClick = onPickData,
                            enabled = !staging && !dataRecoveryBlocked, modifier = Modifier.heightIn(min = 48.dp))
                        SettingsCardDivider(insetStart = 0.dp)
                        if (staging) DropdownMenuItem(text = { Text(strings.get(R.string.cancel_reading)) }, onClick = onCancelReading)
                        DropdownMenuItem(text = { Text(strings.get(R.string.retry_import_cleanup)) }, onClick = onRetryCleanup)
                    }
                }
            }
        }
    }
    val headerAction: @Composable () -> Unit = {
        if (!discovering) TextButton(onClick = { importing = !importing }) { Text(strings.get(R.string.plugin_import_menu)) }
    }
    val tabs: @Composable () -> Unit = {
        ThetaSegmentedTabs(
            labels = listOf(strings.get(R.string.market_installed), strings.get(R.string.market_discover)),
            selectedIndex = if (discovering) 1 else 0,
            onSelect = { discovering = it == 1 },
            enabled = !staging,
        )
    }
    when (tokens.uiStyle) {
        io.github.bytejuno.thetacore.ui.theme.UiStyle.HYPER ->
            MiuixPluginsShell(onBack, headerAction, tabs, shellContent)
        io.github.bytejuno.thetacore.ui.theme.UiStyle.MATERIAL3 ->
            Md3PluginsShell(onBack, scrollState, headerAction, tabs, shellContent)
    }
}

internal enum class PluginFilter(val label: Int, val code: Boolean, val data: Boolean, val environment: Boolean) {
    ALL(R.string.plugins_filter_all, true, true, true),
    CODE(R.string.plugins_filter_code, true, false, false),
    DATA(R.string.plugins_filter_data, false, true, false),
    ENVIRONMENT(R.string.plugins_filter_environment, false, false, true),
}

@Composable
private fun PluginRecoveryBanner(policy: PluginRestorePolicy, recovery: Boolean, resumeRequested: Boolean, onResume: () -> Unit) {
    val strings = uiStrings()
    if (policy.skipCode || policy.skipData || policy.suspects.isNotEmpty()) {
        val tokens = LocalThetaThemeTokens.current
        val colors = MaterialTheme.colorScheme
        val content: @Composable () -> Unit = {
            Column(Modifier.fillMaxWidth().padding(tokens.pageInset), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(strings.get(when {
                    policy.skipData -> R.string.safe_mode_all
                    policy.skipCode -> R.string.safe_mode_code
                    else -> R.string.suspects_quarantined
                }), style = MaterialTheme.typography.titleSmall)
                if (policy.suspects.isNotEmpty()) Text(strings.get(R.string.suspect_plugins, policy.suspects.sorted().joinToString()))
                TextButton(enabled = !resumeRequested, onClick = onResume,
                    colors = ButtonDefaults.textButtonColors(contentColor = colors.onErrorContainer, disabledContentColor = colors.disabledContentColor)) {
                    Text(strings.get(if (resumeRequested) R.string.resume_saved else R.string.resume_next_start))
                }
            }
        }
        if (tokens.hyper) WithSafeSquircle {
            Box(Modifier.fillMaxWidth().squircleSurface(color = colors.errorContainer, cornerRadius = tokens.cardCorner)) {
                CompositionLocalProvider(LocalContentColor provides colors.onErrorContainer) { content() }
            }
        } else Surface(shape = tokens.capsule, color = colors.errorContainer, contentColor = colors.onErrorContainer) {
            content()
        }
    }
    if (recovery) Text(strings.get(R.string.recovery_requested))
}

@Composable
private fun EnvironmentCard(environment: HostEnvironmentStatus, expanded: Boolean, onToggle: () -> Unit,
    onRefresh: () -> Unit, onOpenAccessibility: () -> Unit) {
    val strings = uiStrings()
    val colors = MaterialTheme.colorScheme
    val tokens = LocalThetaThemeTokens.current
    val source = remember { MutableInteractionSource() }
    PluginCard {
        val state = strings.get(if (expanded) R.string.plugins_expanded else R.string.plugins_collapsed)
        Row(
            Modifier.fillMaxWidth()
                .hyperPressScale(true, source)
                .clickable(interactionSource = source, indication = if (tokens.hyper) null else LocalIndication.current, onClick = onToggle)
                .heightIn(min = 48.dp)
                .semantics { stateDescription = state },
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Text(
                strings.get(R.string.plugin_env_host_title),
                Modifier.weight(1f),
                style = MaterialTheme.typography.bodyLarge,
                fontWeight = FontWeight.Medium,
            )
            Text(
                strings.get(if (expanded) R.string.plugins_collapse else R.string.plugins_expand),
                style = MaterialTheme.typography.labelMedium,
                color = colors.primary,
            )
            ThetaExpandChevron(expanded)
        }
        for (key in HostRequirementKey.entries) {
            val label = when (key) {
                HostRequirementKey.ACCESSIBILITY -> R.string.plugin_status_accessibility
                HostRequirementKey.SHIZUKU -> R.string.plugin_status_shizuku
                HostRequirementKey.ROOT -> R.string.plugin_status_root
                HostRequirementKey.LSPOSED -> R.string.plugin_status_lsposed
            }
            val readiness = environment.readiness(key)
            val status = when (readiness) {
                EnvironmentReadiness.READY -> R.string.plugin_env_state_ready
                EnvironmentReadiness.DETECTED_UNVERIFIED -> R.string.plugin_env_state_unverified
                EnvironmentReadiness.UNAVAILABLE -> R.string.plugin_env_state_unavailable
            }
            FlowRow(
                Modifier.fillMaxWidth().semantics(mergeDescendants = true) {},
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalArrangement = Arrangement.spacedBy(8.dp),
                itemVerticalAlignment = Alignment.CenterVertically,
            ) {
                Text(strings.get(label), Modifier.padding(end = 8.dp), style = MaterialTheme.typography.bodyMedium)
                SettingsStatusBadge(strings.get(status), positive = readiness == EnvironmentReadiness.READY)
            }
        }
        ThetaExpandable(expanded) {
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                TextButton(onClick = onRefresh) { Text(strings.get(R.string.plugin_env_refresh)) }
                if (!environment.accessibilityEnabled) TextButton(onClick = onOpenAccessibility) {
                    Text(strings.get(R.string.plugin_env_open_accessibility))
                }
            }
        }
    }
}
