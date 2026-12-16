package io.github.bytejuno.thetacore.overlay

import android.app.Activity
import android.app.AppOpsManager
import android.app.Application
import android.content.ComponentCallbacks
import android.content.Context
import android.content.res.ColorStateList
import android.content.res.Configuration
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.LayerDrawable
import android.graphics.drawable.RippleDrawable
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.text.TextUtils
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.WindowInsets
import android.view.WindowManager
import android.widget.ImageButton
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.core.graphics.drawable.DrawableCompat
import io.github.bytejuno.thetacore.R
import io.github.bytejuno.thetacore.entry.QuickEntryContract
import io.github.bytejuno.thetacore.entry.QuickWorkflowPresets
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlin.math.abs
import kotlin.math.roundToInt

internal data class QuickBallDock(val dockLeft: Boolean = false, val yFraction: Float = .5f)

/** Pure geometry and visibility policy. Positions are relative to the safe display area. */
internal class QuickBallState(dock: QuickBallDock = QuickBallDock(), private val persist: (QuickBallDock) -> Unit = {}) {
    var dock = dock.copy(yFraction = dock.yFraction.takeIf { it.isFinite() }?.coerceIn(0f, 1f) ?: .5f)
        private set
    var visible = false
        private set
    var expanded = false
        private set
    var x = 0f
        private set
    var y = 0f
        private set
    private var maxX = 0f
    private var minY = 0f
    private var maxY = 0f

    fun availability(enabled: Boolean, permission: Boolean, recovery: Boolean, obstructed: Boolean = false) {
        visible = enabled && permission && !recovery && !obstructed
        if (!visible) expanded = false
    }

    fun bounds(width: Int, height: Int, windowWidth: Int, windowHeight: Int, safeTop: Int = 0) {
        maxX = (width - windowWidth).coerceAtLeast(0).toFloat()
        maxY = (height - windowHeight).coerceAtLeast(0).toFloat()
        minY = safeTop.toFloat().coerceIn(0f, maxY)
        x = if (dock.dockLeft) 0f else maxX
        y = minY + (maxY - minY) * dock.yFraction
    }

    fun drag(dx: Float, dy: Float) {
        if (!visible || !dx.isFinite() || !dy.isFinite()) return
        x = (x + dx).coerceIn(0f, maxX)
        y = (y + dy).coerceIn(minY, maxY)
    }

    fun release() {
        if (!visible) return
        val left = x <= maxX / 2
        x = if (left) 0f else maxX
        dock = QuickBallDock(left, if (maxY > minY) (y - minY) / (maxY - minY) else 0f)
        persist(dock)
    }

    fun toggle() { if (visible) expanded = !expanded }
    fun collapse() { expanded = false }
}

internal class QuickBallPreferences(context: Context) {
    private val preferences = context.getSharedPreferences("quick_floating_ball", Context.MODE_PRIVATE)
    var enabled: Boolean
        get() = preferences.getBoolean("enabled", false)
        set(value) { preferences.edit().putBoolean("enabled", value).apply() }
    fun read() = QuickBallDock(preferences.getBoolean("dockLeft", false), preferences.getFloat("yFraction", .5f))
    fun save(dock: QuickBallDock) {
        preferences.edit().putBoolean("dockLeft", dock.dockLeft).putFloat("yFraction", dock.yFraction).apply()
    }
}

