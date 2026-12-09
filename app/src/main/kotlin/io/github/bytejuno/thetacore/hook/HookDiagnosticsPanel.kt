package io.github.bytejuno.thetacore.hook

import androidx.compose.runtime.setValue
import androidx.compose.runtime.getValue
import io.github.bytejuno.thetacore.settings.SettingsCardDivider
import io.github.bytejuno.thetacore.ui.theme.ThetaLinearProgress
import io.github.bytejuno.thetacore.R
import io.github.bytejuno.thetacore.settings.SettingsStatusBadge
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
import androidx.compose.material3.TextButton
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

/** Embed in host UI. No publication or scope request occurs just by displaying this panel. */
@Composable
fun HookDiagnosticsPanel() {
    val strings = uiStrings()
    val context = LocalContext.current.applicationContext
    val scope = rememberCoroutineScope()
    val status by HookHost.status.collectAsState()
    val published by HookHost.publishedHooks.collectAsState()
    var reviewed by remember { mutableStateOf<HookImport?>(null) }
    var busy by remember { mutableStateOf(false) }
    var targetSettingsError by remember { mutableStateOf<String?>(null) }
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
    }
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        if (busy) ThetaLinearProgress(Modifier.fillMaxWidth())
        Text(strings.get(R.string.hook_open_title), style = MaterialTheme.typography.titleSmall)
        Text(strings.get(status), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Text(strings.get(R.string.hook_trust_notice), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            ThetaPrimaryButton(enabled = !busy, onClick = { picker.launch(arrayOf("application/vnd.android.package-archive", "application/octet-stream")) }) {
                Text(strings.get(R.string.inspect_hook_apk))
            }
            ThetaSecondaryButton(enabled = !busy, onClick = {
                try { systemPicker.launch(arrayOf("application/vnd.android.package-archive", "application/octet-stream")) }
                catch (error: Exception) { HookHost.fail(error) }
            }) { Text(strings.get(R.string.system_document_picker)) }
        }
        reviewed?.let { value ->
            val signerLabel = value.signers.ifBlank { strings.get(R.string.hook_signer_unsigned) }
            SettingsCardDivider(insetStart = 0.dp)
            Text(strings.get(R.string.hook_package_metadata, value.descriptor.id, value.descriptor.version, value.descriptor.target, signerLabel),
                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            Text(strings.get(R.string.hook_publish_notice), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            ThetaPrimaryButton(enabled = !busy, onClick = {
                busy = true
                val action = HookHost.beginAction()
                // Enter try/finally before a disposed UI scope can skip the coroutine body.
                scope.launch(start = CoroutineStart.UNDISPATCHED) {
                    try {
                        HookHost.runAction(action) {
                            val grant = HookHost.requestScope(value.descriptor.target, action)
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
                Column(Modifier.fillMaxWidth().padding(vertical = 4.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Row(
                        Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            strings.get(R.string.hook_item_metadata, item.id, item.version, item.target),
                            Modifier.weight(1f),
                            style = MaterialTheme.typography.bodyMedium,
                        )
                        SettingsStatusBadge(
                            strings.get(if (item.enabled) R.string.hook_state_enabled else R.string.hook_state_disabled),
                            positive = item.enabled,
                        )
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
                        TextButton(onClick = {
                            targetSettingsError = if (openTargetAppSettings(context, item.target)) null else item.target
                        }) { Text(strings.get(R.string.hook_open_target_settings)) }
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
        TextButton(onClick = {
            targetSettingsError = if (openTargetAppSettings(context, HOOK_TARGET)) null else HOOK_TARGET
        }) { Text(strings.get(R.string.target_settings)) }
        Text(strings.get(R.string.hook_recovery_notice), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}
