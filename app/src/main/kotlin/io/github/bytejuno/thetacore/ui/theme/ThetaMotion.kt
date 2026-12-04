package io.github.bytejuno.thetacore.ui.theme

import androidx.compose.animation.*
import androidx.compose.animation.core.*
import androidx.compose.foundation.focusGroup
import androidx.compose.foundation.layout.*
import androidx.compose.material3.Icon
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import io.github.bytejuno.thetacore.R

/** All durations are unscaled milliseconds. Compose applies platform MotionDurationScale. */
internal object ThetaMotion {
    const val PAGE = 260
    const val PAGE_EXIT = 180
    const val EXPAND = 200
    const val COLLAPSE = 160
    const val SESSION = 180
    const val SESSION_EXIT = 120
    const val CONTROL = 160

    // Sample a critically damped Compose spring as an easing, so its tail cannot exceed PAGE.
    // A raw spring's settling time depends on distance/visibility thresholds and is not bounded.
    private val hyperSpring = TargetBasedAnimation(
        spring<Float>(dampingRatio = Spring.DampingRatioNoBouncy, stiffness = Spring.StiffnessMedium),
        Float.VectorConverter, 0f, 1f,
    )
    val hyperEasing = Easing { fraction ->
        if (fraction <= 0f || fraction >= 1f) fraction.coerceIn(0f, 1f)
        else hyperSpring.getValueFromNanos((hyperSpring.durationNanos * fraction).toLong()).coerceIn(0f, 1f)
    }
    fun easing(style: UiStyle) = if (style == UiStyle.HYPER) hyperEasing else FastOutSlowInEasing
}

internal fun thetaPageTransition(forward: Boolean, uiStyle: UiStyle): ContentTransform {
    val easing = ThetaMotion.easing(uiStyle)
    val enter = slideInHorizontally(tween(ThetaMotion.PAGE, easing = easing)) {
        (it * if (forward) .18f else -.06f).toInt()
    } + fadeIn(tween(ThetaMotion.PAGE_EXIT))
    val exit = slideOutHorizontally(tween(if (forward) ThetaMotion.PAGE_EXIT else ThetaMotion.PAGE, easing = easing)) {
        (it * if (forward) -.06f else .18f).toInt()
    } + fadeOut(tween(if (forward) ThetaMotion.PAGE_EXIT else ThetaMotion.PAGE))
    return ContentTransform(enter, exit, targetContentZIndex = if (forward) 1f else -1f, sizeTransform = null)
}

internal fun thetaExpandEnter() = expandVertically(tween(ThetaMotion.EXPAND)) + fadeIn(tween(ThetaMotion.EXPAND))
internal fun thetaExpandExit() = shrinkVertically(tween(ThetaMotion.COLLAPSE)) + fadeOut(tween(ThetaMotion.COLLAPSE))
internal fun thetaSessionCrossfade() = ContentTransform(
    fadeIn(tween(ThetaMotion.SESSION)), fadeOut(tween(ThetaMotion.SESSION_EXIT)), sizeTransform = null,
)
internal fun thetaControlMorph() = ContentTransform(
    fadeIn(tween(ThetaMotion.CONTROL)) + scaleIn(tween(ThetaMotion.CONTROL), initialScale = .88f),
    fadeOut(tween(ThetaMotion.CONTROL)) + scaleOut(tween(ThetaMotion.CONTROL), targetScale = .88f),
    sizeTransform = SizeTransform { _, _ -> tween(ThetaMotion.CONTROL) },
)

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

/** Only host-owned routes enter this container; plugin content stays outside its lifetime. */
@Composable
internal fun ThetaHostRoutes(showPlugins: Boolean, content: @Composable (Boolean) -> Unit) {
    val style = LocalThetaThemeTokens.current.uiStyle
    val stateHolder = rememberSaveableStateHolder()
    AnimatedContent(showPlugins, transitionSpec = { thetaPageTransition(targetState, style) }) { plugins ->
        ThetaMotionTarget(plugins == showPlugins) {
            stateHolder.SaveableStateProvider(plugins) {
                content(plugins)
            }
        }
    }
}

@Composable
internal fun ThetaExpandable(expanded: Boolean, modifier: Modifier = Modifier, spacing: Dp = 0.dp,
    content: @Composable ColumnScope.() -> Unit) {
    AnimatedVisibility(expanded, modifier, enter = thetaExpandEnter(), exit = thetaExpandExit()) {
        ThetaMotionTarget(expanded) { Column(verticalArrangement = Arrangement.spacedBy(spacing), content = content) }
    }
}

@Composable
internal fun ThetaExpandChevron(expanded: Boolean, modifier: Modifier = Modifier.size(16.dp)) {
    val rotation by animateFloatAsState(if (expanded) 90f else 0f, tween(ThetaMotion.CONTROL))
    Icon(painterResource(R.drawable.ic_settings_chevron), null, modifier.rotate(rotation))
}

/** Replace tab/filter content immediately: one scroll owner and no retained plugin actions. */
@Composable
internal fun ThetaSelectionFade(selection: Any, modifier: Modifier = Modifier, content: @Composable () -> Unit) {
    val alpha = remember { Animatable(1f) }
    var previous by remember { mutableStateOf(selection) }
    LaunchedEffect(selection) {
        if (previous != selection) {
            previous = selection
            alpha.snapTo(.55f)
            alpha.animateTo(1f, tween(ThetaMotion.CONTROL))
        }
    }
    Box(modifier.graphicsLayer { this.alpha = alpha.value }) { content() }
}
