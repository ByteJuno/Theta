package io.github.bytejuno.thetacore.memory

import io.github.bytejuno.thetacore.ui.theme.ThetaSelectionFade
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import io.github.bytejuno.thetacore.R
import io.github.bytejuno.thetacore.agent.memory.MemoryBlock
import io.github.bytejuno.thetacore.agent.memory.MemoryBlockHistory
import io.github.bytejuno.thetacore.agent.memory.MemoryStore
import io.github.bytejuno.thetacore.chat.ChatChoiceDirectory
import io.github.bytejuno.thetacore.chat.ChatChoiceRow
import io.github.bytejuno.thetacore.chat.markdown.MarkdownText
import io.github.bytejuno.thetacore.settings.*
import io.github.bytejuno.thetacore.ui.theme.*
import io.github.bytejuno.thetacore.uiStrings

internal class StaleBlockEdit : IllegalStateException()

private enum class DiscardTarget { EXIT, RELOAD }

@Composable
internal fun MemoryBlockEditor(title: String, text: String, original: String?, latest: String?, history: List<MemoryBlockHistory>, busy: Boolean,
    loaded: Boolean, error: Int?, change: (String) -> Unit, useLatest: () -> Unit, back: () -> Unit,
    openHistory: () -> Unit,
    save: (String?, String) -> Unit) {
    val strings = uiStrings()
    val colors = MaterialTheme.colorScheme
    var preview by rememberSaveable { mutableStateOf(false) }
    var discard by remember { mutableStateOf<DiscardTarget?>(null) }
    val dirty = text != original.orEmpty()
    val conflict = loaded && original != latest
    val overLimit = text.length > MemoryStore.MAX_BLOCK_CHARS
    SettingsPage(title, { if (dirty) discard = DiscardTarget.EXIT else back() }, canGoBack = !busy) {
        SettingsCard {
            Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                SettingsFilterBar(listOf(false, true), preview, {
                    strings.get(if (it) R.string.memory_doc_preview else R.string.memory_doc_edit)
                }) { preview = it }
                ThetaSelectionFade(preview, Modifier.fillMaxWidth()) {
                    if (preview) {
                        if (text.isBlank()) SettingsHintText(strings.get(R.string.memory_doc_empty))
                        else MarkdownText(text)
                    } else ThetaTextField(text, change, Modifier.fillMaxWidth().testTag(MemoryUiKeys.BLOCK_CONTENT),
                        enabled = !busy, minLines = 5, maxLines = 12, isError = overLimit, label = { Text(title) })
                }
                Text(strings.get(R.string.memory_length, text.length, MemoryStore.MAX_BLOCK_CHARS),
                    style = MaterialTheme.typography.labelMedium, color = if (overLimit) colors.error else colors.onSurfaceVariant)
                if (overLimit) Text(strings.get(R.string.memory_doc_long), color = colors.error)
                else if (dirty) Text(strings.get(if (text.isBlank()) R.string.memory_doc_clear else R.string.memory_doc_dirty),
                    color = colors.primary, style = MaterialTheme.typography.bodySmall)
                if (error != null && !conflict) Text(strings.get(error), color = colors.error)
            }
        }
        if (conflict) SettingsCard {
            Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(strings.get(R.string.memory_changed), color = colors.primary, style = MaterialTheme.typography.titleSmall)
                SelectionContainer { Text(latest ?: strings.get(R.string.memory_doc_empty)) }
                ThetaSecondaryButton({ if (dirty) discard = DiscardTarget.RELOAD else useLatest() }, enabled = !busy) {
                    Text(strings.get(R.string.memory_use_latest))
                }
            }
        }
        if (history.isNotEmpty()) SettingsCard {
            SettingsLink(
                strings.get(R.string.memory_history),
                strings.get(R.string.memory_history_count, history.size),
                enabled = !busy,
                onClick = openHistory,
            )
        }
        ThetaActionGroup {
            ThetaPrimaryButton({ save(if (conflict) latest else original, text) },
                enabled = !busy && loaded && dirty && !overLimit) {
                Text(strings.get(if (conflict) R.string.memory_keep_draft else R.string.memory_save))
            }
            if (dirty) ThetaTextButton({ discard = DiscardTarget.EXIT }, enabled = !busy, contentColor = colors.error) { Text(strings.get(R.string.memory_doc_discard)) }
        }
    }
    discard?.let { target ->
        ThetaConfirmDialog(title = strings.get(if (target == DiscardTarget.RELOAD) R.string.memory_use_latest else R.string.memory_doc_discard),
            message = strings.get(R.string.memory_doc_leave), confirmLabel = strings.get(R.string.memory_doc_discard),
            dismissLabel = strings.get(R.string.memory_doc_continue), destructive = true,
            onConfirm = {
                discard = null
                if (target == DiscardTarget.EXIT) back() else if (loaded) useLatest()
            }, onDismiss = { discard = null })
    }
}

