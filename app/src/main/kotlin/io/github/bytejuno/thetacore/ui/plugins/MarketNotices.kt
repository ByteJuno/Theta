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
import io.github.bytejuno.thetacore.uiFailure
import io.github.bytejuno.thetacore.plugin.*
import io.github.bytejuno.thetacore.plugin.market.*
import kotlinx.coroutines.CancellationException

internal data class MarketInventoryItem(val id: String, val name: String, val type: MarketPluginType,
    val version: Long, val runningVersion: Long?, val enabled: Boolean, val canEnable: Boolean)

internal fun marketInventory(code: List<ManagedPlugin>, data: List<ManagedDataRecord>, blocked: Boolean) =
    code.map { MarketInventoryItem(it.manifest.id, it.manifest.name, MarketPluginType.CODE, it.manifest.versionCode,
        it.runtime?.version, it.enabled, !it.pendingDelete && !it.busy) } +
    data.map { MarketInventoryItem(it.id, it.record.selection?.manifest?.name ?: it.id, MarketPluginType.DATA,
        it.state.version, null, it.state.enabled, !blocked && it.canEnable) }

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
                    (it.versionCode == item.version || it.versionCode == item.runningVersion) }?.reason?.let { DisabledMarketPlugin(item, it) }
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
            TextButton(onClick = { reenable(item) }, enabled = item.canEnable) { Text(stringResource(R.string.market_reenable)) }
        }
    }
}

@Composable
internal fun MarketAuthorityConsent(session: PluginImportSession, checked: Boolean, change: (Boolean) -> Unit) {
    if (session.marketConfirmation == null) return
    Row(Modifier.fillMaxWidth().heightIn(min = 48.dp).toggleable(checked, role = Role.Checkbox, onValueChange = change),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        Checkbox(checked, onCheckedChange = null)
        Text(stringResource(R.string.market_authority))
    }
}
