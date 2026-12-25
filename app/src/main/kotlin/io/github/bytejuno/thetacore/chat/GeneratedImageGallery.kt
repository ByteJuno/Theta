package io.github.bytejuno.thetacore.chat

import android.content.Context
import android.text.format.Formatter
import android.widget.Toast
import androidx.compose.foundation.Image
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.grid.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import io.github.bytejuno.thetacore.R
import io.github.bytejuno.thetacore.UiStrings
import io.github.bytejuno.thetacore.settings.*
import io.github.bytejuno.thetacore.ui.theme.*
import io.github.bytejuno.thetacore.uiStrings
import top.yukonga.miuix.kmp.icon.MiuixIcons
import top.yukonga.miuix.kmp.icon.symbol.Delete
import top.yukonga.miuix.kmp.icon.symbol.Refresh
import top.yukonga.miuix.kmp.icon.symbol.Settings
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.text.DateFormat
import java.util.Date

internal fun showGalleryToast(context: Context, strings: UiStrings, message: Int) {
    context.mainExecutor.execute { Toast.makeText(context, strings.get(message), Toast.LENGTH_SHORT).show() }
}

private data class GalleryDeletion(val items: List<GeneratedImageGalleryItem>, val title: Int)

@Composable
internal fun GeneratedImageGalleryScreen(
    source: GallerySource, back: () -> Unit, actions: GalleryActions? = null, configure: () -> Unit = {},
) {
    val strings = uiStrings()
    val context = LocalContext.current
    val focus = LocalFocusManager.current
    val scope = rememberCoroutineScope()
    val draftId by rememberSaveable { mutableStateOf(actions?.sessionId) }
    var revision by remember(source) { mutableIntStateOf(0) }
    var images by remember(source, revision) { mutableStateOf<List<GeneratedImageGalleryItem>?>(null) }
    var failed by remember(source, revision) { mutableStateOf(false) }
    var query by rememberSaveable { mutableStateOf("") }
    var preview by rememberSaveable { mutableStateOf<String?>(null) }
    var deletion by remember(source) { mutableStateOf<GalleryDeletion?>(null) }
    var deleting by remember(source) { mutableStateOf(false) }
    val matches = remember(images, query) { images.orEmpty().matchingImages(query) }
    val grid = rememberLazyGridState()
    val clearSearch: () -> Unit = { query = ""; grid.requestScrollToItem(0); focus.clearFocus() }
    val refresh: () -> Unit = { preview = null; deletion = null; revision += 1 }
    fun summary(items: List<GeneratedImageGalleryItem>) = strings.get(R.string.gallery_summary, items.size,
        Formatter.formatShortFileSize(context, items.sumOf { it.image.sizeBytes }))
    fun remove(item: GeneratedImageGalleryItem) { deletion = GalleryDeletion(listOf(item), R.string.gallery_delete_title) }
    LaunchedEffect(source, revision) {
        try {
            images = withContext(Dispatchers.IO) { pruneGalleryShares(context); source.list() }
        } catch (cancelled: CancellationException) { throw cancelled }
        catch (_: Exception) { failed = true }
    }
    ToolsPage(strings.get(R.string.gallery_title), back, actions = {
        SettingsHeaderIconAction(
            symbol = MiuixIcons.Symbol.Settings,
            fallbackDrawable = R.drawable.ic_drawer_settings,
            description = strings.get(R.string.image_settings_title),
            enabled = !deleting,
        ) { configure() }
        SettingsHeaderIconAction(
            symbol = MiuixIcons.Symbol.Refresh,
            fallbackDrawable = R.drawable.ic_chat_refresh,
            description = strings.get(R.string.gallery_refresh),
            enabled = (failed || images != null) && !deleting,
        ) { refresh() }
        if (matches.isNotEmpty()) {
            val filtered = query.isNotBlank()
            SettingsHeaderIconAction(
                symbol = MiuixIcons.Symbol.Delete,
                fallbackDrawable = R.drawable.ic_chat_delete,
                description = strings.get(if (filtered) R.string.gallery_clear_results else R.string.gallery_clear),
                enabled = !deleting,
            ) {
                focus.clearFocus()
                deletion = GalleryDeletion(matches, if (filtered) R.string.gallery_results_title else R.string.gallery_clear_title)
            }
        }
    }) {
        val sidePadding = LocalSettingsSidePadding.current
        if (images == null && !failed) ThetaLinearProgress(Modifier.fillMaxWidth())
        else if (failed || images.isNullOrEmpty()) {
            Column(Modifier.verticalScroll(rememberScrollState()).padding(start = sidePadding + 16.dp, end = sidePadding + 16.dp, top = 16.dp, bottom = 16.dp)) {
                SettingsEmptyStateCard(R.drawable.ic_chat_gallery,
                    strings.get(if (failed) R.string.gallery_unavailable else R.string.gallery_empty),
                    strings.get(if (failed) R.string.gallery_load_failed else R.string.gallery_empty_hint),
                    actionLabel = strings.get(if (failed) R.string.gallery_refresh else R.string.gallery_configure),
                    onAction = if (failed) refresh else configure)
            }
        } else {
            ThetaSearchField(query, {
                query = it
                grid.requestScrollToItem(0)
            }, strings.get(R.string.gallery_search), Modifier.padding(horizontal = sidePadding + 14.dp), onClear = clearSearch)
            if (matches.isEmpty()) {
                Column(Modifier.verticalScroll(rememberScrollState()).padding(start = sidePadding + 14.dp, end = sidePadding + 14.dp, top = 14.dp, bottom = 14.dp)) {
                    SettingsEmptyStateCard(R.drawable.ic_chat_search, strings.get(R.string.gallery_no_matches),
                        strings.get(R.string.gallery_try_search), strings.get(R.string.chat_search_clear), onAction = clearSearch)
                }
            } else {
                Text(summary(matches), Modifier.padding(horizontal = sidePadding + 18.dp, vertical = 10.dp),
                    color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.labelLarge)
                BoxWithConstraints(Modifier.fillMaxSize()) {
                    val contentWidth = (maxWidth - sidePadding * 2).coerceAtLeast(0.dp)
                    LazyVerticalGrid(GridCells.Fixed((contentWidth / 165.dp).toInt().coerceIn(2, 4)),
                        state = grid, contentPadding = PaddingValues(start = sidePadding + 12.dp, end = sidePadding + 12.dp, bottom = 20.dp),
                        verticalArrangement = Arrangement.spacedBy(12.dp), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        items(matches, key = { it.key }) { item ->
                            GalleryTile(source, item, open = { focus.clearFocus(); preview = item.key }, delete = { remove(item) })
                        }
                    }
                }
            }
        }
    }
    val index = preview?.let { key -> matches.indexOfFirst { it.key == key } } ?: -1
    if (index >= 0) GalleryPreview(source, matches, index, actions, draftId,
        onPage = { preview = it.key }, close = { preview = null }, delete = ::remove)
    deletion?.let { request ->
        ThetaDialog(title = strings.get(request.title), onDismissRequest = { if (!deleting) deletion = null },
            confirmLabel = strings.get(R.string.gallery_confirm_delete), confirmEnabled = !deleting,
            dismissLabel = strings.get(R.string.cancel), dismissEnabled = !deleting, destructive = true, onConfirm = {
                if (!deleting) {
                    deleting = true
                    scope.launch {
                        val message = try {
                            val count = withContext(Dispatchers.IO) { source.delete(request.items) }
                            check(count == request.items.size)
                            R.string.gallery_deleted
                        } catch (cancelled: CancellationException) { throw cancelled }
                        catch (_: Exception) { R.string.gallery_delete_failed }
                        finally { deleting = false }
                        refresh()
                        showGalleryToast(context, strings, message)
                    }
                }
            }) {
            Text(strings.get(R.string.gallery_delete_message, summary(request.items)))
            if (deleting) ThetaLinearProgress(Modifier.fillMaxWidth())
        }
    }
}

