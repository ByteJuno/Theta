package io.github.bytejuno.thetacore.ui.theme

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.union
import androidx.compose.material3.ColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.GraphicsLayerScope
import androidx.compose.ui.graphics.RectangleShape
import top.yukonga.miuix.kmp.material.GlassShape
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.constrainHeight
import androidx.compose.ui.unit.constrainWidth
import androidx.compose.ui.unit.dp
import androidx.compose.ui.graphics.vector.ImageVector
import top.yukonga.miuix.kmp.blur.Backdrop
import top.yukonga.miuix.kmp.blur.BlendColorEntry
import top.yukonga.miuix.kmp.blur.BlurDefaults
import top.yukonga.miuix.kmp.blur.LayerBackdrop
import top.yukonga.miuix.kmp.blur.ProgressiveBlur
import top.yukonga.miuix.kmp.blur.layerBackdrop
import top.yukonga.miuix.kmp.blur.progressiveTextureBlur
import top.yukonga.miuix.kmp.blur.rememberLayerBackdrop
import top.yukonga.miuix.kmp.glass.GlassPopupDefaults
import top.yukonga.miuix.kmp.glass.GlassPopupVisuals
import top.yukonga.miuix.kmp.glass.GlassTopAppBarDefaults
import top.yukonga.miuix.kmp.glass.glassPanel
import top.yukonga.miuix.kmp.material.GlassDefaults
import top.yukonga.miuix.kmp.material.GlassEdgeStrokes
import top.yukonga.miuix.kmp.material.GlassMaterials
import top.yukonga.miuix.kmp.material.GlassShadows
import top.yukonga.miuix.kmp.material.isRuntimeShaderSupported
import top.yukonga.miuix.kmp.symbol.VariableSymbol
import top.yukonga.miuix.kmp.symbol.toImageVector
import top.yukonga.miuix.kmp.window.LocalWindowComponentFrame
import top.yukonga.miuix.kmp.window.WindowComponentFrame

internal val LocalGlassSceneBackdrop = staticCompositionLocalOf<Backdrop?> { null }
internal val LocalGlassPageBackdrop = staticCompositionLocalOf<Backdrop?> { null }
internal val LocalThetaGlassHostMounted = staticCompositionLocalOf { false }
internal val LocalThetaOverlayLayer = staticCompositionLocalOf<ThetaOverlayLayerState?> { null }

internal val ThetaBarBackdropOverhang = 20.dp

@Composable
internal fun rememberThetaGlassBackdrop(containerColor: Color): LayerBackdrop? {
    if (!LocalEnableBlur.current || !isRuntimeShaderSupported()) return null
    return rememberLayerBackdrop(backgroundColor = containerColor)
}

internal fun Modifier.captureThetaBackdrop(backdrop: LayerBackdrop?): Modifier =
    if (backdrop == null) this else layerBackdrop(backdrop)

@Composable
internal fun currentGlassOverlayBackdrop(): Backdrop? =
    LocalGlassSceneBackdrop.current ?: LocalGlassPageBackdrop.current

/** Records the full scene only while an active overlay holds a deterministic lease. */
@Stable
internal class ThetaDemandSceneBackdrop(
    private val delegate: LayerBackdrop,
    @Volatile var fallbackColor: Color = Color.Transparent,
) : Backdrop {
    @Volatile private var delegateAttached: Boolean = false
    private var activeLeaseCount by mutableIntStateOf(0)

    val isActive: Boolean get() = activeLeaseCount > 0

    override val isCoordinatesDependent: Boolean get() = delegate.isCoordinatesDependent
    override val offsetResidualX: Float get() = delegate.offsetResidualX
    override val offsetResidualY: Float get() = delegate.offsetResidualY

    fun setDelegateAttached(attached: Boolean) {
        delegateAttached = attached
    }

    fun acquireLease() {
        activeLeaseCount++
    }

    fun releaseLease() {
        if (activeLeaseCount > 0) activeLeaseCount--
    }

    override fun DrawScope.drawBackdrop(
        density: Density,
        coordinates: LayoutCoordinates?,
        layerBlock: (GraphicsLayerScope.() -> Unit)?,
        downscaleFactor: Float,
    ) {
        if (!delegateAttached) {
            if (fallbackColor.alpha > 0f) drawRect(fallbackColor)
            return
        }
        with(delegate) {
            drawBackdrop(density, coordinates, layerBlock, downscaleFactor)
        }
    }
}

