package io.github.bytejuno.thetacore.overlay

import io.github.bytejuno.thetacore.chat.ChatState
import io.github.bytejuno.thetacore.chat.OutputTaskProgress
import io.github.bytejuno.thetacore.chat.SessionWakeupKind
import io.github.bytejuno.thetacore.chat.SessionWakeupSummary
import io.github.bytejuno.thetacore.chat.withSessionWatches
import io.github.bytejuno.thetacore.agent.ledger.*
import io.github.bytejuno.thetacore.agent.protocol.callBinding
import io.github.bytejuno.thetacore.screen.*
import io.github.bytejuno.thetacore.sdk.*
import kotlinx.coroutines.*
import kotlinx.serialization.json.buildJsonObject
import org.junit.Assert.*
import org.junit.Test

class FloatingProgressStateTest {
    private var visible: FloatingTask? = null
    private fun state() = FloatingProgressState { visible = it; it != null }.apply { enabled(true); permission(true) }
    private fun task(phase: TaskPhase = TaskPhase.MODEL, tool: String? = null, id: String = "run") = OutputTaskProgress(id, phase, tool)

    @Test fun monitorsFallbackWithoutExecutionAndClearWhenDeliveryIsPending() {
        val watch = SessionWakeupSummary("ci", SessionWakeupKind.CONDITION_WATCH, "private", null, null, 1)
        val exit = watch.copy(kind = SessionWakeupKind.PROCESS_EXIT, terminalSessionId = "term")
        val chat = ChatState(sessionId = "other").withSessionWatches(mapOf(
            "first" to listOf(watch.copy(held = true)), "second" to listOf(exit, exit.copy(kind = SessionWakeupKind.PROCESS_HEARTBEAT))))
        assertEquals(mapOf("wakeup-watch:ci" to "first", "wakeup-bg:term" to "second"), chat.monitorSessions)
        assertTrue(chat.activeExecutionIds.isEmpty())
        val s = state()
        s.foreground(true)
        s.present(chat.monitorProgress("wakeup-watch:ci"), monitoring = true)
        assertNull(visible)
        s.foreground(false)
        assertEquals("wakeup-watch:ci", visible?.taskId)
        assertFalse(visible!!.canSupplement)
        assertFalse(s.glowVisible)
        stopFloatingTask(visible!!, "first", chat) { _, _, _ -> fail("not an execution") }
        s.liveUpdate("wakeup-watch:ci"); assertNull(visible)
        s.liveUpdate(null); assertNotNull(visible)
        s.permission(false); assertNull(visible)
        s.permission(true); assertNotNull(visible)
        val done = chat.withSessionWatches(mapOf("first" to listOf(watch.copy(awaitingDelivery = true),
            watch.copy(blocked = true), watch.copy(kind = SessionWakeupKind.TIMER))))
        s.present(done.monitorProgress(null), monitoring = true)
        assertNull(visible)
    }

    @Test fun foregroundHidesOrdinaryPhasesAndUnroutedToolNames() {
        val s = state(); assertNull(visible)
        s.foreground(true); s.present(task()); assertNull(visible)
        s.foreground(false); assertEquals(TaskPhase.MODEL, visible?.phase)
        s.foreground(true); assertNull(visible)
        s.present(task(TaskPhase.TOOL, "screen_tap")); assertNull(visible)
        s.foreground(false); assertEquals("screen_tap", visible?.toolName)
        assertTrue(s.overlayOwned); assertFalse(s.glowVisible)
        s.foreground(true); assertNull(visible)
        assertFalse(s.overlayOwned); assertFalse(s.glowVisible)
        s.present(task()); assertNull(visible)
        s.present(task(id = "next")); assertNull(visible)
        s.foreground(false); assertNotNull(visible)
        s.present(task(TaskPhase.COMPLETED, id = "next")); assertNull(visible)
        s.present(null); assertNull(visible)
    }

