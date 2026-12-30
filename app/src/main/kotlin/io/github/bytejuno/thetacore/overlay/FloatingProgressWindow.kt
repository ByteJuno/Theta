package io.github.bytejuno.thetacore.overlay

import android.animation.ValueAnimator
import android.content.Context
import android.content.res.Configuration
import android.graphics.PixelFormat
import android.view.*
import io.github.bytejuno.thetacore.R
import kotlin.math.roundToInt

internal data class FloatingPosition(val x: Int, val y: Int)
internal fun floatingPosition(
    x: Int,
    y: Int,
    availableWidth: Int,
    availableHeight: Int,
    width: Int,
    height: Int,
    snap: Boolean,
    edgeMargin: Int = 0,
): FloatingPosition {
    val maxOffset = ((availableWidth - width) / 2 - edgeMargin).coerceAtLeast(0)
    val maxY = (availableHeight - height).coerceAtLeast(0)
    val nextX = if (snap) {
        when {
            maxOffset == 0 -> 0
            x <= -maxOffset / 2 -> -maxOffset
            x >= maxOffset / 2 -> maxOffset
            else -> 0
        }
    } else {
        x.coerceIn(-maxOffset, maxOffset)
    }
    return FloatingPosition(nextX, y.coerceIn(0, maxY))
}