@Composable
private fun GalleryTile(source: GallerySource, item: GeneratedImageGalleryItem, open: () -> Unit, delete: () -> Unit) {
    val strings = uiStrings()
    SettingsCard {
        Column(Modifier.fillMaxWidth().clickable(onClick = open)) {
            Box(Modifier.fillMaxWidth().aspectRatio(1f), contentAlignment = Alignment.Center) {
                GalleryBitmap(source, item, thumbnail = true)
                ThetaIconButton(onClick = delete, modifier = Modifier.align(Alignment.TopEnd)) {
                    Surface(shape = CircleShape, color = MaterialTheme.colorScheme.surface.copy(alpha = 0.88f)) {
                        Icon(painterResource(R.drawable.ic_chat_delete), strings.get(R.string.gallery_delete),
                            Modifier.padding(7.dp).size(17.dp))
                    }
                }
            }
            Column(Modifier.padding(horizontal = 12.dp, vertical = 10.dp), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                Text(item.prompt.ifBlank { strings.get(R.string.gallery_no_prompt) }, maxLines = 2,
                    overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.bodyMedium)
                GalleryMetadata(item)
            }
        }
    }
}

@Composable
internal fun GalleryMetadata(item: GeneratedImageGalleryItem) {
    val context = LocalContext.current
    val strings = uiStrings()
    val labels = listOfNotNull(item.sessionTitle, item.image.model).filter(String::isNotBlank)
    val label = labels.reduceOrNull { a, b -> strings.get(R.string.gallery_meta, a, b) }
    val bytes = Formatter.formatShortFileSize(context, item.image.sizeBytes)
    val date = item.image.generatedAt?.let { DateFormat.getDateInstance(DateFormat.SHORT).format(Date(it)) }
    val style = MaterialTheme.typography.labelSmall
    val color = MaterialTheme.colorScheme.onSurfaceVariant
    label?.let { Text(it, style = style, color = color, maxLines = 1, overflow = TextOverflow.Ellipsis) }
    Text(if (date == null) bytes else strings.get(R.string.gallery_meta, date, bytes), style = style, color = color)
}

@Composable
internal fun GalleryBitmap(source: GallerySource, item: GeneratedImageGalleryItem, thumbnail: Boolean,
    onDecoded: (Boolean) -> Unit = {}) {
    var image by remember(source, item) { mutableStateOf<ImageBitmap?>(null) }
    var failed by remember(source, item) { mutableStateOf(false) }
    val notify by rememberUpdatedState(onDecoded)
    LaunchedEffect(source, item, thumbnail) {
        try {
            image = withContext(Dispatchers.IO) { source.bitmap(item, if (thumbnail) 480 else 2048).asImageBitmap() }
        } catch (cancelled: CancellationException) { throw cancelled }
        catch (_: Exception) { failed = true }
        notify(image != null)
    }
    val bitmap = image
    when {
        bitmap != null && !thumbnail -> ZoomablePhoto(bitmap, uiStrings().get(R.string.gallery_preview), Modifier.fillMaxSize())
        bitmap != null -> Image(bitmap, uiStrings().get(R.string.chat_image_description), Modifier.fillMaxSize(),
            contentScale = ContentScale.Crop)
        failed && thumbnail -> Icon(painterResource(R.drawable.ic_chat_gallery), uiStrings().get(R.string.chat_image_unavailable))
        failed -> Text(uiStrings().get(R.string.chat_image_unavailable), Modifier.padding(24.dp))
        else -> ThetaCircularProgress()
    }
}
