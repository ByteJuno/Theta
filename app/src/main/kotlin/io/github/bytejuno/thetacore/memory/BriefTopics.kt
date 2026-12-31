package io.github.bytejuno.thetacore.memory

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import io.github.bytejuno.thetacore.R
import io.github.bytejuno.thetacore.settings.*
import io.github.bytejuno.thetacore.ui.theme.*
import io.github.bytejuno.thetacore.uiStrings

@Composable
internal fun BriefTopics(book: BriefBook, busy: Boolean, saved: Boolean, onRemove: (BriefTopicRemoval) -> Unit) {
    val topics = remember(book) { book.topicRemovals() }
    var selected by remember { mutableStateOf<BriefTopicRemoval?>(null) }
    val current = selected
    val valid = current != null && current in topics
    if (current != null && !valid) LaunchedEffect(current) { selected = null }
    if (topics.isEmpty()) return
    val strings = uiStrings()
    Text(strings.get(R.string.focus_manage_topics), style = MaterialTheme.typography.titleSmall)
    if (!saved) Text(strings.get(R.string.focus_topic_save_first), style = MaterialTheme.typography.bodySmall)
    SettingsCard {
        topics.forEachIndexed { index, topic ->
            if (index > 0) SettingsCardDivider()
            val count = strings.get(R.string.focus_topic_note_count, topic.briefingIds.size, topic.research.size)
            val reduced = topic.savedTopicNames.isNotEmpty() && book.repeatedlyIgnored(topic.title)
            SettingsLink(topic.title, if (reduced) strings.get(R.string.focus_reduced, count) else count,
                enabled = !busy) { selected = topic }
        }
    }
    if (current == null || !valid) return
    val close = { selected = null }
    val entries = remember(book, current) { book.topicHistory(current) }
    var expanded by remember(current) { mutableStateOf<String?>(null) }
    ThetaDialog(
        title = strings.get(R.string.focus_topic_history), onDismissRequest = close, wide = true,
        confirmLabel = strings.get(R.string.research_close), onConfirm = close,
    ) {
        LazyColumn(Modifier.fillMaxWidth().heightIn(max = 380.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            item {
                Text(current.title, style = MaterialTheme.typography.titleMedium)
                Text(strings.get(R.string.focus_topic_note_count, current.briefingIds.size, current.research.size),
                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.primary)
            }
            if (entries.isEmpty()) item {
                Text(strings.get(R.string.focus_topic_empty), style = MaterialTheme.typography.bodyMedium)
            }
            entries.forEach { entry ->
                when (entry) {
                    is TopicEntry.Automatic -> item(key = entry.key) {
                        BriefCard(entry.brief, compact = false, showTopic = false)
                    }
                    is TopicEntry.Research -> {
                        val note = entry.note
                        val open = expanded == note.slug
                        item(key = entry.key) {
                            SettingsCard {
                                Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 12.dp),
                                    verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                    Text(strings.get(R.string.focus_timestamp, strings.get(R.string.research_title), stamp(note.time)),
                                        style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.primary)
                                    Text(note.title, style = MaterialTheme.typography.titleMedium)
                                    ThetaTextButton(onClick = { expanded = if (open) null else note.slug }) {
                                        Text(strings.get(if (open) R.string.focus_note_collapse else R.string.focus_note_expand))
                                    }
                                }
                            }
                        }
                        if (open) itemsIndexed(note.displayParts(), key = { index, _ -> entry.partKey(index) }) { _, part ->
                            SelectionContainer { Text(part, style = MaterialTheme.typography.bodyMedium) }
                        }
                    }
                }
            }
            item {
                ThetaTextButton(onClick = { close(); onRemove(current) }, enabled = !busy && saved,
                    contentColor = MaterialTheme.colorScheme.error) {
                    ThetaActionLabel(strings.get(R.string.focus_remove_topic), R.drawable.ic_chat_delete)
                }
            }
        }
    }
}
