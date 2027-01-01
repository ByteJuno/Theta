package io.github.bytejuno.thetacore.chat

import io.github.bytejuno.thetacore.ui.theme.Corner
import io.github.bytejuno.thetacore.ui.theme.ThetaIconButton
import io.github.bytejuno.thetacore.ui.theme.ThetaTextButton
import io.github.bytejuno.thetacore.ui.theme.thetaCorner
import io.github.bytejuno.thetacore.ui.theme.thetaShape
import top.yukonga.miuix.kmp.squircle.squircleSurface
import io.github.bytejuno.thetacore.ui.theme.WithSafeSquircle
import io.github.bytejuno.thetacore.ui.theme.LocalThetaThemeTokens
import androidx.compose.ui.draw.clip
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.clickable
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.Alignment
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.unit.dp
import io.github.bytejuno.thetacore.R
import io.github.bytejuno.thetacore.uiStrings
import io.github.bytejuno.thetacore.agent.ledger.InvocationRecord
import io.github.bytejuno.thetacore.agent.protocol.BlobRef
import io.github.bytejuno.thetacore.ui.theme.ThetaDialog
import io.github.bytejuno.thetacore.ui.theme.ThetaLinearProgress
import io.github.bytejuno.thetacore.ui.theme.thetaIconPainter
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

@Composable
internal fun ChatImage(record: InvocationRecord, actions: ChatUiActions) {
    key(record.input.sessionId, record.callId, record.revision) {
        HistoryImage(R.string.chat_image_description, Modifier.fillMaxWidth().heightIn(max = 420.dp).wrapContentSize(),
            actions.attachFromHistory, reportMissing = record.result?.text == IMAGE_COMPLETE) {
            actions.generatedImage(record.input.sessionId, record.callId)
        }
    }
}

@Composable
internal fun ScreenFramePreview(record: InvocationRecord, load: suspend (InvocationRecord) -> ByteArray?) {
    key(record.input.sessionId, record.callId, record.revision) {
        HistoryImage(R.string.chat_builtin_screen_capture, Modifier.sizeIn(maxWidth = 200.dp, maxHeight = 160.dp),
            attach = null) { load(record) }
    }
}

@Composable
internal fun UserChatImage(blob: BlobRef, sessionId: String?,
    attach: ((suspend () -> ByteArray?) -> Unit)? = null, load: suspend (String, String) -> ByteArray?) {
    key(sessionId, blob.id) {
        HistoryImage(R.string.chat_image_user_description, Modifier.sizeIn(maxWidth = 200.dp, maxHeight = 160.dp),
            attach) { sessionId?.let { load(it, blob.id) } }
    }
}

@Composable
private fun HistoryImage(description: Int, modifier: Modifier, attach: ((suspend () -> ByteArray?) -> Unit)?,
    reportMissing: Boolean = true, load: suspend () -> ByteArray?) {
    val strings = uiStrings()
    var bitmap by remember { mutableStateOf<android.graphics.Bitmap?>(null) }
    var loading by remember { mutableStateOf(true) }
    var failed by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) {
        try {
            bitmap = withContext(Dispatchers.IO) { load()?.let(::decodeImage) }
            failed = bitmap == null && reportMissing
        } catch (error: CancellationException) { throw error }
        catch (_: Exception) { failed = true }
        finally { loading = false }
    }
    if (loading) ThetaLinearProgress(Modifier.fillMaxWidth())
    if (failed) Text(strings.get(R.string.chat_image_unavailable), color = MaterialTheme.colorScheme.error)
    var preview by rememberSaveable { mutableStateOf(false) }
    bitmap?.let { image ->
        Image(image.asImageBitmap(), strings.get(description),
            modifier = modifier.aspectRatio(image.width.toFloat() / image.height)
                .clip(thetaShape(Corner.TAG))
                .clickable(onClickLabel = strings.get(R.string.chat_preview_image)) { preview = true }, contentScale = ContentScale.Fit)
        if (preview) ThetaDialog(
            onDismissRequest = { preview = false },
            confirmLabel = strings.get(if (attach == null) R.string.chat_close else R.string.chat_image_attach_again),
            onConfirm = { preview = false; attach?.invoke(load) },
            dismissLabel = if (attach == null) null else strings.get(R.string.chat_close),
        ) {
            ZoomablePhoto(image.asImageBitmap(), strings.get(description),
                Modifier.fillMaxWidth().heightIn(max = 480.dp).wrapContentSize().aspectRatio(image.width.toFloat() / image.height))
        }
    }
}

@Composable
internal fun PendingImagePreview(item: PendingUserImage, enabled: Boolean, compact: Boolean = false, onRemove: () -> Unit) {
    val strings = uiStrings()
    var bitmap by remember(item.localId) { mutableStateOf<android.graphics.Bitmap?>(null) }
    LaunchedEffect(item.localId) {
        bitmap = withContext(Dispatchers.IO) { runCatching { decodeImage(item.bytes, 384) }.getOrNull() }
    }
    val removeSource = remember { MutableInteractionSource() }
    if (compact) {
        DraftImageSurface {
            Row(Modifier.padding(4.dp), verticalAlignment = Alignment.CenterVertically) {
                Box(Modifier.size(48.dp)) {
                    bitmap?.let { image ->
                        Image(image.asImageBitmap(), strings.get(R.string.chat_image_user_description),
                            modifier = Modifier.fillMaxSize().clip(thetaShape(Corner.TAG)), contentScale = ContentScale.Crop)
                    }
                }
                ThetaIconButton(onClick = onRemove, enabled = enabled,
                    modifier = Modifier.size(48.dp)) {
                    Icon(thetaIconPainter(R.drawable.ic_chat_remove_image), strings.get(R.string.chat_image_remove))
                }
            }
        }
    } else DraftImageSurface(Modifier.width(96.dp)) {
        Column(Modifier.padding(6.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            bitmap?.let { image ->
                Image(
                    image.asImageBitmap(),
                    contentDescription = strings.get(R.string.chat_image_user_description),
                    modifier = Modifier.fillMaxWidth().height(72.dp).clip(thetaShape(Corner.TAG)),
                    contentScale = ContentScale.Crop,
                )
            }
            ThetaTextButton(onClick = onRemove, enabled = enabled,
                modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)) {
                Text(strings.get(R.string.chat_image_remove))
            }
        }
    }
}


@Composable
private fun DraftImageSurface(modifier: Modifier = Modifier, content: @Composable () -> Unit) {
    val colors = MaterialTheme.colorScheme
    if (LocalThetaThemeTokens.current.hyper) {
        WithSafeSquircle {
            Box(modifier.squircleSurface(color = colors.surfaceContainerHigh, cornerRadius = thetaCorner(Corner.CONTROL))) { content() }
        }
    } else Surface(modifier = modifier, shape = thetaShape(Corner.CONTROL), color = colors.surfaceContainerHigh,
        border = BorderStroke(0.7.dp, colors.outlineVariant.copy(alpha = 0.5f))) { content() }
}
