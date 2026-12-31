package io.github.bytejuno.thetacore.overlay

import android.animation.ValueAnimator
import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RadialGradient
import android.graphics.Shader
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.view.Gravity
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.ViewConfiguration
import android.view.animation.OvershootInterpolator
import android.widget.FrameLayout
import android.widget.ImageButton
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import androidx.core.graphics.ColorUtils
import io.github.bytejuno.thetacore.R
import kotlin.math.*

internal enum class BallCommand(val title: Int, val icon: Int) {
    NEW(R.string.ball_new, R.drawable.ic_chat_new),
    CAPTURE(R.string.ball_shot, R.drawable.ic_chat_camera),
    ASK(R.string.ball_ask, R.drawable.ic_chat_edit),
    WORKFLOW(R.string.ball_pinned, R.drawable.ic_settings_automation),
    SWITCH(R.string.ball_switch, R.drawable.ic_session_groups),
    STOP(R.string.ball_stop, R.drawable.ic_chat_stop),
    LATER(R.string.ball_later, R.drawable.ic_ball_moon),
    SETTINGS(R.string.ball_prefs, R.drawable.ic_drawer_settings),
}

/** Coordinates are local to the small arc window. The origin stays on the original ball. */
internal class BallArc(
    val left: Boolean, val count: Int, val radius: Float, val centerX: Float, val centerY: Float,
) {
    private val direction = if (left) 1f else -1f
    private val span = min(2.84f, (count - 1) * 65f / radiusDp(count))
    private val step = span / (count - 1)
    fun angle(index: Int) = step * index - span / 2
    fun x(index: Int, distance: Float = radius) = centerX + direction * distance * cos(angle(index))
    fun y(index: Int, distance: Float = radius) = centerY + distance * sin(angle(index))
    fun position(x: Float, y: Float) = (atan2(y - centerY, (x - centerX) * direction) + span / 2) / step
    fun picked(x: Float, y: Float, last: Int = -1): Int {
        val dx = (x - centerX) * direction
        val dy = y - centerY
        val distance = hypot(dx, dy)
        if (distance < radius * .50f || distance > radius * 1.74f || dx < 0) return -1
        val relative = position(x, y)
        if (relative < -.5f || relative > count - .5f) return -1
        return if (last >= 0 && abs(relative - last) < .58f) last else relative.roundToInt().coerceIn(0, count - 1)
    }

    companion object {
        fun radiusDp(count: Int) = maxOf(112, 23 * (count - 1))
    }
}

