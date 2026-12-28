package io.github.bytejuno.thetacore.chat

import io.github.bytejuno.thetacore.ui.theme.Corner
import io.github.bytejuno.thetacore.ui.theme.ThetaTextButton
import io.github.bytejuno.thetacore.ui.theme.thetaCorner
import io.github.bytejuno.thetacore.ui.theme.thetaShape
import top.yukonga.miuix.kmp.squircle.squircleSurface
import io.github.bytejuno.thetacore.ui.theme.WithSafeSquircle
import io.github.bytejuno.thetacore.ui.theme.MessageTextSize
import io.github.bytejuno.thetacore.ui.theme.EditorialLineHeightStyle
import io.github.bytejuno.thetacore.ui.theme.LocalThetaThemeTokens
import io.github.bytejuno.thetacore.ui.theme.ThetaCircularProgress
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.github.bytejuno.thetacore.R
import io.github.bytejuno.thetacore.agent.ledger.*
import io.github.bytejuno.thetacore.uiStrings
import kotlinx.coroutines.*

internal fun ChatComposerDraft.removeDocument(id: String) {
    documents = documents.filterNot { it.id == id }
    error = null
}

internal fun documentError(error: Exception): Int = when ((error as? DocumentException)?.reason) {
    DocumentFailure.UNSUPPORTED -> R.string.document_unsupported
    DocumentFailure.TOO_LARGE -> R.string.document_too_large
    DocumentFailure.TOO_LONG -> R.string.document_too_long
    DocumentFailure.TOO_MANY_PAGES -> R.string.document_too_many_pages
    DocumentFailure.ENCRYPTED -> R.string.document_encrypted
    DocumentFailure.EMPTY -> R.string.document_empty
    else -> R.string.document_invalid
}

private val documentImports = mutableStateMapOf<String, Boolean>()
private val documentImportErrors = mutableStateMapOf<String, Int>()
private val documentImportUpdates = kotlinx.coroutines.flow.MutableStateFlow<Pair<String, Long>?>(null)
// Draft helpers do not need Android's main dispatcher; create the scope only for the picker.
private val documentImportScope by lazy {
    CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
}

@Composable
internal fun rememberDocumentPicker(drafts: ChatComposerDrafts, session: String?, owner: ChatSessionOwner): () -> Unit {
    val context = LocalContext.current.applicationContext
    val scope = documentImportScope
    val importing = session?.let { documentImports[it] } == true
    val importError = session?.let { documentImportErrors[it] }
    LaunchedEffect(session, importing, importError) {
        drafts[session].importing = importing
        if (importError != null) drafts[session].error = importError
    }
    LaunchedEffect(drafts) {
        documentImportUpdates.collect { update -> update?.let { drafts.refreshDocuments(it.first) } }
    }
    var pickerSession by rememberSaveable { mutableStateOf<String?>(null) }
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) scope.launch {
            val id = pickerSession
            val target = drafts.pickerTarget(id) { owner.open().join() } ?: return@launch
            if (id != null && documentImports[id] == true) return@launch
            if (target.documents.size >= DocumentLimits.PER_MESSAGE) {
                target.error = R.string.document_limit
                return@launch
            }
            target.importing = true; target.error = null
            if (id != null) { documentImports[id] = true; documentImportErrors.remove(id) }
            try {
                val document = DocumentImport.load(context, uri)
                if (drafts.isLiveDraft(id, target)) {
                    target.documents = (target.documents + document).take(DocumentLimits.PER_MESSAGE)
                    // Persist bytes before releasing the URI; no external permission is needed on restore.
                    drafts.checkpoint()
                    if (id != null) documentImportUpdates.value = id to System.nanoTime()
                }
            } catch (_: TimeoutCancellationException) {
                if (drafts.isLiveDraft(id, target)) target.error = R.string.document_invalid
                if (id != null) documentImportErrors[id] = R.string.document_invalid
            } catch (cancelled: CancellationException) { throw cancelled }
            catch (error: Exception) {
                if (drafts.isLiveDraft(id, target)) target.error = documentError(error)
                if (id != null) documentImportErrors[id] = documentError(error)
            } finally {
                target.importing = false
                if (id != null) documentImports.remove(id)
            }
        }
    }
    return {
        pickerSession = session
        picker.launch(DocumentExtraction.pickerTypes)
    }
}

@Composable
internal fun DocumentDraftPreview(draft: ChatDraftSnapshot, enabled: Boolean, remove: (String) -> Unit) {
    val strings = uiStrings()
    val colors = MaterialTheme.colorScheme
    val tokens = LocalThetaThemeTokens.current
    if (draft.importing) Row(verticalAlignment = Alignment.CenterVertically) {
        ThetaCircularProgress(size = 20.dp, strokeWidth = 2.dp)
        Text(strings.get(R.string.document_importing), Modifier.padding(start = 8.dp), style = MaterialTheme.typography.bodySmall)
    }
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        for (document in draft.documents) {
            val content: @Composable () -> Unit = {
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f).padding(start = 12.dp, top = 6.dp, bottom = 6.dp)) {
                        Text(document.name, maxLines = 2, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.bodyMedium)
                        Text(strings.get(R.string.document_size, document.size, document.text.codePointCount(0, document.text.length)),
                            style = MaterialTheme.typography.bodySmall, color = colors.onSurfaceVariant.copy(alpha = 0.78f))
                    }
                    ThetaTextButton(onClick = { remove(document.id) }, enabled = enabled,
                        modifier = Modifier.sizeIn(minWidth = 48.dp, minHeight = 48.dp)) {
                        Text(strings.get(R.string.document_remove))
                    }
                }
            }
            if (tokens.hyper) {
                WithSafeSquircle {
                    Box(Modifier.fillMaxWidth().squircleSurface(color = colors.surfaceContainerHigh, cornerRadius = thetaCorner(Corner.CONTROL))) { content() }
                }
            } else Surface(Modifier.fillMaxWidth(), shape = thetaShape(Corner.CONTROL),
                color = colors.surfaceContainerHigh) { content() }
        }
    }
}

@Composable
internal fun SentDocumentText(presentation: DocumentMessagePresentation, collapsed: Boolean) {
    val text = remember(presentation, collapsed) {
        if (collapsed && needsUserPreview(presentation.text)) clipLongUserText(presentation.text) else presentation.text
    }
    val strings = uiStrings()
    if (text.isNotEmpty()) androidx.compose.foundation.text.selection.SelectionContainer {
        MessageTextSize {
            Text(text, style = MaterialTheme.typography.bodyLarge.copy(lineHeight = 25.sp, lineHeightStyle = EditorialLineHeightStyle))
        }
    }
    for (document in presentation.documents) Column {
        Text(document.name, style = MaterialTheme.typography.bodyMedium)
        Text(strings.get(R.string.document_size, document.bytes, document.characters), style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.78f))
    }
}
