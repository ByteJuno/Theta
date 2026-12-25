package io.github.bytejuno.thetacore.settings

import androidx.activity.compose.PredictiveBackHandler
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.PointerType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.unit.dp
import io.github.bytejuno.thetacore.ui.theme.LocalBackGestures
import io.github.bytejuno.thetacore.ui.theme.LocalThetaPageActive
import io.github.bytejuno.thetacore.ui.theme.ThetaMotion
import kotlin.math.abs

internal class HostBackSurfaceRegistry {
    var activeSurfaces by mutableIntStateOf(0)
}

internal val LocalHostBackSurfaceRegistry = staticCompositionLocalOf<HostBackSurfaceRegistry?> { null }

/** Use the same back action as the toolbar, including page-specific edit and busy checks. */
@Composable
internal fun SettingsBackSurface(
    onBack: () -> Unit,
    canGoBack: Boolean = true,
    interceptBack: Boolean = true,
    content: @Composable () -> Unit,
) {
    val active = LocalThetaPageActive.current
    val effectiveActive = active && interceptBack
    val allowed = effectiveActive && canGoBack
    val gestures = LocalBackGestures.current
    val currentBack by rememberUpdatedState(onBack)
    val currentAllowed by rememberUpdatedState(allowed)
    var swipe by remember { mutableFloatStateOf(0f) }
    var system by remember { mutableStateOf<Float?>(null) }
    val tracking = allowed && (system != null || swipe > 0f)
    val fraction by animateFloatAsState(if (allowed) system ?: swipe else 0f,
        animationSpec = if (tracking) snap() else tween(ThetaMotion.HYPER_CONTROL, easing = ThetaMotion.hyperDecelerate))
    PredictiveBackHandler(enabled = effectiveActive) { progress ->
        val started = currentAllowed
        try {
            progress.collect { event ->
                if (started && currentAllowed && gestures.predictive) system = event.progress.coerceIn(0f, 1f)
            }
            if (started && currentAllowed) currentBack()
        } finally { system = null }
    }
    val input = if (!allowed || !gestures.swipe || system != null) Modifier else Modifier.pointerInput(Unit) {
        // Observe after child controls. A slider, text selection or horizontal list owns its drag first.
        awaitEachGesture {
            val down = awaitFirstDown(requireUnconsumed = false)
            if (down.type != PointerType.Touch) return@awaitEachGesture
            val width = size.width.coerceAtLeast(1).toFloat()
            val slop = viewConfiguration.touchSlop
            var claimed = false
            try {
                while (true) {
                    val change = awaitPointerEvent(PointerEventPass.Main).changes.singleOrNull() ?: break
                    if (change.id != down.id || change.isConsumed) break
                    val offset = change.position - down.position
                    if (!change.pressed) {
                        if (claimed) {
                            change.consume()
                            if (currentAllowed && offset.x >= minOf(width * .30f, 132.dp.toPx())) currentBack()
                        }
                        break
                    }
                    if (!claimed) {
                        if (change.uptimeMillis - down.uptimeMillis >= viewConfiguration.longPressTimeoutMillis) break
                        if (abs(offset.y) > slop || offset.x < -slop) break
                        if (offset.x <= slop || offset.x < abs(offset.y) * 1.6f) continue
                        claimed = true
                    }
                    change.consume()
                    swipe = ((offset.x - slop) / (width * .58f)).coerceIn(0f, 1f)
                }
            } finally { swipe = 0f }
        }
    }
    Box(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.surfaceContainerHigh).then(input)) {
        Box(Modifier.fillMaxSize().graphicsLayer {
            val amount = fraction
            translationX = size.width * .16f * amount
            scaleX = 1f - .055f * amount
            scaleY = scaleX
            clip = amount > 0f
            if (clip) shape = RoundedCornerShape((26f * amount).dp)
        }) { content() }
    }
}
