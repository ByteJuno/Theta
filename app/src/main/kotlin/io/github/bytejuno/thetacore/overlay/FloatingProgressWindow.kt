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
        softInputMode = WindowManager.LayoutParams.SOFT_INPUT_ADJUST_NOTHING
        setTitle(context.getString(R.string.floating_progress_title))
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
                resolved.manager.addView(created, params)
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
        val previous = view ?: return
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
    private val slop = ViewConfiguration.get(context).scaledTouchSlop
    private val palette = resolveOverlayThemePalette(context)
    private val dark = palette.dark

    init {
        orientation = VERTICAL
        elevation = context.dp(10).toFloat()

        // Row 1: Compact Eta-style status pill header
        val header = LinearLayout(context).apply {
            orientation = HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(context.dp(14), context.dp(4), context.dp(12), context.dp(4))
        }
        header.addView(indicator, LayoutParams(context.dp(16), context.dp(16)).apply {
            marginEnd = context.dp(10)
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
            imeOptions = EditorInfo.IME_ACTION_SEND
            setTextColor(palette.onSurface)
            setHintTextColor(palette.hintText)
            setPadding(context.dp(12), context.dp(10), context.dp(12), context.dp(10))
            background = GradientDrawable().apply {
                setColor(palette.surfaceInput)
                cornerRadius = context.dp(palette.inputCornerDp).toFloat()
            }
            setOnEditorActionListener { _, actionId, _ ->
                if (actionId == EditorInfo.IME_ACTION_SEND) { submitSupplement(); true } else false
            }
        }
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
        val radius = context.dp(15).toFloat()
        val strokeWidth = context.dp(1).coerceAtLeast(1)
        val content = GradientDrawable().apply {
            setColor(bgColor)
            cornerRadius = radius
            setStroke(strokeWidth, strokeColor)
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
        MotionEvent.ACTION_DOWN -> { downX = event.rawX; lastX = downX; downY = event.rawY; lastY = downY; dragging = false; true }
        MotionEvent.ACTION_MOVE -> {
            if (abs(event.rawX - downX) > slop || abs(event.rawY - downY) > slop) dragging = true
            if (dragging) drag((event.rawX - lastX).roundToInt(), (event.rawY - lastY).roundToInt(), false)
            lastX = event.rawX; lastY = event.rawY
            true
        }
        MotionEvent.ACTION_UP -> { if (dragging) drag(0, 0, true) else status.performClick(); true }
        MotionEvent.ACTION_CANCEL -> { if (dragging) drag(0, 0, true); true }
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
            onFocusableChanged(false)
            syncExpansionVisibility()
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
            virtualPreview = VirtualDisplayPreviewPanel(context).also {
                addView(it, 2, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
            }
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
            subtitle.visibility = VISIBLE
            status.minHeight = context.dp(24)
        } else {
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
        invalidate()
    }

    override fun onDraw(canvas: Canvas) {
        val cx = width / 2f
        val cy = height / 2f
        val dx = minOf(width, height) * 0.24f
        val dy = minOf(width, height) * 0.13f
        path.reset()
        if (expanded) {
            path.moveTo(cx - dx, cy + dy)
            path.lineTo(cx, cy - dy)
            path.lineTo(cx + dx, cy + dy)
        } else {
            path.moveTo(cx - dx, cy - dy)
            path.lineTo(cx, cy + dy)
            path.lineTo(cx + dx, cy - dy)
        }
        canvas.drawPath(path, paint)
    }
}
