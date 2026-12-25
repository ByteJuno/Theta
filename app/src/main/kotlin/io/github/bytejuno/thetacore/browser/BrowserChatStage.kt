package io.github.bytejuno.thetacore.browser

import android.graphics.BitmapFactory
import android.graphics.SurfaceTexture
import android.view.Surface
import android.view.TextureView
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.wrapContentWidth
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.key
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import io.github.bytejuno.thetacore.R
import io.github.bytejuno.thetacore.ui.theme.Corner
import io.github.bytejuno.thetacore.ui.theme.LocalEnableBlur
import io.github.bytejuno.thetacore.ui.theme.LocalGlassPageBackdrop
import io.github.bytejuno.thetacore.ui.theme.LocalThetaThemeTokens
import io.github.bytejuno.thetacore.ui.theme.ThetaIconButton
import io.github.bytejuno.thetacore.ui.theme.ThetaLinearProgress
import io.github.bytejuno.thetacore.ui.theme.ThetaTextButton
import io.github.bytejuno.thetacore.ui.theme.WithSafeSquircle
import io.github.bytejuno.thetacore.ui.theme.thetaCorner
import io.github.bytejuno.thetacore.ui.theme.thetaGlassPanel
import io.github.bytejuno.thetacore.ui.theme.thetaShape
import io.github.bytejuno.thetacore.uiStrings
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import top.yukonga.miuix.kmp.icon.MiuixIcons
import top.yukonga.miuix.kmp.icon.symbol.Close1
import top.yukonga.miuix.kmp.icon.symbol.ExpandLess
import top.yukonga.miuix.kmp.icon.symbol.ExpandMore1
import top.yukonga.miuix.kmp.icon.symbol.OpenWithOtherApp
import top.yukonga.miuix.kmp.material.GlassShape
import top.yukonga.miuix.kmp.squircle.squircleBorder
import top.yukonga.miuix.kmp.squircle.squircleSurface
import top.yukonga.miuix.kmp.symbol.rememberSymbolPainter

internal val LocalBrowserController = staticCompositionLocalOf<SharedBrowserController?> { null }

@Composable
internal fun BrowserChatStage(
    currentSessionId: String?,
    isTurnActive: Boolean,
    isAssistantStreamingText: Boolean,
    modifier: Modifier = Modifier,
) {
    val controller = LocalBrowserController.current ?: return
    val state by controller.state.collectAsState()
    var userPreference by remember(currentSessionId) { mutableStateOf<BrowserStageMode?>(null) }
    var dismissedAtActivityMs by remember(currentSessionId) { mutableLongStateOf(0L) }
    var streamingStartedAtMs by remember(currentSessionId) { mutableLongStateOf(0L) }
    var nowMs by remember { mutableLongStateOf(System.currentTimeMillis()) }

    LaunchedEffect(isAssistantStreamingText, isTurnActive) {
        streamingStartedAtMs = if (isTurnActive && isAssistantStreamingText) {
            if (streamingStartedAtMs > 0L) streamingStartedAtMs else System.currentTimeMillis()
        } else {
            0L
        }
    }

    LaunchedEffect(state.agentActive, state.lastAgentActivityMs, isAssistantStreamingText) {
        while (true) {
            nowMs = System.currentTimeMillis()
            if (!state.agentActive && state.lastAgentActivityMs <= 0L) break
            if (!state.agentActive && nowMs - state.lastAgentActivityMs > BROWSER_STAGE_HOT_RETENTION_MS) break
            delay(500L)
        }
    }

    val mode = resolveBrowserStageMode(
        state = state,
        currentSessionId = currentSessionId,
        isTurnActive = isTurnActive,
        isAssistantStreamingText = isAssistantStreamingText,
        streamingTextStartedAtMs = streamingStartedAtMs,
        nowMs = nowMs,
        userPreference = userPreference,
        dismissedAtActivityMs = dismissedAtActivityMs,
    )
    if (mode == BrowserStageMode.HIDDEN) return

    BrowserStageCard(
        controller = controller,
        state = state,
        mode = mode,
        modifier = modifier,
        onSelectMode = { userPreference = it },
        onDismiss = {
            dismissedAtActivityMs = maxOf(state.lastAgentActivityMs, System.currentTimeMillis())
            userPreference = null
        },
    )
}

