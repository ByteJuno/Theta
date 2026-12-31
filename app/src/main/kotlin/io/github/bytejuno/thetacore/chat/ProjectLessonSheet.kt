package io.github.bytejuno.thetacore.chat

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import io.github.bytejuno.thetacore.R
import io.github.bytejuno.thetacore.agent.ledger.SessionGroup
import io.github.bytejuno.thetacore.subagent.Subtask
import io.github.bytejuno.thetacore.ui.theme.*
import io.github.bytejuno.thetacore.uiStrings
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

internal class TaskLessonTarget(val session: String, val group: SessionGroup, val save: SaveLesson)

@Composable
internal fun TaskLessonAction(number: Int, row: Subtask, target: TaskLessonTarget) {
    val group = target.group
    // The enclosing row is keyed by batch and task. Never reuse the editor across sources or projects.
    key(target.session, group.id, group.createdAt, number, row.childId, row.output) {
        var reviewing by remember { mutableStateOf(false) }
        ThetaTextButton(onClick = { reviewing = true }, modifier = Modifier.fillMaxWidth()) {
            ThetaActionLabel(uiStrings().get(R.string.lesson_add), R.drawable.ic_project_closed)
        }
        if (reviewing) ProjectLessonSheet(target.session, group, row.output, target.save, taskNumber = number) {
            reviewing = false
        }
    }
}

@Composable
internal fun ProjectLessonSheet(session: String, group: SessionGroup, source: String, save: SaveLesson,
    taskNumber: Int? = null, close: () -> Unit) {
    val strings = uiStrings()
    val scope = rememberCoroutineScope()
    val openedSession = remember { session }
    var target by remember { mutableStateOf(group) }
    // The message menu normally dismisses the sheet on a session or project switch.
    if (openedSession != session || !target.sameLessonProject(group)) return
    // Never silently truncate long replies or persist unreviewed text in saved instance state.
    val capacity = remember(target) { target.lessonCapacity() }
    // Excerpt mode is an opening decision: more space must not repopulate an edited draft.
    // A tool result is reference material, never a pre-approved future instruction, even if short.
    val excerpt = remember(source, taskNumber) { taskNumber != null || source.length > LESSON_LIMIT * 2 || lessonLength(source) > capacity }
    var note by remember(source, taskNumber) { mutableStateOf(if (excerpt) String() else source) }
    var saving by remember { mutableStateOf(false) }
    var conflict by remember { mutableStateOf(false) }
    var failed by remember { mutableStateOf(false) }
    val canReview = !saving && target != group
    val stale = conflict || canReview
    val check = remember(target, note) { target.checkLesson(note) }
    val valid = check == LessonCheck.READY
    val length = remember(note) { lessonLength(note) }
    val tooLong = length > capacity || note.length > LESSON_LIMIT * 2
    var expanded by remember(group) { mutableStateOf(false) }
    ThetaBottomSheet(onDismissRequest = { if (!saving) close() }, skipPartiallyExpanded = true) {
        Column(Modifier.fillMaxWidth().navigationBarsPadding()) {
            ThetaSheetHeader(strings.get(R.string.lesson_target, target.name), close, enabled = !saving,
                navigationLabel = strings.get(R.string.cancel))
            Column(Modifier.weight(1f, fill = false).verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text(strings.get(R.string.lesson_scope), style = MaterialTheme.typography.bodyMedium)
                if (group.instructions.isNotBlank()) {
                    ThetaDisclosureRow(strings.get(if (expanded) R.string.lesson_hide_instructions
                        else R.string.lesson_show_instructions), expanded) { expanded = !expanded }
                    if (expanded) SelectionContainer {
                        Text(group.instructions, Modifier.fillMaxWidth().heightIn(max = 140.dp).verticalScroll(rememberScrollState()),
                            style = MaterialTheme.typography.bodySmall)
                    }
                }
                if (capacity == 0) {
                    Text(strings.get(R.string.lesson_full), color = MaterialTheme.colorScheme.onSurfaceVariant)
                } else if (excerpt) {
                    Text(if (taskNumber == null) strings.get(R.string.lesson_extract) else strings.get(R.string.lesson_task_excerpt, taskNumber),
                        style = MaterialTheme.typography.labelLarge)
                    SelectionContainer {
                        Text(source, Modifier.fillMaxWidth().heightIn(max = 140.dp).verticalScroll(rememberScrollState()),
                            style = MaterialTheme.typography.bodySmall)
                    }
                }
                if (capacity > 0 || note.isNotEmpty()) {
                    // Never leave the previous excerpt ready to save when a paste exceeds the limit.
                    ThetaTextField(note, { note = it; failed = false },
                        Modifier.fillMaxWidth(), enabled = !saving, readOnly = capacity == 0, minLines = 3, maxLines = 7,
                        isError = tooLong && capacity > 0,
                        label = { Text(strings.get(R.string.lesson_label, capacity)) })
                    Text(strings.get(R.string.project_count, length, capacity),
                        Modifier.align(androidx.compose.ui.Alignment.End), style = MaterialTheme.typography.labelMedium,
                        color = if (tooLong && capacity > 0) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant)
                }
                if (stale || failed || (capacity > 0 && !valid && note.isNotBlank())) Text(strings.get(when {
                    canReview -> R.string.project_conflict
                    conflict -> R.string.lesson_wait_for_update
                    failed -> R.string.project_failed
                    tooLong -> R.string.lesson_shorten
                    check == LessonCheck.DUPLICATE -> R.string.lesson_duplicate
                    else -> R.string.lesson_invalid
                }), color = MaterialTheme.colorScheme.error)
                if (canReview) {
                    ThetaTextButton(onClick = {
                        if (!saving && target != group) {
                            target = group
                            conflict = false
                            failed = false
                        }
                    }) { Text(strings.get(R.string.lesson_review_latest, group.name)) }
                }
            }
            ThetaPrimaryButton(modifier = Modifier.fillMaxWidth().padding(vertical = 8.dp),
                enabled = valid && !saving && !stale, onClick = {
                    if (saving || conflict || target != group || target.checkLesson(note) != LessonCheck.READY) return@ThetaPrimaryButton
                    val expected = target
                    val draft = note
                    saving = true
                    scope.launch {
                        try {
                            if (save(session, expected, draft)) close() else conflict = true
                        } catch (cancel: CancellationException) { throw cancel }
                        catch (_: Exception) { failed = true }
                        finally { saving = false }
                    }
                }) { Text(strings.get(R.string.lesson_confirm)) }
        }
    }
}
