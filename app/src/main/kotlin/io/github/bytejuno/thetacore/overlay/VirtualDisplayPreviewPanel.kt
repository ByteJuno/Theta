package io.github.bytejuno.thetacore.overlay

import android.annotation.SuppressLint
import android.view.Gravity
import android.graphics.drawable.RippleDrawable
import android.graphics.drawable.GradientDrawable
import android.animation.ValueAnimator
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.content.res.ColorStateList
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Matrix
import android.graphics.RectF
import android.os.PowerManager
import android.os.SystemClock
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.widget.Button
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import io.github.bytejuno.thetacore.R
import io.github.bytejuno.thetacore.screen.virtualdisplay.*
import kotlinx.coroutines.*
import kotlin.math.hypot
import kotlin.math.roundToInt

/** The window owns pixels and observation; the runtime owns the privileged display. */
internal class VirtualDisplayPreviewPanel(context: Context) : LinearLayout(context) {
    private val runtime = VirtualDisplayRuntime.get(context)
    private var palette = resolveOverlayThemePalette(context)
    private val density = context.resources.displayMetrics.density
    private var pulse: ValueAnimator? = null
    private var touch: VirtualTouchEvent? = null
    private var strength = 0f
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply { strokeCap = Paint.Cap.ROUND }
    // This preview is drawn in a platform-themed overlay.
    @SuppressLint("AppCompatCustomView")
    internal val image: ImageView = object : ImageView(context) {
        override fun onDraw(canvas: Canvas) {
            super.onDraw(canvas)
            val effect = touch ?: return
            if (strength <= 0f) return
            val rect = drawnImageRect() ?: return
            val x = rect.left + effect.x2 * rect.width()
            val y = rect.top + effect.y2 * rect.height()
            paint.color = palette.primary
            paint.alpha = (strength * 210).roundToInt()
            paint.style = Paint.Style.STROKE
            paint.strokeWidth = density * 2.5f
            if (effect.isSwipe) {
                canvas.drawLine(rect.left + effect.x1 * rect.width(), rect.top + effect.y1 * rect.height(), x, y, paint)
            } else {
                canvas.drawCircle(x, y, (6f + (1f - strength) * 12f) * density, paint)
            }
            paint.style = Paint.Style.FILL
            canvas.drawCircle(x, y, 3.5f * density, paint)
        }
    }.apply {
        scaleType = ImageView.ScaleType.FIT_CENTER
        contentDescription = context.getString(R.string.virtual_preview_label)
    }
    var onThumbnailChanged: ((Bitmap?) -> Unit)? = null
    internal val notice = TextView(context).apply {
        textSize = 12f
        gravity = Gravity.CENTER
        setText(R.string.virtual_preview_loading)
        setPadding(context.dp(8), context.dp(6), context.dp(8), context.dp(6))
    }
    internal val takeover = Button(context).apply {
        text = context.getString(R.string.virtual_takeover)
        textSize = 12f
        isAllCaps = false
        minHeight = context.dp(48)
        minimumHeight = context.dp(48)
        gravity = Gravity.CENTER
        stateListAnimator = null
        elevation = 0f
    }
    private var bitmap: Bitmap? = null
    private var scope: CoroutineScope? = null
    private var preview: VirtualDisplayPreview? = null
    private var runId: String? = null
    private var expanded = false
    private var busy = false
    private var state = VirtualDisplayState()
    private val power = context.getSystemService(PowerManager::class.java)
    private val screen = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) { refresh() }
    }
    private fun drawnImageRect(): RectF? {
        val drawable = image.drawable ?: return null
        val dw = drawable.intrinsicWidth.toFloat()
        val dh = drawable.intrinsicHeight.toFloat()
        if (dw <= 0f || dh <= 0f) return null
        val rect = RectF(0f, 0f, dw, dh)
        val matrix = Matrix(image.imageMatrix)
        matrix.mapRect(rect)
        rect.offset(image.paddingLeft.toFloat(), image.paddingTop.toFloat())
        return if (rect.width() > 0f && rect.height() > 0f) rect else null
    }
    @android.annotation.SuppressLint("ClickableViewAccessibility")
    private fun installPreviewTouch() {
        val touchSlop = ViewConfiguration.get(context).scaledTouchSlop.toFloat()
        val longPressTimeout = ViewConfiguration.getLongPressTimeout().toLong()
        var startX = 0f
        var startY = 0f
        var downAt = 0L
        var downGeneration = 0L
        var dragged = false
        var rect: RectF? = null
        image.setOnTouchListener { _, event ->
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    val active = expanded && notice.visibility == GONE && isCurrent()
                    val bounds = if (active) drawnImageRect() else null
                    if (bounds == null || !bounds.contains(event.x, event.y)) {
                        rect = null
                        return@setOnTouchListener false
                    }
                    rect = bounds
                    downGeneration = state.generation
                    startX = event.x
                    startY = event.y
                    downAt = SystemClock.uptimeMillis()
                    dragged = false
                    true
                }
                MotionEvent.ACTION_MOVE -> {
                    if (rect == null) return@setOnTouchListener false
                    if (hypot(event.x - startX, event.y - startY) > touchSlop) dragged = true
                    true
                }
                MotionEvent.ACTION_UP -> {
                    val bounds = rect ?: return@setOnTouchListener false
                    if (!isCurrent() || !expanded || notice.visibility != GONE) return@setOnTouchListener false
                    rect = null
                    val generation = downGeneration
                    val wasDragged = dragged
                    val elapsed = (SystemClock.uptimeMillis() - downAt).toInt()
                    val nx1 = ((startX - bounds.left) / bounds.width()).coerceIn(0f, 1f)
                    val ny1 = ((startY - bounds.top) / bounds.height()).coerceIn(0f, 1f)
                    val nx2 = ((event.x - bounds.left) / bounds.width()).coerceIn(0f, 1f)
                    val ny2 = ((event.y - bounds.top) / bounds.height()).coerceIn(0f, 1f)
                    scope?.launch {
                        val ok = if (wasDragged) {
                            runtime.session.injectUserSwipe(generation, nx1, ny1, nx2, ny2, elapsed.coerceIn(180, 900))
                        } else {
                            runtime.session.injectUserTap(generation, nx2, ny2, elapsed >= longPressTimeout)
                        }
                        if (ok) preview?.refreshNow()
                    }
                    true
                }
                MotionEvent.ACTION_CANCEL -> {
                    rect = null
                    false
                }
                else -> rect != null
            }
        }
    }
    private val previewFrame = object : android.widget.FrameLayout(context) {
        private val mask = Path()
        override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
            super.onSizeChanged(w, h, oldw, oldh)
            val r = context.dp(18).toFloat()
            mask.reset()
            mask.addRoundRect(0f, 0f, w.toFloat(), h.toFloat(), r, r, Path.Direction.CW)
        }

        override fun dispatchDraw(canvas: Canvas) {
            val save = canvas.save()
            canvas.clipPath(mask)
            super.dispatchDraw(canvas)
            canvas.restoreToCount(save)
        }

        override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
            val size = runtime.session.size
            val aspect = bitmap?.let { it.width.toFloat() / it.height } ?: (size.width.toFloat() / size.height)
            val maxHeight = minOf(context.dp(336), MeasureSpec.getSize(heightMeasureSpec))
            val w = minOf(MeasureSpec.getSize(widthMeasureSpec), (maxHeight * aspect).roundToInt())
            val h = minOf(maxHeight, (w / aspect).roundToInt())
            val frameWidth = if (notice.visibility == VISIBLE) {
                maxOf(w, minOf(MeasureSpec.getSize(widthMeasureSpec), context.dp(160)))
            } else w
            super.onMeasure(MeasureSpec.makeMeasureSpec(frameWidth, MeasureSpec.EXACTLY), MeasureSpec.makeMeasureSpec(h, MeasureSpec.EXACTLY))
        }
    }

    fun applyTheme(next: OverlayThemePalette) {
        palette = next
        notice.setTextColor(next.onSurfaceVariant)
        takeover.setTextColor(ColorStateList(
            arrayOf(intArrayOf(-android.R.attr.state_enabled), intArrayOf()),
            intArrayOf(next.disabledForeground(next.primary), next.primary),
        ))
        val pill = GradientDrawable().apply {
            cornerRadius = context.dp(16).toFloat()
            setColor(next.surfaceHigh)
        }
        takeover.background = android.graphics.drawable.InsetDrawable(
            RippleDrawable(ColorStateList.valueOf(next.ripple()), pill, null), 0, context.dp(8), 0, context.dp(8),
        )
        takeover.setPadding(context.dp(14), 0, context.dp(14), 0)
        previewFrame.background = GradientDrawable().apply {
            setColor(next.surfaceInput)
            cornerRadius = context.dp(18).toFloat()
            setStroke((next.borderWidthDp * density).roundToInt().coerceAtLeast(1), next.border)
        }
        notice.setBackgroundColor(next.surfaceInput)
    }

    init {
        orientation = VERTICAL
        gravity = Gravity.CENTER_HORIZONTAL
        setPadding(context.dp(12), context.dp(4), context.dp(12), 0)
        previewFrame.addView(image, LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT)
        previewFrame.addView(notice, LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT)
        addView(previewFrame, LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT, 1f))
        installPreviewTouch()
        applyTheme(palette)
        addView(takeover, LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT).apply { topMargin = context.dp(3) })
        takeover.setOnClickListener {
            val expected = state
            if (!busy && expanded && isCurrent()) {
                busy = true; refresh()
                scope?.launch {
                    try {
                        if (!virtualDisplayTakeover(context, runtime.session).act(expected, true)) {
                            android.widget.Toast.makeText(context, R.string.virtual_takeover_failed, android.widget.Toast.LENGTH_LONG).show()
                        }
                    } finally { busy = false; refresh() }
                }
            }
        }
    }
    fun bind(taskId: String?, show: Boolean, retainUntilCollapsed: Boolean = false) {
        if (runId != taskId) showFrame(null)
        runId = taskId
        expanded = show
        retaining = retainUntilCollapsed
        refresh()
    }

    private fun isCurrent() = runId != null && state.displayId != null && state.executionId == runId && !state.closing

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        val owner = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
        scope = owner
        // preview() already publishes the frame. Decode it once, off the main thread, for both sizes.
        preview = VirtualDisplayPreview(owner, { generation ->
            withContext(NonCancellable + Dispatchers.IO) { runtime.session.preview(generation) }
        }, {}, {
            notice.setText(R.string.virtual_preview_failed)
            notice.visibility = VISIBLE
        })
        context.registerReceiver(screen, IntentFilter().apply {
            addAction(Intent.ACTION_SCREEN_ON); addAction(Intent.ACTION_SCREEN_OFF)
        }, Context.RECEIVER_NOT_EXPORTED)
        owner.launch {
            runtime.session.state.collect {
                if (state.generation != it.generation) showFrame(null)
                state = it
                refresh()
            }
        }
        owner.launch {
            var previous = runtime.session.touchEvent.value?.sequence
            runtime.session.touchEvent.collect { event ->
                if (event != null && event.sequence != previous && expanded && isCurrent() && ValueAnimator.areAnimatorsEnabled()) {
                    pulse?.cancel()
                    touch = event
                    pulse = ValueAnimator.ofFloat(1f, 0f).apply {
                        duration = 380L
                        addUpdateListener { strength = it.animatedValue as Float; image.invalidate() }
                        start()
                    }
                }
                previous = event?.sequence
            }
        }
    }
    override fun onDetachedFromWindow() {
        context.unregisterReceiver(screen)
        preview?.close(); preview = null
        scope?.cancel(); scope = null
        frames = null
        pulse?.cancel(); pulse = null
        showFrame(null)
        super.onDetachedFromWindow()
    }

    private var frames: Job? = null
    private var retaining = false
    private fun refresh() {
        val active = isCurrent()
        visibility = if (active && (expanded || retaining)) VISIBLE else GONE
        takeover.isEnabled = active && !busy && state.activePackageName != null
        val observing = active && power?.isInteractive == true
        preview?.update(state.generation.takeIf { active }, expanded, observing)
        if (!observing) {
            frames?.cancel(); frames = null
            showFrame(null)
        } else if (frames == null) {
            frames = scope?.launch {
                runtime.session.latestFrame.collect { frame ->
                    if (frame == null) {
                        showFrame(null)
                        return@collect
                    }
                    val generation = state.generation
                    val decoded = withContext(Dispatchers.Default) { decodeFrameBitmap(frame) }
                    val current = runtime.session.state.value
                    if (generation != current.generation || current.executionId != runId || !isCurrent()) {
                        decoded?.recycle()
                    } else applyDecodedFrame(frame, decoded)
                }
            }
        }
    }
    private fun decodeFrameBitmap(frame: CaptureFrame): Bitmap? {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(frame.jpeg, 0, frame.jpeg.size, bounds)
        if (bounds.outWidth !in 1..4096 || bounds.outHeight !in 1..4096) return null
        val options = BitmapFactory.Options().apply {
            inSampleSize = 1
            while (maxOf(bounds.outWidth, bounds.outHeight) / inSampleSize > 800) inSampleSize *= 2
        }
        return BitmapFactory.decodeByteArray(frame.jpeg, 0, frame.jpeg.size, options)
    }

    private fun applyDecodedFrame(frame: CaptureFrame?, next: Bitmap?) {
        if (frame == null) { touch = null; strength = 0f }
        image.visibility = if (next == null) View.GONE else View.VISIBLE
        if (next == null) image.setImageDrawable(null) else image.setImageBitmap(next)
        onThumbnailChanged?.invoke(next.takeUnless { frame?.isLikelyProtectedBlackFrame == true })
        val previous = bitmap
        bitmap = next
        previous?.recycle()
        notice.visibility = if (frame == null || next == null || frame.isLikelyProtectedBlackFrame) View.VISIBLE else View.GONE
        notice.setText(when {
            frame?.isLikelyProtectedBlackFrame == true -> R.string.virtual_preview_secure
            frame != null && next == null -> R.string.virtual_preview_failed
            else -> R.string.virtual_preview_loading
        })
    }

    internal fun showFrame(frame: CaptureFrame?) {
        val next = frame?.let(::decodeFrameBitmap)
        applyDecodedFrame(frame, next)
    }
}