/** Application-owned native window; never retains an Activity or replaces the progress window. */
internal class QuickFloatingBall(
    private val application: Application,
    private val recovery: () -> Boolean,
    private val progressVisible: () -> Boolean = { false },
) {
    private val preferences = QuickBallPreferences(application)
    private val mutableEnabled = MutableStateFlow(preferences.enabled)
    val enabled = mutableEnabled.asStateFlow()
    private val mutablePermission = MutableStateFlow(false)
    val permission = mutablePermission.asStateFlow()
    internal val state = QuickBallState(preferences.read(), preferences::save)
    private val handler = Handler(Looper.getMainLooper())
    private var installed = false
    private var captures = 0
    private var quickActivities = 0
    private var host: OverlayWindowHost? = null
    internal var view: View? = null
        private set
    private var shownExpanded = false
    private var shownTitle: String? = null
    private var shownDark = false
    private val params = WindowManager.LayoutParams(0, 0,
        WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
        WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL or
            WindowManager.LayoutParams.FLAG_HARDWARE_ACCELERATED or WindowManager.LayoutParams.FLAG_WATCH_OUTSIDE_TOUCH,
        PixelFormat.TRANSLUCENT).apply { gravity = Gravity.TOP or Gravity.LEFT }
    private val poll = object : Runnable {
        override fun run() {
            refresh()
            if (installed && enabled.value) handler.postDelayed(this, 1000)
        }
    }
    private val appOpsListener = AppOpsManager.OnOpChangedListener { _, _ -> handler.post { if (installed) refresh() } }
    private val configurationListener = object : ComponentCallbacks {
        override fun onConfigurationChanged(newConfig: Configuration) { remove(); refresh() }
        override fun onLowMemory() = Unit
    }
    private val lifecycle = object : Application.ActivityLifecycleCallbacks {
        override fun onActivityStarted(activity: Activity) {
            if (activity is io.github.bytejuno.thetacore.entry.QuickAskActivity) quickActivities++
            refresh()
        }
        override fun onActivityStopped(activity: Activity) {
            if (activity is io.github.bytejuno.thetacore.entry.QuickAskActivity) quickActivities = (quickActivities - 1).coerceAtLeast(0)
            refresh()
        }
        override fun onActivityResumed(activity: Activity) { refresh() }
        override fun onActivityCreated(activity: Activity, state: Bundle?) = Unit
        override fun onActivityPaused(activity: Activity) = Unit
        override fun onActivitySaveInstanceState(activity: Activity, state: Bundle) = Unit
        override fun onActivityDestroyed(activity: Activity) = Unit
    }

    fun install() {
        if (installed) return
        installed = true
        application.registerActivityLifecycleCallbacks(lifecycle)
        application.registerComponentCallbacks(configurationListener)
        runCatching { application.getSystemService(AppOpsManager::class.java).startWatchingMode(
            AppOpsManager.OPSTR_SYSTEM_ALERT_WINDOW, application.packageName, appOpsListener) }
        schedule()
    }

    fun setEnabled(value: Boolean) {
        preferences.enabled = value
        mutableEnabled.value = value
        schedule()
    }

    fun setCapturing(value: Boolean) {
        captures = if (value) captures + 1 else (captures - 1).coerceAtLeast(0)
        refresh()
    }

    private fun schedule() { handler.removeCallbacks(poll); poll.run() }

    fun refresh() {
        mutablePermission.value = Settings.canDrawOverlays(application)
        if (!installed) { state.availability(false, permission.value, false); remove(); return }
        state.availability(installed && enabled.value, permission.value, recovery(),
            captures > 0 || progressVisible() || quickActivities > 0)
        if (!state.visible) { remove(); return }
        val preset = QuickWorkflowPresets(application).read().firstOrNull()
        try {
            val resolved = resolveOverlayHost(application)
            val dark = (resolved.context.resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK) ==
                Configuration.UI_MODE_NIGHT_YES
            if (host?.context !== resolved.context || host?.windowType != resolved.windowType ||
                shownExpanded != state.expanded || shownTitle != preset?.title || shownDark != dark) remove()
            if (view == null) {
                val content = LinearLayout(resolved.context).apply {
                    orientation = LinearLayout.VERTICAL
                    clipChildren = false
                    clipToPadding = false
                    val padding = application.dp(if (state.expanded) 8 else 4)
                    setPadding(padding, padding, padding, padding)
                    if (state.expanded) {
                        background = rounded(20, if (dark) Color.argb(242, 27, 30, 38) else Color.argb(247, 255, 255, 255)).apply {
                            setStroke(application.dp(1), if (dark) Color.argb(46, 255, 255, 255) else Color.argb(26, 17, 24, 39))
                        }
                        elevation = application.dp(12).toFloat()
                    } else {
                        setBackgroundColor(Color.TRANSPARENT)
                    }
                    setOnTouchListener { _, event ->
                        if (event.actionMasked == MotionEvent.ACTION_OUTSIDE && state.expanded) {
                            state.collapse()
                            refresh()
                            true
                        } else false
                    }
                }
                val handle = if (state.expanded) {
                    header(resolved.context, dark)
                } else {
                    ImageButton(resolved.context).apply {
                        setImageResource(R.drawable.ic_theta_mark)
                        imageTintList = null
                        scaleType = ImageView.ScaleType.FIT_CENTER
                        val padding = application.dp(9)
                        setPadding(padding, padding, padding, padding)
                        val orb = rounded(24, if (dark) Color.argb(232, 28, 32, 41) else Color.argb(245, 255, 255, 255)).apply {
                            shape = GradientDrawable.OVAL
                            setStroke(application.dp(1), if (dark) Color.argb(56, 255, 255, 255) else Color.argb(31, 17, 24, 39))
                        }
                        background = RippleDrawable(ColorStateList.valueOf(rippleColor(dark)), orb,
                            GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(Color.WHITE) })
                        elevation = application.dp(6).toFloat()
                        contentDescription = application.getString(R.string.quick_ball_title)
                        layoutParams = LinearLayout.LayoutParams(application.dp(48), application.dp(48))
                    }
                }
                handle.setOnClickListener { state.toggle(); refresh() }
                content.addView(handle)
                installDrag(handle)
                if (state.expanded) {
                    fun action(title: String, icon: Int, hide: Boolean = false, click: () -> Unit) {
                        content.addView(actionRow(resolved.context, title, icon, dark, hide).apply {
                            setOnClickListener { click() }
                        })
                    }
                    action(application.getString(R.string.quick_widget_ask), R.drawable.ic_chat_new) { launch(null, false) }
                    action(application.getString(R.string.quick_widget_capture), R.drawable.ic_chat_camera) { launch(null, true) }
                    if (preset != null) action(preset.title, R.drawable.ic_settings_automation) {
                        val latest = QuickWorkflowPresets(application).read().firstOrNull()
                        launch(latest?.prompt, latest?.attachScreenshot == true)
                    }
                    action(application.getString(R.string.quick_ball_hide), R.drawable.ic_chat_remove_image, hide = true) { setEnabled(false) }
                }
                val metrics = resolved.manager.currentWindowMetrics
                val insets = metrics.windowInsets.getInsetsIgnoringVisibility(WindowInsets.Type.systemBars() or WindowInsets.Type.displayCutout())
                val width = (metrics.bounds.width() - insets.left - insets.right).coerceAtLeast(1)
                val height = (metrics.bounds.height() - insets.top - insets.bottom).coerceAtLeast(1)
                val scale = application.resources.configuration.fontScale.coerceIn(1f, 1.4f)
                params.width = minOf(width, application.dp(if (state.expanded) (224 * scale).roundToInt() else 56))
                val menuHeight = application.dp(8) * 2 + application.dp(48) * content.childCount + application.dp(4)
                params.height = minOf(height, if (state.expanded) menuHeight else application.dp(56))
                state.bounds(width, height, params.width, params.height, application.dp(72))
                params.type = resolved.windowType
                params.x = state.x.roundToInt(); params.y = state.y.roundToInt()
                params.setTitle(application.getString(R.string.quick_ball_title))
                host = resolved
                view = content
                shownExpanded = state.expanded
                shownTitle = preset?.title
                shownDark = dark
                resolved.manager.addView(content, params)
            }
        } catch (_: RuntimeException) { remove() }
    }

    private fun rounded(radius: Int, color: Int) = GradientDrawable().apply {
        cornerRadius = application.dp(radius).toFloat()
        setColor(color)
    }

    private fun rippleColor(dark: Boolean) = if (dark) Color.argb(34, 255, 255, 255) else Color.argb(20, 17, 24, 39)

    private fun rowBackground(dark: Boolean) = RippleDrawable(
        ColorStateList.valueOf(rippleColor(dark)), rounded(12, Color.TRANSPARENT), rounded(12, Color.WHITE),
    )

    // Keep separators in row backgrounds so the menu's direct child indices remain stable.
    private fun separatedBackground(dark: Boolean, edge: Int) = LayerDrawable(arrayOf(
        rowBackground(dark), GradientDrawable().apply { setColor(rippleColor(dark)) },
    )).apply {
        setLayerHeight(1, 1)
        setLayerGravity(1, edge or Gravity.FILL_HORIZONTAL)
        setLayerInset(1, application.dp(6), 0, application.dp(6), 0)
    }

    private fun header(context: Context, dark: Boolean) = LinearLayout(context).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, application.dp(48))
        background = separatedBackground(dark, Gravity.BOTTOM)
        setPadding(application.dp(8), 0, application.dp(8), application.dp(4))
        contentDescription = application.getString(R.string.quick_ball_collapse)
        addView(ImageView(context).apply { setImageResource(R.drawable.ic_theta_mark) },
            LinearLayout.LayoutParams(application.dp(20), application.dp(20)).apply { marginEnd = application.dp(8) })
        addView(TextView(context).apply {
            setText(R.string.app_name)
            textSize = 13f
            typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
            setTextColor(Color.parseColor(if (dark) "#A6ADBC" else "#5B6475"))
        }, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
        addView(ImageView(context).apply {
            setImageResource(R.drawable.ic_chat_remove_image)
            imageTintList = ColorStateList.valueOf(Color.parseColor(if (dark) "#8E96A8" else "#6B7280"))
        }, LinearLayout.LayoutParams(application.dp(16), application.dp(16)))
    }

    private fun actionRow(context: Context, title: String, iconResource: Int, dark: Boolean, hide: Boolean) = TextView(context).apply {
        text = title
        gravity = Gravity.CENTER_VERTICAL or Gravity.START
        textSize = if (hide) 13f else 14f
        typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
        val muted = Color.parseColor(if (dark) "#9AA3B5" else "#646B7A")
        setTextColor(if (hide) muted else Color.parseColor(if (dark) "#F3F5FA" else "#111827"))
        maxLines = 1
        ellipsize = TextUtils.TruncateAt.END
        background = if (hide) separatedBackground(dark, Gravity.TOP) else rowBackground(dark)
        setPadding(application.dp(10), 0, application.dp(10), 0)
        val icon = context.getDrawable(iconResource)?.let { DrawableCompat.wrap(it).mutate() }?.apply {
            DrawableCompat.setTint(this, if (hide) muted else Color.parseColor(if (dark) "#87BAFF" else "#0B57D0"))
            val size = application.dp(if (hide) 16 else 18)
            setBounds(0, 0, size, size)
        }
        setCompoundDrawablesRelative(icon, null, null, null)
        compoundDrawablePadding = application.dp(10)
        layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, application.dp(48)).apply {
            if (hide) topMargin = application.dp(4)
        }
    }

    private fun installDrag(target: View) {
        var downX = 0f; var downY = 0f; var lastX = 0f; var lastY = 0f; var dragging = false
        val slop = ViewConfiguration.get(application).scaledTouchSlop
        target.setOnTouchListener { _, event ->
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    downX = event.rawX; downY = event.rawY; lastX = downX; lastY = downY; dragging = false
                    true
                }
                MotionEvent.ACTION_MOVE -> {
                    if (!dragging && (abs(event.rawX - downX) > slop || abs(event.rawY - downY) > slop)) dragging = true
                    if (dragging) { state.drag(event.rawX - lastX, event.rawY - lastY); move() }
                    lastX = event.rawX; lastY = event.rawY
                    true
                }
                MotionEvent.ACTION_UP -> {
                    if (dragging) { state.release(); move() } else target.performClick()
                    true
                }
                MotionEvent.ACTION_CANCEL -> { state.release(); move(); true }
                else -> false
            }
        }
    }

    private fun move() {
        val current = view ?: return
        params.x = state.x.roundToInt(); params.y = state.y.roundToInt()
        try { host?.manager?.updateViewLayout(current, params) } catch (_: RuntimeException) { remove() }
    }

    private fun launch(prompt: String?, capture: Boolean) {
        state.collapse()
        remove()
        runCatching { application.startActivity(QuickEntryContract.shortcutIntent(application, prompt, capture)) }
            .onFailure { Toast.makeText(application, R.string.quick_ball_launch_failed, Toast.LENGTH_SHORT).show() }
    }

    private fun remove() {
        val previous = view
        val manager = host?.manager
        view = null; host = null
        if (previous != null) runCatching { manager?.removeViewImmediate(previous) }
    }

    fun destroy() {
        installed = false
        captures = 0
        quickActivities = 0
        handler.removeCallbacksAndMessages(null)
        application.unregisterActivityLifecycleCallbacks(lifecycle)
        application.unregisterComponentCallbacks(configurationListener)
        runCatching { application.getSystemService(AppOpsManager::class.java).stopWatchingMode(appOpsListener) }
        state.availability(false, false, false)
        remove()
    }
}
