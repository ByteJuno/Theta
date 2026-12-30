package io.github.bytejuno.thetacore.chat

import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import io.github.bytejuno.thetacore.R
import io.github.bytejuno.thetacore.agent.ledger.ComposerDocument
import io.github.bytejuno.thetacore.agent.ledger.DocumentLimits
import io.github.bytejuno.thetacore.ui.theme.*
import io.github.bytejuno.thetacore.uiStrings
import kotlinx.coroutines.*

@Composable
internal fun ReferenceSuggestions(draft: ChatDraftSnapshot, source: ReferenceLookup,
    compact: Boolean = false, append: (String, ComposerDocument) -> Unit) {
    // Retire the whole picker (including its in-flight load and edited preview) on owner changes.
    key(source) { ScopedReferenceSuggestions(draft, source, compact, append) }
}

@Composable
private fun ScopedReferenceSuggestions(draft: ChatDraftSnapshot, source: ReferenceLookup,
    compact: Boolean, append: (String, ComposerDocument) -> Unit) {
    val token = remember(draft.text) { referenceToken(draft.text) } ?: return
    val strings = uiStrings()
    if (draft.documents.size >= DocumentLimits.PER_MESSAGE) {
        Text(strings.get(R.string.document_limit), style = MaterialTheme.typography.bodySmall)
        return
    }
    var kind by remember { mutableStateOf(ReferenceKind.FILE) }
    var folder by remember { mutableStateOf("") }
    val path = if (kind == ReferenceKind.FILE) folder else ""
    var selected by remember(draft.text, kind, path) { mutableStateOf<ReferenceChoice?>(null) }
    var results by remember(draft.text, kind, path) { mutableStateOf<List<ReferenceChoice>?>(null) }
    var failed by remember(draft.text, kind, path) { mutableStateOf(false) }
    LaunchedEffect(draft.text, kind, path) {
        delay(150)
        try {
            results = withContext(Dispatchers.IO) { source.search(kind, token.query, path) }
        } catch (cancel: CancellationException) { throw cancel }
        catch (_: Exception) { failed = true }
    }
    Column(Modifier.fillMaxWidth().padding(bottom = 4.dp)) {
        Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            source.kinds.forEach { tab ->
                ThetaFilterChip(selected = kind == tab, onClick = { kind = tab },
                    label = strings.get(tab.title))
            }
        }
        LazyColumn(Modifier.fillMaxWidth().heightIn(max = if (compact) 76.dp else 134.dp)) {
            if (path.isNotEmpty()) item {
                ThetaTextButton(onClick = { folder = path.substringBeforeLast('/', "") }) {
                    Text(strings.get(R.string.ref_folder, path), maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
            }
            if (results.isNullOrEmpty()) item {
                Text(strings.get(when {
                    failed -> R.string.ref_failed
                    results == null -> R.string.ref_loading
                    else -> R.string.ref_empty
                }), Modifier.padding(8.dp), style = MaterialTheme.typography.bodySmall)
            }
            items(results.orEmpty()) { choice ->
                Text(choice.label, Modifier.fillMaxWidth().clickable {
                    if (choice.folder != null) folder = choice.folder else selected = choice
                }.padding(horizontal = 10.dp, vertical = 10.dp),
                    style = MaterialTheme.typography.bodyMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
        }
    }
    selected?.let { choice ->
        ReferencePreview(choice, dismiss = { selected = null }) { text ->
            val title = strings.get(kind.title)
            val caption = referenceCaption(kind, title) { strings.get(R.string.ref_caption, title, choice.label) }
            append(draft.text, referenceDocument(caption, text))
            selected = null
        }
    }
}

@Composable
private fun ReferencePreview(choice: ReferenceChoice, dismiss: () -> Unit, confirm: (String) -> Unit) {
    val strings = uiStrings()
    var preview by remember(choice) { mutableStateOf<ReferenceExcerpt?>(null) }
    var failed by remember(choice) { mutableStateOf(false) }
    LaunchedEffect(choice) {
        try {
            preview = withContext(Dispatchers.IO) { choice.preview().also { require(it.text.isNotBlank()) } }
        } catch (cancel: CancellationException) { throw cancel }
        catch (_: Exception) { failed = true }
    }
    ThetaBottomSheet(onDismissRequest = dismiss, skipPartiallyExpanded = true) {
        Column(Modifier.fillMaxWidth().navigationBarsPadding().imePadding().padding(vertical = 16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Text(choice.label, style = MaterialTheme.typography.titleMedium, maxLines = 2, overflow = TextOverflow.Ellipsis)
            Text(strings.get(R.string.ref_preview), style = MaterialTheme.typography.bodySmall)
            val info = preview
            if (info == null) Text(strings.get(if (failed) R.string.ref_failed else R.string.ref_loading))
            else {
                if (info.earlier) Text(strings.get(R.string.ref_earlier), style = MaterialTheme.typography.bodySmall)
                if (info.clipped || info.uncheckedTail) Text(strings.get(if (info.clipped) R.string.ref_clipped
                    else R.string.ref_limit_reached), style = MaterialTheme.typography.bodySmall)
                ThetaTextField(value = info.text, onValueChange = { if (it.length <= 64_000) preview = info.copy(text = it) },
                    modifier = Modifier.fillMaxWidth().weight(1f, fill = false), minLines = 3, maxLines = 10)
            }
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                ThetaTextButton(onClick = dismiss) { Text(strings.get(R.string.ref_cancel)) }
                ThetaTonalButton(enabled = !info?.text.isNullOrBlank(), onClick = { confirm(preview?.text.orEmpty()) }) {
                    Text(strings.get(R.string.ref_attach))
                }
            }
        }
    }
}
