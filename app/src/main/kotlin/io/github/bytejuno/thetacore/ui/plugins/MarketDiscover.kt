package io.github.bytejuno.thetacore.ui.plugins

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import io.github.bytejuno.thetacore.R
import io.github.bytejuno.thetacore.UiText
import io.github.bytejuno.thetacore.plugin.market.*
import io.github.bytejuno.thetacore.sdk.THETA_API_LEVEL
import io.github.bytejuno.thetacore.settings.SettingsCardDivider
import io.github.bytejuno.thetacore.settings.SettingsStatusBadge
import io.github.bytejuno.thetacore.settings.settingsContentInset
import io.github.bytejuno.thetacore.ui.theme.EditorialLineHeightStyle
import io.github.bytejuno.thetacore.ui.theme.LocalThetaThemeTokens
import io.github.bytejuno.thetacore.ui.theme.ThetaActionGroup
import io.github.bytejuno.thetacore.ui.theme.ThetaActionLabel
import io.github.bytejuno.thetacore.ui.theme.ThetaBottomSheet
import io.github.bytejuno.thetacore.ui.theme.ThetaDialog
import io.github.bytejuno.thetacore.ui.theme.ThetaDropdownMenu
import io.github.bytejuno.thetacore.ui.theme.ThetaIconButton
import io.github.bytejuno.thetacore.ui.theme.ThetaLinearProgress
import io.github.bytejuno.thetacore.ui.theme.ThetaMenuItem
import io.github.bytejuno.thetacore.ui.theme.ThetaPrimaryButton
import io.github.bytejuno.thetacore.ui.theme.ThetaSearchField
import io.github.bytejuno.thetacore.ui.theme.ThetaSheetHeader
import io.github.bytejuno.thetacore.ui.theme.ThetaTextButton
import io.github.bytejuno.thetacore.ui.theme.ThetaTextField
import io.github.bytejuno.thetacore.ui.theme.ThetaTonalButton
import io.github.bytejuno.thetacore.ui.theme.thetaIconPainter
import io.github.bytejuno.thetacore.ui.theme.thetaSelectionMotion
import io.github.bytejuno.thetacore.uiStrings
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import top.yukonga.miuix.kmp.utils.overScrollVertical
import top.yukonga.miuix.kmp.utils.scrollEndHaptic

internal enum class MarketFocus(val pluginId: String, val title: Int) {
    MAGPIE(io.github.bytejuno.thetacore.plugin.MAGPIE_ID, R.string.magpie_title);

    fun matches(entry: MarketPluginEntry) = entry.id == pluginId && entry.type == MarketPluginType.CODE
}

@Composable
internal fun MarketDiscoverRoute(catalog: MarketCatalog, inventory: List<MarketInventoryItem>, notices: List<DisabledMarketPlugin>,
    reenable: (MarketInventoryItem) -> Unit, staging: Boolean, blocked: Boolean, error: UiText?,
    stage: (String, Long) -> Unit, cancel: () -> Unit,
    focus: MarketFocus? = null, clearFocus: () -> Unit = {}) {
    val source = catalog.source
    var editing by remember { mutableStateOf(false) }
    var refresh by remember { mutableIntStateOf(0) }
    val scope = rememberCoroutineScope()
    LaunchedEffect(catalog, source, catalog.isCustomSource, refresh) {
        if (source != null) {
            catalog.refresh(source)
            if (catalog.index != null) catalog.refreshStats(source)
        }
    }
    MarketDiscoverContent(
        source = source,
        isCustomSource = catalog.isCustomSource,
        index = catalog.index,
        loading = catalog.loading,
        failure = catalog.failure,
        inventory = inventory,
        notices = notices,
        reenable = reenable,
        staging = staging,
        blocked = blocked,
        error = error,
        stage = stage,
        cancel = cancel,
        configure = { editing = true },
        refresh = { refresh++ },
        refreshing = catalog.refreshing,
        staleFailure = catalog.failure?.takeIf { it == R.string.market_network_failed && catalog.cachedIndex != null },
        extraSourceErrorCount = catalog.extraSourceErrors.size,
        cachedIndex = catalog.cachedIndex,
        stats = catalog.stats,
        focus = focus, clearFocus = clearFocus,
    )
    if (editing) MarketSourceDialog(
        source = source.takeIf { catalog.isCustomSource },
        isCustomSource = catalog.isCustomSource,
        hasDefault = catalog.defaultSource != null,
        dismiss = { editing = false },
        save = {
            editing = false
            scope.launch(start = CoroutineStart.UNDISPATCHED) { catalog.configure(it) }
        },
        extraSources = catalog.extraSources,
        onAddExtraSource = { extra ->
            scope.launch(start = CoroutineStart.UNDISPATCHED) { catalog.addExtraSource(extra) }
        },
        onRemoveExtraSource = { url ->
            scope.launch(start = CoroutineStart.UNDISPATCHED) { catalog.removeExtraSource(url) }
        },
    )
}

