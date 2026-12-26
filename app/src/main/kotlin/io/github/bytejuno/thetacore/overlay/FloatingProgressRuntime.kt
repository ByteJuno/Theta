package io.github.bytejuno.thetacore.overlay

import android.app.Activity
import android.app.ActivityOptions
import android.view.Display
import android.widget.Toast
import android.app.AppOpsManager
import android.app.Application
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.view.Choreographer
import io.github.bytejuno.thetacore.R
import io.github.bytejuno.thetacore.ThetaApplication
import io.github.bytejuno.thetacore.agent.ledger.InvocationRecord
import io.github.bytejuno.thetacore.agent.ledger.Status
import io.github.bytejuno.thetacore.agent.protocol.Role
import io.github.bytejuno.thetacore.automation.automationSessionIntent
import io.github.bytejuno.thetacore.chat.AndroidChatTaskPresence
import io.github.bytejuno.thetacore.chat.ChatSessionOwner
import io.github.bytejuno.thetacore.chat.ChatState
import io.github.bytejuno.thetacore.chat.OutputTaskProgress
import io.github.bytejuno.thetacore.chat.chatOutcome
import io.github.bytejuno.thetacore.chat.messageCopyText
import io.github.bytejuno.thetacore.screen.ScreenCaptureVisibilityHook
import io.github.bytejuno.thetacore.screen.ScreenRuntime
import io.github.bytejuno.thetacore.screen.ThetaAccessibilityService
import io.github.bytejuno.thetacore.sdk.DeviceInfo
import io.github.bytejuno.thetacore.sdk.OutputSurface
import io.github.bytejuno.thetacore.sdk.TaskPhase
import io.github.bytejuno.thetacore.sdk.TaskProgress
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlin.coroutines.resume

internal fun floatingTaskPresence(host: ThetaApplication): AndroidChatTaskPresence {
    val presence = AndroidChatTaskPresence(
        context = host,
        onLiveUpdate = host.floatingProgress::liveUpdate,
        onResult = { sessionId, executionId, state, notice, attention ->
            host.floatingProgress.presentResult(sessionId, executionId, state, notice, attention)
        },
    ) { task ->
        host.floatingProgress.present(task)
        host.plugins.outputSurfaces.present(task)
    }
    host.floatingProgress.onOverlayActiveChanged = { host.quickFloatingBall.refresh() }
    host.floatingProgress.observeForeground(presence::setSuppressLiveUpdate)
    return presence
}

internal fun floatingTaskIntent(host: Context, session: String? = null): Intent =
    automationSessionIntent(host, session?.takeIf { it.isNotBlank() }).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)

internal fun primaryDisplayOptions(): Bundle =
    ActivityOptions.makeBasic().setLaunchDisplayId(Display.DEFAULT_DISPLAY).toBundle()

// A window may not be attached yet at onStart, and non-visual contexts can throw
// from Context.getDisplay(). Prefer the attached view, then the activity display.
internal fun Activity.chatDisplayId(): Int = window?.peekDecorView()?.display?.displayId
    ?: try { display?.displayId ?: Display.DEFAULT_DISPLAY }
    catch (_: UnsupportedOperationException) { Display.DEFAULT_DISPLAY }

internal fun hasPrimaryActivity(displayIds: Iterable<Int?>): Boolean =
    displayIds.any { it == Display.DEFAULT_DISPLAY }

internal fun openFloatingPermissionSettings(context: Context): Boolean = runCatching {
    context.startActivity(Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.fromParts("package", context.packageName, null))
        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
}.isSuccess

