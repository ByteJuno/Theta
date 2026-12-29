package io.github.bytejuno.thetacore.overlay

import android.annotation.SuppressLint
import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.os.PowerManager
import android.os.SystemClock
import android.view.HapticFeedbackConstants
import android.widget.ImageButton
import androidx.compose.ui.graphics.asAndroidPath
import androidx.compose.ui.graphics.toArgb
import io.github.bytejuno.thetacore.ui.theme.THETA_HOP_DURATION_MS
import io.github.bytejuno.thetacore.ui.theme.THETA_MASCOT_CYCLE_MS
import io.github.bytejuno.thetacore.ui.theme.THETA_MID_BLINK_DURATION_MS
import io.github.bytejuno.thetacore.ui.theme.THETA_MID_BLINK_START_MS
import io.github.bytejuno.thetacore.ui.theme.ThetaMascotBlue
import io.github.bytejuno.thetacore.ui.theme.ThetaMascotBulb
import io.github.bytejuno.thetacore.ui.theme.ThetaMascotPose
import io.github.bytejuno.thetacore.ui.theme.buildThetaMascotBodyPath
import io.github.bytejuno.thetacore.ui.theme.thetaMascotPose
import kotlin.math.PI
import kotlin.math.sin

internal const val POKE_DURATION_MS = 520L

internal fun pokeMascotPose(progress: Float, dir: Float): Pair<ThetaMascotPose, Float> {
    val p = progress.coerceIn(0f, 1f)
    val hop = -sin(p * PI).toFloat() * 14f * (1f - p * 0.25f)
    val wobble = sin(p * PI * 3f).toFloat() * (1f - p)
    val tilt = dir * sin(p * PI * 2.5f).toFloat() * 13f * (1f - p * 0.35f)
    val antenna = -dir * sin(p * PI * 3.5f).toFloat() * 24f * (1f - p * 0.25f)
    val blink = if (p in 0.18f..0.44f) 1f - sin((p - 0.18f) / 0.26f * PI).toFloat() * 0.88f else 1f
    return ThetaMascotPose(
        translateY = hop,
        scaleX = 1f + wobble * 0.22f,
        scaleY = 1f - wobble * 0.22f,
        antennaRotation = antenna,
        eyeScaleY = blink,
    ) to tilt
}

/** The entire touch target stays fixed. Only the transparent mascot moves inside it. */
// Keep the platform widget for the Theme.Material overlay and its custom rendering.
@SuppressLint("AppCompatCustomView")
internal class QuickBallFace(context: Context) : ImageButton(context) {
    private val nextFrame = Runnable { invalidate() }
    private val body = buildThetaMascotBodyPath().asAndroidPath()
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply { strokeCap = Paint.Cap.ROUND }
    private val power = context.getSystemService(PowerManager::class.java)
    private val resting = ThetaMascotPose()
    private var diameter = 0
    private var start = 0L
    private var pokeStart = 0L
    private var pokeDir = 1f
    private var visible = false
    private var animateMascot = true
    internal var pokeCount = 0
        private set
    internal val canAnimate: Boolean
        get() = visible && isAttachedToWindow && animateMascot && ValueAnimator.areAnimatorsEnabled() &&
            power?.isPowerSaveMode != true
    internal var dark = false
        private set

    init {
        background = null
        stateListAnimator = null
        elevation = 0f
        setPadding(0, 0, 0, 0)
    }

    fun bind(style: BallOptions, palette: OverlayThemePalette) {
        diameter = context.dp(style.diameter)
        dark = palette.dark
        animateMascot = style.animated
        invalidate()
    }

    fun poke() {
        pokeCount += 1
        pokeDir = -pokeDir
        pokeStart = SystemClock.uptimeMillis()
        performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
        removeCallbacks(nextFrame)
        invalidate()
    }

    override fun onVisibilityAggregated(isVisible: Boolean) {
        super.onVisibilityAggregated(isVisible)
        visible = isVisible
        removeCallbacks(nextFrame)
        if (visible) {
            start = SystemClock.uptimeMillis()
            invalidate()
        }
    }

