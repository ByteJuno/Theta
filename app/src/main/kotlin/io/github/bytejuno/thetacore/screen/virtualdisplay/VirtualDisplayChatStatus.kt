package io.github.bytejuno.thetacore.screen.virtualdisplay

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.os.PowerManager
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import io.github.bytejuno.thetacore.R
import io.github.bytejuno.thetacore.ui.theme.LocalThetaThemeTokens
import io.github.bytejuno.thetacore.ui.theme.ThetaExpandable
import io.github.bytejuno.thetacore.ui.theme.WithSafeSquircle
import io.github.bytejuno.thetacore.uiStrings
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import top.yukonga.miuix.kmp.squircle.squircleBorder
import top.yukonga.miuix.kmp.squircle.squircleSurface

private fun decodePreviewBitmap(frame: CaptureFrame): Bitmap? {
    val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
    BitmapFactory.decodeByteArray(frame.jpeg, 0, frame.jpeg.size, bounds)
    if (bounds.outWidth !in 1..1600 || bounds.outHeight !in 1..1600) return null
    val options = BitmapFactory.Options().apply {
        inSampleSize = 1
        while (maxOf(bounds.outWidth, bounds.outHeight) / inSampleSize > 480) inSampleSize *= 2
    }
    return BitmapFactory.decodeByteArray(frame.jpeg, 0, frame.jpeg.size, options)
}

private fun resolveAppLabel(context: Context, packageName: String?): String? {
    if (packageName.isNullOrBlank()) return null
    return runCatching {
        val pm = context.packageManager
        val info = pm.getApplicationInfo(packageName, 0)
        pm.getApplicationLabel(info).toString().takeIf { it.isNotBlank() }
    }.getOrNull() ?: packageName
}

