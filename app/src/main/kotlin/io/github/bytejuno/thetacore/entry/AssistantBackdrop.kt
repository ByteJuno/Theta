package io.github.bytejuno.thetacore.entry

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.AnimationVector1D
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.unit.dp
import io.github.bytejuno.thetacore.voice.Dictation
import io.github.bytejuno.thetacore.voice.rememberGeminiShimmerPhase
import kotlin.math.PI
import kotlin.math.sin

/** Draw under the controls so only the wake and listening phases need continuous frames. */
@Composable
internal fun AssistantBackdrop(
    entrance: Animatable<Float, AnimationVector1D>, reply: Boolean, voice: Dictation?, modifier: Modifier,
) {
    val colors = MaterialTheme.colorScheme
    val listening = voice?.listening == true
    val insets = WindowInsets.safeDrawing
    val phase = rememberGeminiShimmerPhase(listening)
    val level by animateFloatAsState(voice?.speechLevel ?: 0f, tween(95))
    val dim by animateFloatAsState(if (reply) 0.36f else 0.14f, tween(230))
    val glow by animateFloatAsState(if (listening || entrance.value < 1f) 1f else 0f, tween(420))
    Canvas(modifier) {
        val progress = entrance.value
        drawRect(Color.Black.copy(alpha = dim * progress))
        val base = (size.height - insets.getBottom(this)).coerceAtLeast(1f)
        drawRect(Brush.verticalGradient(listOf(Color.Transparent, Color.Black.copy(alpha = 0.34f * progress)),
            startY = (base - 190.dp.toPx()).coerceAtLeast(0f), endY = base))
        if (glow <= 0f || size.width <= 0f) return@Canvas
        val intensity = glow * progress
        val t = phase + progress * 3f
        val spread = (16.dp.toPx() + 12.dp.toPx() * level) * intensity
        if (spread < 0.1f) return@Canvas
        val lead = colors.primaryContainer
        val accent = colors.tertiaryContainer
        val edge = Brush.horizontalGradient(listOf(lead, colors.primary, accent, colors.tertiary, lead))
        for (i in 1..5) {
            drawRect(edge, alpha = intensity * (0.28f / i), style = Stroke(spread * i * 0.46f))
        }
        val path = Path()
        repeat(3) { strand ->
            path.reset()
            for (i in 0..80) {
                val x = i / 80f
                val wave = sin(x * 8f + t * 2f + strand) * sin(x * PI.toFloat())
                val y = base - 5.dp.toPx() - (8.dp.toPx() + 14.dp.toPx() * level) * (1f + wave)
                if (i == 0) path.moveTo(0f, y) else path.lineTo(size.width * x, y)
            }
            drawPath(path, edge, alpha = intensity * 0.18f, style = Stroke(8.dp.toPx()))
            drawPath(path, edge, alpha = intensity * 0.8f, style = Stroke(1.8.dp.toPx()))
        }
    }
}