@Composable
internal fun ThetaGlassBackdropLease(active: Boolean) {
    val scene = LocalGlassSceneBackdrop.current as? ThetaDemandSceneBackdrop ?: return
    DisposableEffect(scene, active) {
        if (active) {
            scene.acquireLease()
            onDispose { scene.releaseLease() }
        } else {
            onDispose {}
        }
    }
}

/** Opaque high-contrast elevated container colors for floating popups, dropdowns, and dialogs. */
@Immutable
internal data class ThetaPopupSurfaceColors(
    val container: Color,
    val border: Color,
)

internal fun thetaPopupSurfaceColors(colors: ColorScheme, isDark: Boolean): ThetaPopupSurfaceColors =
    if (isDark) {
        ThetaPopupSurfaceColors(
            container = colors.surfaceContainer.copy(alpha = 1f),
            border = colors.outlineVariant.copy(alpha = 0.34f),
        )
    } else {
        ThetaPopupSurfaceColors(
            container = colors.surfaceContainerLowest.copy(alpha = 1f),
            border = colors.outlineVariant.copy(alpha = 0.24f),
        )
    }

@Composable
internal fun thetaOpaquePopupVisuals(colors: ColorScheme, isDark: Boolean): GlassPopupVisuals {
    val surface = thetaPopupSurfaceColors(colors, isDark)
    return GlassPopupDefaults.visuals(containerColor = surface.container)
}

@Immutable
private class ThetaOverlayEntry(val content: @Composable BoxScope.() -> Unit)

@Stable
internal class ThetaOverlayLayerState {
    private val entries = mutableStateListOf<ThetaOverlayEntry>()

    val hasEntries: Boolean get() = entries.isNotEmpty()

    @Composable
    internal fun RenderAll(scope: BoxScope) {
        entries.forEach { entry ->
            entry.content(scope)
        }
    }

    internal fun mount(content: @Composable BoxScope.() -> Unit): () -> Unit {
        val entry = ThetaOverlayEntry(content)
        entries.add(entry)
        return { entries.remove(entry) }
    }
}

/** Projects popups such as GlassTransformPopup onto the root fullscreen BoxScope without clipping. */
@Composable
internal fun ThetaOverlayLayer(content: @Composable BoxScope.() -> Unit) {
    val host = LocalThetaOverlayLayer.current
    if (host == null) {
        Box { content() }
        return
    }
    var latest by remember { mutableStateOf(content) }
    latest = content
    DisposableEffect(host) {
        val detach = host.mount { latest() }
        onDispose(detach)
    }
}

/** Projects popups onto the overlay layer while clamping their bottom edge above [boundaryBottomWindowPx]. */
@Composable
internal fun ThetaOverlayLayerAbove(
    boundaryBottomWindowPx: Int,
    content: @Composable BoxScope.() -> Unit,
) {
    val windowHeight = LocalWindowInfo.current.containerSize.height
    val extraBottom = if (boundaryBottomWindowPx > 0 && windowHeight > boundaryBottomWindowPx) {
        windowHeight - boundaryBottomWindowPx
    } else 0
    ThetaOverlayLayer {
        if (extraBottom > 0) {
            val frame = LocalWindowComponentFrame.current
            val clampedFrame = remember(frame, extraBottom) {
                val extra = WindowInsets(bottom = extraBottom)
                WindowComponentFrame(
                    insets = frame?.insets?.union(extra) ?: extra,
                    topCornerRadius = frame?.topCornerRadius ?: 0.dp,
                    bottomCornerRadius = frame?.bottomCornerRadius ?: 0.dp,
                )
            }
            CompositionLocalProvider(LocalWindowComponentFrame provides clampedFrame) {
                content()
            }
        } else {
            content()
        }
    }
}

@Composable
internal fun ThetaOverlayLayerHost(
    state: ThetaOverlayLayerState,
    modifier: Modifier = Modifier,
) {
    if (state.hasEntries) {
        val frame = LocalWindowComponentFrame.current
        val imeInsets = WindowInsets.ime
        val mergedFrame = remember(frame, imeInsets) {
            WindowComponentFrame(
                insets = frame?.insets?.union(imeInsets) ?: imeInsets,
                topCornerRadius = frame?.topCornerRadius ?: 0.dp,
                bottomCornerRadius = frame?.bottomCornerRadius ?: 0.dp,
            )
        }
        CompositionLocalProvider(LocalWindowComponentFrame provides mergedFrame) {
            Box(modifier = modifier.fillMaxSize()) {
                state.RenderAll(this)
            }
        }
    }
}