/** Keeps the original pointer stream alive on the ball. A second gesture can start anywhere on this arc. */
internal class QuickBallWheel(
    context: Context,
    private val palette: OverlayThemePalette,
    val commands: List<BallCommand>,
    left: Boolean,
    widthPx: Int,
    heightPx: Int,
    ballX: Int,
    ballY: Int,
    private val finish: (BallCommand?) -> Unit,
) : FrameLayout(context) {
    private val radius = context.dp(BallArc.radiusDp(commands.size))
    private val extent = radius + context.dp(80)
    val listMode = resources.configuration.fontScale > 1.2f || heightPx < extent * 2 ||
        min(ballY, heightPx - ballY) < extent - context.dp(12) || widthPx < extent + context.dp(78)
    val panelWidth = min(widthPx, if (listMode) context.dp(246) else extent + context.dp(78))
    val panelHeight = min(heightPx, if (listMode) context.dp(16 + 56 * commands.size) else extent * 2)
    val panelX = if (left) 0 else widthPx - panelWidth
    val panelY = (ballY - panelHeight / 2).coerceIn(0, heightPx - panelHeight)
    val arc = BallArc(left, commands.size, radius.toFloat(), (ballX - panelX).toFloat(), (ballY - panelY).toFloat())
    private val slop = ViewConfiguration.get(context).scaledTouchSlop
    private val icons = mutableListOf<ImageButton>()
    private val captions = mutableListOf<TextView>()
    private var current = -1
    private var moved = false
    private var downX = 0f
    private var downY = 0f
    private var ended = false
    private var waiting = false
    private val timeout = Runnable { close(null) }
    private val glow = Paint(Paint.ANTI_ALIAS_FLAG)
    private val scroll = ScrollView(context)
    private val location = IntArray(2)

    init {
        if (listMode) makeList() else {
            setWillNotDraw(false)
            val bright = ColorUtils.blendARGB(palette.surface, palette.primary, .065f)
            glow.shader = RadialGradient(arc.centerX, arc.centerY, extent.toFloat(),
                intArrayOf(0, ColorUtils.setAlphaComponent(bright, 245), bright, bright, 0),
                floatArrayOf(.10f, .36f, .67f, .88f, 1f), Shader.TileMode.CLAMP)
            commands.forEachIndexed { i, command ->
                val icon = ImageButton(context).apply {
                    contentDescription = context.getString(command.title)
                    setImageResource(command.icon)
                    scaleType = ImageView.ScaleType.FIT_CENTER
                    val pad = context.dp(14)
                    setPadding(pad, pad, pad, pad)
                    elevation = context.dp(3).toFloat()
                    outlineSpotShadowColor = palette.shadowTint
                    setOnClickListener { close(command) }
                }
                val diameter = context.dp(52)
                addView(icon, LayoutParams(diameter, diameter, Gravity.LEFT or Gravity.TOP).apply {
                    leftMargin = arc.x(i).roundToInt() - diameter / 2
                    topMargin = arc.y(i).roundToInt() - diameter / 2
                })
                icons += icon
                val title = TextView(context).apply {
                    setText(command.title)
                    textSize = 12f
                    includeFontPadding = false
                    gravity = Gravity.CENTER
                    importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
                    typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
                }
                val padding = context.dp(6)
                val labelWidth = (title.paint.measureText(title.text.toString()).roundToInt() + padding * 2)
                    .coerceIn(context.dp(44), context.dp(100))
                val labelHeight = maxOf(context.dp(23), title.lineHeight + context.dp(5))
                title.maxLines = 1
                title.background = GradientDrawable().apply {
                    setColor(ColorUtils.setAlphaComponent(palette.surface, 246))
                    cornerRadius = labelHeight / 2f
                }
                // Leave room for the selected icon's scale and outward motion even on diagonal rays.
                val angle = arc.angle(i)
                val horizontal = cos(angle)
                val vertical = sin(angle)
                val clearance = context.dp(43)
                val dx = horizontal * clearance + labelWidth / 2f * (horizontal * 1.45f).coerceAtMost(1f)
                val dy = vertical * clearance + labelHeight / 2f * (vertical * 1.45f).coerceIn(-1f, 1f)
                addView(title, LayoutParams(labelWidth, labelHeight, Gravity.LEFT or Gravity.TOP).apply {
                    leftMargin = ((arc.x(i) + if (left) dx else -dx).roundToInt() - labelWidth / 2)
                        .coerceIn(0, panelWidth - labelWidth)
                    topMargin = (arc.y(i).roundToInt() + dy.roundToInt() - labelHeight / 2).coerceIn(0, panelHeight - labelHeight)
                })
                captions += title
                style(i, false)
            }
        }
    }

    private fun makeList() {
        background = GradientDrawable().apply {
            setColor(palette.surface)
            cornerRadius = context.dp(24).toFloat()
            setStroke(context.dp(1), palette.border)
        }
        val column = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            val p = context.dp(8)
            setPadding(p, p, p, p)
        }
        for (command in commands) {
            val button = TextView(context).apply {
                setText(command.title)
                textSize = 15f
                gravity = Gravity.CENTER_VERTICAL
                minHeight = context.dp(56)
                setTextColor(if (command == BallCommand.STOP) palette.error else palette.onSurface)
                setPadding(context.dp(12), context.dp(4), context.dp(12), context.dp(4))
                val icon = context.getDrawable(command.icon)?.mutate()?.apply {
                    setTint(currentTextColor)
                    setBounds(0, 0, context.dp(22), context.dp(22))
                }
                setCompoundDrawablesRelative(icon, null, null, null)
                compoundDrawablePadding = context.dp(14)
                bindThetaPress()
                setOnClickListener { close(command) }
            }
            column.addView(button, LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
        }
        scroll.addView(column)
        addView(scroll, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
    }

    private fun style(index: Int, selected: Boolean) {
        val stop = commands[index] == BallCommand.STOP
        val accent = if (stop) palette.error else palette.primary
        val icon = icons[index]
        captions[index].setTextColor(if (selected || stop) accent else palette.onSurface)
        icon.background = GradientDrawable().apply {
            shape = GradientDrawable.OVAL
            setColor(when {
                selected -> accent
                stop -> palette.errorContainer
                commands[index] == BallCommand.ASK -> palette.primaryContainer
                else -> palette.surface
            })
            setStroke(context.dp(1), if (selected) accent else palette.border)
        }
        icon.imageTintList = ColorStateList.valueOf(when {
            !selected -> accent
            stop -> if (palette.dark) android.graphics.Color.BLACK else android.graphics.Color.WHITE
            else -> palette.onPrimary
        })
    }

    // Interpolate the visuals along the arc. Only sector changes affect haptics and execution.
    private fun followFinger(position: Float?) {
        val spread = context.dp(5)
        icons.forEachIndexed { i, icon ->
            val delta = if (position == null) 2f else i - position
            val t = (1f - abs(delta)).coerceAtLeast(0f)
            val focus = t * t * (3f - 2f * t)
            val push = delta * (2f - abs(delta)).coerceAtLeast(0f) * spread
            val x = arc.x(i) - arc.centerX
            val y = arc.y(i) - arc.centerY
            val turn = if (arc.left) push / arc.radius else -push / arc.radius
            icon.scaleX = 1f + .13f * focus
            icon.scaleY = icon.scaleX
            icon.translationX = x * .055f * focus - y * turn
            icon.translationY = y * .055f * focus + x * turn
        }
    }

    override fun onDraw(canvas: Canvas) { if (!listMode) canvas.drawPaint(glow) }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        if (!listMode && ValueAnimator.areAnimatorsEnabled()) {
            val center = icons.lastIndex / 2f
            icons.forEachIndexed { i, button ->
                button.scaleX = .55f; button.scaleY = .55f
                button.alpha = 0f
                button.animate().alpha(1f).scaleX(1f).scaleY(1f).setDuration(190L)
                    .setStartDelay((abs(i - center) * 24).toLong())
                    .setInterpolator(OvershootInterpolator(1.12f)).start()
            }
        }
    }

    fun startHold(x: Float, y: Float) { downX = x; downY = y }

    fun stay() {
        if (ended) return
        waiting = true
        removeCallbacks(timeout)
        postDelayed(timeout, 8000L)
    }

    private fun highlight(x: Float, y: Float) {
        val label = captions.indexOfFirst { x >= it.left && x <= it.right && y >= it.top && y <= it.bottom }
        val next = if (label >= 0) label else arc.picked(x, y, current)
        if (current < 0 && next < 0) return
        if (current < 0 && isAttachedToWindow) {
            // A fast swipe can catch the opening animation before the outer buttons appear.
            icons.forEach { it.animate().cancel(); it.alpha = 1f }
        }
        val focus = when {
            next < 0 -> null
            label >= 0 || !ValueAnimator.areAnimatorsEnabled() -> next.toFloat()
            else -> arc.position(x, y).coerceIn(0f, icons.lastIndex.toFloat())
        }
        followFinger(focus)
        if (current == next) return
        if (current >= 0) style(current, false)
        current = next
        if (next >= 0) {
            style(next, true)
            performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
        }
    }

    fun continueHold(event: MotionEvent) {
        if (ended || waiting) return
        when (event.actionMasked) {
            MotionEvent.ACTION_MOVE, MotionEvent.ACTION_UP -> {
                if (hypot(event.rawX - downX, event.rawY - downY) > slop) moved = true
                if (!listMode && moved) {
                    getLocationOnScreen(location)
                    highlight(event.rawX - location[0], event.rawY - location[1])
                }
                if (event.actionMasked == MotionEvent.ACTION_UP) {
                    if (!moved || listMode) stay() else close(commands.getOrNull(current))
                }
            }
            MotionEvent.ACTION_CANCEL, MotionEvent.ACTION_POINTER_DOWN -> close(null)
        }
    }

    override fun dispatchTouchEvent(event: MotionEvent): Boolean {
        if (ended) return true
        when (event.actionMasked) {
            MotionEvent.ACTION_OUTSIDE, MotionEvent.ACTION_CANCEL, MotionEvent.ACTION_POINTER_DOWN -> { close(null); return true }
            MotionEvent.ACTION_DOWN -> removeCallbacks(timeout)
        }
        if (listMode) {
            if (event.actionMasked == MotionEvent.ACTION_UP) stay()
            super.dispatchTouchEvent(event)
            return true
        }
        highlight(event.x, event.y)
        if (event.actionMasked == MotionEvent.ACTION_UP) close(commands.getOrNull(current))
        return true
    }

    private fun close(command: BallCommand?) {
        if (ended) return
        ended = true
        removeCallbacks(timeout)
        finish(command)
    }

    override fun onDetachedFromWindow() {
        ended = true
        removeCallbacks(timeout)
        super.onDetachedFromWindow()
    }
}
