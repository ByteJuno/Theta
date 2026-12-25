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
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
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
import io.github.bytejuno.thetacore.ui.theme.LocalThetaThemeTokens
import io.github.bytejuno.thetacore.ui.theme.ThetaIconButton
import io.github.bytejuno.thetacore.ui.theme.ThetaLinearProgress
import io.github.bytejuno.thetacore.ui.theme.ThetaTextButton
import io.github.bytejuno.thetacore.ui.theme.thetaCorner
import io.github.bytejuno.thetacore.ui.theme.thetaShape
import io.github.bytejuno.thetacore.uiStrings
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import top.yukonga.miuix.kmp.squircle.squircleBorder
import top.yukonga.miuix.kmp.squircle.squircleSurface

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
    val scope = rememberCoroutineScope()
    val site = remember(state.url) { browserSite(browserLink(state.url).orEmpty()) }
    val titleText = state.title.takeIf { it.isNotBlank() } ?: site.ifBlank { strings.get(R.string.browser_stage_title) }
    val corner = thetaCorner(Corner.CARD)
    val shape = thetaShape(Corner.CARD)

    val containerModifier = if (tokens.hyper) {
        modifier
            .fillMaxWidth()
            .squircleSurface(color = tokens.composerContainer, cornerRadius = corner)
            .squircleBorder(0.5.dp, colors.outlineVariant.copy(alpha = 0.28f), cornerRadius = corner)
    } else {
        modifier.fillMaxWidth()
    }

    val cardBody: @Composable () -> Unit = {
        AnimatedContent(targetState = mode) { activeMode ->
            when (activeMode) {
                BrowserStageMode.COLLAPSED_CHIP -> {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable(role = Role.Button) { onSelectMode(BrowserStageMode.COMPACT_DOCK) }
                            .padding(horizontal = 12.dp, vertical = 8.dp),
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
                            modifier = Modifier.weight(1f),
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
                    Column(
                        modifier = Modifier.fillMaxWidth().padding(10.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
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
                                Icon(
                                    painterResource(if (expanded) R.drawable.ic_chat_chevron_down else R.drawable.ic_quick_expand),
                                    contentDescription = strings.get(
                                        if (expanded) R.string.browser_stage_collapse else R.string.browser_stage_expand,
                                    ),
                                    modifier = Modifier.size(16.dp),
                                )
                            }
                            ThetaIconButton(
                                onClick = { controller.openTakeoverFromStage() },
                                modifier = Modifier.size(32.dp),
                            ) {
                                Icon(
                                    painterResource(R.drawable.ic_settings_open_external),
                                    contentDescription = strings.get(R.string.browser_stage_takeover),
                                    modifier = Modifier.size(16.dp),
                                )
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
                            BrowserLiveViewport(controller, state)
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
                                Text(strings.get(R.string.browser_stage_dismiss))
                            }
                        }
                    }
                }
                BrowserStageMode.HIDDEN -> Unit
            }
        }
    }

    if (tokens.hyper) {
        Box(containerModifier) { cardBody() }
    } else {
        Surface(
            modifier = containerModifier,
            shape = shape,
            color = colors.surfaceContainerHigh,
            tonalElevation = 1.dp,
        ) { cardBody() }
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

    DisposableEffect(controller) {
        onDispose { controller.detachPreviewSurface() }
    }

    Box(Modifier.fillMaxSize()) {
        AndroidView(
            modifier = Modifier.fillMaxSize(),
            factory = { context ->
                TextureView(context).apply {
                    isOpaque = false
                    surfaceTextureListener = object : TextureView.SurfaceTextureListener {
                        private var activeSurface: Surface? = null
                        override fun onSurfaceTextureAvailable(surfaceTexture: SurfaceTexture, width: Int, height: Int) {
                            val surface = Surface(surfaceTexture)
                            activeSurface = surface
                            surfaceAttached = controller.attachPreviewSurface(surface, width, height)
                            if (!surfaceAttached) {
                                surface.release()
                                activeSurface = null
                            }
                        }

                        override fun onSurfaceTextureSizeChanged(surfaceTexture: SurfaceTexture, width: Int, height: Int) = Unit

                        override fun onSurfaceTextureDestroyed(surfaceTexture: SurfaceTexture): Boolean {
                            controller.detachPreviewSurface()
                            surfaceAttached = false
                            activeSurface?.release()
                            activeSurface = null
                            return true
                        }

                        override fun onSurfaceTextureUpdated(surfaceTexture: SurfaceTexture) = Unit
                    }
                }
            },
            onRelease = {
                controller.detachPreviewSurface()
                surfaceAttached = false
            },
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
