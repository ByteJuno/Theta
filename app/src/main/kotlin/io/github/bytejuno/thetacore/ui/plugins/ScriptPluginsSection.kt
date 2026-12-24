package io.github.bytejuno.thetacore.ui.plugins

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import io.github.bytejuno.thetacore.settings.SettingsCardDivider
import io.github.bytejuno.thetacore.ui.theme.ThetaConfirmDialog
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import io.github.bytejuno.thetacore.R
import io.github.bytejuno.thetacore.plugin.script.ManagedScriptEntry
import io.github.bytejuno.thetacore.settings.SettingsSectionTitle
import io.github.bytejuno.thetacore.ui.theme.ThetaTextButton
import io.github.bytejuno.thetacore.uiStrings

/**
 * Displays installed compilation-free script ZIP packages and local hot-reload scripts
 * on the Extensions screen without disturbing S1 empty-state expectations.
 */
@Composable
internal fun ScriptPluginsSection(
    entries: List<ManagedScriptEntry>,
    onToggle: (ManagedScriptEntry) -> Unit,
    onRefresh: () -> Unit,
    onDelete: (ManagedScriptEntry) -> Unit,
) {
    if (entries.isEmpty()) return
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
        SettingsSectionTitle(strings.get(R.string.script_plugins_section_title))
        ThetaTextButton(onClick = onRefresh) {
            Text(strings.get(R.string.script_plugins_refresh))
        }
    }
    entries.forEach { entry ->
        PluginCard {
            PluginPackageHeading(entry.name, entry.toolKey)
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
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                ThetaTextButton(onClick = { onToggle(entry) }) {
                    Text(
                        strings.get(
                            if (entry.enabled) R.string.script_plugins_disable
                            else R.string.script_plugins_enable,
                        ),
                    )
                }
                ThetaTextButton(onClick = { deleting = entry }) {
                    Text(
                        strings.get(R.string.script_plugins_delete),
                        color = colors.error,
                    )
                }
            }
        }
    }
}
