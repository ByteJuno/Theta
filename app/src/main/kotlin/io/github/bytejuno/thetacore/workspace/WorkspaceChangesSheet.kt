package io.github.bytejuno.thetacore.workspace

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import io.github.bytejuno.thetacore.R
import io.github.bytejuno.thetacore.ui.theme.*
import io.github.bytejuno.thetacore.uiStrings
import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

@Composable
internal fun WorkspaceChangesSheet(changes: WorkspaceChanges, directory: String, dismiss: () -> Unit) {
    val strings = uiStrings()
    val colors = MaterialTheme.colorScheme
    val history by changes.history.collectAsState()
    val entries = remember(history, directory) { history.filter { it.root == File(directory) } }
    var selected by remember(directory) { mutableStateOf<WorkspaceChange?>(null) }
    val change = selected
    val inset = if (LocalThetaThemeTokens.current.hyper) 0.dp else 16.dp
    ThetaBottomSheet(onDismissRequest = dismiss, skipPartiallyExpanded = true) {
        Column(Modifier.fillMaxWidth().navigationBarsPadding().padding(horizontal = inset)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(strings.get(R.string.workspace_changes), Modifier.weight(1f), style = MaterialTheme.typography.titleLarge)
                if (change != null) ThetaTextButton(onClick = { selected = null }) { Text(strings.get(R.string.changes_list)) }
                ThetaTextButton(onClick = dismiss) { Text(strings.get(R.string.close)) }
            }
            key(directory, change) {
                var diff by remember { mutableStateOf<LineDiff?>(null) }
                var loading by remember { mutableStateOf(change != null && change.issue == null) }
                if (change != null && change.issue == null) LaunchedEffect(change) {
                    diff = withContext(Dispatchers.Default) { change.diff() }
                    loading = false
                }
                val result = diff
                LazyColumn(Modifier.fillMaxWidth().weight(1f, fill = false), contentPadding = PaddingValues(bottom = 18.dp)) {
                    item {
                        Text(strings.get(R.string.changes_root, directory), color = colors.primary,
                            style = MaterialTheme.typography.bodyMedium)
                    }
                    if (change == null) {
                        item {
                            Text(strings.get(R.string.changes_scope, CHANGE_HISTORY_LIMIT), Modifier.padding(vertical = 10.dp),
                                color = colors.onSurfaceVariant, style = MaterialTheme.typography.bodySmall)
                            if (entries.isEmpty()) Text(strings.get(R.string.changes_empty))
                        }
                        items(entries) { entry ->
                            ChangeHeader(entry, Modifier.clickable(role = Role.Button) { selected = entry })
                        }
                    } else {
                        item { ChangeHeader(change, Modifier) }
                        when {
                            loading -> item { ThetaLinearProgress(Modifier.fillMaxWidth()) }
                            result == null -> item {
                                Text(strings.get(when (change.issue) {
                                    PreviewIssue.BINARY -> R.string.changes_binary
                                    PreviewIssue.UNAVAILABLE -> R.string.changes_unavailable
                                    else -> R.string.changes_large
                                }))
                            }
                            else -> {
                                item {
                                    Text(strings.get(R.string.changes_counts, result.added, result.removed),
                                        Modifier.padding(bottom = 8.dp), style = MaterialTheme.typography.labelLarge)
                                    if (result.truncated) Text(strings.get(R.string.changes_partial), color = colors.error)
                                    if (result.rows.isEmpty()) Text(strings.get(R.string.files_blank))
                                }
                                items(result.rows) { row ->
                                    val added = row.new != null
                                    val tint = if (added) colors.primary else colors.error
                                    val label = buildString {
                                        append(if (added) '+' else '−')
                                        append(row.new ?: row.old)
                                    }
                                    Row(Modifier.fillMaxWidth().background(tint.copy(alpha = 0.08f)).padding(4.dp)) {
                                        Text(label, Modifier.widthIn(min = 52.dp), color = tint, fontFamily = ThetaMonospace,
                                            style = MaterialTheme.typography.bodySmall)
                                        Text(row.text, Modifier.weight(1f), fontFamily = ThetaMonospace,
                                            style = MaterialTheme.typography.bodySmall)
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun ChangeHeader(change: WorkspaceChange, modifier: Modifier) {
    val strings = uiStrings()
    val action = strings.get(when (change.action) {
        FileAction.CREATE -> R.string.changes_created
        FileAction.WRITE -> R.string.changes_written
        FileAction.APPEND -> R.string.changes_appended
        FileAction.EDIT -> R.string.changes_edited
    })
    val time = remember(strings, change) { strings.dateTime(change.time) }
    Column(modifier.fillMaxWidth().padding(vertical = 12.dp)) {
        Text(change.path, style = MaterialTheme.typography.titleMedium)
        Text(strings.get(R.string.changes_header, action, time), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}
