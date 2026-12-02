package io.github.bytejuno.thetacore.overlay

import io.github.bytejuno.thetacore.chat.OutputTaskProgress
import io.github.bytejuno.thetacore.sdk.TaskPhase
import io.github.bytejuno.thetacore.sdk.TaskProgress

internal data class FloatingTask(val taskId: String, val phase: TaskPhase, val toolName: String?, val builtinToolKey: String? = null) {
    val needsAttention get() = phase == TaskPhase.APPROVAL || phase == TaskPhase.RECOVERY
}

/** Main-thread state. Capture nesting never restores an obsolete or disabled task. */
internal class FloatingProgressState(private val render: (FloatingTask?) -> Boolean) {
    var task: FloatingTask? = null; private set
    var overlayOwned: Boolean = false; private set
    var onOverlayOwnedChanged: ((Boolean) -> Unit)? = null
    private var enabled = false
    private var permission = false
    private var foreground = false
    private var toolTask = false
    private var captures = 0

    fun present(progress: TaskProgress?) {
        if (task?.taskId != progress?.taskId) toolTask = false
        task = progress?.takeUnless { it.phase == TaskPhase.COMPLETED }
            ?.let { FloatingTask(it.taskId, it.phase, it.toolName, (it as? OutputTaskProgress)?.builtinToolKey) }
        // Frozen model names may be namespaced or hashed. Keep every tool chain visible,
        // including screen tools, rather than guessing a tool identity from its alias.
        if (task?.phase == TaskPhase.TOOL) toolTask = true
        refresh()
    }
    fun clear(taskId: String) { if (task?.taskId == taskId) { task = null; toolTask = false; refresh() } }
    fun enabled(value: Boolean) { enabled = value; refresh() }
    fun permission(value: Boolean) { permission = value; refresh() }
    fun foreground(value: Boolean) { foreground = value; refresh() }
    fun beforeCapture() { captures++; refresh() }
    fun afterCapture() { if (captures > 0) captures--; refresh() }
    private fun refresh() {
        val eligible = task?.takeIf { enabled && permission && (!foreground || toolTask || it.needsAttention) }
        val attached = render(eligible?.takeIf { captures == 0 })
        setOwned(eligible != null && (attached || (captures > 0 && overlayOwned)))
    }

    fun windowLost() = setOwned(false)

    private fun setOwned(owned: Boolean) {
        if (overlayOwned != owned) {
            overlayOwned = owned
            onOverlayOwnedChanged?.invoke(owned)
        }
    }
}
