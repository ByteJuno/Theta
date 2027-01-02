package io.github.bytejuno.thetacore.screen

import io.github.bytejuno.thetacore.screen.virtualdisplay.RequestedDisplay
import io.github.bytejuno.thetacore.screen.virtualdisplay.ScreenControlRoutes
import io.github.bytejuno.thetacore.screen.virtualdisplay.ScreenPause
import io.github.bytejuno.thetacore.sdk.*
import kotlinx.coroutines.*
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.*
import org.junit.Assert.*
import org.junit.Test

class MainScreenPauseTest {
    private val routes = ScreenControlRoutes().apply {
        bind("run", "owner")
        routed("run", RequestedDisplay.MAIN)
    }
    private val env = ToolEnv("run", "session", "call", true, { _, _ -> })
    private val tap = ScreenAction("screen_tap", buildJsonObject { put("x", 20); put("y", 30) })
    private val tree = ScreenAction("screen_ui_tree", buildJsonObject {})
    private val sent = mutableListOf<String>()
    private var reply: (ScreenAction) -> ToolResult = { ToolResult("ok", effect = ToolEffect.APPLIED) }
    private val backend = object : ScreenControlBackend {
        override val ready = true
        override suspend fun execute(action: ScreenAction): ScreenReply {
            sent += action.name
            return ScreenReply(reply(action))
        }
    }
    private val controller = ScreenController(backend, backend, { "missing" }, controlRoutes = routes)

    @Test fun onlyAnAppliedPhysicalWriteRequestsAOneTimeReturnEvenAfterObservation() = runBlocking {
        controller.execute(tap, env)
        controller.execute(tree, env)
        assertNull(routes.release("run", "stale"))
        assertTrue(requireNotNull(routes.release("run", "owner")).returnToChat)
        assertNull(routes.release("run", "owner"))
    }

    @Test fun captureReadAndRefusedInputDoNotReturnToChat() = runBlocking {
        controller.execute(ScreenAction("screen_capture", buildJsonObject {}), env)
        controller.execute(tree, env)
        reply = { ToolResult("refused", isError = true, effect = ToolEffect.NONE) }
        controller.execute(tap, env)
        assertFalse(requireNotNull(routes.release("run", "owner")).returnToChat)
    }

    @Test fun userTakeoverAndExplicitPresentationCancelReturnUntilAnotherRealInput() = runBlocking {
        controller.execute(tap, env)
        assertTrue(routes.pause("owner"))
        assertTrue(routes.resume("owner"))
        assertFalse(requireNotNull(routes.release("run", "owner")).returnToChat)
        routes.bind("run", "second")
        routes.routed("run", RequestedDisplay.MAIN)
        controller.execute(tap, env)
        routes.handOffToUser("run")
        assertFalse(requireNotNull(routes.release("run", "second")).returnToChat)
    }

    @Test fun virtualSwitchOrOtherPhysicalOwnerPreventsFocusStealing() = runBlocking {
        controller.execute(tap, env)
        routes.routed("run", RequestedDisplay.VIRTUAL)
        routes.routed("run", RequestedDisplay.MAIN)
        assertFalse(requireNotNull(routes.release("run", "owner")).returnToChat)
        routes.bind("run", "next")
        routes.routed("run", RequestedDisplay.MAIN)
        controller.execute(tap, env)
        routes.bind("other", "busy")
        routes.routed("other", RequestedDisplay.MAIN)
        assertFalse(requireNotNull(routes.release("run", "next")).returnToChat)
    }

    @Test fun onlyPhysicalOwnerPausesAndWaitingIsCancellable() = runBlocking {
        routes.bind("other", "virtual")
        routes.routed("other", RequestedDisplay.VIRTUAL)
        assertFalse(routes.pause("missing"))
        assertFalse(routes.pause("virtual"))
        assertTrue(routes.pause("owner"))
        assertFalse(routes.pause("owner"))
        val waiter = launch(start = CoroutineStart.UNDISPATCHED) { routes.awaitRunning("owner") }
        assertTrue(waiter.isActive)
        routes.awaitRunning("virtual")
        assertFalse(routes.resume("virtual"))
        waiter.cancelAndJoin()
        assertTrue(waiter.isCancelled)
        assertEquals(ScreenPause.PAUSED, routes.active.value.pauses["owner"])
        routes.finish("run")
        assertTrue(routes.active.value.pauses.isEmpty())
        assertFalse(routes.resume("owner"))
        assertEquals(setOf("virtual"), routes.active.value.virtual)
    }

