package io.github.bytejuno.thetacore.overlay

import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.SweepGradient
import android.view.View
import android.view.animation.LinearInterpolator
import androidx.compose.animation.core.FloatSpringSpec
import kotlin.math.abs
import kotlin.math.roundToInt

// Use the same spring for the window position and its changing outline. Android owns
// the frame clock and animation scale, including the system's reduce-motion setting.
private val expansionSpring = FloatSpringSpec(dampingRatio = 0.88f, stiffness = 420f, visibilityThreshold = 0.002f)
private val settleNanos = expansionSpring.getDurationNanos(0f, 1f, 0f)
internal fun capsuleSpring() = ValueAnimator.ofFloat(0f, 1f).apply {
    duration = settleNanos / 1_000_000
    setInterpolator { t ->
        if (t >= 1f) 1f else expansionSpring.getValueFromNanos((settleNanos * t).toLong(), 0f, 1f, 0f).coerceIn(0f, 1f)
    }
}

/** Rotating sweep-gradient halo indicator inspired by Eta's PhaseIndicator. */
internal class PhaseIndicatorView(context: Context) : View(context) {
    private var accentColor = Color.rgb(37, 84, 199)
    private var spinning = true
    private var angle = 0f
    private var animator: ValueAnimator? = null

    private val matrix = Matrix()
    private val arcRect = RectF()
    private val bgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val arcPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
    }
    private val dotPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val ringPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }

    fun configure(accent: Int, active: Boolean) {
        if (accentColor == accent && spinning == active) return
        accentColor = accent
        spinning = active
        updateShader()
        updateAnimator()
        invalidate()
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        updateAnimator()
    }

    override fun onDetachedFromWindow() {
        animator?.cancel()
        animator = null
        super.onDetachedFromWindow()
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        updateShader()
    }

    private fun updateShader() {
        val size = minOf(width, height).toFloat()
        if (size <= 0f) return
        val r = size / 2f
        val stroke = r * 0.34f
        arcPaint.strokeWidth = stroke
        ringPaint.strokeWidth = stroke
        ringPaint.color = accentColor
        bgPaint.color = Color.argb(42, Color.red(accentColor), Color.green(accentColor), Color.blue(accentColor))
        dotPaint.color = accentColor
        arcRect.set(stroke / 2f, stroke / 2f, size - stroke / 2f, size - stroke / 2f)
        arcPaint.shader = SweepGradient(r, r, intArrayOf(Color.TRANSPARENT, accentColor), null)
    }

    private fun updateAnimator() {
        if (!isAttachedToWindow || !spinning || !ValueAnimator.areAnimatorsEnabled()) {
            animator?.cancel()
            animator = null
            return
        }
        if (animator?.isRunning == true) return
        animator = ValueAnimator.ofFloat(0f, 360f).apply {
            duration = 1100L
            repeatCount = ValueAnimator.INFINITE
            interpolator = LinearInterpolator()
            addUpdateListener {
                angle = it.animatedValue as Float
                val phase = (it.currentPlayTime % 1800L) / 900f
                dotPaint.alpha = 255 - (115 * abs(phase - 1f)).roundToInt()
                invalidate()
            }
            start()
        }
    }

    override fun onDraw(canvas: Canvas) {
        val r = minOf(width, height) / 2f
        if (r <= 0f) return
        if (!spinning) {
            canvas.drawCircle(r, r, r * 0.72f, ringPaint)
            return
        }
        canvas.drawCircle(r, r, r, bgPaint)
        arcPaint.shader?.let { s ->
            matrix.setRotate(angle, r, r)
            s.setLocalMatrix(matrix)
        }
        canvas.drawArc(arcRect, 0f, 300f, false, arcPaint)
        canvas.drawCircle(r, r, r * 0.26f, dotPaint)
    }
}