@Composable
internal fun MarketDiscoverContent(source: MarketSource?, isCustomSource: Boolean, index: MarketIndex?, loading: Boolean, failure: Int?,
    inventory: List<MarketInventoryItem>, notices: List<DisabledMarketPlugin>, reenable: (MarketInventoryItem) -> Unit,
    staging: Boolean, blocked: Boolean, error: UiText?, stage: (String, Long) -> Unit, cancel: () -> Unit,
    configure: () -> Unit, refresh: () -> Unit,
    refreshing: Boolean = false, staleFailure: Int? = null, extraSourceErrorCount: Int = 0,
    cachedIndex: MarketIndex? = null, stats: Map<String, MarketPluginStats> = emptyMap(),
    focus: MarketFocus? = null, clearFocus: () -> Unit = {}) {
    val tokens = LocalThetaThemeTokens.current
    val context = LocalContext.current
    val strings = uiStrings()
    var query by rememberSaveable(source?.url) { mutableStateOf("") }
    var sortOrder by rememberSaveable(source?.url) { mutableStateOf(MarketSortOrder.DEFAULT) }
    val displayIndex = index ?: cachedIndex?.takeIf { failure == null || failure == R.string.market_network_failed }
    val categories = remember(displayIndex) {
        val present = displayIndex?.entries.orEmpty().mapTo(mutableSetOf()) { it.type }
        MarketPluginType.entries.filter { it in present }
    }
    var selectedType by rememberSaveable(source?.url) { mutableStateOf<MarketPluginType?>(null) }
    val filter = selectedType?.takeIf { categories.size > 1 && it in categories }
    LaunchedEffect(displayIndex, filter) {
        if (displayIndex != null && filter == null) selectedType = null
    }
    val expired by produceState(displayIndex != null && System.currentTimeMillis() > displayIndex.expiresAtEpochMs, displayIndex) {
        value = false
        if (displayIndex != null) {
            val remaining = displayIndex.expiresAtEpochMs - System.currentTimeMillis()
            if (remaining >= 0) delay(remaining + 1)
            value = true
        }
    }
    // Hold only the selection. Always resolve the entry, compatibility and action from the live index.
    var selectedId by remember(source, focus, query, filter) { mutableStateOf<String?>(null) }
    val canStage = index != null && !blocked && !expired && !loading && !staging && failure == null
    val entries = remember(displayIndex, query, filter, stats, sortOrder, focus) {
        val needle = query.trim()
        val filtered = displayIndex?.entries.orEmpty().filter { item ->
            if (focus != null) focus.matches(item)
            else (filter == null || item.type == filter) && item.searchableTexts(stats[item.id]).any { it.contains(needle, true) }
        }
        sortMarketEntries(filtered, stats, sortOrder)
    }
    val topBarPad = io.github.bytejuno.thetacore.settings.LocalSettingsTopBarPadding.current.calculateTopPadding()
    val sidePadding = settingsContentInset()
    if (staging) {
        Column(
            Modifier.fillMaxWidth().padding(start = sidePadding, end = sidePadding, top = topBarPad + 6.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Text(stringResource(R.string.market_downloading))
            ThetaLinearProgress(Modifier.fillMaxWidth())
            ThetaTextButton(onClick = cancel) { Text(stringResource(R.string.cancel)) }
        }
    }
    LazyColumn(
        Modifier.fillMaxWidth()
            .then(if (tokens.hyper) Modifier.scrollEndHaptic().overScrollVertical() else Modifier),
        contentPadding = PaddingValues(
            start = sidePadding,
            end = sidePadding,
            top = (if (staging) 10.dp else topBarPad + 10.dp),
            bottom = 24.dp,
        ),
        verticalArrangement = Arrangement.spacedBy(tokens.contentGap),
    ) {
        if (notices.isNotEmpty()) item { Column { MarketNotices(notices, reenable) } }
        if (source == null) item {
            PluginEmptyState(
                R.drawable.ic_drawer_plugins,
                title = stringResource(if (isCustomSource) R.string.market_invalid else R.string.market_empty_title),
                message = stringResource(R.string.market_empty_detail),
                actionLabel = stringResource(R.string.market_configure),
                actionEnabled = !staging,
                onAction = configure,
            )
        } else item {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Text(
                    stringResource(if (isCustomSource) R.string.market_custom else R.string.market_official),
                    Modifier.weight(1f).padding(horizontal = 4.dp),
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                ThetaIconButton(onClick = configure, enabled = !staging) {
                    Icon(thetaIconPainter(R.drawable.ic_drawer_settings), stringResource(R.string.market_configure))
                }
                ThetaIconButton(onClick = refresh, enabled = !loading && !refreshing && !staging) {
                    Icon(thetaIconPainter(R.drawable.ic_chat_refresh), stringResource(R.string.market_refresh))
                }
                if (stats.isNotEmpty() && focus == null) {
                    MarketSortMenu(sortOrder) { sortOrder = it }
                }
            }
        }
        if (loading) item {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(stringResource(R.string.market_loading))
                ThetaLinearProgress(Modifier.fillMaxWidth())
            }
        } else if (refreshing) item {
            ThetaLinearProgress(Modifier.fillMaxWidth())
        }
        if (staleFailure != null && index == null && displayIndex != null && !expired) item {
            PluginCard {
                Text(stringResource(R.string.market_stale_cache_notice),
                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                ThetaTonalButton(onClick = refresh, enabled = !loading && !refreshing && !staging) {
                    Text(stringResource(R.string.market_retry_action))
                }
            }
        }
        if (extraSourceErrorCount > 0) item {
            Text(stringResource(R.string.market_extra_source_errors, extraSourceErrorCount),
                Modifier.padding(horizontal = 12.dp), style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.error)
        }
        if (failure != null || expired) item {
            val resolvedFailure = when {
                expired && failure == null -> R.string.market_expired
                !isCustomSource && failure == R.string.market_signature_failed -> R.string.market_official_signature_failed
                !isCustomSource && failure == R.string.market_load_failed -> R.string.market_official_load_failed
                else -> failure ?: R.string.market_expired
            }
            PluginCard {
                Text(
                    stringResource(if (isCustomSource) R.string.market_error_custom_title else R.string.market_error_official_title),
                    style = MaterialTheme.typography.titleSmall,
                    color = MaterialTheme.colorScheme.error,
                )
                Text(stringResource(resolvedFailure), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
                FlowRow(horizontalArrangement = Arrangement.spacedBy(tokens.smallGap)) {
                    ThetaTonalButton(onClick = refresh, enabled = !loading && !refreshing && !staging) {
                        Text(stringResource(R.string.market_retry_action))
                    }
                }
            }
        }
        if (blocked) item { Text(stringResource(R.string.market_recovery)) }
        if (error != null) item { Text(strings.get(error), color = MaterialTheme.colorScheme.error) }
        if (displayIndex != null) {
            if (focus != null) item {
                FlowRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                    Text(strings.get(focus.title), Modifier.padding(vertical = 12.dp), style = MaterialTheme.typography.titleMedium)
                    ThetaTextButton(onClick = clearFocus, enabled = !staging) { Text(strings.get(R.string.market_show_all)) }
                }
            } else item {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    ThetaSearchField(query, { query = it }, stringResource(R.string.market_search))
                    if (categories.size > 1) FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(tokens.smallGap),
                        verticalArrangement = Arrangement.spacedBy(tokens.smallGap),
                    ) {
                        (listOf(null) + categories).forEach { type ->
                            PluginFilterItem(filter == type, stringResource(type.label())) { selectedType = type }
                        }
                    }
                }
            }
            if (entries.isEmpty() && !loading) item {
                PluginEmptyState(R.drawable.ic_chat_search, stringResource(R.string.market_no_matches))
            }
            items(entries, key = { it.id }) { entry ->
                val offer = marketOffer(entry, inventory.find { it.id == entry.id })
                val info = stats[entry.id]
                val name = entry.localizedName(info, strings.locale)
                PluginEntryCard(Modifier.thetaSelectionMotion(Triple(focus, filter, sortOrder))) {
                    PluginEntryRow(
                        name = name,
                        icon = PluginIconSpec(entry.id, entry.type, preview = info?.iconBase64),
                        subtitle = listOfNotNull(stringResource(entry.type.label()),
                            offer.version?.version?.takeUnless { offer.action == R.string.market_update })
                            .joinToString(stringResource(R.string.remote_separator)),
                        actionLabel = stringResource(R.string.plugin_page_about, name),
                        onOpen = { selectedId = entry.id },
                    ) {
                        MarketAction(offer, canStage) { stage(entry.id, it) }
                    }
                    MarketStatus(offer)
                }
            }
        }
    }
    val selected = selectedId?.let { id -> entries.firstOrNull { it.id == id } }
    if (selected != null && displayIndex != null) {
        val dismiss = { selectedId = null }
        MarketIntroduction(
            selected, displayIndex.reviewModel, marketOffer(selected, inventory.find { it.id == selected.id }),
            stats[selected.id], canStage, dismiss,
            stage = { version -> dismiss(); stage(selected.id, version) },
            open = { openMarketLink(context, it) },
        )
    } else if (selectedId != null) {
        SideEffect { selectedId = null }
    }
}

