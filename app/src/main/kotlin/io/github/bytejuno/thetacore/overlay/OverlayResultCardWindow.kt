package io.github.bytejuno.thetacore.overlay

import android.animation.Animator
import android.animation.AnimatorListenerAdapter
import android.animation.ValueAnimator
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.RippleDrawable
import android.os.Handler
import android.os.Looper
import android.text.TextUtils
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.WindowInsets
import android.view.WindowManager
import android.view.animation.DecelerateInterpolator
import android.widget.Button
import android.widget.ImageButton
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.window.OnBackInvokedCallback
import android.window.OnBackInvokedDispatcher
import io.github.bytejuno.thetacore.R
import kotlin.math.abs
import kotlin.math.roundToInt

internal data class OverlayResultPayload(
    val sessionId: String,
    val title: String,
    val body: String,
    val failed: Boolean,
)

/**
 * Bottom result card shown after an external/screen-control task finishes while Theta is in the background,
 * letting the user read or copy the answer directly without switching apps.
 */
internal class OverlayResultCardWindow(
    private val context: Context,
    private val onOpenTheta: (String) -> Unit,
) {
    private var host: OverlayWindowHost? = null
    private var view: OverlayResultCardView? = null
    private var dismissing = false

    val isVisible: Boolean get() = view != null

    fun show(payload: OverlayResultPayload) {
        dismissImmediate()
        try {
            val resolved = resolveOverlayHost(context)
            val created = OverlayResultCardView(
                context = resolved.context,
                payload = payload,
                onDismiss = ::dismiss,
                // Keep the window until a primary-screen activity actually starts. A blocked
                // background launch must not discard the result or the retry button.
                onOpen = { onOpenTheta(payload.sessionId) },
            )
            val metrics = resolved.manager.currentWindowMetrics
            val safe = metrics.windowInsets.getInsetsIgnoringVisibility(WindowInsets.Type.systemBars() or WindowInsets.Type.displayCutout())
            val navBottom = safe.bottom
            val widthPx = (metrics.bounds.width() - safe.left - safe.right - resolved.context.dp(24))
                .coerceIn(1, resolved.context.dp(420))
            val params = WindowManager.LayoutParams(
                widthPx,
                WindowManager.LayoutParams.WRAP_CONTENT,
                resolved.windowType,
                WindowManager.LayoutParams.FLAG_HARDWARE_ACCELERATED or
                    WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                    WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL,
                PixelFormat.TRANSLUCENT,
            ).apply {
                gravity = Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL
                x = 0
                y = navBottom + resolved.context.dp(16)
                windowAnimations = 0
                setTitle(resolved.context.getString(R.string.floating_progress_title))
            }
            resolved.manager.addView(created, params)
            host = resolved
            view = created
            dismissing = false
        } catch (error: RuntimeException) {
            android.util.Log.w("ThetaOverlay", "Result card unavailable: ${error.javaClass.simpleName}")
            dismissImmediate()
        }
    }

    fun dismiss() {
        val current = view ?: return
        if (dismissing) return
        if (!ValueAnimator.areAnimatorsEnabled() || !current.isAttachedToWindow) {
            dismissImmediate()
            return
        }
        dismissing = true
        current.animateExit {
            if (view === current) dismissImmediate()
        }
    }

    private fun dismissImmediate() {
        val current = view ?: return
        val manager = host?.manager
        view = null
        host = null
        dismissing = false
        current.cancelPending()
        try {
            manager?.removeViewImmediate(current)
        } catch (error: RuntimeException) {
            android.util.Log.w("ThetaOverlay", "Result card already detached: ${error.javaClass.simpleName}")
        }
    }
}

