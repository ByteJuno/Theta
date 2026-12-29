package io.github.bytejuno.thetacore.screen.virtualdisplay

import io.github.bytejuno.thetacore.screen.*
import io.github.bytejuno.thetacore.sdk.*
import kotlinx.coroutines.*
import kotlinx.coroutines.test.*
import kotlinx.serialization.json.*
import org.junit.Assert.*
import org.junit.Test
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread

@OptIn(ExperimentalCoroutinesApi::class)
class VirtualDisplayTest {
    private class Fake : VirtualDisplayTransport, VirtualDisplayConnection {
        override var ready = true
        var opens = 0; var closes = 0; var stopped = false
        val commands = mutableListOf<String>()
        var failure: VirtualDisplayFailure? = null
        var exit: CompletableDeferred<Unit>? = null
        var afterCommand: (VirtualDisplayCommand) -> Unit = {}
        override suspend fun open(): VirtualDisplayConnection { opens++; return this }
        override suspend fun exchange(command: VirtualDisplayCommand, size: VirtualDisplaySize?): JsonObject {
            VirtualDisplayProtocol.validate(command, size)
            commands += command.operation
            if (command.writes) failure?.let { throw it }
            afterCommand(command)
            return buildJsonObject { put("ok", true); if (command.operation == "create") put("displayId", 7) }
        }
        override fun requestStop() { stopped = true }
        override suspend fun close() { requestStop(); exit?.await(); closes++ }
    }
    @Test fun protocolRejectsCoordinatesTextAndOversizedFramesWithoutDiagnosticPayload() {
        val size = VirtualDisplaySize()
        val text = VirtualDisplayCommand("input_text", buildJsonObject { put("text", "秘密 \"\n😀"); put("mode", "replace"); put("submit", false) })
        assertFalse(text.toString().contains("秘密"))
        assertEquals(text.args, VirtualDisplayProtocol.decode(VirtualDisplayProtocol.encode(text), size).args)
        assertThrows(IllegalArgumentException::class.java) { VirtualDisplayProtocol.encode(VirtualDisplayCommand("tap", buildJsonObject { put("x", -1); put("y", 0) }), size) }
        assertThrows(IllegalArgumentException::class.java) { VirtualDisplayProtocol.decode("{\"op\":\"tap\",\"args\":{\"x\":1080,\"y\":0}}", size) }
        assertThrows(IllegalArgumentException::class.java) { VirtualDisplayProtocol.encode(VirtualDisplayCommand("input_text", buildJsonObject { put("text", "bad\u0000text"); put("mode", "replace"); put("submit", false) })) }
        assertThrows(IllegalArgumentException::class.java) { CaptureFrame(ByteArray(SCREEN_IMAGE_BYTES + 1), 1080, 2400, false) }
        assertThrows(IllegalArgumentException::class.java) { VirtualDisplayProtocol.readLine("x".repeat(20).byteInputStream(), 10) }
        assertThrows(IllegalStateException::class.java) { VirtualDisplayProtocol.readLine("partial".byteInputStream(), 10) }
        assertNull(VirtualDisplayProtocol.readLine(byteArrayOf().inputStream(), 10))
    }
    @Test fun sessionIsLazyReusesThenReleasesOnIdleAndRunChange() = runTest {
        val fake = Fake(); val session = VirtualDisplaySession(fake, scope = backgroundScope, idleMs = 1000)
        assertEquals(0, fake.opens)
        session.use("one") { assertEquals(7, it) }; session.use("one") { }
        assertEquals(1, fake.opens)
        session.use("two") { }; assertEquals(2, fake.opens); assertEquals(1, fake.closes)
        advanceTimeBy(1001); runCurrent()
        assertEquals(2, fake.closes); assertNull(session.state.value.displayId)
    }
    @Test fun cancellationDoesNotReleaseCallerUntilActualCleanup() = runTest {
        val fake = Fake().apply { exit = CompletableDeferred() }
        val session = VirtualDisplaySession(fake, scope = backgroundScope)
        val started = CompletableDeferred<Unit>()
        val task = launch { session.use("one") { started.complete(Unit); awaitCancellation() } }
        started.await(); task.cancel(); runCurrent()
        assertTrue(fake.stopped); assertFalse(task.isCompleted); assertTrue(session.state.value.closing)
        fake.exit!!.complete(Unit); task.join()
        assertEquals(1, fake.closes); assertNull(session.state.value.displayId)
    }
    @Test fun unknownWriteIsNeverReplayedOnMainDisplay() = runTest {
        val fake = Fake().apply { failure = VirtualDisplayFailure("CHANNEL_LOST", true) }
        val session = VirtualDisplaySession(fake, scope = backgroundScope)
        val route = VirtualDisplayRoute({ true }, session, { _, _ -> null }, { null })
        var mainCalls = 0
        val main = object : ScreenControlBackend {
            override val ready = true
            override suspend fun execute(action: ScreenAction): ScreenReply { mainCalls++; return ScreenReply(ToolResult()) }
        }
        val controller = ScreenController(main, main, { "missing" }, preferredRoute = route)
        val result = controller.execute(ScreenAction("screen_tap", buildJsonObject { put("x", 5); put("y", 6) }))
        assertEquals(ToolEffect.UNKNOWN, result.effect); assertTrue(result.isError)
        assertEquals(0, mainCalls); assertEquals(listOf("create", "tap"), fake.commands); assertEquals(1, fake.closes)
    }
    @Test fun disabledKeepsMainPathAndUnavailableEnabledRouteHasNoSideEffects() = runTest {
        val fake = Fake().apply { ready = false }
        val session = VirtualDisplaySession(fake, scope = backgroundScope)
        var preferred = false; var mainCalls = 0
        val route = VirtualDisplayRoute({ preferred }, session, { _, _ -> null }, { null })
        val main = object : ScreenControlBackend {
            override val ready = true
            override suspend fun execute(action: ScreenAction): ScreenReply { mainCalls++; return ScreenReply(ToolResult(effect = ToolEffect.APPLIED)) }
        }
        val controller = ScreenController(main, main, { "missing" }, preferredRoute = route)
        val action = ScreenAction("screen_key", buildJsonObject { put("key", "back") })
        assertEquals(ToolEffect.APPLIED, controller.execute(action).effect)
        preferred = true
        assertEquals(ToolEffect.NONE, controller.execute(action).effect)
        assertEquals(1, mainCalls); assertEquals(0, fake.opens)
    }
    @Test fun routeUsesVirtualCoordinatesAndSecondaryTreeOnly() = runTest {
        val fake = Fake(); val session = VirtualDisplaySession(fake, scope = backgroundScope)
        val displays = mutableListOf<Int>()
        val route = VirtualDisplayRoute({ true }, session, { id, n -> displays += id; compactScreenTreeWithNodes(emptyList(), false, n) }, { "test.app/.Main" })
        val tree = route.execute(ScreenAction("screen_ui_tree", buildJsonObject {}), null)!!
        assertFalse(tree.isError); assertTrue(displays.all { it == 7 })
        val launch = route.execute(ScreenAction("app_launch", buildJsonObject { put("packageName", "test.app") }), null)!!
        assertEquals(ToolEffect.APPLIED, launch.effect); assertEquals("test.app", session.state.value.activePackageName)
        session.stop(); assertEquals(1, fake.closes)
    }
    @Test fun blackFrameHeuristicDoesNotTreatVisibleDarkUiAsProtected() {
        assertTrue(isLikelyFlagSecureBlack(1080, 2400) { _, _ -> 0xff000000.toInt() })
        assertFalse(isLikelyFlagSecureBlack(1080, 2400) { _, _ -> 0xff202020.toInt() })
    }

