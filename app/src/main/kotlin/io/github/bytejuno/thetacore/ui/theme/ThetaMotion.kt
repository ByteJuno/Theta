package io.github.bytejuno.thetacore.ui.theme

import androidx.compose.animation.*
import androidx.compose.animation.core.*
import androidx.compose.foundation.focusGroup
import androidx.compose.foundation.layout.*
import androidx.compose.material3.Icon
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.SaveableStateHolder
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import io.github.bytejuno.thetacore.R
import top.yukonga.miuix.kmp.anim.DecelerateEasing
import top.yukonga.miuix.kmp.anim.folmeSpring

/** All durations are unscaled milliseconds. Compose applies platform MotionDurationScale. */
internal object ThetaMotion {
    const val PAGE = 260
    const val PAGE_EXIT = 180
    const val HYPER_PAGE = 280
    const val EXPAND = 200
    const val COLLAPSE = 160
    const val HYPER_EXPAND = 220
    const val HYPER_COLLAPSE = 170
    const val SESSION = 180
    const val SESSION_EXIT = 120
    const val CONTROL = 160
    const val HYPER_CONTROL = 180

    // Material 3 emphasized curves (standard, decelerate for enter, accelerate for exit).
    val md3Emphasized = CubicBezierEasing(0.2f, 0f, 0f, 1f)
    val md3EmphasizedDecelerate = CubicBezierEasing(0.05f, 0.7f, 0.1f, 1f)
    val md3EmphasizedAccelerate = CubicBezierEasing(0.3f, 0f, 0.8f, 0.15f)

    // Miuix / HyperOS Folme physics spring sampled onto a bounded [0, 1] easing so transitions
    // keep the fast-launch, silky-tail HyperOS feel without unbounded spring settling tails.
    private val hyperFolme = TargetBasedAnimation(
        folmeSpring<Float>(damping = 1f, response = 0.28f),
        Float.VectorConverter, 0f, 1f,
    )
    val hyperEasing = Easing { fraction ->
        if (fraction <= 0f || fraction >= 1f) fraction.coerceIn(0f, 1f)
        else hyperFolme.getValueFromNanos((hyperFolme.durationNanos * fraction).toLong()).coerceIn(0f, 1f)
    }
    val hyperDecelerate = DecelerateEasing(1.5f)

    fun easing(style: UiStyle): Easing = if (style == UiStyle.HYPER) hyperEasing else md3Emphasized
}

internal fun thetaPageTransition(forward: Boolean, uiStyle: UiStyle): ContentTransform {
    if (uiStyle == UiStyle.HYPER) {
        // HyperOS / Miuix navigation: opaque full-width push/pop over a subtle parallax parent.
        val spec = tween<androidx.compose.ui.unit.IntOffset>(ThetaMotion.HYPER_PAGE, easing = ThetaMotion.hyperEasing)
        val alphaSpec = tween<Float>(ThetaMotion.HYPER_PAGE, easing = ThetaMotion.hyperEasing)
        val enter = if (forward) {
            slideInHorizontally(spec) { it }
        } else {
            slideInHorizontally(spec) { -(it * 0.24f).toInt() } + fadeIn(alphaSpec, initialAlpha = 0.84f)
        }
        val exit = if (forward) {
            slideOutHorizontally(spec) { -(it * 0.24f).toInt() } + fadeOut(alphaSpec, targetAlpha = 0.84f)
        } else {
            slideOutHorizontally(spec) { it }
        }
        return ContentTransform(enter, exit, targetContentZIndex = if (forward) 1f else -1f, sizeTransform = null)
    }
    // Material 3 Shared Axis X: short horizontal glide + crossfade with MD3 emphasized curves.
    val enter = slideInHorizontally(tween(ThetaMotion.PAGE, easing = ThetaMotion.md3EmphasizedDecelerate)) {
        (it * if (forward) .18f else -.06f).toInt()
    } + fadeIn(tween(ThetaMotion.PAGE_EXIT, easing = ThetaMotion.md3EmphasizedDecelerate))
    val exit = slideOutHorizontally(tween(if (forward) ThetaMotion.PAGE_EXIT else ThetaMotion.PAGE, easing = ThetaMotion.md3EmphasizedAccelerate)) {
        (it * if (forward) -.06f else .18f).toInt()
    } + fadeOut(tween(if (forward) ThetaMotion.PAGE_EXIT else ThetaMotion.PAGE, easing = ThetaMotion.md3EmphasizedAccelerate))
    return ContentTransform(enter, exit, targetContentZIndex = if (forward) 1f else -1f, sizeTransform = null)
}

