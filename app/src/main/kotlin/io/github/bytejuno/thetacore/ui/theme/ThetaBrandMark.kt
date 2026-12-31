package io.github.bytejuno.thetacore.ui.theme

import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Modifier
import androidx.compose.ui.MotionDurationScale
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.withTransform
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.res.painterResource
import io.github.bytejuno.thetacore.R

internal const val THETA_MASCOT_CYCLE_MS = 2200
internal const val THETA_HOP_DURATION_MS = 600f
internal const val THETA_MID_BLINK_START_MS = 1360f
internal const val THETA_MID_BLINK_DURATION_MS = 200f

internal val ThetaMascotBlue = Color(0xFF2554C7)
internal val ThetaMascotBulb = Color(0xFFFFC94D)

internal data class ThetaMascotPose(
    val translateY: Float = 0f,
    val scaleX: Float = 1f,
    val scaleY: Float = 1f,
    val antennaRotation: Float = 0f,
    val eyeScaleY: Float = 1f,
    val tilt: Float = 0f,
    val lookX: Float = 0f,
    val lookY: Float = 0f,
    val wink: Float = 0f,
    val glow: Float = 0f,
    val sparkle: Float = 0f,
)

private val hopTranslateY = floatArrayOf(
    0f, 0f, 0.18f, 0f, 0.22f, -5.4f, 0.26f, -9.6f, 0.30f, -12.6f, 0.34f, -14.4f,
    0.38f, -15.0f, 0.42f, -14.4f, 0.46f, -12.6f, 0.50f, -9.6f, 0.54f, -5.4f, 0.58f, 0f,
    0.70f, 0f, 0.74f, -2.2f, 0.78f, -3.0f, 0.82f, -2.2f, 0.86f, 0f, 1f, 0f,
)

private val hopScaleX = floatArrayOf(
    0f, 1f, 0.05f, 1.03f, 0.12f, 1.1f, 0.18f, 1f, 0.22f, 0.95f, 0.34f, 1f,
    0.42f, 1f, 0.55f, 0.96f, 0.58f, 1f, 0.64f, 1.13f, 0.70f, 1f, 0.76f, 0.98f,
    0.86f, 1f, 0.90f, 1.03f, 0.96f, 1f, 1f, 1f,
)

private val hopScaleY = floatArrayOf(
    0f, 1f, 0.05f, 0.97f, 0.12f, 0.9f, 0.18f, 1f, 0.22f, 1.05f, 0.34f, 1f,
    0.42f, 1f, 0.55f, 1.04f, 0.58f, 1f, 0.64f, 0.88f, 0.70f, 1f, 0.76f, 1.02f,
    0.86f, 1f, 0.90f, 0.97f, 0.96f, 1f, 1f, 1f,
)

private val hopAntennaRotation = floatArrayOf(
    0f, 0f, 0.12f, -9f, 0.24f, 12f, 0.38f, 3f, 0.55f, -8f, 0.63f, 21f,
    0.70f, 8f, 0.77f, -13f, 0.84f, -4f, 0.90f, 6f, 0.96f, -2f, 1f, 0f,
)

private val hopEyeScaleY = floatArrayOf(
    0f, 1f, 0.51f, 1f, 0.55f, 0.85f, 0.61f, 0.16f, 0.67f, 0.16f, 0.74f, 0.89f, 0.79f, 1f, 1f, 1f,
)

private val midBlinkEyeScaleY = floatArrayOf(
    0f, 1f, 0.25f, 0.16f, 0.55f, 0.16f, 0.85f, 0.92f, 1f, 1f,
)

private val midBlinkAntennaRotation = floatArrayOf(
    0f, 0f, 0.35f, 5f, 0.70f, -2.5f, 1f, 0f,
)

private fun sampleKeyframes(pairs: FloatArray, fraction: Float): Float {
    val f = fraction.coerceIn(0f, 1f)
    var i = 0
    while (i + 3 < pairs.size) {
        val t0 = pairs[i]
        val v0 = pairs[i + 1]
        val t1 = pairs[i + 2]
        val v1 = pairs[i + 3]
        if (f <= t1) {
            val span = t1 - t0
            return if (span <= 0f) v1 else v0 + (v1 - v0) * ((f - t0) / span)
        }
        i += 2
    }
    return pairs.last()
}

internal fun thetaMascotPose(cycleTimeMs: Float, amplitude: Float = 1f): ThetaMascotPose {
    val a = amplitude.coerceIn(0f, 1f)
    if (a <= 0f) return ThetaMascotPose()
    val cycle = THETA_MASCOT_CYCLE_MS.toFloat()
    val t = ((cycleTimeMs % cycle) + cycle) % cycle
    val raw = when {
        t <= THETA_HOP_DURATION_MS -> {
            val f = t / THETA_HOP_DURATION_MS
            ThetaMascotPose(
                translateY = sampleKeyframes(hopTranslateY, f),
                scaleX = sampleKeyframes(hopScaleX, f),
                scaleY = sampleKeyframes(hopScaleY, f),
                antennaRotation = sampleKeyframes(hopAntennaRotation, f),
                eyeScaleY = sampleKeyframes(hopEyeScaleY, f),
            )
        }
        t in THETA_MID_BLINK_START_MS..(THETA_MID_BLINK_START_MS + THETA_MID_BLINK_DURATION_MS) -> {
            val bf = (t - THETA_MID_BLINK_START_MS) / THETA_MID_BLINK_DURATION_MS
            ThetaMascotPose(
                antennaRotation = sampleKeyframes(midBlinkAntennaRotation, bf),
                eyeScaleY = sampleKeyframes(midBlinkEyeScaleY, bf),
            )
        }
        else -> ThetaMascotPose()
    }
    return ThetaMascotPose(
        translateY = raw.translateY * a,
        scaleX = 1f + (raw.scaleX - 1f) * a,
        scaleY = 1f + (raw.scaleY - 1f) * a,
        antennaRotation = raw.antennaRotation * a,
        eyeScaleY = 1f + (raw.eyeScaleY - 1f) * a,
    )
}