@Composable
internal fun ThetaBarBackdropLayout(
    backgroundHeight: Density.(barHeight: Int) -> Int,
    modifier: Modifier = Modifier,
    backgroundModifier: Modifier = Modifier,
    background: @Composable BoxScope.() -> Unit = {},
    content: @Composable () -> Unit,
) {
    Layout(
        modifier = modifier,
        content = {
            Box(modifier = backgroundModifier, content = background)
            Box { content() }
        },
    ) { (bgMeasurable, fgMeasurable), constraints ->
        val fg = fgMeasurable.measure(constraints.copy(minWidth = 0, minHeight = 0))
        val w = constraints.constrainWidth(fg.width)
        val h = constraints.constrainHeight(fg.height)
        val bg = bgMeasurable.measure(Constraints.fixed(w, backgroundHeight(h).coerceAtLeast(h)))
        layout(w, h) {
            bg.placeRelative(0, 0)
            fg.placeRelative(0, 0)
        }
    }
}

@Composable
internal fun ThetaBottomBarBackdropLayout(
    backgroundHeight: Density.(barHeight: Int) -> Int,
    modifier: Modifier = Modifier,
    backgroundModifier: Modifier = Modifier,
    background: @Composable BoxScope.() -> Unit = {},
    content: @Composable () -> Unit,
) {
    Layout(
        modifier = modifier,
        content = {
            Box(modifier = backgroundModifier, content = background)
            Box { content() }
        },
    ) { (bgMeasurable, fgMeasurable), constraints ->
        val fg = fgMeasurable.measure(constraints.copy(minWidth = 0, minHeight = 0))
        val w = constraints.constrainWidth(fg.width)
        val h = constraints.constrainHeight(fg.height)
        val bgH = backgroundHeight(h).coerceAtLeast(h)
        val bg = bgMeasurable.measure(Constraints.fixed(w, bgH))
        layout(w, h) {
            bg.placeRelative(0, h - bgH)
            fg.placeRelative(0, 0)
        }
    }
}

@Composable
internal fun ThetaProgressiveTopBarBackdrop(
    backdrop: Backdrop?,
    backgroundColor: Color,
    modifier: Modifier = Modifier,
    content: @Composable () -> Unit,
) {
    val activeBackdrop = backdrop.takeIf { LocalEnableBlur.current && isRuntimeShaderSupported() }
    val bgModifier = if (activeBackdrop != null) {
        val tint = remember(backgroundColor) { listOf(BlendColorEntry(backgroundColor.copy(alpha = 0.20f))) }
        val scrim = remember(backgroundColor) {
            Brush.verticalGradient(
                0f to backgroundColor.copy(alpha = 0.50f),
                0.25f to backgroundColor.copy(alpha = 0.44f),
                0.5f to backgroundColor.copy(alpha = 0.32f),
                0.75f to backgroundColor.copy(alpha = 0.16f),
                0.9f to backgroundColor.copy(alpha = 0.05f),
                1f to Color.Transparent,
            )
        }
        Modifier
            .progressiveTextureBlur(
                backdrop = activeBackdrop,
                shape = RectangleShape,
                gradient = ProgressiveBlur.Top.copy(curve = 0.25f),
                blurRadius = GlassTopAppBarDefaults.ProgressiveBlurRadius.value,
                colors = BlurDefaults.blurColors(blendColors = tint),
            )
            .drawWithContent {
                drawContent()
                drawRect(brush = scrim)
            }
    } else {
        val band = remember(backgroundColor) { GlassTopAppBarDefaults.bandBrush(backgroundColor) }
        Modifier.background(band)
    }
    ThetaBarBackdropLayout(
        modifier = modifier,
        backgroundHeight = { height ->
            if (activeBackdrop != null) height + ThetaBarBackdropOverhang.roundToPx()
            else height + GlassTopAppBarDefaults.BandOverhang.roundToPx()
        },
        backgroundModifier = bgModifier,
        content = content,
    )
}

