package io.github.bytejuno.thetacore.overlay

import android.animation.Animator
import android.animation.AnimatorListenerAdapter
import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.PixelFormat
import android.graphics.RectF
import android.os.Handler
import android.os.Looper
import android.view.Gravity
import android.view.View
import android.view.WindowInsets
import android.view.WindowManager
import android.view.animation.PathInterpolator
import io.github.bytejuno.thetacore.R
import kotlin.math.min

internal enum class TaskMinimizeTarget {
    NONE,
    FLOATING_WINDOW,
    LIVE_CAPSULE,
}

internal fun resolveTaskMinimizeTarget(
    hasRunningTask: Boolean,
    floatingEnabled: Boolean,
    hasOverlayPermission: Boolean,
    liveUpdateActive: Boolean,
    screenControlTask: Boolean,
): TaskMinimizeTarget {
    if (!hasRunningTask || !hasOverlayPermission) return TaskMinimizeTarget.NONE
    return when {
        liveUpdateActive && !screenControlTask -> TaskMinimizeTarget.LIVE_CAPSULE
        floatingEnabled -> TaskMinimizeTarget.FLOATING_WINDOW
        liveUpdateActive -> TaskMinimizeTarget.LIVE_CAPSULE
        else -> TaskMinimizeTarget.NONE
    }
}

/**
 * Brief, non-touchable GPU morph animation played when leaving Theta while a task is running.
 * Visually collapses a frosted card upward into either the system Live Capsule (流体云) slot
 * or the FloatingProgressWindow target coordinates, then detaches itself cleanly.
 */
internal class TaskMinimizeTransitionWindow(private val context: Context) {
    private val main = Handler(Looper.getMainLooper())
    private var host: OverlayWindowHost? = null
    private var view: MinimizeMorphView? = null
    private var animator: ValueAnimator? = null
    private val failsafe = Runnable { cancel() }

    val isPlaying: Boolean get() = view != null

    fun play(
        target: TaskMinimizeTarget,
        floatingOffsetX: Int = 0,
        floatingY: Int = context.dp(6),
    ): Boolean {
        cancel()
        if (target == TaskMinimizeTarget.NONE || !ValueAnimator.areAnimatorsEnabled()) return false
        return try {
            val resolved = resolveOverlayHost(context)
            val metrics = resolved.manager.currentWindowMetrics
            val bounds = metrics.bounds
            val width = bounds.width()
            val height = bounds.height()
            if (width <= 0 || height <= 0) return false
            val insets = metrics.windowInsets.getInsetsIgnoringVisibility(
                WindowInsets.Type.statusBars() or WindowInsets.Type.displayCutout(),
            )
            val statusTop = insets.top.coerceAtLeast(context.dp(24))
            val palette = resolveOverlayThemePalette(resolved.context)
            val density = resolved.context.resources.displayMetrics.density
            val startWidth = width * 0.86f
            val startHeight = height * 0.54f
            val startLeft = (width - startWidth) / 2f
            val startTop = height * 0.24f
            val startRect = RectF(startLeft, startTop, startLeft + startWidth, startTop + startHeight)

            val endRect = when (target) {
                TaskMinimizeTarget.LIVE_CAPSULE -> {
                    val pillW = min(width * 0.34f, 128f * density)
                    val pillH = 28f * density
                    val left = (width - pillW) / 2f
                    val top = ((statusTop - pillH) / 2f).coerceAtLeast(6f * density)
                    RectF(left, top, left + pillW, top + pillH)
                }
                TaskMinimizeTarget.FLOATING_WINDOW -> {
                    val pillW = min(width - 24f * density, 224f * density)
                    val pillH = 44f * density
                    val centerX = (width / 2f + floatingOffsetX).coerceIn(pillW / 2f + 12f * density, width - pillW / 2f - 12f * density)
                    val top = (statusTop + floatingY).toFloat().coerceIn(8f * density, (height - pillH - 12f * density).coerceAtLeast(8f * density))
                    RectF(centerX - pillW / 2f, top, centerX + pillW / 2f, top + pillH)
                }
                TaskMinimizeTarget.NONE -> return false
            }

            val morphView = MinimizeMorphView(resolved.context, palette, startRect, endRect, startCornerPx = 30f * density)
            val params = WindowManager.LayoutParams(
                WindowManager.LayoutParams.MATCH_PARENT,
                WindowManager.LayoutParams.MATCH_PARENT,
                resolved.windowType,
                WindowManager.LayoutParams.FLAG_HARDWARE_ACCELERATED or
                    WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                    WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or
                    WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
                    WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
                PixelFormat.TRANSLUCENT,
            ).apply {
                gravity = Gravity.TOP or Gravity.START
                windowAnimations = 0
                setTitle(context.getString(R.string.floating_progress_title))
            }
            resolved.manager.addView(morphView, params)
            host = resolved
            view = morphView
            main.postDelayed(failsafe, FAILSAFE_MS)
            animator = ValueAnimator.ofFloat(0f, 1f).apply {
                duration = DURATION_MS
                interpolator = PathInterpolator(0.22f, 1.0f, 0.36f, 1.0f)
                addUpdateListener { anim ->
                    morphView.updateProgress(anim.animatedValue as Float)
                }
                addListener(object : AnimatorListenerAdapter() {
                    override fun onAnimationEnd(animation: Animator) = detach()
                    override fun onAnimationCancel(animation: Animator) = detach()
                })
                start()
            }
            true
        } catch (_: RuntimeException) {
            detach()
            false
        }
    }

