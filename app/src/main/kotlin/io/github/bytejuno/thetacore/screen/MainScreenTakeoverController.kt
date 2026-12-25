package io.github.bytejuno.thetacore.screen

import android.os.SystemClock

/**
 * Coordinates instant human touch takeover during Display-0 automated screen control.
 *
 * Thread-safe state machine shared between:
 * - [ScreenController] (arms the active run and brackets every Display-0 write / self-injection)
 * - [ThetaAccessibilityService] (reports `onCancelled()` mid-stroke interruptions)
 * - [FloatingProgressWindow] / `MainScreenTouchWatcherWindow` (reports `ACTION_OUTSIDE`)
 * - `FloatingProgressRuntime` (reports foreground & virtual-display state so touching Theta UI
 *   or running on a virtual display never triggers takeover)
 *
 * Note: intentionally does NOT filter out `deviceId == 0`, because cross-UID `ACTION_OUTSIDE`
 * events on Android 13–17 can report `deviceId == 0`. Self-injected gestures are instead filtered
 * via [selfInjectionDepth] + [SELF_INJECTION_GRACE_MS]; [onGestureCancelledByUser] bypasses that
 * window because Android cancels an active gesture when a human finger touches mid-stroke.
 */
internal interface MainScreenControlGuard {
    fun armForRun(runId: String?, sessionId: String?)
    fun disarmRun(runId: String?)
    fun beginControlWindow(runId: String?, sessionId: String?)
    fun endControlWindow()
    fun beginSelfInjection()
    fun endSelfInjection()
}

