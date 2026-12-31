package io.github.bytejuno.thetacore.overlay

import android.animation.ValueAnimator
import android.app.Activity
import android.app.AppOpsManager
import android.app.Application
import android.content.ComponentCallbacks
import android.content.Context
import android.content.res.ColorStateList
import android.content.res.Configuration
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.Rect
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.view.Gravity
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.VelocityTracker
import android.view.View
import android.view.ViewConfiguration
import android.view.WindowInsets
import android.view.WindowManager
import android.view.animation.DecelerateInterpolator
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.Toast
import io.github.bytejuno.thetacore.R
import io.github.bytejuno.thetacore.ThetaApplication
import io.github.bytejuno.thetacore.chat.ChatState
import io.github.bytejuno.thetacore.chat.runningSessionIds
import androidx.core.view.ViewCompat
import java.time.ZonedDateTime
import io.github.bytejuno.thetacore.entry.QuickEntryContract
import io.github.bytejuno.thetacore.entry.QuickWorkflowPreset
import io.github.bytejuno.thetacore.entry.QuickWorkflowPresets
import io.github.bytejuno.thetacore.ui.theme.themePreferenceStore
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlin.math.abs
import kotlin.math.roundToInt

internal data class QuickBallDock(val dockLeft: Boolean = false, val yFraction: Float = .5f)

/** Navigation includes background monitors. Stopping a task still requires its live execution ID. */
internal fun ChatState.ballSession(): String? {
    if (active || pending) sessionId?.let { return it }
    val candidates = activeSessionIds.ifEmpty { runningSessionIds }
    return candidates.singleOrNull() ?: sessions.asSequence()
        .filter { it.sessionId in candidates }
        .maxByOrNull { it.updatedAtMillis ?: Long.MIN_VALUE }?.sessionId
}

internal data class BallOptions(
    val diameter: Int = 48,
    val opacity: Int = 100,
    val tap: String = POKE,
    val idleOpacity: Int = 60,
    val tuck: Boolean = false,
    val animated: Boolean = true,
) {
    companion object {
        const val POKE = "poke"
        const val ASK = "ask"
        const val CAPTURE = "capture"
        private const val WORKFLOW = "preset:"
        fun action(item: QuickWorkflowPreset) = WORKFLOW + item.id
    }

    val targetSize get() = maxOf(48, diameter)
    val alpha get() = opacity / 100f
    fun workflow(items: List<QuickWorkflowPreset>) = items.firstOrNull { action(it) == tap }
    fun checked(items: List<QuickWorkflowPreset>) = copy(
        diameter = diameter.takeIf { it == 36 || it == 48 || it == 60 } ?: 48,
        opacity = opacity.coerceIn(35, 100),
        idleOpacity = idleOpacity.coerceIn(30, 100),
        tap = if (tap == ASK || tap == CAPTURE || workflow(items) != null) tap else POKE,
    )
}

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
    fun resetPosition() {
        dock = QuickBallDock()
        x = maxX
        y = (minY + maxY) / 2f
        persist(dock)
    }
}

internal class QuickBallPreferences(context: Context) {
    private val preferences = context.getSharedPreferences("quick_floating_ball", Context.MODE_PRIVATE)
    var enabled: Boolean
        get() = preferences.getBoolean("enabled", false)
        set(value) { preferences.edit().putBoolean("enabled", value).apply() }
    var hiddenUntil: Long
        get() = preferences.getLong("hiddenUntil", 0L)
        set(value) { preferences.edit().putLong("hiddenUntil", value).apply() }
    fun read() = QuickBallDock(preferences.getBoolean("dockLeft", false), preferences.getFloat("yFraction", .5f))
    fun save(dock: QuickBallDock) {
        preferences.edit().putBoolean("dockLeft", dock.dockLeft).putFloat("yFraction", dock.yFraction).apply()
    }
    fun options() = BallOptions(preferences.getInt("diameter", 48), preferences.getInt("opacity", 100),
        preferences.getString("tap", null) ?: BallOptions.POKE, preferences.getInt("idleOpacity", 60),
        preferences.getBoolean("tuck", false), preferences.getBoolean("animated", true))
    fun saveOptions(options: BallOptions) {
        preferences.edit().putInt("diameter", options.diameter).putInt("opacity", options.opacity)
            .putString("tap", options.tap).putInt("idleOpacity", options.idleOpacity)
            .putBoolean("tuck", options.tuck).putBoolean("animated", options.animated).apply()
    }
}

