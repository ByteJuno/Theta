package io.github.bytejuno.thetacore.hook

import androidx.compose.runtime.setValue
import androidx.compose.runtime.getValue
import io.github.bytejuno.thetacore.settings.SettingsCardDivider
import io.github.bytejuno.thetacore.ui.theme.ThetaLinearProgress
import io.github.bytejuno.thetacore.ui.plugins.PluginIcon
import io.github.bytejuno.thetacore.ui.plugins.PluginIconSpec
import io.github.bytejuno.thetacore.plugin.market.MarketPluginType
import io.github.bytejuno.thetacore.R
import io.github.bytejuno.thetacore.UiStrings
import io.github.bytejuno.thetacore.sdk.HookRuntimeState
import io.github.bytejuno.thetacore.sdk.HookSlotStatus
import io.github.bytejuno.thetacore.settings.SettingsStatusBadge
import io.github.bytejuno.thetacore.ui.theme.ThetaTextButton
import io.github.bytejuno.thetacore.uiStrings

import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import io.github.bytejuno.thetacore.ui.theme.ThetaPrimaryButton
import io.github.bytejuno.thetacore.ui.theme.ThetaSecondaryButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

internal fun hookStatusBadgeLabel(strings: UiStrings, status: HookSlotStatus?, enabled: Boolean, publishedVersion: Long): String {
    if (!enabled) return strings.get(R.string.hook_state_disabled)
    if (status == null) return strings.get(R.string.hook_state_enabled)
    return when (status.state) {
        HookRuntimeState.ACTIVE -> strings.get(R.string.hook_runtime_active, status.loadedVersionCode ?: publishedVersion)
        HookRuntimeState.PENDING_RESTART -> {
            val loaded = status.loadedVersionCode
            if (loaded != null && loaded > 0L && loaded != publishedVersion && status.keepRunningOnUpdate) {
                strings.get(R.string.hook_runtime_pending_kept_active, loaded, publishedVersion)
            } else if (status.requiresReboot) {
                strings.get(R.string.hook_runtime_pending_restart_reboot, publishedVersion)
            } else {
                strings.get(R.string.hook_runtime_pending_restart_app, publishedVersion)
            }
        }
        HookRuntimeState.SCOPE_MISSING -> strings.get(
            R.string.hook_runtime_scope_missing,
            HookTargetPolicy.canonicalScopeFor(status.target),
        )
        HookRuntimeState.QUARANTINED -> strings.get(R.string.hook_runtime_quarantined)
        HookRuntimeState.CIRCUIT_OPEN -> strings.get(R.string.hook_runtime_circuit_open)
        HookRuntimeState.ERROR -> strings.get(R.string.hook_runtime_error)
        HookRuntimeState.DISABLED -> strings.get(R.string.hook_state_disabled)
        HookRuntimeState.NOT_PUBLISHED -> strings.get(R.string.hook_runtime_not_published)
        HookRuntimeState.UNKNOWN -> strings.get(R.string.hook_runtime_unknown)
    }
}