private data class RestoreSelection(val snapshot: MemoryBlockHistory, val currentRevision: Long)

@Composable
internal fun MemoryHistory(title: String, current: MemoryBlock?, history: List<MemoryBlockHistory>,
    dirty: Boolean, busy: Boolean, error: Int?, back: () -> Unit, restore: (MemoryBlockHistory, Long) -> Unit) {
    val strings = uiStrings()
    val colors = MaterialTheme.colorScheme
    var selected by remember { mutableStateOf<RestoreSelection?>(null) }
    SettingsPage(strings.get(R.string.memory_history), back, canGoBack = !busy) {
        Text(title, style = MaterialTheme.typography.titleMedium, color = colors.onSurface,
            modifier = Modifier.padding(horizontal = 16.dp))
        error?.let { Text(strings.get(it), Modifier.padding(horizontal = 16.dp), color = colors.error) }
        if (dirty) SettingsHintText(strings.get(R.string.memory_history_draft))
        current?.let {
            SettingsCard {
                Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text(strings.get(R.string.memory_history_current), style = MaterialTheme.typography.labelLarge,
                        color = colors.primary)
                    Text(strings.get(R.string.memory_history_revision, it.revision, it.content.length),
                        style = MaterialTheme.typography.labelMedium, color = colors.onSurfaceVariant)
                    SelectionContainer { Text(it.content.ifBlank { strings.get(R.string.memory_doc_empty) }) }
                }
            }
        }
        if (history.isEmpty()) {
            SettingsEmptyStateCard(
                icon = R.drawable.ic_settings_memory,
                title = strings.get(R.string.memory_history_empty),
                message = strings.get(R.string.memory_history_empty_hint),
            )
        } else history.forEach { snapshot ->
            key(snapshot.snapshotId) {
                SettingsCard {
                    Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text(strings.get(R.string.memory_history_revision, snapshot.revision, snapshot.content.length),
                            style = MaterialTheme.typography.labelLarge)
                        Text(stamp(snapshot.createdAt), style = MaterialTheme.typography.labelMedium,
                            color = colors.onSurfaceVariant)
                        SelectionContainer {
                            Text(snapshot.content.ifBlank { strings.get(R.string.memory_doc_empty) },
                                style = MaterialTheme.typography.bodyMedium)
                        }
                        ThetaSecondaryButton({
                            if (current != null) selected = RestoreSelection(snapshot, current.revision)
                        }, enabled = !busy && !dirty && current != null) {
                            Text(strings.get(R.string.memory_history_restore))
                        }
                    }
                }
            }
        }
    }
    selected?.let { choice ->
        val changed = choice.currentRevision != current?.revision || choice.snapshot !in history
        ThetaConfirmDialog(
            title = strings.get(R.string.memory_history_restore),
            message = if (changed) strings.get(R.string.memory_history_changed)
                else strings.get(R.string.memory_history_restore_confirm,
                    choice.snapshot.content.ifBlank { strings.get(R.string.memory_doc_empty) }),
            confirmLabel = strings.get(R.string.memory_history_restore),
            dismissLabel = strings.get(R.string.memory_cancel),
            confirmEnabled = !busy && !dirty && !changed,
            onConfirm = { selected = null; restore(choice.snapshot, choice.currentRevision) },
            onDismiss = { selected = null },
        )
    }
}

@Composable
internal fun MemoryCategories(categories: List<String>, selected: String, display: (String) -> String,
    choose: (String) -> Unit) {
    val strings = uiStrings()
    var open by rememberSaveable { mutableStateOf(false) }
    if (categories.size <= 5) {
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            categories.forEach { name ->
                key(name) { ThetaFilterChip(selected == name, { choose(if (selected == name) String() else name) }, display(name)) }
            }
        }
        return
    }
    val all = strings.get(R.string.memory_all_categories)
    SettingsCard {
        SettingsLink(if (selected.isBlank()) all else display(selected),
            strings.get(R.string.memory_category_count, categories.size)) { open = true }
    }
    if (open) ThetaDialog(title = strings.get(R.string.memory_category), onDismissRequest = { open = false },
        confirmLabel = strings.get(R.string.chat_close), onConfirm = { open = false }, wide = true) {
        ChatChoiceDirectory(categories, { it }, display, R.string.memory_category_search, R.string.memory_category_missing,
            shortcuts = { ChatChoiceRow(all, selected.isBlank(), true) { choose(String()); open = false } }) { name ->
            ChatChoiceRow(display(name), selected == name, true) { choose(name); open = false }
        }
    }
}
