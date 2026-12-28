package io.github.bytejuno.thetacore.terminal

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import io.github.bytejuno.thetacore.R
import io.github.bytejuno.thetacore.chat.ProjectFolderPicker
import io.github.bytejuno.thetacore.settings.SettingsHintText
import io.github.bytejuno.thetacore.ui.theme.*
import io.github.bytejuno.thetacore.uiStrings
import java.io.File
import kotlinx.coroutines.*
import top.yukonga.miuix.kmp.icon.MiuixIcons
import top.yukonga.miuix.kmp.icon.symbol.Folder
import top.yukonga.miuix.kmp.symbol.rememberSymbolPainter

internal val FolderIssue.messageId: Int get() = when (this) {
    FolderIssue.NAME -> R.string.shared_input
    FolderIssue.DUPLICATE -> R.string.shared_duplicate
    FolderIssue.UNAVAILABLE -> R.string.shared_unavailable
    FolderIssue.LIMIT -> R.string.shared_limit
    FolderIssue.CHANGED -> R.string.shared_changed
    FolderIssue.STORAGE -> R.string.shared_error
}

internal class FolderSnapshot(val rows: List<SharedFolder>, val missing: Set<SharedFolder>, val roots: List<File>) {
    val enabled = rows.filter { it.enabled }
}

internal fun SharedFolders.snapshot(): FolderSnapshot {
    val rows = read()
    val locations = roots()
    return FolderSnapshot(rows, rows.filterNot { available(it, locations) }.toSet(), locations)
}

private class EditFolder(val old: SharedFolder?, val draft: SharedFolder)