/** Built-in OutputSurface, independent of third-party callbacks and their execution budget. */
internal class FloatingProgressRuntime(private val host: Application,
    private val chat: () -> ChatSessionOwner = { (host as ThetaApplication).chat },
) : OutputSurface, ScreenCaptureVisibilityHook {
    override val id = "theta.floating-progress"
    override val displayName get() = host.getString(R.string.floating_progress_title)
    override val priority = Int.MIN_VALUE
    private val preferences = host.getSharedPreferences("floating_progress", Application.MODE_PRIVATE)
    private val enabledState = MutableStateFlow(preferences.getBoolean("enabled", false))
    val enabled = enabledState.asStateFlow()
    private val permissionState = MutableStateFlow(false)
    val permission = permissionState.asStateFlow()
    private val main = Handler(Looper.getMainLooper())
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val window = FloatingProgressWindow(
        context = host,
        stop = ::stop,
        open = { openChat(null) },
        supplement = ::supplement,
        onWindowLost = ::windowLost,
        onOutsideTouch = { takeoverController.onUserTouchSignal() },
    )
    private val touchWatcher = MainScreenTouchWatcherWindow(host) { takeoverController.onUserTouchSignal() }
    private val takeoverController = io.github.bytejuno.thetacore.screen.MainScreenTakeoverController(
        onActiveChanged = { active -> main.post { syncOutsideTouchWatch(active) } },
        onTakeover = { _, sessionId -> main.post { handleUserTakeover(sessionId) } },
    )
    private val glowWindow = OverlayGlowWindow(host)
    private val resultCard = OverlayResultCardWindow(host) { openChat(it) }
    private val minimizeTransition = TaskMinimizeTransitionWindow(host)
    private var leavingForeground = false

    private fun syncOutsideTouchWatch(active: Boolean) {
        if (active && window.isAttached) {
            // Mutual exclusion: reuse FloatingProgressWindow when attached, never add a second window.
            touchWatcher.setActive(false)
            window.setWatchOutsideTouch(true)
        } else {
            window.setWatchOutsideTouch(false)
            touchWatcher.setActive(active)
        }
    }

    private fun handleUserTakeover(sessionId: String?) {
        val current = chat().state.value
        val targetExecId = sessionId?.let { current.activeExecutionIds[it] } ?: current.executionId
        if (targetExecId != null) {
            chat().stop(targetExecId, userAction = true)
            Toast.makeText(host, R.string.main_screen_takeover_toast, Toast.LENGTH_SHORT).show()
        }
    }

    private fun openChat(targetSession: String?) {
        try {
            host.startActivity(floatingTaskIntent(host, targetSession), primaryDisplayOptions())
            // Some OEM background-launch policies silently ignore startActivity.
            main.postDelayed({
                if (resultCard.isVisible && !state.isForeground) {
                    Toast.makeText(host, R.string.floating_open_failed, Toast.LENGTH_SHORT).show()
                }
            }, 2000L)
        } catch (error: RuntimeException) {
            android.util.Log.w("ThetaOverlay", "Unable to open chat: ${error.javaClass.simpleName}")
            Toast.makeText(host, R.string.floating_open_failed, Toast.LENGTH_SHORT).show()
        }
    }

    var onOverlayActiveChanged: ((Boolean) -> Unit)? = null
    private val state: FloatingProgressState = FloatingProgressState(window::render).apply {
        onOverlayOwnedChanged = { owned ->
            syncOutsideTouchWatch(takeoverController.isControlActive)
            onOverlayActiveChanged?.invoke(owned)
        }
        onGlowVisibleChanged = { visible -> glowWindow.render(visible) }
    }
    val isOverlayActive: Boolean get() = state.overlayOwned || state.liveUpdateTaskId != null
    private var foregroundObserver: ((Boolean) -> Unit)? = null

    fun liveUpdate(taskId: String?) {
        if (state.liveUpdateTaskId == taskId) return
        state.liveUpdate(taskId)
        onOverlayActiveChanged?.invoke(isOverlayActive)
    }

    fun observeForeground(observer: (Boolean) -> Unit) {
        foregroundObserver = observer
        observer(state.isForeground)
    }

    /**
     * Triggered from MainActivity.onUserLeaveHint() when the user swipes home or switches apps.
     * Promotes Live Capsule (流体云) early and plays a shrink-to-capsule / shrink-to-floating-window
     * handoff animation while a task is actively running.
     */
    fun onUserLeavingForeground(activity: Activity) {
        if (activity.chatDisplayId() != Display.DEFAULT_DISPLAY) return
        val currentTask = state.task
        if (currentTask == null || currentTask.needsAttention) return
        leavingForeground = true
        // Promote the system Live Capsule (流体云) right as the user leaves so it arrives in sync.
        foregroundObserver?.invoke(false)
        val target = resolveTaskMinimizeTarget(
            hasRunningTask = true,
            floatingEnabled = enabled.value,
            hasOverlayPermission = permission.value,
            liveUpdateActive = state.liveUpdateTaskId == currentTask.taskId,
            screenControlTask = isScreenControlTask(currentTask),
        )
        when (target) {
            TaskMinimizeTarget.FLOATING_WINDOW -> {
                val played = minimizeTransition.play(
                    target = target,
                    floatingOffsetX = window.params.x,
                    floatingY = window.params.y,
                )
                if (played) window.prepareMinimizeLanding(delayMs = 120L)
                state.foreground(false)
            }
            TaskMinimizeTarget.LIVE_CAPSULE -> {
                minimizeTransition.play(target = target)
            }
            TaskMinimizeTarget.NONE -> Unit
        }
    }

    private fun updateForeground() {
        // A self-inspection run may have a resumed Theta activity on a private display.
        val visible = hasPrimaryActivity(started.map { it.chatDisplayId() })
        if (visible) {
            minimizeTransition.cancel()
            resultCard.dismiss()
        }
        takeoverController.setAppForeground(visible)
        val wasLeaving = leavingForeground
        if (visible && wasLeaving) {
            leavingForeground = false
            state.foreground(true)
            foregroundObserver?.invoke(true)
            return
        }
        if (!visible) leavingForeground = false
        if (state.isForeground == visible) return
        // Hide before demoting on entry; reserve the system slot before rendering on exit.
        if (visible) state.foreground(true)
        foregroundObserver?.invoke(visible)
        if (!visible) state.foreground(false)
    }

    private var sessionId: String? = null
    private var progress: TaskProgress? = null
    private var latestThought: String = ""
    private val toolExecutionIds = linkedSetOf<String>()
    private val started = mutableSetOf<Activity>()
    private var installed = false

    private fun windowLost() {
        glowWindow.remove()
        state.windowLost()
        syncOutsideTouchWatch(takeoverController.isControlActive)
    }

    fun install() {
        if (installed) return
        installed = true
        ScreenRuntime.mainScreenGuard = takeoverController
        ScreenRuntime.disarmMainScreenRun = { runId -> takeoverController.disarmRun(runId) }
        ScreenRuntime.onGestureCancelledByUser = { takeoverController.onGestureCancelledByUser() }
        state.enabled(enabled.value)
        refreshPermission()
        scope.launch { chat().state.collect(::refreshTask) }
        scope.launch {
            chat().liveThought.collect { thought ->
                latestThought = thought
                refreshSubtitle(chat().state.value)
            }
        }
        scope.launch {
            ThetaAccessibilityService.readiness.collect { refreshPermission() }
        }
        scope.launch {
            io.github.bytejuno.thetacore.ui.theme.themePreferenceStore(host).updates.collect {
                glowWindow.refreshTheme()
                window.refreshTheme()
            }
        }
        val virtualDisplay = io.github.bytejuno.thetacore.screen.virtualdisplay.VirtualDisplayRuntime.get(host)
        state.virtualDisplayPreferred(virtualDisplay.preference.value)
        scope.launch {
            virtualDisplay.preference.collect { state.virtualDisplayPreferred(it) }
        }
        scope.launch {
            virtualDisplay.session.state.collect {
                updateForeground()
                val activeVirtual = it.displayId != null && !it.closing
                takeoverController.setVirtualDisplayActive(activeVirtual)
                state.virtualDisplay(it.executionId.takeIf { _ -> activeVirtual })
            }
        }
        ScreenRuntime.captureVisibilityHook = this
        // Like AndroidX ProcessLifecycleOwner, count started activities rather than retaining
        // one Activity's resumed flag. No Activity or Compose lifetime owns an active task.
        host.registerActivityLifecycleCallbacks(object : Application.ActivityLifecycleCallbacks {
            override fun onActivityStarted(activity: Activity) {
                started += activity
                updateForeground()
            }
            override fun onActivityStopped(activity: Activity) { started -= activity; updateForeground() }
            override fun onActivityResumed(activity: Activity) { updateForeground(); refreshPermission() }
            override fun onActivityCreated(activity: Activity, savedInstanceState: Bundle?) = Unit
            override fun onActivityPaused(activity: Activity) = Unit
            override fun onActivitySaveInstanceState(activity: Activity, outState: Bundle) = Unit
            override fun onActivityDestroyed(activity: Activity) { started -= activity; updateForeground() }
        })
        runCatching { host.getSystemService(AppOpsManager::class.java).startWatchingMode(
            AppOpsManager.OPSTR_SYSTEM_ALERT_WINDOW, host.packageName,
            AppOpsManager.OnOpChangedListener { _, _ -> main.post { refreshPermission() } }) }
            .onFailure { android.util.Log.w("ThetaOverlay", "Permission watch unavailable: ${it.javaClass.simpleName}") }
    }

    fun setEnabled(value: Boolean) {
        preferences.edit().putBoolean("enabled", value).apply()
        enabledState.value = value
        if (!value) resultCard.dismiss()
        state.enabled(value)
        refreshPermission()
    }

    private fun refreshPermission() {
        permissionState.value = hasOverlayPermission(host)
        state.permission(permission.value)
    }

    override fun isAvailable(device: DeviceInfo) = enabled.value && permission.value
    override fun show(task: TaskProgress) { onMain { present(task) } }
    override fun clear(taskId: String) { onMain { state.clear(taskId) } }
    private fun onMain(action: () -> Unit) {
        if (Looper.myLooper() == Looper.getMainLooper()) action() else main.post(action)
    }

    fun present(task: TaskProgress?) {
        sessionId = chat().state.value.sessionId
        progress = task
        if (task?.phase == TaskPhase.TOOL) {
            toolExecutionIds += task.taskId
            while (toolExecutionIds.size > 32) toolExecutionIds.remove(toolExecutionIds.first())
        }
        if (task != null) resultCard.dismiss()
        refreshTask(chat().state.value)
    }

    fun presentResult(sessionId: String, executionId: String, chatState: ChatState, notice: Int, attention: Boolean) {
        val usedTool = toolExecutionIds.remove(executionId)
        if (attention || !enabled.value || !permission.value || state.isForeground) return
        if (!usedTool) return
        if (notice != R.string.chat_complete && notice != R.string.chat_model_failed) return
        val failed = notice == R.string.chat_model_failed || chatState.error != null
        val title = host.getString(if (failed) R.string.floating_result_title_failed else R.string.floating_result_title_done)
        val body = when {
            chatState.error != null -> host.getString(chatState.error)
            notice == R.string.chat_complete && !chatState.showingOlder ->
                chatState.messages.lastOrNull()?.takeIf { it.role == Role.ASSISTANT }?.let(::messageCopyText)
            notice == R.string.chat_model_failed -> chatState.result?.let { host.getString(chatOutcome(it)) }
            else -> null
        }.orEmpty().trim()
        if (body.isBlank()) return
        resultCard.show(OverlayResultPayload(sessionId = sessionId, title = title, body = body, failed = failed))
    }

    private fun refreshTask(chat: ChatState) {
        val activeExecutions = buildSet {
            if (chat.active) chat.executionId?.let(::add)
            addAll(chat.activeExecutionIds.values)
        }
        if (progress?.taskId !in activeExecutions) progress = null
        sessionId = chat.sessionId
        if (chat.active || activeExecutions.isNotEmpty()) resultCard.dismiss()
        // Runtime events describe an admitted execution. Saved approvals and late exits
        // are durable chat state and can arrive without any runtime event at all.
        val displayedTask = when {
            chat.active -> progress?.takeIf { it.taskId == chat.executionId }
                ?: chat.executionId?.let { OutputTaskProgress(it, TaskPhase.MODEL, null) }
            else -> floatingAttention(chat) ?: if (activeExecutions.isNotEmpty()) {
                progress ?: chat.activeExecutionIds.values.lastOrNull()?.let { OutputTaskProgress(it, TaskPhase.MODEL, null) }
            } else null
        }
        state.present(displayedTask)
        refreshSubtitle(chat)
    }

    private fun refreshSubtitle(chat: ChatState) {
        val current = state.task
        if (current == null || current.needsAttention) {
            state.subtitle("")
            return
        }
        val line = when (current.phase) {
            TaskPhase.TOOL -> {
                val runningRecord = chat.records.values.firstOrNull { it.state == Status.RUNNING && it.pending == null }
                val progressNote = runningRecord?.let { chat.toolProgress[it.callId]?.text }
                progressNote?.takeIf { it.isNotBlank() } ?: runningRecord?.let(::extractToolArgsPreview).orEmpty()
            }
            TaskPhase.MODEL -> latestThought
            else -> ""
        }
        state.subtitle(line)
    }

    private fun supplement(text: String) {
        val current = chat().state.value
        val sid = current.sessionId ?: return
        if (current.active) {
            chat().controls.enqueue(sid, text, emptyList(), emptyList(), null, interrupt = true)
        } else {
            chat().send(text)
        }
    }

    private fun stop(task: FloatingTask) {
        refreshTask(chat().state.value)
        if (task != state.task) return
        val virtual = io.github.bytejuno.thetacore.screen.virtualdisplay.VirtualDisplayRuntime.get(host).session
        virtual.state.value.takeIf { it.executionId == task.taskId }?.let { virtual.stopFromUser(it) }
        stopFloatingTask(task, sessionId, chat().state.value) { execution, pendingSession, request ->
            chat().stop(execution, pendingSession, request)
        }
    }

    override suspend fun beforeCapture() = withContext(Dispatchers.Main.immediate) {
        minimizeTransition.cancel()
        (host as? ThetaApplication)?.quickFloatingBall?.setCapturing(true)
        state.beforeCapture()
        // removeViewImmediate detaches the surface; cross two vsync boundaries before capture.
        // This is ordering, not a claim that OEM compositor latency has been device-verified.
        repeat(2) { awaitFrame() }
    }

    override suspend fun afterCapture() = withContext(Dispatchers.Main.immediate) {
        refreshPermission()
        state.afterCapture()
        (host as? ThetaApplication)?.quickFloatingBall?.setCapturing(false)
        Unit
    }

    private suspend fun awaitFrame() = suspendCancellableCoroutine { continuation ->
        val choreographer = Choreographer.getInstance()
        val callback = Choreographer.FrameCallback { if (continuation.isActive) continuation.resume(Unit) }
        continuation.invokeOnCancellation { choreographer.removeFrameCallback(callback) }
        choreographer.postFrameCallback(callback)
    }
}