    @Test fun replacementReleasesWaiterWithoutWakingOldExecutionIntoNewRun() = runBlocking {
        assertTrue(routes.pause("owner"))
        val waiter = launch(start = CoroutineStart.UNDISPATCHED) { routes.awaitRunning("owner") }
        routes.bind("run", "replacement")
        waiter.join()
        assertTrue(waiter.isCancelled)
        assertFalse(routes.resume("owner"))
        assertFalse(routes.pause("owner"))
        assertFalse(routes.needsObservation("run"))
        assertFalse(controller.execute(tap, env).isError)
    }

    @Test fun finishCurrentActionBeforeResumeAndDiscardInFlightReads() = runBlocking {
        val action = checkNotNull(routes.beginAction("run", false))
        assertTrue(routes.pause("owner"))
        assertEquals(ScreenPause.PAUSING, routes.active.value.pauses["owner"])
        assertFalse(routes.resume("owner"))
        assertEquals(ToolEffect.NONE, controller.execute(tap, env).effect)
        assertTrue(controller.execute(tree, env).isError)
        assertTrue(sent.isEmpty())
        routes.endAction(action, observed = true)
        assertEquals(ScreenPause.PAUSED, routes.active.value.pauses["owner"])
        val waiter = async(start = CoroutineStart.UNDISPATCHED) { routes.awaitRunning("owner") }
        assertFalse(waiter.isCompleted)
        assertTrue(routes.resume("owner"))
        waiter.await()
        routes.beforeModel("owner")
        assertTrue(controller.execute(tap, env).isError)
        assertTrue(sent.isEmpty())
    }

    @Test fun resumeRequiresUsableFreshReadAndNewModelTurnEvenForCoordinatesAndText() = runBlocking {
        val fresh = ToolResult(structured = buildJsonObject {
            putJsonArray("nodes") { add(buildJsonObject { put("text", "button"); put("clickable", true) }) }
        }, effect = ToolEffect.NONE)
        reply = { fresh }
        controller.execute(tree, env)
        val old = requireNotNull(controller.currentSnapshot()).observationId
        assertTrue(routes.pause("owner"))
        assertTrue(routes.resume("owner"))
        routes.beforeModel("owner")
        assertEquals(ToolEffect.NONE, controller.execute(tap, env).effect)
        assertTrue(controller.execute(ScreenAction("screen_input_text", buildJsonObject { put("text", "old") }), env).isError)
        reply = { ToolResult("no content", effect = ToolEffect.NONE) }
        controller.execute(tree, env)
        routes.beforeModel("owner")
        assertNull(controller.currentSnapshot())
        assertTrue(controller.execute(tap, env).isError)
        reply = { fresh }
        controller.execute(tree, env)
        assertNotEquals(old, controller.currentSnapshot()?.observationId)
        assertTrue(controller.execute(tap, env).isError)
        assertFalse(sent.contains("screen_tap"))
        routes.beforeModel("owner")
        val stale = ScreenAction("screen_tap_element", buildJsonObject { put("index", 0); put("observationId", old) })
        assertTrue(controller.execute(stale, env).isError)
        assertFalse(controller.execute(tap, env).isError)
        assertEquals(listOf("screen_tap"), sent.filterNot { it == tree.name })
    }

    @Test fun protectedFrameCannotEnableInputOnResume() = runBlocking {
        assertTrue(routes.pause("owner"))
        assertTrue(routes.resume("owner"))
        val frame = ToolContent.Media(ToolMediaKind.IMAGE, "image/jpeg", byteArrayOf(1, 2, 3))
        val capture = ScreenAction("screen_capture", buildJsonObject {})
        reply = { ToolResult(structured = buildJsonObject { put("protectedBlackScreen", true) }).withContent(listOf(frame)) }
        controller.execute(capture, env)
        routes.beforeModel("owner")
        assertTrue(controller.execute(tap, env).isError)
        reply = { ToolResult().withContent(listOf(frame)) }
        controller.execute(capture, env)
        routes.beforeModel("owner")
        assertTrue(routes.canDispatch("run", true))
    }

