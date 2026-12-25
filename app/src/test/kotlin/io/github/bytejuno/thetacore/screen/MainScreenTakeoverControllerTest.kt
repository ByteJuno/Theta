package io.github.bytejuno.thetacore.screen

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class MainScreenTakeoverControllerTest {
    @Test fun ignoresSelfInjectionAndGraceWindowThenTriggersOnceOnRealUserTouch() {
        var now = 1_000L
        val activeEvents = mutableListOf<Boolean>()
        val takeovers = mutableListOf<Pair<String?, String?>>()
        val controller = MainScreenTakeoverController(
            clockElapsedMs = { now },
            onActiveChanged = { activeEvents += it },
            onTakeover = { runId, sessionId -> takeovers += runId to sessionId },
        )

        // Outside control window: ignored
        assertFalse(controller.onUserTouchSignal())
        assertTrue(takeovers.isEmpty())

        controller.beginControlWindow(runId = "r1", sessionId = "s1")
        assertTrue(controller.isControlActive)
        assertEquals(listOf(true), activeEvents)

        // During self-injection: ignored
        controller.beginSelfInjection()
        assertFalse(controller.onUserTouchSignal())
        controller.endSelfInjection()

        // Within 150ms grace window after self-injection: ignored
        now += 100L
        assertFalse(controller.onUserTouchSignal())
        assertTrue(takeovers.isEmpty())

        // After grace window: triggers takeover once (even without deviceId filtering)
        now += 60L
        assertTrue(controller.onUserTouchSignal())
        assertFalse(controller.isControlActive)
        assertEquals(listOf("r1" to "s1"), takeovers)

        // Duplicate signals in same window are ignored
        assertFalse(controller.onUserTouchSignal())
        assertEquals(1, takeovers.size)

        controller.endControlWindow()
        assertEquals(listOf(true, false), activeEvents)
    }

    @Test fun armedRunStaysWatchableBetweenCallsAndRespectsForegroundAndVirtualDisplaySuppression() {
        var now = 2_000L
        val activeEvents = mutableListOf<Boolean>()
        val takeovers = mutableListOf<Pair<String?, String?>>()
        val controller = MainScreenTakeoverController(
            clockElapsedMs = { now },
            onActiveChanged = { activeEvents += it },
            onTakeover = { runId, sessionId -> takeovers += runId to sessionId },
        )

        controller.armForRun("run-9", "sess-9")
        controller.beginControlWindow("run-9", "sess-9")
        controller.beginSelfInjection()
        controller.endSelfInjection()
        controller.endControlWindow()

        // Still armed during LLM thinking gap between tool calls.
        assertTrue(controller.isControlActive)
        assertEquals(listOf(true), activeEvents)

        // Theta enters foreground -> watcher detaches and touching Theta never triggers takeover.
        controller.setAppForeground(true)
        assertFalse(controller.isControlActive)
        now += 500L
        assertFalse(controller.onUserTouchSignal())
        assertTrue(takeovers.isEmpty())
        assertEquals(listOf(true, false), activeEvents)

        // Theta returns to background -> watcher re-arms automatically.
        controller.setAppForeground(false)
        assertTrue(controller.isControlActive)
        assertEquals(listOf(true, false, true), activeEvents)

        // Virtual display active -> watcher suppresses Display-0 takeover.
        controller.setVirtualDisplayActive(true)
        assertFalse(controller.isControlActive)
        assertFalse(controller.onUserTouchSignal())
        assertFalse(controller.onGestureCancelledByUser())
        controller.setVirtualDisplayActive(false)
        assertTrue(controller.isControlActive)

        // Human touch during thinking gap cancels the armed run once.
        assertTrue(controller.onUserTouchSignal())
        assertEquals(listOf("run-9" to "sess-9"), takeovers)

        // Disarm clears everything cleanly.
        controller.disarmRun("run-9")
        assertFalse(controller.isControlActive)
    }

    @Test fun gestureCancelledByUserBypassesSelfInjectionWindow() {
        val takeovers = mutableListOf<Pair<String?, String?>>()
        val controller = MainScreenTakeoverController(
            clockElapsedMs = { 500L },
            onTakeover = { runId, sessionId -> takeovers += runId to sessionId },
        )
        controller.beginControlWindow(runId = "r2", sessionId = "s2")
        controller.beginSelfInjection()
        assertTrue(controller.onGestureCancelledByUser())
        assertEquals(listOf("r2" to "s2"), takeovers)
        assertFalse(controller.isControlActive)
        controller.endSelfInjection()
        controller.endControlWindow()
    }
}