@Composable
private fun MarketSortMenu(selected: MarketSortOrder, onSelect: (MarketSortOrder) -> Unit) {
    var show by remember { mutableStateOf(false) }
    Box {
        ThetaIconButton(onClick = { show = true }) {
            Icon(thetaIconPainter(R.drawable.ic_session_more), stringResource(R.string.plugin_page_sort))
        }
        ThetaDropdownMenu(expanded = show, onDismissRequest = { show = false }) {
            MarketSortOrder.entries.forEach { order ->
                ThetaMenuItem(
                    text = { Text(stringResource(order.label())) },
                    leadingIcon = if (selected == order) {
                        { Icon(thetaIconPainter(R.drawable.ic_chat_check), null) }
                    } else null,
                    onClick = { show = false; onSelect(order) },
                )
            }
        }
    }
}

private fun MarketPluginType?.label() = when (this) {
    MarketPluginType.CODE -> R.string.plugins_filter_code
    MarketPluginType.DATA -> R.string.plugins_filter_data
    MarketPluginType.HOOK -> R.string.market_hook
    MarketPluginType.SCRIPT -> R.string.market_script
    null -> R.string.plugins_filter_all
}

private fun MarketSortOrder.label() = when (this) {
    MarketSortOrder.DEFAULT -> R.string.market_sort_default
    MarketSortOrder.MOST_DOWNLOADED -> R.string.market_sort_downloads
    MarketSortOrder.RECENTLY_UPDATED -> R.string.market_sort_updated
}