@Composable
internal fun VirtualDisplayChatStatus(runId: String?) {
    if (runId == null) return
    val context = LocalContext.current
    val runtime = remember { VirtualDisplayRuntime.get(context) }
    val state by runtime.session.state.collectAsState()
    val scope = rememberCoroutineScope()
    var failed by remember(state.generation) { mutableStateOf(false) }
    var busy by remember { mutableStateOf(false) }
    var expanded by rememberSaveable(state.generation) { mutableStateOf(false) }
    var frame by remember(state.generation) { mutableStateOf<CaptureFrame?>(null) }
    var bitmap by remember(state.generation) { mutableStateOf<ImageBitmap?>(null) }
    var previewError by remember(state.generation) { mutableStateOf(false) }

    val active = state.displayId != null && state.executionId == runId && !state.closing
    val power = remember(context) { context.getSystemService(PowerManager::class.java) }
    val preview = remember(runtime, scope) {
        VirtualDisplayPreview(
            scope = scope,
            capture = { generation ->
                withContext(NonCancellable + Dispatchers.IO) { runtime.session.preview(generation) }
            },
            show = { next ->
                frame = next
                bitmap = next?.let { decodePreviewBitmap(it)?.asImageBitmap() }
                if (next != null) previewError = false
            },
            failed = { previewError = true },
        )
    }
    DisposableEffect(preview) {
        onDispose { preview.close() }
    }
    LaunchedEffect(active, expanded, state.generation) {
        preview.update(
            generation = state.generation.takeIf { active },
            expanded = expanded,
            interactive = power?.isInteractive == true,
        )
    }

    val strings = uiStrings()
    val colors = MaterialTheme.colorScheme
    val tokens = LocalThetaThemeTokens.current
    if (failed) {
        Text(
            strings.get(R.string.virtual_takeover_failed),
            color = colors.error,
            style = MaterialTheme.typography.bodySmall,
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 2.dp),
        )
    }
    if (!active) return

    val actions = remember { virtualDisplayTakeover(context, runtime.session) }
    val appLabel = remember(context, state.activePackageName) { resolveAppLabel(context, state.activePackageName) }
    val bgColor = colors.surfaceContainerHigh.copy(alpha = 0.88f)
    val borderColor = colors.outlineVariant.copy(alpha = 0.30f)

    val cardContent: @Composable () -> Unit = {
        Column(Modifier.fillMaxWidth().padding(horizontal = 10.dp, vertical = 6.dp)) {
            Row(
                Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Box(
                    Modifier.size(width = 20.dp, height = 32.dp)
                        .clip(RoundedCornerShape(5.dp))
                        .background(colors.surfaceContainerHighest),
                    contentAlignment = Alignment.Center,
                ) {
                    val thumb = bitmap
                    if (thumb != null) {
                        Image(
                            bitmap = thumb,
                            contentDescription = null,
                            contentScale = ContentScale.Crop,
                            modifier = Modifier.fillMaxSize(),
                        )
                    } else {
                        Box(
                            Modifier.size(5.dp).clip(CircleShape).background(colors.primary.copy(alpha = 0.65f)),
                        )
                    }
                }
                Column(Modifier.weight(1f)) {
                    Text(
                        strings.get(R.string.timeline_background),
                        style = MaterialTheme.typography.labelMedium,
                        color = colors.onSurface,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    if (!appLabel.isNullOrBlank()) {
                        Text(
                            appLabel,
                            style = MaterialTheme.typography.labelSmall,
                            color = colors.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
                Text(
                    strings.get(if (expanded) R.string.virtual_preview_collapse else R.string.virtual_preview_expand),
                    style = MaterialTheme.typography.labelMedium,
                    color = colors.onSurfaceVariant,
                    modifier = Modifier.clip(RoundedCornerShape(8.dp))
                        .clickable(role = Role.Button) { expanded = !expanded }
                        .padding(horizontal = 8.dp, vertical = 6.dp),
                )
                val takeoverEnabled = !busy && !state.closing && state.activePackageName != null
                Text(
                    strings.get(R.string.virtual_takeover),
                    style = MaterialTheme.typography.labelMedium,
                    color = if (takeoverEnabled) colors.primary else colors.onSurfaceVariant.copy(alpha = 0.45f),
                    modifier = Modifier.clip(RoundedCornerShape(8.dp))
                        .clickable(enabled = takeoverEnabled, role = Role.Button) {
                            val expected = state
                            busy = true
                            scope.launch { try { failed = !actions.act(expected, true) } finally { busy = false } }
                        }
                        .padding(horizontal = 8.dp, vertical = 6.dp),
                )
            }
            ThetaExpandable(expanded) {
                Box(
                    Modifier.fillMaxWidth()
                        .padding(top = 8.dp)
                        .height(180.dp)
                        .clip(RoundedCornerShape(14.dp))
                        .background(colors.surfaceContainerHighest),
                    contentAlignment = Alignment.Center,
                ) {
                    val liveBitmap = bitmap
                    val secure = frame?.isLikelyProtectedBlackFrame == true
                    if (liveBitmap != null && !secure) {
                        Image(
                            bitmap = liveBitmap,
                            contentDescription = strings.get(R.string.virtual_preview_label),
                            contentScale = ContentScale.Fit,
                            modifier = Modifier.fillMaxSize(),
                        )
                    } else {
                        Text(
                            strings.get(
                                when {
                                    secure -> R.string.virtual_preview_secure
                                    previewError -> R.string.virtual_preview_failed
                                    else -> R.string.virtual_preview_loading
                                },
                            ),
                            style = MaterialTheme.typography.bodySmall,
                            color = colors.onSurfaceVariant,
                            modifier = Modifier.padding(horizontal = 16.dp),
                        )
                    }
                }
            }
        }
    }

    val outerModifier = Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 4.dp)
    if (tokens.hyper) {
        WithSafeSquircle {
            Box(
                outerModifier.squircleSurface(color = bgColor, cornerRadius = 16.dp)
                    .squircleBorder(0.5.dp, borderColor, cornerRadius = 16.dp),
            ) { cardContent() }
        }
    } else {
        Surface(
            modifier = outerModifier,
            shape = RoundedCornerShape(16.dp),
            color = bgColor,
            border = androidx.compose.foundation.BorderStroke(0.5.dp, borderColor),
        ) { cardContent() }
    }
}
