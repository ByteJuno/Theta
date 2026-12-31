package io.github.bytejuno.thetacore.ui.theme

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.IndicationNodeFactory
import androidx.compose.foundation.indication
import androidx.compose.foundation.interaction.InteractionSource
import androidx.compose.foundation.interaction.PressInteraction
import androidx.compose.material3.ripple
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.ContentDrawScope
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.node.DelegatingNode
import androidx.compose.ui.node.DrawModifierNode
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

/** The press only affects drawing. The owner keeps the full hit area, semantics and gestures. */
internal data class ThetaPress(val ink: Boolean = false) : IndicationNodeFactory {
    override fun create(interactionSource: InteractionSource) = PressNode(interactionSource, ink)

    class PressNode(private val source: InteractionSource, ink: Boolean) : DelegatingNode(), DrawModifierNode {
        // Keep Material keyboard focus, hover and ripple for ordinary clickable rows.
        init { if (ink) delegate(ripple().create(source)) }
        private val amount = Animatable(0f)

        override fun onAttach() {
            coroutineScope.launch {
                var down: PressInteraction.Press? = null
                var transition: Job? = null
                amount.snapTo(0f)
                source.interactions.collect { event ->
                    when (event) {
                        is PressInteraction.Press -> {
                            down = event
                            transition?.cancel()
                            transition = launch {
                                amount.animateTo(1f, tween(ThetaMotion.PRESS, easing = ThetaMotion.md3Emphasized))
                            }
                        }
                        is PressInteraction.Release, is PressInteraction.Cancel -> {
                            val press = if (event is PressInteraction.Release) event.press else (event as PressInteraction.Cancel).press
                            if (down !== press) return@collect
                            down = null
                            val entering = transition
                            transition = launch {
                                // A quick tap can deliver press and release on the same frame.
                                if (event is PressInteraction.Cancel) entering?.cancel() else entering?.join()
                                amount.animateTo(0f, tween(ThetaMotion.CONTROL, easing = ThetaMotion.md3Emphasized))
                            }
                        }
                    }
                }
            }
        }

        override fun ContentDrawScope.draw() {
            // Cap travel on wide rows so text barely moves. No per-frame layout or recomposition.
            val distance = minOf(.045f, 4.dp.toPx() / size.maxDimension.coerceAtLeast(1f))
            val factor = 1f - distance * amount.value
            if (factor == 1f) drawContent() else scale(factor) { this@draw.drawContent() }
        }
    }
}

internal fun Modifier.thetaPress(enabled: Boolean, source: InteractionSource): Modifier =
    if (enabled) indication(source, ThetaPress()) else this

@Composable
internal fun thetaStateColor(target: Color): Color {
    val easing = ThetaMotion.easing(LocalThetaThemeTokens.current.uiStyle)
    val color by animateColorAsState(target, tween(ThetaMotion.CONTROL, easing = easing))
    return color
}

@Composable
internal fun thetaDisclosureAngle(collapsed: Boolean): Float {
    val easing = ThetaMotion.easing(LocalThetaThemeTokens.current.uiStyle)
    val angle by animateFloatAsState(if (collapsed) -90f else 0f,
        tween(ThetaMotion.CONTROL, easing = easing))
    return angle
}
