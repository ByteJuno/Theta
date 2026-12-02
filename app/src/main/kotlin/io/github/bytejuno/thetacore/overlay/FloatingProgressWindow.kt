package io.github.bytejuno.thetacore.overlay

import android.animation.ObjectAnimator
import android.animation.ValueAnimator
import android.content.Context
import android.content.res.Configuration
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.view.*
import android.widget.Button
import android.widget.LinearLayout
import android.widget.TextView
import io.github.bytejuno.thetacore.R
import io.github.bytejuno.thetacore.chat.localizedToolTitle
import io.github.bytejuno.thetacore.sdk.TaskPhase
import kotlin.math.abs
import kotlin.math.roundToInt

internal data class FloatingPosition(val x: Int, val y: Int)
internal fun floatingPosition(
    x: Int,
    y: Int,
    availableWidth: Int,
    availableHeight: Int,
    width: Int,
    height: Int,
    snap: Boolean,
    edgeMargin: Int = 0,
): FloatingPosition {
    val maxOffset = ((availableWidth - width) / 2 - edgeMargin).coerceAtLeast(0)
    val maxY = (availableHeight - height).coerceAtLeast(0)
    val nextX = if (snap) {
        when {
            maxOffset == 0 -> 0
            x <= -maxOffset / 2 -> -maxOffset
            x >= maxOffset / 2 -> maxOffset
            else -> 0
        }
    } else {
        x.coerceIn(-maxOffset, maxOffset)
    }
    return FloatingPosition(nextX, y.coerceIn(0, maxY))
}

/** A bounded native window avoids giving an overlay its own Activity or Compose lifecycle. */
internal class FloatingProgressWindow(private val context: Context, private val stop: (FloatingTask) -> Unit,
    private val open: () -> Unit, private val onWindowLost: () -> Unit = {}) {
    private val manager = context.getSystemService(WindowManager::class.java)
    private var view: FloatingProgressView? = null
    private var configuration: Configuration? = null
    internal val params = WindowManager.LayoutParams(WindowManager.LayoutParams.WRAP_CONTENT,
        WindowManager.LayoutParams.WRAP_CONTENT, WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
        WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL,
        PixelFormat.TRANSLUCENT).apply {
        // Centered right below the status bar, matching system capsule / Eta overlay placement.
        gravity = Gravity.TOP or Gravity.CENTER_HORIZONTAL
        x = 0
        y = context.dp(6)
        setTitle(context.getString(R.string.floating_progress_title))
    }

    fun render(task: FloatingTask?): Boolean {
        if (task == null) { remove(); return false }
        try {
            if (configuration != context.resources.configuration) remove()
            val current = view ?: FloatingProgressView(context, stop, open).also { created ->
                created.drag = { dx, dy, snap -> move(dx, dy, snap) }
                created.addOnLayoutChangeListener { _, _, _, _, _, _, _, _, _ -> move(0, 0, false) }
                created.bind(task)
                configuration = Configuration(context.resources.configuration)
                manager.addView(created, params)
                view = created
            }
            current.bind(task)
        } catch (error: RuntimeException) {
            android.util.Log.w("ThetaOverlay", "Overlay unavailable: ${error.javaClass.simpleName}")
            remove() // Notification progress continues even if permission was revoked mid-update.
        }
        return view != null
    }

    private fun remove() {
        val previous = view ?: return
        view = null
        try { manager.removeViewImmediate(previous) }
        catch (error: RuntimeException) { android.util.Log.w("ThetaOverlay", "Overlay already detached: ${error.javaClass.simpleName}") }
    }

    private fun move(dx: Int, dy: Int, snap: Boolean) {
        val current = view ?: return
        val metrics = manager.currentWindowMetrics
        val insets = metrics.windowInsets.getInsetsIgnoringVisibility(WindowInsets.Type.systemBars() or WindowInsets.Type.displayCutout())
        val next = floatingPosition(
            x = params.x + dx,
            y = params.y + dy,
            availableWidth = metrics.bounds.width() - insets.left - insets.right,
            availableHeight = metrics.bounds.height() - insets.top - insets.bottom,
            width = current.width,
            height = current.height,
            snap = snap,
            edgeMargin = context.dp(12),
        )
        if (params.x == next.x && params.y == next.y) return
        params.x = next.x; params.y = next.y
        try { manager.updateViewLayout(current, params) }
        catch (_: RuntimeException) { remove(); onWindowLost() }
    }
}

internal fun Context.dp(value: Int) = (value * resources.displayMetrics.density).roundToInt()

internal class FloatingProgressView(context: Context, stop: (FloatingTask) -> Unit, open: () -> Unit) : LinearLayout(context) {
    private val indicator = View(context)
    internal val status = TextView(context)
    internal val stopButton = Button(context)
    private var pulse: ObjectAnimator? = null
    private var task: FloatingTask? = null
    var drag: (Int, Int, Boolean) -> Unit = { _, _, _ -> }
    private var downX = 0f; private var downY = 0f
    private var lastX = 0f; private var lastY = 0f
    private var dragging = false
    private val slop = ViewConfiguration.get(context).scaledTouchSlop
    private val dark = resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK == Configuration.UI_MODE_NIGHT_YES

