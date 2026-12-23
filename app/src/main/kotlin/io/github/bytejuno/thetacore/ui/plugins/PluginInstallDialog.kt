package io.github.bytejuno.thetacore.ui.plugins

import androidx.compose.runtime.setValue
import androidx.compose.runtime.getValue
import androidx.compose.foundation.layout.padding
import io.github.bytejuno.thetacore.settings.SettingsCard
import io.github.bytejuno.thetacore.settings.SettingsSectionTitle
import io.github.bytejuno.thetacore.settings.SettingsCardDivider
import io.github.bytejuno.thetacore.settings.SettingsCodeBlock
import androidx.compose.ui.semantics.Role
import androidx.compose.foundation.selection.toggleable
import androidx.compose.ui.unit.dp
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import io.github.bytejuno.thetacore.R
import io.github.bytejuno.thetacore.plugin.HostEnvironmentStatus
import io.github.bytejuno.thetacore.plugin.PluginImportSession
import io.github.bytejuno.thetacore.plugin.StagedPlugin
import io.github.bytejuno.thetacore.ui.theme.ThetaCheckbox
import io.github.bytejuno.thetacore.ui.theme.ThetaDialog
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
    onConfirm: (allowCodeOnlyRollback: Boolean, marketAuthorityAcknowledged: Boolean, publishEmbeddedHook: Boolean) -> Unit,
    onDismiss: () -> Unit,
) {
    val strings = uiStrings()
    var authority by remember(plugin) { mutableStateOf(false) }
    // This consent belongs to this exact staged confirmation, never to the ID.
    var allowCodeOnlyRollback by remember(plugin, importSession) { mutableStateOf(false) }
    var publishEmbeddedHook by remember(plugin, importSession) { mutableStateOf(plugin.embeddedHook != null) }
    val sourceLabel = importSession.marketConfirmation?.version?.repositoryUrl
        ?: strings.get(R.string.plugin_install_source_local)
    ThetaDialog(
        title = strings.get(R.string.install_title, plugin.manifest.name, plugin.manifest.version),
        onDismissRequest = onDismiss,
        confirmLabel = strings.get(R.string.install),
        onConfirm = { onConfirm(isUpdate && allowCodeOnlyRollback, authority, plugin.embeddedHook != null && publishEmbeddedHook) },
        confirmEnabled = importSession.marketConfirmation == null || authority,
        dismissLabel = strings.get(R.string.cancel),
        onDismiss = onDismiss,
    ) {
        Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            SettingsSectionTitle(strings.get(R.string.batch_d_install_package))
            SettingsCard {
                Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text(strings.get(R.string.install_activation_notice, plugin.manifest.id))
                    Text(strings.get(R.string.plugin_install_version_code, plugin.manifest.version, plugin.manifest.versionCode))
                    Text(strings.get(R.string.plugin_install_source_label, sourceLabel))
                }
            }
            plugin.embeddedHook?.let { hook ->
                val scopeName = io.github.bytejuno.thetacore.hook.HookTargetPolicy.canonicalScopeFor(hook.target)
                SettingsSectionTitle(strings.get(R.string.plugin_embedded_hook_section))
                SettingsCard {
                    Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text(strings.get(R.string.plugin_embedded_hook_metadata, hook.id, hook.version, hook.target, scopeName))
                        Text(strings.get(R.string.hook_system_scope_hint),
                            style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        Row(Modifier.fillMaxWidth().heightIn(min = 48.dp)
                            .toggleable(value = publishEmbeddedHook, role = Role.Checkbox, onValueChange = { publishEmbeddedHook = it }),
                            horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
                            ThetaCheckbox(checked = publishEmbeddedHook, onCheckedChange = null)
                            Text(strings.get(R.string.plugin_embedded_hook_publish_toggle))
                        }
                    }
                }
            }
            SettingsSectionTitle(strings.get(R.string.batch_d_install_access))
            SettingsCard {
                Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    PluginManifestEnvironmentSummary(
                        manifest = plugin.manifest,
                        environment = hostEnvironment,
                        onOpenAccessibility = onOpenAccessibility,
                    )
                    Text(strings.get(R.string.rollback_data_boundary))
                    if (isUpdate) {
                        Text(strings.get(R.string.observation_start_notice))
                        Row(Modifier.fillMaxWidth().heightIn(min = 48.dp)
                            .toggleable(value = allowCodeOnlyRollback, role = Role.Checkbox, onValueChange = { allowCodeOnlyRollback = it }),
                            horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
                            ThetaCheckbox(checked = allowCodeOnlyRollback, onCheckedChange = null)
                            Text(strings.get(R.string.allow_code_only_rollback))
                        }
                        if (allowCodeOnlyRollback) {
                            Text(strings.get(R.string.code_only_warning), color = MaterialTheme.colorScheme.error)
                        }
                    }
                }
            }
            SettingsSectionTitle(strings.get(R.string.batch_d_install_integrity))
            SettingsCard {
                Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    if (plugin.signers.isSigned) {
                        Text(strings.get(R.string.integrity_notice))
                        Text(strings.get(R.string.signer_digest_title))
                        plugin.signers.sha256.forEach { SettingsCodeBlock(it) }
                        Text(strings.get(R.string.open_signer_update_notice))
                    } else {
                        Text(strings.get(R.string.open_signer_status_unsigned_title))
                        Text(strings.get(R.string.open_signer_unsigned_notice))
                    }
                    SettingsCardDivider(insetStart = 0.dp)
                    MarketAuthorityConsent(importSession, authority) { authority = it }
                }
            }
        }
    }
}
