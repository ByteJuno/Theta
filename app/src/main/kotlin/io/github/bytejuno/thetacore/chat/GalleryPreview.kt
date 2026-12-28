package io.github.bytejuno.thetacore.chat

import android.content.Intent
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import io.github.bytejuno.thetacore.R
import io.github.bytejuno.thetacore.ui.theme.*
import io.github.bytejuno.thetacore.uiStrings
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@Composable
internal fun GalleryPreview(source: GallerySource, items: List<GeneratedImageGalleryItem>, initial: Int,
    actions: GalleryActions?, draftId: String?, onPage: (GeneratedImageGalleryItem) -> Unit,
    close: () -> Unit, delete: (GeneratedImageGalleryItem) -> Unit) {
    val strings = uiStrings()
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val pager = rememberPagerState(initialPage = initial, pageCount = { items.size })
    val item = items[pager.settledPage]
    val ready = remember { mutableStateMapOf<String, Boolean>() }
    var busy by remember { mutableStateOf(false) }
    val idle = !busy && !pager.isScrollInProgress
    val available = idle && ready[item.key] == true
    LaunchedEffect(item.key) { onPage(item) }
    fun export(share: Boolean) {
        if (busy || !available) return
        busy = true
        scope.launch {
            try {
                val intent = withContext(Dispatchers.IO) {
                    val bytes = requireNotNull(source.read(item))
                    if (share) galleryShareIntent(context, bytes) else {
                        saveGeneratedImageToPhotos(context, bytes, item.key)
                        null
                    }
                }
                if (intent != null) {
                    val chooser = Intent.createChooser(intent, strings.get(R.string.gallery_share))
                    context.startActivity(chooser)
                } else showGalleryToast(context, strings, R.string.gallery_saved)
            } catch (cancelled: CancellationException) { throw cancelled }
            catch (_: Exception) {
                val message = if (share) R.string.gallery_share_failed else R.string.gallery_save_failed
                showGalleryToast(context, strings, message)
            } finally { busy = false }
        }
    }
    if (!LocalThetaPageActive.current) return
    Dialog(onDismissRequest = close, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Surface(Modifier.fillMaxSize(), color = LocalThetaThemeTokens.current.canvas) {
            BoxWithConstraints(Modifier.fillMaxSize().safeDrawingPadding()) {
                val detailHeight = maxHeight * 0.43f
                Column(Modifier.fillMaxSize()) {
                    Row(Modifier.fillMaxWidth().padding(horizontal = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                        ThetaIconButton(close) { Icon(painterResource(R.drawable.ic_settings_back), strings.get(R.string.close)) }
                        Text(strings.get(R.string.gallery_position, pager.settledPage + 1, items.size),
                            Modifier.weight(1f), style = MaterialTheme.typography.titleMedium)
                        ThetaIconButton(onClick = { delete(item) }, enabled = idle) {
                            Icon(painterResource(R.drawable.ic_chat_delete), strings.get(R.string.gallery_delete))
                        }
                    }
                    HorizontalPager(pager, Modifier.weight(1f).fillMaxWidth(), userScrollEnabled = !busy,
                        key = { items[it].key }) { page ->
                        val pageItem = items[page]
                        DisposableEffect(pageItem.key) { onDispose { ready.remove(pageItem.key) } }
                        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                            GalleryBitmap(source, pageItem, thumbnail = false) { ready[pageItem.key] = it }
                        }
                    }
                    if (busy) ThetaLinearProgress(Modifier.fillMaxWidth())
                    key(item.key) {
                        Column(Modifier.fillMaxWidth().heightIn(max = detailHeight).verticalScroll(rememberScrollState())
                            .padding(horizontal = 16.dp, vertical = 12.dp), verticalArrangement = Arrangement.spacedBy(5.dp)) {
                            SelectionContainer {
                                Text(item.prompt.ifBlank { strings.get(R.string.gallery_no_prompt) },
                                    Modifier.heightIn(max = 72.dp).verticalScroll(rememberScrollState()),
                                    style = MaterialTheme.typography.bodyLarge)
                            }
                            GalleryMetadata(item)
                            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                ThetaPrimaryButton({ export(false) }, Modifier.weight(1f), enabled = available) { Text(strings.get(R.string.gallery_save)) }
                                ThetaTonalButton({ export(true) }, Modifier.weight(1f), enabled = available) { Text(strings.get(R.string.gallery_share)) }
                            }
                            if (actions != null) {
                                FlowRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                                    if (actions.attach != null && draftId != null && actions.sessionId == draftId) {
                                        ThetaTextButton(onClick = {
                                            actions.attach.invoke { withContext(Dispatchers.IO) { source.read(item) } }
                                            close()
                                        }, enabled = available) { Text(strings.get(R.string.chat_image_attach_again)) }
                                    }
                                    if (actions.reusePrompt != null && draftId != null && actions.sessionId == draftId && item.prompt.isNotBlank()) {
                                        ThetaTextButton(onClick = { actions.reusePrompt.invoke(item.prompt); close() }, enabled = idle) {
                                            Text(strings.get(R.string.gallery_reuse_prompt))
                                        }
                                    }
                                    ThetaTextButton(onClick = { close(); actions.openSession(item.image.sessionId) }, enabled = idle) {
                                        Text(strings.get(R.string.gallery_source))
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