    @Test fun delayedOldStopCannotCloseNewRunOrPoisonItsNextCommand() = runTest {
        val entered = CountDownLatch(1); val release = CountDownLatch(1)
        class Connection(val id: Int) : VirtualDisplayConnection {
            var closes = 0; var stops = 0
            override suspend fun exchange(command: VirtualDisplayCommand, size: VirtualDisplaySize?) =
                buildJsonObject { put("ok", true); put("displayId", id) }
            override fun requestStop() {
                stops++
                if (id == 7) { entered.countDown(); check(release.await(5, TimeUnit.SECONDS)) }
            }
            override suspend fun close() { closes++ }
        }
        val old = Connection(7); val newer = Connection(8)
        val transport = object : VirtualDisplayTransport {
            override val ready = true
            var opens = 0
            override suspend fun open() = if (opens++ == 0) old else newer
        }
        val scope = backgroundScope
        val session = VirtualDisplaySession(transport, scope = scope)
        session.use("old") { }
        val stopper = thread { session.requestStop("old") }
        try {
            assertTrue(entered.await(5, TimeUnit.SECONDS))
            session.use("new") { assertEquals(8, it) }
            release.countDown(); stopper.join(5000); assertFalse(stopper.isAlive)
            // Drain the old stop callback after the new instance has opened.
            runCurrent()
            session.stop("old")
            session.use("new") { session.exchange(VirtualDisplayCommand("ping")) }
            assertEquals(8, session.state.value.displayId)
            assertEquals(1, old.closes); assertEquals(0, newer.closes); assertEquals(0, newer.stops)
        } finally { release.countDown(); stopper.join(5000); session.stop(); scope.cancel() }
        assertEquals(1, newer.closes)
    }

