package io.github.bytejuno.thetacore.automation

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import io.github.bytejuno.thetacore.R
import io.github.bytejuno.thetacore.settings.*
import io.github.bytejuno.thetacore.ui.theme.*
import io.github.bytejuno.thetacore.uiStrings
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

@Composable
internal fun TaskNotebookScreen(task: ScheduledTask, save: suspend (ScheduledTask, TaskNotebook) -> Boolean,
    back: () -> Unit) {
    val strings = uiStrings()
    val scope = rememberCoroutineScope()
    // Retain the edit baseline as well as the draft. A result can arrive during rotation.
    var revision by rememberSaveable(task.id) { mutableStateOf(task.revision) }
    var baseline by rememberSaveable(task.id, stateSaver = notebookSaver) { mutableStateOf(task.notebook) }
    var note by rememberSaveable(task.id) { mutableStateOf(task.notebook.note) }
    var carry by rememberSaveable(task.id) { mutableStateOf(task.notebook.carryResult) }
    var clear by rememberSaveable(task.id) { mutableStateOf(false) }
    var saving by remember { mutableStateOf(false) }
    var failed by remember { mutableStateOf(false) }
    var stale by remember { mutableStateOf(false) }
    val conflict = stale || revision != task.revision || baseline != task.notebook
    val previous = baseline
    fun reload(useLatestNote: Boolean) {
        if (useLatestNote) note = task.notebook.note
        revision = task.revision
        baseline = task.notebook
        carry = task.notebook.carryResult
        clear = false
        stale = false
        failed = false
    }
    val edited = if (note.length <= TASK_NOTE_LIMIT) previous.edited(note, carry, clear) else null
    val colors = MaterialTheme.colorScheme
    SettingsPage(strings.get(R.string.task_notebook_title), back, canGoBack = !saving) {
        SettingsSectionTitle(task.name)
        if (task.notebookNeedsReview) SettingsHintText(strings.get(R.string.task_notebook_damaged))
        SettingsCard {
            Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(strings.get(R.string.task_notebook_note), style = MaterialTheme.typography.titleMedium)
                Text(strings.get(R.string.task_notebook_hint), color = colors.onSurfaceVariant,
                    style = MaterialTheme.typography.bodySmall)
                ThetaTextField(note, { note = it }, Modifier.fillMaxWidth(), enabled = !saving,
                    minLines = 3, maxLines = 7, isError = edited == null,
                    placeholder = { Text(strings.get(R.string.task_notebook_example)) })
                Text(strings.get(R.string.task_notebook_count, note.length, TASK_NOTE_LIMIT),
                    color = if (edited == null) colors.error else colors.onSurfaceVariant,
                    style = MaterialTheme.typography.bodySmall)
            }
        }
        SettingsCard {
            SettingsSwitchRow(strings.get(R.string.task_notebook_carry), carry, { carry = it },
                strings.get(R.string.task_notebook_explain, TASK_NOTE_LIMIT), enabled = !saving)
            if (previous.result.isNotEmpty() || carry) {
                SettingsCardDivider()
                Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    if (previous.result.isEmpty()) SettingsHintText(strings.get(R.string.task_notebook_waiting))
                    else if (clear || !carry) {
                        SettingsHintText(strings.get(R.string.task_notebook_removed))
                        ThetaTextButton({ clear = false; carry = true }, enabled = !saving) {
                            Text(strings.get(R.string.task_notebook_undo))
                        }
                    } else {
                        Text(strings.get(R.string.task_notebook_previous), style = MaterialTheme.typography.titleMedium)
                        Text(formattedInstant(requireNotNull(previous.updatedAt), task.schedule.zone),
                            color = colors.onSurfaceVariant, style = MaterialTheme.typography.bodySmall)
                        SelectionContainer { Text(previous.result) }
                        ThetaTextButton({ clear = true }, enabled = !saving) { Text(strings.get(R.string.task_notebook_clear)) }
                    }
                }
            }
        }
        if (task.inProgress) SettingsHintText(strings.get(R.string.task_notebook_busy))
        if (failed) Text(strings.get(R.string.automation_storage_error), color = colors.error)
        if (conflict) {
            SettingsHintText(strings.get(R.string.task_notebook_conflict))
            if (previous.note != task.notebook.note && note != task.notebook.note) {
                SettingsCard {
                    Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        Text(strings.get(R.string.task_notebook_latest), style = MaterialTheme.typography.titleMedium)
                        SelectionContainer {
                            Text(task.notebook.note.ifEmpty { strings.get(R.string.task_notebook_blank) })
                        }
                        ThetaTextButton({ reload(true) }, enabled = !saving) { Text(strings.get(R.string.task_notebook_restore)) }
                    }
                }
            }
            ThetaSecondaryButton({ reload(false) }, enabled = !saving) { Text(strings.get(R.string.task_notebook_refresh)) }
        }
        ThetaPrimaryButton(onClick = {
            if (!saving && edited != null) {
                saving = true
                failed = false
                scope.launch {
                    try {
                        if (save(task, edited)) back() else stale = true
                    } catch (cancelled: CancellationException) { throw cancelled }
                    catch (_: Exception) { failed = true }
                    finally { saving = false }
                }
            }
        }, modifier = Modifier.fillMaxWidth(), enabled = !saving && !conflict && !task.inProgress &&
            edited != null && (edited != previous || task.notebookNeedsReview)) { Text(strings.get(R.string.task_notebook_save)) }
        Spacer(Modifier.imePadding())
    }
}

private val notebookSaver = androidx.compose.runtime.saveable.listSaver<TaskNotebook, Any?>(
    save = { listOf(it.note, it.carryResult, it.result, it.updatedAt) },
    restore = { TaskNotebook(it[0] as String, it[1] as Boolean, it[2] as String, it[3] as Long?) },
)
