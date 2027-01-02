package io.github.bytejuno.thetacore.screen.virtualdisplay

import io.github.bytejuno.thetacore.sdk.ToolEffect
import io.github.bytejuno.thetacore.sdk.ToolEnv
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.*
import org.junit.Assert.*
import org.junit.Test
import java.lang.reflect.InvocationTargetException

@OptIn(ExperimentalCoroutinesApi::class)
class VirtualDisplayHandoffAndTouchTest {
    private class FakeTaskRecord(
        @JvmField val taskId: Int,
        @JvmField val displayId: Int,
        @JvmField val packageName: String,
        @JvmField val visible: Boolean = true,
        @JvmField val isRunning: Boolean = true,
        @JvmField val parentTaskId: Int = -1,
    )

    private class FakeAtm(
        private val rootTasks: List<FakeTaskRecord>? = null,
        private val legacyTasks: List<FakeTaskRecord>? = null,
        private val moveError: Throwable? = null,
    ) {
        val moved = mutableListOf<Pair<Int, Int>>()
        val focused = mutableListOf<Int>()

        @Suppress("unused")
        fun getAllRootTaskInfosOnDisplay(displayId: Int): List<FakeTaskRecord> {
            return rootTasks ?: throw UnsupportedOperationException("No root tasks API")
        }

        @Suppress("unused")
        fun getTasks(maxNum: Int, filterOnlyVisibleRecents: Boolean, keepIntentExtra: Boolean, displayId: Int): List<FakeTaskRecord> {
            return legacyTasks ?: emptyList()
        }

        @Suppress("unused")
        fun moveRootTaskToDisplay(taskId: Int, displayId: Int) {
            moveError?.let { throw InvocationTargetException(it) }
            moved += taskId to displayId
        }

        @Suppress("unused")
        fun setFocusedRootTask(taskId: Int) {
            focused += taskId
        }
    }

    private class RecordingTransport(
        private val moveOk: Boolean = false,
        private val moveTaskId: Int? = null,
        private val moveCode: String = "TASK_NOT_FOUND",
        private val moveDelayMs: Long = 0,
    ) : VirtualDisplayTransport, VirtualDisplayConnection {
        override var ready = true
        var opens = 0
        var closes = 0
        val commands = mutableListOf<VirtualDisplayCommand>()

        override suspend fun open(): VirtualDisplayConnection {
            opens++
            return this
        }

        override suspend fun exchange(command: VirtualDisplayCommand, size: VirtualDisplaySize?): JsonObject {
            VirtualDisplayProtocol.validate(command, size)
            commands += command
            if (command.operation == "move_to_main") kotlinx.coroutines.delay(moveDelayMs)
            return buildJsonObject {
                put("ok", true)
                when (command.operation) {
                    "create" -> put("displayId", 12)
                    "move_to_main" -> {
                        put("moved", moveOk)
                        put("code", if (moveOk) "OK" else moveCode)
                        if (moveTaskId != null) put("taskId", moveTaskId)
                    }
                }
            }
        }

        override fun requestStop() = Unit
        override suspend fun close() { closes++ }
    }

    private fun env(runId: String = "run-1", unattended: Boolean = false) =
        ToolEnv(runId, "session", "call", unattended, { _, _ -> })

    @Test
    fun selectVirtualTaskForMainPrioritizesVisibleExpectedPackageAndNeverPicksMainDisplay() {
        val candidates = listOf(
            VirtualTaskCandidate(taskId = 1, displayId = 0, packageName = "com.example.app", visible = true, running = true),
            VirtualTaskCandidate(taskId = 2, displayId = 12, packageName = "com.example.app", visible = true, running = false),
            VirtualTaskCandidate(taskId = 3, displayId = 12, packageName = "com.example.other", visible = false, running = true),
            VirtualTaskCandidate(taskId = 4, displayId = 12, packageName = "com.example.top", visible = true, running = true),
            VirtualTaskCandidate(taskId = 5, displayId = 12, packageName = "com.example.app", visible = true, running = true),
            VirtualTaskCandidate(taskId = 6, displayId = 12, packageName = "com.example.app", visible = false, running = true),
        )
        assertNull(selectVirtualTaskForMain(candidates, virtualDisplayId = 0, expectedPackage = "com.example.app"))
        assertEquals(5, selectVirtualTaskForMain(candidates, 12, "com.example.app")?.taskId)
        assertEquals(4, selectVirtualTaskForMain(candidates, 12, "com.example.missing")?.taskId)
        assertEquals(
            6,
            selectVirtualTaskForMain(
                candidates.filter { it.taskId in setOf(1, 2, 3, 6) },
                12,
                "com.example.app",
            )?.taskId,
        )
    }

