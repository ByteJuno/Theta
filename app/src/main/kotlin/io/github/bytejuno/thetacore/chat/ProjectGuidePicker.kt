package io.github.bytejuno.thetacore.chat

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import io.github.bytejuno.thetacore.R
import io.github.bytejuno.thetacore.agent.ledger.PROJECT_INSTRUCTIONS_LIMIT
import io.github.bytejuno.thetacore.ui.theme.*
import io.github.bytejuno.thetacore.uiStrings
import io.github.bytejuno.thetacore.workspace.*
import java.io.File
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

@Composable
internal fun ProjectGuidePicker(directory: String, draft: String, dismiss: () -> Unit, append: (String) -> Unit) {
    val strings = uiStrings()
    val colors = MaterialTheme.colorScheme
    var refresh by remember(directory) { mutableIntStateOf(0) }
    var guides by remember(directory, refresh) { mutableStateOf<List<ProjectGuide>?>(null) }
    var failed by remember(directory, refresh) { mutableStateOf(false) }
    LaunchedEffect(directory, refresh) {
        try {
            guides = withContext(Dispatchers.IO) { readProjectGuides(File(directory)) }
        } catch (cancel: CancellationException) { throw cancel }
        catch (_: Exception) { failed = true }
    }
    Column(Modifier.fillMaxWidth().navigationBarsPadding(),
        verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(strings.get(R.string.project_guide_import), Modifier.weight(1f), style = MaterialTheme.typography.titleLarge)
            ThetaTextButton(onClick = dismiss) { Text(strings.get(R.string.cancel)) }
        }
        val loaded = guides
        when {
            failed || loaded?.isEmpty() == true -> {
                Text(strings.get(if (failed) R.string.project_folder_error else R.string.project_guide_missing),
                    color = colors.onSurfaceVariant, style = MaterialTheme.typography.bodyMedium)
                ThetaTextButton(onClick = { refresh++ }) { Text(strings.get(R.string.project_guide_retry)) }
            }
            loaded == null -> ThetaLinearProgress(Modifier.fillMaxWidth())
            else -> GuideParagraphs(loaded, draft, append)
        }
    }
}

@Composable
private fun ColumnScope.GuideParagraphs(guides: List<ProjectGuide>, draft: String, append: (String) -> Unit) {
    val strings = uiStrings()
    val colors = MaterialTheme.colorScheme
    val existing = remember(draft) { existingGuideKeys(draft) }
    // Keep the file switcher and footer in place while filtering or changing files.
    val searchable = guides.any { it.paragraphs.size > 5 }
    val listHeight = remember(guides) {
        val rows = guides.maxOf { file ->
            file.paragraphs.sumOf { it.lines().sumOf { line -> 1 + line.length / 30 } }
        }
        (rows.coerceIn(2, 5) * 68).dp
    }
    var guide by remember(guides) { mutableStateOf(guides.first()) }
    var query by remember(guide) { mutableStateOf("") }
    var selected by remember(guides, draft) { mutableStateOf(emptyMap<String, String>()) }
    val shown = remember(guide, query) { guide.paragraphs.filter { it.contains(query.trim(), ignoreCase = true) } }
    val updated = remember(guides, draft, selected) {
        appendGuideParagraphs(draft, guides.flatMap { it.paragraphs }.filter { selected[guideParagraphKey(it)] == it })
    }
    val count = updated.codePointCount(0, updated.length)
    val excess = count - PROJECT_INSTRUCTIONS_LIMIT
    Text(strings.get(R.string.project_guide_hint), color = colors.onSurfaceVariant,
        style = MaterialTheme.typography.bodyMedium)
    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
        for (file in guides) ThetaFilterChip(guide == file, { guide = file }, file.fileName)
    }
    if (searchable) ThetaSearchField(
        query = query,
        onQueryChange = { query = it },
        placeholder = strings.get(R.string.project_guide_search),
        modifier = Modifier.fillMaxWidth(),
    )
    key(guide.fileName, query) {
        LazyColumn(Modifier.weight(1f, fill = false).height(listHeight)) {
            if (guide.truncated) item {
                Text(strings.get(R.string.project_guide_truncated), style = MaterialTheme.typography.bodySmall,
                    color = colors.onSurfaceVariant)
            }
            if (shown.isEmpty()) item { Text(strings.get(R.string.project_guide_matches), color = colors.onSurfaceVariant) }
            items(shown, key = { it }) { paragraph ->
                val paragraphKey = guideParagraphKey(paragraph)
                val used = paragraphKey in existing
                val checked = paragraphKey in selected
                Row(Modifier.fillMaxWidth().toggleable(checked || used, enabled = !used, role = Role.Checkbox) {
                    selected = if (it) selected + (paragraphKey to paragraph) else selected - paragraphKey
                }.heightIn(min = 52.dp).padding(vertical = 10.dp), verticalAlignment = Alignment.Top,
                    horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    ThetaCheckbox(checked || used, onCheckedChange = null, enabled = !used)
                    Column(Modifier.weight(1f)) {
                        Text(paragraph, style = MaterialTheme.typography.bodyMedium,
                            color = if (used) colors.onSurfaceVariant else colors.onSurface)
                        if (used) Text(strings.get(R.string.project_guide_existing), color = colors.primary,
                            style = MaterialTheme.typography.labelMedium)
                    }
                }
            }
        }
    }
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(strings.get(R.string.project_guide_selected, selected.size), Modifier.weight(1f),
            color = colors.onSurfaceVariant, style = MaterialTheme.typography.labelLarge)
        Text(strings.get(R.string.project_count, count, PROJECT_INSTRUCTIONS_LIMIT),
            color = if (excess > 0) colors.error else colors.onSurfaceVariant, style = MaterialTheme.typography.labelMedium)
    }
    if (excess > 0) Text(strings.get(R.string.project_guide_too_long, excess), color = colors.error,
        style = MaterialTheme.typography.labelMedium)
    Row(Modifier.fillMaxWidth().padding(bottom = 8.dp), horizontalArrangement = Arrangement.spacedBy(10.dp),
        verticalAlignment = Alignment.CenterVertically) {
        ThetaTextButton(onClick = { selected = emptyMap() }, enabled = selected.isNotEmpty()) {
            Text(strings.get(R.string.project_clear))
        }
        ThetaPrimaryButton(onClick = { append(updated) }, enabled = updated != draft && excess <= 0,
            modifier = Modifier.weight(1f)) { Text(strings.get(R.string.project_guide_add)) }
    }
}
