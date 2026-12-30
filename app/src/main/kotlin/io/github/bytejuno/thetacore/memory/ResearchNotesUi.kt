package io.github.bytejuno.thetacore.memory

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import io.github.bytejuno.thetacore.R
import io.github.bytejuno.thetacore.ThetaApplication
import io.github.bytejuno.thetacore.settings.*
import io.github.bytejuno.thetacore.ui.theme.*
import io.github.bytejuno.thetacore.uiStrings
import io.github.bytejuno.thetacore.workspace.WorkspaceManager
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

@Composable
internal fun ResearchNotes(
    host: ThetaApplication, notes: List<ResearchNote>, busy: Boolean,
    runAction: (suspend () -> Int?) -> Unit,
) {
    val strings = uiStrings()
    var query by remember { mutableStateOf("") }
    var selected by remember { mutableStateOf<ResearchNote?>(null) }
    var deleting by remember { mutableStateOf(false) }
    var exporting by remember { mutableStateOf<ResearchNote?>(null) }
    val exporter = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument(RESEARCH_MIME)) { uri ->
        val note = exporting
        exporting = null
        if (uri != null && note != null) runAction {
            withContext(Dispatchers.IO) {
                if (note !in host.briefings.read().research) return@withContext R.string.focus_forget_changed
                requireNotNull(host.contentResolver.openOutputStream(uri, BRIEF_MODE)).bufferedWriter().use {
                    it.write(note.markdown())
                }
                R.string.research_exported
            }
        }
    }
    Text(strings.get(R.string.research_title), style = MaterialTheme.typography.titleSmall)
    Text(strings.get(R.string.research_help), style = MaterialTheme.typography.bodySmall)
    if (notes.isNotEmpty()) {
        ThetaTextField(query, { query = it.take(300) }, Modifier.fillMaxWidth(), singleLine = true,
            label = { Text(strings.get(R.string.research_search)) })
        val matches = remember(notes, query) { notes.filter { it.matches(query.trim()) } }
        if (matches.isEmpty()) Text(strings.get(R.string.focus_forget_no_matches))
        else SettingsCard {
            matches.forEachIndexed { index, note ->
                if (index > 0) SettingsCardDivider()
                SettingsLink(note.title, noteMetadata(note), enabled = !busy) {
                    selected = note
                    deleting = false
                }
            }
        }
    }
    val note = selected ?: return
    if (note !in notes) {
        LaunchedEffect(note) { selected = null }
        return
    }
    if (deleting) {
        ThetaDialog(title = strings.get(R.string.research_delete), onDismissRequest = { deleting = false },
            confirmLabel = strings.get(R.string.memory_confirm), onConfirm = {
                selected = null
                runAction {
                    if (host.briefings.removeResearch(note)) R.string.research_deleted else R.string.focus_forget_changed
                }
            }, dismissLabel = strings.get(R.string.memory_cancel), destructive = true) {
            Text(note.title + BRIEF_LINE + note.slug)
            Text(strings.get(R.string.research_delete_help))
        }
    } else ResearchDetail(note, close = { selected = null }, remove = { deleting = true }, export = {
        selected = null
        exporting = note
        exporter.launch(note.filename)
    }, workspace = {
        selected = null
        runAction {
            withContext(Dispatchers.IO) {
                if (note !in host.briefings.read().research) return@withContext R.string.focus_forget_changed
                if (note.exportCopy(WorkspaceManager.get(host).rootDir)) R.string.research_copied
                else R.string.research_exists
            }
        }
    })
}

@Composable
private fun noteMetadata(note: ResearchNote): String {
    val strings = uiStrings()
    val label = if (note.topic.isBlank()) note.slug else strings.get(R.string.focus_timestamp, note.topic, note.slug)
    return strings.get(R.string.focus_timestamp, label, stamp(note.time))
}

@Composable
internal fun ResearchDetail(
    note: ResearchNote, close: () -> Unit, remove: () -> Unit, export: () -> Unit, workspace: () -> Unit,
) {
    val strings = uiStrings()
    ThetaDialog(title = strings.get(R.string.research_title), onDismissRequest = close, wide = true,
        confirmLabel = strings.get(R.string.research_export), onConfirm = export,
        dismissLabel = strings.get(R.string.research_close), onDismiss = close) {
        val paragraphs = remember(note) { note.displayParts() }
        LazyColumn(Modifier.heightIn(max = 360.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            item {
                Text(note.title, style = MaterialTheme.typography.titleMedium)
                Text(noteMetadata(note),
                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.primary)
            }
            items(paragraphs) { part ->
                SelectionContainer { Text(part, style = MaterialTheme.typography.bodyMedium) }
            }
            item {
                ThetaActionGroup {
                    ThetaTextButton(onClick = workspace) {
                        ThetaActionLabel(strings.get(R.string.research_workspace, note.slug), R.drawable.ic_settings_workspace)
                    }
                    ThetaTextButton(onClick = remove, contentColor = MaterialTheme.colorScheme.error) {
                        ThetaActionLabel(strings.get(R.string.research_delete), R.drawable.ic_chat_delete)
                    }
                }
            }
        }
    }
}