    @Test
    fun moveVirtualTaskToMainDisplayInvokesRootTaskMoveAndFocus() {
        val atm = FakeAtm(
            rootTasks = listOf(
                FakeTaskRecord(taskId = 10, displayId = 0, packageName = "com.example.app"),
                FakeTaskRecord(taskId = 22, displayId = 12, packageName = "com.example.app"),
            ),
        )
        val ok = moveVirtualTaskToMainDisplay(atm, virtualDisplayId = 12, expectedPackage = "com.example.app")
        assertTrue(ok.ok)
        assertEquals("OK", ok.code)
        assertEquals(22, ok.taskId)
        assertEquals(listOf(22 to 0), atm.moved)
        assertEquals(listOf(22), atm.focused)

        val fallbackAtm = FakeAtm(
            rootTasks = null,
            legacyTasks = listOf(
                FakeTaskRecord(taskId = 31, displayId = 12, packageName = "com.example.app", parentTaskId = 30),
            ),
        )
        val fallback = moveVirtualTaskToMainDisplay(fallbackAtm, virtualDisplayId = 12, expectedPackage = "com.example.app")
        assertTrue(fallback.ok)
        assertEquals(30, fallback.taskId)
        assertEquals(listOf(30 to 0), fallbackAtm.moved)

        val failingAtm = FakeAtm(
            rootTasks = listOf(FakeTaskRecord(taskId = 40, displayId = 12, packageName = "com.example.app")),
            moveError = SecurityException("denied"),
        )
        val failed = moveVirtualTaskToMainDisplay(failingAtm, virtualDisplayId = 12, expectedPackage = "com.example.app")
        assertFalse(failed.ok)
        assertEquals("MOVE_EXCEPTION", failed.code)
        assertEquals(40, failed.taskId)

        assertEquals("INVALID_DISPLAY_ID", moveVirtualTaskToMainDisplay(atm, 0, "com.example.app").code)
        assertEquals("ATM_UNAVAILABLE", moveVirtualTaskToMainDisplay(null, 12, "com.example.app").code)
    }

    @Test
    fun protocolValidatesMoveToMainArgs() {
        val empty = VirtualDisplayCommand("move_to_main", buildJsonObject {})
        assertTrue(empty.writes)
        assertEquals(empty.args, VirtualDisplayProtocol.decode(VirtualDisplayProtocol.encode(empty)).args)

        val withPkg = VirtualDisplayCommand("move_to_main", buildJsonObject { put("packageName", "com.example.app") })
        assertEquals(withPkg.args, VirtualDisplayProtocol.decode(VirtualDisplayProtocol.encode(withPkg)).args)

        assertThrows(IllegalArgumentException::class.java) {
            VirtualDisplayProtocol.encode(VirtualDisplayCommand("move_to_main", buildJsonObject { put("extra", 1) }))
        }
        assertThrows(IllegalArgumentException::class.java) {
            VirtualDisplayProtocol.encode(VirtualDisplayCommand("move_to_main", buildJsonObject { put("packageName", "bad\u0000pkg") }))
        }
        assertThrows(IllegalArgumentException::class.java) {
            VirtualDisplayProtocol.encode(VirtualDisplayCommand("move_to_main", buildJsonObject { put("packageName", "a".repeat(256)) }))
        }
    }

    @Test
    fun takeoverSkipsColdRelaunchWhenMoveToMainSucceeds() = runTest {
        val transport = RecordingTransport(moveOk = true, moveTaskId = 77)
        val session = VirtualDisplaySession(transport, scope = backgroundScope)
        session.use("run-1") { session.launched("com.example.broker") }
        val expected = session.state.value
        val cancelled = mutableListOf<String>()
        var launched = 0
        val takeover = VirtualDisplayTakeover(
            session = session,
            currentRun = { "run-1" },
            cancel = { cancelled += it },
            launchOnMain = { launched++; true },
        )
        assertTrue(takeover.act(expected, takeover = true))
        assertEquals(listOf("run-1"), cancelled)
        assertEquals(0, launched)
        assertEquals(1, transport.closes)
        assertNull(session.state.value.displayId)
        assertTrue(transport.commands.any { it.operation == "move_to_main" })
        assertNull(session.touchEvent.value)
    }

