package io.github.bytejuno.thetacore.overlay

import android.app.Activity
import android.app.ActivityOptions
import android.view.Display
import android.widget.Toast
import android.app.AppOpsManager
import android.app.Application
import android.app.KeyguardManager
import android.os.PowerManager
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
import io.github.bytejuno.thetacore.chat.ChatTaskProgress
import io.github.bytejuno.thetacore.chat.OutputTaskProgress
import io.github.bytejuno.thetacore.chat.acceptsTaskSupplement
import io.github.bytejuno.thetacore.chat.chatOutcome
import io.github.bytejuno.thetacore.chat.messageCopyText
import io.github.bytejuno.thetacore.chat.taskProgress
import io.github.bytejuno.thetacore.screen.ScreenCaptureVisibilityHook
import io.github.bytejuno.thetacore.screen.ScreenRuntime
import io.github.bytejuno.thetacore.screen.virtualdisplay.VirtualDisplayRuntime
import io.github.bytejuno.thetacore.screen.virtualdisplay.ScreenPause
import io.github.bytejuno.thetacore.screen.ThetaAccessibilityService
import io.github.bytejuno.thetacore.sdk.DeviceInfo
import io.github.bytejuno.thetacore.sdk.OutputSurface
import io.github.bytejuno.thetacore.sdk.TaskPhase
import io.github.bytejuno.thetacore.sdk.TaskProgress
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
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
    host.floatingProgress.observeControl(presence::isWaitingForUser, presence::setScreenControl)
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
        open = { openChat(sessionId) },
        supplement = ::supplement,
        onWindowLost = ::windowLost,
        onPauseChange = ::changePause,
    )
    private val glowWindow = OverlayGlowWindow(host)
    private var capturedGlowTask: String? = null
    private val resultCard = OverlayResultCardWindow(host) { openChat(it) }
    private var leavingForeground = false

    fun changePause(request: FloatingTask) {
        refreshTask(chat().state.value)
        val current = state.task ?: return
        if (current.taskId != request.taskId || !current.canPause || !request.canPause ||
            current.pause != request.pause) return
        val routes = VirtualDisplayRuntime.controlRoutes
        when (current.pause) {
            null -> routes.pause(current.taskId)
            ScreenPause.PAUSED -> routes.resume(current.taskId)
            ScreenPause.PAUSING -> return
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

    private var controlObserver: ((ControlNotice?) -> Unit)? = null
    private var waitingForUser: (String) -> Boolean = { false }
    private val foregroundControl = MutableStateFlow<ControlTarget?>(null)
    val inAppControl = foregroundControl.asStateFlow()
    private val fallbackTask = MutableStateFlow<FloatingTask?>(null)
    val inAppTask = fallbackTask.asStateFlow()
    var onOverlayActiveChanged: ((Boolean) -> Unit)? = null
    private val state: FloatingProgressState = FloatingProgressState(window::render).apply {
        onOverlayOwnedChanged = { owned ->
            onOverlayActiveChanged?.invoke(owned)
        }
        onGlowVisibleChanged = { visible ->
            glowWindow.render(visible, restoring = capturedGlowTask != null && capturedGlowTask == task?.taskId)
        }
        onPresentationChanged = { notice, fallback ->
            fallbackTask.value = task?.takeIf { fallback != null }
            foregroundControl.value = fallback
            controlObserver?.invoke(notice)
        }
    }
    val isOverlayActive: Boolean get() = state.overlayOwned || state.liveUpdateTaskId != null
    val isFloatingWindowOwned: Boolean get() = state.overlayOwned
    private var foregroundObserver: ((Boolean) -> Unit)? = null

    fun liveUpdate(taskId: String?) {
        if (state.liveUpdateTaskId == taskId) return
        state.liveUpdate(taskId)
        if (state.task?.monitoring == true) refreshTask(chat().state.value)
        onOverlayActiveChanged?.invoke(isOverlayActive)
    }

    fun observeControl(waiting: (String) -> Boolean = { false }, observer: (ControlNotice?) -> Unit) {
        waitingForUser = waiting
        controlObserver = observer
        observer(state.task?.let { task -> task.control?.let { ControlNotice(task.taskId, it, state.overlayOwned, task.pause) } })
    }

    fun observeForeground(observer: (Boolean) -> Unit) {
        foregroundObserver = observer
        observer(state.isForeground)
    }

    /**
     * Triggered from the chat or quick assistant via onUserLeaveHint() when the user swipes home or switches apps.
     * Promotes the system Live Capsule (流体云) early so the OS handles its native transition in sync.
     */
    fun onUserLeavingForeground(activity: Activity) {
        if (leavingForeground || !state.isForeground || activity !in started ||
            activity.chatDisplayId() != Display.DEFAULT_DISPLAY) return
        // A second visible Theta window still owns the foreground. Let onStop decide.
        if (started.any { it !== activity && it.chatDisplayId() == Display.DEFAULT_DISPLAY }) return
        // A Home hint can arrive before either the route collector or the progress callback.
        // Resolve the same task as the window, without rendering or changing the SELF label.
        val current = chat().state.value
        val selection = selectTask(current)
        val task = selection.task ?: return
        if (selection.control != null || task.phase == TaskPhase.COMPLETED || task.waitingUser ||
            waitingForUser(task.taskId)) return
        val run = current.timelineTiming?.runId
        if (current.active && current.executionId == task.taskId && run != null) {
            val records = current.records.values.filter { it.input.runId == run }
            when (taskProgress(records)) {
                ChatTaskProgress.Approval, ChatTaskProgress.Recovery -> return
                else -> Unit
            }
        }
        leavingForeground = true
        foregroundObserver?.invoke(false)
    }

    private fun updateForeground() {
        // A self-inspection run may have a resumed Theta activity on a private display.
        val visible = hasPrimaryActivity(started.map { it.chatDisplayId() })
        if (visible) {
            resultCard.dismiss()
        }
        val wasLeaving = leavingForeground
        if (visible && wasLeaving) {
            leavingForeground = false
            state.foreground(true)
            foregroundObserver?.invoke(true)
            return
        }
        if (!visible) leavingForeground = false
        if (state.isForeground == visible) return
        // Change the control label before posting to SystemUI. Passive tasks reserve the slot first.
        val updateStateFirst = if (state.task?.control != null) !visible else visible
        if (updateStateFirst) state.foreground(visible)
        foregroundObserver?.invoke(visible)
        if (!updateStateFirst) state.foreground(visible)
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
    }

    fun install() {
        if (installed) return
        installed = true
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
        val virtualDisplay = VirtualDisplayRuntime.get(host)
        scope.launch {
            combine(virtualDisplay.session.state, VirtualDisplayRuntime.controlRoutes.active) { _, _ -> Unit }
                .collect {
                    updateForeground()
                    refreshTask(chat().state.value)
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
        if (task?.phase == TaskPhase.TOOL && task.taskId !in chat().state.value.monitorSessions) {
            toolExecutionIds += task.taskId
            while (toolExecutionIds.size > 32) toolExecutionIds.remove(toolExecutionIds.first())
        }
        if (task != null) resultCard.dismiss()
        refreshTask(chat().state.value)
    }

    fun presentResult(sessionId: String, executionId: String, chatState: ChatState, notice: Int, attention: Boolean) {
        val usedTool = toolExecutionIds.remove(executionId)
        if (chatState.returnFromMainScreen && !attention && notice == R.string.chat_complete) {
            returnAfterControl(sessionId, executionId)
        }
        if (attention || !enabled.value || !permission.value || state.isForeground || state.task?.monitoring == true) return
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

    private fun returnAfterControl(sessionId: String, executionId: String) {
        // Result delivery runs outside the owner gate. A different session, new turn,
        // lock screen or fresh control target must win over a late presentation.
        val current = chat().state.value
        if (state.isForeground || current.sessionId != sessionId || current.completedSpeechExecution != executionId ||
            current.loading || current.active || current.pending || current.error != null ||
            VirtualDisplayRuntime.controlRoutes.active.value.main.isNotEmpty() ||
            !host.getSystemService(PowerManager::class.java).isInteractive ||
            host.getSystemService(KeyguardManager::class.java).isKeyguardLocked) return
        try {
            host.startActivity(floatingTaskIntent(host, sessionId), primaryDisplayOptions())
        } catch (error: RuntimeException) {
            android.util.Log.w("ThetaOverlay", "Chat return unavailable: ${error.javaClass.simpleName}")
        }
        // Android can silently decline a background launch. Keep the normal notification
        // and result card until the chat is actually visible, without a retry loop.
    }

    private data class TaskSelection(
        val task: TaskProgress?,
        val control: Pair<String, ControlTarget>?,
        val pause: ScreenPause?,
        val executions: Set<String>,
    )

    private fun selectTask(chat: ChatState): TaskSelection {
        val activeExecutions = buildSet {
            if (chat.active) chat.executionId?.let(::add)
            addAll(chat.activeExecutionIds.values)
        }
        val progress = progress?.takeIf { it.taskId in activeExecutions }
        val display = VirtualDisplayRuntime.get(host).session.state.value
        // Another conversation can keep the service running while a screen task awaits approval.
        val routes = VirtualDisplayRuntime.controlRoutes.active.value
        val control = activeControl(activeExecutions, routes, display, waitingForUser)
        // Runtime events describe an admitted execution. Saved approvals and late exits
        // are durable chat state and can arrive without any runtime event at all.
        val attention = if (chat.active) null else floatingAttention(chat)
        val displayedTask = when {
            control != null -> progress?.takeIf { it.taskId == control.first }
                ?: OutputTaskProgress(control.first, TaskPhase.MODEL, null)
            attention != null -> attention
            progress != null && !state.isForeground && progress.taskId == state.liveUpdateTaskId -> progress
            chat.active -> progress?.takeIf { it.taskId == chat.executionId }
                ?: chat.executionId?.let { OutputTaskProgress(it, TaskPhase.MODEL, null) }
            else -> if (activeExecutions.isNotEmpty()) {
                progress ?: chat.activeExecutionIds.values.lastOrNull()?.let { OutputTaskProgress(it, TaskPhase.MODEL, null) }
            } else chat.monitorProgress(state.liveUpdateTaskId)
        }
        return TaskSelection(displayedTask, control, control?.first?.let(routes.pauses::get), activeExecutions)
    }

    private fun refreshTask(chat: ChatState) {
        val (displayedTask, control, pause, activeExecutions) = selectTask(chat)
        if (progress?.taskId !in activeExecutions) progress = null
        if (chat.active || activeExecutions.isNotEmpty() || chat.monitorSessions.isNotEmpty()) resultCard.dismiss()
        val monitorSession = displayedTask?.taskId?.let(chat.monitorSessions::get)
        sessionId = monitorSession ?: chat.activeExecutionIds.entries.firstOrNull { it.value == displayedTask?.taskId }?.key
            ?: chat.sessionId
        state.present(displayedTask, control?.second, canSupplement = chat.acceptsTaskSupplement(displayedTask?.taskId),
            monitoring = monitorSession != null, pause = pause)
        refreshSubtitle(chat)
    }

    private fun refreshSubtitle(chat: ChatState) {
        val current = state.task
        if (current == null || current.needsAttention || current.control != null || current.taskId != chat.executionId) {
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

    private fun supplement(request: FloatingSupplement) {
        val owner = chat()
        val current = owner.state.value
        val sid = current.sessionId ?: return
        val displayed = state.task ?: return
        if (!displayed.canSupplement || displayed.taskId != request.executionId || sessionId != sid ||
            !current.acceptsTaskSupplement(request.executionId)) return
        owner.controls.enqueue(sid, request.text, emptyList(), emptyList(), null,
            interrupt = true, expectedExecution = request.executionId)
    }

    private fun stop(task: FloatingTask) {
        refreshTask(chat().state.value)
        if (task.monitoring || task.taskId != state.task?.taskId || task.needsAttention != state.task?.needsAttention) return
        val virtual = VirtualDisplayRuntime.get(host).session
        virtual.state.value.takeIf { it.executionId == task.taskId }?.let { virtual.stopFromUser(it) }
        stopFloatingTask(task, sessionId, chat().state.value) { execution, pendingSession, request ->
            chat().stop(execution, pendingSession, request)
        }
    }

    override suspend fun beforeCapture() = withContext(Dispatchers.Main.immediate) {
        val ball = (host as? ThetaApplication)?.quickFloatingBall
        val hadOverlay = ball?.hasVisibleOverlay == true || window.isAttached || state.overlayOwned || state.glowVisible
        ball?.setCapturing(true)
        if (!state.capturing) {
            capturedGlowTask = state.task?.taskId?.takeIf { state.glowVisible }
            window.prepareForCapture(state.task?.taskId)
        }
        state.beforeCapture()
        // A normal fade can outlast the two frame boundaries and leak into a capture.
        glowWindow.remove()
        // removeViewImmediate detaches the surface; cross two vsync boundaries only when an overlay was shown.
        if (hadOverlay) {
            repeat(2) { awaitFrame() }
        }
    }

    override suspend fun afterCapture() = withContext(Dispatchers.Main.immediate) {
        refreshPermission()
        state.afterCapture()
        if (!state.capturing) {
            window.prepareForCapture(null)
            capturedGlowTask = null
        }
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
    if (key.startsWith("host/screen_") || key == "host/app_launch") return ""
    val obj = runCatching { Json.parseToJsonElement(raw) as? JsonObject }.getOrNull() ?: return ""
    fun str(k: String) = (obj[k] as? JsonPrimitive)?.contentOrNull?.trim()?.takeIf { it.isNotEmpty() }
    return when (key) {
        "host/app_search" -> str("query")?.take(48).orEmpty()
        "host/web_search" -> str("query")?.take(48).orEmpty()
        "host/web_fetch", "host/device_open_url" -> str("url")?.take(56).orEmpty()
        "host/root_shell" -> str("command")?.take(48).orEmpty()
        else -> str("query") ?: str("text") ?: str("url") ?: str("path") ?: ""
    }
}