internal fun thetaExpandEnter(uiStyle: UiStyle = UiStyle.MATERIAL3): EnterTransition =
    if (uiStyle == UiStyle.HYPER) {
        expandVertically(tween(ThetaMotion.HYPER_EXPAND, easing = ThetaMotion.hyperEasing), expandFrom = Alignment.Top) +
            scaleIn(tween(ThetaMotion.HYPER_EXPAND, easing = ThetaMotion.hyperEasing), initialScale = 0.96f, transformOrigin = TransformOrigin(0.5f, 0f)) +
            fadeIn(tween(ThetaMotion.HYPER_COLLAPSE, easing = ThetaMotion.hyperDecelerate))
    } else {
        expandVertically(tween(ThetaMotion.EXPAND, easing = ThetaMotion.md3EmphasizedDecelerate)) +
            fadeIn(tween(ThetaMotion.EXPAND, easing = ThetaMotion.md3EmphasizedDecelerate))
    }

internal fun thetaExpandExit(uiStyle: UiStyle = UiStyle.MATERIAL3): ExitTransition =
    if (uiStyle == UiStyle.HYPER) {
        shrinkVertically(tween(ThetaMotion.HYPER_COLLAPSE, easing = ThetaMotion.hyperEasing), shrinkTowards = Alignment.Top) +
            scaleOut(tween(ThetaMotion.HYPER_COLLAPSE, easing = ThetaMotion.hyperEasing), targetScale = 0.96f, transformOrigin = TransformOrigin(0.5f, 0f)) +
            fadeOut(tween(ThetaMotion.HYPER_COLLAPSE, easing = ThetaMotion.hyperDecelerate))
    } else {
        shrinkVertically(tween(ThetaMotion.COLLAPSE, easing = ThetaMotion.md3EmphasizedAccelerate)) +
            fadeOut(tween(ThetaMotion.COLLAPSE, easing = ThetaMotion.md3EmphasizedAccelerate))
    }

internal fun thetaContentSizeSpec(uiStyle: UiStyle = UiStyle.MATERIAL3): FiniteAnimationSpec<IntSize> =
    if (uiStyle == UiStyle.HYPER) tween(ThetaMotion.HYPER_EXPAND, easing = ThetaMotion.hyperEasing)
    else tween(ThetaMotion.EXPAND, easing = ThetaMotion.md3Emphasized)

internal fun thetaSessionCrossfade(uiStyle: UiStyle = UiStyle.MATERIAL3): ContentTransform =
    if (uiStyle == UiStyle.HYPER) {
        ContentTransform(
            slideInHorizontally(tween(ThetaMotion.SESSION, easing = ThetaMotion.hyperEasing)) { (it * 0.06f).toInt() } +
                fadeIn(tween(ThetaMotion.SESSION, easing = ThetaMotion.hyperDecelerate)),
            fadeOut(tween(ThetaMotion.SESSION_EXIT, easing = ThetaMotion.hyperDecelerate)),
            sizeTransform = null,
        )
    } else {
        ContentTransform(
            fadeIn(tween(ThetaMotion.SESSION, easing = ThetaMotion.md3EmphasizedDecelerate)) +
                scaleIn(tween(ThetaMotion.SESSION, easing = ThetaMotion.md3EmphasizedDecelerate), initialScale = 0.97f),
            fadeOut(tween(ThetaMotion.SESSION_EXIT, easing = ThetaMotion.md3EmphasizedAccelerate)),
            sizeTransform = null,
        )
    }

