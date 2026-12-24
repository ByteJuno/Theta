package io.github.bytejuno.thetacore.ui.plugins

import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.Alignment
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
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import io.github.bytejuno.thetacore.R
import io.github.bytejuno.thetacore.UiText
import io.github.bytejuno.thetacore.uiStrings
import io.github.bytejuno.thetacore.plugin.market.*
import io.github.bytejuno.thetacore.sdk.THETA_API_LEVEL
import io.github.bytejuno.thetacore.ui.theme.LocalThetaThemeTokens
import io.github.bytejuno.thetacore.ui.theme.ThetaDialog
import io.github.bytejuno.thetacore.ui.theme.ThetaLinearProgress
import io.github.bytejuno.thetacore.ui.theme.ThetaPrimaryButton
import io.github.bytejuno.thetacore.ui.theme.ThetaTextField
import io.github.bytejuno.thetacore.ui.theme.ThetaTonalButton
import top.yukonga.miuix.kmp.utils.overScrollVertical
import top.yukonga.miuix.kmp.utils.scrollEndHaptic
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.CoroutineStart

@Composable
internal fun MarketDiscoverRoute(catalog: MarketCatalog, inventory: List<MarketInventoryItem>, notices: List<DisabledMarketPlugin>,
    reenable: (MarketInventoryItem) -> Unit, staging: Boolean, blocked: Boolean, error: UiText?,
    stage: (String, Long) -> Unit, cancel: () -> Unit) {
    val source = catalog.source
    var editing by remember { mutableStateOf(false) }
    var refresh by remember { mutableIntStateOf(0) }
    val scope = rememberCoroutineScope()
    LaunchedEffect(catalog, source, catalog.isCustomSource, refresh) { if (source != null) catalog.refresh(source) }
    MarketDiscoverContent(source, catalog.isCustomSource, catalog.index, catalog.loading, catalog.failure, inventory, notices, reenable,
        staging, blocked, error, stage, cancel, { editing = true }, { refresh++ })
    if (editing) MarketSourceDialog(source.takeIf { catalog.isCustomSource }, catalog.isCustomSource, catalog.defaultSource != null, { editing = false }) {
        editing = false
        scope.launch(start = CoroutineStart.UNDISPATCHED) { catalog.configure(it) }
    }
}