internal fun extractToolArgsPreview(record: InvocationRecord): String {
    val key = record.input.definition?.toolKey.orEmpty()
    val raw = record.input.argsJson
    if (raw.isBlank()) return ""
    val obj = runCatching { Json.parseToJsonElement(raw) as? JsonObject }.getOrNull() ?: return ""
    fun str(k: String) = (obj[k] as? JsonPrimitive)?.contentOrNull?.trim()?.takeIf { it.isNotEmpty() }
    return when (key) {
        "host/screen_tap", "host/screen_long_press" -> {
            val x = str("x"); val y = str("y")
            if (x != null && y != null) "($x, $y)" else ""
        }
        "host/screen_tap_element", "host/screen_long_press_element" -> {
            str("index")?.let { "#$it" }.orEmpty()
        }
        "host/screen_scroll" -> {
            val dir = str("direction")
            val amt = str("amount")
            listOfNotNull(dir, amt).joinToString(" ")
        }
        "host/screen_wait" -> {
            str("waitForText")?.take(32) ?: str("waitForPackage")?.take(32) ?: str("durationMs")?.let { "${it}ms" } ?: ""
        }
        "host/screen_zoom" -> {
            val x1 = str("x1"); val y1 = str("y1"); val x2 = str("x2"); val y2 = str("y2")
            if (x1 != null && y1 != null && x2 != null && y2 != null) "[$x1,$y1,$x2,$y2]" else ""
        }
        "host/screen_swipe" -> {
            val x1 = str("startX") ?: str("x1"); val y1 = str("startY") ?: str("y1")
            val x2 = str("endX") ?: str("x2"); val y2 = str("endY") ?: str("y2")
            if (x1 != null && y1 != null && x2 != null && y2 != null) "($x1,$y1) → ($x2,$y2)" else ""
        }
        "host/screen_input_text" -> str("text")?.take(48).orEmpty()
        "host/screen_key" -> str("key").orEmpty()
        "host/app_search" -> str("query")?.take(48).orEmpty()
        "host/app_launch" -> str("packageName") ?: str("package") ?: str("app") ?: ""
        "host/web_search" -> str("query")?.take(48).orEmpty()
        "host/web_fetch", "host/device_open_url" -> str("url")?.take(56).orEmpty()
        "host/root_shell" -> str("command")?.take(48).orEmpty()
        else -> str("query") ?: str("text") ?: str("url") ?: str("path") ?: ""
    }
}