@Composable
internal fun BrowserStageCard(
    controller: SharedBrowserController,
    state: BrowserControllerState,
    mode: BrowserStageMode,
    modifier: Modifier = Modifier,
    onSelectMode: (BrowserStageMode) -> Unit = {},
    onDismiss: () -> Unit = {},
) {
    val strings = uiStrings()
    val tokens = LocalThetaThemeTokens.current
    val colors = MaterialTheme.colorScheme
    val isDark = colors.surface.luminance() < 0.5f
    val enableBlur = LocalEnableBlur.current
    val backdrop = LocalGlassPageBackdrop.current
    val scope = rememberCoroutineScope()
    val site = remember(state.url) { browserSite(browserLink(state.url).orEmpty()) }
    val titleText = state.title.takeIf { it.isNotBlank() } ?: site.ifBlank { strings.get(R.string.browser_stage_title) }
    val isChip = mode == BrowserStageMode.COLLAPSED_CHIP
    val dockCorner = thetaCorner(Corner.DOCK)
    val shape = thetaShape(Corner.DOCK)
    val glassShape = remember(dockCorner) { GlassShape(dockCorner) }

    val fallback = Modifier
        .squircleSurface(
            color = if (enableBlur) tokens.composerContainer.copy(alpha = 0.96f) else tokens.composerContainer,
            cornerRadius = dockCorner,
        )
        .squircleBorder(0.5.dp, colors.outlineVariant.copy(alpha = if (isDark) 0.24f else 0.18f), cornerRadius = dockCorner)
    val containerModifier = if (tokens.hyper) {
        modifier
            .then(if (isChip) Modifier.wrapContentWidth() else Modifier.fillMaxWidth())
            .then(
                if (enableBlur) Modifier.thetaGlassPanel(backdrop = backdrop, shape = glassShape, isDark = isDark, fallback = fallback)
                else fallback,
            )
    } else {
        modifier.then(if (isChip) Modifier.wrapContentWidth() else Modifier.fillMaxWidth())
    }

    val cardBody: @Composable () -> Unit = {
        AnimatedContent(targetState = mode) { activeMode ->
            when (activeMode) {
                BrowserStageMode.COLLAPSED_CHIP -> {
                    Row(
                        modifier = Modifier
                            .wrapContentWidth()
                            .clickable(role = Role.Button) { onSelectMode(BrowserStageMode.COMPACT_DOCK) }
                            .padding(start = 12.dp, end = 4.dp, top = 4.dp, bottom = 4.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Icon(
                            painterResource(R.drawable.ic_settings_web),
                            contentDescription = null,
                            modifier = Modifier.size(16.dp),
                            tint = colors.primary,
                        )
                        Text(
                            text = titleText,
                            modifier = Modifier.weight(1f, fill = false),
                            style = MaterialTheme.typography.labelLarge,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        if (state.agentActive) {
                            Text(
                                text = strings.get(R.string.browser_stage_running),
                                style = MaterialTheme.typography.labelSmall,
                                color = colors.primary,
                            )
                        }
                        ThetaTextButton(onClick = { controller.openTakeoverFromStage() }) {
                            Text(strings.get(R.string.browser_stage_takeover))
                        }
                    }
                }
                BrowserStageMode.COMPACT_DOCK, BrowserStageMode.EXPANDED_PREVIEW -> {
                    val expanded = activeMode == BrowserStageMode.EXPANDED_PREVIEW
                    var dragDelta by remember(activeMode) { mutableFloatStateOf(0f) }
                    Column(
                        modifier = Modifier.fillMaxWidth().padding(10.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth()
                                .pointerInput(activeMode) {
                                    detectVerticalDragGestures(
                                        onDragStart = { dragDelta = 0f },
                                        onDragEnd = {
                                            when {
                                                dragDelta < -56f && !expanded -> onSelectMode(BrowserStageMode.EXPANDED_PREVIEW)
                                                dragDelta > 56f && expanded -> onSelectMode(BrowserStageMode.COMPACT_DOCK)
                                                dragDelta > 84f && !expanded -> onSelectMode(BrowserStageMode.COLLAPSED_CHIP)
                                            }
                                            dragDelta = 0f
                                        },
                                        onVerticalDrag = { _, dragAmount -> dragDelta += dragAmount },
                                    )
                                },
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                        ) {
                            Icon(
                                painterResource(R.drawable.ic_settings_web),
                                contentDescription = null,
                                modifier = Modifier.size(16.dp),
                                tint = colors.primary,
                            )
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = titleText,
                                    style = MaterialTheme.typography.labelLarge,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                                if (site.isNotBlank()) {
                                    Text(
                                        text = site,
                                        style = MaterialTheme.typography.labelSmall,
                                        color = colors.onSurfaceVariant,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                }
                            }
                            ThetaTextButton(
                                onClick = { scope.launch { runCatching { controller.toggleViewportPreset() } } },
                            ) {
                                Text(
                                    strings.get(
                                        if (state.viewportPreset == BrowserViewportPreset.DESKTOP) {
                                            R.string.browser_stage_desktop
                                        } else {
                                            R.string.browser_stage_mobile
                                        },
                                    ),
                                )
                            }
                            ThetaIconButton(
                                onClick = {
                                    onSelectMode(if (expanded) BrowserStageMode.COMPACT_DOCK else BrowserStageMode.EXPANDED_PREVIEW)
                                },
                                modifier = Modifier.size(32.dp),
                            ) {
                                if (tokens.hyper) {
                                    Icon(
                                        rememberSymbolPainter(if (expanded) MiuixIcons.Symbol.ExpandMore1 else MiuixIcons.Symbol.ExpandLess),
                                        contentDescription = strings.get(
                                            if (expanded) R.string.browser_stage_collapse else R.string.browser_stage_expand,
                                        ),
                                        modifier = Modifier.size(18.dp),
                                    )
                                } else {
                                    Icon(
                                        painterResource(if (expanded) R.drawable.ic_chat_chevron_down else R.drawable.ic_quick_expand),
                                        contentDescription = strings.get(
                                            if (expanded) R.string.browser_stage_collapse else R.string.browser_stage_expand,
                                        ),
                                        modifier = Modifier.size(16.dp),
                                    )
                                }
                            }
                            ThetaIconButton(
                                onClick = { controller.openTakeoverFromStage() },
                                modifier = Modifier.size(32.dp),
                            ) {
                                if (tokens.hyper) {
                                    Icon(
                                        rememberSymbolPainter(MiuixIcons.Symbol.OpenWithOtherApp),
                                        contentDescription = strings.get(R.string.browser_stage_takeover),
                                        modifier = Modifier.size(18.dp),
                                    )
                                } else {
                                    Icon(
                                        painterResource(R.drawable.ic_settings_open_external),
                                        contentDescription = strings.get(R.string.browser_stage_takeover),
                                        modifier = Modifier.size(16.dp),
                                    )
                                }
                            }
                        }
                        if (state.loading && state.progress in 1..99) {
                            ThetaLinearProgress(
                                progress = { state.progress / 100f },
                                modifier = Modifier.fillMaxWidth().height(2.dp),
                            )
                        }
                        val previewDesc = strings.get(R.string.browser_stage_preview_desc)
                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .then(
                                    if (expanded) Modifier.aspectRatio(16f / 10f)
                                    else Modifier.height(148.dp),
                                )
                                .clip(thetaShape(Corner.TILE))
                                .background(colors.surfaceContainerLowest)
                                .clickable(role = Role.Button) { controller.openTakeoverFromStage() }
                                .semantics { contentDescription = previewDesc },
                        ) {
                            key(controller, state.viewportPreset) {
                                BrowserLiveViewport(controller, state)
                            }
                            state.lastVisualCue?.let { cue ->
                                BrowserCueOverlay(cue)
                            }
                        }
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            ThetaTextButton(onClick = { onSelectMode(BrowserStageMode.COLLAPSED_CHIP) }) {
                                Text(strings.get(R.string.browser_stage_collapse))
                            }
                            ThetaTextButton(onClick = onDismiss) {
                                if (tokens.hyper) {
                                    Icon(rememberSymbolPainter(MiuixIcons.Symbol.Close1), null, Modifier.size(14.dp))
                                }
                                Text(strings.get(R.string.browser_stage_dismiss))
                            }
                        }
                    }
                }
                BrowserStageMode.HIDDEN -> Unit
            }
        }
    }

    Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
        if (tokens.hyper) {
            WithSafeSquircle {
                Box(containerModifier) { cardBody() }
            }
        } else {
            Surface(
                modifier = containerModifier,
                shape = shape,
                color = colors.surfaceContainerHigh,
                tonalElevation = 1.dp,
            ) { cardBody() }
        }
    }
}

