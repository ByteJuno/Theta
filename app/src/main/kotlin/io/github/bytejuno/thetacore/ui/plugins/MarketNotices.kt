package io.github.bytejuno.thetacore.ui.plugins

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import io.github.bytejuno.thetacore.R
import io.github.bytejuno.thetacore.ui.theme.ThetaTextButton
import io.github.bytejuno.thetacore.uiFailure
import io.github.bytejuno.thetacore.plugin.*
import io.github.bytejuno.thetacore.plugin.market.*
import io.github.bytejuno.thetacore.ui.theme.ThetaCheckbox
import kotlinx.coroutines.CancellationException

internal data class MarketInventoryItem(val id: String, val name: String, val type: MarketPluginType,
    val version: Long, val previousVersion: Long?, val enabled: Boolean, val canEnable: Boolean)

internal fun marketInventory(
    code: List<ManagedPlugin>,
    data: List<ManagedDataRecord>,
    blocked: Boolean,
    hooks: List<io.github.bytejuno.thetacore.hook.PublishedHook> = emptyList(),
    scripts: List<io.github.bytejuno.thetacore.plugin.script.ManagedScriptEntry> = emptyList(),
    marketLocales: Map<String, Map<String, LocalizedPluginText>> = emptyMap(),
    locale: java.util.Locale = java.util.Locale.getDefault(),
): List<MarketInventoryItem> {
    val result = linkedMapOf<String, MarketInventoryItem>()
    code.forEach { plugin ->
        // Before first activation of an update, the old runtime may have been withdrawn.
        // The update record survives a restart that clears the in-memory runtime.
        val pending = plugin.updateObservation?.takeIf { it.to == plugin.manifest.versionCode && it.startedAt == null }
        val displayName = resolvePluginDisplayName(
            plugin.manifest.name, plugin.manifest.locales, marketLocales[plugin.manifest.id], locale,
        )
        result[plugin.manifest.id] = MarketInventoryItem(
            plugin.manifest.id, displayName, MarketPluginType.CODE, plugin.manifest.versionCode,
            plugin.runtime?.version ?: pending?.from, plugin.enabled, !plugin.pendingDelete && !plugin.busy,
        )
    }
    data.forEach { item ->
        val manifest = item.record.selection?.manifest
        val displayName = manifest?.let {
            resolvePluginDisplayName(it.name, it.locales, marketLocales[item.id], locale)
        } ?: item.id
        result.putIfAbsent(
            item.id,
            MarketInventoryItem(
                item.id, displayName, MarketPluginType.DATA,
                item.state.version, null, item.state.enabled, !blocked && item.canEnable,
            ),
        )
    }
    scripts.filter { it.isZipPackage }.forEach { script ->
        val displayName = resolvePluginDisplayName(
            script.name, script.locales, marketLocales[script.id], locale,
        )
        result.putIfAbsent(
            script.id,
            MarketInventoryItem(
                script.id, displayName, MarketPluginType.SCRIPT, checkNotNull(script.versionCode),
                null, script.enabled, !blocked,
            ),
        )
    }
    // Deduplicate multi-target Hook slots by plugin ID (prefer enabled slot, then highest version),
    // and skip hooks already owned by an installed CODE/hybrid package.
    hooks.groupBy { it.id }.forEach { (id, slots) ->
        if (id in result) return@forEach
        val representative = slots.sortedWith(
            compareByDescending<io.github.bytejuno.thetacore.hook.PublishedHook> { it.enabled }
                .thenByDescending { it.version },
        ).first()
        result[id] = MarketInventoryItem(
            representative.id, representative.id, MarketPluginType.HOOK,
            representative.version, null, slots.any { it.enabled }, true,
        )
    }
    return result.values.toList()
}

internal data class DisabledMarketPlugin(val installed: MarketInventoryItem, val reason: String)

@Composable
internal fun marketNotices(manager: PluginManager, inventory: List<MarketInventoryItem>): List<DisabledMarketPlugin> {
    val disabled = inventory.filterNot { it.enabled }
    val revision = if (disabled.isEmpty()) 0L else manager.market.revision
    var notices by remember(manager, disabled, revision) { mutableStateOf(emptyList<DisabledMarketPlugin>()) }
    LaunchedEffect(manager, disabled, revision) {
        notices = disabled.mapNotNull { item ->
            try {
                manager.marketNotice(item.id)?.takeIf { it.applied && it.type == item.type &&
                    (it.versionCode == item.version || it.versionCode == item.previousVersion) }?.reason?.let { DisabledMarketPlugin(item, it) }
            } catch (cancelled: CancellationException) { throw cancelled }
            catch (e: Exception) { uiFailure(e); null }
        }
    }
    return notices
}

@Composable
internal fun MarketNotices(notices: List<DisabledMarketPlugin>, reenable: (MarketInventoryItem) -> Unit) {
    notices.forEach { (item, reason) ->
        PluginCard {
            Text(stringResource(R.string.market_disabled_name, item.name), style = MaterialTheme.typography.titleMedium)
            Text(reason, style = MaterialTheme.typography.bodyMedium)
            ThetaTextButton(onClick = { reenable(item) }, enabled = item.canEnable) { Text(stringResource(R.string.market_reenable)) }
        }
    }
}

@Composable
internal fun MarketAuthorityConsent(session: PluginImportSession, checked: Boolean, change: (Boolean) -> Unit) {
    if (session.marketConfirmation == null) return
    Row(Modifier.fillMaxWidth().heightIn(min = 48.dp).toggleable(checked, role = Role.Checkbox, onValueChange = change),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        ThetaCheckbox(checked, onCheckedChange = null)
        Text(stringResource(R.string.market_authority))
    }
}
