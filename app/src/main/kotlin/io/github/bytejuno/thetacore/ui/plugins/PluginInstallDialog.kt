package io.github.bytejuno.thetacore.ui.plugins

import androidx.compose.foundation.LocalIndication
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import io.github.bytejuno.thetacore.R
import io.github.bytejuno.thetacore.hook.HookHost
import io.github.bytejuno.thetacore.plugin.EnvironmentReadiness
import io.github.bytejuno.thetacore.plugin.HostEnvironmentStatus
import io.github.bytejuno.thetacore.plugin.HostRequirementKey
import io.github.bytejuno.thetacore.plugin.LocalizedPluginText
import io.github.bytejuno.thetacore.plugin.PluginImportSession
import io.github.bytejuno.thetacore.plugin.StagedPlugin
import io.github.bytejuno.thetacore.plugin.evaluate
import io.github.bytejuno.thetacore.plugin.market.StagedHookPlugin
import io.github.bytejuno.thetacore.plugin.resolvePluginDisplayName
import io.github.bytejuno.thetacore.settings.SettingsCard
import io.github.bytejuno.thetacore.settings.SettingsCardDivider
import io.github.bytejuno.thetacore.settings.SettingsCodeBlock
import io.github.bytejuno.thetacore.ui.theme.Corner
import io.github.bytejuno.thetacore.ui.theme.LocalThetaThemeTokens
import io.github.bytejuno.thetacore.ui.theme.ThetaCheckbox
import io.github.bytejuno.thetacore.ui.theme.ThetaDialog
import io.github.bytejuno.thetacore.ui.theme.ThetaExpandChevron
import io.github.bytejuno.thetacore.ui.theme.ThetaExpandable
import io.github.bytejuno.thetacore.ui.theme.ThetaTextButton
import io.github.bytejuno.thetacore.ui.theme.hyperPressScale
import io.github.bytejuno.thetacore.ui.theme.thetaShape
import io.github.bytejuno.thetacore.uiStrings