@Composable
private fun BrowserLiveViewport(controller: SharedBrowserController, state: BrowserControllerState) {
    var surfaceAttached by remember { mutableStateOf(false) }
    val fallbackBitmap = remember(state.liveFrame?.seq) {
        state.liveFrame?.pngBytes?.let { bytes ->
            runCatching { BitmapFactory.decodeByteArray(bytes, 0, bytes.size)?.asImageBitmap() }.getOrNull()
        }
    }

    val listener = remember(controller) {
        object : TextureView.SurfaceTextureListener {
            private var activeSurface: Surface? = null

            fun releaseSurface() {
                val surface = activeSurface ?: return
                activeSurface = null
                controller.detachPreviewSurface(surface)
                surface.release()
                surfaceAttached = false
            }

            override fun onSurfaceTextureAvailable(texture: SurfaceTexture, width: Int, height: Int) {
                releaseSurface()
                val surface = Surface(texture)
                activeSurface = surface
                surfaceAttached = controller.attachPreviewSurface(surface, width, height)
                if (!surfaceAttached) releaseSurface()
            }

            override fun onSurfaceTextureSizeChanged(texture: SurfaceTexture, width: Int, height: Int) = Unit

            override fun onSurfaceTextureDestroyed(texture: SurfaceTexture): Boolean {
                releaseSurface()
                return true
            }

            override fun onSurfaceTextureUpdated(texture: SurfaceTexture) = Unit
        }
    }

    Box(Modifier.fillMaxSize()) {
        AndroidView(
            modifier = Modifier.fillMaxSize(),
            factory = { context ->
                TextureView(context).apply {
                    isOpaque = false
                    surfaceTextureListener = listener
                }
            },
            onRelease = { listener.releaseSurface() },
        )
        if (!surfaceAttached && fallbackBitmap != null) {
            Image(
                bitmap = fallbackBitmap,
                contentDescription = null,
                modifier = Modifier.fillMaxSize(),
                contentScale = ContentScale.Crop,
            )
        }
    }
}

