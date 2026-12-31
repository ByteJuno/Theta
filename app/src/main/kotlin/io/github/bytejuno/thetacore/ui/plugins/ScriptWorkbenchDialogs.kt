package io.github.bytejuno.thetacore.ui.plugins

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import io.github.bytejuno.thetacore.R
import io.github.bytejuno.thetacore.plugin.script.ManagedScriptEntry
import io.github.bytejuno.thetacore.plugin.script.SCRIPT_WORKBENCH_DEFAULT_ARGS
import io.github.bytejuno.thetacore.plugin.script.SCRIPT_WORKBENCH_DEFAULT_EXT
import io.github.bytejuno.thetacore.plugin.script.SCRIPT_WORKBENCH_DEFAULT_NAME
import io.github.bytejuno.thetacore.plugin.script.SCRIPT_WORKBENCH_LANGS
import io.github.bytejuno.thetacore.plugin.script.ScriptMetadataParser
import io.github.bytejuno.thetacore.plugin.script.ScriptPluginManager
import io.github.bytejuno.thetacore.plugin.script.copyScriptOutputToClipboard
import io.github.bytejuno.thetacore.plugin.script.runScriptEntryForTest
import io.github.bytejuno.thetacore.plugin.script.scriptStarterTemplate
import io.github.bytejuno.thetacore.settings.SettingsCodeBlock
import io.github.bytejuno.thetacore.ui.theme.ThetaDialog
import io.github.bytejuno.thetacore.ui.theme.ThetaExpandable
import io.github.bytejuno.thetacore.ui.theme.ThetaLinearProgress
import io.github.bytejuno.thetacore.ui.theme.ThetaPrimaryButton
import io.github.bytejuno.thetacore.ui.theme.ThetaSegmentedTabs
import io.github.bytejuno.thetacore.ui.theme.ThetaTextButton
import io.github.bytejuno.thetacore.ui.theme.ThetaTextField
import io.github.bytejuno.thetacore.uiStrings
import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@Composable
internal fun ScriptEditorDialog(
    scriptManager: ScriptPluginManager,
    editing: ManagedScriptEntry?,
    onDismiss: () -> Unit,
    onSaved: () -> Unit,
) {
    val strings = uiStrings()
    val initialExt = remember(editing) {
        editing?.path?.substringAfterLast('.', SCRIPT_WORKBENCH_DEFAULT_EXT)?.lowercase()
            ?.takeIf { it in SCRIPT_WORKBENCH_LANGS } ?: SCRIPT_WORKBENCH_DEFAULT_EXT
    }
    var name by remember(editing) { mutableStateOf(editing?.name.orEmpty()) }
    var extIndex by remember(editing) { mutableStateOf(SCRIPT_WORKBENCH_LANGS.indexOf(initialExt).coerceAtLeast(0)) }
    var description by remember(editing) { mutableStateOf(editing?.description.orEmpty()) }
    var code by remember(editing) {
        mutableStateOf(
            if (editing != null) {
                runCatching { File(editing.path).readText(Charsets.UTF_8) }.getOrDefault(String())
            } else {
                scriptStarterTemplate(initialExt, SCRIPT_WORKBENCH_DEFAULT_NAME)
            },
        )
    }
    var errorText by remember { mutableStateOf<String?>(null) }
    val nameValid = ScriptMetadataParser.isValidToolName(name.trim())

    ThetaDialog(
        title = if (editing == null) strings.get(R.string.script_editor_title_new)
        else strings.get(R.string.script_editor_title_edit, editing.name),
        onDismissRequest = onDismiss,
        confirmLabel = strings.get(R.string.script_editor_save),
        confirmEnabled = nameValid && code.isNotBlank(),
        onConfirm = {
            runCatching {
                scriptManager.writeLocalScript(
                    name = name.trim(),
                    extension = SCRIPT_WORKBENCH_LANGS[extIndex],
                    content = code,
                    description = description.trim().ifEmpty { null },
                )
            }.onSuccess {
                onSaved()
            }.onFailure { err ->
                errorText = err.message ?: err.javaClass.simpleName
            }
        },
        dismissLabel = strings.get(R.string.cancel),
        onDismiss = onDismiss,
        wide = true,
    ) {
        Column(
            Modifier.fillMaxWidth().verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            ThetaTextField(
                value = name,
                onValueChange = { name = it; errorText = null },
                modifier = Modifier.fillMaxWidth(),
                singleLine = true,
                enabled = editing == null,
                isError = name.isNotBlank() && !nameValid,
                label = { Text(strings.get(R.string.script_editor_name_label)) },
                placeholder = { Text(strings.get(R.string.script_editor_name_hint)) },
                supportingText = if (name.isNotBlank() && !nameValid) {
                    { Text(strings.get(R.string.script_editor_invalid_name)) }
                } else null,
            )
            ThetaSegmentedTabs(
                labels = SCRIPT_WORKBENCH_LANGS,
                selectedIndex = extIndex,
                onSelect = { next ->
                    if (editing == null && next != extIndex) {
                        val oldTemplate = scriptStarterTemplate(SCRIPT_WORKBENCH_LANGS[extIndex], SCRIPT_WORKBENCH_DEFAULT_NAME)
                        if (code.isBlank() || code == oldTemplate) {
                            code = scriptStarterTemplate(SCRIPT_WORKBENCH_LANGS[next], name.trim().ifEmpty { SCRIPT_WORKBENCH_DEFAULT_NAME })
                        }
                    }
                    extIndex = next
                },
                enabled = editing == null,
            )
            ThetaTextField(
                value = description,
                onValueChange = { description = it },
                modifier = Modifier.fillMaxWidth(),
                singleLine = true,
                label = { Text(strings.get(R.string.script_editor_desc_label)) },
            )
            ThetaTextField(
                value = code,
                onValueChange = { code = it; errorText = null },
                modifier = Modifier.fillMaxWidth().heightIn(min = 160.dp),
                minLines = 7,
                maxLines = 18,
                label = { Text(strings.get(R.string.script_editor_code_label)) },
            )
            errorText?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error) }
        }
    }
}