private data class MarketOffer(
    val version: MarketVersionEntry?,
    val action: Int,
    val reason: String?,
    val hybrid: Boolean,
    val previous: Long?,
)

private fun marketOffer(entry: MarketPluginEntry, installed: MarketInventoryItem?): MarketOffer {
    val compatible = entry.versions.filter { it.apiLevel <= THETA_API_LEVEL }
    val version = compatible.filterNot { it.revocation.revoked }.maxByOrNull { it.versionCode }
        ?: compatible.maxByOrNull { it.versionCode }
    val withdrawal = if (entry.revocation.revoked) entry.revocation else version?.revocation?.takeIf { it.revoked }
    val isHybridUpgrade = installed != null &&
        installed.type == MarketPluginType.HOOK &&
        entry.type == MarketPluginType.CODE
    val typeCompatible = installed == null || installed.type == entry.type || isHybridUpgrade
    val action = when {
        withdrawal != null -> R.string.market_revoked
        version == null || !typeCompatible -> R.string.market_incompatible
        installed == null -> R.string.install
        isHybridUpgrade -> R.string.market_update
        installed.version >= version.versionCode -> R.string.market_installed
        else -> R.string.market_update
    }
    return MarketOffer(version, action, withdrawal?.reason, isHybridUpgrade, installed?.version)
}

