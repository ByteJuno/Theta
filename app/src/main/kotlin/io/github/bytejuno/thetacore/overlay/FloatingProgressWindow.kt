package io.github.bytejuno.thetacore.overlay

import android.animation.ValueAnimator
import android.content.Context
import android.content.res.ColorStateList
import android.content.res.Configuration
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.PixelFormat
import android.graphics.RectF
import android.graphics.SweepGradient
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.RippleDrawable
import android.text.TextUtils
import android.view.*
import android.view.animation.LinearInterpolator
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.widget.Button
import android.widget.EditText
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
internal class FloatingProgressWindow(
    private val context: Context,
    private val stop: (FloatingTask) -> Unit,
    private val open: () -> Unit,
    private val supplement: ((String) -> Unit)? = null,
    private val onWindowLost: () -> Unit = {},
    private val onOutsideTouch: () -> Unit = {},
) {
    private var host: OverlayWindowHost? = null
    private var view: FloatingProgressView? = null
    private var configuration: Configuration? = null
    private var watchOutsideTouch = false

    val isAttached: Boolean get() = view != null

    fun setWatchOutsideTouch(active: Boolean) {
        if (watchOutsideTouch == active) return
        watchOutsideTouch = active
        val nextFlags = if (active) {
            params.flags or WindowManager.LayoutParams.FLAG_WATCH_OUTSIDE_TOUCH
        } else {
            params.flags and WindowManager.LayoutParams.FLAG_WATCH_OUTSIDE_TOUCH.inv()
        }
        params.flags = nextFlags
        val current = view ?: return
        val manager = host?.manager ?: return
        try { manager.updateViewLayout(current, params) }
        catch (_: RuntimeException) { remove(); onWindowLost() }
    }
    internal val params = WindowManager.LayoutParams(
        WindowManager.LayoutParams.WRAP_CONTENT,
        WindowManager.LayoutParams.WRAP_CONTENT,
        WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
        WindowManager.LayoutParams.FLAG_HARDWARE_ACCELERATED or
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
            WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL,
        PixelFormat.TRANSLUCENT,
    ).apply {
        // Centered right below the status bar, matching system capsule / Eta overlay placement.
        gravity = Gravity.TOP or Gravity.CENTER_HORIZONTAL
        x = 0
        y = context.dp(6)
        windowAnimations = 0
        softInputMode = WindowManager.LayoutParams.SOFT_INPUT_ADJUST_NOTHING
        setTitle(context.getString(R.string.floating_progress_title))
    }

    private var snapAnimator: ValueAnimator? = null
    private var entryStartDelayMs: Long = 0L

    fun prepareMinimizeLanding(delayMs: Long = 120L) {
        entryStartDelayMs = delayMs.coerceAtLeast(0L)
    }

    fun refreshTheme() {
        val current = view ?: return
        current.applyTheme(resolveOverlayThemePalette(host?.context ?: context))
    }

    fun render(task: FloatingTask?): Boolean {
        if (task == null) { remove(); return false }
        try {
            val resolved = resolveOverlayHost(context)
            if (configuration != context.resources.configuration || host?.windowType != resolved.windowType) {
                remove()
            }
            val current = view ?: FloatingProgressView(resolved.context, stop, open, supplement).also { created ->
                created.drag = { dx, dy, snap -> move(dx, dy, snap) }
                created.onFocusableChanged = { focusable -> setInputFocusable(focusable) }
                created.onOutsideTouch = { if (watchOutsideTouch) onOutsideTouch() }
                created.addOnLayoutChangeListener { _, _, _, _, _, _, _, _, _ -> move(0, 0, false) }
                created.bind(task)
                configuration = Configuration(context.resources.configuration)
                params.type = resolved.windowType
                params.flags = params.flags or WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
                val landingDelay = entryStartDelayMs
                entryStartDelayMs = 0L
                resolved.manager.addView(created, params)
                animateDockIn(created, landingDelay)
                host = resolved
                view = created
            }
            current.bind(task)
            return true
        } catch (error: RuntimeException) {
            android.util.Log.w("ThetaOverlay", "Overlay unavailable: ${error.javaClass.simpleName}")
            remove() // Notification progress continues even if permission was revoked mid-update.
            return false
        }
    }

    private fun animateDockIn(target: View, startDelayMs: Long) {
        if (!ValueAnimator.areAnimatorsEnabled()) return
        target.alpha = 0f
        target.scaleX = 0.88f
        target.scaleY = 0.88f
        target.translationY = context.dp(18).toFloat()
        target.animate()
            .alpha(1f)
            .scaleX(1f)
            .scaleY(1f)
            .translationY(0f)
            .setStartDelay(startDelayMs)
            .setDuration(240L)
            .setInterpolator(android.view.animation.PathInterpolator(0.18f, 0.92f, 0.24f, 1.0f))
            .start()
    }

    private fun setInputFocusable(focusable: Boolean) {
        val current = view ?: return
        val manager = host?.manager ?: return
        val nextFlags = if (focusable) {
            params.flags and WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE.inv()
        } else {
            params.flags or WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
        }
        if (params.flags == nextFlags) return
        params.flags = nextFlags
        try { manager.updateViewLayout(current, params) }
        catch (_: RuntimeException) { remove(); onWindowLost() }
    }

    private fun remove() {
        snapAnimator?.cancel()
        snapAnimator = null
        entryStartDelayMs = 0L
        val previous = view ?: return
        previous.animate().cancel()
        val manager = host?.manager
        view = null
        host = null
        params.flags = params.flags or WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
        try { manager?.removeViewImmediate(previous) }
        catch (error: RuntimeException) { android.util.Log.w("ThetaOverlay", "Overlay already detached: ${error.javaClass.simpleName}") }
    }

    private fun move(dx: Int, dy: Int, snap: Boolean) {
        val current = view ?: return
        val manager = host?.manager ?: return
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
        snapAnimator?.cancel()
        snapAnimator = null
        if (snap && ValueAnimator.areAnimatorsEnabled()) {
            val startX = params.x
            val startY = params.y
            snapAnimator = ValueAnimator.ofFloat(0f, 1f).apply {
                duration = 220L
                interpolator = android.view.animation.DecelerateInterpolator()
                addUpdateListener { anim ->
                    val target = view ?: return@addUpdateListener
                    val f = anim.animatedValue as Float
                    params.x = (startX + (next.x - startX) * f).roundToInt()
                    params.y = (startY + (next.y - startY) * f).roundToInt()
                    try { host?.manager?.updateViewLayout(target, params) }
                    catch (_: RuntimeException) { remove(); onWindowLost() }
                }
                start()
            }
            return
        }
        params.x = next.x; params.y = next.y
        try { manager.updateViewLayout(current, params) }
        catch (_: RuntimeException) { remove(); onWindowLost() }
    }
}

