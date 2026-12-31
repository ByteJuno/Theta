package io.github.bytejuno.thetacore.chat

import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.res.painterResource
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
    compact: Boolean = false, token: ReferenceToken? = referenceToken(draft.text),
    dismiss: (() -> Unit)? = null, append: (ReferenceSelection, ComposerDocument) -> Unit) {
    if (token == null) return
    // Owner changes also retire the in-flight request and edited preview.
    key(source) { ScopedReferenceSuggestions(draft, source, compact, token, dismiss, append) }
}

@Composable
private fun ScopedReferenceSuggestions(draft: ChatDraftSnapshot, source: ReferenceLookup,
    compact: Boolean, token: ReferenceToken, dismiss: (() -> Unit)?,
    append: (ReferenceSelection, ComposerDocument) -> Unit) {
    val strings = uiStrings()
    if (draft.documents.size >= DocumentLimits.PER_MESSAGE) {
        Text(strings.get(R.string.document_limit), style = MaterialTheme.typography.bodySmall)
        return
    }
    var kind by remember { mutableStateOf(ReferenceKind.FILE) }
    // A typed directory takes precedence over a previous tap. Keep other tabs' queries verbatim.
    val parent = token.query.substringBeforeLast('/', "")
    val leaf = token.query.substringAfterLast('/')
    var location by remember(draft.text.take(token.start), parent) { mutableStateOf<ReferenceLocation?>(null) }
    val files = kind == ReferenceKind.FILE
    val path = if (files) location?.path ?: parent else ""
    val query = if (files) leaf.removePrefix(location?.consumed.orEmpty()) else token.query
    val invalid = files && !validReferencePath(token.query)
    var selected by remember(draft.text, token, kind, path) { mutableStateOf<ReferenceChoice?>(null) }
    var results by remember(draft.text, token, kind, path) { mutableStateOf<List<ReferenceChoice>?>(null) }
    var failed by remember(draft.text, token, kind, path) { mutableStateOf(false) }
    LaunchedEffect(draft.text, token, kind, path, query) {
        if (invalid) return@LaunchedEffect
        delay(150)
        try {
            results = withContext(Dispatchers.IO) { source.search(kind, query, path) }
        } catch (cancel: CancellationException) { throw cancel }
        catch (_: Exception) { failed = true }
    }
    Column(Modifier.fillMaxWidth().padding(bottom = 4.dp)) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Row(Modifier.weight(1f).horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                source.kinds.forEach { tab ->
                    ThetaFilterChip(selected = kind == tab, onClick = { kind = tab },
                        label = strings.get(tab.title))
                }
            }
            if (dismiss != null) ThetaSheetNavigation(dismiss, label = strings.get(R.string.chat_close))
        }
        if (path.isNotEmpty() && !invalid) {
            ReferenceBreadcrumbs(path) { location = ReferenceLocation(it, leaf) }
        }
        val listState = key(token, kind, path, query) { rememberLazyListState() }
        LazyColumn(Modifier.fillMaxWidth().heightIn(max = if (compact) 76.dp else 134.dp), state = listState) {
            if (results.isNullOrEmpty()) item {
                Text(strings.get(when {
                    invalid -> R.string.ref_invalid_path
                    failed -> R.string.ref_failed
                    results == null -> R.string.ref_loading
                    else -> R.string.ref_empty
                }), Modifier.padding(8.dp), style = MaterialTheme.typography.bodySmall)
            }
            items(results.orEmpty()) { choice ->
                Text(choice.label, Modifier.fillMaxWidth().clickable {
                    if (choice.folder == null) {
                        selected = choice
                    } else {
                        // Consume a matched directory name, but preserve a file search while drilling
                        // through unrelated folders (for example searching for note inside docs).
                        val name = choice.folder.substringAfterLast('/')
                        val consumed = if (name.contains(query, ignoreCase = true)) leaf else location?.consumed.orEmpty()
                        location = ReferenceLocation(choice.folder, consumed)
                    }
                }.padding(horizontal = 10.dp, vertical = 10.dp),
                    style = MaterialTheme.typography.bodyMedium, maxLines = 1,
                    overflow = if (files) TextOverflow.StartEllipsis else TextOverflow.Ellipsis)
            }
        }
    }
    selected?.let { choice ->
        ReferencePreview(choice, dismiss = { selected = null }) { text ->
            val title = strings.get(kind.title)
            val caption = referenceCaption(kind, title) { strings.get(R.string.ref_caption, title, choice.label) }
            val document = referenceDocument(caption, text)
            append(ReferenceSelection(draft.text, token), document)
            selected = null
        }
    }
}

private data class ReferenceLocation(val path: String, val consumed: String)

@Composable
private fun ReferenceBreadcrumbs(path: String, navigate: (String) -> Unit) {
    val strings = uiStrings()
    val scroll = rememberScrollState()
    LaunchedEffect(path, scroll.maxValue) { scroll.scrollTo(scroll.maxValue) }
    Row(Modifier.fillMaxWidth().horizontalScroll(scroll), verticalAlignment = Alignment.CenterVertically) {
        val label = MaterialTheme.typography.labelLarge
        val link = MaterialTheme.colorScheme.primary
        val padding = Modifier.padding(horizontal = 10.dp, vertical = 10.dp)
        Text(strings.get(R.string.ref_folder, strings.get(R.string.ref_root)),
            Modifier.clickable { navigate("") }.then(padding), color = link, style = label)
        val parts = remember(path) { referenceBreadcrumbs(path) }
        parts.forEach { (name, target) ->
            Icon(painterResource(R.drawable.ic_chat_chevron_down), null, Modifier.size(14.dp).rotate(-90f),
                tint = MaterialTheme.colorScheme.onSurfaceVariant)
            if (target == path) Text(name, padding, style = label)
            else Text(name, Modifier.clickable { navigate(target) }.then(padding), color = link, style = label)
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
            ThetaSheetHeader(choice.label, dismiss, navigationLabel = strings.get(R.string.ref_cancel))
            Text(strings.get(R.string.ref_preview), style = MaterialTheme.typography.bodySmall)
            val info = preview
            if (info == null) Text(strings.get(if (failed) R.string.ref_failed else R.string.ref_loading))
            else {
                if (info.earlier) Text(strings.get(R.string.ref_earlier), style = MaterialTheme.typography.bodySmall)
                if (info.clipped || info.uncheckedTail) Text(strings.get(if (info.clipped) R.string.ref_clipped
                    else R.string.ref_limit_reached), style = MaterialTheme.typography.bodySmall)
                val overLimit = info.text.length > REFERENCE_TEXT_LIMIT
                if (overLimit) Text(strings.get(R.string.ref_too_long, REFERENCE_TEXT_LIMIT),
                    color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
                ThetaTextField(value = info.text, onValueChange = { preview = info.copy(text = it) }, isError = overLimit,
                    modifier = Modifier.fillMaxWidth().weight(1f, fill = false), minLines = 3, maxLines = 10)
            }
            ThetaPrimaryButton(enabled = info != null && canAttachReference(info.text), modifier = Modifier.fillMaxWidth(),
                onClick = { preview?.text?.takeIf(::canAttachReference)?.let(confirm) }) {
                ThetaActionLabel(strings.get(R.string.ref_attach), R.drawable.ic_chat_attach)
            }
        }
    }
}
