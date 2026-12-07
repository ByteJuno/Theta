package io.github.bytejuno.thetacore.ui.plugins

import io.github.bytejuno.thetacore.ui.theme.ThetaSelectionFade
import io.github.bytejuno.thetacore.ui.theme.ThetaExpandable
import io.github.bytejuno.thetacore.ui.theme.ThetaExpandChevron
import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import io.github.bytejuno.thetacore.*
import io.github.bytejuno.thetacore.R
import io.github.bytejuno.thetacore.plugin.*
import io.github.bytejuno.thetacore.sdk.SettingsPage
import io.github.bytejuno.thetacore.sdk.THETA_API_LEVEL
import io.github.bytejuno.thetacore.settings.SettingsCardDivider
import io.github.bytejuno.thetacore.settings.SettingsStatusBadge
import io.github.bytejuno.thetacore.ui.theme.LocalThetaThemeTokens
import io.github.bytejuno.thetacore.ui.theme.ThetaFilterChip
import io.github.bytejuno.thetacore.ui.theme.ThetaPrimaryButton
import io.github.bytejuno.thetacore.ui.theme.ThetaSegmentedTabs
import io.github.bytejuno.thetacore.ui.theme.ThetaTonalButton
import io.github.bytejuno.thetacore.ui.theme.disabledContentColor
import io.github.bytejuno.thetacore.ui.theme.hyperPressScale
import top.yukonga.miuix.kmp.utils.overScrollVertical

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
    val isDark = colors.surface.luminance() < 0.5f
    val headerScrolled = if (!discovering) (scrollState.value / 24f).coerceIn(0f, 1f) else 0f
    val headerBg = if (tokens.hyper) colors.surface else lerp(colors.surface, colors.surfaceContainer, headerScrolled * 0.65f)
    Surface(Modifier.fillMaxSize(), color = colors.surface) {
        Column(Modifier.fillMaxSize()) {
            Column(Modifier.fillMaxWidth().background(headerBg)) {
                Row(Modifier.fillMaxWidth().heightIn(min = 56.dp).padding(start = 4.dp, end = 12.dp, top = 4.dp),
                    verticalAlignment = Alignment.CenterVertically) {
                    val backSource = remember { MutableInteractionSource() }
                    IconButton(
                        onClick = onBack,
                        interactionSource = backSource,
                        modifier = Modifier.hyperPressScale(true, backSource),
                    ) {
                        Icon(painterResource(R.drawable.ic_settings_back), strings.get(R.string.chat_back))
                    }
                    Column(Modifier.weight(1f).padding(vertical = 6.dp)) {
                        Text(
                            strings.get(R.string.plugins_title),
                            style = MaterialTheme.typography.titleLarge,
                            fontWeight = if (tokens.hyper) FontWeight.SemiBold else MaterialTheme.typography.titleLarge.fontWeight,
                        )
                        Text(strings.get(R.string.api_level, THETA_API_LEVEL), style = MaterialTheme.typography.bodySmall,
                            color = colors.onSurfaceVariant)
                    }
                    if (!discovering) TextButton(onClick = { importing = !importing }) { Text(strings.get(R.string.plugin_import_menu)) }
                }
                ThetaSegmentedTabs(
                    labels = listOf(strings.get(R.string.market_installed), strings.get(R.string.market_discover)),
                    selectedIndex = if (discovering) 1 else 0,
                    onSelect = { discovering = it == 1 },
                    enabled = !staging,
                )
                if (tokens.hyper && headerScrolled > 0.01f) {
                    HorizontalDivider(
                        thickness = 0.5.dp,
                        color = colors.outlineVariant.copy(alpha = (if (isDark) 0.36f else 0.22f) * headerScrolled),
                    )
                }
            }
            val context = androidx.compose.ui.platform.LocalContext.current.applicationContext
            val scriptRuntime = remember(context) { io.github.bytejuno.thetacore.plugin.script.ScriptRuntime.get(context) }
            val scriptEntries by scriptRuntime.manager.entries.collectAsState()
            val publishedHooks by io.github.bytejuno.thetacore.hook.HookHost.publishedHooks.collectAsState()
            LaunchedEffect(context) {
                kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                    io.github.bytejuno.thetacore.hook.HookHost.loadRegistry(context)
                }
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
            ThetaSelectionFade(discovering to filter, Modifier.weight(1f).fillMaxWidth()) {
                if (discovering) {
                    Column(Modifier.fillMaxSize()) {
                        MarketDiscoverRoute(manager.market, inventory, notices, reenable, staging, dataRecoveryBlocked,
                            error, onMarketStage, onCancelReading)
                    }
                } else {
                    // Exactly one vertical scroll owner; filters wrap instead of creating a second scroll node.
                    Column(Modifier.fillMaxSize()
                        .then(if (tokens.hyper) Modifier.overScrollVertical() else Modifier)
                        .verticalScroll(scrollState)
                        .navigationBarsPadding()
                        .padding(horizontal = tokens.pageInset, vertical = 10.dp),
                        verticalArrangement = Arrangement.spacedBy(tokens.contentGap)) {
                        MarketNotices(notices, reenable)
                        PluginRecoveryBanner(restorePolicy, recovery, resumeRequested, onResume)
                        if (importing || staging || recovery || dataRecoveryBlocked || error != null) FlowRow(
                            horizontalArrangement = Arrangement.spacedBy(tokens.smallGap),
                            verticalArrangement = Arrangement.spacedBy(tokens.smallGap),
                        ) {
                            ThetaPrimaryButton(onClick = onPick, enabled = !staging) { Text(strings.get(R.string.import_code)) }
                            ThetaTonalButton(onClick = onPickData, enabled = !staging && !dataRecoveryBlocked) {
                                Text(strings.get(R.string.import_data))
                            }
                            if (staging) TextButton(onClick = onCancelReading) { Text(strings.get(R.string.cancel_reading)) }
                            TextButton(onClick = onRetryCleanup) { Text(strings.get(R.string.retry_import_cleanup)) }
                        }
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
                                if (tokens.hyper) {
                                    ThetaFilterChip(
                                        selected = selected,
                                        onClick = { filter = item },
                                        label = strings.get(item.label),
                                        modifier = Modifier.heightIn(min = 48.dp),
                                    )
                                } else {
                                    Surface(
                                        selected = selected, onClick = { filter = item },
                                        modifier = Modifier.semantics { role = Role.Tab },
                                        shape = CircleShape,
                                        color = if (selected) colors.secondaryContainer else Color.Transparent,
                                        contentColor = if (selected) colors.onSecondaryContainer else colors.onSurfaceVariant,
                                    ) {
                                        Box(Modifier.heightIn(min = 48.dp).padding(horizontal = 12.dp), contentAlignment = Alignment.Center) {
                                            Text(strings.get(item.label), style = MaterialTheme.typography.labelLarge)
                                        }
                                    }
                                }
                            }
                        }
                        val codeFirst = filter == PluginFilter.ALL && plugins.isNotEmpty() && dataInventory.isEmpty()
                        if (codeFirst) {
                            if (filter.code) CodePackages(plugins, hostEnvironment, onOpenAccessibility, onToggle, onUninstall,
                                onRollback, onTool, onOpen)
                            if (filter.data) DataPackages(dataInventory, dataRecoveryBlocked, onToggleData, onUninstallData, onOpenData)
                        } else {
                            if (filter.data) DataPackages(dataInventory, dataRecoveryBlocked, onToggleData, onUninstallData, onOpenData)
                            if (filter.code) CodePackages(plugins, hostEnvironment, onOpenAccessibility, onToggle, onUninstall,
                                onRollback, onTool, onOpen)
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
                                Row(
                                    Modifier.fillMaxWidth()
                                        .clickable { hookExpanded = !hookExpanded }
                                        .heightIn(min = 44.dp)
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
        Surface(shape = LocalThetaThemeTokens.current.capsule, color = MaterialTheme.colorScheme.errorContainer,
            contentColor = MaterialTheme.colorScheme.onErrorContainer) {
            Column(Modifier.fillMaxWidth().padding(LocalThetaThemeTokens.current.pageInset)) {
                Text(strings.get(when {
                    policy.skipData -> R.string.safe_mode_all
                    policy.skipCode -> R.string.safe_mode_code
                    else -> R.string.suspects_quarantined
                }), style = MaterialTheme.typography.titleSmall)
                if (policy.suspects.isNotEmpty()) Text(strings.get(R.string.suspect_plugins, policy.suspects.sorted().joinToString()))
                TextButton(enabled = !resumeRequested, onClick = onResume,
                    colors = ButtonDefaults.textButtonColors(disabledContentColor = MaterialTheme.colorScheme.disabledContentColor)) {
                    Text(strings.get(if (resumeRequested) R.string.resume_saved else R.string.resume_next_start))
                }
            }
        }
    }
    if (recovery) Text(strings.get(R.string.recovery_requested))
}

@Composable
private fun EnvironmentCard(environment: HostEnvironmentStatus, expanded: Boolean, onToggle: () -> Unit,
    onRefresh: () -> Unit, onOpenAccessibility: () -> Unit) {
    val strings = uiStrings()
    val colors = MaterialTheme.colorScheme
    PluginCard {
        val state = strings.get(if (expanded) R.string.plugins_expanded else R.string.plugins_collapsed)
        Row(
            Modifier.fillMaxWidth()
                .clickable(onClick = onToggle)
                .heightIn(min = 44.dp)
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
                itemVerticalAlignment = Alignment.CenterVertically,
            ) {
                Text(strings.get(label), Modifier.padding(end = 8.dp), style = MaterialTheme.typography.bodyMedium)
                SettingsStatusBadge(strings.get(status), positive = readiness == EnvironmentReadiness.READY)
            }
        }
        ThetaExpandable(expanded) {
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                TextButton(onClick = onRefresh) { Text(strings.get(R.string.plugin_env_refresh)) }
                if (!environment.accessibilityEnabled) TextButton(onClick = onOpenAccessibility) {
                    Text(strings.get(R.string.plugin_env_open_accessibility))
                }
            }
        }
    }
}