internal fun buildThetaMascotBodyPath(): Path = Path().apply {
    moveTo(4f, 57f)
    cubicTo(4f, 38f, 20f, 23f, 40f, 23f)
    cubicTo(60f, 23f, 76f, 38f, 76f, 57f)
    cubicTo(76f, 70f, 63f, 73f, 40f, 73f)
    cubicTo(17f, 73f, 4f, 70f, 4f, 57f)
    close()
}

internal fun thetaMascotResource(dark: Boolean) =
    if (dark) R.drawable.theta_mascot_white else R.drawable.theta_mascot_blue

@Composable
internal fun ThetaMascot(modifier: Modifier = Modifier, active: Boolean = false) {
    val dark = MaterialTheme.colorScheme.surface.luminance() < 0.5f
    val motionScale = rememberCoroutineScope().coroutineContext[MotionDurationScale]?.scaleFactor ?: 1f
    val shouldAnimate = active && motionScale > 0f
    val amplitude by animateFloatAsState(
        targetValue = if (shouldAnimate) 1f else 0f,
        animationSpec = tween(durationMillis = if (shouldAnimate) 100 else 200, easing = FastOutSlowInEasing),
    )
    if (motionScale <= 0f || (!shouldAnimate && amplitude <= 0.001f)) {
        Image(painterResource(thetaMascotResource(dark)), contentDescription = null, modifier = modifier)
        return
    }
    val transition = rememberInfiniteTransition()
    val cycleTimeMs by transition.animateFloat(
        initialValue = 0f,
        targetValue = THETA_MASCOT_CYCLE_MS.toFloat(),
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = THETA_MASCOT_CYCLE_MS, easing = LinearEasing),
            repeatMode = RepeatMode.Restart,
        ),
    )
    ThetaMascotCanvas(dark, modifier) { thetaMascotPose(cycleTimeMs, amplitude) }
}

@Composable
internal fun ThetaMascotCanvas(dark: Boolean, modifier: Modifier, frame: () -> ThetaMascotPose) {
    val bodyPath = remember { buildThetaMascotBodyPath() }
    Canvas(modifier = modifier) {
        // Read the frame only in the draw phase. The slot, hit target and neighbours stay put.
        drawThetaMascot(dark, bodyPath, frame())
    }
}

internal fun DrawScope.drawThetaMascot(dark: Boolean, bodyPath: Path, pose: ThetaMascotPose) {
    val bodyColor = if (dark) Color.White else ThetaMascotBlue
    val eyesColor = if (dark) ThetaMascotBlue else Color.White
    val scale = minOf(size.width / 80f, size.height / 80f)
    val dx = (size.width - 80f * scale) / 2f
    val dy = (size.height - 80f * scale) / 2f
    withTransform({ translate(dx, dy); scale(scale, scale, Offset.Zero) }) {
        withTransform({
            translate(0f, pose.translateY)
            rotate(pose.tilt, Offset(40f, 51f))
            scale(pose.scaleX, pose.scaleY, Offset(40f, 73f))
        }) {
            withTransform({ rotate(pose.antennaRotation, Offset(43f, 25f)) }) {
                if (pose.glow > 0f) drawCircle(ThetaMascotBulb.copy(alpha = .24f * pose.glow),
                    radius = 5f + 4f * pose.glow, center = Offset(43f, 12f))
                drawLine(
                    color = bodyColor,
                    start = Offset(43f, 27f),
                    end = Offset(43f, 13f),
                    strokeWidth = 3.8f,
                    cap = StrokeCap.Round,
                )
                drawCircle(color = ThetaMascotBulb, radius = 5f, center = Offset(43f, 12f))
            }
            drawPath(bodyPath, color = bodyColor)
            withTransform({
                translate(pose.lookX, pose.lookY)
                scale(1f, pose.eyeScaleY, Offset(44f, 43.5f))
            }) {
                drawRoundRect(
                    color = eyesColor,
                    topLeft = Offset(32.5f, 36.5f),
                    size = Size(7f, 15f),
                    cornerRadius = CornerRadius(3.5f, 3.5f),
                )
                withTransform({ scale(1f, 1f - pose.wink * .84f, Offset(52f, 43f)) }) {
                    drawRoundRect(
                        color = eyesColor,
                        topLeft = Offset(48.5f, 35.5f),
                        size = Size(7f, 15f),
                        cornerRadius = CornerRadius(3.5f, 3.5f),
                    )
                }
            }
        }
        if (pose.sparkle > 0f) {
            fun glint(x: Float, y: Float, radius: Float) {
                val r = radius * pose.sparkle
                val color = ThetaMascotBulb.copy(alpha = pose.sparkle)
                drawLine(color, Offset(x - r, y), Offset(x + r, y), 2.3f, StrokeCap.Round)
                drawLine(color, Offset(x, y - r), Offset(x, y + r), 2.3f, StrokeCap.Round)
            }
            glint(12f, 18f - 3f * pose.sparkle, 4f)
            glint(68f, 13f + 2f * pose.sparkle, 5.5f)
        }
    }
}