internal fun Context.dp(value: Int) = (value * resources.displayMetrics.density).roundToInt()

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
        if (!isAttachedToWindow || !spinning) {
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
        canvas.drawArc(arcRect, 0f, 290f, false, arcPaint)
        canvas.drawCircle(r, r, r * 0.25f, dotPaint)
    }
}

internal class FloatingProgressView(
    context: Context,
    private val stop: (FloatingTask) -> Unit,
    private val open: () -> Unit,
    private val supplement: ((String) -> Unit)? = null,
) : LinearLayout(context) {
    private val indicator = PhaseIndicatorView(context)
    internal val status = TextView(context)
    internal val subtitle = TextView(context)
    private val chevron = ChevronIndicatorView(context)
    private val controlsDivider = View(context)
    private val controlsRow = LinearLayout(context)
    internal val supplementButton = Button(context)
    internal val openButton = Button(context)
    internal val stopButton = Button(context)
    private val supplementPanel = LinearLayout(context)
    internal val supplementInput = EditText(context)
    internal val sendSupplementButton = Button(context)
    internal val cancelSupplementButton = Button(context)

    private var virtualPreview: VirtualDisplayPreviewPanel? = null
    private var task: FloatingTask? = null
    internal var expanded = false; private set
    internal var supplementMode = false; private set
    var drag: (Int, Int, Boolean) -> Unit = { _, _, _ -> }
    var onFocusableChanged: (Boolean) -> Unit = {}
    var onOutsideTouch: () -> Unit = {}

    override fun onTouchEvent(event: MotionEvent): Boolean {
        if (event.actionMasked == MotionEvent.ACTION_OUTSIDE) {
            onOutsideTouch()
            return false
        }
        return super.onTouchEvent(event)
    }

    private var downX = 0f; private var downY = 0f
    private var lastX = 0f; private var lastY = 0f
    private var dragging = false
    private var velocityTracker: VelocityTracker? = null
    private val slop = ViewConfiguration.get(context).scaledTouchSlop
    private var palette = resolveOverlayThemePalette(context)
    private var dark = palette.dark
    private val microThumb = android.widget.ImageView(context).apply {
        visibility = GONE
        scaleType = android.widget.ImageView.ScaleType.CENTER_CROP
        clipToOutline = true
        outlineProvider = object : ViewOutlineProvider() {
            override fun getOutline(view: View, outline: android.graphics.Outline) {
                outline.setRoundRect(0, 0, view.width, view.height, context.dp(4).toFloat())
            }
        }
    }

    fun applyTheme(next: OverlayThemePalette) {
        palette = next
        dark = next.dark
        outlineAmbientShadowColor = next.shadowTint
        outlineSpotShadowColor = next.shadowTint
        controlsDivider.setBackgroundColor(next.divider)
        chevron.setTint(next.onSurfaceVariant)
        subtitle.setTextColor(next.onSurfaceVariant)
        supplementInput.setTextColor(next.onSurface)
        supplementInput.setHintTextColor(next.hintText)
        supplementInput.background = GradientDrawable().apply {
            setColor(next.surfaceInput)
            cornerRadius = context.dp(next.inputCornerDp).toFloat()
        }
        task?.let(::bind)
    }

    init {
        orientation = VERTICAL
        elevation = context.dp(10).toFloat()
        outlineAmbientShadowColor = palette.shadowTint
        outlineSpotShadowColor = palette.shadowTint

        // Row 1: Compact Eta-style status pill header (locked 48dp min height)
        val header = LinearLayout(context).apply {
            orientation = HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            minimumHeight = context.dp(48)
            setPadding(context.dp(14), context.dp(4), context.dp(12), context.dp(4))
        }
        header.addView(indicator, LayoutParams(context.dp(16), context.dp(16)).apply {
            marginEnd = context.dp(10)
        })
        header.addView(microThumb, LayoutParams(context.dp(18), context.dp(32)).apply {
            marginEnd = context.dp(8)
        })

        val textColumn = LinearLayout(context).apply {
            orientation = VERTICAL
            gravity = Gravity.CENTER_VERTICAL
        }
        status.apply {
            textSize = 13.5f
            typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
            minWidth = context.dp(48)
            minHeight = context.dp(48)
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, context.dp(2), context.dp(6), context.dp(2))
            isClickable = true
            isFocusable = true
            accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
            setOnClickListener { handleHeaderTap() }
            setOnTouchListener { _, event -> handleHeaderTouch(event) }
        }
        subtitle.apply {
            textSize = 11f
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.START
            setTextColor(palette.onSurfaceVariant)
            visibility = GONE
            setPadding(0, 0, context.dp(6), context.dp(4))
            setOnClickListener { handleHeaderTap() }
            setOnTouchListener { _, event -> handleHeaderTouch(event) }
        }
        textColumn.addView(status, LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT))
        textColumn.addView(subtitle, LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT))
        header.addView(textColumn, LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT, 1f))

        chevron.apply {
            setTint(palette.onSurfaceVariant)
            setOnClickListener { handleHeaderTap() }
        }
        header.addView(chevron, LayoutParams(context.dp(18), context.dp(18)).apply { marginStart = context.dp(4) })
        addView(header, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))

        // Subtle hairline divider shown when expanded controls or supplement input is visible
        controlsDivider.apply {
            setBackgroundColor(palette.divider)
            visibility = GONE
        }
        addView(controlsDivider, LayoutParams(LayoutParams.MATCH_PARENT, 1.coerceAtLeast(context.dp(1) / 2)).apply {
            marginStart = context.dp(14)
            marginEnd = context.dp(14)
            bottomMargin = context.dp(10)
        })

        // Row 2: Expandable control buttons (Supplement / Open / Stop)
        // Disable baseline alignment so mixed CJK + Latin labels never stagger vertically.
        controlsRow.apply {
            orientation = HORIZONTAL
            isBaselineAligned = false
            gravity = Gravity.CENTER_VERTICAL
            setPadding(context.dp(12), 0, context.dp(12), context.dp(12))
            visibility = GONE
        }
        styleActionButton(
            button = supplementButton,
            label = context.getString(R.string.floating_progress_supplement),
            bgColor = palette.surfaceHigh,
            strokeColor = palette.border,
            textColor = palette.onSurface,
            rippleColor = palette.ripple(neutral = true),
        ) {
            setSupplementMode(true)
        }
        styleActionButton(
            button = openButton,
            label = context.getString(R.string.floating_progress_open_short),
            bgColor = palette.primaryContainer,
            strokeColor = OverlayThemePalette.withAlpha(palette.primary, if (dark) 0x48 else 0x30),
            textColor = palette.onPrimaryContainer,
            rippleColor = OverlayThemePalette.withAlpha(palette.primary, 0x38),
        ) {
            setExpanded(false)
            open()
        }
        styleActionButton(
            button = stopButton,
            label = context.getString(R.string.floating_progress_stop),
            bgColor = palette.errorContainer,
            strokeColor = OverlayThemePalette.withAlpha(palette.error, if (dark) 0x48 else 0x2E),
            textColor = palette.onErrorContainer,
            rippleColor = OverlayThemePalette.withAlpha(palette.error, 0x38),
        ) {
            task?.let(stop)
        }
        val gap = context.dp(8)
        val actionHeight = context.dp(48)
        controlsRow.addView(supplementButton, LayoutParams(0, actionHeight, 1f).apply { marginEnd = gap })
        controlsRow.addView(openButton, LayoutParams(0, actionHeight, 1f).apply { marginEnd = gap })
        controlsRow.addView(stopButton, LayoutParams(0, actionHeight, 1f))
        addView(controlsRow, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))

        // Row 3: Inline supplement input panel
        supplementPanel.apply {
            orientation = VERTICAL
            setPadding(context.dp(12), 0, context.dp(12), context.dp(12))
            visibility = GONE
        }
        supplementInput.apply {
            hint = context.getString(R.string.floating_progress_supplement_hint)
            textSize = 13.5f
            maxLines = 3
            minHeight = context.dp(44)
            minimumHeight = context.dp(44)
            imeOptions = EditorInfo.IME_ACTION_SEND
            setTextColor(palette.onSurface)
            setHintTextColor(palette.hintText)
            setPadding(context.dp(12), context.dp(10), context.dp(12), context.dp(10))
            background = GradientDrawable().apply {
                setColor(palette.surfaceInput)
                cornerRadius = context.dp(palette.inputCornerDp).toFloat()
            }
            addTextChangedListener(object : android.text.TextWatcher {
                override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) = Unit
                override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {
                    val hasText = !s.isNullOrBlank()
                    sendSupplementButton.isEnabled = hasText
                    sendSupplementButton.alpha = if (hasText) 1f else 0.42f
                }
                override fun afterTextChanged(s: android.text.Editable?) = Unit
            })
            setOnEditorActionListener { _, actionId, _ ->
                if (actionId == EditorInfo.IME_ACTION_SEND) { submitSupplement(); true } else false
            }
        }
        sendSupplementButton.isEnabled = false
        sendSupplementButton.alpha = 0.42f
        supplementPanel.addView(supplementInput, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply {
            bottomMargin = context.dp(8)
        })
        val inputActions = LinearLayout(context).apply {
            orientation = HORIZONTAL
            isBaselineAligned = false
            gravity = Gravity.CENTER_VERTICAL
        }
        styleActionButton(
            button = cancelSupplementButton,
            label = context.getString(R.string.floating_progress_cancel),
            bgColor = palette.surfaceHigh,
            strokeColor = palette.border,
            textColor = palette.onSurfaceVariant,
            rippleColor = palette.ripple(neutral = true),
        ) { setSupplementMode(false) }
        styleActionButton(
            button = sendSupplementButton,
            label = context.getString(R.string.floating_progress_send),
            bgColor = palette.primary,
            strokeColor = OverlayThemePalette.withAlpha(palette.onPrimary, 0x30),
            textColor = palette.onPrimary,
            rippleColor = palette.ripple(neutral = false),
        ) { submitSupplement() }
        inputActions.addView(cancelSupplementButton, LayoutParams(0, actionHeight, 1f).apply { marginEnd = gap })
        inputActions.addView(sendSupplementButton, LayoutParams(0, actionHeight, 1f))
        supplementPanel.addView(inputActions, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
        addView(supplementPanel, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
    }

    private fun styleActionButton(
        button: Button,
        label: String,
        bgColor: Int,
        strokeColor: Int,
        textColor: Int,
        rippleColor: Int,
        onClick: () -> Unit,
    ) {
        val radius = context.dp(palette.buttonCornerDp).toFloat()
        val content = GradientDrawable().apply {
            setColor(bgColor)
            cornerRadius = radius
        }
        val mask = GradientDrawable().apply {
            setColor(Color.WHITE)
            cornerRadius = radius
        }
        button.apply {
            text = label
            textSize = 13f
            typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
            isAllCaps = false
            maxLines = 1
            isSingleLine = true
            ellipsize = TextUtils.TruncateAt.END
            includeFontPadding = false
            gravity = Gravity.CENTER
            stateListAnimator = null
            elevation = 0f
            minHeight = context.dp(48); minimumHeight = context.dp(48)
            minWidth = context.dp(48); minimumWidth = context.dp(48)
            setPadding(context.dp(8), 0, context.dp(8), 0)
            setTextColor(textColor)
            background = RippleDrawable(ColorStateList.valueOf(rippleColor), content, mask)
            setOnClickListener { onClick() }
        }
    }

    private fun handleHeaderTap() {
        val current = task
        if (current?.needsAttention == true) {
            open()
        } else {
            setExpanded(!expanded)
        }
    }

    private fun handleHeaderTouch(event: MotionEvent): Boolean = when (event.actionMasked) {
        MotionEvent.ACTION_DOWN -> {
            downX = event.rawX; lastX = downX; downY = event.rawY; lastY = downY; dragging = false
            velocityTracker?.recycle()
            velocityTracker = VelocityTracker.obtain().apply { addMovement(event) }
            animate().scaleX(0.95f).scaleY(0.95f).setDuration(90L).start()
            true
        }
        MotionEvent.ACTION_MOVE -> {
            velocityTracker?.addMovement(event)
            if (abs(event.rawX - downX) > slop || abs(event.rawY - downY) > slop) dragging = true
            if (dragging) drag((event.rawX - lastX).roundToInt(), (event.rawY - lastY).roundToInt(), false)
            lastX = event.rawX; lastY = event.rawY
            true
        }
        MotionEvent.ACTION_UP -> {
            animate().scaleX(1f).scaleY(1f).setDuration(140L).start()
            velocityTracker?.addMovement(event)
            velocityTracker?.computeCurrentVelocity(1000)
            val vx = velocityTracker?.xVelocity ?: 0f
            velocityTracker?.recycle(); velocityTracker = null
            if (dragging) {
                val flingDx = (vx * 0.08f).roundToInt().coerceIn(-context.dp(96), context.dp(96))
                drag(flingDx, 0, true)
            } else status.performClick()
            true
        }
        MotionEvent.ACTION_CANCEL -> {
            animate().scaleX(1f).scaleY(1f).setDuration(140L).start()
            velocityTracker?.recycle(); velocityTracker = null
            if (dragging) drag(0, 0, true)
            true
        }
        else -> false
    }

    internal fun setExpanded(value: Boolean) {
        if (expanded != value && android.animation.ValueAnimator.areAnimatorsEnabled()) {
            android.transition.TransitionManager.beginDelayedTransition(this,
                android.transition.AutoTransition().apply { duration = 160 })
        }
        expanded = value
        if (!value && supplementMode) setSupplementMode(false)
        syncExpansionVisibility()
    }

    internal fun setSupplementMode(enabled: Boolean) {
        if (supplementMode == enabled) return
        supplementMode = enabled
        if (enabled) {
            expanded = true
            onFocusableChanged(true)
            syncExpansionVisibility()
            supplementInput.requestFocus()
            post {
                val imm = context.getSystemService(InputMethodManager::class.java)
                imm?.showSoftInput(supplementInput, 0)
            }
        } else {
            val imm = context.getSystemService(InputMethodManager::class.java)
            imm?.hideSoftInputFromWindow(supplementInput.windowToken, 0)
            supplementInput.clearFocus()
            supplementInput.setText("")
            syncExpansionVisibility()
            if (isAttachedToWindow) {
                postDelayed({ if (!supplementMode) onFocusableChanged(false) }, 80L)
            } else {
                onFocusableChanged(false)
            }
        }
    }

    private fun submitSupplement() {
        val text = supplementInput.text?.toString()?.trim().orEmpty()
        if (text.isBlank()) return
        setSupplementMode(false)
        setExpanded(false)
        supplement?.invoke(text)
    }

    private fun syncExpansionVisibility() {
        val needsAttention = task?.needsAttention == true
        val showControls = (expanded || needsAttention) && !supplementMode
        controlsDivider.visibility = if (showControls || supplementMode) VISIBLE else GONE
        controlsRow.visibility = if (showControls) VISIBLE else GONE
        val showSupplement = supplement != null && !needsAttention
        val showOpen = !needsAttention
        supplementButton.visibility = if (showSupplement) VISIBLE else GONE
        openButton.visibility = if (showOpen) VISIBLE else GONE
        (supplementButton.layoutParams as? LayoutParams)?.marginEnd = if (showSupplement && (showOpen || stopButton.visibility == VISIBLE)) context.dp(8) else 0
        (openButton.layoutParams as? LayoutParams)?.marginEnd = if (showOpen) context.dp(8) else 0
        supplementPanel.visibility = if (supplementMode) VISIBLE else GONE
        chevron.visibility = if (needsAttention) GONE else VISIBLE
        chevron.setExpanded(expanded)
        virtualPreview?.bind(task?.taskId, expanded && !supplementMode)
    }

    fun bind(value: FloatingTask) {
        if (task?.taskId != value.taskId) {
            // Retire a press or posted click admitted for the previous task before rebinding.
            stopButton.cancelPendingInputEvents()
            stopButton.isPressed = false
            if (supplementMode) setSupplementMode(false)
        }
        task = value
        if (value.virtualDisplay && virtualPreview == null) {
            virtualPreview = VirtualDisplayPreviewPanel(context).also { panel ->
                panel.onThumbnailChanged = { thumb ->
                    val showThumb = thumb != null && !expanded && !supplementMode
                    microThumb.setImageBitmap(thumb)
                    microThumb.visibility = if (showThumb) VISIBLE else GONE
                }
                addView(panel, 2, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
            }
        }
        if (!value.virtualDisplay || expanded || supplementMode) {
            microThumb.visibility = GONE
        }
        virtualPreview?.bind(value.taskId.takeIf { value.virtualDisplay }, expanded && !supplementMode)
        val text = if (value.virtualDisplay) context.getString(R.string.virtual_preview_label) else when (value.phase) {
            TaskPhase.TOOL -> localizedToolTitle(context, value.toolName, value.builtinToolKey)
                .ifBlank { context.getString(R.string.floating_progress_model) }
            TaskPhase.APPROVAL -> context.getString(R.string.floating_progress_approval)
            TaskPhase.RECOVERY -> context.getString(R.string.floating_progress_recovery)
            else -> context.getString(R.string.floating_progress_model)
        }
        if (status.text != text) status.text = text
        val sub = value.subtitle.trim().takeIf { !value.needsAttention && it.isNotEmpty() }.orEmpty()
        if (sub.isNotEmpty()) {
            if (subtitle.text != sub) subtitle.text = sub
            if (subtitle.visibility != VISIBLE) {
                subtitle.alpha = 0f
                subtitle.visibility = VISIBLE
                subtitle.animate().alpha(1f).setDuration(140L).start()
            }
            status.minHeight = context.dp(24)
        } else {
            subtitle.animate().cancel()
            subtitle.visibility = GONE
            status.minHeight = context.dp(48)
        }
        status.contentDescription = if (value.needsAttention) {
            context.getString(R.string.floating_progress_open, text)
        } else {
            context.getString(R.string.floating_progress_toggle, text)
        }
        status.setTextColor(palette.onSurface)

        val accent = when {
            value.needsAttention && dark -> Color.rgb(255, 209, 128)
            value.needsAttention -> Color.rgb(217, 119, 6)
            else -> palette.primary
        }
        indicator.configure(accent = accent, active = !value.needsAttention)

        background = GradientDrawable().apply {
            setColor(palette.surface)
            cornerRadius = context.dp(palette.cardCornerDp).toFloat()
            if (value.needsAttention) {
                setStroke(context.dp(2), if (dark) Color.rgb(255, 209, 128) else Color.rgb(180, 105, 0))
            } else {
                setStroke(context.dp(1).coerceAtLeast(1), palette.border)
            }
        }
        syncExpansionVisibility()
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val screen = resources.configuration.screenWidthDp.takeIf { it > 0 }?.let(context::dp)
            ?: resources.displayMetrics.widthPixels
        val mode = MeasureSpec.getMode(widthMeasureSpec)
        val limit = if (mode == MeasureSpec.UNSPECIFIED) screen else minOf(screen, MeasureSpec.getSize(widthMeasureSpec))
        val showExpandedCard = expanded || supplementMode || task?.needsAttention == true
        val spec = if (mode == MeasureSpec.EXACTLY) {
            MeasureSpec.makeMeasureSpec(minOf(context.dp(320), limit).coerceAtLeast(1), MeasureSpec.EXACTLY)
        } else if (showExpandedCard) {
            val targetWidth = minOf(context.dp(304), (limit - context.dp(24)).coerceAtLeast(minOf(limit, context.dp(220)))).coerceAtLeast(1)
            MeasureSpec.makeMeasureSpec(targetWidth, MeasureSpec.EXACTLY)
        } else {
            val maxWidth = minOf(context.dp(256), (limit - context.dp(24)).coerceAtLeast(minOf(limit, context.dp(200)))).coerceAtLeast(1)
            MeasureSpec.makeMeasureSpec(maxWidth, MeasureSpec.AT_MOST)
        }
        super.onMeasure(spec, heightMeasureSpec)
    }
}

internal class ChevronIndicatorView(context: Context) : View(context) {
    private var expanded = false
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
        strokeWidth = context.dp(2).toFloat()
        color = Color.rgb(112, 118, 134)
    }
    private val path = android.graphics.Path()

    fun setTint(color: Int) {
        paint.color = color
        invalidate()
    }

    fun setExpanded(value: Boolean) {
        if (expanded == value) return
        expanded = value
        if (ValueAnimator.areAnimatorsEnabled()) {
            animate().rotation(if (value) 180f else 0f).setDuration(180L).start()
        } else {
            rotation = if (value) 180f else 0f
        }
    }

    override fun onDraw(canvas: Canvas) {
        val cx = width / 2f
        val cy = height / 2f
        val dx = minOf(width, height) * 0.24f
        val dy = minOf(width, height) * 0.13f
        path.reset()
        path.moveTo(cx - dx, cy - dy)
        path.lineTo(cx, cy + dy)
        path.lineTo(cx + dx, cy - dy)
        canvas.drawPath(path, paint)
    }
}