    override fun onDetachedFromWindow() {
        removeCallbacks(nextFrame)
        super.onDetachedFromWindow()
    }

    override fun onDraw(canvas: Canvas) {
        removeCallbacks(nextFrame)
        val now = SystemClock.uptimeMillis()
        val pokeElapsed = if (pokeStart > 0L) now - pokeStart else POKE_DURATION_MS
        if (pokeElapsed in 0L until POKE_DURATION_MS) {
            val (pose, tilt) = pokeMascotPose(pokeElapsed / POKE_DURATION_MS.toFloat(), pokeDir)
            drawPose(canvas, pose, tiltDeg = tilt)
            if (visible && isAttachedToWindow && ValueAnimator.areAnimatorsEnabled()) {
                postDelayed(nextFrame, 16L)
            }
            return
        } else if (pokeStart > 0L) {
            pokeStart = 0L
        }
        if (!canAnimate) {
            drawPose(canvas, resting)
            return
        }
        // Reuse the in-app bounce and blink. Sleep through the still portions of each cycle.
        val elapsed = (now - start) % (THETA_MASCOT_CYCLE_MS * 2L)
        val t = elapsed / 2f
        drawPose(canvas, thetaMascotPose(t))
        val delay = when {
            t < THETA_HOP_DURATION_MS -> 33L
            t < THETA_MID_BLINK_START_MS -> (THETA_MID_BLINK_START_MS * 2).toLong() - elapsed
            t < THETA_MID_BLINK_START_MS + THETA_MID_BLINK_DURATION_MS -> 33L
            else -> THETA_MASCOT_CYCLE_MS * 2L - elapsed
        }
        postDelayed(nextFrame, delay)
    }

    internal fun drawPose(canvas: Canvas, pose: ThetaMascotPose, tiltDeg: Float = 0f) {
        val side = minOf(diameter, width, height).toFloat()
        if (side <= 0f) return
        val scale = side / 84f
        val blue = ThetaMascotBlue.toArgb()
        val fill = if (dark) Color.WHITE else blue
        val eyes = if (dark) blue else Color.WHITE
        val edge = if (dark) 0x99203769.toInt() else 0xEDFFFFFF.toInt()
        val saved = canvas.save()
        canvas.translate(width / 2f, height / 2f)
        canvas.scale(scale, scale)
        canvas.translate(-40f, -40f + pose.translateY * .42f)
        if (tiltDeg != 0f) canvas.rotate(tiltDeg, 40f, 52f)
        canvas.scale(1f + (pose.scaleX - 1f) * .53f, 1f + (pose.scaleY - 1f) * .53f, 40f, 73f)
        canvas.save()
        canvas.rotate(pose.antennaRotation, 43f, 25f)
        paint.style = Paint.Style.FILL
        paint.color = edge
        paint.strokeWidth = 6.8f
        canvas.drawLine(43f, 27f, 43f, 13f, paint)
        canvas.drawCircle(43f, 12f, 6.6f, paint)
        paint.color = fill
        paint.strokeWidth = 3.8f
        canvas.drawLine(43f, 27f, 43f, 13f, paint)
        paint.color = ThetaMascotBulb.toArgb()
        canvas.drawCircle(43f, 12f, 5f, paint)
        canvas.restore()
        // A narrow contour follows the silhouette for contrast over arbitrary wallpaper.
        paint.style = Paint.Style.STROKE
        paint.strokeWidth = 3.4f
        paint.color = edge
        canvas.drawPath(body, paint)
        paint.style = Paint.Style.FILL
        paint.color = fill
        canvas.drawPath(body, paint)
        paint.color = eyes
        val half = 7.5f * pose.eyeScaleY
        canvas.drawRoundRect(32.5f, 44f - half, 39.5f, 44f + half, 3.5f, 3.5f, paint)
        canvas.drawRoundRect(48.5f, 43f - half, 55.5f, 43f + half, 3.5f, 3.5f, paint)
        canvas.restoreToCount(saved)
    }
}
