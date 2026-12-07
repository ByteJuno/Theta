package io.github.bytejuno.thetacore.ui.plugins

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import io.github.bytejuno.thetacore.R
import io.github.bytejuno.thetacore.plugin.script.ManagedScriptEntry
import io.github.bytejuno.thetacore.settings.SettingsSectionTitle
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
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween,
    ) {
        SettingsSectionTitle(strings.get(R.string.script_plugins_section_title))
        TextButton(onClick = onRefresh) {
            Text(strings.get(R.string.script_plugins_refresh))
        }
    }
    entries.forEach { entry ->
        PluginCard {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    Text(
                        text = entry.name,
                        style = MaterialTheme.typography.titleMedium,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Text(
                        text = entry.toolKey,
                        style = MaterialTheme.typography.labelSmall,
                        color = colors.primary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                PluginBadge(
                    strings.get(
                        if (entry.isZipPackage) R.string.script_plugins_kind_zip
                        else R.string.script_plugins_kind_local,
                    ),
                )
            }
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
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                TextButton(onClick = { onToggle(entry) }) {
                    Text(
                        strings.get(
                            if (entry.enabled) R.string.script_plugins_disable
                            else R.string.script_plugins_enable,
                        ),
                    )
                }
                TextButton(onClick = { onDelete(entry) }) {
                    Text(
                        strings.get(R.string.script_plugins_delete),
                        color = colors.error,
                    )
                }
            }
        }
    }
}
