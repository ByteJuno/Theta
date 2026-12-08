package io.github.bytejuno.thetacore.overlay

import android.app.Activity
import android.app.AppOpsManager
import android.app.Application
import android.content.ComponentCallbacks
import android.content.Context
import android.content.res.Configuration
import android.graphics.PixelFormat
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.WindowInsets
import android.view.WindowManager
import android.widget.Button
import android.widget.ImageButton
import android.widget.LinearLayout
import android.widget.Toast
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
    private val params = WindowManager.LayoutParams(0, 0,
        WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
        WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL,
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
            if (host?.context !== resolved.context || host?.windowType != resolved.windowType ||
                shownExpanded != state.expanded || shownTitle != preset?.title) remove()
            if (view == null) {
                val content = LinearLayout(resolved.context).apply {
                    orientation = LinearLayout.VERTICAL
                    background = application.getDrawable(R.drawable.quick_widget_background)
                    elevation = application.dp(8).toFloat()
                }
                val ball = ImageButton(resolved.context).apply {
                    setImageResource(R.drawable.ic_chat_task)
                    imageTintList = android.content.res.ColorStateList.valueOf(application.getColor(R.color.quick_widget_text))
                    background = application.getDrawable(R.drawable.quick_widget_action)
                    contentDescription = application.getString(if (state.expanded) R.string.quick_ball_collapse else R.string.quick_ball_title)
                    setOnClickListener { state.toggle(); refresh() }
                }
                content.addView(ball, LinearLayout.LayoutParams(-1, application.dp(48)))
                installDrag(ball)
                if (state.expanded) {
                    fun action(title: String, click: () -> Unit) {
                        content.addView(Button(resolved.context).apply {
                            text = title
                            isAllCaps = false
                            maxLines = 1
                            ellipsize = android.text.TextUtils.TruncateAt.END
                            setTextColor(application.getColor(R.color.quick_widget_text))
                            background = application.getDrawable(R.drawable.quick_widget_action)
                            setOnClickListener { click() }
                        }, LinearLayout.LayoutParams(-1, application.dp(48)))
                    }
                    action(application.getString(R.string.quick_widget_ask)) { launch(null, false) }
                    action(application.getString(R.string.quick_widget_capture)) { launch(null, true) }
                    if (preset != null) action(preset.title) {
                        val latest = QuickWorkflowPresets(application).read().firstOrNull()
                        launch(latest?.prompt, latest?.attachScreenshot == true)
                    }
                    action(application.getString(R.string.quick_ball_hide)) { setEnabled(false) }
                }
                val metrics = resolved.manager.currentWindowMetrics
                val insets = metrics.windowInsets.getInsetsIgnoringVisibility(WindowInsets.Type.systemBars() or WindowInsets.Type.displayCutout())
                val width = (metrics.bounds.width() - insets.left - insets.right).coerceAtLeast(1)
                val height = (metrics.bounds.height() - insets.top - insets.bottom).coerceAtLeast(1)
                params.width = minOf(width, application.dp(if (state.expanded) 216 else 48))
                params.height = minOf(height, application.dp(48 * content.childCount))
                state.bounds(width, height, params.width, params.height, application.dp(72))
                params.type = resolved.windowType
                params.x = state.x.roundToInt(); params.y = state.y.roundToInt()
                params.setTitle(application.getString(R.string.quick_ball_title))
                host = resolved
                view = content
                shownExpanded = state.expanded
                shownTitle = preset?.title
                resolved.manager.addView(content, params)
            }
        } catch (_: RuntimeException) { remove() }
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
