package io.github.bytejuno.thetacore.overlay

import android.animation.Animator
import android.animation.AnimatorListenerAdapter
import android.animation.ValueAnimator
import android.content.Context
import android.graphics.BlurMaskFilter
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PixelFormat
import android.graphics.RectF
import android.graphics.SweepGradient
import android.hardware.display.DisplayManager
import android.view.Display
import android.view.Gravity
import android.view.RoundedCorner
import android.view.View
import android.view.WindowManager
import android.view.animation.DecelerateInterpolator
import android.view.animation.LinearInterpolator
import androidx.core.graphics.ColorUtils

/**
 * Full-screen touch-through ambient edge glow following the display's physical corner radii,
 * signaling active automated screen control without intercepting touches.
 */
internal class OverlayGlowWindow(private val context: Context) {
    private var host: OverlayWindowHost? = null
    private var view: OverlayGlowView? = null
    private var fadingOut = false
    private var attention = false

    fun render(visible: Boolean, attentionMode: Boolean = false, restoring: Boolean = false) {
        attention = attentionMode
        if (!visible) {
            fadeOutAndRemove()
            return
        }
        val resolved = resolveOverlayHost(context)
        val existing = view
        if (existing != null && host?.windowType == resolved.windowType) {
            if (fadingOut) {
                fadingOut = false
                existing.fadeIn()
            }
            existing.applyPalette(resolveOverlayThemePalette(resolved.context), attention)
            return
        }
        removeImmediate()
        try {
            val palette = resolveOverlayThemePalette(resolved.context)
            val created = OverlayGlowView(resolved.context, palette, attention, restoring)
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
                x = 0
                y = 0
                windowAnimations = 0
                setFitInsetsTypes(0)
                layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS
                if (resolved.windowType == WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY &&
                    android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.S
                ) {
                    val maxOpacity = resolved.context.getSystemService(android.hardware.input.InputManager::class.java)
                        ?.maximumObscuringOpacityForTouch ?: 0.8f
                    alpha = maxOpacity.coerceAtMost(0.8f)
                }
            }
            resolved.manager.addView(created, params)
            host = resolved
            view = created
            fadingOut = false
        } catch (error: RuntimeException) {
            android.util.Log.w("ThetaOverlay", "Ambient glow unavailable: ${error.javaClass.simpleName}")
            removeImmediate()
        }
    }

    fun refreshTheme() {
        val current = view ?: return
        val resolved = host ?: return
        current.applyPalette(resolveOverlayThemePalette(resolved.context), attention)
    }

    private fun fadeOutAndRemove() {
        val current = view ?: return
        if (fadingOut) return
        if (!ValueAnimator.areAnimatorsEnabled() || !current.isAttachedToWindow) {
            removeImmediate()
            return
        }
        fadingOut = true
        current.fadeOut {
            if (view === current && fadingOut) removeImmediate()
        }
    }

    fun remove() = removeImmediate()

    private fun removeImmediate() {
        val current = view ?: return
        val manager = host?.manager
        view = null
        host = null
        fadingOut = false
        current.animate().cancel()
        try {
            manager?.removeViewImmediate(current)
        } catch (error: RuntimeException) {
            android.util.Log.w("ThetaOverlay", "Ambient glow already detached: ${error.javaClass.simpleName}")
        }
    }
}