internal fun thetaControlMorph(uiStyle: UiStyle = UiStyle.MATERIAL3): ContentTransform =
    if (uiStyle == UiStyle.HYPER) {
        ContentTransform(
            fadeIn(tween(ThetaMotion.HYPER_CONTROL, easing = ThetaMotion.hyperDecelerate)) +
                scaleIn(tween(ThetaMotion.HYPER_CONTROL, easing = ThetaMotion.hyperEasing), initialScale = 0.78f),
            fadeOut(tween(ThetaMotion.CONTROL, easing = ThetaMotion.hyperDecelerate)) +
                scaleOut(tween(ThetaMotion.CONTROL, easing = ThetaMotion.hyperEasing), targetScale = 0.78f),
            sizeTransform = SizeTransform { _, _ -> tween(ThetaMotion.HYPER_CONTROL, easing = ThetaMotion.hyperEasing) },
        )
    } else {
        ContentTransform(
            fadeIn(tween(ThetaMotion.CONTROL, easing = ThetaMotion.md3EmphasizedDecelerate)) +
                scaleIn(tween(ThetaMotion.CONTROL, easing = ThetaMotion.md3EmphasizedDecelerate), initialScale = 0.88f),
            fadeOut(tween(ThetaMotion.CONTROL, easing = ThetaMotion.md3EmphasizedAccelerate)) +
                scaleOut(tween(ThetaMotion.CONTROL, easing = ThetaMotion.md3EmphasizedAccelerate), targetScale = 0.88f),
            sizeTransform = SizeTransform { _, _ -> tween(ThetaMotion.CONTROL, easing = ThetaMotion.md3Emphasized) },
        )
    }

internal fun thetaFloatingEnter(uiStyle: UiStyle = UiStyle.MATERIAL3): EnterTransition =
    if (uiStyle == UiStyle.HYPER) {
        fadeIn(tween(ThetaMotion.HYPER_CONTROL, easing = ThetaMotion.hyperDecelerate)) +
            scaleIn(tween(ThetaMotion.HYPER_CONTROL, easing = ThetaMotion.hyperEasing), initialScale = 0.84f)
    } else {
        fadeIn(tween(ThetaMotion.CONTROL, easing = ThetaMotion.md3EmphasizedDecelerate))
    }

internal fun thetaFloatingExit(uiStyle: UiStyle = UiStyle.MATERIAL3): ExitTransition =
    if (uiStyle == UiStyle.HYPER) {
        fadeOut(tween(ThetaMotion.CONTROL, easing = ThetaMotion.hyperDecelerate)) +
            scaleOut(tween(ThetaMotion.CONTROL, easing = ThetaMotion.hyperEasing), targetScale = 0.84f)
    } else {
        fadeOut(tween(ThetaMotion.CONTROL, easing = ThetaMotion.md3EmphasizedAccelerate))
    }

/** Outgoing host pages may draw, but must not own navigation or accept stale actions. */
internal val LocalThetaPageActive = compositionLocalOf { true }

/** Dialogs and popups have separate Android roots, outside the page's input/semantics shield.
 * Remove the entire window immediately, including any library-owned exit animation. */
@Composable
internal fun ThetaPageWindow(content: @Composable () -> Unit) {
    if (LocalThetaPageActive.current) content()
}

@Composable
internal fun ThetaMotionTarget(active: Boolean, modifier: Modifier = Modifier, content: @Composable () -> Unit) {
    val effective = active && LocalThetaPageActive.current
    val currentActive by rememberUpdatedState(effective)
    val focus = LocalFocusManager.current
    var hasFocus by remember { mutableStateOf(false) }
    // Scroll containers can own intermediate focus targets. Track the entire page subtree.
    if (!effective && hasFocus) SideEffect {
        if (hasFocus) focus.clearFocus(force = true)
    }
    CompositionLocalProvider(LocalThetaPageActive provides effective) {
        // Join hit testing before a gesture starts so retirement also consumes its remaining events.
        Box(modifier.onFocusChanged { hasFocus = it.hasFocus }.focusGroup().pointerInput(Unit) {
            awaitPointerEventScope {
                while (true) {
                    val event = awaitPointerEvent(PointerEventPass.Initial)
                    if (!currentActive) event.changes.forEach { it.consume() }
                }
            }
        }.then(if (effective) Modifier else Modifier.focusProperties { canFocus = false }
            .clearAndSetSemantics {})) { content() }
    }
}

/** Keep the departing tab visible for the transition but retire its controls and windows. */
@Composable
internal fun <T> ThetaTabContent(
    selection: T,
    modifier: Modifier = Modifier,
    content: @Composable (T) -> Unit,
) {
    val style = LocalThetaThemeTokens.current.uiStyle
    AnimatedContent(selection, modifier = modifier, transitionSpec = { thetaSessionCrossfade(style) }) { item ->
        ThetaMotionTarget(item == selection) { content(item) }
    }
}