    fun cancel() {
        main.removeCallbacks(failsafe)
        val running = animator
        animator = null
        running?.cancel()
        detach()
    }

    private fun detach() {
        main.removeCallbacks(failsafe)
        animator = null
        val previous = view ?: return
        val manager = host?.manager
        view = null
        host = null
        runCatching { manager?.removeViewImmediate(previous) }
    }

    private companion object {
        const val DURATION_MS = 320L
        const val FAILSAFE_MS = 500L
    }
}

private class MinimizeMorphView(
    context: Context,
    private val palette: OverlayThemePalette,
    private val startRect: RectF,
    private val endRect: RectF,
    private val startCornerPx: Float,
) : View(context) {
    private val density = context.resources.displayMetrics.density
    private val currentRect = RectF(startRect)
    private val haloRect = RectF()
    private var progress = 0f

    private val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val haloPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
    private val borderPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 1.4f * density
    }
    private val dotPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }

    fun updateProgress(value: Float) {
        progress = value.coerceIn(0f, 1f)
        invalidate()
    }

    override fun onDraw(canvas: Canvas) {
        val t = progress
        // Ramp in crisply, glide upward, then cross-dissolve into the docked target.
        val alpha = when {
            t < 0.12f -> (t / 0.12f) * 0.92f
            t > 0.72f -> ((1f - t) / 0.28f).coerceAtLeast(0f) * 0.92f
            else -> 0.92f
        }
        if (alpha <= 0.01f) return

        currentRect.set(
            lerp(startRect.left, endRect.left, t),
            lerp(startRect.top, endRect.top, t),
            lerp(startRect.right, endRect.right, t),
            lerp(startRect.bottom, endRect.bottom, t),
        )
        val endCorner = min(currentRect.width(), currentRect.height()) / 2f
        val corner = lerp(startCornerPx, endCorner, t)

        // Subtle outer theme-tinted glow halo that tightens as the card docks into the capsule.
        val haloSpread = lerp(10f * density, 3f * density, t)
        haloRect.set(
            currentRect.left - haloSpread * 0.5f,
            currentRect.top - haloSpread * 0.5f,
            currentRect.right + haloSpread * 0.5f,
            currentRect.bottom + haloSpread * 0.5f,
        )
        haloPaint.strokeWidth = haloSpread
        haloPaint.color = OverlayThemePalette.withAlpha(palette.primary, (alpha * (0.16f + 0.14f * t) * 255f).toInt())
        canvas.drawRoundRect(haloRect, corner + haloSpread * 0.4f, corner + haloSpread * 0.4f, haloPaint)

        // Main frosted card surface.
        fillPaint.color = OverlayThemePalette.withAlpha(palette.surface, (alpha * 242f).toInt())
        canvas.drawRoundRect(currentRect, corner, corner, fillPaint)

        // Accent rim border.
        borderPaint.color = OverlayThemePalette.withAlpha(palette.primary, (alpha * (0.35f + 0.45f * t) * 255f).toInt())
        canvas.drawRoundRect(currentRect, corner, corner, borderPaint)

        // Running pulse dot emerging smoothly as the card collapses into a pill.
        if (t > 0.25f) {
            val dotAlpha = ((t - 0.25f) / 0.35f).coerceIn(0f, 1f) * alpha
            val radius = (4.5f * density).coerceAtMost(currentRect.height() * 0.22f)
            val cx = currentRect.left + currentRect.height() * 0.55f
            val cy = currentRect.centerY()
            dotPaint.color = OverlayThemePalette.withAlpha(palette.primary, (dotAlpha * 255f).toInt())
            canvas.drawCircle(cx, cy, radius, dotPaint)
        }
    }

    private fun lerp(a: Float, b: Float, t: Float): Float = a + (b - a) * t
}