@Composable
internal fun MarketDiscoverContent(source: MarketSource?, isCustomSource: Boolean, index: MarketIndex?, loading: Boolean, failure: Int?,
    inventory: List<MarketInventoryItem>, notices: List<DisabledMarketPlugin>, reenable: (MarketInventoryItem) -> Unit,
    staging: Boolean, blocked: Boolean, error: UiText?, stage: (String, Long) -> Unit, cancel: () -> Unit,
    configure: () -> Unit, refresh: () -> Unit) {
    val tokens = LocalThetaThemeTokens.current
    val context = LocalContext.current
    val strings = uiStrings()
    var query by remember { mutableStateOf("") }
    var filter by remember { mutableStateOf<MarketPluginType?>(null) }
    val expired by produceState(index != null && System.currentTimeMillis() > index.expiresAtEpochMs, index) {
        value = false
        if (index != null) {
            val remaining = index.expiresAtEpochMs - System.currentTimeMillis()
            if (remaining >= 0) delay(remaining + 1)
            value = true
        }
    }
    val entries = remember(index, query, filter) { index?.entries.orEmpty().filter { item ->
        (filter == null || item.type == filter) && listOf(item.name, item.id, item.author, item.summary).any { it.contains(query.trim(), true) }
    } }
    if (staging) {
        Column(Modifier.fillMaxWidth().padding(horizontal = tokens.pageInset), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(stringResource(R.string.market_downloading))
            ThetaLinearProgress(Modifier.fillMaxWidth())
            TextButton(onClick = cancel) { Text(stringResource(R.string.cancel)) }
        }
    }
    LazyColumn(
        Modifier.fillMaxWidth()
            .then(if (tokens.hyper) Modifier.scrollEndHaptic().overScrollVertical() else Modifier),
        contentPadding = PaddingValues(horizontal = tokens.pageInset, vertical = 10.dp),
        verticalArrangement = Arrangement.spacedBy(tokens.contentGap),
    ) {
        if (notices.isNotEmpty()) item { Column { MarketNotices(notices, reenable) } }
        if (source == null) item {
            PluginCard {
                Text(stringResource(if (isCustomSource) R.string.market_invalid else R.string.market_empty_title), style = MaterialTheme.typography.titleMedium)
                Text(stringResource(R.string.market_empty_detail))
                ThetaTonalButton(onClick = configure) { Text(stringResource(R.string.market_configure)) }
            }
        } else item {
            Column(Modifier.fillMaxWidth()) {
                Text(stringResource(if (isCustomSource) R.string.market_custom else R.string.market_official),
                    Modifier.padding(horizontal = 12.dp), style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant)
                FlowRow(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                    TextButton(onClick = configure, enabled = !staging) { Text(stringResource(R.string.market_configure)) }
                    TextButton(onClick = refresh, enabled = !loading && !staging) { Text(stringResource(R.string.market_refresh)) }
                }
            }
        }
        if (loading) item {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(stringResource(R.string.market_loading))
                ThetaLinearProgress(Modifier.fillMaxWidth())
            }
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
                    ThetaTonalButton(onClick = refresh, enabled = !loading && !staging) {
                        Text(stringResource(R.string.market_retry_action))
                    }
                }
            }
        }
        if (blocked) item { Text(stringResource(R.string.market_recovery)) }
        if (error != null) item { Text(strings.get(error), color = MaterialTheme.colorScheme.error) }
        if (index != null) {
            item {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    ThetaTextField(query, { query = it }, Modifier.fillMaxWidth(), singleLine = true,
                        containerColor = if (tokens.hyper && MaterialTheme.colorScheme.surface.luminance() >= 0.5f)
                            MaterialTheme.colorScheme.surfaceContainerLowest else null,
                        leadingIcon = { Icon(painterResource(R.drawable.ic_chat_search), null, Modifier.size(18.dp)) },
                        trailingIcon = if (query.isNotEmpty()) { { IconButton(onClick = { query = String() }) {
                            Icon(painterResource(R.drawable.ic_chat_remove_image), strings.get(R.string.chat_search_clear), Modifier.size(18.dp))
                        } } } else null,
                        placeholder = { Text(stringResource(R.string.market_search)) })
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(tokens.smallGap),
                        verticalArrangement = Arrangement.spacedBy(tokens.smallGap),
                    ) {
                        (listOf(null) + MarketPluginType.entries).forEach { type ->
                            PluginFilterItem(filter == type, stringResource(type.label())) { filter = type }
                        }
                    }
                }
            }
            if (entries.isEmpty()) item { Text(stringResource(R.string.market_no_matches)) }
            items(entries, key = { it.id }) { entry ->
                val installed = inventory.find { it.id == entry.id }
                MarketListing(entry, index.reviewModel, installed, !blocked && !expired && !loading && !staging && failure == null,
                    stage, { openMarketLink(context, it) })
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

@Composable
private fun MarketListing(entry: MarketPluginEntry, model: MarketReviewModel, installed: MarketInventoryItem?, available: Boolean,
    stage: (String, Long) -> Unit, open: (String) -> Boolean) {
    // Prefer the latest installable version. If every compatible version was withdrawn, explain why.
    val version = remember(entry) {
        val compatible = entry.versions.filter { it.apiLevel <= THETA_API_LEVEL }
        compatible.filterNot { it.revocation.revoked }.maxByOrNull { it.versionCode } ?: compatible.maxByOrNull { it.versionCode }
    }
    val withdrawal = if (entry.revocation.revoked) entry.revocation else version?.revocation?.takeIf { it.revoked }
    val action = when {
        withdrawal != null -> R.string.market_revoked
        version == null || (installed != null && installed.type != entry.type) -> R.string.market_incompatible
        installed == null -> R.string.install
        installed.version >= version.versionCode -> R.string.market_installed
        else -> R.string.market_update
    }
    var linkFailed by remember(entry) { mutableStateOf(false) }
    PluginCard {
        Text(entry.name, style = MaterialTheme.typography.titleMedium, maxLines = 2, overflow = TextOverflow.Ellipsis)
        Text(entry.summary, style = MaterialTheme.typography.bodyMedium, maxLines = 3, overflow = TextOverflow.Ellipsis)
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp), itemVerticalAlignment = Alignment.CenterVertically) {
            PluginBadge(stringResource(entry.type.label()))
            Text(stringResource(R.string.market_by, entry.author), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        if (version != null) {
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(stringResource(R.string.market_version, version.version), style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                Text(stringResource(R.string.market_reviewed), style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                val single = model == MarketReviewModel.SINGLE_MAINTAINER || entry.type == MarketPluginType.DATA
                Text(stringResource(if (single) R.string.market_single else R.string.market_dual), style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
        withdrawal?.reason?.let { Text(it, color = MaterialTheme.colorScheme.error) }
        ThetaPrimaryButton(onClick = { version?.let { stage(entry.id, it.versionCode) } },
            enabled = available && action in listOf(R.string.install, R.string.market_update)) { Text(stringResource(action)) }
        FlowRow {
            TextButton(onClick = { linkFailed = !open(version?.repositoryUrl ?: entry.repositoryUrl) }) { Text(stringResource(R.string.market_source)) }
            TextButton(onClick = { linkFailed = !open(entry.reportUrl) }) { Text(stringResource(R.string.market_report)) }
        }
        if (linkFailed) Text(stringResource(R.string.market_link_failed), color = MaterialTheme.colorScheme.error)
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
internal fun MarketSourceDialog(source: MarketSource?, isCustomSource: Boolean, hasDefault: Boolean, dismiss: () -> Unit, save: (MarketSource?) -> Unit) {
    var url by remember(source) { mutableStateOf(source?.url.orEmpty()) }
    var key by remember(source) { mutableStateOf(source?.key.orEmpty()) }
    val valid = remember(url, key) { MarketSource.parse(url, key) }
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
            if (isCustomSource) TextButton(onClick = { save(null) }) {
                Text(stringResource(if (hasDefault) R.string.market_reset_official else R.string.market_remove))
            }
        }
    }
}