    @Test fun approvalAndRecoveryAreHighlightedAndPermissionOrDisableAlwaysHide() {
        val s = state()
        for (phase in listOf(TaskPhase.APPROVAL, TaskPhase.RECOVERY)) {
            s.foreground(true)
            s.present(task(phase)); assertNull(visible)
            s.foreground(false); assertTrue(visible!!.needsAttention)
            s.permission(false); assertNull(visible)
            s.permission(true); assertEquals(phase, visible?.phase)
            s.enabled(false); assertNull(visible)
            s.enabled(true); assertNotNull(visible)
        }
    }

    @Test fun returningToThetaDuringCaptureDoesNotRestoreTheOverlay() {
        val s = state()
        s.present(task(TaskPhase.TOOL, "screen_tap"))
        s.beforeCapture()
        s.foreground(true)
        s.afterCapture()
        assertNull(visible)
        assertFalse(s.overlayOwned)
        assertFalse(s.glowVisible)
        s.foreground(false)
        assertEquals(TaskPhase.TOOL, visible?.phase)
        s.foreground(true)
        s.present(null)
        s.foreground(false)
        assertNull(visible)
    }

    @Test fun captureRestoresLatestStateAndCannotReviveCompletedOrDisabledTask() {
        val s = state(); s.present(task())
        s.beforeCapture(); s.beforeCapture(); assertNull(visible)
        s.present(task(TaskPhase.APPROVAL)); assertNull(visible)
        s.afterCapture(); assertNull(visible)
        s.afterCapture(); assertEquals(TaskPhase.APPROVAL, visible?.phase)
        s.beforeCapture(); s.present(null); s.afterCapture(); assertNull(visible)
        s.present(task()); s.beforeCapture(); s.enabled(false); s.afterCapture(); assertNull(visible)
        s.enabled(true); s.clear("older"); assertNotNull(visible)
        s.clear("run"); assertNull(visible)
    }

    @Test fun coldCaptureKeepsApprovalVisibleUntilTheActionStarts() = runBlocking {
        val s = state()
        s.present(task(TaskPhase.TOOL, "screen_capture"))
        val hook = object : ScreenCaptureVisibilityHook {
            override suspend fun beforeCapture() = s.beforeCapture()
            override suspend fun afterCapture() = s.afterCapture()
        }
        val env = ToolEnv("run", "session", "call", false, { _, _ -> }, { _, _ ->
            s.present(task(TaskPhase.APPROVAL, "screen_capture"))
            assertEquals(TaskPhase.APPROVAL, visible?.phase)
            s.present(task(TaskPhase.TOOL, "screen_capture"))
            true
        })
        val backend = object : ScreenControlBackend {
            override val ready = false
            override suspend fun execute(action: ScreenAction): ScreenReply {
                assertNull(visible)
                return ScreenReply(ToolResult("captured"))
            }
        }
        val result = ScreenController(backend, backend, { "missing" }, hook) {
            it.approveRootRecheck("Confirm root")
        }.execute(ScreenAction("screen_capture", buildJsonObject {}), env)
        assertEquals("captured", result.text)
        assertEquals(TaskPhase.TOOL, visible?.phase)
    }

    @Test fun realControllerOrdersHideActionRestoreOnSuccessFailureAndCancellation() = runBlocking {
        for (action in listOf("screen_capture", "screen_tap", "screen_long_press", "screen_swipe"))
          for (outcome in listOf("success", "failure", "cancel")) {
            val events = mutableListOf<String>()
            val s = FloatingProgressState { events += if (it == null) "hidden" else "visible"; it != null }
            s.enabled(true); s.permission(true); s.present(task()); events.clear()
            val backend = object : ScreenControlBackend {
                override val ready = true
                override suspend fun execute(action: ScreenAction): ScreenReply {
                    events += "action"
                    when (outcome) {
                        "failure" -> error("capture failed")
                        "cancel" -> throw CancellationException("cancelled capture")
                    }
                    return ScreenReply(ToolResult("ok"))
                }
            }
            val hook = object : ScreenCaptureVisibilityHook {
                override suspend fun beforeCapture() = s.beforeCapture()
                override suspend fun afterCapture() = s.afterCapture()
            }
            try { ScreenController(backend, backend, { "unavailable" }, hook).execute(ScreenAction(action, buildJsonObject {})) }
            catch (_: CancellationException) { assertEquals("cancel", outcome) }
            catch (_: IllegalStateException) { assertEquals("failure", outcome) }
            assertEquals("$action/$outcome", listOf("hidden", "action", "visible"), events)
        }
    }