@Composable
internal fun SharedFolderSheet(store: SharedFolders, snapshot: FolderSnapshot, selected: SharedFolder?,
    project: String?, usingProject: Boolean, dismiss: () -> Unit, refresh: () -> Unit,
    changed: (FolderSnapshot, SharedFolder?) -> Unit, choose: (SharedFolder?, Boolean) -> Unit) {
    val strings = uiStrings()
    val scope = rememberCoroutineScope()
    var query by remember { mutableStateOf("") }
    var editing by remember { mutableStateOf<EditFolder?>(null) }
    var removing by remember { mutableStateOf<SharedFolder?>(null) }
    var picking by remember { mutableStateOf(false) }
    var busy by remember { mutableStateOf(false) }
    var issue by remember { mutableStateOf<FolderIssue?>(null) }
    fun update(old: SharedFolder?, next: SharedFolder?) {
        if (busy) return
        busy = true
        issue = null
        scope.launch {
            try {
                val saved = withContext(Dispatchers.IO) { store.update(old, next); store.snapshot() }
                changed(saved, if (old != null && old == selected) next else selected)
                if (editing != null || removing != null) query = ""
                editing = null
                removing = null
            } catch (cancel: CancellationException) { throw cancel }
            catch (failure: FolderException) { issue = failure.issue }
            catch (_: Exception) { issue = FolderIssue.STORAGE }
            finally { busy = false }
        }
    }
    if (picking) {
        ProjectFolderPicker("", dismiss = { picking = false }, roots = snapshot.roots) { path ->
            picking = false
            val current = editing
            val name = suggestedFolderName(path)
            editing = EditFolder(current?.old, current?.draft?.copy(path = path) ?: SharedFolder(name, path))
            issue = null
        }
        return
    }
    val edit = editing
    val remove = removing
    if (edit != null || remove != null) {
        fun close() { if (!busy) { editing = null; removing = null; issue = null } }
        ThetaDialog(title = strings.get(when {
            remove != null -> R.string.shared_remove
            edit?.old == null -> R.string.shared_add
            else -> R.string.shared_alias
        }), destructive = remove != null, onDismissRequest = ::close, dismissLabel = strings.get(R.string.cancel), dismissEnabled = !busy,
            confirmLabel = strings.get(if (remove != null) R.string.shared_remove_done else R.string.shared_save),
            confirmEnabled = !busy && (edit == null || edit.draft.validName), onConfirm = {
                if (remove != null) update(remove, null) else if (edit != null) update(edit.old, edit.draft)
            }) {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                if (remove != null) Text(strings.get(R.string.shared_remove_help, remove.name))
                else if (edit != null) {
                    val row = edit.draft
                    Row(Modifier.fillMaxWidth().clickable(enabled = !busy) { picking = true }.padding(vertical = 10.dp),
                        verticalAlignment = Alignment.CenterVertically) {
                        Text(row.path, Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium)
                        Icon(painterResource(R.drawable.ic_chat_edit), strings.get(R.string.project_choose))
                    }
                    ThetaTextField(row.name, { editing = EditFolder(edit.old, row.copy(name = it.take(48))); issue = null },
                        Modifier.fillMaxWidth(), singleLine = true, enabled = !busy, isError = !row.validName,
                        label = { Text(strings.get(R.string.shared_alias)) })
                    if (!row.validName) SettingsHintText(strings.get(R.string.shared_input))
                    Row(Modifier.padding(vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                        Text(strings.get(R.string.shared_switch), Modifier.weight(1f))
                        ThetaSwitch(row.enabled, { editing = EditFolder(edit.old, row.copy(enabled = it)); issue = null }, !busy)
                    }
                    if (row.enabled && row.validName) SettingsHintText(strings.get(R.string.shared_path, row.target))
                    if (edit.old != null) ThetaTextButton(enabled = !busy, onClick = {
                        removing = edit.old; editing = null; issue = null
                    }) { Text(strings.get(R.string.shared_remove), color = MaterialTheme.colorScheme.error) }
                }
                issue?.let { Text(strings.get(it.messageId), color = MaterialTheme.colorScheme.error) }
            }
        }
        return
    }
    ThetaBottomSheet(onDismissRequest = { if (!busy) dismiss() }, skipPartiallyExpanded = true) {
        Column(Modifier.fillMaxWidth().navigationBarsPadding().imePadding(),
            verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(strings.get(R.string.shared_folders), Modifier.weight(1f), style = MaterialTheme.typography.titleLarge)
                ThetaIconButton(onClick = { issue = null; refresh() }, enabled = !busy) {
                    Icon(painterResource(R.drawable.ic_chat_refresh), strings.get(R.string.mcp_refresh))
                }
                ThetaTextButton(onClick = dismiss, enabled = !busy) { Text(strings.get(R.string.cancel)) }
            }
            if (snapshot.rows.size > 5) ThetaSearchField(
                query = query,
                onQueryChange = { query = it },
                placeholder = strings.get(R.string.shared_search),
                modifier = Modifier.fillMaxWidth(),
            )
            issue?.let { Text(strings.get(it.messageId), color = MaterialTheme.colorScheme.error) }
            val shown = snapshot.rows.filter { it.name.contains(query.trim(), true) || it.path.contains(query.trim(), true) }
            key(query) {
                LazyColumn(Modifier.weight(1f, fill = false).heightIn(max = 480.dp)) {
                    if (query.isBlank()) {
                        item { SettingsHintText(strings.get(R.string.shared_help)) }
                        item { FolderChoice(strings.get(R.string.drawer_workspace), null, selected == null && !usingProject,
                            !busy, { choose(null, false) }) }
                        if (project != null) item { FolderChoice(strings.get(R.string.shared_current), project,
                            selected == null && usingProject, !busy, { choose(null, true) }) }
                    }
                    if (shown.isEmpty()) item { SettingsHintText(strings.get(if (snapshot.rows.isEmpty())
                        R.string.shared_empty else R.string.files_no_match)) }
                    items(shown, key = { it.path }) { row ->
                        val missing = row in snapshot.missing
                        FolderChoice(row.name, row.path, row == selected, !busy && !missing, { choose(row, false) },
                            when {
                                missing -> strings.get(R.string.shared_offline)
                                row.enabled -> row.target
                                else -> null
                            }, missing) {
                            val label = strings.get(R.string.shared_enable, row.name)
                            ThetaSwitch(row.enabled, { update(row, row.copy(enabled = it)) }, !busy && (!missing || row.enabled),
                                Modifier.semantics { contentDescription = label })
                            ThetaIconButton(onClick = { issue = null; editing = EditFolder(row, row) }, enabled = !busy) {
                                Icon(painterResource(R.drawable.ic_chat_edit), strings.get(R.string.shared_edit, row.name))
                            }
                        }
                    }
                }
            }
            ThetaPrimaryButton(onClick = { picking = true; issue = null }, modifier = Modifier.fillMaxWidth().padding(vertical = 8.dp),
                enabled = !busy && snapshot.rows.size < SharedFolders.LIMIT) { Text(strings.get(R.string.shared_add)) }
        }
    }
}

@Composable
private fun FolderChoice(title: String, path: String?, chosen: Boolean, enabled: Boolean, choose: () -> Unit,
    hint: String? = null, missing: Boolean = false, controls: @Composable RowScope.() -> Unit = {}) {
    val colors = MaterialTheme.colorScheme
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Row(Modifier.weight(1f).semantics { selected = chosen }.clickable(enabled = enabled, role = Role.RadioButton,
            onClick = choose).heightIn(min = 54.dp).padding(end = 8.dp, top = 10.dp, bottom = 10.dp),
            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            if (chosen || !LocalThetaThemeTokens.current.hyper) {
                Icon(painterResource(if (chosen) R.drawable.ic_chat_check else R.drawable.ic_session_groups), null,
                    Modifier.size(21.dp), tint = if (chosen) colors.primary else colors.onSurfaceVariant)
            } else {
                Icon(rememberSymbolPainter(MiuixIcons.Symbol.Folder), null,
                    Modifier.size(21.dp), tint = colors.onSurfaceVariant)
            }
            Column {
                Text(title, color = if (chosen) colors.primary else colors.onSurface, style = MaterialTheme.typography.titleMedium)
                if (path != null) Text(path, style = MaterialTheme.typography.bodySmall, maxLines = 1,
                    overflow = TextOverflow.StartEllipsis, color = colors.onSurfaceVariant)
                if (hint != null) Text(hint, style = MaterialTheme.typography.bodySmall,
                    color = if (missing) colors.error else colors.primary)
            }
        }
        controls()
    }
}