    @Test fun cancelledAccessibilityGestureDoesNotPauseOrReplay() = runBlocking {
        val unavailable = object : ScreenControlBackend {
            override val ready = false
            override suspend fun execute(action: ScreenAction): ScreenReply = error("root unavailable")
        }
        val accessOnly = ScreenController(unavailable, backend, { "missing" }, controlRoutes = routes)
        reply = { ToolResult("cancelled gesture", isError = true, effect = ToolEffect.UNKNOWN) }
        val result = accessOnly.execute(tap, env)
        assertTrue(result.isError)
        assertEquals(ToolEffect.UNKNOWN, result.effect)
        assertEquals(listOf("screen_tap"), sent)
        assertTrue(routes.active.value.pauses.isEmpty())
        assertTrue(routes.canDispatch("run", true))
    }

    @Test fun pauseBreaksLongWaitWithoutConsumingTheRemainingTimeout() = runTest {
        val pending = async {
            controller.execute(ScreenAction("screen_wait", buildJsonObject { put("durationMs", 10_000) }), env)
        }
        testScheduler.runCurrent()
        assertTrue(routes.pause("owner"))
        assertEquals(ScreenPause.PAUSING, routes.active.value.pauses["owner"])
        testScheduler.runCurrent()
        assertTrue(pending.isCompleted)
        assertEquals(ToolEffect.NONE, pending.await().effect)
        assertEquals(ScreenPause.PAUSED, routes.active.value.pauses["owner"])
        assertTrue(routes.resume("owner"))
    }

    @Test fun oldActionCannotDispatchOrFinishForReplacementWithSameRunId() = runBlocking {
        val old = checkNotNull(routes.beginAction("run", false))
        routes.bind("run", "replacement")
        routes.routed("run", RequestedDisplay.MAIN)
        val current = checkNotNull(routes.beginAction("run", true))
        assertFalse(routes.canDispatch("run", true, old))
        assertFalse(routes.finish("run", "owner"))
        assertTrue(routes.pause("replacement"))
        routes.endAction(old, observed = true)
        routes.endAction(old, observed = true)
        assertFalse(routes.resume("replacement"))
        routes.endAction(current)
        assertTrue(routes.resume("replacement"))
        routes.beforeModel("replacement")
        assertFalse(routes.canDispatch("run", true))
    }

    @Test fun approvalReturningAfterPauseOrReplacementCannotSendThePendingTap() = runBlocking {
        val cold = object : ScreenControlBackend {
            override val ready = false
            override suspend fun execute(action: ScreenAction): ScreenReply = error("stale root dispatch")
        }
        val guarded = ScreenController(cold, backend, { "missing" }, controlRoutes = routes,
            confirmRoot = { assertTrue(routes.pause("owner")); true })
        assertEquals(ToolEffect.NONE, guarded.execute(tap, env).effect)
        assertTrue(routes.resume("owner"))
        routes.bind("run", "new")
        val superseded = ScreenController(cold, backend, { "missing" }, controlRoutes = routes,
            confirmRoot = { routes.bind("run", "third"); false })
        assertTrue(superseded.execute(tap, env).isError)
        assertTrue(sent.isEmpty())
    }

    @Test fun pauseDuringRootFailureDoesNotFallBackToAccessibility() = runBlocking {
        val root = object : ScreenControlBackend {
            override val ready = true
            override suspend fun execute(action: ScreenAction): ScreenReply {
                assertTrue(routes.pause("owner"))
                return unavailableScreenReply("not started")
            }
        }
        val guarded = ScreenController(root, backend, { "missing" }, controlRoutes = routes)
        assertEquals(ToolEffect.NONE, guarded.execute(tap, env).effect)
        assertTrue(sent.isEmpty())
        assertTrue(routes.resume("owner"))
    }

    @Test fun pauseInBatchKeepsAppliedStepsAndSkipsRemainingInput() = runBlocking {
        reply = {
            assertTrue(routes.pause("owner"))
            assertFalse(routes.resume("owner"))
            ToolResult("sent", effect = ToolEffect.APPLIED)
        }
        val result = controller.execute(ScreenAction("screen_actions", buildJsonObject {
            putJsonArray("steps") {
                add(buildJsonObject { put("action", "app_launch"); put("packageName", "com.example.shop") })
                add(buildJsonObject { put("action", "screen_tap"); put("x", 20); put("y", 30) })
            }
        }), env)
        assertEquals(listOf("app_launch"), sent)
        assertTrue(result.isError)
        assertEquals(ToolEffect.APPLIED, result.effect)
        assertEquals(JsonPrimitive(1), result.structured!!.jsonObject["completedSteps"])
        assertEquals(ScreenPause.PAUSED, routes.active.value.pauses["owner"])
        assertTrue(routes.resume("owner"))
        assertEquals(listOf("app_launch"), sent)
    }
}