/** Embed in host UI. No publication or scope request occurs just by displaying this panel. */
@Composable
fun HookDiagnosticsPanel(marketIcons: Map<String, String> = emptyMap()) {
    val strings = uiStrings()
    val context = LocalContext.current.applicationContext
    val scope = rememberCoroutineScope()
    val status by HookHost.status.collectAsState()
    val published by HookHost.publishedHooks.collectAsState()
    val hookStatuses by HookHost.hookStatuses.collectAsState()
    val statusByTarget = remember(hookStatuses) { hookStatuses.associateBy { it.target } }
    var reviewed by remember { mutableStateOf<HookImport?>(null) }
    var busy by remember { mutableStateOf(false) }
    var targetSettingsError by remember { mutableStateOf<String?>(null) }
    var expandedLogs by remember { mutableStateOf<Set<String>>(emptySet()) }
    val inspectSelection: (Uri?) -> Unit = { uri ->
        if (uri != null && !busy) {
            busy = true
            reviewed = null
            scope.launch {
                try { reviewed = withContext(Dispatchers.IO) { HookHost.inspect(context, uri) } }
                catch (error: kotlinx.coroutines.CancellationException) { throw error }
                catch (error: Throwable) { HookHost.fail(error) }
                finally { busy = false }
            }
        }
    }
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument(), inspectSelection)
    val systemPicker = rememberLauncherForActivityResult(HookDocumentPicker(), inspectSelection)
    LaunchedEffect(Unit) {
        withContext(Dispatchers.IO) { HookHost.loadRegistry(context) }
        try { HookHost.connect() }
        catch (error: kotlinx.coroutines.CancellationException) { throw error }
        catch (error: Throwable) { HookHost.fail(error) }
        runCatching { HookHost.refreshRuntimeStatus(context) }
    }
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        if (busy) ThetaLinearProgress(Modifier.fillMaxWidth())
        Text(strings.get(R.string.hook_open_title), style = MaterialTheme.typography.titleSmall)
        Text(strings.get(status), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Text(strings.get(R.string.hook_system_scope_hint), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Text(strings.get(R.string.hook_trust_notice), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            ThetaPrimaryButton(enabled = !busy, onClick = { picker.launch(arrayOf("application/vnd.android.package-archive", "application/octet-stream")) }) {
                Text(strings.get(R.string.inspect_hook_apk))
            }
            ThetaSecondaryButton(enabled = !busy, onClick = {
                try { systemPicker.launch(arrayOf("application/vnd.android.package-archive", "application/octet-stream")) }
                catch (error: Exception) { HookHost.fail(error) }
            }) { Text(strings.get(R.string.system_document_picker)) }
            ThetaSecondaryButton(enabled = !busy, onClick = {
                busy = true
                scope.launch {
                    try { HookHost.refreshRuntimeStatus(context) }
                    finally { busy = false }
                }
            }) { Text(strings.get(R.string.hook_refresh_status)) }
        }
        reviewed?.let { value ->
            val signerLabel = value.signers.ifBlank { strings.get(R.string.hook_signer_unsigned) }
            SettingsCardDivider(insetStart = 0.dp)
            Text(strings.get(R.string.hook_package_metadata, value.descriptor.id, value.descriptor.version, value.descriptor.displayTargets, signerLabel),
                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            Text(strings.get(R.string.hook_publish_notice), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            ThetaPrimaryButton(enabled = !busy, onClick = {
                busy = true
                val action = HookHost.beginAction()
                // Enter try/finally before a disposed UI scope can skip the coroutine body.
                scope.launch(start = CoroutineStart.UNDISPATCHED) {
                    try {
                        HookHost.runAction(action) {
                            val grant = HookHost.requestScopes(value.descriptor.targets, action)
                            currentCoroutineContext().ensureActive()
                            HookHost.publish(context, value, grant)
                        }
                    } finally { busy = false }
                }
            }) { Text(strings.get(R.string.publish_hook_apk)) }
        }
        SettingsCardDivider(insetStart = 0.dp)
        Text(strings.get(R.string.hook_published_title), style = MaterialTheme.typography.titleSmall)
        if (published.isEmpty()) {
            Text(strings.get(R.string.hook_published_empty), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        } else {
            published.forEachIndexed { index, item ->
                if (index > 0) SettingsCardDivider(insetStart = 0.dp)
                val runtimeStatus = statusByTarget[item.target]
                val badgeLabel = hookStatusBadgeLabel(strings, runtimeStatus, item.enabled, item.version)
                val isPositive = runtimeStatus?.state == HookRuntimeState.ACTIVE || (runtimeStatus == null && item.enabled)
                val logsVisible = item.target in expandedLogs
                Column(Modifier.fillMaxWidth().padding(vertical = 4.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Row(
                        Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        PluginIcon(PluginIconSpec(item.id, MarketPluginType.HOOK, preview = marketIcons[item.id]))
                        Text(
                            strings.get(R.string.hook_item_metadata, item.id, item.version, item.target),
                            Modifier.weight(1f),
                            style = MaterialTheme.typography.bodyMedium,
                        )
                        SettingsStatusBadge(badgeLabel, positive = isPositive)
                    }
                    runtimeStatus?.lastError?.takeIf { it.isNotBlank() }?.let { err ->
                        Text(err, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
                    }
                    if (runtimeStatus?.state == HookRuntimeState.PENDING_RESTART && runtimeStatus.requiresReboot) {
                        Text(strings.get(R.string.hook_reboot_required_notice),
                            style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        if (item.enabled) {
                            ThetaSecondaryButton(onClick = {
                                val action = HookHost.beginAction()
                                scope.launch(start = CoroutineStart.UNDISPATCHED) {
                                    HookHost.runAction(action) { HookHost.disableTarget(context, item.target, action) }
                                }
                            }) { Text(strings.get(R.string.hook_disable_one)) }
                        } else {
                            ThetaSecondaryButton(onClick = {
                                val action = HookHost.beginAction()
                                scope.launch(start = CoroutineStart.UNDISPATCHED) {
                                    HookHost.runAction(action) { HookHost.enableTarget(context, item.target, action) }
                                }
                            }) { Text(strings.get(R.string.hook_enable_one)) }
                        }
                        if (runtimeStatus?.state in setOf(HookRuntimeState.QUARANTINED, HookRuntimeState.CIRCUIT_OPEN, HookRuntimeState.ERROR)) {
                            ThetaSecondaryButton(onClick = {
                                val action = HookHost.beginAction()
                                scope.launch(start = CoroutineStart.UNDISPATCHED) {
                                    HookHost.runAction(action) { HookHost.resetQuarantine(context, item.target, action) }
                                }
                            }) { Text(strings.get(R.string.hook_reset_quarantine)) }
                        }
                        ThetaTextButton(onClick = {
                            targetSettingsError = if (openTargetAppSettings(context, item.target)) null else item.target
                        }) { Text(strings.get(R.string.hook_open_target_settings)) }
                        val logs = runtimeStatus?.diagnosticLogs.orEmpty()
                        if (logs.isNotEmpty()) {
                            ThetaTextButton(onClick = {
                                expandedLogs = if (logsVisible) expandedLogs - item.target else expandedLogs + item.target
                            }) { Text(strings.get(R.string.hook_runtime_logs_title, logs.size)) }
                        }
                    }
                    if (logsVisible) {
                        val logs = runtimeStatus?.diagnosticLogs.orEmpty()
                        logs.forEach { line ->
                            Text(line, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                    }
                }
            }
        }
        targetSettingsError?.let { missing ->
            Text(strings.get(R.string.hook_target_settings_unavailable, missing), color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
        }
        SettingsCardDivider(insetStart = 0.dp)
        // Disable remains available during scope wait/publication. Capture intent on Main
        // without taking the remote-IO lock; an older approval cannot re-enable afterward.
        ThetaSecondaryButton(onClick = {
            val action = HookHost.beginAction()
            scope.launch(start = CoroutineStart.UNDISPATCHED) {
                HookHost.runAction(action) { HookHost.disable(action) }
            }
        }) { Text(strings.get(R.string.disable_hook)) }
        ThetaTextButton(onClick = {
            targetSettingsError = if (openTargetAppSettings(context, HOOK_TARGET)) null else HOOK_TARGET
        }) { Text(strings.get(R.string.target_settings)) }
        Text(strings.get(R.string.hook_recovery_notice), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}
