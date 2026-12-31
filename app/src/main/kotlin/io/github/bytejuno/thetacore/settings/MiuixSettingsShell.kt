package io.github.bytejuno.thetacore.settings

import androidx.compose.foundation.MutatePriority
import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.gestures.ScrollScope
import androidx.compose.foundation.gestures.ScrollableDefaults
import androidx.compose.foundation.gestures.ScrollableState
import androidx.compose.foundation.gestures.scrollable
import androidx.compose.foundation.layout.*
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.Stable
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.Saver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.semantics.ScrollAxisRange
import androidx.compose.ui.semantics.disabled
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.verticalScrollAxisRange
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.dp
import kotlin.math.roundToInt
import io.github.bytejuno.thetacore.R
import io.github.bytejuno.thetacore.ui.theme.LocalEnableBlur
import io.github.bytejuno.thetacore.ui.theme.LocalGlassPageBackdrop
import io.github.bytejuno.thetacore.ui.theme.LocalSystemDensity
import io.github.bytejuno.thetacore.ui.theme.LocalThetaThemeTokens
import io.github.bytejuno.thetacore.ui.theme.WithSafeSquircle
import io.github.bytejuno.thetacore.ui.theme.captureThetaBackdrop
import io.github.bytejuno.thetacore.ui.theme.disabledContentColor
import io.github.bytejuno.thetacore.ui.theme.rememberThetaGlassBackdrop
import io.github.bytejuno.thetacore.uiStrings
import top.yukonga.miuix.kmp.basic.Icon
import top.yukonga.miuix.kmp.basic.MiuixScrollBehavior
import top.yukonga.miuix.kmp.basic.Scaffold
import top.yukonga.miuix.kmp.glass.GlassIconButton
import top.yukonga.miuix.kmp.glass.GlassTopAppBar
import top.yukonga.miuix.kmp.glass.GlassTopAppBarDefaults
import top.yukonga.miuix.kmp.icon.MiuixIcons
import top.yukonga.miuix.kmp.icon.symbol.ChevronBackward
import top.yukonga.miuix.kmp.material.isRuntimeShaderSupported
import top.yukonga.miuix.kmp.symbol.rememberSymbolPainter
import top.yukonga.miuix.kmp.utils.overScrollVertical
import top.yukonga.miuix.kmp.utils.scrollEndHaptic

/** Top-bar inset provided when a scrollable container renders underneath the progressive-blur header. */
internal val LocalSettingsTopBarPadding = compositionLocalOf { PaddingValues(0.dp) }

/** Syncs vertical overscroll displacement back into the owning [MiuixScrollBehavior] header state. */
internal val LocalSettingsOverscrollCallback = compositionLocalOf<((Float) -> Unit)?> { null }

@Stable
private class UnclippedScrollState(initial: Int = 0) : ScrollableState {
    var value: Int by mutableIntStateOf(initial)
        private set
    var maxValue: Int by mutableIntStateOf(Int.MAX_VALUE)
        private set
    private var accumulator: Float = 0f

    private val scrollableState = ScrollableState { delta ->
        val absolute = value + delta + accumulator
        val newValue = absolute.coerceIn(0f, maxValue.toFloat())
        val changed = absolute != newValue
        val consumed = newValue - value
        val consumedInt = consumed.roundToInt()
        value += consumedInt
        accumulator = consumed - consumedInt
        if (changed) consumed else delta
    }

    fun updateMaxValue(newMax: Int) {
        if (maxValue != newMax) {
            maxValue = newMax
        }
        Snapshot.withoutReadObservation {
            if (value > newMax) {
                value = newMax
            }
        }
    }

    override val isScrollInProgress: Boolean
        get() = scrollableState.isScrollInProgress

    override val canScrollForward: Boolean
        get() = value < maxValue

    override val canScrollBackward: Boolean
        get() = value > 0

    override suspend fun scroll(
        scrollPriority: MutatePriority,
        block: suspend ScrollScope.() -> Unit,
    ) = scrollableState.scroll(scrollPriority, block)

    override fun dispatchRawDelta(delta: Float): Float = scrollableState.dispatchRawDelta(delta)

    companion object {
        val Saver: Saver<UnclippedScrollState, *> = Saver(
            save = { it.value },
            restore = { UnclippedScrollState(it) },
        )
    }
}

