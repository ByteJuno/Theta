package io.github.bytejuno.thetacore.screen.virtualdisplay

import kotlinx.coroutines.*
import kotlinx.coroutines.test.*
import kotlinx.serialization.json.*
import org.junit.Assert.*
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class ShizukuVirtualDisplayTest {
    private class Fake : VirtualDisplayTransport, VirtualDisplayConnection {
        override var ready = true
        var opens = 0; var closes = 0; var stops = 0; var captures = 0
        var exit: CompletableDeferred<Unit>? = null
        override suspend fun open(): VirtualDisplayConnection { opens++; return this }
        override suspend fun exchange(command: VirtualDisplayCommand, size: VirtualDisplaySize?) = buildJsonObject {
            put("ok", true); put("displayId", 7)
            if (command.operation == "move_to_main") put("moved", false)
            if (command.operation == "capture") {
                captures++; put("jpeg", "AQ=="); put("width", 1080); put("height", 2400); put("protectedDisplay", true)
            }
        }
        override fun requestStop() { stops++ }
        override suspend fun close() { exit?.await(); closes++ }
    }
    @Test fun selectionOnlyStartsConfirmedChosenChannelAndNeverReplaysOpenFailure() = runTest {
        val root = Fake(); val shizuku = Fake()
        var choice = VirtualDisplayChannel.AUTO
        val selector = SelectingVirtualDisplayTransport({ choice }, root, shizuku)
        assertTrue(selector.ready); assertEquals(0, root.opens + shizuku.opens)
        assertSame(root, selector.open())
        root.ready = false; assertSame(shizuku, selector.open())
        choice = VirtualDisplayChannel.ROOT; assertFalse(selector.ready)
        try { selector.open(); fail() } catch (e: VirtualDisplayFailure) { assertEquals("CHANNEL_NOT_READY", e.code) }
        choice = VirtualDisplayChannel.SHIZUKU; root.ready = true; assertSame(shizuku, selector.open())
        shizuku.ready = false; assertFalse(selector.ready)
        val failing = object : VirtualDisplayTransport {
            override val ready = true
            override suspend fun open(): VirtualDisplayConnection = throw VirtualDisplayFailure("ROOT_START_FAILED")
        }
        shizuku.ready = true
        val before = shizuku.opens
        try { SelectingVirtualDisplayTransport({ VirtualDisplayChannel.AUTO }, failing, shizuku).open(); fail() }
        catch (e: VirtualDisplayFailure) { assertEquals("ROOT_START_FAILED", e.code) }
        assertEquals(before, shizuku.opens)
    }
    @Test fun trustedPermissionDenialRetriesOnceThenReportsOsRestriction() {
        val flags = mutableListOf<Int>()
        val result = createCompatibleVirtualDisplay {
            flags += it
            if (it and 1024 != 0) throw java.lang.reflect.InvocationTargetException(SecurityException("ADD_TRUSTED_DISPLAY"))
            "display"
        }
        assertEquals("display", result); assertEquals(2, flags.size)
        assertEquals(0, flags.last() and 1024); assertTrue(flags.all { it and 256 != 0 })
        var calls = 0
        try { createCompatibleVirtualDisplay<Unit> { calls++; throw SecurityException("permission") }; fail() }
        catch (e: VirtualDisplayFailure) { assertEquals("RESTRICTED_BY_OS", e.code); assertFalse(e.mayHaveExecuted) }
        assertEquals(2, calls)
        calls = 0
        assertThrows(IllegalStateException::class.java) {
            createCompatibleVirtualDisplay<Unit> { calls++; error("unknown ABI") }
        }
        assertEquals(1, calls)
    }
    @Test fun passivePermissionRefreshNeverRequestsAndDeathClearsReady() {
        var alive = true; var granted = false; var requests = 0
        val permission = ShizukuPermission(object : ShizukuPermissionBridge {
            override fun installed() = true
            override fun running() = alive
            override fun granted() = granted
            override fun request() { requests++ }
        })
        repeat(5) { permission.refresh() }
        assertEquals(0, requests); assertFalse(permission.state.value.ready)
        permission.requestFromUser(); permission.requestFromUser(); assertEquals(1, requests)
        granted = true; permission.result(true); assertTrue(permission.state.value.ready)
        alive = false; permission.refresh(); assertFalse(permission.state.value.ready)
        permission.requestFromUser(); assertEquals(1, requests); assertTrue(permission.state.value.failed)
    }
    @Test fun previewIsBoundedPausesOnCollapseAndScreenOffAndClearsProtectedPixels() = runTest {
        var calls = 0; var shown: CaptureFrame? = null
        val preview = VirtualDisplayPreview(backgroundScope, { calls++; CaptureFrame(byteArrayOf(1), 64, 64, true) }, { shown = it })
        preview.update(1, false, true); advanceTimeBy(1000); assertEquals(0, calls)
        preview.update(1, true, true); runCurrent(); assertEquals(1, calls); assertTrue(shown!!.isLikelyProtectedBlackFrame)
        advanceTimeBy(1000); runCurrent(); assertEquals(3, calls)
        preview.update(1, true, false); assertNull(shown); advanceTimeBy(2000); assertEquals(3, calls)
        preview.update(1, true, true); runCurrent(); assertEquals(4, calls)
        preview.update(1, false, true); assertNull(shown); advanceTimeBy(1000); assertEquals(4, calls)
        preview.close(); preview.update(1, true, true); runCurrent(); assertEquals(4, calls)
    }
    @Test fun failedPreviewStopsPollingUntilExplicitReopen() = runTest {
        var calls = 0; var failures = 0
        val preview = VirtualDisplayPreview(backgroundScope, { calls++; throw VirtualDisplayFailure("CHANNEL_LOST") }, {}, { failures++ })
        preview.update(1, true, true); runCurrent(); advanceTimeBy(5000); runCurrent()
        assertEquals(1, calls); assertEquals(1, failures)
        preview.update(1, false, true); preview.update(1, true, true); runCurrent()
        assertEquals(2, calls); preview.close()
    }
    @Test fun frameUnavailableRetriesUntilFirstFrameArrives() = runTest {
        var calls = 0; var failures = 0; var shown: CaptureFrame? = null
        val preview = VirtualDisplayPreview(backgroundScope, {
            calls++
            if (calls <= 2) throw VirtualDisplayFailure("FRAME_UNAVAILABLE", connectionUsable = true)
            CaptureFrame(byteArrayOf(1), 64, 64, false)
        }, { shown = it }, { failures++ })
        preview.update(1, true, true)
        runCurrent()
        assertEquals(1, calls)
        assertEquals(0, failures)
        advanceTimeBy(650)
        runCurrent()
        assertEquals(2, calls)
        assertEquals(0, failures)
        advanceTimeBy(650)
        runCurrent()
        assertTrue(calls >= 3)
        assertEquals(0, failures)
        assertNotNull(shown)
        preview.close()
    }
    @Test fun hiddenInFlightFrameCannotReappearOrOverlapNewCapture() = runTest {
        val release = CompletableDeferred<Unit>(); var calls = 0; var shown: CaptureFrame? = null
        val preview = VirtualDisplayPreview(backgroundScope, {
            calls++; withContext(NonCancellable) { release.await() }; CaptureFrame(byteArrayOf(1), 64, 64, false)
        }, { shown = it })
        preview.update(1, true, true); runCurrent(); assertEquals(1, calls)
        preview.update(1, false, true); preview.update(2, true, true); runCurrent(); assertEquals(1, calls)
        preview.close(); release.complete(Unit); runCurrent(); assertNull(shown); assertEquals(1, calls)
    }
    @Test fun previewDoesNotCreateOrKeepAliveAndSkipsBusyOperation() = runTest {
        val fake = Fake(); val session = VirtualDisplaySession(fake, scope = backgroundScope, idleMs = 1000)
        assertNull(session.preview(1)); assertEquals(0, fake.opens)
        session.use("run") { session.launched("test.app"); assertNull(session.preview(session.state.value.generation)) }
        val generation = session.state.value.generation
        assertTrue(session.preview(generation)!!.isLikelyProtectedBlackFrame)
        assertNull(session.preview(generation + 1)); assertEquals(1, fake.captures)
        advanceTimeBy(1001); runCurrent(); assertEquals(1, fake.closes); assertNull(session.preview(generation))
    }
    @Test fun takeoverCancelsExactRunWaitsForActualExitAndLaunchesRecordedPackageOnce() = runTest {
        val fake = Fake().apply { exit = CompletableDeferred() }
        val session = VirtualDisplaySession(fake, scope = backgroundScope)
        session.use("run") { session.launched("test.target") }
        val expected = session.state.value
        val cancelled = mutableListOf<String>(); val launched = mutableListOf<String>()
        val actions = VirtualDisplayTakeover(session, { "run" }, { cancelled += it }, { launched += it; true })
        val task = async { actions.act(expected, true) }
        runCurrent(); assertEquals(listOf("run"), cancelled); assertTrue(launched.isEmpty()); assertTrue(fake.stops > 0)
        assertFalse(task.isCompleted); fake.exit!!.complete(Unit)
        assertTrue(task.await()); assertEquals(listOf("test.target"), launched); assertEquals(1, fake.closes)
        assertFalse(actions.act(expected, true)); assertEquals(1, launched.size)
    }
    @Test fun closingPreviewWindowDoesNotAbandonAdmittedTakeover() = runTest {
        val fake = Fake().apply { exit = CompletableDeferred() }
        val session = VirtualDisplaySession(fake, scope = backgroundScope, executionId = { "execution" })
        session.use("run") { session.launched("test.target") }
        var cancelled: String? = null; var launched = false
        val actions = VirtualDisplayTakeover(session, { "execution" }, { cancelled = it }, { launched = true; true })
        val task = launch { actions.act(session.state.value, true) }
        runCurrent(); task.cancel(); runCurrent()
        assertEquals("execution", cancelled); assertFalse(task.isCompleted); assertFalse(launched)
        fake.exit!!.complete(Unit); task.join(); assertTrue(launched)
    }
    @Test fun staleTakeoverCannotStopNewRunAndStopDoesNotLaunchAnyApp() = runTest {
        val fake = Fake(); val session = VirtualDisplaySession(fake, scope = backgroundScope)
        session.use("old") { session.launched("old.app") }; val old = session.state.value
        session.use("new") { session.launched("new.app") }
        var cancelled = 0; var launched = 0
        val actions = VirtualDisplayTakeover(session, { "new" }, { cancelled++ }, { launched++; true })
        assertFalse(actions.act(old, true)); assertEquals(0, cancelled)
        assertTrue(actions.act(session.state.value, false)); assertEquals(1, cancelled); assertEquals(0, launched)
        assertNull(session.state.value.displayId)
        try { session.use("new") { fail("A stopped execution reopened the display") }; fail() }
        catch (e: VirtualDisplayFailure) { assertEquals("SESSION_STOPPED", e.code) }
    }

    @Test fun settingsCanStopDisplayOwnedByHostApiWithoutCancellingChat() = runTest {
        val fake = Fake()
        val session = VirtualDisplaySession(fake, scope = backgroundScope, executionId = { null })
        session.use("host-api-run") { session.launched("test.target") }
        val actions = VirtualDisplayTakeover(session, { "unrelated-chat" },
            { fail("Stopped an unrelated chat") }, { fail("Stop launched an app"); false })
        assertFalse(actions.act(session.state.value, true))
        assertEquals(0, fake.stops)
        assertTrue(actions.act(session.state.value, false))
        assertNull(session.state.value.displayId)
        assertEquals(1, fake.closes)
    }

    @Test fun replacedChatExecutionCannotCloseDisplayWhileItsStateIsStillPublished() = runTest {
        val fake = Fake()
        val session = VirtualDisplaySession(fake, scope = backgroundScope)
        session.use("old") { session.launched("test.target") }
        val actions = VirtualDisplayTakeover(session, { "new" },
            { fail("Stopped the new chat") }, { fail("Started an obsolete target"); false })
        assertFalse(actions.act(session.state.value, true))
        assertEquals(0, fake.stops)
        assertEquals(0, fake.closes)
        session.stop()
    }

    @Test fun separateControlsAdmitOnlyOneTakeoverWhileOperationDrains() = runTest {
        val fake = Fake()
        val session = VirtualDisplaySession(fake, scope = backgroundScope)
        val release = CompletableDeferred<Unit>()
        val operation = async(start = CoroutineStart.UNDISPATCHED) {
            session.use("run") { session.launched("test.target"); release.await() }
        }
        val expected = session.state.value
        var cancellations = 0
        var launches = 0
        fun actions() = VirtualDisplayTakeover(session, { "run" }, { cancellations++ }, { launches++; true })
        val chat = async(start = CoroutineStart.UNDISPATCHED) { actions().act(expected, true) }
        val capsule = async(start = CoroutineStart.UNDISPATCHED) { actions().act(expected, true) }
        release.complete(Unit)
        operation.await()
        assertTrue(chat.await())
        assertFalse(capsule.await())
        assertEquals(1, cancellations)
        assertEquals(1, launches)
        assertEquals(1, fake.closes)
    }
    @Test fun emptyDisplaySkipsCaptureAndLateExecutionBindingDoesNotTransferOwnership() = runTest {
        var execution: String? = null
        val fake = Fake()
        val session = VirtualDisplaySession(fake, scope = backgroundScope, executionId = { execution })
        session.use("run") { }
        val generation = session.state.value.generation
        assertNull(session.preview(generation))
        assertEquals(0, fake.captures)
        execution = "first"
        session.use("run") { session.launched("test.app") }
        execution = "other"
        session.use("run") { }
        assertEquals("first", session.state.value.executionId)
        assertNotNull(session.preview(generation))
        session.stop("run")
    }

    @Test fun transientPreviewOutageRetainsImageAndRecoversWithoutReopening() = runTest {
        var calls = 0; var failures = 0; var shown: CaptureFrame? = null
        val first = CaptureFrame(byteArrayOf(1), 64, 64, false)
        val next = CaptureFrame(byteArrayOf(2), 64, 64, false)
        val preview = VirtualDisplayPreview(backgroundScope, {
            when (++calls) {
                1 -> first
                in 2..4 -> throw VirtualDisplayFailure("FRAME_UNAVAILABLE", connectionUsable = true)
                else -> next
            }
        }, { shown = it }, { failures++ })
        preview.update(3, true, true); advanceTimeBy(1700); runCurrent()
        assertEquals(1, failures); assertSame(first, shown)
        advanceTimeBy(1200); runCurrent(); assertSame(next, shown)
        preview.close()
    }

    @Test fun manualReconnectRestartsStoppedPreviewOnlyWhileVisible() = runTest {
        var calls = 0
        val preview = VirtualDisplayPreview(backgroundScope, {
            calls++; throw VirtualDisplayFailure("CHANNEL_LOST")
        }, {})
        preview.update(5, true, true); runCurrent()
        preview.reconnect(); runCurrent(); assertEquals(2, calls)
        preview.update(5, false, true); preview.reconnect(); runCurrent()
        assertEquals(2, calls); preview.close()
    }
}