    @Test
    fun injectUserTapAndSwipeClampCoordinatesAndPublishTouchEvent() = runTest {
        val transport = RecordingTransport()
        val size = VirtualDisplaySize(1080, 2400, 420)
        val session = VirtualDisplaySession(transport, size = size, scope = backgroundScope)
        assertFalse(session.injectUserTap(1L, 0.5f, 0.5f, false))
        assertEquals(0, transport.opens)

        session.use("run-1") { session.launched("com.example.app") }
        val gen = session.state.value.generation
        assertFalse(session.injectUserTap(gen + 1, 0.5f, 0.5f, false))

        assertTrue(session.injectUserTap(gen, -0.2f, 1.5f, false))
        val tapCmd = transport.commands.last()
        assertEquals("tap", tapCmd.operation)
        assertEquals(0, tapCmd.args.getValue("x").jsonPrimitive.int)
        assertEquals(2399, tapCmd.args.getValue("y").jsonPrimitive.int)
        val e1 = session.touchEvent.value!!
        assertFalse(e1.isSwipe)
        assertEquals(0f, e1.x1, 0.0001f)
        assertEquals(1f, e1.y1, 0.0001f)

        assertTrue(session.injectUserTap(gen, 0.5f, 0.5f, true))
        val lpCmd = transport.commands.last()
        assertEquals("long_press", lpCmd.operation)
        assertEquals(650, lpCmd.args.getValue("durationMs").jsonPrimitive.int)
        assertTrue(session.touchEvent.value!!.sequence > e1.sequence)

        assertTrue(session.injectUserSwipe(gen, 0.2f, 0.8f, 0.2f, 0.2f, 100))
        val swipeCmd = transport.commands.last()
        assertEquals("swipe", swipeCmd.operation)
        assertEquals(180, swipeCmd.args.getValue("durationMs").jsonPrimitive.int)
        val e3 = session.touchEvent.value!!
        assertTrue(e3.isSwipe)
        assertEquals(0.2f, e3.x1, 0.0001f)
        assertEquals(0.8f, e3.y1, 0.0001f)
        assertEquals(0.2f, e3.x2, 0.0001f)
        assertEquals(0.2f, e3.y2, 0.0001f)

        session.stop()
        assertNull(session.touchEvent.value)
    }

    @Test
    fun lateMoveReplyNeverRelaunchesForToolOrManualTakeover() = runTest {
        for (manual in listOf(false, true)) {
            val transport = RecordingTransport(moveOk = true, moveDelayMs = 3_000)
            val session = VirtualDisplaySession(transport, scope = backgroundScope)
            session.use("run") { session.launched("com.example.shop") }
            val launched = mutableListOf<String>()
            if (manual) {
                val control = VirtualDisplayTakeover(session, { "run" }, {}, { launched += it; true })
                assertFalse(control.act(session.state.value, true))
            } else {
                val tool = PresentToUserTool(session, { error("Unexpected redirect") }, { launched += it; true })
                val result = tool.call(buildJsonObject {}, env("run"))
                assertTrue(result.isError)
                assertEquals(ToolEffect.UNKNOWN, result.effect)
            }
            assertTrue(launched.isEmpty())
            assertNull(session.state.value.displayId)
            assertEquals(1, transport.commands.count { it.operation == "move_to_main" })
        }
    }

    @Test
    fun switchingPackagesInvalidatesOldGesturesEvenAfterSwitchingBack() = runTest {
        val transport = RecordingTransport()
        val session = VirtualDisplaySession(transport, scope = backgroundScope)
        session.use("run") { session.launched("example.a") }
        val old = session.state.value
        session.publish(CaptureFrame(byteArrayOf(1), 1080, 2400, false))
        session.use("run") { session.launched("example.b"); session.launched("example.a") }
        assertNull(session.latestFrame.value)
        assertEquals(old.displayId, session.state.value.displayId)
        assertFalse(session.injectUserTap(old.generation, 0f, 0f, false))
        assertFalse(session.injectUserSwipe(old.generation, 0f, 0f, 1f, 1f, 300))
        assertFalse(transport.commands.any { it.operation in setOf("tap", "swipe") })
        assertTrue(session.injectUserTap(session.state.value.generation, 0f, 0f, false))
        session.stop()
    }

    @Test
    fun failedPresentationDoesNotRedirectCallerOrDisturbAnotherRun() = runTest {
        val session = VirtualDisplaySession(RecordingTransport(moveOk = false), scope = backgroundScope)
        session.use("owner") { session.launched("com.example.shop") }
        val display = requireNotNull(session.state.value.displayId)
        val marked = mutableListOf<String>()
        val launched = mutableListOf<String>()
        val tool = PresentToUserTool(session, { marked += it }, { launched += it; false })

        val conflict = tool.call(buildJsonObject {}, env("other"))
        assertTrue(conflict.isError)
        assertEquals("DIFFERENT_RUN", (conflict.structured as JsonObject).getValue("code").jsonPrimitive.content)
        assertEquals(display, session.state.value.displayId)
        assertTrue(launched.isEmpty())
        assertTrue(marked.isEmpty())

        val failed = tool.call(buildJsonObject {}, env("owner"))
        assertTrue(failed.isError)
        assertEquals(listOf("com.example.shop"), launched)
        assertTrue(marked.isEmpty())
    }