/**
 * Vertical scroll viewport that starts below the top app bar in layout/semantics
 * without clipping its children at the viewport top, so content still slides under
 * [GlassTopAppBar] for progressive texture blur while `performScrollTo()` and
 * header-collapse bounds checks target the visible area below the bar.
 */
@Composable
internal fun UnclippedVerticalScroll(
    modifier: Modifier = Modifier,
    content: @Composable () -> Unit,
) {
    val scroll = rememberSaveable(saver = UnclippedScrollState.Saver) { UnclippedScrollState() }
    val reverseDirection = ScrollableDefaults.reverseDirection(
        layoutDirection = LocalLayoutDirection.current,
        orientation = Orientation.Vertical,
        reverseScrolling = false,
    )
    Layout(
        content = content,
        modifier = modifier
            .semantics {
                verticalScrollAxisRange = ScrollAxisRange(
                    value = { scroll.value.toFloat() },
                    maxValue = { scroll.maxValue.toFloat() },
                    reverseScrolling = false,
                )
            }
            .scrollable(
                state = scroll,
                orientation = Orientation.Vertical,
                reverseDirection = reverseDirection,
                flingBehavior = ScrollableDefaults.flingBehavior(),
            ),
    ) { measurables, constraints ->
        val childConstraints = constraints.copy(minHeight = 0, maxHeight = Constraints.Infinity)
        val placeables = measurables.map { it.measure(childConstraints) }
        val contentHeight = placeables.maxOfOrNull { it.height } ?: 0
        val contentWidth = placeables.maxOfOrNull { it.width } ?: 0
        val viewportHeight = contentHeight.coerceIn(constraints.minHeight, constraints.maxHeight)
        val viewportWidth = contentWidth.coerceIn(constraints.minWidth, constraints.maxWidth)
        scroll.updateMaxValue((contentHeight - viewportHeight).coerceAtLeast(0))
        layout(viewportWidth, viewportHeight) {
            val offsetY = -scroll.value
            placeables.forEach { it.placeRelativeWithLayer(0, offsetY) }
        }
    }
}

@Composable
internal fun MiuixSettingsPage(
    title: String, onBack: () -> Unit, canGoBack: Boolean,
    compactTopBar: Boolean = false,
    headerAction: @Composable () -> Unit, actions: @Composable () -> Unit,
    content: @Composable ColumnScope.() -> Unit,
) {
    MiuixSettingsShell(title, onBack, canGoBack, compactTopBar = compactTopBar, headerAction = headerAction, contentUnderTopBar = true) {
        val topPadding = LocalSettingsTopBarPadding.current.calculateTopPadding()
        val onOverscroll = LocalSettingsOverscrollCallback.current
        Box(Modifier.fillMaxSize().scrollEndHaptic().overScrollVertical(onOffsetChanged = { onOverscroll?.invoke(it) })) {
            UnclippedVerticalScroll(Modifier.fillMaxSize().padding(top = topPadding)) {
                Column(
                    Modifier.fillMaxWidth()
                        .padding(settingsPagePadding()),
                    verticalArrangement = Arrangement.spacedBy(SettingsGroupSpacing),
                ) {
                    content()
                    actions()
                }
            }
        }
    }
}

