package io.github.bytejuno.thetacore.ui.plugins

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import io.github.bytejuno.thetacore.R
import io.github.bytejuno.thetacore.plugin.script.ManagedScriptEntry
import io.github.bytejuno.thetacore.settings.SettingsCardDivider
import io.github.bytejuno.thetacore.settings.SettingsEmptyStateCard
import io.github.bytejuno.thetacore.settings.SettingsSectionTitle
import io.github.bytejuno.thetacore.ui.theme.ThetaConfirmDialog
import io.github.bytejuno.thetacore.ui.theme.ThetaPrimaryButton
import io.github.bytejuno.thetacore.ui.theme.ThetaSecondaryButton
import io.github.bytejuno.thetacore.ui.theme.ThetaTextButton
import io.github.bytejuno.thetacore.uiStrings

/**
 * Displays installed compilation-free script ZIP packages and local hot-reload scripts.
 * When [showEmptyWorkbench] is false (default on ALL/CODE tabs), stays hidden when empty
 * so S1 empty-state expectations are preserved.
 */
@Composable
internal fun ScriptPluginsSection(
    entries: List<ManagedScriptEntry>,
    onToggle: (ManagedScriptEntry) -> Unit,
    onRefresh: () -> Unit,
    onDelete: (ManagedScriptEntry) -> Unit,
    showEmptyWorkbench: Boolean = false,
    onCreateScript: (() -> Unit)? = null,
    onEditScript: ((ManagedScriptEntry) -> Unit)? = null,
    onRunScript: ((ManagedScriptEntry) -> Unit)? = null,
    onImportScript: (() -> Unit)? = null,
    onAskAiCreateScript: (() -> Unit)? = null,
) {
    if (entries.isEmpty() && !showEmptyWorkbench) return
    val strings = uiStrings()
    val colors = MaterialTheme.colorScheme
    var deleting by remember { mutableStateOf<ManagedScriptEntry?>(null) }
    deleting?.let { entry ->
        ThetaConfirmDialog(
            title = strings.get(R.string.batch_d_script_delete_title),
            message = strings.get(R.string.batch_d_script_delete_message, entry.name),
            confirmLabel = strings.get(R.string.script_plugins_delete),
            dismissLabel = strings.get(R.string.cancel),
            destructive = true,
            onConfirm = { deleting = null; onDelete(entry) },
            onDismiss = { deleting = null },
        )
    }
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween,
    ) {
        SettingsSectionTitle(
            strings.get(if (showEmptyWorkbench) R.string.script_workbench_title else R.string.script_plugins_section_title),
        )
        ThetaTextButton(onClick = onRefresh) {
            Text(strings.get(R.string.script_plugins_refresh))
        }
    }
    if (showEmptyWorkbench && (onCreateScript != null || onImportScript != null || onAskAiCreateScript != null)) {
        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            onCreateScript?.let { action ->
                ThetaPrimaryButton(onClick = action) {
                    Text(strings.get(R.string.script_workbench_new))
                }
            }
            onImportScript?.let { action ->
                ThetaSecondaryButton(onClick = action) {
                    Text(strings.get(R.string.script_workbench_import))
                }
            }
            onAskAiCreateScript?.let { action ->
                ThetaSecondaryButton(onClick = action) {
                    Text(strings.get(R.string.script_workbench_ask_ai))
                }
            }
        }
    }
    if (entries.isEmpty() && showEmptyWorkbench) {
        SettingsEmptyStateCard(
            R.drawable.ic_drawer_plugins,
            strings.get(R.string.script_workbench_empty_title),
            strings.get(R.string.script_workbench_empty_desc),
        )
    }
    entries.forEach { entry ->
        PluginCard {
            PluginPackageHeading(entry.name, entry.toolKey, PluginIconSpec.script(entry))
            PluginBadge(strings.get(if (entry.isZipPackage) R.string.script_plugins_kind_zip else R.string.script_plugins_kind_local))
            if (entry.description.isNotBlank()) {
                Text(
                    text = entry.description,
                    style = MaterialTheme.typography.bodySmall,
                    color = colors.onSurfaceVariant,
                )
            }
            Text(
                text = strings.get(R.string.script_plugins_path_label, entry.path),
                style = MaterialTheme.typography.labelSmall,
                color = colors.onSurfaceVariant,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
            SettingsCardDivider(insetStart = 0.dp)
            FlowRow(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                ThetaTextButton(onClick = { onToggle(entry) }) {
                    Text(
                        strings.get(
                            if (entry.enabled) R.string.script_plugins_disable
                            else R.string.script_plugins_enable,
                        ),
                    )
                }
                if (onRunScript != null) {
                    ThetaTextButton(onClick = { onRunScript(entry) }) {
                        Text(strings.get(R.string.script_workbench_run))
                    }
                }
                if (!entry.isZipPackage && onEditScript != null) {
                    ThetaTextButton(onClick = { onEditScript(entry) }) {
                        Text(strings.get(R.string.script_workbench_edit))
                    }
                }
                ThetaTextButton(onClick = { deleting = entry }, contentColor = colors.error) {
                    Text(strings.get(R.string.script_plugins_delete))
                }
            }
        }
    }
}