/** Only host-owned routes enter this container; plugin content stays outside its lifetime. */
@Composable
internal fun ThetaHostRoutes(
    showPlugins: Boolean,
    stateHolder: SaveableStateHolder = rememberSaveableStateHolder(),
    content: @Composable (Boolean) -> Unit,
) {
    val style = LocalThetaThemeTokens.current.uiStyle
    AnimatedContent(showPlugins, transitionSpec = { thetaPageTransition(targetState, style) }) { plugins ->
        ThetaMotionTarget(plugins == showPlugins) {
            stateHolder.SaveableStateProvider(plugins) {
                content(plugins)
            }
        }
    }
}

private fun saveableSubpageKey(rawKey: Any): Any = when (rawKey) {
    is Boolean, is Int, is Long, is String, is Enum<*> -> rawKey
    else -> buildString {
        append(rawKey::class.java.name)
        append(':')
        append(rawKey.toString())
    }
}

/** Unified push/pop page transition for nested (level 3+) settings and tool subpages. */
@Composable
internal fun <T : Any> ThetaSubpageTransition(
    targetState: T,
    depthOf: (T) -> Int,
    modifier: Modifier = Modifier,
    contentKey: (T) -> Any = { it },
    content: @Composable (T) -> Unit,
) {
    val style = LocalThetaThemeTokens.current.uiStyle
    val stateHolder = rememberSaveableStateHolder()
    AnimatedContent(
        targetState = targetState,
        modifier = modifier,
        contentKey = contentKey,
        transitionSpec = {
            val forward = depthOf(targetState) >= depthOf(initialState)
            thetaPageTransition(forward, style).apply {
                targetContentZIndex = depthOf(targetState).toFloat()
            }
        },
    ) { page ->
        val key = contentKey(page)
        ThetaMotionTarget(key == contentKey(targetState)) {
            stateHolder.SaveableStateProvider(saveableSubpageKey(key)) {
                content(page)
            }
        }
    }
}

@Composable
internal fun ThetaExpandable(expanded: Boolean, modifier: Modifier = Modifier, spacing: Dp = 0.dp,
    content: @Composable ColumnScope.() -> Unit) {
    val style = LocalThetaThemeTokens.current.uiStyle
    AnimatedVisibility(expanded, modifier, enter = thetaExpandEnter(style), exit = thetaExpandExit(style)) {
        ThetaMotionTarget(expanded) { Column(verticalArrangement = Arrangement.spacedBy(spacing), content = content) }
    }
}

@Composable
internal fun ThetaExpandChevron(expanded: Boolean, modifier: Modifier = Modifier.size(16.dp)) {
    val style = LocalThetaThemeTokens.current.uiStyle
    val spec: AnimationSpec<Float> = if (style == UiStyle.HYPER) {
        folmeSpring(damping = 0.90f, response = 0.22f)
    } else {
        tween(ThetaMotion.CONTROL, easing = ThetaMotion.md3Emphasized)
    }
    val rotation by animateFloatAsState(if (expanded) 90f else 0f, spec)
    Icon(painterResource(R.drawable.ic_settings_chevron), null, modifier.rotate(rotation))
}

/** Replace tab/filter content immediately: one scroll owner and no retained plugin actions. */
@Composable
internal fun ThetaSelectionFade(selection: Any, modifier: Modifier = Modifier, content: @Composable () -> Unit) {
    val style = LocalThetaThemeTokens.current.uiStyle
    val progress = remember { Animatable(1f) }
    var previous by remember { mutableStateOf(selection) }
    LaunchedEffect(selection, style) {
        if (previous != selection) {
            previous = selection
            progress.snapTo(0f)
            val spec = if (style == UiStyle.HYPER) {
                tween<Float>(ThetaMotion.HYPER_CONTROL, easing = ThetaMotion.hyperEasing)
            } else {
                tween<Float>(ThetaMotion.CONTROL, easing = ThetaMotion.md3EmphasizedDecelerate)
            }
            progress.animateTo(1f, spec)
        }
    }
    val shiftPx = with(LocalDensity.current) { 6.dp.toPx() }
    Box(modifier.graphicsLayer {
        val p = progress.value
        if (style == UiStyle.HYPER) {
            alpha = 0.65f + 0.35f * p
            translationY = shiftPx * (1f - p)
        } else {
            alpha = 0.55f + 0.45f * p
            translationY = 0f
        }
    }) { content() }
}
