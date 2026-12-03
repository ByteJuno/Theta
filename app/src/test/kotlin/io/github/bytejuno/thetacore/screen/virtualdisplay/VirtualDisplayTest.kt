package io.github.bytejuno.thetacore.screen.virtualdisplay

import io.github.bytejuno.thetacore.screen.*
import io.github.bytejuno.thetacore.sdk.*
import kotlinx.coroutines.*
import kotlinx.coroutines.test.*
import kotlinx.serialization.json.*
import org.junit.Assert.*
import org.junit.Test
import java.nio.file.Files

@OptIn(ExperimentalCoroutinesApi::class)
class VirtualDisplayTest {
    private class Fake : VirtualDisplayTransport, VirtualDisplayConnection {
        override var ready = true
        var opens = 0; var closes = 0; var stopped = false
        val commands = mutableListOf<String>()
        var failure: VirtualDisplayFailure? = null
        var exit: CompletableDeferred<Unit>? = null
        override suspend fun open(): VirtualDisplayConnection { opens++; return this }
        override suspend fun exchange(command: VirtualDisplayCommand, size: VirtualDisplaySize?): JsonObject {
            VirtualDisplayProtocol.validate(command, size)
            commands += command.operation
            if (command.writes) failure?.let { throw it }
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
        assertThrows(IllegalArgumentException::class.java) { VirtualDisplayProtocol.encode(VirtualDisplayCommand("input_text", buildJsonObject { put("text", ""); put("mode", "replace"); put("submit", false) })) }
        assertThrows(IllegalArgumentException::class.java) { CaptureFrame(ByteArray(SCREEN_IMAGE_BYTES + 1), 1080, 2400, false) }
        assertThrows(IllegalArgumentException::class.java) { VirtualDisplayProtocol.readLine("x".repeat(20).byteInputStream(), 10) }
        assertThrows(IllegalStateException::class.java) { VirtualDisplayProtocol.readLine("partial".byteInputStream(), 10) }
        assertNull(VirtualDisplayProtocol.readLine(byteArrayOf().inputStream(), 10))
    }
    @Test fun preferenceDefaultsOffPersistsAndRecoversCorruption() {
        val dir = Files.createTempDirectory("virtual-pref-")
        val store = VirtualDisplayPreferences(dir)
        try {
            assertFalse(store.read()); store.write(true); assertTrue(VirtualDisplayPreferences(dir).read())
            Files.writeString(dir.resolve("virtual-display.preference"), "true\ninvalid")
            assertFalse(store.read()); store.write(false); assertFalse(store.read())
            Files.list(dir).use { assertEquals(1, it.count()) }
        } finally { Files.deleteIfExists(dir.resolve("virtual-display.preference")); Files.delete(dir) }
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
}
