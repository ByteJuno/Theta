package io.github.bytejuno.thetacore.overlay

import android.animation.ValueAnimator
import android.content.Context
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
import android.view.animation.LinearInterpolator

/**
 * Full-screen touch-through ambient edge glow following the display's physical corner radii,
 * signaling active automated screen control without intercepting touches.
 */
internal class OverlayGlowWindow(private val context: Context) {
    private var host: OverlayWindowHost? = null
    private var view: OverlayGlowView? = null

    fun render(visible: Boolean) {
        if (!visible) {
            remove()
            return
        }
        val resolved = resolveOverlayHost(context)
        if (view != null && host?.windowType == resolved.windowType) return
        remove()
        try {
            val created = OverlayGlowView(resolved.context)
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
        } catch (error: RuntimeException) {
            android.util.Log.w("ThetaOverlay", "Ambient glow unavailable: ${error.javaClass.simpleName}")
            remove()
        }
    }

    fun remove() {
        val current = view ?: return
        val manager = host?.manager
        view = null
        host = null
        try {
            manager?.removeViewImmediate(current)
        } catch (error: RuntimeException) {
            android.util.Log.w("ThetaOverlay", "Ambient glow already detached: ${error.javaClass.simpleName}")
        }
    }
}

internal class OverlayGlowView(context: Context) : View(context) {
    init {
        importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
    }

    private val colors = intArrayOf(
        Color.rgb(122, 184, 255), // soft sky blue
        Color.rgb(181, 156, 255), // lavender
        Color.rgb(255, 158, 199), // soft rose
        Color.rgb(255, 201, 138), // warm apricot
        Color.rgb(122, 184, 255), // seamless wrap
    )
    private val shaderMatrix = Matrix()
    private var shader: SweepGradient? = null
    private var angle = 0f
    private var animator: ValueAnimator? = null

    private val haloPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = context.dp(14).toFloat()
        alpha = 68
    }
    private val corePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = context.dp(3).toFloat()
        alpha = 215
    }
    private val haloPath = Path()
    private val corePath = Path()
    private val rect = RectF()
    private val radii = FloatArray(8)

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        alpha = 0f
        animate().alpha(1f).setDuration(240L).start()
        animator?.cancel()
        animator = ValueAnimator.ofFloat(0f, 360f).apply {
            duration = 4500L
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

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        if (w <= 0 || h <= 0) return
        shader = SweepGradient(w / 2f, h / 2f, colors, null)
        haloPaint.shader = shader
        corePaint.shader = shader
        val corners = screenCornerRadii()
        buildInsetPath(haloPath, w, h, haloPaint.strokeWidth / 2f, corners)
        buildInsetPath(corePath, w, h, corePaint.strokeWidth / 2f, corners)
    }

    override fun onDraw(canvas: Canvas) {
        val currentShader = shader ?: return
        shaderMatrix.setRotate(angle, width / 2f, height / 2f)
        currentShader.setLocalMatrix(shaderMatrix)
        canvas.drawPath(haloPath, haloPaint)
        canvas.drawPath(corePath, corePaint)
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
