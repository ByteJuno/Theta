package io.github.bytejuno.thetacore.screen.virtualdisplay

import android.content.Context
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.os.PowerManager
import android.os.SystemClock
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import io.github.bytejuno.thetacore.R
import io.github.bytejuno.thetacore.ui.theme.Corner
import io.github.bytejuno.thetacore.ui.theme.LocalThetaThemeTokens
import io.github.bytejuno.thetacore.ui.theme.ThetaExpandable
import io.github.bytejuno.thetacore.ui.theme.WithSafeSquircle
import io.github.bytejuno.thetacore.ui.theme.thetaShape
import io.github.bytejuno.thetacore.uiStrings
import kotlin.math.hypot
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import top.yukonga.miuix.kmp.squircle.squircleBorder
import top.yukonga.miuix.kmp.squircle.squircleSurface

private fun decodePreviewBitmap(frame: CaptureFrame): Bitmap? {
    val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
    BitmapFactory.decodeByteArray(frame.jpeg, 0, frame.jpeg.size, bounds)
    if (bounds.outWidth !in 1..4096 || bounds.outHeight !in 1..4096) return null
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
internal fun VirtualDisplayChatStatus(runId: String?, compact: Boolean = false) {
    val context = LocalContext.current
    val runtime = remember { VirtualDisplayRuntime.get(context) }
    val state by runtime.session.state.collectAsState()
    val scope = rememberCoroutineScope()
    var failed by remember(state.generation) { mutableStateOf(false) }
    var busy by remember { mutableStateOf(false) }
    var expanded by rememberSaveable(state.generation) { mutableStateOf(true) }
    var frame by remember(state.generation) { mutableStateOf<CaptureFrame?>(null) }
    var bitmap by remember(state.generation) { mutableStateOf<ImageBitmap?>(null) }
    var previewError by remember(state.generation) { mutableStateOf(false) }

    val routes by VirtualDisplayRuntime.controlRoutes.active.collectAsState()
    val active = state.activeFor(routes) &&
        (state.executionId == null || (runId != null && state.executionId == runId))
    val touchEvent by runtime.session.touchEvent.collectAsState()
    val touchPulse = remember { Animatable(0f) }
    LaunchedEffect(touchEvent?.sequence) {
        if (touchEvent != null) {
            touchPulse.snapTo(1f)
            touchPulse.animateTo(0f, tween(durationMillis = 380, easing = FastOutSlowInEasing))
        }
    }
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val power = remember(context) { context.getSystemService(PowerManager::class.java) }
    var visible by remember(lifecycle) { mutableStateOf(false) }
    DisposableEffect(lifecycle, power) {
        val observer = LifecycleEventObserver { _, _ ->
            visible = lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED) && power?.isInteractive != false
        }
        lifecycle.addObserver(observer)
        onDispose { lifecycle.removeObserver(observer) }
    }
    val ready = active && state.activePackageName != null
    val watching = ready && visible && expanded
    // One decoder per display. StateFlow conflates frames while decoding, rather than
    // cancelling a slow decode every time another frame arrives.
    LaunchedEffect(watching, state.generation) {
        if (!watching) {
            frame = null
            bitmap = null
            return@LaunchedEffect
        }
        runtime.session.latestFrame.collect { next ->
            if (next == null || next.isLikelyProtectedBlackFrame) {
                frame = next
                bitmap = null
                previewError = false
            } else {
                val decoded = withContext(Dispatchers.Default) {
                    runCatching { decodePreviewBitmap(next)?.asImageBitmap() }.getOrNull()
                }
                if (decoded != null) {
                    frame = next
                    bitmap = decoded
                }
                previewError = decoded == null
            }
        }
    }
    val preview = remember(runtime, scope, state.generation) {
        VirtualDisplayPreview(
            scope = scope,
            capture = { generation ->
                withContext(NonCancellable + Dispatchers.IO) { runtime.session.preview(generation) }
            },
            show = {}, // session.preview already publishes to latestFrame
            failed = { previewError = true },
        )
    }
    DisposableEffect(preview) { onDispose { preview.close() } }
    LaunchedEffect(preview, watching) {
        preview.update(state.generation.takeIf { watching }, expanded, visible)
    }
    LaunchedEffect(state.activePackageName, touchEvent?.sequence) {
        if (watching) preview.refreshNow()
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
                Row(
                    Modifier.weight(1f)
                        .clip(thetaShape(Corner.TAG))
                        .clickable(role = Role.Button) { expanded = !expanded }
                        .padding(end = 4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    val thumbBorder = lerp(
                        colors.outlineVariant.copy(alpha = 0.25f),
                        colors.primary.copy(alpha = 0.85f),
                        touchPulse.value,
                    )
                    Box(
                        Modifier.size(width = 20.dp, height = 32.dp)
                            .clip(thetaShape(Corner.MICRO))
                            .background(colors.surfaceContainerHighest)
                            .border(0.75.dp, thumbBorder, thetaShape(Corner.MICRO)),
                        contentAlignment = Alignment.Center,
                    ) {
                        val thumb = bitmap.takeIf { watching }
                        if (thumb != null && frame?.isLikelyProtectedBlackFrame != true) {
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
                }
                Text(
                    strings.get(if (expanded) R.string.virtual_preview_collapse else R.string.virtual_preview_expand),
                    style = MaterialTheme.typography.labelMedium,
                    color = colors.onSurfaceVariant,
                    modifier = Modifier.clip(thetaShape(Corner.TAG))
                        .clickable(role = Role.Button) { expanded = !expanded }
                        .padding(horizontal = 8.dp, vertical = 6.dp),
                )
                val takeoverEnabled = !busy && !state.closing && state.activePackageName != null && state.executionId != null
                Text(
                    strings.get(R.string.virtual_takeover),
                    style = MaterialTheme.typography.labelMedium,
                    color = if (takeoverEnabled) colors.primary else colors.onSurfaceVariant.copy(alpha = 0.45f),
                    modifier = Modifier.clip(thetaShape(Corner.TAG))
                        .clickable(enabled = takeoverEnabled, role = Role.Button) {
                            val expected = state
                            busy = true
                            scope.launch { try { failed = !actions.act(expected, true) } finally { busy = false } }
                        }
                        .padding(horizontal = 8.dp, vertical = 6.dp),
                )
            }
            ThetaExpandable(expanded) {
                val liveBitmap = bitmap.takeIf { watching }
                val secure = frame?.isLikelyProtectedBlackFrame == true
                val aspectRatio = remember(frame, runtime.session.size) {
                    val w = (frame?.width ?: runtime.session.size.width).toFloat()
                    val h = (frame?.height ?: runtime.session.size.height).toFloat().coerceAtLeast(1f)
                    (w / h).coerceIn(0.35f, 1.0f)
                }
                Column(
                    Modifier.fillMaxWidth().padding(top = 8.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    if (liveBitmap != null && !secure) {
                        val stageShape = tokens.statusShape
                        Box(
                            Modifier.height(if (compact) 156.dp else 220.dp)
                                .aspectRatio(aspectRatio, matchHeightConstraintsFirst = true)
                                .clip(stageShape)
                                .background(colors.surfaceContainerHighest)
                                .border(0.75.dp, colors.outlineVariant.copy(alpha = 0.35f), stageShape)
                                .pointerInput(state.generation, active, previewError) {
                                    if (previewError) return@pointerInput
                                    val touchSlopPx = viewConfiguration.touchSlop
                                    val longPressTimeoutMs = viewConfiguration.longPressTimeoutMillis
                                    awaitEachGesture {
                                        val down = awaitFirstDown(requireUnconsumed = false)
                                        down.consume()
                                        val startPos = down.position
                                        val downAt = SystemClock.uptimeMillis()
                                        var lastPos = startPos
                                        var dragged = false
                                        do {
                                            val event = awaitPointerEvent()
                                            val change = event.changes.firstOrNull { it.id == down.id }
                                                ?: event.changes.firstOrNull()
                                            if (change != null) {
                                                lastPos = change.position
                                                if (hypot(lastPos.x - startPos.x, lastPos.y - startPos.y) > touchSlopPx) {
                                                    dragged = true
                                                }
                                                change.consume()
                                            }
                                        } while (event.changes.any { it.pressed })

                                        val w = size.width.toFloat().coerceAtLeast(1f)
                                        val h = size.height.toFloat().coerceAtLeast(1f)
                                        val elapsed = (SystemClock.uptimeMillis() - downAt).toInt()
                                        val generation = state.generation
                                        if (dragged) {
                                            val nx1 = (startPos.x / w).coerceIn(0f, 1f)
                                            val ny1 = (startPos.y / h).coerceIn(0f, 1f)
                                            val nx2 = (lastPos.x / w).coerceIn(0f, 1f)
                                            val ny2 = (lastPos.y / h).coerceIn(0f, 1f)
                                            scope.launch {
                                                if (runtime.session.injectUserSwipe(
                                                        generation, nx1, ny1, nx2, ny2, elapsed.coerceIn(180, 900),
                                                    )
                                                ) {
                                                    preview.refreshNow()
                                                }
                                            }
                                        } else {
                                            val nx = (lastPos.x / w).coerceIn(0f, 1f)
                                            val ny = (lastPos.y / h).coerceIn(0f, 1f)
                                            val longPress = elapsed >= longPressTimeoutMs
                                            scope.launch {
                                                if (runtime.session.injectUserTap(generation, nx, ny, longPress)) {
                                                    preview.refreshNow()
                                                }
                                            }
                                        }
                                    }
                                },
                            contentAlignment = Alignment.Center,
                        ) {
                            Image(
                                bitmap = liveBitmap,
                                contentDescription = strings.get(R.string.virtual_preview_label),
                                contentScale = ContentScale.FillBounds,
                                modifier = Modifier.fillMaxSize(),
                            )
                            val effect = touchEvent
                            if (effect != null) {
                                val accent = colors.primary
                                Canvas(Modifier.fillMaxSize()) {
                                    val p = touchPulse.value
                                    if (p <= 0.02f) return@Canvas
                                    if (effect.isSwipe) {
                                        val p1 = Offset(effect.x1 * size.width, effect.y1 * size.height)
                                        val p2 = Offset(effect.x2 * size.width, effect.y2 * size.height)
                                        drawLine(
                                            color = accent.copy(alpha = 0.72f * p),
                                            start = p1,
                                            end = p2,
                                            strokeWidth = 3.dp.toPx(),
                                            cap = StrokeCap.Round,
                                        )
                                        drawCircle(
                                            color = accent.copy(alpha = 0.9f * p),
                                            radius = 4.5.dp.toPx(),
                                            center = p2,
                                        )
                                    } else {
                                        val center = Offset(effect.x1 * size.width, effect.y1 * size.height)
                                        drawCircle(
                                            color = accent.copy(alpha = 0.65f * p),
                                            radius = (6.dp + 12.dp * (1f - p)).toPx(),
                                            center = center,
                                            style = Stroke(width = 2.dp.toPx()),
                                        )
                                        drawCircle(
                                            color = accent.copy(alpha = 0.85f * p),
                                            radius = 3.dp.toPx(),
                                            center = center,
                                        )
                                    }
                                }
                            }
                        }
                        Text(
                            strings.get(if (previewError) R.string.virtual_preview_stale else R.string.virtual_preview_touch_hint),
                            style = MaterialTheme.typography.labelSmall,
                            color = colors.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    } else {
                        Box(
                            Modifier.fillMaxWidth()
                                .height(if (compact) 120.dp else 160.dp)
                                .clip(tokens.statusShape)
                                .background(colors.surfaceContainerHighest),
                            contentAlignment = Alignment.Center,
                        ) {
                            Text(
                                strings.get(
                                    when {
                                        !ready -> R.string.virtual_preview_wait_app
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
                    if (ready && !secure) {
                        Text(
                            strings.get(if (previewError) R.string.virtual_preview_reconnect else R.string.virtual_preview_refresh),
                            style = MaterialTheme.typography.labelMedium,
                            color = colors.primary,
                            modifier = Modifier.clip(thetaShape(Corner.TAG))
                                .clickable(role = Role.Button) {
                                    if (previewError) preview.reconnect() else preview.refreshNow()
                                }.padding(horizontal = 12.dp, vertical = 8.dp),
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
                outerModifier.squircleSurface(color = bgColor, cornerRadius = tokens.cardCorner)
                    .squircleBorder(0.5.dp, borderColor, cornerRadius = tokens.cardCorner),
            ) { cardContent() }
        }
    } else {
        Surface(
            modifier = outerModifier,
            shape = tokens.cardShape,
            color = bgColor,
            border = androidx.compose.foundation.BorderStroke(0.5.dp, borderColor),
        ) { cardContent() }
    }
}