    init {
        orientation = HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        setPadding(context.dp(12), context.dp(4), context.dp(6), context.dp(4))
        elevation = context.dp(10).toFloat()
        addView(indicator, LayoutParams(context.dp(9), context.dp(9)).apply {
            marginEnd = context.dp(8)
        })
        status.apply {
            textSize = 13.5f
            typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
            minWidth = context.dp(48)
            minHeight = context.dp(48)
            gravity = Gravity.CENTER_VERTICAL
            setPadding(context.dp(2), context.dp(4), context.dp(10), context.dp(4))
            isClickable = true
            isFocusable = true
            accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
            setOnClickListener { open() }
            setOnTouchListener { _, event ->
                when (event.actionMasked) {
                    MotionEvent.ACTION_DOWN -> { downX = event.rawX; lastX = downX; downY = event.rawY; lastY = downY; dragging = false; true }
                    MotionEvent.ACTION_MOVE -> {
                        if (abs(event.rawX - downX) > slop || abs(event.rawY - downY) > slop) dragging = true
                        if (dragging) drag((event.rawX - lastX).roundToInt(), (event.rawY - lastY).roundToInt(), false)
                        lastX = event.rawX; lastY = event.rawY
                        true
                    }
                    MotionEvent.ACTION_UP -> { if (dragging) drag(0, 0, true) else performClick(); true }
                    MotionEvent.ACTION_CANCEL -> { if (dragging) drag(0, 0, true); true }
                    else -> false
                }
            }
        }
        addView(status, LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT, 1f))
        stopButton.apply {
            text = context.getString(R.string.floating_progress_stop)
            textSize = 13f
            typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
            isAllCaps = false
            minHeight = context.dp(48); minimumHeight = context.dp(48)
            minWidth = context.dp(56); minimumWidth = context.dp(56)
            setPadding(context.dp(14), context.dp(6), context.dp(14), context.dp(6))
            setTextColor(if (dark) Color.rgb(255, 180, 171) else Color.rgb(197, 34, 31))
            background = GradientDrawable().apply {
                setColor(if (dark) Color.rgb(92, 36, 34) else Color.rgb(252, 232, 230))
                cornerRadius = context.dp(24).toFloat()
            }
            setOnClickListener { task?.let(stop) }
        }
        addView(stopButton, LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT))
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        updatePulse()
    }

    override fun onDetachedFromWindow() {
        pulse?.cancel()
        pulse = null
        super.onDetachedFromWindow()
    }

    private fun updatePulse() {
        val active = isAttachedToWindow && task?.needsAttention != true
        if (!active) {
            pulse?.cancel()
            pulse = null
            indicator.alpha = 1f
            return
        }
        if (pulse?.isRunning == true) return
        pulse = ObjectAnimator.ofFloat(indicator, View.ALPHA, 1f, 0.38f).apply {
            duration = 850L
            repeatCount = ValueAnimator.INFINITE
            repeatMode = ValueAnimator.REVERSE
            start()
        }
    }

    fun bind(value: FloatingTask) {
        if (task?.taskId != value.taskId) {
            // Retire a press or posted click admitted for the previous task before rebinding.
            stopButton.cancelPendingInputEvents()
            stopButton.isPressed = false
        }
        task = value
        val text = when (value.phase) {
            TaskPhase.TOOL -> localizedToolTitle(context, value.toolName, value.builtinToolKey)
                .ifBlank { context.getString(R.string.floating_progress_model) }
            TaskPhase.APPROVAL -> context.getString(R.string.floating_progress_approval)
            TaskPhase.RECOVERY -> context.getString(R.string.floating_progress_recovery)
            else -> context.getString(R.string.floating_progress_model)
        }
        if (status.text != text) status.text = text
        status.contentDescription = context.getString(R.string.floating_progress_open, text)
        status.setTextColor(if (dark) Color.rgb(237, 237, 244) else Color.rgb(24, 27, 36))
        indicator.background = GradientDrawable().apply {
            shape = GradientDrawable.OVAL
            setColor(
                when {
                    value.needsAttention && dark -> Color.rgb(255, 209, 128)
                    value.needsAttention -> Color.rgb(217, 119, 6)
                    dark -> Color.rgb(126, 166, 255)
                    else -> Color.rgb(37, 84, 199)
                }
            )
        }
        background = GradientDrawable().apply {
            setColor(if (dark) Color.argb(246, 36, 38, 46) else Color.argb(246, 248, 249, 253))
            cornerRadius = context.dp(28).toFloat()
            if (value.needsAttention) {
                setStroke(context.dp(2), if (dark) Color.rgb(255, 209, 128) else Color.rgb(180, 105, 0))
            } else {
                setStroke(context.dp(1).coerceAtLeast(1), if (dark) Color.argb(40, 255, 255, 255) else Color.argb(26, 20, 26, 42))
            }
        }
        updatePulse()
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val screen = resources.configuration.screenWidthDp.takeIf { it > 0 }?.let(context::dp)
            ?: resources.displayMetrics.widthPixels
        val mode = MeasureSpec.getMode(widthMeasureSpec)
        val limit = if (mode == MeasureSpec.UNSPECIFIED) screen else minOf(screen, MeasureSpec.getSize(widthMeasureSpec))
        val spec = if (mode == MeasureSpec.EXACTLY) {
            MeasureSpec.makeMeasureSpec(minOf(context.dp(320), limit).coerceAtLeast(1), MeasureSpec.EXACTLY)
        } else {
            val maxWidth = minOf(context.dp(264), (limit - context.dp(24)).coerceAtLeast(minOf(limit, context.dp(200)))).coerceAtLeast(1)
            MeasureSpec.makeMeasureSpec(maxWidth, MeasureSpec.AT_MOST)
        }
        super.onMeasure(spec, heightMeasureSpec)
    }
}