    @Test fun stopWhileOpeningClosesThatConnectionWithoutCreatingDisplay() = runTest {
        val opened = CompletableDeferred<Unit>(); val release = CompletableDeferred<Unit>()
        val fake = Fake()
        val transport = object : VirtualDisplayTransport {
            override val ready = true
            override suspend fun open(): VirtualDisplayConnection { opened.complete(Unit); release.await(); return fake }
        }
        val session = VirtualDisplaySession(transport, scope = backgroundScope)
        var failure: VirtualDisplayFailure? = null
        val task = launch { try { session.use("old") { fail("Stopped opening session ran") } }
            catch (e: VirtualDisplayFailure) { failure = e } }
        opened.await(); session.requestStop("old"); release.complete(Unit); task.join()
        assertEquals("SESSION_STOPPED", failure!!.code)
        assertEquals(1, fake.closes); assertTrue(fake.commands.isEmpty()); assertNull(session.state.value.displayId)
    }

    @Test fun targetedInputKeepsFocusEffectOnStopRejectionAndLostReply() = runTest {
        for (mode in listOf("stop", "reject", "lost", "invalid", "unfocused")) {
            val fake = Fake(); val session = VirtualDisplaySession(fake, scope = backgroundScope)
            val node = ScreenNode("test.app", "EditText", "", "", 10, 20, 100, 80, true, true, true, false, focused = mode != "unfocused")
            val route = VirtualDisplayRoute({ true }, session,
                { _, n -> compactScreenTreeWithNodes(listOf(node), false, n) }, { null })
            val observation = route.execute(ScreenAction("screen_observe", buildJsonObject {}), null)!!
            fake.afterCommand = {
                if (it.operation == "tap") {
                    if (mode == "stop") session.requestStop()
                    else fake.failure = VirtualDisplayFailure("INPUT_FAILED", mode == "lost")
                }
            }
            val result = route.execute(ScreenAction("screen_input_text", buildJsonObject {
                put("text", if (mode == "invalid") "bad\u0000text" else "sensitive text")
                put("index", 0); put("observationId", observation.structured!!.jsonObject.getValue("observationId"))
            }), null)!!
            assertTrue(result.isError)
            assertEquals(mode, when (mode) { "lost" -> ToolEffect.UNKNOWN; "invalid" -> ToolEffect.NONE; else -> ToolEffect.APPLIED }, result.effect)
            assertEquals(mode != "invalid", result.structured!!.jsonObject.getValue("priorWriteApplied").jsonPrimitive.boolean)
            assertFalse(result.toString().contains("sensitive text"))
            assertEquals(if (mode == "invalid") listOf("create") else if (mode == "stop" || mode == "unfocused") listOf("create", "tap")
                else listOf("create", "tap", "input_text"), fake.commands)
            session.stop()
        }
    }

    @Test fun publicGestureDurationsReachTransportAndInvalidCommandsStayUnsent() = runTest {
        val fake = Fake(); val session = VirtualDisplaySession(fake, scope = backgroundScope)
        val node = ScreenNode("test.app", "Button", "", "", 10, 20, 100, 80, true, true, false, false, longClickable = true)
        val route = VirtualDisplayRoute({ true }, session,
            { _, n -> compactScreenTreeWithNodes(listOf(node), false, n) }, { null })
        val main = object : ScreenControlBackend {
            override val ready = true
            override suspend fun execute(action: ScreenAction): ScreenReply = error("Must not use main display")
        }
        val controller = ScreenController(main, main, { "missing" }, preferredRoute = route)
        val env = ToolEnv("run", "session", "call", false, { _, _ -> })
        for (duration in listOf(1, 6000, 10_000)) {
            for (name in listOf("screen_long_press", "screen_long_press_element", "screen_swipe")) {
                val observation = ScreenTool("screen_observe", controller).call(buildJsonObject {}, env)
                val args = buildJsonObject {
                    put("durationMs", duration)
                    when (name) {
                        "screen_long_press" -> { put("x", 5); put("y", 6) }
                        "screen_long_press_element" -> { put("index", 0); put("observationId", observation.structured!!.jsonObject.getValue("observationId")) }
                        else -> { put("x1", 5); put("y1", 6); put("x2", 8); put("y2", 9) }
                    }
                }
                assertEquals(ToolEffect.APPLIED, ScreenTool(name, controller).call(args, env).effect)
            }
        }
        assertEquals(9, fake.commands.count { it in listOf("long_press", "swipe") })
        val invalid = route.execute(ScreenAction("screen_long_press", buildJsonObject {
            put("x", 5); put("y", 6); put("durationMs", 10_001)
        }), env)!!
        assertEquals(ToolEffect.NONE, invalid.effect)
        assertEquals("INVALID_COMMAND", invalid.structured!!.jsonObject.getValue("code").jsonPrimitive.content)
        assertEquals(9, fake.commands.count { it in listOf("long_press", "swipe") })
        session.stop()
    }