@Composable
private fun MarketAction(offer: MarketOffer, available: Boolean, primary: Boolean = false, stage: (Long) -> Unit) {
    val version = offer.version
    if (version != null && (offer.action == R.string.install || offer.action == R.string.market_update)) {
        if (primary) ThetaPrimaryButton(onClick = { stage(version.versionCode) }, enabled = available,
            modifier = Modifier.fillMaxWidth()) {
            Text(stringResource(offer.action))
        } else ThetaTonalButton(onClick = { stage(version.versionCode) }, enabled = available) {
            Text(stringResource(offer.action))
        }
    } else {
        SettingsStatusBadge(stringResource(offer.action), positive = offer.action == R.string.market_installed)
    }
}

@Composable
private fun MarketStatus(offer: MarketOffer) {
    val colors = MaterialTheme.colorScheme
    offer.reason?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = colors.error) }
    if (offer.action == R.string.market_update && offer.version != null && offer.previous != null) {
        Text(
            if (offer.hybrid) stringResource(R.string.market_version_hybrid_upgrade, offer.version.version)
            else stringResource(R.string.market_version_upgrade, offer.previous, offer.version.version),
            style = MaterialTheme.typography.labelMedium, color = colors.primary,
        )
    }
}

@Composable
private fun MarketIntroduction(
    entry: MarketPluginEntry, model: MarketReviewModel, offer: MarketOffer, stats: MarketPluginStats?,
    available: Boolean, dismiss: () -> Unit, stage: (Long) -> Unit, open: (String) -> Boolean,
) {
    val strings = uiStrings()
    val version = offer.version
    val colors = MaterialTheme.colorScheme
    var linkFailed by remember(entry) { mutableStateOf(false) }
    ThetaBottomSheet(onDismissRequest = dismiss, skipPartiallyExpanded = true) {
        ThetaSheetHeader(stringResource(R.string.plugin_page_intro), dismiss)
        Column(
            Modifier.fillMaxWidth().weight(1f, fill = false).verticalScroll(rememberScrollState()).padding(vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            InstallIdentity(
                entry.id, entry.type, entry.localizedName(stats, strings.locale),
                listOfNotNull(stringResource(R.string.market_by, entry.author), stringResource(entry.type.label()),
                    version?.let { stringResource(R.string.market_version, it.version) }).joinToString(stringResource(R.string.remote_separator)),
                preview = stats?.iconBase64,
            )
            Text(entry.localizedSummary(stats, strings.locale),
                style = MaterialTheme.typography.bodyMedium.copy(lineHeightStyle = EditorialLineHeightStyle))
            MarketStatus(offer)
            if (stats != null) {
                FlowRow(horizontalArrangement = Arrangement.spacedBy(14.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    val style = MaterialTheme.typography.labelMedium
                    Text(stringResource(R.string.market_stats_downloads, formatCompactCount(stats.downloads)),
                        style = style, color = colors.onSurfaceVariant)
                    stats.stars?.let { Text(stringResource(R.string.market_stats_stars, formatCompactCount(it)),
                        style = style, color = colors.onSurfaceVariant) }
                    stats.latestPublishedAtEpochMs?.let { Text(stringResource(R.string.market_stats_updated, formatMarketDate(it)),
                        style = style, color = colors.onSurfaceVariant) }
                }
            }
            SettingsCardDivider(insetStart = 0.dp)
            if (version != null) {
                val single = model == MarketReviewModel.SINGLE_MAINTAINER || entry.type == MarketPluginType.DATA
                Text(stringResource(R.string.market_reviewed), style = MaterialTheme.typography.titleSmall)
                Text(stringResource(if (single) R.string.market_single else R.string.market_dual),
                    style = MaterialTheme.typography.bodySmall, color = colors.onSurfaceVariant)
            }
            ThetaActionGroup {
                ThetaTextButton(onClick = { linkFailed = !open(version?.repositoryUrl ?: entry.repositoryUrl) }) {
                    ThetaActionLabel(stringResource(R.string.market_source), R.drawable.ic_theta_code)
                }
                ThetaTextButton(onClick = { linkFailed = !open(entry.reportUrl) }) {
                    ThetaActionLabel(stringResource(R.string.market_report), R.drawable.ic_settings_open_external)
                }
            }
            if (linkFailed) Text(stringResource(R.string.market_link_failed), color = colors.error)
        }
        Box(Modifier.fillMaxWidth().padding(vertical = 8.dp), contentAlignment = Alignment.CenterEnd) {
            MarketAction(offer, available, primary = true, stage = stage)
        }
    }
}

internal fun openMarketLink(context: Context, raw: String): Boolean {
    val address = try { marketUrl(raw) } catch (_: Exception) { return false }
    return try {
        context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(address.toString())).addCategory(Intent.CATEGORY_BROWSABLE))
        true
    } catch (_: ActivityNotFoundException) { false } catch (_: SecurityException) { false }
}

