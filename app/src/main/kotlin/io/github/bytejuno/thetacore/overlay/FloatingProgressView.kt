package io.github.bytejuno.thetacore.overlay

import android.annotation.SuppressLint
import android.animation.Animator
import android.animation.AnimatorListenerAdapter
import android.animation.ValueAnimator
import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Canvas
import android.graphics.Path
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.InsetDrawable
import android.graphics.drawable.RippleDrawable
import android.text.TextUtils
import android.view.*
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.widget.Button
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.ImageButton
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.widget.doAfterTextChanged
import io.github.bytejuno.thetacore.R
import io.github.bytejuno.thetacore.chat.localizedToolTitle
import io.github.bytejuno.thetacore.chat.isDelegationPresence
import io.github.bytejuno.thetacore.screen.virtualdisplay.ScreenPause
import io.github.bytejuno.thetacore.sdk.TaskPhase
import kotlin.math.abs
import kotlin.math.roundToInt

internal class FloatingSupplement(val executionId: String, val text: String)

internal class FloatingProgressView(
    context: Context,
    private val stop: (FloatingTask) -> Unit,
    private val open: () -> Unit,
    private val supplement: ((FloatingSupplement) -> Unit)? = null,
    private val onPauseChange: (FloatingTask) -> Unit = {},
) : LinearLayout(context) {
    private val indicator = PhaseIndicatorView(context)
    private val header = LinearLayout(context)
    private val textColumn = LinearLayout(context)
    private val oldTitle = TextView(context)
    internal val status = TextView(context)
    internal val subtitle = TextView(context)
    // The overlay uses the platform Theme.Material and supplies its own styling.
    @SuppressLint("AppCompatCustomView")
    private val microThumb = object : ImageView(context) {
        private val mask = Path()
        override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
            super.onSizeChanged(w, h, oldw, oldh)
            val r = context.dp(if (w > context.dp(18)) 14 else 6).toFloat()
            mask.reset()
            mask.addRoundRect(0f, 0f, w.toFloat(), h.toFloat(), r, r, Path.Direction.CW)
        }

        override fun onDraw(canvas: Canvas) {
            val save = canvas.save()
            canvas.clipPath(mask)
            super.onDraw(canvas)
            canvas.restoreToCount(save)
        }
    }
    private val body = LinearLayout(context)
    private val controlsRow = LinearLayout(context)
    internal val supplementButton = ImageButton(context)
    internal val openButton = ImageButton(context)
    internal val dockButton = ImageButton(context)
    internal val pauseButton = ImageButton(context)
    internal val stopButton = ImageButton(context)
    private val supplementPanel = LinearLayout(context)
    internal val supplementInput = EditText(context)
    internal val sendSupplementButton = Button(context)
    internal val cancelSupplementButton = Button(context)
    private val surface = GradientDrawable()
    private var palette = resolveOverlayThemePalette(context)
    private var virtualPreview: VirtualDisplayPreviewPanel? = null
    private var task: FloatingTask? = null
    val taskId get() = task?.taskId
    val attention get() = task?.needsAttention == true
    internal var expanded = false; private set
    internal var supplementMode = false; private set
    private var retired = false
    internal var docked = false; private set
    private val mini get() = docked && !expanded && !attention
    private val showBody get() = expanded || attention
    private val virtual get() = task?.virtualDisplay == true
    private val animateChanges get() = isAttachedToWindow && isLaidOut && ValueAnimator.areAnimatorsEnabled()
    var drag: (Int, Int, Boolean) -> Unit = { _, _, _ -> }
    var onDock: (Boolean) -> Unit = {}
    var onFocusableChanged: (Boolean) -> Unit = {}

    private var downX = 0f; private var downY = 0f
    private var lastX = 0f; private var lastY = 0f
    private var dragging = false
    private var velocityTracker: VelocityTracker? = null
    private val slop = ViewConfiguration.get(context).scaledTouchSlop
    private val headerTouch = OnTouchListener { _, event ->
        // A different execution may replace the content between DOWN and UP.
        if (event.actionMasked != MotionEvent.ACTION_DOWN && velocityTracker == null) true
        else handleHeaderTouch(event)
    }

    init {
        orientation = VERTICAL
        gravity = Gravity.CENTER_HORIZONTAL
        elevation = context.dp(10).toFloat()
        background = surface
        clipToOutline = true
        header.apply {
            gravity = Gravity.CENTER_VERTICAL
            minimumHeight = context.dp(48)
            setOnClickListener { handleHeaderTap() }
            setOnTouchListener(headerTouch)
            importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
        }
        header.addView(indicator, LayoutParams(context.dp(14), context.dp(14)))
        textColumn.orientation = VERTICAL
        val titleSlot = FrameLayout(context)
        for (label in listOf(oldTitle, status)) {
            label.apply {
                textSize = 13f
                typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
                gravity = Gravity.CENTER_VERTICAL
                includeFontPadding = false
                ellipsize = TextUtils.TruncateAt.END
            }
            titleSlot.addView(label, FrameLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
        }
        oldTitle.visibility = GONE
        oldTitle.importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
        status.apply {
            accessibilityLiveRegion = ACCESSIBILITY_LIVE_REGION_POLITE
            setOnClickListener { handleHeaderTap() }
            setOnTouchListener(headerTouch)
        }
        textColumn.addView(titleSlot)
        subtitle.apply {
            textSize = 11f
            maxLines = 1
            includeFontPadding = false
            ellipsize = TextUtils.TruncateAt.START
            visibility = GONE
            setPadding(0, context.dp(1), 0, 0)
        }
        textColumn.addView(subtitle)
        header.addView(textColumn, LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f).apply { marginStart = context.dp(9) })
        microThumb.apply {
            scaleType = ImageView.ScaleType.FIT_CENTER
            visibility = GONE
        }
        header.addView(microThumb, LayoutParams(context.dp(18), context.dp(32)).apply { marginStart = context.dp(8) })
        addView(header, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))

        body.orientation = VERTICAL
        body.visibility = GONE
        addView(body, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
        controlsRow.apply {
            isBaselineAligned = false
            gravity = Gravity.CENTER
            setPadding(0, 0, 0, context.dp(5))
        }
        fun action(button: ImageButton, label: Int, icon: Int, onClick: () -> Unit) {
            button.apply {
                contentDescription = context.getString(label)
                tooltipText = contentDescription
                setImageResource(icon)
                scaleType = ImageView.ScaleType.FIT_CENTER
                bindThetaPress(compact = true)
                setOnClickListener { onClick() }
            }
            controlsRow.addView(button, LayoutParams(context.dp(48), context.dp(48)))
        }
        action(pauseButton, R.string.main_screen_pause, R.drawable.ic_floating_pause) {
            task?.takeIf { !retired && it.canPause && it.pause != ScreenPause.PAUSING }?.let(onPauseChange)
        }
        action(supplementButton, R.string.floating_progress_supplement, R.drawable.ic_chat_edit) {
            setSupplementMode(true)
        }
        action(openButton, R.string.floating_progress_open_short, R.drawable.ic_settings_open_external) {
            setExpanded(false)
            open()
        }
        action(dockButton, R.string.floating_progress_tuck, R.drawable.ic_floating_dock) { onDock(!docked) }
        action(stopButton, R.string.floating_progress_stop, R.drawable.ic_floating_close) {
            task?.takeIf { !retired && !it.canPause && !it.monitoring }?.let(stop)
        }
        body.addView(controlsRow, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
        installSupplementPanel()
        applyTheme(palette)
    }

    private fun installSupplementPanel() {
        supplementPanel.apply {
            orientation = VERTICAL
            setPadding(context.dp(12), 0, context.dp(12), context.dp(5))
            visibility = GONE
        }
        supplementInput.apply {
            hint = context.getString(R.string.floating_progress_supplement_hint)
            textSize = 14f
            maxLines = 4
            minHeight = context.dp(48)
            imeOptions = EditorInfo.IME_ACTION_SEND
            setPadding(context.dp(12), context.dp(10), context.dp(12), context.dp(10))
            doAfterTextChanged {
                sendSupplementButton.isEnabled = !it.isNullOrBlank() && it.length <= 32_000
                sendSupplementButton.alpha = if (sendSupplementButton.isEnabled) 1f else 0.42f
            }
            setOnEditorActionListener { _, actionId, _ ->
                if (actionId == EditorInfo.IME_ACTION_SEND) { submitSupplement(); true } else false
            }
        }
        supplementPanel.addView(supplementInput, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
        val actions = LinearLayout(context).apply { gravity = Gravity.END; isBaselineAligned = false }
        cancelSupplementButton.setText(R.string.floating_progress_cancel)
        cancelSupplementButton.setOnClickListener { setSupplementMode(false) }
        sendSupplementButton.setText(R.string.floating_progress_send)
        sendSupplementButton.isEnabled = false
        sendSupplementButton.alpha = 0.42f
        sendSupplementButton.setOnClickListener { submitSupplement() }
        for (button in listOf(cancelSupplementButton, sendSupplementButton)) {
            button.apply {
                textSize = 13f
                isAllCaps = false
                minHeight = context.dp(48)
                minWidth = context.dp(56)
                minimumWidth = context.dp(56)
                maxWidth = context.dp(106)
                bindThetaPress()
                setPadding(context.dp(10), 0, context.dp(10), 0)
            }
            actions.addView(button, LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT).apply {
                marginStart = context.dp(6)
            })
        }
        supplementPanel.addView(actions, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
        body.addView(supplementPanel, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
    }

    fun applyTheme(next: OverlayThemePalette) {
        palette = next
        outlineAmbientShadowColor = next.shadowTint
        outlineSpotShadowColor = next.shadowTint
        surface.setColor(OverlayThemePalette.withAlpha(next.surface, 245))
        oldTitle.setTextColor(next.onSurface)
        status.setTextColor(next.onSurface)
        subtitle.setTextColor(next.onSurfaceVariant)
        fun chip(color: Int, inset: Int, primary: Boolean = false): InsetDrawable {
            val pill = GradientDrawable().apply { setColor(color); cornerRadius = context.dp(17).toFloat() }
            return InsetDrawable(RippleDrawable(ColorStateList.valueOf(next.ripple(!primary)), pill, null),
                context.dp(inset), context.dp(7), context.dp(inset), context.dp(7))
        }
        for (button in listOf(pauseButton, supplementButton, openButton, dockButton, stopButton)) {
            button.background = chip(next.surfaceHigh, 5)
            button.imageTintList = ColorStateList.valueOf(if (button === stopButton) next.error else next.onSurface)
            button.setPadding(context.dp(15), context.dp(15), context.dp(15), context.dp(15))
        }
        supplementInput.setTextColor(next.onSurface)
        supplementInput.setHintTextColor(next.hintText)
        supplementInput.background = GradientDrawable().apply {
            setColor(next.surfaceInput)
            cornerRadius = context.dp(14).toFloat()
        }
        cancelSupplementButton.background = chip(next.surfaceHigh, 0)
        cancelSupplementButton.setTextColor(next.onSurface)
        sendSupplementButton.background = chip(next.primary, 0, primary = true)
        sendSupplementButton.setTextColor(next.onPrimary)
        virtualPreview?.applyTheme(next)
        updateAccent()
    }

    private fun updateAccent() {
        val idle = attention || task?.pause != null
        val color = if (idle) palette.warning else palette.primary
        pauseButton.imageTintList = ColorStateList.valueOf(palette.primary)
        indicator.configure(color, !idle)
        surface.setStroke((0.75f * resources.displayMetrics.density).roundToInt().coerceAtLeast(1),
            if (idle) color else OverlayThemePalette.withAlpha(palette.onSurface, 23))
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
            if (!expanded && animateChanges) animate().scaleX(0.95f).scaleY(0.95f).setDuration(90L).start()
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
            if (animateChanges) animate().scaleX(1f).scaleY(1f).setDuration(170L).start()
            velocityTracker?.addMovement(event)
            velocityTracker?.computeCurrentVelocity(1000)
            val vx = velocityTracker?.xVelocity ?: 0f
            velocityTracker?.recycle(); velocityTracker = null
            if (dragging) {
                val flingDx = (vx * 0.08f).roundToInt().coerceIn(-context.dp(96), context.dp(96))
                drag(flingDx, 0, true)
            } else if (mini) header.performClick() else status.performClick()
            true
        }
        MotionEvent.ACTION_CANCEL -> {
            if (animateChanges) animate().scaleX(1f).scaleY(1f).setDuration(170L).start()
            velocityTracker?.recycle(); velocityTracker = null
            if (dragging) drag(0, 0, true)
            true
        }
        else -> false
    }

    internal fun setDocked(value: Boolean) {
        if (docked == value) return
        docked = value
        dockButton.setImageResource(if (value) R.drawable.ic_floating_restore else R.drawable.ic_floating_dock)
        dockButton.contentDescription = context.getString(if (value) R.string.floating_progress_restore else R.string.floating_progress_tuck)
        dockButton.tooltipText = dockButton.contentDescription
        if (!expanded) transition()
    }

    internal fun setExpanded(value: Boolean) {
        if (expanded == value) return
        expanded = value
        if (!value && supplementMode) setSupplementMode(false) else transition()
    }

    private val showIme = Runnable {
        if (supplementMode && isAttachedToWindow) {
            context.getSystemService(InputMethodManager::class.java)?.showSoftInput(supplementInput, 0)
        }
    }
    private val releaseFocus = Runnable { if (!supplementMode) onFocusableChanged(false) }

    internal fun setSupplementMode(enabled: Boolean) {
        if (retired || supplementMode == enabled || (enabled && (attention || task?.canSupplement != true || supplement == null))) return
        removeCallbacks(showIme)
        removeCallbacks(releaseFocus)
        supplementMode = enabled
        if (enabled) {
            expanded = true
            onFocusableChanged(true)
            transition()
            supplementInput.requestFocus()
            post(showIme)
        } else {
            context.getSystemService(InputMethodManager::class.java)?.hideSoftInputFromWindow(supplementInput.windowToken, 0)
            supplementInput.clearFocus()
            supplementInput.setText("")
            transition()
            if (isAttachedToWindow) postDelayed(releaseFocus, 80L) else releaseFocus.run()
        }
    }

    private fun submitSupplement() {
        if (!supplementMode) return
        val owner = task?.takeIf { it.canSupplement && !it.needsAttention && !it.monitoring } ?: return
        val text = supplementInput.text?.toString()?.trim().orEmpty()
        if (text.isBlank() || !sendSupplementButton.isEnabled) return
        setExpanded(false)
        supplement?.invoke(FloatingSupplement(owner.taskId, text))
    }

    fun bind(value: FloatingTask) {
        val previous = task
        if (previous == value) return
        val switched = previous?.taskId != value.taskId
        if (switched) {
            // Retire any queued click before exposing a different conversation's controls.
            cancelPendingInputEvents()
            listOf(status, pauseButton, supplementButton, openButton, dockButton, stopButton, sendSupplementButton).forEach {
                it.isPressed = false
            }
            if (velocityTracker != null) {
                animate().cancel()
                alpha = 1f
                scaleX = 1f
                scaleY = 1f
            }
            velocityTracker?.recycle()
            velocityTracker = null
        }
        if (supplementMode && (switched || !value.canSupplement || value.needsAttention)) setSupplementMode(false)
        task = value
        if (value.virtualDisplay && virtualPreview == null) {
            virtualPreview = VirtualDisplayPreviewPanel(context).also { panel ->
                panel.onThumbnailChanged = { microThumb.setImageBitmap(it) }
                body.addView(panel, 0, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT, 1f))
            }
        }
        if (switched || !virtual) microThumb.setImageDrawable(null)
        val text = value.control?.let { context.getString(it.statusLabel(value.pause)) } ?: when (value.phase) {
            TaskPhase.TOOL -> if (value.monitoring) context.getString(if (isDelegationPresence(value.taskId))
                R.string.chat_background_delegation else R.string.chat_wakeup_codex_watching)
                else localizedToolTitle(context, value.toolName, value.builtinToolKey)
                .ifBlank { context.getString(R.string.floating_progress_model) }
            TaskPhase.APPROVAL -> context.getString(R.string.floating_progress_approval)
            TaskPhase.RECOVERY -> context.getString(R.string.floating_progress_recovery)
            else -> context.getString(R.string.floating_progress_model)
        }
        setTitle(text, animate = !switched && animateChanges)
        val sub = if (value.pause != null) "" else if (value.control != null) {
            value.builtinToolKey?.takeIf { value.phase == TaskPhase.TOOL && it.startsWith("host/") }
                ?.let { localizedToolTitle(context, value.toolName, it) }.orEmpty()
        } else value.subtitle.trim().takeUnless { value.needsAttention }.orEmpty()
        if (sub.isNotEmpty()) {
            if (subtitle.text != sub) subtitle.text = sub
            if (subtitle.visibility != VISIBLE) {
                subtitle.visibility = VISIBLE
                if (animateChanges && !switched) {
                    subtitle.alpha = 0f
                    subtitle.animate().alpha(1f).setDuration(220L).start()
                } else subtitle.alpha = 1f
            }
        } else {
            subtitle.animate().cancel()
            subtitle.text = ""
            subtitle.visibility = GONE
        }
        status.maxLines = if (attention) 4 else if (resources.configuration.fontScale >= 1.3f) 2 else 1
        status.minHeight = if (attention) context.dp(48) else 0
        status.contentDescription = context.getString(
            if (attention) R.string.floating_progress_open else R.string.floating_progress_toggle, text,
        )
        header.contentDescription = status.contentDescription
        if (previous?.needsAttention != attention || previous.pause != value.pause) updateAccent()
        if (previous?.pause != value.pause || previous?.canPause != value.canPause) {
            stopButton.cancelPendingInputEvents()
            stopButton.isPressed = false
            pauseButton.cancelPendingInputEvents()
            pauseButton.isPressed = false
            updateButtons()
        }
        if (switched || previous.virtualDisplay != virtual || previous.needsAttention != attention) {
            transition(animate = !switched)
        } else if (previous.canSupplement != value.canSupplement || previous.monitoring != value.monitoring) {
            updateButtons()
        }
    }

    private fun setTitle(text: String, animate: Boolean) {
        if (status.text == text && animate) return
        oldTitle.animate().cancel()
        status.animate().cancel()
        if (animate && status.text.isNotBlank() && !mini) {
            val offset = status.lineHeight / 2f
            oldTitle.text = status.text
            oldTitle.maxLines = status.maxLines
            oldTitle.alpha = status.alpha
            oldTitle.translationY = status.translationY
            oldTitle.visibility = VISIBLE
            oldTitle.animate().alpha(0f).translationY(-offset).setDuration(170L).withEndAction {
                oldTitle.visibility = GONE
                oldTitle.text = ""
            }.start()
            status.alpha = 0f
            status.translationY = offset
            status.animate().alpha(1f).translationY(0f).setDuration(220L).start()
        } else {
            oldTitle.visibility = GONE
            oldTitle.text = ""
            status.alpha = 1f
            status.translationY = 0f
        }
        status.text = text
    }

    private fun updateButtons() {
        val pause = task?.pause
        pauseButton.visibility = if (task?.canPause == true) VISIBLE else GONE
        pauseButton.isEnabled = pause != ScreenPause.PAUSING
        pauseButton.alpha = if (pauseButton.isEnabled) 1f else 0.42f
        pauseButton.contentDescription = context.getString(pause.actionLabel())
        pauseButton.tooltipText = pauseButton.contentDescription
        pauseButton.setImageResource(if (pause == ScreenPause.PAUSED) R.drawable.ic_floating_resume else R.drawable.ic_floating_pause)
        stopButton.visibility = if (task?.monitoring == true || task?.canPause == true) GONE else VISIBLE
        supplementButton.visibility = if (supplement != null && !attention && task?.canSupplement == true) VISIBLE else GONE
        openButton.visibility = if (attention) GONE else VISIBLE
        dockButton.visibility = openButton.visibility
    }

    private var morph: ValueAnimator? = null
    private var fraction = 1f
    private var fromWidth = 0
    private var fromHeight = 0
    private var fromCorner = 0f
    private var miniProgress = 0f
    private var holdWideLayout = false

    /** Measure the final contents at their stable width. Only the outer bounds interpolate,
     * so neither the headline nor the controls reflow while the window changes size. */
    private fun transition(animate: Boolean = true) {
        morph?.removeAllListeners()
        morph?.cancel()
        morph = null
        val moving = animate && animateChanges
        fromWidth = width
        fromHeight = height
        fromCorner = surface.cornerRadius
        val wasVisible = body.visibility == VISIBLE
        val fromMini = miniProgress
        holdWideLayout = moving && mini && fromWidth > context.dp(48)
        val fromAlpha = if (wasVisible && (supplementPanel.visibility == VISIBLE) == supplementMode) body.alpha else 0f
        val toAlpha = if (showBody) 1f else 0f
        val keepBody = moving && wasVisible && !showBody
        updateButtons()
        controlsRow.visibility = if (supplementMode) GONE else VISIBLE
        supplementPanel.visibility = if (supplementMode) VISIBLE else GONE
        body.visibility = if (showBody || keepBody) VISIBLE else GONE
        virtualPreview?.bind(taskId.takeIf { virtual }, expanded && !supplementMode, keepBody)
        val pip = mini && virtual
        header.importantForAccessibility = if (mini) IMPORTANT_FOR_ACCESSIBILITY_YES else IMPORTANT_FOR_ACCESSIBILITY_NO
        header.isClickable = mini
        val inset = if (!mini && resources.configuration.fontScale >= 1.3f) context.dp(7) else 0
        val compactHeader = mini && (!holdWideLayout || pip)
        header.setPadding(if (compactHeader) 0 else context.dp(13), inset, when {
            compactHeader -> 0
            virtual && !showBody -> context.dp(10)
            else -> context.dp(16)
        }, inset)
        header.gravity = if (compactHeader) Gravity.CENTER else Gravity.CENTER_VERTICAL
        textColumn.visibility = if (compactHeader) GONE else VISIBLE
        indicator.visibility = if (pip) GONE else VISIBLE
        microThumb.visibility = if (virtual && !showBody) VISIBLE else GONE
        microThumb.scaleType = if (pip) ImageView.ScaleType.FIT_CENTER else ImageView.ScaleType.CENTER_CROP
        microThumb.layoutParams = LayoutParams(context.dp(if (pip) 48 else 18), context.dp(if (pip) 86 else 32)).apply {
            marginStart = if (pip) 0 else context.dp(8)
        }
        microThumb.background = GradientDrawable().apply {
            setColor(palette.surfaceInput)
            cornerRadius = context.dp(if (pip) 14 else 6).toFloat()
            setStroke(context.dp(1), palette.border)
        }
        fun frame(t: Float) {
            fraction = t
            miniProgress = fromMini + ((if (mini) 1f else 0f) - fromMini) * t
            textColumn.alpha = (1f - miniProgress * 2.5f).coerceIn(0f, 1f)
            val fade = if (showBody) ((t - 0.20f) / 0.70f).coerceIn(0f, 1f) else (t * 1.8f).coerceAtMost(1f)
            body.alpha = fromAlpha + (toAlpha - fromAlpha) * fade
            body.translationY = (body.alpha - 1f) * context.dp(6)
            requestLayout()
        }
        if (!moving) {
            frame(1f)
            return
        }
        frame(0f)
        morph = capsuleSpring().apply {
            addUpdateListener { frame(it.animatedValue as Float) }
            addListener(object : AnimatorListenerAdapter() {
                override fun onAnimationEnd(animation: Animator) {
                    morph = null
                    if (holdWideLayout) {
                        holdWideLayout = false
                        textColumn.visibility = GONE
                        header.setPadding(0, 0, 0, 0)
                        header.gravity = Gravity.CENTER
                    }
                    if (!showBody) {
                        body.visibility = GONE
                        virtualPreview?.bind(taskId.takeIf { virtual }, false)
                    }
                }
            })
            start()
        }
    }

    override fun onInterceptTouchEvent(event: MotionEvent): Boolean {
        if (event.actionMasked == MotionEvent.ACTION_DOWN && event.y >= header.bottom &&
            (!showBody || body.alpha < 0.85f)) return true
        return super.onInterceptTouchEvent(event)
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val screen = resources.configuration.screenWidthDp.takeIf { it > 0 }?.let(context::dp)
            ?: resources.displayMetrics.widthPixels
        val mode = MeasureSpec.getMode(widthMeasureSpec)
        val limit = if (mode == MeasureSpec.UNSPECIFIED) screen else minOf(screen, MeasureSpec.getSize(widthMeasureSpec))
        val preferred = when {
            mini -> 48
            virtual && showBody -> 296
            virtual -> 264
            attention || resources.configuration.fontScale >= 1.3f -> 296
            else -> 248
        }
        val width = if (mode == MeasureSpec.EXACTLY) limit else minOf(context.dp(preferred),
            (limit - context.dp(24)).coerceAtLeast(minOf(limit, context.dp(200))))
        val contentWidth = if (holdWideLayout) maxOf(width, fromWidth) else width
        super.onMeasure(MeasureSpec.makeMeasureSpec(contentWidth, MeasureSpec.EXACTLY), heightMeasureSpec)
        val height = if (showBody) measuredHeight else header.measuredHeight
        val corner = context.dp(when {
            mini && virtual -> 14
            showBody && virtual -> 28
            else -> 24
        }).toFloat()
        surface.cornerRadius = fromCorner + (corner - fromCorner) * fraction
        setMeasuredDimension((fromWidth + (width - fromWidth) * fraction).roundToInt().coerceIn(1, limit.coerceAtLeast(1)),
            resolveSize((fromHeight + (height - fromHeight) * fraction).roundToInt(), heightMeasureSpec))
    }

    override fun onLayout(changed: Boolean, left: Int, top: Int, right: Int, bottom: Int) {
        super.onLayout(changed, left, top, right, bottom)
        // Keep the spinner in view as the text moves away and the side orb takes its place.
        indicator.translationX = (header.width / 2f - indicator.left - indicator.width / 2f) * miniProgress
        val ratio = (width.toFloat() / header.width.coerceAtLeast(1)).coerceAtMost(1f)
        textColumn.pivotX = textColumn.width / 2f
        textColumn.scaleX = ratio
        textColumn.scaleY = ratio
        body.pivotX = body.width / 2f
        body.pivotY = 0f
        val available = (height - header.height).coerceAtLeast(0).toFloat() / body.height.coerceAtLeast(1)
        body.scaleX = minOf(ratio, 0.70f + 0.30f * body.alpha, available.coerceIn(0.42f, 1f))
        body.scaleY = body.scaleX
    }

    internal fun retireSupplement() {
        // Capture restoration owns its own draft copy. Retired views cannot submit it.
        retired = true
        supplementMode = false
        supplementInput.text?.clear()
        removeCallbacks(showIme)
        removeCallbacks(releaseFocus)
        onFocusableChanged = {}
    }

    override fun onDetachedFromWindow() {
        removeCallbacks(showIme)
        removeCallbacks(releaseFocus)
        morph?.removeAllListeners()
        morph?.cancel()
        morph = null
        oldTitle.animate().cancel()
        status.animate().cancel()
        subtitle.animate().cancel()
        velocityTracker?.recycle()
        velocityTracker = null
        super.onDetachedFromWindow()
    }
}