@Composable
private fun BrowserCueOverlay(cue: BrowserVisualCue) {
    val progress = remember(cue.id) { Animatable(0f) }
    val accent = MaterialTheme.colorScheme.primary
    LaunchedEffect(cue.id) {
        progress.snapTo(0f)
        progress.animateTo(1f, tween(durationMillis = 650))
    }
    if (progress.value >= 1f) return
    val x = cue.x ?: return
    val y = cue.y ?: return
    Canvas(Modifier.fillMaxSize()) {
        val start = Offset(size.width * x, size.height * y)
        val alpha = (1f - progress.value).coerceIn(0f, 1f)
        when (cue.kind) {
            BrowserCueKind.CLICK, BrowserCueKind.FILL -> {
                val radius = 10.dp.toPx() + 26.dp.toPx() * progress.value
                drawCircle(
                    color = accent.copy(alpha = alpha * 0.7f),
                    radius = radius,
                    center = start,
                    style = Stroke(width = 2.5.dp.toPx()),
                )
                drawCircle(
                    color = accent.copy(alpha = alpha),
                    radius = 5.dp.toPx(),
                    center = start,
                )
            }
            BrowserCueKind.SCROLL -> {
                val ex = cue.endX ?: x
                val ey = cue.endY ?: y
                val end = Offset(size.width * ex, size.height * ey)
                val current = Offset(
                    start.x + (end.x - start.x) * progress.value,
                    start.y + (end.y - start.y) * progress.value,
                )
                drawLine(
                    color = accent.copy(alpha = alpha * 0.8f),
                    start = start,
                    end = current,
                    strokeWidth = 3.dp.toPx(),
                )
                drawCircle(
                    color = accent.copy(alpha = alpha),
                    radius = 5.dp.toPx(),
                    center = current,
                )
            }
            else -> Unit
        }
    }
}