/** A bounded native window avoids giving an overlay its own Activity or Compose lifecycle. */
internal class FloatingProgressWindow(
    private val context: Context,
    private val stop: (FloatingTask) -> Unit,
    private val open: () -> Unit,
    private val supplement: ((FloatingSupplement) -> Unit)? = null,
    private val onWindowLost: () -> Unit = {},
    private val onOutsideTouch: () -> Unit = {},
) {
    private var host: OverlayWindowHost? = null
    private var view: FloatingProgressView? = null
    private var configuration: Configuration? = null
    private var watchOutsideTouch = false

    val isAttached: Boolean get() = view != null

    fun setWatchOutsideTouch(active: Boolean) {
        if (watchOutsideTouch == active) return
        watchOutsideTouch = active
        val nextFlags = if (active) {
            params.flags or WindowManager.LayoutParams.FLAG_WATCH_OUTSIDE_TOUCH
        } else {
            params.flags and WindowManager.LayoutParams.FLAG_WATCH_OUTSIDE_TOUCH.inv()
        }
        params.flags = nextFlags
        val current = view ?: return
        val manager = host?.manager ?: return
        try { manager.updateViewLayout(current, params) }
        catch (_: RuntimeException) { remove(); onWindowLost() }
    }
    internal val params = WindowManager.LayoutParams(
        WindowManager.LayoutParams.WRAP_CONTENT,
        WindowManager.LayoutParams.WRAP_CONTENT,
        WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
        WindowManager.LayoutParams.FLAG_HARDWARE_ACCELERATED or
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
            WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL,
        PixelFormat.TRANSLUCENT,
    ).apply {
        // Centered right below the status bar, matching system capsule / Eta overlay placement.
        gravity = Gravity.TOP or Gravity.CENTER_HORIZONTAL
        x = 0
        y = context.dp(6)
        windowAnimations = 0
        softInputMode = WindowManager.LayoutParams.SOFT_INPUT_ADJUST_NOTHING
        setTitle(context.getString(R.string.floating_progress_title))
    }

    private var snapAnimator: ValueAnimator? = null
    private var capturedTaskId: String? = null
    private var wasExpanded = false
    private var capturedDraft: String? = null
    private var dockEdge = 0
    private var dockedTask: String? = null

    // Each main-screen tap detaches the window. Restore the same task without a new entrance.
    fun prepareForCapture(taskId: String?) {
        capturedTaskId = taskId?.takeIf { isAttached }
        wasExpanded = capturedTaskId != null && view?.expanded == true
        capturedDraft = view?.takeIf { wasExpanded && it.supplementMode }?.supplementInput?.text?.toString()
    }

    fun refreshTheme() {
        val current = view ?: return
        current.applyTheme(resolveOverlayThemePalette(host?.context ?: context))
    }

    fun render(task: FloatingTask?): Boolean {
        if (task == null) { remove(); return false }
        try {
            val resolved = resolveOverlayHost(context)
            if (configuration != context.resources.configuration || host?.windowType != resolved.windowType) {
                remove()
            }
            val current = view ?: FloatingProgressView(resolved.context, stop, open, supplement).also { created ->
                created.drag = { dx, dy, snap -> move(dx, dy, snap, fromDrag = true) }
                created.onDock = { tuck ->
                    dockEdge = if (!tuck) 0 else if (params.x < 0) -1 else 1
                    dockedTask = if (tuck) created.taskId else null
                    created.setDocked(tuck)
                    created.setExpanded(false)
                    move(dockEdge * context.resources.displayMetrics.widthPixels - params.x,
                        if (tuck) 0 else context.dp(6) - params.y, snap = true)
                }
                created.onFocusableChanged = { focusable -> setInputFocusable(focusable) }
                created.onOutsideTouch = { if (watchOutsideTouch) onOutsideTouch() }
                created.addOnLayoutChangeListener { _, _, _, _, _, _, _, _, _ -> move(0, 0, false) }
                created.bind(task)
                val restoring = task.taskId == capturedTaskId
                if (dockedTask == task.taskId && !task.needsAttention) created.setDocked(true)
                if (restoring && wasExpanded && !task.needsAttention) created.setExpanded(true)
                configuration = Configuration(context.resources.configuration)
                params.type = resolved.windowType
                params.flags = params.flags or WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
                resolved.manager.addView(created, params)
                if (!restoring) animateDockIn(created)
                host = resolved
                view = created
                if (restoring && created.expanded && task.canSupplement) capturedDraft?.let { draft ->
                    created.setSupplementMode(true)
                    created.supplementInput.setText(draft)
                    created.supplementInput.setSelection(draft.length)
                }
            }
            if (dockedTask != null && (dockedTask != task.taskId || task.needsAttention)) {
                snapAnimator?.cancel()
                snapAnimator = null
                dockedTask = null
                dockEdge = 0
                current.setDocked(false)
                move(-params.x, context.dp(6) - params.y, snap = false)
            }
            current.bind(task)
            return true
        } catch (error: RuntimeException) {
            android.util.Log.w("ThetaOverlay", "Overlay unavailable: ${error.javaClass.simpleName}")
            remove() // Notification progress continues even if permission was revoked mid-update.
            return false
        }
    }

    private fun animateDockIn(target: View) {
        if (!ValueAnimator.areAnimatorsEnabled()) return
        target.alpha = 0f
        target.pivotY = 0f
        target.addOnLayoutChangeListener { v, left, _, right, _, _, _, _, _ -> v.pivotX = (right - left) / 2f }
        target.scaleX = 0.92f
        target.scaleY = 0.92f
        target.animate()
            .alpha(1f)
            .scaleX(1f)
            .scaleY(1f)
            .setDuration(240L)
            .setInterpolator(android.view.animation.PathInterpolator(0.2f, 0f, 0f, 1f))
            .start()
    }

    private fun setInputFocusable(focusable: Boolean) {
        val current = view ?: return
        val manager = host?.manager ?: return
        val nextFlags = if (focusable) {
            params.flags and WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE.inv()
        } else {
            params.flags or WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
        }
        if (params.flags == nextFlags) return
        params.flags = nextFlags
        try { manager.updateViewLayout(current, params) }
        catch (_: RuntimeException) { remove(); onWindowLost() }
    }

    private fun remove() {
        snapAnimator?.cancel()
        snapAnimator = null
        val previous = view ?: return
        previous.retireSupplement()
        previous.animate().cancel()
        val manager = host?.manager
        view = null
        host = null
        params.flags = params.flags or WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
        try { manager?.removeViewImmediate(previous) }
        catch (error: RuntimeException) { android.util.Log.w("ThetaOverlay", "Overlay already detached: ${error.javaClass.simpleName}") }
    }

    private fun move(dx: Int, dy: Int, snap: Boolean, fromDrag: Boolean = false) {
        val current = view ?: return
        val manager = host?.manager ?: return
        val metrics = manager.currentWindowMetrics
        val insets = metrics.windowInsets.getInsetsIgnoringVisibility(WindowInsets.Type.systemBars() or WindowInsets.Type.displayCutout())
        val width = metrics.bounds.width() - insets.left - insets.right
        val followEdge = !fromDrag && !snap && dockEdge != 0 && snapAnimator?.isRunning != true
        val next = floatingPosition(
            x = if (followEdge) dockEdge * width else params.x + dx,
            y = params.y + dy,
            availableWidth = width,
            availableHeight = metrics.bounds.height() - insets.top - insets.bottom,
            width = current.width,
            height = current.height,
            snap = snap,
            edgeMargin = context.dp(12),
        )
        if (snap && fromDrag && !current.expanded && !current.attention) {
            dockEdge = next.x.compareTo(0)
            dockedTask = current.taskId.takeIf { dockEdge != 0 }
            current.setDocked(dockEdge != 0)
        }
        if (params.x == next.x && params.y == next.y) return
        snapAnimator?.cancel()
        snapAnimator = null
        if (snap && ValueAnimator.areAnimatorsEnabled()) {
            val startX = params.x
            val startY = params.y
            snapAnimator = capsuleSpring().apply {
                addUpdateListener { anim ->
                    val target = view ?: return@addUpdateListener
                    val f = anim.animatedValue as Float
                    val endX = if (dockEdge != 0) {
                        dockEdge * ((width - target.width) / 2 - context.dp(12)).coerceAtLeast(0)
                    } else next.x
                    params.x = (startX + (endX - startX) * f).roundToInt()
                    params.y = (startY + (next.y - startY) * f).roundToInt()
                    try { host?.manager?.updateViewLayout(target, params) }
                    catch (_: RuntimeException) { remove(); onWindowLost() }
                }
                start()
            }
            return
        }
        params.x = next.x; params.y = next.y
        try { manager.updateViewLayout(current, params) }
        catch (_: RuntimeException) { remove(); onWindowLost() }
    }
}

internal fun Context.dp(value: Int) = (value * resources.displayMetrics.density).roundToInt()