/** Native GlassTopAppBar owns both title layouts, progressive texture blur, and collapse state. */
@Composable
internal fun MiuixSettingsShell(
    title: String,
    onBack: () -> Unit,
    canGoBack: Boolean = true,
    backDescription: String = uiStrings().get(R.string.settings_back),
    subtitle: String? = null,
    compactTopBar: Boolean = false,
    headerAction: @Composable () -> Unit = {},
    headerContent: @Composable () -> Unit = {},
    applySystemBarInsets: Boolean = true,
    contentUnderTopBar: Boolean = false,
    content: @Composable ColumnScope.() -> Unit,
) {
    val scrollBehavior = MiuixScrollBehavior()
    val collapsed by remember(scrollBehavior) {
        derivedStateOf { scrollBehavior.state.collapsedFraction >= 0.5f }
    }
    val largeTitlePlaceholder = 0x200B.toChar().toString()
    val colors = MaterialTheme.colorScheme
    val tokens = LocalThetaThemeTokens.current
    val pageBackdrop = rememberThetaGlassBackdrop(tokens.canvas)
    val progressiveBlur = LocalEnableBlur.current && isRuntimeShaderSupported()
    val bandBrush = remember(tokens.canvas, progressiveBlur) {
        if (progressiveBlur) GlassTopAppBarDefaults.bandBrush(tokens.canvas)
        else Brush.verticalGradient(0f to tokens.canvas, 0.85f to tokens.canvas, 1f to tokens.canvas.copy(alpha = 0f))
    }
    val windowSize = LocalWindowInfo.current.containerSize
    val density = LocalDensity.current
    val unscaledDensity = (LocalSystemDensity.current ?: density).density
    var shellSize by remember(windowSize) { mutableStateOf(windowSize) }
    var bodyWidthPx by remember(windowSize) { mutableIntStateOf(windowSize.width) }
    val useCompactBar = compactTopBar || isCompactSettingsTopBar(
        availableWidthPx = shellSize.width.toFloat(),
        availableHeightPx = shellSize.height.toFloat(),
        unscaledDensity = unscaledDensity,
    )
    val sidePadding = with(density) { settingsHorizontalCenterPadding(bodyWidthPx.toDp()) }
    val bodySafeInsets = rememberSettingsBodySafeInsets()
    WithSafeSquircle {
        Scaffold(
            modifier = Modifier.fillMaxSize().imePadding()
                .onSizeChanged { if (it != shellSize) shellSize = it }
                .then(if (useCompactBar) Modifier else Modifier.nestedScroll(scrollBehavior.nestedScrollConnection)),
            containerColor = tokens.canvas,
            contentWindowInsets = WindowInsets(0, 0, 0, 0),
            topBar = {
                GlassTopAppBar(
                    title = if (useCompactBar || collapsed) title else "",
                    largeTitle = if (useCompactBar) "" else if (collapsed) largeTitlePlaceholder else title,
                    subtitle = subtitle.orEmpty(),
                    expandable = !useCompactBar,
                    scrollBehavior = if (useCompactBar) null else scrollBehavior,
                    progressiveBlur = progressiveBlur,
                    backdrop = pageBackdrop,
                    bandBrush = bandBrush,
                    defaultWindowInsetsPadding = applySystemBarInsets,
                    navigationIcon = {
                        GlassIconButton(
                            onClick = { if (canGoBack) onBack() },
                            backdrop = pageBackdrop,
                            modifier = if (!canGoBack) Modifier.semantics { disabled() } else Modifier,
                        ) {
                            Icon(
                                painter = rememberSymbolPainter(MiuixIcons.Symbol.ChevronBackward),
                                contentDescription = backDescription,
                                modifier = Modifier.size(28.dp),
                                tint = if (canGoBack) colors.onSurface else colors.disabledContentColor,
                            )
                        }
                    },
                    actions = {
                        Row(
                            modifier = Modifier.padding(end = 4.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                        ) {
                            headerAction()
                        }
                    },
                    bottomContent = headerContent,
                )
            },
        ) { padding ->
            val topInset = if (contentUnderTopBar) PaddingValues(top = padding.calculateTopPadding()) else PaddingValues(0.dp)
            val bodyModifier = if (contentUnderTopBar) {
                Modifier.fillMaxSize()
                    .captureThetaBackdrop(pageBackdrop)
                    .then(if (applySystemBarInsets) Modifier.windowInsetsPadding(bodySafeInsets) else Modifier)
                    .onSizeChanged { if (it.width != bodyWidthPx) bodyWidthPx = it.width }
            } else {
                Modifier.fillMaxSize()
                    .padding(padding)
                    .consumeWindowInsets(padding)
                    .captureThetaBackdrop(pageBackdrop)
                    .then(if (applySystemBarInsets) Modifier.windowInsetsPadding(bodySafeInsets) else Modifier)
                    .onSizeChanged { if (it.width != bodyWidthPx) bodyWidthPx = it.width }
            }
            CompositionLocalProvider(
                LocalGlassPageBackdrop provides pageBackdrop,
                LocalSettingsTopBarPadding provides topInset,
                LocalSettingsSidePadding provides sidePadding,
                LocalSettingsOverscrollCallback provides {
                    if (!useCompactBar) scrollBehavior.state.overscrollOffset = it
                },
            ) {
                Column(modifier = bodyModifier, content = content)
            }
        }
    }
}