    @Test fun stopTargetsCurrentExecutionOrItsSavedPendingStepAndRejectsStaleWindow() {
        val calls = mutableListOf<Triple<String?, String?, String?>>()
        val stop: (String?, String?, String?) -> Unit = { execution, session, request -> calls.add(Triple(execution, session, request)) }
        val current = FloatingTask("run", TaskPhase.TOOL, "screen_tap")
        val active = ChatState(sessionId = "session", active = true, executionId = "run")
        stopFloatingTask(current, "session", active, stop)
        assertEquals(listOf(Triple("run", null, null)), calls)
        stopFloatingTask(current, "session", active.copy(executionId = "new"), stop)
        assertEquals(1, calls.size)
        val definition = FrozenDefinition("host/write", "write", "write", "test", "{}", Risk.WRITE,
            Source.FIRST_PARTY, "host", "1", 1L, false, null, false, null)
        val input = InvocationInput(BindingValue.copyOf(callBinding("test", "request", null, 0, "wire")),
            "chain", "session", "run", "step", 0, "{}", definition, false, Risk.WRITE)
        val record = InvocationRecord(2, 1L, input, definition.digest, Status.CANCELLED, Risk.WRITE, "{}",
            null, emptyList(), ExecutionInstance(java.util.UUID.randomUUID().toString(), "epoch", InstanceState.EXIT_CONFIRMED),
            LogicalResult(Status.CANCELLED, Effect.UNKNOWN, "cancelled", false), emptyList(),
            Isolation("unknown", null, null), false, false).also { it.validate() }
        val recovery = RecoveryRequest("recovery:${record.callId}:1", record.callId, 1L)
        val waiting = current.copy(taskId = "recovery:session:${recovery.id}", phase = TaskPhase.RECOVERY)
        val pending = active.copy(active = false, executionId = null, pending = true,
            records = mapOf(record.callId to record), recoveries = mapOf(record.callId to recovery))
        stopFloatingTask(waiting, "session", pending, stop)
        assertEquals(listOf(Triple("run", null, null), Triple(null, "session", recovery.id)), calls)
        stopFloatingTask(waiting, "old-session", pending, stop)
        stopFloatingTask(waiting, "session", pending.copy(pending = false), stop)
        assertEquals(2, calls.size)
        stopFloatingTask(waiting, "session", pending.copy(recoveries = mapOf(record.callId to recovery.copy(id = "replacement"))), stop)
        assertEquals(2, calls.size)
    }

    @Test fun draggingStaysInsideUsableDisplayAndSnapsToCenterOrEdges() {
        // Centered offset coordinates: availableWidth=400, width=240 -> maxOffset=80 (or 68 with edgeMargin=12).
        assertEquals(FloatingPosition(-80, 0), floatingPosition(-200, -50, 400, 800, 240, 60, false))
        assertEquals(FloatingPosition(80, 740), floatingPosition(900, 900, 400, 800, 240, 60, false))
        assertEquals(FloatingPosition(-68, 100), floatingPosition(-60, 100, 400, 800, 240, 60, true, edgeMargin = 12))
        assertEquals(FloatingPosition(0, 100), floatingPosition(20, 100, 400, 800, 240, 60, true, edgeMargin = 12))
        assertEquals(FloatingPosition(68, 100), floatingPosition(60, 100, 400, 800, 240, 60, true, edgeMargin = 12))
        assertEquals(FloatingPosition(0, 0), floatingPosition(10, 20, 200, 30, 320, 60, true))
    }