internal class MainScreenTakeoverController(
    private val clockElapsedMs: () -> Long = { SystemClock.elapsedRealtime() },
    private val onActiveChanged: (Boolean) -> Unit = {},
    private val onTakeover: (runId: String?, sessionId: String?) -> Unit = { _, _ -> },
) : MainScreenControlGuard {

    private val lock = Any()
    private var armedRunId: String? = null
    private var armedSessionId: String? = null
    private var controlDepth = 0
    private var selfInjectionDepth = 0
    private var lastSelfInjectionEndedAtMs = Long.MIN_VALUE
    private var activeRunId: String? = null
    private var activeSessionId: String? = null
    private var triggeredForWindow = false
    private var appForeground = false
    private var virtualDisplayActive = false
    private var lastEmittedActive = false

    val isForeground: Boolean
        get() = synchronized(lock) { appForeground }

    val isControlActive: Boolean
        get() = synchronized(lock) { computeActiveLocked() }

    private fun computeActiveLocked(): Boolean =
        (armedRunId != null || controlDepth > 0) && !triggeredForWindow && !appForeground && !virtualDisplayActive

    private fun updateAndNotify(): Boolean? {
        val next = computeActiveLocked()
        if (next == lastEmittedActive) return null
        lastEmittedActive = next
        return next
    }

    fun setAppForeground(foreground: Boolean) {
        val emit = synchronized(lock) {
            if (appForeground == foreground) return
            appForeground = foreground
            updateAndNotify()
        }
        if (emit != null) onActiveChanged(emit)
    }

    fun setVirtualDisplayActive(active: Boolean) {
        val emit = synchronized(lock) {
            if (virtualDisplayActive == active) return
            virtualDisplayActive = active
            updateAndNotify()
        }
        if (emit != null) onActiveChanged(emit)
    }

    override fun armForRun(runId: String?, sessionId: String?) {
        val emit = synchronized(lock) {
            if (runId != null && armedRunId != runId) {
                triggeredForWindow = false
                armedRunId = runId
                armedSessionId = sessionId
            } else if (armedRunId == null && runId == null) {
                triggeredForWindow = false
                armedRunId = UNKNOWN_RUN_ID
                armedSessionId = sessionId
            } else if (armedSessionId == null && sessionId != null) {
                armedSessionId = sessionId
            }
            updateAndNotify()
        }
        if (emit != null) onActiveChanged(emit)
    }

    override fun disarmRun(runId: String?) {
        val emit = synchronized(lock) {
            if (runId != null && armedRunId != null && armedRunId != runId && armedRunId != UNKNOWN_RUN_ID) {
                return
            }
            armedRunId = null
            armedSessionId = null
            if (controlDepth == 0) {
                activeRunId = null
                activeSessionId = null
                triggeredForWindow = false
            }
            updateAndNotify()
        }
        if (emit != null) onActiveChanged(emit)
    }

    override fun beginControlWindow(runId: String?, sessionId: String?) {
        val emit = synchronized(lock) {
            if (controlDepth == 0) {
                if (armedRunId == null || (runId != null && armedRunId != runId)) {
                    triggeredForWindow = false
                }
                activeRunId = runId ?: armedRunId?.takeUnless { it == UNKNOWN_RUN_ID }
                activeSessionId = sessionId ?: armedSessionId
            } else {
                if (activeRunId == null) activeRunId = runId
                if (activeSessionId == null) activeSessionId = sessionId
            }
            controlDepth++
            updateAndNotify()
        }
        if (emit != null) onActiveChanged(emit)
    }

    override fun endControlWindow() {
        val emit = synchronized(lock) {
            if (controlDepth == 0) return
            controlDepth--
            if (controlDepth == 0 && armedRunId == null) {
                activeRunId = null
                activeSessionId = null
                triggeredForWindow = false
            }
            updateAndNotify()
        }
        if (emit != null) onActiveChanged(emit)
    }

    override fun beginSelfInjection() {
        synchronized(lock) { selfInjectionDepth++ }
    }

    override fun endSelfInjection() {
        synchronized(lock) {
            if (selfInjectionDepth > 0) selfInjectionDepth--
            if (selfInjectionDepth == 0) {
                lastSelfInjectionEndedAtMs = clockElapsedMs()
            }
        }
    }

    /** Called on `MotionEvent.ACTION_OUTSIDE` from FloatingProgressWindow or the 1x1 sentinel. */
    fun onUserTouchSignal(elapsedNowMs: Long = clockElapsedMs()): Boolean {
        val emit: Boolean?
        val payload: Pair<String?, String?> = synchronized(lock) {
            if (!computeActiveLocked()) return false
            if (selfInjectionDepth > 0) return false
            val sinceSelf = if (lastSelfInjectionEndedAtMs == Long.MIN_VALUE) Long.MAX_VALUE
            else elapsedNowMs - lastSelfInjectionEndedAtMs
            if (sinceSelf in 0L until SELF_INJECTION_GRACE_MS) return false
            triggeredForWindow = true
            emit = updateAndNotify()
            val runId = activeRunId ?: armedRunId?.takeUnless { it == UNKNOWN_RUN_ID }
            val sessionId = activeSessionId ?: armedSessionId
            runId to sessionId
        }
        if (emit != null) onActiveChanged(emit)
        onTakeover(payload.first, payload.second)
        return true
    }

    /** Called when Accessibility's active gesture is cancelled mid-stroke by a human touch. */
    fun onGestureCancelledByUser(): Boolean {
        val emit: Boolean?
        val payload: Pair<String?, String?> = synchronized(lock) {
            if ((armedRunId == null && controlDepth == 0) || triggeredForWindow || virtualDisplayActive) {
                return false
            }
            triggeredForWindow = true
            emit = updateAndNotify()
            val runId = activeRunId ?: armedRunId?.takeUnless { it == UNKNOWN_RUN_ID }
            val sessionId = activeSessionId ?: armedSessionId
            runId to sessionId
        }
        if (emit != null) onActiveChanged(emit)
        onTakeover(payload.first, payload.second)
        return true
    }

    companion object {
        const val SELF_INJECTION_GRACE_MS = 150L
        private const val UNKNOWN_RUN_ID = "__display0_run__"
    }
}