    @Test fun recoverableErrorsPreserveExistingTaskGenerationAndNextOperation() = runTest {
        val fake = Fake(); val session = VirtualDisplaySession(fake, scope = backgroundScope)
        val route = VirtualDisplayRoute({ true }, session, { _, _ -> null },
            { if (it == "test.app") "test.app/.Main" else null })
        assertEquals(ToolEffect.APPLIED, route.execute(ScreenAction("app_launch", buildJsonObject {
            put("packageName", "test.app")
        }), null)!!.effect)
        val original = session.state.value
        for (action in listOf(
            ScreenAction("app_launch", buildJsonObject { put("packageName", "missing.app") }),
            ScreenAction("screen_long_press", buildJsonObject { put("x", 5); put("y", 6); put("durationMs", 10_001) }),
            ScreenAction("screen_input_text", buildJsonObject { put("text", "bad\u0000text") }),
        )) {
            val result = route.execute(action, null)!!
            assertTrue(result.isError); assertEquals(ToolEffect.NONE, result.effect)
            assertFalse(result.structured!!.jsonObject.getValue("priorWriteApplied").jsonPrimitive.boolean)
            assertEquals(original.displayId, session.state.value.displayId)
            assertEquals(original.activePackageName, session.state.value.activePackageName)
            assertEquals(original.generation, session.state.value.generation)
            assertEquals(0, fake.closes)
            assertEquals(listOf("create", "launch_app"), fake.commands)
        }
        val next = route.execute(ScreenAction("screen_key", buildJsonObject { put("key", "back") }), null)!!
        assertFalse(next.isError); assertEquals(1, fake.opens); assertNull(session.state.value.failure)
        session.stop(); assertEquals(1, fake.closes)
    }

    @Test fun rejectedDaemonReplyKeepsConnectionAndEarlierFocusEffect() = runTest {
        var closes = 0
        val transport = object : VirtualDisplayTransport, VirtualDisplayConnection {
            override val ready = true
            override suspend fun open() = this
            override suspend fun exchange(command: VirtualDisplayCommand, size: VirtualDisplaySize?) = buildJsonObject {
                put("ok", command.operation != "input_text")
                if (command.operation == "create") put("displayId", 7)
                if (command.operation == "input_text") { put("code", "ROM_OR_PROTOCOL_REJECTED"); put("started", false) }
            }
            override fun requestStop() = Unit
            override suspend fun close() { closes++ }
        }
        val session = VirtualDisplaySession(transport, scope = backgroundScope)
        val node = ScreenNode("test.app", "EditText", "", "", 10, 20, 100, 80, true, true, true, false, focused = true)
        val route = VirtualDisplayRoute({ true }, session, { _, n -> compactScreenTreeWithNodes(listOf(node), false, n) }, { null })
        val observation = route.execute(ScreenAction("screen_observe", buildJsonObject {}), null)!!
        val result = route.execute(ScreenAction("screen_input_text", buildJsonObject {
            put("text", "sensitive text"); put("index", 0)
            put("observationId", observation.structured!!.jsonObject.getValue("observationId"))
        }), null)!!
        assertTrue(result.isError); assertEquals(ToolEffect.APPLIED, result.effect)
        assertTrue(result.structured!!.jsonObject.getValue("priorWriteApplied").jsonPrimitive.boolean)
        assertEquals(7, session.state.value.displayId); assertEquals(0, closes)
        session.stop(); assertEquals(1, closes)
    }