    @Test fun liveUpdateTakesPriorityForPassiveTasksAcrossBackgroundCaptureAndReturn() {
        val s = state()
        s.foreground(true)
        s.present(task(TaskPhase.TOOL, "web_search"))
        s.liveUpdate("run")
        s.foreground(false)
        assertNull(visible)
        assertFalse(s.overlayOwned)
        assertFalse(s.glowVisible)
        s.beforeCapture(); s.afterCapture()
        s.subtitle("updated")
        assertNull(visible)
        s.foreground(true)
        s.liveUpdate(null)
        assertNull(visible)
    }

    @Test fun confirmedControlOverridesLiveUpdateAndForegroundUntilTheRunEnds() {
        val s = state()
        val notices = mutableListOf<ControlNotice?>()
        s.onPresentationChanged = { notice, _ -> notices += notice }
        s.foreground(true)
        s.liveUpdate("run")
        s.present(task(TaskPhase.TOOL, "plugin_screen_tap"))
        assertNull(visible)
        s.present(task(TaskPhase.TOOL, "host_screen_tap"), ControlTarget.MAIN)
        assertEquals(ControlTarget.SELF, visible?.control)
        assertEquals(ControlNotice("run", ControlTarget.SELF, true), notices.last())
        assertTrue(s.glowVisible)
        s.subtitle("sensitive text")
        assertEquals("", visible?.subtitle)
        s.beforeCapture(); s.beforeCapture()
        assertNull(visible); assertFalse(s.glowVisible)
        assertTrue(notices.last()!!.overlayOwned)
        s.present(task(), ControlTarget.MAIN)
        s.foreground(false)
        s.afterCapture(); assertNull(visible)
        s.afterCapture(); assertEquals(ControlTarget.MAIN, visible?.control)
        assertTrue(s.glowVisible)
        s.foreground(true)
        s.present(task(), ControlTarget.VIRTUAL)
        assertEquals(ControlTarget.VIRTUAL, visible?.control)
        assertFalse(s.glowVisible)
        s.beforeCapture(); s.present(null); s.afterCapture()
        assertNull(visible); assertNull(notices.last())
        s.present(task(id = "new")); assertNull(visible)
    }

    @Test fun foregroundKeepsItsHintEvenIfTheOsReportsPromotionButHidesTheCapsule() {
        var attach = false
        var hint: ControlTarget? = null
        var control: ControlNotice? = null
        val s = FloatingProgressState { it != null && attach }.apply {
            onPresentationChanged = { notice, fallback -> control = notice; hint = fallback }
        }
        s.foreground(true)
        s.present(task(), ControlTarget.MAIN)
        assertEquals(ControlTarget.SELF, hint)
        assertEquals(ControlNotice("run", ControlTarget.SELF, false), control)
        s.enabled(true); s.permission(true); assertEquals(ControlTarget.SELF, hint)
        s.liveUpdate("other"); assertEquals(ControlTarget.SELF, hint)
        s.liveUpdate("run"); assertEquals(ControlTarget.SELF, hint)
        s.present(task(), ControlTarget.VIRTUAL)
        assertEquals(ControlTarget.VIRTUAL, hint)
        s.foreground(false); assertNull(hint)
        s.foreground(true); assertEquals(ControlTarget.VIRTUAL, hint)
        s.present(task(), ControlTarget.MAIN)
        s.liveUpdate(null); assertEquals(ControlTarget.SELF, hint)
        s.beforeCapture(); assertNull(hint)
        s.afterCapture(); assertEquals(ControlTarget.SELF, hint)
        attach = true; s.permission(true); assertNull(hint); assertTrue(s.overlayOwned)
        s.windowLost(); assertEquals(ControlTarget.SELF, hint)
        s.enabled(false); s.present(task(), ControlTarget.VIRTUAL)
        assertEquals(ControlTarget.VIRTUAL, hint)
        s.foreground(false); assertNull(hint)
        assertEquals(ControlNotice("run", ControlTarget.VIRTUAL, false), control)
        s.foreground(true); s.present(task(TaskPhase.APPROVAL), ControlTarget.MAIN)
        assertNull(hint); assertNull(control)
        s.present(task(TaskPhase.RECOVERY), ControlTarget.VIRTUAL)
        assertNull(hint); assertNull(control)
        s.present(task(), ControlTarget.MAIN); s.clear("run")
        assertNull(hint); assertNull(control)
    }