    @Test fun presentCannotMoveAnAppOntoTheScreenDuringUserControl() = runTest {
        val routes = ScreenControlRoutes()
        routes.bind("physical", "owner")
        routes.routed("physical", RequestedDisplay.MAIN)
        val session = VirtualDisplaySession(RecordingTransport(moveOk = true, moveTaskId = 42), scope = backgroundScope)
        session.use("background") { session.launched("com.example.shop") }
        val tool = PresentToUserTool(session, { error("unexpected handoff") }, { error("unexpected launch") }, routes)
        assertTrue(routes.pause("owner"))
        val result = tool.call(buildJsonObject {}, env("background"))
        assertTrue(result.isError)
        assertEquals(ToolEffect.NONE, result.effect)
        assertNotNull(session.state.value.displayId)
        assertTrue(routes.resume("owner"))
    }

    @Test
    fun presentToUserToolHandlesLosslessMoveFallbackAlreadyOnMainAndUnattended() = runTest {
        val marked = mutableListOf<String>()
        val launched = mutableListOf<String>()

        // 1. Unattended forbidden
        val emptyTransport = RecordingTransport()
        val emptySession = VirtualDisplaySession(emptyTransport, scope = backgroundScope)
        val routes = ScreenControlRoutes()
        routes.bind("run-a", "main-owner")
        routes.routed("run-a", RequestedDisplay.MAIN)
        val tap = checkNotNull(routes.beginAction("run-a", true))
        routes.endAction(tap, appliedMainInput = true)
        val emptyTool = PresentToUserTool(emptySession, { marked += it }, { launched += it; true }, routes)
        val unattended = emptyTool.call(buildJsonObject {}, env(unattended = true))
        assertTrue(unattended.isError)
        assertEquals("UNATTENDED_FORBIDDEN", (unattended.structured as JsonObject).getValue("code").jsonPrimitive.content)
        assertTrue(marked.isEmpty())

        // 2. Already on main
        val already = emptyTool.call(buildJsonObject { put("reason", "show checkout") }, env("run-a"))
        assertFalse(already.isError)
        assertEquals(ToolEffect.NONE, already.effect)
        assertEquals("already_on_main", (already.structured as JsonObject).getValue("method").jsonPrimitive.content)
        assertTrue(marked.isEmpty())

        assertFalse(requireNotNull(routes.release("run-a", "main-owner")).returnToChat)

        // 3. Lossless move_root_task
        val moveTransport = RecordingTransport(moveOk = true, moveTaskId = 99)
        val moveSession = VirtualDisplaySession(moveTransport, scope = backgroundScope)
        moveSession.use("run-b") { moveSession.launched("com.example.shop") }
        val moveTool = PresentToUserTool(moveSession, { marked += it }, { launched += it; true })
        val moved = moveTool.call(buildJsonObject { put("reason", "payment") }, env("run-b"))
        assertFalse(moved.isError)
        assertEquals(ToolEffect.APPLIED, moved.effect)
        val movedJson = moved.structured as JsonObject
        assertEquals("move_root_task", movedJson.getValue("method").jsonPrimitive.content)
        assertEquals(99, movedJson.getValue("taskId").jsonPrimitive.int)
        assertTrue(launched.isEmpty())
        assertNull(moveSession.state.value.displayId)
        assertTrue("run-b" in marked)

        // 4. Fallback launch on main when daemon move fails
        val fallbackTransport = RecordingTransport(moveOk = false, moveCode = "MOVE_EXCEPTION")
        val fallbackSession = VirtualDisplaySession(fallbackTransport, scope = backgroundScope)
        fallbackSession.use("run-c") { fallbackSession.launched("com.example.bank") }
        val fallbackTool = PresentToUserTool(fallbackSession, { marked += it }, { launched += it; true })
        val fallback = fallbackTool.call(buildJsonObject { put("reason", "FLAG_SECURE") }, env("run-c"))
        assertFalse(fallback.isError)
        assertEquals(ToolEffect.APPLIED, fallback.effect)
        assertEquals("launch_fallback", (fallback.structured as JsonObject).getValue("method").jsonPrimitive.content)
        assertEquals(listOf("com.example.bank"), launched)
        assertNull(fallbackSession.state.value.displayId)
        assertTrue("run-c" in marked)
    }

    @Test
    fun sessionPublishesLatestFrameForPreviewAndClearsOnStop() = runTest {
        val transport = RecordingTransport()
        val session = VirtualDisplaySession(transport, scope = backgroundScope)
        assertNull(session.latestFrame.value)
        session.use("run-f") { session.launched("com.example.app") }
        val frame = CaptureFrame(byteArrayOf(1, 2, 3), 1080, 2400, false)
        session.publish(frame)
        assertSame(frame, session.latestFrame.value)
        session.stop()
        assertNull(session.latestFrame.value)
    }
}
