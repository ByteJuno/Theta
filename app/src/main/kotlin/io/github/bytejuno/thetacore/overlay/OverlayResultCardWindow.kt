package io.github.bytejuno.thetacore.overlay

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.res.ColorStateList
import android.content.res.Configuration
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.RippleDrawable
import android.text.TextUtils
import android.view.Gravity
import android.view.View
import android.view.WindowManager
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import io.github.bytejuno.thetacore.R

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

    val isVisible: Boolean get() = view != null

    fun show(payload: OverlayResultPayload) {
        dismiss()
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
            val widthPx = (resolved.context.resources.displayMetrics.widthPixels - resolved.context.dp(24))
                .coerceAtMost(resolved.context.dp(420))
                .coerceAtLeast(resolved.context.dp(260))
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
                y = resolved.context.dp(16)
                setTitle(resolved.context.getString(R.string.floating_progress_title))
            }
            resolved.manager.addView(created, params)
            host = resolved
            view = created
        } catch (error: RuntimeException) {
            android.util.Log.w("ThetaOverlay", "Result card unavailable: ${error.javaClass.simpleName}")
            dismiss()
        }
    }

    fun dismiss() {
        val current = view ?: return
        val manager = host?.manager
        view = null
        host = null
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
    private val dark = palette.dark

    init {
        orientation = VERTICAL
        elevation = context.dp(14).toFloat()
        setPadding(context.dp(18), context.dp(16), context.dp(18), context.dp(16))
        background = GradientDrawable().apply {
            setColor(palette.surface)
            cornerRadius = context.dp(palette.cardCornerDp).toFloat()
            setStroke(context.dp(1).coerceAtLeast(1), palette.border)
        }

        // Header: status dot + title + Copy button
        val header = LinearLayout(context).apply {
            orientation = HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        val dot = View(context).apply {
            background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(if (payload.failed) palette.error else palette.success)
            }
        }
        header.addView(dot, LayoutParams(context.dp(10), context.dp(10)).apply { marginEnd = context.dp(10) })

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
            val clipboard = context.getSystemService(ClipboardManager::class.java)
            clipboard?.setPrimaryClip(ClipData.newPlainText(payload.title, payload.body))
            copyButton.text = context.getString(R.string.floating_result_copied)
        }
        header.addView(copyButton, LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT))
        addView(header, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply {
            bottomMargin = context.dp(12)
        })

        // Scrollable reply body (bounded height ~36% of screen height)
        val maxBodyHeight = (resources.displayMetrics.heightPixels * 0.36f).toInt().coerceAtLeast(context.dp(120))
        val scroll = object : ScrollView(context) {
            override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
                val available = if (View.MeasureSpec.getMode(heightMeasureSpec) == View.MeasureSpec.UNSPECIFIED) {
                    maxBodyHeight
                } else minOf(View.MeasureSpec.getSize(heightMeasureSpec), maxBodyHeight)
                super.onMeasure(widthMeasureSpec, View.MeasureSpec.makeMeasureSpec(available, View.MeasureSpec.AT_MOST))
            }

        }.apply { isVerticalScrollBarEnabled = true }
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

        // Footer: Done + Open Theta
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
        footer.addView(doneButton, LayoutParams(0, context.dp(48), 1f).apply { marginEnd = context.dp(10) })
        footer.addView(openButton, LayoutParams(0, context.dp(48), 1f))
        addView(footer, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        alpha = 0f
        translationY = context.dp(24).toFloat()
        animate().alpha(1f).translationY(0f).setDuration(240L).start()
    }

    override fun onDetachedFromWindow() {
        animate().cancel()
        super.onDetachedFromWindow()
    }

    private fun stylePillButton(button: Button, label: String, bgColor: Int, textColor: Int, onClick: () -> Unit) {
        val radius = context.dp(palette.buttonCornerDp).toFloat()
        val content = GradientDrawable().apply {
            setColor(bgColor)
            cornerRadius = radius
            setStroke(context.dp(1).coerceAtLeast(1), palette.border)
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
            maxLines = 1
            isSingleLine = true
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
}
