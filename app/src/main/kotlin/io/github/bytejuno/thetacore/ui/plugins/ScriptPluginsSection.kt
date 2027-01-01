package io.github.bytejuno.thetacore.ui.plugins

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import io.github.bytejuno.thetacore.R
import io.github.bytejuno.thetacore.plugin.script.ManagedScriptEntry
import io.github.bytejuno.thetacore.settings.SettingsCardDivider
import io.github.bytejuno.thetacore.settings.SettingsSectionTitle
import io.github.bytejuno.thetacore.ui.theme.ThetaActionGroup
import io.github.bytejuno.thetacore.ui.theme.ThetaActionLabel
import io.github.bytejuno.thetacore.ui.theme.ThetaConfirmDialog
import io.github.bytejuno.thetacore.ui.theme.ThetaPrimaryButton
import io.github.bytejuno.thetacore.ui.theme.ThetaSecondaryButton
import io.github.bytejuno.thetacore.ui.theme.ThetaTextButton
import io.github.bytejuno.thetacore.ui.theme.ThetaExpandable
import io.github.bytejuno.thetacore.ui.theme.ThetaSwitch
import io.github.bytejuno.thetacore.uiStrings
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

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
    onRollbackScript: ((ManagedScriptEntry) -> Boolean)? = null,
    marketIcons: Map<String, String> = emptyMap(),
    marketLocales: Map<String, Map<String, io.github.bytejuno.thetacore.plugin.LocalizedPluginText>> = emptyMap(),
) {
    if (entries.isEmpty() && !showEmptyWorkbench) return
    val strings = uiStrings()
    val colors = MaterialTheme.colorScheme
    var deleting by remember { mutableStateOf<ManagedScriptEntry?>(null) }
    val scope = rememberCoroutineScope()
    var reverting by remember { mutableStateOf<ManagedScriptEntry?>(null) }
    var rolling by remember { mutableStateOf(false) }
    var rollbackFailed by remember { mutableStateOf(false) }
    reverting?.let { entry ->
        ThetaConfirmDialog(
            title = strings.get(R.string.script_restore_version),
            message = strings.get(R.string.script_restore_confirm, entry.name, entry.versionCode.toString(), entry.rollbackCode.toString()),
            confirmLabel = strings.get(R.string.script_restore_version),
            dismissLabel = strings.get(R.string.cancel),
            destructive = true,
            onConfirm = {
                reverting = null
                rolling = true
                scope.launch {
                    try {
                        rollbackFailed = !withContext(Dispatchers.IO) { runCatching { onRollbackScript?.invoke(entry) == true }.getOrDefault(false) }
                    } finally { rolling = false }
                }
            },
            onDismiss = { reverting = null },
        )
    }
    if (rollbackFailed) Text(strings.get(R.string.script_restore_failed), color = colors.error)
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
    FlowRow(
        modifier = Modifier.fillMaxWidth(),
        itemVerticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween,
    ) {
        SettingsSectionTitle(
            strings.get(if (showEmptyWorkbench) R.string.script_workbench_title else R.string.script_plugins_section_title),
        )
        ThetaTextButton(onClick = onRefresh) {
            ThetaActionLabel(strings.get(R.string.script_plugins_refresh), R.drawable.ic_chat_refresh)
        }
    }
    if (showEmptyWorkbench && (onCreateScript != null || onImportScript != null || onAskAiCreateScript != null)) {
        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            onCreateScript?.let { action ->
                ThetaPrimaryButton(onClick = action) {
                    ThetaActionLabel(strings.get(R.string.script_workbench_new), R.drawable.ic_chat_new)
                }
            }
            onImportScript?.let { action ->
                ThetaSecondaryButton(onClick = action) {
                    ThetaActionLabel(strings.get(R.string.script_workbench_import), R.drawable.ic_chat_attach)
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
        PluginEmptyState(
            R.drawable.ic_theta_script,
            strings.get(R.string.script_workbench_empty_title),
            strings.get(R.string.script_workbench_empty_desc),
        )
    }
    entries.forEach { entry ->
        key(entry.path) { ScriptPluginCard(entry, marketIcons, marketLocales, onToggle, onEditScript,
            onRunScript, { deleting = entry }, if (onRollbackScript != null && !rolling) ({ reverting = entry }) else null) }
    }
}

@Composable
private fun ScriptPluginCard(
    entry: ManagedScriptEntry,
    marketIcons: Map<String, String>,
    marketLocales: Map<String, Map<String, io.github.bytejuno.thetacore.plugin.LocalizedPluginText>>,
    onToggle: (ManagedScriptEntry) -> Unit,
    onEditScript: ((ManagedScriptEntry) -> Unit)?,
    onRunScript: ((ManagedScriptEntry) -> Unit)?,
    onDelete: () -> Unit,
    onRollback: (() -> Unit)?,
) {
    val strings = uiStrings()
    val colors = MaterialTheme.colorScheme
    val displayName = if (entry.isZipPackage) {
        io.github.bytejuno.thetacore.plugin.resolvePluginDisplayName(
            entry.name, entry.locales, marketLocales[entry.id], strings.locale,
        )
    } else entry.name
    var expanded by remember(entry.path) { mutableStateOf(false) }
    val kind = strings.get(if (entry.isZipPackage) R.string.script_plugins_kind_zip else R.string.script_plugins_kind_local)
    val toggle = strings.get(if (entry.enabled) R.string.script_plugins_disable else R.string.script_plugins_enable)
    PluginEntryCard {
        PluginEntryRow(
            name = displayName,
            icon = PluginIconSpec.script(entry, preview = marketIcons[entry.id]),
            subtitle = listOfNotNull(kind, entry.versionCode?.toString() ?: entry.interpreter)
                .joinToString(strings.get(R.string.remote_separator)),
            actionLabel = strings.get(R.string.plugin_page_manage, displayName),
            onOpen = { expanded = !expanded },
        ) {
            ThetaSwitch(
                checked = entry.enabled, onCheckedChange = { onToggle(entry) },
                modifier = Modifier.semantics { contentDescription = strings.get(R.string.toggle_plugin, toggle, displayName) },
            )
        }
        entry.shadowedBy?.let { Text(strings.get(R.string.script_shadowed, it), color = colors.error) }
        if (!entry.isZipPackage && entry.description.isNotBlank()) {
            Text(entry.description, style = MaterialTheme.typography.bodySmall, color = colors.onSurfaceVariant)
        }
        ThetaExpandable(expanded, spacing = 8.dp) {
            Text(entry.toolKey, style = MaterialTheme.typography.bodySmall)
            Text(
                text = strings.get(R.string.script_plugins_path_label, entry.path),
                style = MaterialTheme.typography.labelSmall,
                color = colors.onSurfaceVariant,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
            SettingsCardDivider(insetStart = 0.dp)
            ThetaActionGroup {
                if (entry.rollbackCode != null && onRollback != null) {
                    ThetaTextButton(onClick = onRollback) { Text(strings.get(R.string.script_restore_version)) }
                }
                if (onRunScript != null && entry.enabled && entry.shadowedBy == null) {
                    ThetaTextButton(onClick = { onRunScript(entry) }) {
                        Text(strings.get(R.string.script_workbench_run))
                    }
                }
                if (!entry.isZipPackage && onEditScript != null) {
                    ThetaTextButton(onClick = { onEditScript(entry) }) {
                        ThetaActionLabel(strings.get(R.string.script_workbench_edit), R.drawable.ic_chat_edit)
                    }
                }
                ThetaTextButton(onClick = onDelete, contentColor = colors.error) {
                    Text(strings.get(R.string.script_plugins_delete))
                }
            }
        }
    }
}