internal class OverlayResultCardView(
    context: Context,
    private val payload: OverlayResultPayload,
    private val onDismiss: () -> Unit,
    private val onOpen: () -> Unit,
) : LinearLayout(context) {
    internal val titleView = TextView(context)
    internal val bodyView = TextView(context)
    internal val copyButton = Button(context)
    internal val doneButton = Button(context)
    internal val openButton = Button(context)

    private val palette = resolveOverlayThemePalette(context)
    private val density = context.resources.displayMetrics.density
    private val timerHandler = Handler(Looper.getMainLooper())
    private val autoDismissRunnable = Runnable { onDismiss() }
    private var backCallback: OnBackInvokedCallback? = null
    private val touchSlop = ViewConfiguration.get(context).scaledTouchSlop
    private var dragStartY = 0f
    private var dragMoved = false

    init {
        orientation = VERTICAL
        elevation = context.dp(14).toFloat()
        setPadding(context.dp(16), context.dp(12), context.dp(16), context.dp(16))
        background = GradientDrawable().apply {
            setColor(palette.surface)
            cornerRadius = context.dp(palette.sheetCornerDp).toFloat()
            setStroke((palette.borderWidthDp * density).roundToInt().coerceAtLeast(1), palette.border)
        }

        // Top drag handle for tactile swipe-to-dismiss
        val handleWrap = LinearLayout(context).apply {
            gravity = Gravity.CENTER_HORIZONTAL
            setPadding(0, 0, 0, context.dp(10))
        }
        val handleBar = View(context).apply {
            background = GradientDrawable().apply {
                setColor(OverlayThemePalette.withAlpha(palette.onSurfaceVariant, 0x55))
                cornerRadius = context.dp(2).toFloat()
            }
        }
        handleWrap.addView(handleBar, LayoutParams(context.dp(36), context.dp(4)))
        addView(handleWrap, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))

        // Header: 20dp status icon badge + title + Copy pill
        val header = LinearLayout(context).apply {
            orientation = HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        val badgeColor = if (payload.failed) palette.error else palette.success
        val statusBadge = ImageView(context).apply {
            setImageResource(if (payload.failed) R.drawable.ic_theta_waiting else R.drawable.ic_theta_done)
            imageTintList = ColorStateList.valueOf(badgeColor)
            setPadding(context.dp(3), context.dp(3), context.dp(3), context.dp(3))
            background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(OverlayThemePalette.withAlpha(badgeColor, 0x26))
            }
        }
        header.addView(statusBadge, LayoutParams(context.dp(20), context.dp(20)).apply { marginEnd = context.dp(8) })

        titleView.apply {
            text = payload.title
            maxLines = 2
            ellipsize = TextUtils.TruncateAt.END
            textSize = 15.5f
            typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
            setTextColor(palette.onSurface)
        }
        header.addView(titleView, LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f).apply { marginEnd = context.dp(8) })

        stylePillButton(
            button = copyButton,
            label = context.getString(R.string.floating_result_copy),
            bgColor = palette.surfaceHigh,
            textColor = palette.onSurface,
        ) {
            pauseAutoDismiss()
            val clipboard = context.getSystemService(ClipboardManager::class.java)
            clipboard?.setPrimaryClip(ClipData.newPlainText(payload.title, payload.body))
            copyButton.text = context.getString(R.string.floating_result_copied)
            scheduleAutoDismiss()
        }
        header.addView(copyButton, LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT))
        addView(header, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply {
            bottomMargin = context.dp(12)
        })

        // Scrollable reply body (bounded height ~36% of screen height) with fading edges
        val maxBodyHeight = (resources.displayMetrics.heightPixels * 0.36f).toInt().coerceAtLeast(context.dp(120))
        val scroll = object : ScrollView(context) {
            override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
                val available = if (View.MeasureSpec.getMode(heightMeasureSpec) == View.MeasureSpec.UNSPECIFIED) {
                    maxBodyHeight
                } else minOf(View.MeasureSpec.getSize(heightMeasureSpec), maxBodyHeight)
                super.onMeasure(widthMeasureSpec, View.MeasureSpec.makeMeasureSpec(available, View.MeasureSpec.AT_MOST))
            }
        }.apply {
            isVerticalScrollBarEnabled = true
            isVerticalFadingEdgeEnabled = true
            setFadingEdgeLength(context.dp(18))
            setOnTouchListener { _, event ->
                when (event.actionMasked) {
                    MotionEvent.ACTION_DOWN, MotionEvent.ACTION_MOVE -> pauseAutoDismiss()
                    MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> scheduleAutoDismiss()
                }
                false
            }
        }
        bodyView.apply {
            text = payload.body
            textSize = 14.5f
            setLineSpacing(context.dp(4).toFloat(), 1f)
            setTextColor(palette.onSurfaceVariant)
        }
        scroll.addView(bodyView, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
        // Shrink only the body when space is tight. Never depend on a second layout pass.
        addView(scroll, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT, 1f).apply {
            bottomMargin = context.dp(14)
        })

        // Footer: sleek borderless Done + Open Theta pills
        val footer = LinearLayout(context).apply {
            orientation = HORIZONTAL
            isBaselineAligned = false
            gravity = Gravity.CENTER_VERTICAL
        }
        stylePillButton(
            button = doneButton,
            label = context.getString(R.string.floating_result_done),
            bgColor = palette.surfaceHigh,
            textColor = palette.onSurface,
            onClick = onDismiss,
        )
        stylePillButton(
            button = openButton,
            label = context.getString(R.string.floating_result_open_theta),
            bgColor = palette.primary,
            textColor = palette.onPrimary,
            onClick = onOpen,
        )
        footer.addView(doneButton, LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f).apply { marginEnd = context.dp(8) })
        footer.addView(openButton, LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f))
        addView(footer, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))

        // Vertical swipe-down to dismiss on the handle/header
        handleWrap.setOnTouchListener { _, event -> handleSwipeDismiss(event) }
    }

    private fun handleSwipeDismiss(event: MotionEvent): Boolean = when (event.actionMasked) {
        MotionEvent.ACTION_DOWN -> {
            pauseAutoDismiss()
            dragStartY = event.rawY
            dragMoved = false
            true
        }
        MotionEvent.ACTION_MOVE -> {
            val dy = (event.rawY - dragStartY).coerceAtLeast(0f)
            if (abs(dy) > touchSlop) dragMoved = true
            translationY = dy
            alpha = (1f - dy / context.dp(160).toFloat()).coerceIn(0.2f, 1f)
            true
        }
        MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
            if (translationY > context.dp(64)) {
                onDismiss()
            } else {
                animate().translationY(0f).alpha(1f).setDuration(180L)
                    .setInterpolator(DecelerateInterpolator()).start()
                scheduleAutoDismiss()
            }
            true
        }
        else -> false
    }

    override fun dispatchTouchEvent(ev: MotionEvent): Boolean {
        when (ev.actionMasked) {
            MotionEvent.ACTION_DOWN -> pauseAutoDismiss()
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> scheduleAutoDismiss()
        }
        return super.dispatchTouchEvent(ev)
    }

    private fun pauseAutoDismiss() {
        timerHandler.removeCallbacks(autoDismissRunnable)
    }

    private fun scheduleAutoDismiss() {
        timerHandler.removeCallbacks(autoDismissRunnable)
        timerHandler.postDelayed(autoDismissRunnable, AUTO_DISMISS_MS)
    }

    fun cancelPending() {
        pauseAutoDismiss()
        animate().cancel()
    }

    fun animateExit(onEnd: () -> Unit) {
        pauseAutoDismiss()
        animate().cancel()
        animate().alpha(0f).translationY(context.dp(24).toFloat()).setDuration(200L)
            .setListener(object : AnimatorListenerAdapter() {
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
        alpha = 0f
        translationY = context.dp(24).toFloat()
        animate().alpha(1f).translationY(0f).setDuration(240L)
            .setInterpolator(DecelerateInterpolator()).start()
        scheduleAutoDismiss()
        val callback = OnBackInvokedCallback { onDismiss() }
        backCallback = callback
        runCatching {
            findOnBackInvokedDispatcher()?.registerOnBackInvokedCallback(
                OnBackInvokedDispatcher.PRIORITY_DEFAULT,
                callback,
            )
        }
    }

    override fun onDetachedFromWindow() {
        backCallback?.let { cb ->
            runCatching { findOnBackInvokedDispatcher()?.unregisterOnBackInvokedCallback(cb) }
        }
        backCallback = null
        cancelPending()
        super.onDetachedFromWindow()
    }

    private fun stylePillButton(button: Button, label: String, bgColor: Int, textColor: Int, onClick: () -> Unit) {
        val radius = context.dp(palette.buttonCornerDp).toFloat()
        val content = GradientDrawable().apply {
            setColor(bgColor)
            cornerRadius = radius
        }
        val mask = GradientDrawable().apply {
            setColor(Color.WHITE)
            cornerRadius = radius
        }
        val ripple = palette.ripple(neutral = textColor != palette.onPrimary)
        button.apply {
            text = label
            textSize = 13.5f
            typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
            isAllCaps = false
            maxLines = 2
            ellipsize = TextUtils.TruncateAt.END
            includeFontPadding = false
            gravity = Gravity.CENTER
            stateListAnimator = null
            elevation = 0f
            minHeight = context.dp(48); minimumHeight = context.dp(48)
            setPadding(context.dp(14), 0, context.dp(14), 0)
            setTextColor(textColor)
            background = RippleDrawable(ColorStateList.valueOf(ripple), content, mask)
            setOnClickListener { onClick() }
        }
    }

    private companion object {
        const val AUTO_DISMISS_MS = 8_000L
    }
}
