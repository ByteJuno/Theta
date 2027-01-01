package io.github.bytejuno.thetacore.memory

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import io.github.bytejuno.thetacore.R
import io.github.bytejuno.thetacore.agent.memory.MemoryPrompt
import io.github.bytejuno.thetacore.agent.memory.MemoryStore
import io.github.bytejuno.thetacore.settings.*
import io.github.bytejuno.thetacore.ui.theme.*
import io.github.bytejuno.thetacore.uiStrings
import kotlinx.coroutines.*

/** A local dry run. Bypass the chat entry point so a preview never counts as memory access. */
@Composable
internal fun MemoryPreview(store: MemoryStore, revision: Long, enabled: Boolean?, loadError: Int?, blockTitle: (String) -> String,
    category: (String) -> String, back: () -> Unit) {
    val strings = uiStrings()
    val colors = MaterialTheme.colorScheme
    var query by rememberSaveable(stateSaver = memoryFieldSaver) { mutableStateOf(String()) }
    val term = query.takeIf { it.length <= MemoryStore.MAX_QUERY_CHARS }
    var retry by remember { mutableIntStateOf(0) }
    var result by remember(store, term, enabled, revision, retry) { mutableStateOf<MemoryPrompt.TieredSnapshot?>(null) }
    var failed by remember(store, term, enabled, revision, retry) { mutableStateOf(false) }
    LaunchedEffect(store, term, enabled, revision, retry) {
        if (enabled != true || term == null) return@LaunchedEffect
        if (term.isNotBlank()) delay(180)
        try { result = withContext(Dispatchers.IO) { store.promptSnapshot(term) } }
        catch (cancelled: CancellationException) { throw cancelled }
        catch (_: Exception) { failed = true }
    }
    SettingsPage(strings.get(R.string.memory_preview_title), back) {
        SettingsCard {
            Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text(strings.get(R.string.memory_preview_help), style = MaterialTheme.typography.bodySmall, color = colors.onSurfaceVariant)
                ThetaTextField(query, { query = it },
                    Modifier.fillMaxWidth().testTag(MemoryUiKeys.PREVIEW_QUERY), enabled = enabled == true,
                    label = { Text(strings.get(R.string.memory_preview_question)) }, maxLines = 3, isError = term == null)
                val snapshot = result
                when {
                    enabled == false -> SettingsHintText(strings.get(R.string.memory_preview_disabled))
                    failed || loadError != null -> {
                        Text(strings.get(loadError ?: R.string.memory_storage_error), color = colors.error)
                        if (enabled != null) ThetaTextButton({ retry++ }) { Text(strings.get(R.string.memory_retry)) }
                    }
                    term == null -> Text(strings.get(R.string.memory_length, query.length, MemoryStore.MAX_QUERY_CHARS),
                        style = MaterialTheme.typography.bodySmall, color = colors.error)
                    snapshot == null -> ThetaLinearProgress(Modifier.fillMaxWidth())
                    else -> {
                        val size = snapshot.section.length
                        if (size > 0) Text(strings.get(R.string.memory_preview_count, size, MemoryPrompt.MAX_CHARS),
                            Modifier.testTag(MemoryUiKeys.PREVIEW_RESULT), color = colors.onSurfaceVariant, style = MaterialTheme.typography.labelLarge)
                        if (snapshot.shortenedBlockKeys.isNotEmpty()) SettingsHintText(
                            strings.get(R.string.memory_preview_budget, MemoryPrompt.CORE_CHARS, MemoryPrompt.MAX_CHARS))
                        if (snapshot.skippedEntryCount > 0) SettingsHintText(
                            strings.get(R.string.memory_preview_skipped, snapshot.skippedEntryCount))
                        if (size == 0) SettingsHintText(strings.get(R.string.memory_preview_empty))
                    }
                }
            }
        }
        val snapshot = result ?: return@SettingsPage
        if (snapshot.blocks.isNotEmpty()) {
            SettingsSectionTitle(strings.get(R.string.memory_core_profile))
            SettingsItemGroup(snapshot.blocks.size) { index ->
                val block = snapshot.blocks[index]
                PreviewFact(blockTitle(block.key), block.content, shortened = block.key in snapshot.shortenedBlockKeys)
            }
        }
        if (snapshot.entries.isNotEmpty()) {
            SettingsSectionTitle(strings.get(R.string.memory_episodic))
            SettingsItemGroup(snapshot.entries.size) { index ->
                val entry = snapshot.entries[index]
                PreviewFact(category(entry.category), entry.content, entry.pinned)
            }
        }
    }
}

@Composable
private fun PreviewFact(title: String, content: String, pinned: Boolean = false, shortened: Boolean = false) {
    val strings = uiStrings()
    Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(title, style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary)
            if (pinned) SettingsStatusBadge(strings.get(R.string.memory_pinned_badge), positive = true)
        }
        if (shortened) Text(strings.get(R.string.memory_preview_shortened),
            style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        SelectionContainer { Text(content, color = MaterialTheme.colorScheme.onSurface) }
    }
}