    @Test fun lostConnectionWaitsForActualCleanupAndKeepsUnknownWrite() = runTest {
        val fake = Fake().apply { exit = CompletableDeferred(); failure = VirtualDisplayFailure("CHANNEL_LOST", true) }
        val session = VirtualDisplaySession(fake, scope = backgroundScope)
        val route = VirtualDisplayRoute({ true }, session, { _, _ -> null }, { null })
        val task = async { route.execute(ScreenAction("screen_key", buildJsonObject { put("key", "back") }), null)!! }
        runCurrent()
        assertTrue(fake.stopped); assertFalse(task.isCompleted); assertTrue(session.state.value.closing)
        fake.exit!!.complete(Unit)
        assertEquals(ToolEffect.UNKNOWN, task.await().effect)
        assertEquals(1, fake.closes); assertNull(session.state.value.displayId)
    }

    @Test fun publicEmptyTextSupportsReplaceAppendAndSubmitWithoutUnintendedFocus() = runTest {
        val fake = Fake(); val session = VirtualDisplaySession(fake, scope = backgroundScope)
        val node = ScreenNode("test.app", "EditText", "", "", 10, 20, 100, 80, true, true, true, false, focused = true)
        val route = VirtualDisplayRoute({ true }, session, { _, n -> compactScreenTreeWithNodes(listOf(node), false, n) }, { null })
        val main = object : ScreenControlBackend {
            override val ready = true
            override suspend fun execute(action: ScreenAction): ScreenReply = error("Must not use main display")
        }
        val controller = ScreenController(main, main, { "missing" }, preferredRoute = route)
        val env = ToolEnv("run", "session", "call", false, { _, _ -> })
        for (mode in listOf("replace", "append")) for (submit in listOf(false, true)) {
            val observation = ScreenTool("screen_observe", controller).call(buildJsonObject {}, env)
            val before = fake.commands.size
            val result = ScreenTool("screen_input_text", controller).call(buildJsonObject {
                put("text", ""); put("mode", mode); put("submit", submit); put("index", 0)
                put("observationId", observation.structured!!.jsonObject.getValue("observationId"))
            }, env)
            val noop = mode == "append" && !submit
            assertFalse(result.isError)
            assertEquals(if (noop) ToolEffect.NONE else ToolEffect.APPLIED, result.effect)
            assertEquals(if (noop) emptyList<String>() else listOf("tap", "input_text"), fake.commands.drop(before))
            assertEquals(7, session.state.value.displayId); assertEquals(0, fake.closes)
        }
        session.stop()
    }

    @Test fun cancellationDuringAfterActionObservationWaitsForActualCleanup() = runTest {
        val fake = Fake().apply { exit = CompletableDeferred() }
        val session = VirtualDisplaySession(fake, scope = backgroundScope)
        val collecting = CompletableDeferred<Unit>()
        val route = VirtualDisplayRoute({ true }, session, { _, _ ->
            collecting.complete(Unit)
            awaitCancellation()
        }, { null })
        val task = launch {
            route.execute(ScreenAction("screen_tap", buildJsonObject { put("x", 10); put("y", 20) }), null)
        }
        try {
            collecting.await()
            task.cancel()
            runCurrent()
            assertTrue(fake.stopped)
            assertFalse(task.isCompleted)
            assertTrue(session.state.value.closing)
            fake.exit!!.complete(Unit)
            task.join()
            assertEquals(1, fake.closes)
            assertNull(session.state.value.displayId)
        } finally {
            fake.exit!!.complete(Unit)
            task.join()
            session.stop()
        }
    }

