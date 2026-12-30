package io.github.bytejuno.thetacore.ui.plugins

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.LocalIndication
import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.zIndex
import io.github.bytejuno.thetacore.*
import io.github.bytejuno.thetacore.R
import io.github.bytejuno.thetacore.plugin.*
import io.github.bytejuno.thetacore.plugin.copyDiagnosticsToClipboard
import io.github.bytejuno.thetacore.plugin.joinDiagnosticsLines
import io.github.bytejuno.thetacore.plugin.market.MarketPluginType
import io.github.bytejuno.thetacore.plugin.market.MarketVersionEntry
import io.github.bytejuno.thetacore.plugin.script.ManagedScriptEntry
import io.github.bytejuno.thetacore.sdk.SettingsPage
import io.github.bytejuno.thetacore.sdk.THETA_API_LEVEL
import io.github.bytejuno.thetacore.settings.SettingsCardDivider
import io.github.bytejuno.thetacore.settings.SettingsCodeBlock
import io.github.bytejuno.thetacore.settings.SettingsHeaderTextAction
import io.github.bytejuno.thetacore.settings.SettingsStatusBadge
import io.github.bytejuno.thetacore.settings.settingsContentInset
import io.github.bytejuno.thetacore.ui.theme.Corner
import io.github.bytejuno.thetacore.ui.theme.LocalThetaThemeTokens
import io.github.bytejuno.thetacore.ui.theme.ThetaActionGroup
import io.github.bytejuno.thetacore.ui.theme.ThetaDialog
import io.github.bytejuno.thetacore.ui.theme.ThetaExpandChevron
import io.github.bytejuno.thetacore.ui.theme.ThetaExpandable
import io.github.bytejuno.thetacore.ui.theme.ThetaMenuItem
import io.github.bytejuno.thetacore.ui.theme.ThetaPrimaryButton
import io.github.bytejuno.thetacore.ui.theme.ThetaSegmentedTabs
import io.github.bytejuno.thetacore.ui.theme.ThetaSelectionFade
import io.github.bytejuno.thetacore.ui.theme.ThetaTextButton
import io.github.bytejuno.thetacore.ui.theme.ThetaTonalButton
import io.github.bytejuno.thetacore.ui.theme.WithSafeSquircle
import io.github.bytejuno.thetacore.ui.theme.hyperPressScale
import io.github.bytejuno.thetacore.ui.theme.thetaCorner
import io.github.bytejuno.thetacore.ui.theme.thetaPopupSurfaceColors
import io.github.bytejuno.thetacore.ui.theme.thetaShape
import top.yukonga.miuix.kmp.squircle.squircleSurface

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
    initialFocus: MarketFocus? = null,
    onPickSmart: (() -> Unit)? = null,
    onRestartApp: () -> Unit = {},
    onAskAiCreateScript: (() -> Unit)? = null,
) {
    val strings = uiStrings()
    val tokens = LocalThetaThemeTokens.current
    val colors = MaterialTheme.colorScheme
    val context = androidx.compose.ui.platform.LocalContext.current.applicationContext
    val scriptRuntime = remember(context) { io.github.bytejuno.thetacore.plugin.script.ScriptRuntime.get(context) }
    val scriptEntries by scriptRuntime.manager.entries.collectAsState()
    val publishedHooks by io.github.bytejuno.thetacore.hook.HookHost.publishedHooks.collectAsState()
    val hookStatuses by io.github.bytejuno.thetacore.hook.HookHost.hookStatuses.collectAsState()

    var discovering by rememberSaveable { mutableStateOf(initialFocus != null) }
    var focus by rememberSaveable { mutableStateOf(initialFocus) }
    var filter by rememberSaveable(initialFilter) { mutableStateOf(initialFilter) }
    var environmentExpanded by rememberSaveable { mutableStateOf(false) }
    var hookExpanded by rememberSaveable { mutableStateOf(false) }
    var importing by rememberSaveable { mutableStateOf(false) }
    var detailPluginId by rememberSaveable { mutableStateOf<String?>(null) }
    var showDiagnostics by remember { mutableStateOf(false) }
    var editingScript by remember { mutableStateOf<Pair<Boolean, ManagedScriptEntry?>?>(null) }
    var runningScript by remember { mutableStateOf<ManagedScriptEntry?>(null) }
    var showSkillImport by remember { mutableStateOf(false) }
    var importedSkillName by remember { mutableStateOf<String?>(null) }
    LaunchedEffect(importedSkillName) {
        if (importedSkillName != null) {
            kotlinx.coroutines.delay(4000)
            importedSkillName = null
        }
    }

    LaunchedEffect(context) {
        kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
            io.github.bytejuno.thetacore.hook.HookHost.loadRegistry(context)
        }
        runCatching { io.github.bytejuno.thetacore.hook.HookHost.refreshRuntimeStatus(context) }
    }
    val activeMarket = if (discovering) manager.market else manager.peekMarket()
    var cachedCompanion by remember(context) { mutableStateOf(io.github.bytejuno.thetacore.plugin.market.CachedMarketCompanion()) }
    LaunchedEffect(activeMarket, context) {
        if (activeMarket != null) {
            runCatching { activeMarket.hydrateCachedIndex() }
        } else {
            cachedCompanion = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                io.github.bytejuno.thetacore.plugin.market.loadCachedMarketCompanion(context)
            }
        }
    }
    val marketIcons: Map<String, String> = remember(activeMarket?.stats, cachedCompanion) {
        val live = activeMarket?.stats.orEmpty().mapNotNull { (id, s) -> s.iconBase64?.let { id to it } }.toMap()
        if (live.isNotEmpty()) live else cachedCompanion.icons
    }
    val marketLocales: Map<String, Map<String, io.github.bytejuno.thetacore.plugin.LocalizedPluginText>> =
        remember(activeMarket?.stats, cachedCompanion) {
            val live = activeMarket?.stats.orEmpty().mapNotNull { (id, s) -> s.locales.takeIf { it.isNotEmpty() }?.let { id to it } }.toMap()
            if (live.isNotEmpty()) live else cachedCompanion.locales
        }

    val inventory = marketInventory(
        plugins, dataInventory, dataRecoveryBlocked, publishedHooks, scriptEntries,
        marketLocales = marketLocales, locale = strings.locale,
    )
    val availableUpdates: Map<String, MarketVersionEntry> = remember(activeMarket?.index, activeMarket?.cachedIndex, inventory) {
        val index = activeMarket?.index ?: activeMarket?.cachedIndex ?: return@remember emptyMap()
        val byId = inventory.associateBy { it.id }
        buildMap {
            index.entries.forEach { entry ->
                if (entry.revocation.revoked) return@forEach
                val installed = byId[entry.id] ?: return@forEach
                val latest = entry.versions
                    .filter { it.apiLevel <= THETA_API_LEVEL && !it.revocation.revoked }
                    .maxByOrNull { it.versionCode } ?: return@forEach
                val hybridUpgrade = installed.type == MarketPluginType.HOOK && entry.type == MarketPluginType.CODE
                val sameTypeUpgrade = installed.type == entry.type && latest.versionCode > installed.version
                if (hybridUpgrade || sameTypeUpgrade) put(entry.id, latest)
            }
        }
    }

    val detailPlugin = detailPluginId?.let { id -> plugins.firstOrNull { it.manifest.id == id } }
    var lastDetailPlugin by remember { mutableStateOf<ManagedPlugin?>(null) }
    SideEffect { if (detailPlugin != null) lastDetailPlugin = detailPlugin }
    val detailRoute: PluginsRoute = detailPlugin?.let { PluginsRoute.Detail(it.manifest.id) } ?: PluginsRoute.List

    val shellContent: @Composable ColumnScope.(Modifier) -> Unit = { scrollModifier ->
        val notices = marketNotices(manager, inventory)
        val reenable: (MarketInventoryItem) -> Unit = { item ->
            when (item.type) {
                MarketPluginType.CODE ->
                    plugins.find { it.manifest.id == item.id && !it.enabled }?.let(onToggle)
                MarketPluginType.DATA ->
                    dataInventory.find { it.id == item.id && !it.state.enabled }?.let(onToggleData)
                MarketPluginType.HOOK ->
                    onReenableHook(item.id)
                MarketPluginType.SCRIPT ->
                    onReenableScript(item.id)
            }
        }
        Box(Modifier.weight(1f).fillMaxWidth()) {
            ThetaSelectionFade(discovering to filter, Modifier.fillMaxSize()) {
                if (discovering) {
                    Column(Modifier.fillMaxSize()) {
                        MarketDiscoverRoute(manager.market, inventory, notices, reenable, staging, dataRecoveryBlocked,
                            error, onMarketStage, onCancelReading, focus, { focus = null })
                    }
                } else {
                    // Exactly one vertical scroll owner; filters wrap instead of creating a second scroll node.
                    val topBarPad = io.github.bytejuno.thetacore.settings.LocalSettingsTopBarPadding.current.calculateTopPadding()
                    val sidePadding = settingsContentInset()
                    Column(Modifier.fillMaxSize()
                        .then(scrollModifier)
                        .verticalScroll(scrollState)
                        .padding(start = sidePadding, end = sidePadding, top = topBarPad + 10.dp, bottom = 24.dp),
                        verticalArrangement = Arrangement.spacedBy(tokens.contentGap)) {
                        val hasPendingRestart = manager.hasPendingRestart || plugins.any(manager::needsRestart)
                        if (hasPendingRestart) {
                            PluginCard {
                                Text(
                                    strings.get(R.string.plugin_restart_required_title),
                                    style = MaterialTheme.typography.titleSmall,
                                )
                                Text(
                                    strings.get(R.string.plugin_restart_required_desc),
                                    style = MaterialTheme.typography.bodySmall,
                                    color = colors.onSurfaceVariant,
                                )
                                ThetaPrimaryButton(onClick = onRestartApp) {
                                    Text(strings.get(R.string.plugin_restart_now))
                                }
                            }
                        }
                        if (availableUpdates.isNotEmpty()) {
                            PluginCard {
                                Row(
                                    Modifier.fillMaxWidth(),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                ) {
                                    Text(
                                        strings.get(R.string.plugin_updates_available_banner, availableUpdates.size),
                                        Modifier.weight(1f),
                                        style = MaterialTheme.typography.titleSmall,
                                    )
                                    ThetaTonalButton(onClick = { discovering = true }) {
                                        Text(strings.get(R.string.plugin_updates_view_action))
                                    }
                                }
                            }
                        }
                        MarketNotices(notices, reenable)
                        PluginRecoveryBanner(restorePolicy, recovery, resumeRequested, onResume)
                        if (dataRecoveryBlocked) Text(strings.get(R.string.data_recovery_notice), style = MaterialTheme.typography.bodySmall, color = colors.onSurfaceVariant)
                        error?.let { Text(strings.get(it), color = colors.error, style = MaterialTheme.typography.bodySmall) }
                        if (failures.isNotEmpty()) {
                            LaunchedEffect(failures.toList()) { failures.forEach(::logUiDiagnostic) }
                            PluginCard {
                                Row(
                                    Modifier.fillMaxWidth().clickable { showDiagnostics = true },
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                ) {
                                    Text(
                                        strings.get(R.string.plugin_diagnostics_failed, failures.size),
                                        Modifier.weight(1f),
                                        color = colors.error,
                                        style = MaterialTheme.typography.bodySmall,
                                    )
                                    Text(
                                        strings.get(R.string.plugin_diagnostics_tap_hint),
                                        color = colors.primary,
                                        style = MaterialTheme.typography.labelSmall,
                                    )
                                }
                            }
                        }
                        // Safety recovery controls are not hidden by a presentation filter.
                        rejectedIds.forEach { id ->
                            ThetaTextButton(onClick = { onRemoveRejected(id) }) { Text(strings.get(R.string.rejected_uninstall, id)) }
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
                        val codeFirst = filter == PluginFilter.ALL && plugins.isNotEmpty()
                        if (codeFirst) {
                            if (filter.code) CodePackages(
                                plugins, hostEnvironment, onOpenAccessibility, onToggle, onUninstall,
                                onRollback, onTool, onOpen, hookStatuses, onPublishEmbeddedHook, onResetHookQuarantine,
                                availableUpdates = availableUpdates,
                                onUpdatePlugin = onMarketStage,
                                onOpenDetail = { detailPluginId = it.manifest.id },
                                marketIcons = marketIcons,
                                marketLocales = marketLocales,
                            )
                            if (filter.data) DataPackages(
                                dataInventory, dataRecoveryBlocked, onToggleData, onUninstallData, onOpenData,
                                availableUpdates = availableUpdates,
                                onUpdatePlugin = onMarketStage,
                                marketIcons = marketIcons,
                                marketLocales = marketLocales,
                            )
                        } else {
                            if (filter.data) DataPackages(
                                dataInventory, dataRecoveryBlocked, onToggleData, onUninstallData, onOpenData,
                                availableUpdates = availableUpdates,
                                onUpdatePlugin = onMarketStage,
                                marketIcons = marketIcons,
                                marketLocales = marketLocales,
                            )
                            if (filter.code) CodePackages(
                                plugins, hostEnvironment, onOpenAccessibility, onToggle, onUninstall,
                                onRollback, onTool, onOpen, hookStatuses, onPublishEmbeddedHook, onResetHookQuarantine,
                                availableUpdates = availableUpdates,
                                onUpdatePlugin = onMarketStage,
                                onOpenDetail = { detailPluginId = it.manifest.id },
                                marketIcons = marketIcons,
                                marketLocales = marketLocales,
                            )
                        }
                        if (filter.scripts) {
                            ScriptPluginsSection(
                                entries = scriptEntries,
                                onToggle = { entry ->
                                    if (entry.isZipPackage) scriptRuntime.manager.setPackageEnabled(entry.id, !entry.enabled)
                                    else scriptRuntime.manager.setLocalScriptEnabled(entry.path, !entry.enabled)
                                },
                                onRefresh = { scriptRuntime.manager.refreshNow() },
                                onRollbackScript = { entry -> scriptRuntime.manager.rollback(entry) },
                                onDelete = { entry ->
                                    if (entry.isZipPackage) scriptRuntime.manager.uninstallPackage(entry.id)
                                    else scriptRuntime.manager.deleteLocalScript(entry.path)
                                },
                                showEmptyWorkbench = filter == PluginFilter.SCRIPTS,
                                onCreateScript = if (filter == PluginFilter.SCRIPTS) ({ editingScript = true to null }) else null,
                                onEditScript = { entry -> editingScript = true to entry },
                                onRunScript = { entry -> runningScript = entry },
                                onImportScript = if (filter == PluginFilter.SCRIPTS) (onPickSmart ?: onPickData) else null,
                                onAskAiCreateScript = if (filter == PluginFilter.SCRIPTS) onAskAiCreateScript else null,
                                marketIcons = marketIcons,
                                marketLocales = marketLocales,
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
                                    io.github.bytejuno.thetacore.hook.HookDiagnosticsPanel(marketIcons = marketIcons)
                                }
                            }
                        }
                        Text(strings.get(R.string.plugin_env_advisory_notice), Modifier.padding(horizontal = 4.dp),
                            style = MaterialTheme.typography.bodySmall, color = colors.onSurfaceVariant)
                    }
                }
            }
            // An anchored in-tree dropdown keeps the list stationary and its scroll owner intact.
            if (!discovering && (importing || staging)) {
                BackHandler(enabled = importing && io.github.bytejuno.thetacore.ui.theme.LocalThetaPageActive.current) { importing = false }
                val menuTopPad = io.github.bytejuno.thetacore.settings.LocalSettingsTopBarPadding.current.calculateTopPadding()
                val menuModifier = Modifier.align(Alignment.TopEnd)
                    .padding(start = tokens.pageInset, end = tokens.pageInset, top = menuTopPad + 4.dp, bottom = 4.dp)
                    .widthIn(max = 320.dp).fillMaxWidth().zIndex(1f)
                val menuItems: @Composable ColumnScope.() -> Unit = {
                    if (onPickSmart != null) {
                        ThetaMenuItem(text = { Text(strings.get(R.string.import_smart)) }, onClick = onPickSmart,
                            enabled = !staging, modifier = Modifier.heightIn(min = 48.dp))
                        SettingsCardDivider(insetStart = 0.dp)
                    }
                    ThetaMenuItem(text = { Text(strings.get(R.string.import_code)) }, onClick = onPick,
                        enabled = !staging, modifier = Modifier.heightIn(min = 48.dp))
                    SettingsCardDivider(insetStart = 0.dp)
                    ThetaMenuItem(text = { Text(strings.get(R.string.import_data)) }, onClick = onPickData,
                        enabled = !staging && !dataRecoveryBlocked, modifier = Modifier.heightIn(min = 48.dp))
                    SettingsCardDivider(insetStart = 0.dp)
                    ThetaMenuItem(
                        text = { Text(strings.get(R.string.skill_import_menu)) },
                        onClick = { importing = false; showSkillImport = true },
                        enabled = !staging && !dataRecoveryBlocked,
                        modifier = Modifier.heightIn(min = 48.dp),
                    )
                    SettingsCardDivider(insetStart = 0.dp)
                    if (staging) ThetaMenuItem(text = { Text(strings.get(R.string.cancel_reading)) }, onClick = onCancelReading)
                    ThetaMenuItem(text = { Text(strings.get(R.string.retry_import_cleanup)) }, onClick = onRetryCleanup)
                }
                if (tokens.hyper) {
                    val isDark = colors.surface.luminance() < 0.5f
                    val popupColors = thetaPopupSurfaceColors(colors, isDark)
                    WithSafeSquircle {
                        Surface(
                            modifier = menuModifier,
                            shape = thetaShape(Corner.TILE),
                            color = popupColors.container,
                            border = BorderStroke(0.5.dp, popupColors.border),
                            shadowElevation = if (isDark) 10.dp else 8.dp,
                        ) {
                            Column(content = menuItems)
                        }
                    }
                } else Surface(
                    menuModifier,
                    shape = thetaShape(Corner.TILE),
                    color = colors.surfaceContainerHigh,
                    shadowElevation = 6.dp,
                ) {
                    Column(content = menuItems)
                }
            }
        }
    }
    val headerAction: @Composable () -> Unit = {
        if (!discovering) {
            SettingsHeaderTextAction(label = strings.get(R.string.plugin_import_menu)) {
                importing = !importing
            }
        }
    }
    val tabs: @Composable () -> Unit = {
        Box(
            Modifier.fillMaxWidth()
                .wrapContentWidth()
                .widthIn(max = io.github.bytejuno.thetacore.settings.SettingsReadingWidth)
                .fillMaxWidth(),
        ) {
            ThetaSegmentedTabs(
                labels = listOf(strings.get(R.string.market_installed), strings.get(R.string.market_discover)),
                selectedIndex = if (discovering) 1 else 0,
                onSelect = {
                    discovering = it == 1
                    if (!discovering) focus = null
                },
                enabled = !staging,
            )
        }
    }
    io.github.bytejuno.thetacore.ui.theme.ThetaSubpageTransition(
        targetState = detailRoute,
        depthOf = { if (it is PluginsRoute.List) 0 else 1 },
    ) { activeRoute ->
        if (activeRoute is PluginsRoute.List) {
            when (tokens.uiStyle) {
                io.github.bytejuno.thetacore.ui.theme.UiStyle.HYPER ->
                    MiuixPluginsShell(onBack, headerAction, tabs, shellContent)
                io.github.bytejuno.thetacore.ui.theme.UiStyle.MATERIAL3 ->
                    Md3PluginsShell(onBack, scrollState, headerAction, tabs, shellContent)
            }
        } else {
            val shownId = (activeRoute as PluginsRoute.Detail).id
            val shownPlugin = plugins.firstOrNull { it.manifest.id == shownId }
                ?: lastDetailPlugin?.takeIf { it.manifest.id == shownId }
            if (shownPlugin != null) {
                PluginDetailScreen(
                    manager = manager,
                    plugin = shownPlugin,
                    hostEnvironment = hostEnvironment,
                    hookStatuses = hookStatuses,
                    availableUpdate = availableUpdates[shownPlugin.manifest.id],
                    onBack = { detailPluginId = null },
                    onOpenAccessibility = onOpenAccessibility,
                    onToggle = onToggle,
                    onUninstall = { plugin -> detailPluginId = null; onUninstall(plugin) },
                    onRollback = onRollback,
                    onTool = onTool,
                    onOpenPage = onOpen,
                    onPublishEmbeddedHook = onPublishEmbeddedHook,
                    onResetHookQuarantine = onResetHookQuarantine,
                    onUpdatePlugin = onMarketStage,
                    marketIcons = marketIcons,
                    marketLocales = marketLocales,
                )
            }
        }
    }

    if (showDiagnostics) {
        val text = joinDiagnosticsLines(failures)
        ThetaDialog(
            title = strings.get(R.string.plugin_diagnostics_title),
            onDismissRequest = { showDiagnostics = false },
            confirmLabel = strings.get(R.string.plugin_diagnostics_copy_all),
            onConfirm = {
                copyDiagnosticsToClipboard(context, text)
                showDiagnostics = false
            },
            dismissLabel = strings.get(R.string.plugin_diagnostics_clear),
            onDismiss = {
                manager.failures.clear()
                showDiagnostics = false
            },
            wide = true,
        ) {
            Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState())) {
                SettingsCodeBlock(text)
            }
        }
    }

    editingScript?.let { (_, target) ->
        ScriptEditorDialog(
            scriptManager = scriptRuntime.manager,
            editing = target,
            onDismiss = { editingScript = null },
            onSaved = { editingScript = null },
        )
    }

    runningScript?.let { target ->
        ScriptTestRunDialog(
            scriptManager = scriptRuntime.manager,
            entry = target,
            onDismiss = { runningScript = null },
        )
    }

    if (showSkillImport) {
        SkillImportDialog(
            manager = manager,
            onDismiss = { showSkillImport = false },
            onInstalled = { name ->
                showSkillImport = false
                importedSkillName = name
            },
        )
    }
    importedSkillName?.let { name ->
        ThetaDialog(
            title = strings.get(R.string.skill_import_title),
            onDismissRequest = { importedSkillName = null },
            confirmLabel = strings.get(R.string.close),
            onConfirm = { importedSkillName = null },
        ) {
            Text(strings.get(R.string.skill_import_installed, name))
        }
    }
}

private sealed interface PluginsRoute {
    data object List : PluginsRoute
    data class Detail(val id: String) : PluginsRoute
}

internal enum class PluginFilter(
    val label: Int,
    val code: Boolean,
    val data: Boolean,
    val environment: Boolean,
    val scripts: Boolean = code,
) {
    ALL(R.string.plugins_filter_all, true, true, true, true),
    CODE(R.string.plugins_filter_code, true, false, false, true),
    DATA(R.string.plugins_filter_data, false, true, false, false),
    SCRIPTS(R.string.plugins_filter_scripts, false, false, false, true),
    ENVIRONMENT(R.string.plugins_filter_environment, false, false, true, false),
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
                ThetaTextButton(enabled = !resumeRequested, onClick = onResume,
                    contentColor = colors.onErrorContainer) {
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
            ThetaActionGroup {
                ThetaTextButton(onClick = onRefresh) { Text(strings.get(R.string.plugin_env_refresh)) }
                if (!environment.accessibilityEnabled) ThetaTextButton(onClick = onOpenAccessibility) {
                    Text(strings.get(R.string.plugin_env_open_accessibility))
                }
            }
        }
    }
}