/** Application-owned native window; never retains an Activity or replaces the progress window. */
internal class QuickFloatingBall(
    private val application: Application,
    private val recovery: () -> Boolean,
    private val progressVisible: () -> Boolean = { false },
) {
    private val preferences = QuickBallPreferences(application)
    private val workflows = QuickWorkflowPresets(application)
    private val mutableOptions = MutableStateFlow(preferences.options().checked(workflows.read()))
    val options = mutableOptions.asStateFlow()
    private val mutableEnabled = MutableStateFlow(preferences.enabled)
    val enabled = mutableEnabled.asStateFlow()
    private val mutableHidden = MutableStateFlow(preferences.hiddenUntil > System.currentTimeMillis())
    val hidden = mutableHidden.asStateFlow()
    private val wake = Runnable { refresh() }
    private val mutablePanel = MutableStateFlow<BallCommand?>(null)
    val panel = mutablePanel.asStateFlow()
    fun dismissPanel() { mutablePanel.value = null }
    private val mutablePermission = MutableStateFlow(false)
    val permission = mutablePermission.asStateFlow()
    internal val state = QuickBallState(preferences.read(), preferences::save)
    private val handler = Handler(Looper.getMainLooper())
    private var installed = false
    private var captures = 0
    private var optionsEditors = 0
    private var quickActivities = 0
    private var host: OverlayWindowHost? = null
    private var fallbackSource: Context? = null
    internal var view: View? = null
        private set
    private var shownDirect: QuickWorkflowPreset? = null
    private var shownOptions: BallOptions? = null
    private var pendingHold: Runnable? = null
    private var shownDark = false
    private var shownPalette: OverlayThemePalette? = null
    private var snapAnimator: ValueAnimator? = null
    private var themeScope: CoroutineScope? = null
    internal var wheel: QuickBallWheel? = null
        private set
    private var wheelManager: WindowManager? = null
    val hasVisibleOverlay: Boolean get() = view != null || wheel != null
    private var dropTarget: ImageView? = null
    private var pressed = false
    private var lastTap: Runnable? = null
    private var tapX = 0f
    private var tapY = 0f
    private var tucked = false
    private val idleFade = Runnable {
        val current = view ?: return@Runnable
        if (!pressed && !state.expanded && current.isAttachedToWindow) {
            val alpha = options.value.idleOpacity / 100f
            if (ValueAnimator.areAnimatorsEnabled()) current.animate().alpha(alpha).setDuration(280L).start()
            else current.alpha = alpha
        }
    }
    private val idleTuck = Runnable {
        if (!pressed && !state.expanded && view?.isAttachedToWindow == true) {
            tucked = true
            move(animate = true)
            if (options.value.animated) handler.postDelayed(peek, 12_000L)
        }
    }
    private val peek: Runnable = Runnable { peekFromEdge() }

    private fun peekFromEdge() {
        if (!tucked || pressed || state.expanded || view?.isShown != true) return
        val face = (view as? LinearLayout)?.getChildAt(0) as? QuickBallFace ?: return
        if (!face.canAnimate) return
        move(animate = true, peeking = true)
        handler.postDelayed(idleTuck, 1_200L)
    }
    private val params = WindowManager.LayoutParams(0, 0,
        WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
        WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL or
            WindowManager.LayoutParams.FLAG_HARDWARE_ACCELERATED or WindowManager.LayoutParams.FLAG_WATCH_OUTSIDE_TOUCH,
        PixelFormat.TRANSLUCENT).apply {
            gravity = Gravity.TOP or Gravity.LEFT
            windowAnimations = 0
            if (android.os.Build.VERSION.SDK_INT >= 34) setCanPlayMoveAnimation(false)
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
        themeScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate).also { scope ->
            scope.launch {
                themePreferenceStore(application).updates.collect {
                    if (installed) refresh()
                }
            }
        }
        schedule()
    }

    fun setEnabled(value: Boolean) {
        preferences.hiddenUntil = 0L
        mutableHidden.value = false
        preferences.enabled = value
        mutableEnabled.value = value
        schedule()
    }

    internal fun hideToday(now: ZonedDateTime = ZonedDateTime.now()) {
        preferences.hiddenUntil = now.toLocalDate().plusDays(1).atStartOfDay(now.zone).toInstant().toEpochMilli()
        refresh()
    }

    fun applyOptions(value: BallOptions, resetPosition: Boolean = false) {
        val checked = value.checked(workflows.read())
        preferences.hiddenUntil = 0L
        mutableHidden.value = false
        preferences.saveOptions(checked)
        mutableOptions.value = checked
        if (resetPosition) {
            state.collapse()
            state.resetPosition()
            remove()
        }
        refresh()
    }

    fun setCapturing(value: Boolean) {
        captures = if (value) captures + 1 else (captures - 1).coerceAtLeast(0)
        refresh()
    }

    fun editingOptions(open: Boolean) {
        optionsEditors = (optionsEditors + if (open) 1 else -1).coerceAtLeast(0)
        refresh()
    }

    private fun schedule() { if (installed) refresh() }

    private fun cancelIdle() {
        handler.removeCallbacks(idleFade)
        handler.removeCallbacks(idleTuck)
        handler.removeCallbacks(peek)
    }

    private fun scheduleIdle() {
        handler.postDelayed(idleFade, 10_000L)
        if (options.value.tuck) handler.postDelayed(idleTuck, 30_000L)
    }

    private fun resetIdleFade() {
        cancelIdle()
        val current = view ?: return
        current.animate().cancel()
        current.alpha = 1f
        current.scaleX = 1f
        current.scaleY = 1f
        if (tucked) { tucked = false; move() }
        if (!pressed && wheel == null && !state.expanded) {
            scheduleIdle()
        }
    }

    private fun addWindowWithFallback(
        resolved: OverlayWindowHost,
        target: View,
        windowParams: WindowManager.LayoutParams,
    ): OverlayWindowHost? {
        windowParams.type = resolved.windowType
        try {
            resolved.manager.addView(target, windowParams)
            return resolved
        } catch (_: RuntimeException) {
            if (resolved.windowType != WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY ||
                !Settings.canDrawOverlays(application)) return null
            val fallbackManager = application.getSystemService(WindowManager::class.java) ?: return null
            val fallback = OverlayWindowHost(
                application,
                fallbackManager,
                WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            )
            windowParams.type = fallback.windowType
            return try {
                fallback.manager.addView(target, windowParams)
                fallback
            } catch (_: RuntimeException) { null }
        }
    }

    fun refresh() {
        mutablePermission.value = hasOverlayPermission(application)
        if (!installed) { state.availability(false, permission.value, false); remove(); return }
        handler.removeCallbacks(wake)
        val remaining = preferences.hiddenUntil - System.currentTimeMillis()
        mutableHidden.value = remaining > 0
        if (remaining > 0) handler.postDelayed(wake, remaining)
        state.availability(enabled.value && !mutableHidden.value, permission.value, recovery(),
            optionsEditors > 0 || captures > 0 || progressVisible() || quickActivities > 0)
        if (!state.visible && options.value.tap in listOf(BallOptions.POKE, BallOptions.ASK, BallOptions.CAPTURE)) { remove(); return }
        val items = workflows.read()
        val style = options.value.checked(items)
        if (style != options.value) {
            preferences.saveOptions(style)
            mutableOptions.value = style
        }
        if (!state.visible) { remove(); return }
        try {
            val resolved = resolveOverlayHost(application)
            val dark = (resolved.context.resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK) ==
                Configuration.UI_MODE_NIGHT_YES
            val palette = resolveOverlayThemePalette(resolved.context)
            val hostMatches = host != null && (
                (host?.context === resolved.context && host?.windowType == resolved.windowType) ||
                    (fallbackSource === resolved.context &&
                        host?.windowType == WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY &&
                        Settings.canDrawOverlays(application))
                )
            if (wheel != null) {
                if (hostMatches && shownPalette == palette && shownOptions == style && state.expanded) return
                remove()
            }
            if (!hostMatches || shownDirect != style.workflow(items) ||
                shownOptions != style || shownDark != dark || shownPalette != palette) remove()
            if (view == null) {
                val content = LinearLayout(resolved.context).apply {
                    orientation = LinearLayout.VERTICAL
                    clipChildren = false
                    clipToPadding = false
                    val padding = application.dp(4)
                    setPadding(padding, padding, padding, padding)
                    setBackgroundColor(Color.TRANSPARENT)
                }
                val handle = QuickBallFace(resolved.context).apply {
                    bind(style, palette)
                    contentDescription = when (style.tap) {
                        BallOptions.ASK -> application.getString(R.string.quick_widget_ask)
                        BallOptions.CAPTURE -> application.getString(R.string.quick_widget_capture)
                        else -> style.workflow(items)?.title ?: application.getString(R.string.quick_ball_title)
                    }
                    layoutParams = LinearLayout.LayoutParams(application.dp(style.targetSize), application.dp(style.targetSize))
                }
                handle.setOnLongClickListener {
                    if (view !== content || !state.visible) return@setOnLongClickListener false
                    handle.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
                    showWheel(palette)
                    true
                }
                ViewCompat.addAccessibilityAction(handle, application.getString(R.string.ball_open)) { _, _ ->
                    if (view !== content) false else { openChat(); true }
                }
                handle.setOnClickListener {
                    if (view !== content || !state.visible) return@setOnClickListener
                    if (wheel != null) { closeWheel(); return@setOnClickListener }
                    val action = style.workflow(workflows.read())
                    when {
                        style.tap == BallOptions.ASK -> launch(null, false)
                        style.tap == BallOptions.CAPTURE -> launch(null, true)
                        action != null && action == style.workflow(items) -> launch(action.prompt, action.attachScreenshot)
                        else -> {
                            if (style.tap != BallOptions.POKE) {
                                val fallback = style.copy(tap = BallOptions.POKE)
                                preferences.saveOptions(fallback)
                                mutableOptions.value = fallback
                                shownOptions = fallback
                                handle.contentDescription = application.getString(R.string.quick_ball_title)
                            }
                            handle.poke()
                        }
                    }
                }
                content.addView(handle)
                installDrag(handle)
                val metrics = resolved.manager.currentWindowMetrics
                val insets = metrics.windowInsets.getInsetsIgnoringVisibility(WindowInsets.Type.systemBars() or WindowInsets.Type.displayCutout())
                val width = (metrics.bounds.width() - insets.left - insets.right).coerceAtLeast(1)
                val height = (metrics.bounds.height() - insets.top - insets.bottom).coerceAtLeast(1)
                val compact = application.dp(style.targetSize) + 2 * application.dp(4)
                params.width = minOf(width, compact)
                params.height = minOf(height, compact)
                params.alpha = style.alpha
                state.bounds(width, height, params.width, params.height, application.dp(72))
                params.x = state.x.roundToInt(); params.y = state.y.roundToInt()
                params.setTitle(application.getString(R.string.quick_ball_title))
                if (ValueAnimator.areAnimatorsEnabled()) {
                    content.alpha = 0f
                    content.scaleX = 0.92f
                    content.scaleY = 0.92f
                } else {
                    content.alpha = 1f
                    content.scaleX = 1f
                    content.scaleY = 1f
                }
                val attachedHost = addWindowWithFallback(resolved, content, params) ?: run { remove(); return }
                host = attachedHost
                fallbackSource = if (attachedHost !== resolved) resolved.context else null
                view = content
                shownDirect = style.workflow(items)
                shownOptions = style
                shownDark = dark
                shownPalette = palette
                content.addOnLayoutChangeListener { v, _, _, _, _, _, _, _, _ ->
                    if (v.width > 0 && v.height > 0) {
                        v.systemGestureExclusionRects = listOf(Rect(0, 0, v.width, v.height))
                    }
                }
                if (ValueAnimator.areAnimatorsEnabled()) {
                    content.animate().alpha(1f).scaleX(1f).scaleY(1f).setDuration(180L)
                        .setInterpolator(DecelerateInterpolator()).start()
                }
                scheduleIdle()
            }
        } catch (_: RuntimeException) { remove() }
    }

    private fun showWheel(palette: OverlayThemePalette) {
        resetIdleFade()
        val owner = host ?: return
        val current = view ?: return
        if (wheel != null || state.expanded) return
        cancelIdle()
        cancelTap()
        snapAnimator?.cancel()
        val snapshot = (application as? ThetaApplication)?.chat?.state?.value
        val execution = snapshot?.executionId?.takeIf { snapshot.active }
        val pinned = workflows.read().firstOrNull()
        val commands = buildList {
            add(BallCommand.NEW)
            add(BallCommand.CAPTURE)
            add(BallCommand.ASK)
            if (pinned != null) add(BallCommand.WORKFLOW)
            if (snapshot?.sessions?.any { it.sessionId != snapshot.sessionId } == true) add(BallCommand.SWITCH)
            if (execution != null) add(BallCommand.STOP)
            add(BallCommand.LATER)
            add(BallCommand.SETTINGS)
        }
        val metrics = owner.manager.currentWindowMetrics
        val insets = metrics.windowInsets.getInsetsIgnoringVisibility(WindowInsets.Type.systemBars() or WindowInsets.Type.displayCutout())
        val width = (metrics.bounds.width() - insets.left - insets.right).coerceAtLeast(1)
        val height = (metrics.bounds.height() - insets.top - insets.bottom).coerceAtLeast(1)
        val menu = QuickBallWheel(owner.context, palette, commands, state.dock.dockLeft, width, height,
            params.x + params.width / 2, params.y + params.height / 2) { command ->
            if (view === current && wheel != null) {
                closeWheel()
                if (command != null && state.visible && !recovery() && !progressVisible() && hasOverlayPermission(application)) execute(command, execution, pinned)
            }
        }
        val window = WindowManager.LayoutParams(menu.panelWidth, menu.panelHeight, owner.windowType,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL or
                WindowManager.LayoutParams.FLAG_WATCH_OUTSIDE_TOUCH or WindowManager.LayoutParams.FLAG_HARDWARE_ACCELERATED,
            PixelFormat.TRANSLUCENT).apply {
            gravity = Gravity.LEFT or Gravity.TOP
            x = menu.panelX
            y = menu.panelY
            setTitle(application.getString(R.string.ball_menu))
        }
        val attached = addWindowWithFallback(owner, menu, window)
        if (attached != null) {
            wheel = menu
            wheelManager = attached.manager
            state.toggle()
            (current as LinearLayout).getChildAt(0).animate().scaleX(1f).scaleY(1f).setDuration(120L).start()
            if (!pressed) menu.stay()
        } else {
            resetIdleFade()
        }
    }

    private fun closeWheel() {
        val menu = wheel ?: return
        val manager = wheelManager ?: host?.manager
        wheel = null
        wheelManager = null
        state.collapse()
        pressed = false
        runCatching { manager?.removeViewImmediate(menu) }
        resetIdleFade()
    }

    private fun execute(command: BallCommand, token: String?, pinned: QuickWorkflowPreset?) {
        when (command) {
            BallCommand.ASK -> launch(null, false)
            BallCommand.CAPTURE -> launch(null, true)
            BallCommand.WORKFLOW -> {
                if (pinned != null && workflows.read().firstOrNull() == pinned) launch(pinned.prompt, pinned.attachScreenshot)
                else Toast.makeText(application, R.string.ball_workflow_missing, Toast.LENGTH_SHORT).show()
            }
            BallCommand.LATER -> hideToday()
            BallCommand.STOP -> {
                val chat = (application as? ThetaApplication)?.chat ?: return
                val current = chat.state.value
                if (token != null && current.active && current.executionId == token) chat.stop(token)
                else Toast.makeText(application, R.string.ball_changed, Toast.LENGTH_SHORT).show()
            }
            BallCommand.NEW, BallCommand.SETTINGS, BallCommand.SWITCH -> openChat(command)
        }
    }

    private fun openChat(command: BallCommand? = null) {
        state.collapse()
        // The receiving window must know this is a fresh request before it shows a composer.
        // Only the switcher and settings need an in-process sheet.
        mutablePanel.value = command?.takeIf { it == BallCommand.SWITCH || it == BallCommand.SETTINGS }
        val chat = (application as? ThetaApplication)?.chat?.state?.value
        val relevant = if (command == null) chat?.ballSession() else null
        val intent = floatingTaskIntent(application, relevant)
        if (command == BallCommand.NEW) intent.putExtra(QuickEntryContract.START_NEW, true)
        runCatching { application.startActivity(intent) }
            .onFailure {
                dismissPanel()
                Toast.makeText(application, R.string.quick_ball_launch_failed, Toast.LENGTH_SHORT).show()
            }
        resetIdleFade()
    }

    private fun cancelTap() {
        lastTap?.let(handler::removeCallbacks)
        lastTap = null
    }

    private fun tap(target: View, x: Float, y: Float) {
        if (state.expanded) { target.performClick(); return }
        tapX = x
        tapY = y
        val trigger = Runnable {
            lastTap = null
            if (target.parent === view && state.visible && wheel == null && hasOverlayPermission(application) &&
                !progressVisible() && !recovery()) target.performClick()
        }
        lastTap = trigger
        handler.postDelayed(trigger, ViewConfiguration.getDoubleTapTimeout().toLong())
    }

    private fun dropZone(active: Boolean): Boolean {
        val owner = host ?: return false
        if (!active) {
            dropTarget?.let { runCatching { owner.manager.removeViewImmediate(it) } }
            dropTarget = null
            return false
        }
        val theme = shownPalette ?: return false
        val size = application.dp(64)
        val zone = dropTarget ?: ImageView(owner.context).apply {
            val pad = application.dp(19)
            setPadding(pad, pad, pad, pad)
            setImageResource(R.drawable.ic_floating_close)
            contentDescription = application.getString(R.string.ball_dismiss)
            val window = WindowManager.LayoutParams(size, size, owner.windowType,
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE,
                PixelFormat.TRANSLUCENT).apply {
                gravity = Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL
                y = application.dp(20)
            }
            try { owner.manager.addView(this, window) } catch (_: RuntimeException) { return false }
            dropTarget = this
        }
        val metrics = owner.manager.currentWindowMetrics
        val insets = metrics.windowInsets.getInsetsIgnoringVisibility(WindowInsets.Type.systemBars() or WindowInsets.Type.displayCutout())
        val centerX = (metrics.bounds.width() - insets.left - insets.right) / 2
        val centerY = metrics.bounds.height() - insets.top - insets.bottom - size / 2 - application.dp(20)
        val hit = kotlin.math.hypot(state.x + params.width / 2 - centerX,
            state.y + params.height / 2 - centerY) < application.dp(44)
        if (zone.background == null || zone.isSelected != hit) {
            if (hit) zone.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
            zone.isSelected = hit
            zone.background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(if (hit) theme.error else theme.surfaceHigh)
            }
            zone.imageTintList = ColorStateList.valueOf(if (hit) theme.surface else theme.error)
        }
        return hit
    }

    private fun installDrag(target: View) {
        var downX = 0f; var downY = 0f; var lastX = 0f; var lastY = 0f; var dragging = false
        var held = false
        var second = false
        var tracker: VelocityTracker? = null
        val slop = ViewConfiguration.get(application).scaledTouchSlop
        target.setOnTouchListener { _, event ->
            if (target.parent !== view || !state.visible) return@setOnTouchListener true
            if (held && event.actionMasked != MotionEvent.ACTION_DOWN) {
                wheel?.continueHold(event)
                if (event.actionMasked == MotionEvent.ACTION_UP || event.actionMasked == MotionEvent.ACTION_CANCEL ||
                    event.actionMasked == MotionEvent.ACTION_POINTER_DOWN) {
                    pressed = false
                    tracker?.recycle(); tracker = null
                    resetIdleFade()
                }
                return@setOnTouchListener true
            }
            if (event.actionMasked != MotionEvent.ACTION_DOWN && tracker == null) return@setOnTouchListener true
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    pressed = true
                    second = lastTap != null && kotlin.math.hypot(event.rawX - tapX, event.rawY - tapY) <=
                        ViewConfiguration.get(application).scaledDoubleTapSlop
                    cancelTap()
                    resetIdleFade()
                    cancelHold()
                    held = false
                    tracker?.recycle()
                    tracker = VelocityTracker.obtain().apply { addMovement(event) }
                    target.animate().scaleX(0.92f).scaleY(0.92f).setDuration(90L).start()
                    if (!state.expanded) {
                        val hold = Runnable {
                            pendingHold = null
                            if (!dragging && state.visible && !state.expanded && target.parent === view) {
                                held = true
                                target.performLongClick()
                                wheel?.startHold(downX, downY)
                            }
                        }
                        pendingHold = hold
                        handler.postDelayed(hold, ViewConfiguration.getLongPressTimeout().toLong())
                    }
                    downX = event.rawX; downY = event.rawY; lastX = downX; lastY = downY; dragging = false
                    true
                }
                MotionEvent.ACTION_MOVE -> {
                    tracker?.addMovement(event)
                    if (!dragging && (abs(event.rawX - downX) > slop || abs(event.rawY - downY) > slop)) {
                        cancelHold()
                        dragging = true
                    }
                    if (dragging) {
                        state.drag(event.rawX - lastX, event.rawY - lastY)
                        move(animate = false)
                        if (!state.expanded) dropZone(true)
                    }
                    lastX = event.rawX; lastY = event.rawY
                    true
                }
                MotionEvent.ACTION_UP -> {
                    target.animate().scaleX(1f).scaleY(1f).setDuration(140L).start()
                    tracker?.addMovement(event)
                    tracker?.computeCurrentVelocity(1000)
                    val vx = tracker?.xVelocity ?: 0f
                    tracker?.recycle(); tracker = null
                    cancelHold()
                    pressed = false
                    if (dragging) {
                        val hide = !state.expanded && dropZone(true)
                        dropZone(false)
                        if (hide) { hideToday(); return@setOnTouchListener true }
                        if (abs(vx) > 600f) state.drag(vx * 0.05f, 0f)
                        state.release()
                        move(animate = true)
                    } else if (second) openChat() else tap(target, event.rawX, event.rawY)
                    resetIdleFade()
                    true
                }
                MotionEvent.ACTION_CANCEL, MotionEvent.ACTION_POINTER_DOWN -> {
                    pressed = false
                    dropZone(false)
                    target.animate().scaleX(1f).scaleY(1f).setDuration(140L).start()
                    tracker?.recycle(); tracker = null
                    cancelHold()
                    if (dragging) { state.release(); move(animate = true) }
                    resetIdleFade()
                    true
                }
                else -> false
            }
        }
    }

    private fun move(animate: Boolean = false, peeking: Boolean = false) {
        val current = view ?: return
        val hiddenWidth = if (peeking) params.width * 3 / 10 else params.width / 2
        val offset = if (tucked) (if (state.dock.dockLeft) -hiddenWidth else hiddenWidth) else 0
        val targetX = state.x.roundToInt() + offset
        params.flags = if (tucked) params.flags or WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS
            else params.flags and WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS.inv()
        val targetY = state.y.roundToInt()
        snapAnimator?.cancel()
        snapAnimator = null
        if (animate && ValueAnimator.areAnimatorsEnabled() && (params.x != targetX || params.y != targetY)) {
            val startX = params.x
            val startY = params.y
            snapAnimator = ValueAnimator.ofFloat(0f, 1f).apply {
                duration = 200L
                interpolator = DecelerateInterpolator()
                addUpdateListener { anim ->
                    val target = view ?: return@addUpdateListener
                    val f = anim.animatedValue as Float
                    params.x = (startX + (targetX - startX) * f).roundToInt()
                    params.y = (startY + (targetY - startY) * f).roundToInt()
                    try { host?.manager?.updateViewLayout(target, params) } catch (_: RuntimeException) { remove() }
                }
                start()
            }
            return
        }
        params.x = targetX; params.y = targetY
        try { host?.manager?.updateViewLayout(current, params) } catch (_: RuntimeException) { remove() }
    }

    private fun launch(prompt: String?, capture: Boolean) {
        state.collapse()
        remove()
        runCatching { application.startActivity(QuickEntryContract.shortcutIntent(application, prompt, capture)) }
            .onFailure {
                Toast.makeText(application, R.string.quick_ball_launch_failed, Toast.LENGTH_SHORT).show()
                refresh()
            }
    }

    private fun cancelHold() {
        pendingHold?.let { handler.removeCallbacks(it) }
        pendingHold = null
    }

    private fun remove() {
        cancelHold()
        cancelTap()
        pressed = false
        tucked = false
        params.flags = params.flags and WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS.inv()
        dropZone(false)
        wheel?.let { menu ->
            val manager = wheelManager ?: host?.manager
            wheel = null
            wheelManager = null
            state.collapse()
            runCatching { manager?.removeViewImmediate(menu) }
        }
        cancelIdle()
        snapAnimator?.cancel()
        snapAnimator = null
        shownDirect = null
        shownPalette = null
        fallbackSource = null
        val previous = view
        val manager = host?.manager
        view = null; host = null
        if (previous != null) {
            previous.animate().cancel()
            runCatching { manager?.removeViewImmediate(previous) }
        }
    }

    fun destroy() {
        installed = false
        captures = 0
        optionsEditors = 0
        quickActivities = 0
        themeScope?.cancel()
        themeScope = null
        handler.removeCallbacksAndMessages(null)
        application.unregisterActivityLifecycleCallbacks(lifecycle)
        application.unregisterComponentCallbacks(configurationListener)
        runCatching { application.getSystemService(AppOpsManager::class.java).stopWatchingMode(appOpsListener) }
        state.availability(false, false, false)
        remove()
    }

}