internal class OverlayGlowView(
    context: Context,
    initialPalette: OverlayThemePalette,
    initialAttention: Boolean,
    private val restoring: Boolean = false,
) : View(context) {
    init {
        importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
    }

    private var palette = initialPalette
    private var attention = initialAttention
    private var colors = buildSweepColors(initialPalette)
    private val shaderMatrix = Matrix()
    private var shader: SweepGradient? = null
    private var angle = 0f
    private var animator: ValueAnimator? = null
    private val density = context.resources.displayMetrics.density

    private val haloPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = context.dp(12).toFloat()
        alpha = 82
        maskFilter = runCatching {
            BlurMaskFilter(context.dp(12).toFloat(), BlurMaskFilter.Blur.NORMAL)
        }.getOrNull()
    }
    private val corePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 3f * density
        alpha = 215
    }
    private val edgePath = Path()
    private val rect = RectF()
    private val radii = FloatArray(8)

    private fun buildSweepColors(p: OverlayThemePalette): IntArray {
        val primary = p.primary
        val cool = ColorUtils.blendARGB(primary, Color.rgb(138, 180, 255), 0.45f)
        val violet = ColorUtils.blendARGB(primary, Color.rgb(184, 156, 255), 0.55f)
        val warm = ColorUtils.blendARGB(primary, Color.rgb(255, 196, 148), 0.52f)
        return intArrayOf(cool, violet, warm, primary, cool)
    }

    fun applyPalette(next: OverlayThemePalette, nextAttention: Boolean) {
        if (palette == next && attention == nextAttention) return
        palette = next
        attention = nextAttention
        colors = buildSweepColors(next)
        if (width > 0 && height > 0) rebuildShader(width, height)
        if (attention) {
            animator?.cancel()
            animator = null
        } else if (isAttachedToWindow && animator == null) {
            startRotation()
        }
        invalidate()
    }

    fun fadeIn() {
        animate().cancel()
        if (!ValueAnimator.areAnimatorsEnabled()) {
            alpha = 1f
            return
        }
        animate().alpha(1f).setDuration(420L).setInterpolator(DecelerateInterpolator()).start()
    }

    fun fadeOut(onEnd: () -> Unit) {
        animate().cancel()
        animate().alpha(0f).setDuration(220L).setListener(object : AnimatorListenerAdapter() {
            private var cancelled = false
            override fun onAnimationCancel(animation: Animator) { cancelled = true }
            override fun onAnimationEnd(animation: Animator) {
                animate().setListener(null)
                if (!cancelled) onEnd()
            }
        }).start()
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        if (!restoring) {
            alpha = 0f
            fadeIn()
        }
        if (!attention) startRotation()
    }

    private fun startRotation() {
        animator?.cancel()
        if (!ValueAnimator.areAnimatorsEnabled()) return
        // Continue along the same edge after a capture recreates the window.
        val startAngle = android.os.SystemClock.uptimeMillis() % 4800L * (360f / 4800f)
        animator = ValueAnimator.ofFloat(startAngle, startAngle + 360f).apply {
            duration = 4800L
            repeatCount = ValueAnimator.INFINITE
            interpolator = LinearInterpolator()
            addUpdateListener {
                angle = it.animatedValue as Float
                invalidate()
            }
            start()
        }
    }

    override fun onDetachedFromWindow() {
        animate().cancel()
        animator?.cancel()
        animator = null
        super.onDetachedFromWindow()
    }

    private fun rebuildShader(w: Int, h: Int) {
        if (attention) {
            shader = null
            haloPaint.shader = null
            corePaint.shader = null
            haloPaint.color = OverlayThemePalette.withAlpha(palette.warning, 92)
            corePaint.color = OverlayThemePalette.withAlpha(palette.warning, 220)
        } else {
            val sweep = SweepGradient(w / 2f, h / 2f, colors, null)
            shader = sweep
            haloPaint.shader = sweep
            corePaint.shader = sweep
        }
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        if (w <= 0 || h <= 0) return
        rebuildShader(w, h)
        val corners = screenCornerRadii()
        buildInsetPath(edgePath, w, h, 1.5f * density, corners)
    }

    override fun onDraw(canvas: Canvas) {
        val currentShader = shader
        if (currentShader != null && !attention) {
            shaderMatrix.setRotate(angle, width / 2f, height / 2f)
            currentShader.setLocalMatrix(shaderMatrix)
        }
        canvas.drawPath(edgePath, haloPaint)
        canvas.drawPath(edgePath, corePaint)
    }

    private fun buildInsetPath(target: Path, w: Int, h: Int, inset: Float, corners: FloatArray) {
        target.reset()
        rect.set(inset, inset, w - inset, h - inset)
        for (i in 0 until 4) {
            val r = (corners[i] - inset).coerceAtLeast(0f)
            radii[i * 2] = r
            radii[i * 2 + 1] = r
        }
        target.addRoundRect(rect, radii, Path.Direction.CW)
    }

    private fun screenCornerRadii(): FloatArray {
        val display = (context.getSystemService(Context.DISPLAY_SERVICE) as? DisplayManager)
            ?.getDisplay(Display.DEFAULT_DISPLAY)
        val fallback = context.dp(28).toFloat()
        fun radius(pos: Int): Float =
            display?.getRoundedCorner(pos)?.radius?.takeIf { it > 0 }?.toFloat() ?: fallback
        return floatArrayOf(
            radius(RoundedCorner.POSITION_TOP_LEFT),
            radius(RoundedCorner.POSITION_TOP_RIGHT),
            radius(RoundedCorner.POSITION_BOTTOM_RIGHT),
            radius(RoundedCorner.POSITION_BOTTOM_LEFT),
        )
    }
}
