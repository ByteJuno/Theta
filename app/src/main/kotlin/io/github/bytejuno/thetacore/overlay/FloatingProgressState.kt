package io.github.bytejuno.thetacore.overlay

import io.github.bytejuno.thetacore.chat.OutputTaskProgress
import io.github.bytejuno.thetacore.screen.virtualdisplay.ScreenPause
import io.github.bytejuno.thetacore.sdk.TaskPhase
import io.github.bytejuno.thetacore.sdk.TaskProgress

internal data class FloatingTask(
    val taskId: String,
    val phase: TaskPhase,
    val toolName: String?,
    val builtinToolKey: String? = null,
    val subtitle: String = "",
    val control: ControlTarget? = null,
    val canSupplement: Boolean = true,
    val monitoring: Boolean = false,
    val pause: ScreenPause? = null,
) {
    val canPause get() = !monitoring && !needsAttention && (control == ControlTarget.MAIN || control == ControlTarget.SELF)
    val virtualDisplay get() = control == ControlTarget.VIRTUAL
    val needsAttention get() = phase == TaskPhase.APPROVAL || phase == TaskPhase.RECOVERY
}

internal fun capsuleExample() = FloatingTask("preview", TaskPhase.TOOL, null, "host/screen_tap", control = ControlTarget.MAIN)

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
        if (task?.control == null) refresh() else publishControl()
    }

    private var captures = 0
    val capturing get() = captures > 0
    private var subtitle = ""
    var onPresentationChanged: (ControlNotice?, ControlTarget?) -> Unit = { _, _ -> }

    fun present(progress: TaskProgress?, control: ControlTarget? = null, canSupplement: Boolean = true,
        monitoring: Boolean = false, pause: ScreenPause? = null) {
        if (task?.taskId != progress?.taskId) subtitle = ""
        task = progress?.takeUnless { it.phase == TaskPhase.COMPLETED }
            ?.let { progress ->
                val target = if (progress.waitingUser) null else control?.forForeground(foreground)
                FloatingTask(progress.taskId, progress.phase, progress.toolName, (progress as? OutputTaskProgress)?.builtinToolKey,
                    if (target != null || task?.control != null) "" else subtitle, target, canSupplement && !monitoring, monitoring,
                    pause.takeIf { target == ControlTarget.MAIN || target == ControlTarget.SELF })
            }
        if (task?.control != null) subtitle = ""
        refresh()
    }
    fun subtitle(value: String) {
        val cleaned = if (task?.control != null) "" else value.trim()
        if (subtitle == cleaned) return
        subtitle = cleaned
        task = task?.copy(subtitle = cleaned)
        refresh()
    }
    fun clear(taskId: String) { if (task?.taskId == taskId) present(null) }
    fun enabled(value: Boolean) { enabled = value; refresh() }
    fun permission(value: Boolean) { permission = value; refresh() }
    fun foreground(value: Boolean) {
        foreground = value
        task = task?.let { it.copy(control = it.control?.forForeground(value)) }
        refresh()
    }
    fun beforeCapture() { captures++; refresh() }
    fun afterCapture() { if (captures > 0) captures--; refresh() }
    val isForeground: Boolean get() = foreground
    private fun refresh() {
        val eligible = task?.takeIf {
            enabled && permission && (it.control != null || (!foreground && it.taskId != liveUpdateTaskId))
        }
        val shown = eligible?.takeIf { captures == 0 }
        val attached = render(shown)
        setOwned(eligible != null && (attached || (captures > 0 && overlayOwned)))
        // A tool name or a previously closed virtual display is not evidence of physical control.
        setGlow(attached && shown?.canPause == true && shown.pause == null)
        publishControl()
    }

    private fun publishControl() {
        val current = task
        val notice = current?.control?.let { ControlNotice(current.taskId, it, overlayOwned, current.pause) }
        // System promotion does not imply the capsule is visible over its own app.
        val inApp = notice?.target?.takeIf { foreground && !capturing && !overlayOwned }
        onPresentationChanged(notice, inApp)
    }

    fun windowLost() {
        setOwned(false)
        setGlow(false)
        publishControl()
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