    @Test fun failedPromotionFallsBackOnlyWithPermissionAndOutsideCapture() {
        val s = state()
        s.liveUpdate("run")
        s.present(task())
        s.beforeCapture()
        s.liveUpdate(null)
        assertNull(visible)
        s.afterCapture()
        assertTrue(s.overlayOwned)
        s.liveUpdate("run")
        assertNull(visible)
        s.permission(false)
        s.liveUpdate(null)
        assertNull(visible)
        s.permission(true)
        assertEquals("run", visible?.taskId)
        s.enabled(false)
        s.liveUpdate("run"); s.liveUpdate(null)
        assertNull(visible)
    }

    @Test fun staleLiveUpdateCannotHideAnotherExecution() {
        val s = state()
        s.liveUpdate("run")
        s.present(task(id = "next"))
        assertEquals("next", visible?.taskId)
        s.liveUpdate("next")
        assertNull(visible)
        s.present(null)
        s.liveUpdate(null)
        assertNull(visible)
    }

    @Test fun overlayOwnershipStaysStableAcrossTransientCaptureHides() {
        val ownedEvents = mutableListOf<Boolean>()
        val s = FloatingProgressState { it != null }.apply { onOverlayOwnedChanged = { ownedEvents += it } }
        s.enabled(true); s.permission(true)
        assertTrue(ownedEvents.isEmpty())
        s.present(task())
        assertEquals(listOf(true), ownedEvents)
        s.beforeCapture()
        s.afterCapture()
        assertEquals(listOf(true), ownedEvents)
        s.present(null)
        assertEquals(listOf(true, false), ownedEvents)
    }

    @Test fun failedAttachmentLeavesLiveUpdateAvailableUntilTheNextSuccessfulRender() {
        var acceptWindow = false
        val ownedEvents = mutableListOf<Boolean>()
        val state = FloatingProgressState { it != null && acceptWindow }
        state.onOverlayOwnedChanged = { ownedEvents += it }
        state.enabled(true)
        state.permission(true)
        state.present(task())
        state.beforeCapture()
        state.afterCapture()
        assertFalse(state.overlayOwned)
        assertTrue(ownedEvents.isEmpty())
        acceptWindow = true
        state.present(task())
        assertTrue(state.overlayOwned)
        state.windowLost()
        assertEquals(listOf(true, false), ownedEvents)
    }

    @Test fun ambientGlowRequiresPhysicalControlAndHidesDuringCaptureOrAttention() {
        val glowEvents = mutableListOf<Boolean>()
        val s = FloatingProgressState { it != null }.apply { onGlowVisibleChanged = { glowEvents += it } }
        s.enabled(true); s.permission(true)
        s.present(task(TaskPhase.MODEL))
        assertFalse(s.glowVisible)
        s.present(task(TaskPhase.TOOL, "web_search"))
        assertFalse(s.glowVisible)
        s.present(task(TaskPhase.TOOL), ControlTarget.MAIN)
        assertTrue(s.glowVisible)
        s.beforeCapture()
        assertFalse(s.glowVisible)
        s.afterCapture()
        assertTrue(s.glowVisible)
        s.present(task(TaskPhase.APPROVAL))
        assertFalse(s.glowVisible)
        assertEquals(listOf(true, false, true, false), glowEvents)
    }

    @Test fun glowFollowsActualDisplayEvenWhenSwitchingWithinTheSameTask() {
        val s = state()
        s.present(task(TaskPhase.TOOL, "app_launch"), ControlTarget.VIRTUAL)
        assertFalse(s.glowVisible)
        s.present(task(), ControlTarget.MAIN)
        assertTrue(s.glowVisible)
        s.present(task(), ControlTarget.VIRTUAL)
        assertFalse(s.glowVisible)
        assertTrue(visible!!.virtualDisplay)
        s.present(task(TaskPhase.TOOL))
        assertFalse(s.glowVisible)
    }
}
