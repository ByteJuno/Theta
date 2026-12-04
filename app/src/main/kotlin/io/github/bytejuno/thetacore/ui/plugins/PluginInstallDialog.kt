package io.github.bytejuno.thetacore.ui.plugins

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Checkbox
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import io.github.bytejuno.thetacore.R
import io.github.bytejuno.thetacore.plugin.HostEnvironmentStatus
import io.github.bytejuno.thetacore.plugin.PluginImportSession
import io.github.bytejuno.thetacore.plugin.StagedPlugin
import io.github.bytejuno.thetacore.uiStrings

/**
 * Objective install confirmation dialog for code APKs (docs/DESIGN.md §3, §4).
 * Displays version, source, and signature status (SHA-256 certificate fingerprints when signed,
 * or an objective unsigned status note when unsigned) without blocking unsigned or cross-signer packages.
 */
@Composable
internal fun CodePluginInstallDialog(
    plugin: StagedPlugin,
    importSession: PluginImportSession,
    isUpdate: Boolean,
    hostEnvironment: HostEnvironmentStatus,
    onOpenAccessibility: () -> Unit,
    onConfirm: (allowCodeOnlyRollback: Boolean, marketAuthorityAcknowledged: Boolean) -> Unit,
    onDismiss: () -> Unit,
) {
    val strings = uiStrings()
    var authority by remember(plugin) { mutableStateOf(false) }
    // This consent belongs to this exact staged confirmation, never to the ID.
    var allowCodeOnlyRollback by remember(plugin, importSession) { mutableStateOf(false) }
    val sourceLabel = importSession.marketConfirmation?.version?.repositoryUrl
        ?: strings.get(R.string.plugin_install_source_local)
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(strings.get(R.string.install_title, plugin.manifest.name, plugin.manifest.version)) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                Text(strings.get(R.string.install_activation_notice, plugin.manifest.id))
                Text(strings.get(R.string.plugin_install_version_code, plugin.manifest.version, plugin.manifest.versionCode))
                Text(strings.get(R.string.plugin_install_source_label, sourceLabel))
                PluginManifestEnvironmentSummary(
                    manifest = plugin.manifest,
                    environment = hostEnvironment,
                    onOpenAccessibility = onOpenAccessibility,
                )
                Text(strings.get(R.string.rollback_data_boundary))
                if (isUpdate) {
                    Text(strings.get(R.string.observation_start_notice))
                    Row {
                        Checkbox(checked = allowCodeOnlyRollback, onCheckedChange = { allowCodeOnlyRollback = it })
                        Text(strings.get(R.string.allow_code_only_rollback))
                    }
                    if (allowCodeOnlyRollback) {
                        Text(strings.get(R.string.code_only_warning), color = MaterialTheme.colorScheme.error)
                    }
                }
                if (plugin.signers.isSigned) {
                    Text(strings.get(R.string.integrity_notice))
                    Text(strings.get(R.string.signer_digest_title))
                    plugin.signers.sha256.forEach { Text(it) }
                    Text(strings.get(R.string.open_signer_update_notice))
                } else {
                    Text(strings.get(R.string.open_signer_status_unsigned_title))
                    Text(strings.get(R.string.open_signer_unsigned_notice))
                }
                MarketAuthorityConsent(importSession, authority) { authority = it }
            }
        },
        confirmButton = {
            TextButton(
                enabled = importSession.marketConfirmation == null || authority,
                onClick = { onConfirm(isUpdate && allowCodeOnlyRollback, authority) },
            ) { Text(strings.get(R.string.install)) }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text(strings.get(R.string.cancel))
            }
        },
    )
}