    @Test fun recoverableWriteFailuresInvalidateObservationAndAllowFreshTargets() = runTest {
        for (focusApplied in listOf(false, true)) {
            val fake = Fake()
            val session = VirtualDisplaySession(fake, scope = backgroundScope)
            val node = ScreenNode("test.app", "EditText", "Old screen", "", 10, 20, 100, 80, true, true, true, false, focused = true)
            val route = VirtualDisplayRoute({ true }, session,
                { _, n -> compactScreenTreeWithNodes(listOf(node), false, n) }, { null })
            try {
                val observed = route.execute(ScreenAction("screen_observe", buildJsonObject {}), null)!!
                val oldId = observed.structured!!.jsonObject.getValue("observationId")
                val original = session.state.value
                val rejection = VirtualDisplayFailure("INPUT_FAILED", mayHaveExecuted = !focusApplied, connectionUsable = true)
                if (focusApplied) fake.afterCommand = { if (it.operation == "tap") fake.failure = rejection }
                else fake.failure = rejection
                val action = if (focusApplied) ScreenAction("screen_input_text", buildJsonObject {
                    put("text", "new text"); put("index", 0); put("observationId", oldId)
                }) else ScreenAction("screen_key", buildJsonObject { put("key", "back") })
                val failed = route.execute(action, null)!!
                assertTrue(failed.isError)
                assertEquals(if (focusApplied) ToolEffect.APPLIED else ToolEffect.UNKNOWN, failed.effect)
                assertEquals(original.displayId, session.state.value.displayId)
                assertEquals(original.generation, session.state.value.generation)
                assertEquals(0, fake.closes)

                fake.failure = null
                fake.afterCommand = {}
                val before = fake.commands.size
                val stale = route.execute(ScreenAction("screen_tap_element", buildJsonObject {
                    put("observationId", oldId); put("index", 0)
                }), null)!!
                assertTrue(stale.isError)
                assertEquals(ToolEffect.NONE, stale.effect)
                assertEquals(before, fake.commands.size)

                val fresh = route.execute(ScreenAction("screen_observe", buildJsonObject {}), null)!!
                val freshId = fresh.structured!!.jsonObject.getValue("observationId")
                assertNotEquals(oldId, freshId)
                val next = route.execute(ScreenAction("screen_tap_element", buildJsonObject {
                    put("observationId", freshId); put("index", 0)
                }), null)!!
                assertFalse(next.isError)
                assertEquals(ToolEffect.APPLIED, next.effect)
                assertEquals(1, fake.opens)
            } finally { session.stop() }
        }
    }

    @Test fun coldStartReconfirmsRootBeforeOpeningVirtualDisplay() = runTest {
        val fake = Fake().apply { ready = false }
        val session = VirtualDisplaySession(fake, scope = backgroundScope)
        var confirmed = 0
        val route = VirtualDisplayRoute(
            preferred = { true },
            session = session,
            collect = { _, _ -> null },
            component = { "com.example/.Main" },
            confirmRoot = { confirmed++; fake.ready = true; true },
        )
        val env = ToolEnv("run", "session", "call", false, { _, _ -> })
        val result = route.execute(ScreenAction("app_launch", buildJsonObject { put("packageName", "com.example") }), env)!!
        assertFalse(result.isError)
        assertEquals(1, confirmed)
        assertEquals(1, fake.opens)
        assertEquals(7, session.state.value.displayId)
        session.stop()
    }

    @Test fun emptyDisplayFrameUnavailableGuidesToLaunchApp() = runTest {
        val transport = object : VirtualDisplayTransport, VirtualDisplayConnection {
            override val ready = true
            override suspend fun open(): VirtualDisplayConnection = this
            override suspend fun exchange(command: VirtualDisplayCommand, size: VirtualDisplaySize?) = buildJsonObject {
                when (command.operation) {
                    "create" -> { put("ok", true); put("displayId", 7) }
                    "capture" -> { put("ok", false); put("started", false); put("code", "FRAME_UNAVAILABLE") }
                    else -> put("ok", true)
                }
            }
            override fun requestStop() = Unit
            override suspend fun close() = Unit
        }
        val session = VirtualDisplaySession(transport, scope = backgroundScope)
        val route = VirtualDisplayRoute({ true }, session, { _, _ -> null }, { null })
        val result = route.execute(ScreenAction("screen_capture", buildJsonObject {}), null)!!
        assertTrue(result.isError)
        assertEquals(ToolEffect.NONE, result.effect)
        assertTrue(result.text.contains("app_launch"))
        assertFalse(result.text.contains("disable background control"))
        assertEquals(7, session.state.value.displayId)
        session.stop()
    }

    @Test fun emptyDisplayObserveWithoutScreenshotGuidesToLaunchApp() = runTest {
        val fake = Fake()
        val session = VirtualDisplaySession(fake, scope = backgroundScope)
        val route = VirtualDisplayRoute({ true }, session, { _, _ -> null }, { null })
        val result = route.execute(ScreenAction("screen_observe", buildJsonObject { put("maxNodes", 25) }), null)!!
        assertTrue(result.isError)
        assertEquals(ToolEffect.NONE, result.effect)
        assertTrue(result.text.contains("app_launch"))
        assertFalse(result.text.contains("Virtual display unavailable"))
        assertEquals(7, session.state.value.displayId)
        session.stop()
    }
}