/**
 * Streamlined install/update confirmation dialog for code APKs (docs/DESIGN.md §3, §4).
 * Surfaces only essential facts in the primary view and keeps full technical metadata,
 * certificate SHA-256 digests, and advanced rollback controls inside a collapsible section.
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
    previousVersion: String? = null,
    marketLocales: Map<String, LocalizedPluginText>? = null,
    isOfficialMarket: Boolean = false,
) {
    val strings = uiStrings()
    val tokens = LocalThetaThemeTokens.current
    val colors = MaterialTheme.colorScheme
    // This consent belongs to this exact staged confirmation, never to the ID.
    var allowCodeOnlyRollback by remember(plugin, importSession) { mutableStateOf(false) }
    var publishEmbeddedHook by remember(plugin, importSession) { mutableStateOf(plugin.embeddedHook != null) }
    var detailsExpanded by remember(plugin, importSession) { mutableStateOf(false) }

    val displayName = resolvePluginDisplayName(
        plugin.manifest.name, plugin.manifest.locales, marketLocales, strings.locale,
    )
    val isMarket = importSession.marketConfirmation != null
    val sourceLabel = importSession.marketConfirmation?.version?.repositoryUrl
        ?: strings.get(R.string.plugin_install_source_local)
    val shortSource = when {
        !isMarket -> strings.get(R.string.plugin_install_source_local_short)
        isOfficialMarket -> strings.get(R.string.plugin_install_source_official_market)
        else -> strings.get(R.string.plugin_install_source_custom_market)
    }
    val shortSig = strings.get(
        if (plugin.signers.isSigned) R.string.plugin_install_signed_short
        else R.string.plugin_install_unsigned_short,
    )
    val normalizedNewVersion = plugin.manifest.version.trimStart { it == 'v' || it == 'V' }
    val normalizedPrevVersion = previousVersion?.trimStart { it == 'v' || it == 'V' }
    val versionLine = if (isUpdate && !normalizedPrevVersion.isNullOrBlank()) {
        strings.get(R.string.plugin_install_version_upgrade_short, normalizedPrevVersion, normalizedNewVersion)
    } else {
        strings.get(R.string.plugin_install_version_short, normalizedNewVersion)
    }
    val evaluation = plugin.manifest.requires.evaluate(hostEnvironment)
    val unreadyChecks = evaluation.checks.filter { it.readiness != EnvironmentReadiness.READY }

    ThetaDialog(
        title = strings.get(
            if (isUpdate) R.string.plugin_update_dialog_title else R.string.plugin_install_dialog_title,
            displayName,
        ),
        onDismissRequest = onDismiss,
        confirmLabel = strings.get(if (isUpdate) R.string.market_update else R.string.install),
        onConfirm = {
            onConfirm(
                isUpdate && allowCodeOnlyRollback,
                isMarket,
                plugin.embeddedHook != null && publishEmbeddedHook,
            )
        },
        confirmEnabled = true,
        dismissLabel = strings.get(R.string.cancel),
        onDismiss = onDismiss,
    ) {
        Column(
            Modifier.fillMaxWidth().verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            SettingsCard {
                Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text(versionLine, style = MaterialTheme.typography.bodyLarge, fontWeight = FontWeight.Medium)
                    Text(
                        strings.get(R.string.plugin_install_summary_source_sig, shortSource, shortSig),
                        style = MaterialTheme.typography.bodySmall,
                        color = colors.onSurfaceVariant,
                    )
                    if (isUpdate) {
                        Text(
                            strings.get(R.string.plugin_install_update_restart_hint),
                            style = MaterialTheme.typography.bodySmall,
                            color = colors.onSurfaceVariant,
                        )
                    }
                }
            }
            if (unreadyChecks.isNotEmpty()) {
                SettingsCard {
                    Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text(
                            strings.get(R.string.plugin_install_env_missing_title),
                            style = MaterialTheme.typography.bodyMedium,
                            fontWeight = FontWeight.Medium,
                        )
                        FlowRow(
                            horizontalArrangement = Arrangement.spacedBy(tokens.smallGap),
                            verticalArrangement = Arrangement.spacedBy(tokens.smallGap),
                        ) {
                            unreadyChecks.forEach { check ->
                                val tag = when (check.key) {
                                    HostRequirementKey.ACCESSIBILITY -> R.string.plugin_req_accessibility_missing
                                    HostRequirementKey.SHIZUKU -> if (check.readiness == EnvironmentReadiness.DETECTED_UNVERIFIED) {
                                        R.string.plugin_req_shizuku_unverified
                                    } else {
                                        R.string.plugin_req_shizuku_missing
                                    }
                                    HostRequirementKey.ROOT -> if (check.readiness == EnvironmentReadiness.DETECTED_UNVERIFIED) {
                                        R.string.plugin_req_root_unverified
                                    } else {
                                        R.string.plugin_req_root_missing
                                    }
                                    HostRequirementKey.LSPOSED -> R.string.plugin_req_lsposed_missing
                                }
                                PluginBadge(strings.get(tag))
                            }
                        }
                        if (evaluation.missingAccessibility) {
                            ThetaTextButton(onClick = onOpenAccessibility) {
                                Text(strings.get(R.string.plugin_env_open_accessibility))
                            }
                        }
                    }
                }
            }
            plugin.embeddedHook?.let { hook ->
                SettingsCard {
                    Row(
                        Modifier.fillMaxWidth()
                            .heightIn(min = 48.dp)
                            .toggleable(
                                value = publishEmbeddedHook,
                                role = Role.Checkbox,
                                onValueChange = { publishEmbeddedHook = it },
                            )
                            .padding(horizontal = 16.dp, vertical = 10.dp),
                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        ThetaCheckbox(checked = publishEmbeddedHook, onCheckedChange = null)
                        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                            Text(
                                strings.get(R.string.plugin_embedded_hook_publish_toggle),
                                style = MaterialTheme.typography.bodyMedium,
                            )
                            Text(
                                strings.get(R.string.plugin_install_embedded_hook_target, hook.displayTargets),
                                style = MaterialTheme.typography.bodySmall,
                                color = colors.onSurfaceVariant,
                            )
                        }
                    }
                }
            }
            val detailsLabel = strings.get(
                if (isUpdate) R.string.plugin_install_technical_details_advanced
                else R.string.plugin_install_technical_details,
            )
            InstallTechnicalDetailsSection(
                label = detailsLabel,
                expanded = detailsExpanded,
                onToggle = { detailsExpanded = !detailsExpanded },
            ) {
                Text(strings.get(R.string.install_activation_notice, plugin.manifest.id), style = MaterialTheme.typography.bodySmall)
                Text(strings.get(R.string.plugin_install_version_code, plugin.manifest.version, plugin.manifest.versionCode), style = MaterialTheme.typography.bodySmall)
                Text(strings.get(R.string.plugin_install_source_label, sourceLabel), style = MaterialTheme.typography.bodySmall)
                SettingsCardDivider(insetStart = 0.dp)
                PluginManifestEnvironmentSummary(
                    manifest = plugin.manifest,
                    environment = hostEnvironment,
                    onOpenAccessibility = onOpenAccessibility,
                    showAdvisoryNotice = false,
                )
                plugin.embeddedHook?.let { hook ->
                    SettingsCardDivider(insetStart = 0.dp)
                    Text(
                        strings.get(R.string.plugin_embedded_hook_metadata, hook.id, hook.version, hook.displayTargets, hook.displayScopes),
                        style = MaterialTheme.typography.bodySmall,
                    )
                    Text(
                        strings.get(R.string.hook_system_scope_hint),
                        style = MaterialTheme.typography.bodySmall,
                        color = colors.onSurfaceVariant,
                    )
                }
                SettingsCardDivider(insetStart = 0.dp)
                if (plugin.signers.isSigned) {
                    Text(strings.get(R.string.integrity_notice), style = MaterialTheme.typography.bodySmall)
                    Text(strings.get(R.string.signer_digest_title), style = MaterialTheme.typography.bodySmall)
                    plugin.signers.sha256.forEach { SettingsCodeBlock(it) }
                    Text(strings.get(R.string.open_signer_update_notice), style = MaterialTheme.typography.bodySmall, color = colors.onSurfaceVariant)
                } else {
                    Text(strings.get(R.string.open_signer_status_unsigned_title), style = MaterialTheme.typography.bodySmall, fontWeight = FontWeight.Medium)
                    Text(strings.get(R.string.open_signer_unsigned_notice), style = MaterialTheme.typography.bodySmall, color = colors.onSurfaceVariant)
                }
                if (isUpdate) {
                    SettingsCardDivider(insetStart = 0.dp)
                    Text(strings.get(R.string.rollback_data_boundary), style = MaterialTheme.typography.bodySmall)
                    Text(strings.get(R.string.observation_start_notice), style = MaterialTheme.typography.bodySmall, color = colors.onSurfaceVariant)
                    Row(
                        Modifier.fillMaxWidth()
                            .heightIn(min = 48.dp)
                            .toggleable(
                                value = allowCodeOnlyRollback,
                                role = Role.Checkbox,
                                onValueChange = { allowCodeOnlyRollback = it },
                            ),
                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        ThetaCheckbox(checked = allowCodeOnlyRollback, onCheckedChange = null)
                        Text(strings.get(R.string.allow_code_only_rollback), style = MaterialTheme.typography.bodySmall)
                    }
                    if (allowCodeOnlyRollback) {
                        Text(
                            strings.get(R.string.code_only_warning),
                            style = MaterialTheme.typography.bodySmall,
                            color = colors.error,
                        )
                    }
                }
            }
            MarketAuthorityNotice(importSession)
        }
    }
}

@Composable
internal fun MarketHookInstallDialog(
    hookStage: StagedHookPlugin,
    importSession: PluginImportSession,
    onConfirm: (marketAuthorityAcknowledged: Boolean) -> Unit,
    onDismiss: () -> Unit,
) {
    val strings = uiStrings()
    val colors = MaterialTheme.colorScheme
    var detailsExpanded by remember(hookStage, importSession) { mutableStateOf(false) }
    val signerLabel = hookStage.hook.signers.ifBlank { strings.get(R.string.hook_signer_unsigned) }
    val normalizedVersion = hookStage.version.version.trimStart { it == 'v' || it == 'V' }
    ThetaDialog(
        title = strings.get(R.string.market_hook_confirm_title, hookStage.entry.name),
        onDismissRequest = onDismiss,
        confirmLabel = strings.get(R.string.market_hook_install_action),
        onConfirm = { onConfirm(importSession.marketConfirmation != null) },
        confirmEnabled = true,
        dismissLabel = strings.get(R.string.cancel),
        onDismiss = onDismiss,
    ) {
        Column(
            Modifier.fillMaxWidth().verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            SettingsCard {
                Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text(
                        strings.get(R.string.plugin_install_version_short, normalizedVersion),
                        style = MaterialTheme.typography.bodyLarge,
                        fontWeight = FontWeight.Medium,
                    )
                    Text(
                        strings.get(R.string.plugin_install_embedded_hook_target, hookStage.hook.descriptor.target),
                        style = MaterialTheme.typography.bodySmall,
                        color = colors.onSurfaceVariant,
                    )
                    Text(
                        strings.get(R.string.market_hook_confirm_notice),
                        style = MaterialTheme.typography.bodySmall,
                        color = colors.onSurfaceVariant,
                    )
                }
            }
            if (!HookHost.isConnected) {
                Text(
                    strings.get(R.string.market_hook_framework_required),
                    style = MaterialTheme.typography.bodySmall,
                    color = colors.error,
                )
            }
            InstallTechnicalDetailsSection(
                label = strings.get(R.string.plugin_install_technical_details),
                expanded = detailsExpanded,
                onToggle = { detailsExpanded = !detailsExpanded },
            ) {
                Text(
                    strings.get(
                        R.string.market_hook_confirm_metadata,
                        hookStage.hook.descriptor.id,
                        hookStage.version.version,
                        hookStage.hook.descriptor.version,
                        hookStage.hook.descriptor.target,
                        hookStage.version.repositoryUrl,
                        signerLabel,
                    ),
                    style = MaterialTheme.typography.bodySmall,
                )
            }
            MarketAuthorityNotice(importSession)
        }
    }
}

@Composable
internal fun InstallTechnicalDetailsSection(
    label: String,
    expanded: Boolean,
    onToggle: () -> Unit,
    content: @Composable () -> Unit,
) {
    val tokens = LocalThetaThemeTokens.current
    val colors = MaterialTheme.colorScheme
    val source = remember { MutableInteractionSource() }
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Row(
            Modifier.fillMaxWidth()
                .hyperPressScale(true, source)
                .clip(thetaShape(Corner.CONTROL))
                .clickable(
                    interactionSource = source,
                    indication = if (tokens.hyper) null else LocalIndication.current,
                    onClick = onToggle,
                )
                .heightIn(min = 48.dp)
                .padding(horizontal = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Text(
                label,
                Modifier.weight(1f),
                style = MaterialTheme.typography.bodyMedium,
                color = colors.onSurfaceVariant,
            )
            ThetaExpandChevron(expanded)
        }
        ThetaExpandable(expanded) {
            SettingsCard {
                Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    content()
                }
            }
        }
    }
}