@Composable
internal fun MarketSourceDialog(
    source: MarketSource?,
    isCustomSource: Boolean,
    hasDefault: Boolean,
    dismiss: () -> Unit,
    save: (MarketSource?) -> Unit,
    extraSources: List<MarketSource> = emptyList(),
    onAddExtraSource: (MarketSource) -> Unit = {},
    onRemoveExtraSource: (String) -> Unit = {},
) {
    var url by remember(source) { mutableStateOf(source?.url.orEmpty()) }
    var key by remember(source) { mutableStateOf(source?.key.orEmpty()) }
    var extraUrl by remember { mutableStateOf("") }
    var extraKey by remember { mutableStateOf("") }
    val valid = remember(url, key) { MarketSource.parse(url, key) }
    val extraValid = remember(extraUrl, extraKey) { MarketSource.parse(extraUrl, extraKey) }
    ThetaDialog(
        title = stringResource(R.string.market_custom),
        onDismissRequest = dismiss,
        confirmLabel = stringResource(R.string.market_use),
        onConfirm = { valid?.let(save) },
        confirmEnabled = valid != null,
        dismissLabel = stringResource(R.string.cancel),
        onDismiss = dismiss,
        wide = true,
    ) {
        Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(stringResource(R.string.market_source_help))
            ThetaTextField(url, { if (it.length <= 2048) url = it }, Modifier.fillMaxWidth(), singleLine = true, label = { Text(stringResource(R.string.market_url)) })
            ThetaTextField(key, { if (it.length <= 256) key = it }, Modifier.fillMaxWidth(), maxLines = 4, label = { Text(stringResource(R.string.market_key)) })
            if (valid == null && url.isNotBlank() && key.isNotBlank()) Text(stringResource(R.string.market_invalid), color = MaterialTheme.colorScheme.error)
            if (isCustomSource) ThetaTextButton(onClick = { save(null) }) {
                Text(stringResource(if (hasDefault) R.string.market_reset_official else R.string.market_remove))
            }
            if (extraSources.isNotEmpty() || onAddExtraSource != {}) {
                SettingsCardDivider(insetStart = 0.dp)
                Text(stringResource(R.string.market_extra_sources_title), style = MaterialTheme.typography.titleSmall)
                Text(stringResource(R.string.market_extra_sources_help), style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant)
                extraSources.forEach { extra ->
                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text(extra.url, Modifier.weight(1f), style = MaterialTheme.typography.bodySmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        ThetaTextButton(onClick = { onRemoveExtraSource(extra.url) }, contentColor = MaterialTheme.colorScheme.error) {
                            Text(stringResource(R.string.market_extra_source_remove))
                        }
                    }
                }
                if (extraSources.size < MAX_EXTRA_MARKET_SOURCES) {
                    ThetaTextField(extraUrl, { if (it.length <= 2048) extraUrl = it }, Modifier.fillMaxWidth(), singleLine = true, label = { Text(stringResource(R.string.market_url)) })
                    ThetaTextField(extraKey, { if (it.length <= 256) extraKey = it }, Modifier.fillMaxWidth(), maxLines = 3, label = { Text(stringResource(R.string.market_key)) })
                    ThetaTonalButton(
                        enabled = extraValid != null,
                        onClick = {
                            extraValid?.let {
                                onAddExtraSource(it)
                                extraUrl = ""
                                extraKey = ""
                            }
                        },
                    ) { Text(stringResource(R.string.market_extra_source_add)) }
                }
            }
        }
    }
}