@Composable
internal fun ThetaProgressiveBottomBarBackdrop(
    backdrop: Backdrop?,
    backgroundColor: Color,
    modifier: Modifier = Modifier,
    content: @Composable () -> Unit,
) {
    val activeBackdrop = backdrop.takeIf { LocalEnableBlur.current && isRuntimeShaderSupported() }
    val bgModifier = if (activeBackdrop != null) {
        val tint = remember(backgroundColor) { listOf(BlendColorEntry(backgroundColor.copy(alpha = 0.20f))) }
        val scrim = remember(backgroundColor) {
            Brush.verticalGradient(
                0f to Color.Transparent,
                0.1f to backgroundColor.copy(alpha = 0.05f),
                0.25f to backgroundColor.copy(alpha = 0.16f),
                0.5f to backgroundColor.copy(alpha = 0.32f),
                0.75f to backgroundColor.copy(alpha = 0.44f),
                1f to backgroundColor.copy(alpha = 0.50f),
            )
        }
        Modifier
            .progressiveTextureBlur(
                backdrop = activeBackdrop,
                shape = RectangleShape,
                gradient = ProgressiveBlur.Bottom.copy(curve = 0.25f),
                blurRadius = GlassTopAppBarDefaults.ProgressiveBlurRadius.value,
                colors = BlurDefaults.blurColors(blendColors = tint),
            )
            .drawWithContent {
                drawContent()
                drawRect(brush = scrim)
            }
    } else {
        val band = remember(backgroundColor) {
            Brush.verticalGradient(
                0f to Color.Transparent,
                0.18f to backgroundColor.copy(alpha = 0.35f),
                0.42f to backgroundColor.copy(alpha = 0.78f),
                0.75f to backgroundColor.copy(alpha = 0.94f),
                1f to backgroundColor.copy(alpha = 0.98f),
            )
        }
        Modifier.background(band)
    }
    ThetaBottomBarBackdropLayout(
        modifier = modifier,
        backgroundHeight = { height ->
            if (activeBackdrop != null) height + ThetaBarBackdropOverhang.roundToPx()
            else height + GlassTopAppBarDefaults.BandOverhang.roundToPx()
        },
        backgroundModifier = bgModifier,
        content = content,
    )
}

internal fun Modifier.thetaGlassPanel(
    backdrop: Backdrop?,
    shape: GlassShape,
    isDark: Boolean,
    fallback: Modifier = Modifier,
): Modifier = glassPanel(
    backdrop = backdrop,
    shape = shape,
    style = GlassDefaults.style(isDark),
    material = GlassMaterials.puredThinGlass(isDark),
    stroke = GlassEdgeStrokes.forTheme(
        isDark = isDark,
        light = GlassEdgeStrokes.SmallLight,
        dark = GlassEdgeStrokes.SmallDark,
    ),
    shadow = GlassShadows.Regular,
    shading = false,
    fallback = fallback,
)

internal fun Modifier.thetaPopupGlassPanel(
    backdrop: Backdrop?,
    shape: GlassShape,
    isDark: Boolean,
    fallback: Modifier = Modifier,
): Modifier = glassPanel(
    backdrop = backdrop,
    shape = shape,
    style = GlassDefaults.style(isDark),
    material = GlassMaterials.popupViewGlass(isDark),
    stroke = GlassEdgeStrokes.forTheme(
        isDark = isDark,
        light = GlassEdgeStrokes.SmallLight,
        dark = GlassEdgeStrokes.SmallDark,
    ),
    shadow = GlassShadows.Regular,
    shading = false,
    fallback = fallback,
)

@Composable
internal fun rememberThetaSymbolVector(
    symbol: VariableSymbol,
    weight: Float = symbol.defaultWeight,
    defaultSize: Dp = 24.dp,
): ImageVector = remember(symbol, weight, defaultSize) {
    symbol.toImageVector(weight = weight, defaultSize = defaultSize)
}

@Composable
internal fun ThetaGlassRootHost(
    canvasColor: Color,
    content: @Composable () -> Unit,
) {
    val delegateBackdrop = rememberThetaGlassBackdrop(canvasColor)
    val sceneBackdrop = remember(delegateBackdrop) {
        delegateBackdrop?.let { ThetaDemandSceneBackdrop(it, fallbackColor = canvasColor) }
    }
    val overlayLayer = remember { ThetaOverlayLayerState() }
    var hasPopup by remember { mutableStateOf(false) }
    val captureActive = sceneBackdrop != null && (hasPopup || sceneBackdrop.isActive)
    if (sceneBackdrop != null) {
        androidx.compose.runtime.SideEffect {
            sceneBackdrop.fallbackColor = canvasColor
            sceneBackdrop.setDelegateAttached(captureActive)
        }
    }
    CompositionLocalProvider(
        LocalThetaGlassHostMounted provides true,
        LocalGlassSceneBackdrop provides sceneBackdrop,
        LocalThetaOverlayLayer provides overlayLayer,
    ) {
        Box(modifier = Modifier.fillMaxSize()) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .captureThetaBackdrop(if (captureActive) delegateBackdrop else null),
            ) {
                content()
            }
            ThetaOverlayLayerHost(overlayLayer)
            Box(
                modifier = Modifier.onSizeChanged { size ->
                    if (sceneBackdrop != null) hasPopup = size.width > 0 && size.height > 0
                },
            ) {
                top.yukonga.miuix.kmp.utils.MiuixPopupUtils.Companion.MiuixPopupHost()
            }
        }
    }
}
