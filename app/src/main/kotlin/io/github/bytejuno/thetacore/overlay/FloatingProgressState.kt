package io.github.bytejuno.thetacore.overlay

import io.github.bytejuno.thetacore.chat.OutputTaskProgress
import io.github.bytejuno.thetacore.sdk.TaskPhase
import io.github.bytejuno.thetacore.sdk.TaskProgress

internal data class FloatingTask(
    val taskId: String,
    val phase: TaskPhase,
    val toolName: String?,
    val builtinToolKey: String? = null,
    val subtitle: String = "",
    val virtualDisplay: Boolean = false,
) {
    val needsAttention get() = phase == TaskPhase.APPROVAL || phase == TaskPhase.RECOVERY
}

internal fun isScreenControlTask(task: FloatingTask): Boolean {
    if (task.virtualDisplay) return true
    val builtin = task.builtinToolKey.orEmpty()
    if (builtin.startsWith("host/screen_") || builtin == "host/app_launch") return true
    val name = task.toolName.orEmpty()
    return name.startsWith("screen_") || name == "app_launch" || name.contains("screen_")
}

/** Main-thread state. Capture nesting never restores an obsolete or disabled task. */
internal class FloatingProgressState(private val render: (FloatingTask?) -> Boolean) {
    var task: FloatingTask? = null; private set
    var overlayOwned: Boolean = false; private set
    var glowVisible: Boolean = false; private set
    var onOverlayOwnedChanged: ((Boolean) -> Unit)? = null
    var onGlowVisibleChanged: ((Boolean) -> Unit)? = null
    private var enabled = false
    private var permission = false
    private var foreground = false
    var liveUpdateTaskId: String? = null; private set

    fun liveUpdate(taskId: String?) {
        if (liveUpdateTaskId == taskId) return
        liveUpdateTaskId = taskId
        refresh()
    }

    private var toolTask = false
    private var captures = 0
    private var subtitle = ""
    private var virtualRun: String? = null
    private var virtualDisplayPreferred = false

    fun present(progress: TaskProgress?) {
        if (task?.taskId != progress?.taskId) {
            toolTask = false
            subtitle = ""
        }
        task = progress?.takeUnless { it.phase == TaskPhase.COMPLETED }
            ?.let { FloatingTask(it.taskId, it.phase, it.toolName, (it as? OutputTaskProgress)?.builtinToolKey, subtitle, virtualRun == it.taskId) }
        // Frozen model names may be namespaced or hashed. Track every tool chain for background glow,
        // including screen tools, rather than guessing a tool identity from its alias.
        if (task?.phase == TaskPhase.TOOL) toolTask = true
        refresh()
    }
    fun virtualDisplay(runId: String?) {
        virtualRun = runId
        task = task?.let { it.copy(virtualDisplay = it.taskId == runId) }
        refresh()
    }
    fun virtualDisplayPreferred(value: Boolean) {
        if (virtualDisplayPreferred == value) return
        virtualDisplayPreferred = value
        refresh()
    }
    fun subtitle(value: String) {
        val cleaned = value.trim()
        if (subtitle == cleaned) return
        subtitle = cleaned
        task = task?.copy(subtitle = cleaned)
        refresh()
    }
    fun clear(taskId: String) { if (task?.taskId == taskId) { task = null; toolTask = false; subtitle = ""; refresh() } }
    fun enabled(value: Boolean) { enabled = value; refresh() }
    fun permission(value: Boolean) { permission = value; refresh() }
    fun foreground(value: Boolean) { foreground = value; refresh() }
    fun beforeCapture() { captures++; refresh() }
    fun afterCapture() { if (captures > 0) captures--; refresh() }
    val hadToolTask: Boolean get() = toolTask
    val isForeground: Boolean get() = foreground
    private fun refresh() {
        val eligible = task?.takeIf {
            enabled && permission && !foreground && (it.taskId != liveUpdateTaskId || isScreenControlTask(it))
        }
        val shown = eligible?.takeIf { captures == 0 }
        val attached = render(shown)
        setOwned(eligible != null && (attached || (captures > 0 && overlayOwned)))
        setGlow(attached && shown != null && !shown.needsAttention && toolTask && !shown.virtualDisplay && !virtualDisplayPreferred)
    }

    fun windowLost() {
        setOwned(false)
        setGlow(false)
    }

    private fun setOwned(owned: Boolean) {
        if (overlayOwned != owned) {
            overlayOwned = owned
            onOverlayOwnedChanged?.invoke(owned)
        }
    }

    private fun setGlow(visible: Boolean) {
        if (glowVisible != visible) {
            glowVisible = visible
            onGlowVisibleChanged?.invoke(visible)
        }
    }
}
