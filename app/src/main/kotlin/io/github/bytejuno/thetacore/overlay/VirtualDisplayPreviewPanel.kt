package io.github.bytejuno.thetacore.overlay

import android.view.Gravity
import android.graphics.drawable.RippleDrawable
import android.graphics.drawable.GradientDrawable
import android.graphics.Color
import android.content.res.Configuration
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

/** The window owns pixels and observation; the runtime owns the privileged display. */
internal class VirtualDisplayPreviewPanel(context: Context) : LinearLayout(context) {
    private val runtime = VirtualDisplayRuntime.get(context)
    private val image = ImageView(context).apply {
        visibility = View.GONE
        scaleType = ImageView.ScaleType.FIT_CENTER
        contentDescription = context.getString(R.string.virtual_preview_label)
    }
    internal val notice = TextView(context).apply {
        textSize = 13f
        val dark = resources.configuration.uiMode and android.content.res.Configuration.UI_MODE_NIGHT_MASK ==
            android.content.res.Configuration.UI_MODE_NIGHT_YES
        setTextColor(if (dark) android.graphics.Color.rgb(237, 237, 244) else android.graphics.Color.rgb(24, 27, 36))
    }
    internal val takeover = Button(context).apply {
        val dark = resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK == Configuration.UI_MODE_NIGHT_YES
        text = context.getString(R.string.virtual_takeover)
        isAllCaps = false
        minHeight = context.dp(48)
        minimumHeight = context.dp(48)
        gravity = Gravity.CENTER
        stateListAnimator = null
        elevation = 0f
        setPadding(context.dp(16), 0, context.dp(16), 0)
        val foreground = if (dark) Color.rgb(224, 228, 240) else Color.rgb(42, 48, 62)
        setTextColor(ColorStateList(
            arrayOf(intArrayOf(-android.R.attr.state_enabled), intArrayOf()),
            intArrayOf(Color.argb(97, Color.red(foreground), Color.green(foreground), Color.blue(foreground)), foreground),
        ))
        val content = GradientDrawable().apply {
            cornerRadius = context.dp(24).toFloat()
            setColor(if (dark) Color.rgb(50, 54, 66) else Color.rgb(236, 239, 247))
        }
        val mask = GradientDrawable().apply { cornerRadius = context.dp(24).toFloat(); setColor(Color.WHITE) }
        background = RippleDrawable(ColorStateList.valueOf(
            if (dark) Color.argb(48, 255, 255, 255) else Color.argb(32, 24, 32, 54)), content, mask)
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
        var dragged = false
        var rect: RectF? = null
        image.setOnTouchListener { _, event ->
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    val active = runId != null && state.displayId != null && state.executionId == runId && !state.closing
                    val bounds = if (active) drawnImageRect() else null
                    if (bounds == null || !bounds.contains(event.x, event.y)) {
                        rect = null
                        return@setOnTouchListener false
                    }
                    rect = bounds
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
                    rect = null
                    val generation = state.generation
                    val elapsed = (SystemClock.uptimeMillis() - downAt).toInt()
                    val nx1 = ((startX - bounds.left) / bounds.width()).coerceIn(0f, 1f)
                    val ny1 = ((startY - bounds.top) / bounds.height()).coerceIn(0f, 1f)
                    val nx2 = ((event.x - bounds.left) / bounds.width()).coerceIn(0f, 1f)
                    val ny2 = ((event.y - bounds.top) / bounds.height()).coerceIn(0f, 1f)
                    scope?.launch {
                        val ok = if (dragged) {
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
    init {
        orientation = VERTICAL
        setPadding(context.dp(12), context.dp(8), context.dp(12), context.dp(8))
        addView(image, LayoutParams(LayoutParams.MATCH_PARENT, context.dp(180)))
        installPreviewTouch()
        addView(notice, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply { topMargin = context.dp(8) })
        addView(takeover, LayoutParams(LayoutParams.MATCH_PARENT, context.dp(48)).apply { topMargin = context.dp(8) })
        takeover.setOnClickListener {
            val expected = state
            if (!busy && expected.executionId == runId) {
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
    fun bind(taskId: String?, show: Boolean) { runId = taskId; expanded = show; refresh() }
    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        val owner = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
        scope = owner
        preview = VirtualDisplayPreview(owner, { generation ->
            withContext(NonCancellable + Dispatchers.IO) { runtime.session.preview(generation) }
        }, ::showFrame, { notice.setText(R.string.virtual_preview_failed) })
        context.registerReceiver(screen, IntentFilter().apply {
            addAction(Intent.ACTION_SCREEN_ON); addAction(Intent.ACTION_SCREEN_OFF)
        }, Context.RECEIVER_NOT_EXPORTED)
        owner.launch { runtime.session.state.collect { state = it; refresh() } }
        owner.launch {
            runtime.session.latestFrame.collect { frame ->
                val active = runId != null && state.displayId != null && state.executionId == runId && !state.closing
                if (active && expanded && frame != null) showFrame(frame)
            }
        }
    }
    override fun onDetachedFromWindow() {
        context.unregisterReceiver(screen)
        preview?.close(); preview = null
        scope?.cancel(); scope = null
        showFrame(null)
        super.onDetachedFromWindow()
    }
    private fun refresh() {
        val active = runId != null && state.displayId != null && state.executionId == runId && !state.closing
        visibility = if (active && expanded) View.VISIBLE else View.GONE
        takeover.isEnabled = active && !busy && state.activePackageName != null
        preview?.update(state.generation.takeIf { active }, expanded, power?.isInteractive == true)
    }
    internal fun showFrame(frame: CaptureFrame?) {
        val next = frame?.let {
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeByteArray(it.jpeg, 0, it.jpeg.size, bounds)
            if (bounds.outWidth !in 1..1600 || bounds.outHeight !in 1..1600) return@let null
            val options = BitmapFactory.Options().apply {
                inSampleSize = 1
                while (maxOf(bounds.outWidth, bounds.outHeight) / inSampleSize > 480) inSampleSize *= 2
            }
            BitmapFactory.decodeByteArray(it.jpeg, 0, it.jpeg.size, options)
        }
        image.visibility = if (next == null) View.GONE else View.VISIBLE
        if (next == null) image.setImageDrawable(null) else image.setImageBitmap(next)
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
}