@Composable
internal fun ScriptTestRunDialog(
    scriptManager: ScriptPluginManager,
    entry: ManagedScriptEntry,
    onDismiss: () -> Unit,
) {
    val strings = uiStrings()
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var argsJson by remember(entry) { mutableStateOf(SCRIPT_WORKBENCH_DEFAULT_ARGS) }
    var running by remember { mutableStateOf(false) }
    var output by remember { mutableStateOf<String?>(null) }
    var isError by remember { mutableStateOf(false) }

    ThetaDialog(
        title = strings.get(R.string.script_run_title, entry.name),
        onDismissRequest = onDismiss,
        confirmLabel = strings.get(R.string.close),
        onConfirm = onDismiss,
        wide = true,
    ) {
        Column(
            Modifier.fillMaxWidth().verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            ThetaTextField(
                value = argsJson,
                onValueChange = { argsJson = it },
                modifier = Modifier.fillMaxWidth(),
                minLines = 2,
                maxLines = 6,
                label = { Text(strings.get(R.string.script_run_args_label)) },
            )
            ThetaPrimaryButton(
                enabled = !running,
                onClick = {
                    scope.launch {
                        running = true
                        output = null
                        isError = false
                        val outcome = withContext(Dispatchers.IO) {
                            runCatching { runScriptEntryForTest(scriptManager, entry, argsJson) }
                        }
                        outcome.onSuccess { res ->
                            isError = res.isError
                            output = res.text.ifBlank { res.structured?.toString().orEmpty() }
                        }.onFailure { err ->
                            isError = true
                            output = err.message ?: err.javaClass.simpleName
                        }
                        running = false
                    }
                },
            ) {
                Text(strings.get(if (running) R.string.script_run_running else R.string.script_run_execute))
            }
            ThetaExpandable(running) { ThetaLinearProgress(Modifier.fillMaxWidth()) }
            output?.let { text ->
                PluginCard {
                    Text(
                        strings.get(if (isError) R.string.script_run_status_err else R.string.script_run_status_ok),
                        style = MaterialTheme.typography.labelMedium,
                        color = if (isError) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.primary,
                    )
                    Text(strings.get(R.string.script_run_output_label), style = MaterialTheme.typography.labelSmall)
                    SettingsCodeBlock(text.ifBlank { strings.get(R.string.script_run_output_empty) })
                    ThetaTextButton(onClick = { copyScriptOutputToClipboard(context, text) }) {
                        Text(strings.get(R.string.script_run_copy_output))
                    }
                }
            }
        }
    }
}
