package io.github.bytejuno.thetacore.screen

import android.content.Context
import io.github.bytejuno.thetacore.root.*
import io.github.bytejuno.thetacore.screen.virtualdisplay.*
import io.github.bytejuno.thetacore.sdk.*
import kotlinx.coroutines.*
import kotlinx.coroutines.test.*
import kotlinx.serialization.json.*
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
class RootMainScreenClientTest {

    private class FakeConnection(
        private val onExchange: suspend (VirtualDisplayCommand, VirtualDisplaySize?) -> JsonObject,
        private val closeGate: CompletableDeferred<Unit>? = null,
    ) : VirtualDisplayConnection {
        var stopped = false
        var closed = false
        override suspend fun exchange(command: VirtualDisplayCommand, size: VirtualDisplaySize?): JsonObject {
            VirtualDisplayProtocol.validate(command, size)
            return onExchange(command, size)
        }
        override fun requestStop() { stopped = true }
        override suspend fun close() {
            stopped = true
            closeGate?.await()
            closed = true
        }
    }

    private class FakeTransport(
        private val factory: suspend () -> VirtualDisplayConnection,
    ) : VirtualDisplayTransport {
        override var ready = true
        var opens = 0
        override suspend fun open(): VirtualDisplayConnection {
            opens++
            return factory()
        }
    }

    private class FinishedProcess(override val exitCode: Int = 0) : RootProcess {
        override val rootConfirmed = true
        override val commandStarted = true
        override val actualExit = true
        override val outcome = RootOutcome.COMPLETED
        override val outputTruncated = false
        override fun requestStop() = Unit
        override fun output() = "" to ""
        override fun close() = Unit
    }

    @Test fun protocolValidatesInitMainAndAmStartOmitsDisplayZero() {
        val initNoDpi = VirtualDisplayCommand("init_main", buildJsonObject { put("width", 1080); put("height", 2400) })
        assertFalse(initNoDpi.writes)
        val encoded = VirtualDisplayProtocol.encode(initNoDpi)
        assertEquals(initNoDpi.args, VirtualDisplayProtocol.decode(encoded).args)

        val initWithDpi = VirtualDisplayCommand("init_main", buildJsonObject { put("width", 1440); put("height", 3200); put("dpi", 480) })
        assertEquals(initWithDpi.args, VirtualDisplayProtocol.decode(VirtualDisplayProtocol.encode(initWithDpi)).args)

        assertThrows(IllegalArgumentException::class.java) {
            VirtualDisplayProtocol.encode(VirtualDisplayCommand("init_main", buildJsonObject { put("width", 10); put("height", 2400) }))
        }
        assertThrows(IllegalArgumentException::class.java) {
            VirtualDisplayProtocol.encode(VirtualDisplayCommand("init_main", buildJsonObject { put("width", 1080); put("height", 2400); put("extra", 1) }))
        }

        assertEquals(
            listOf("/system/bin/am", "start", "-W", "-n", "com.example/.Main"),
            buildAmStartCommand("com.example/.Main", 0),
        )
        assertEquals(
            listOf("/system/bin/am", "start", "-W", "--display", "7", "-n", "com.example/.Main"),
            buildAmStartCommand("com.example/.Main", 7),
        )
    }

    @Test fun persistentClientReusesConnectionHandlesRotationAndClosesOnIdle() = runTest {
        val commands = mutableListOf<Pair<String, JsonObject>>()
        var connection: FakeConnection? = null
        val transport = FakeTransport {
            FakeConnection({ cmd, _ ->
                commands += cmd.operation to cmd.args
                buildJsonObject {
                    put("ok", true)
                    if (cmd.operation in setOf("init_main", "ping")) put("displayId", 0)
                }
            }).also { connection = it }
        }
        val client = RootMainScreenClient(
            transport = transport,
            resolveLaunchComponent = { if (it == "com.example.app") "com.example.app/.Main" else null },
            actionSentText = { "sent" },
            appMissingText = { "missing" },
            actionUnknownText = { "unknown" },
            scope = backgroundScope,
            idleMs = 1_000L,
        )

        // First tap opens connection once and clamps edge coordinates safely.
        val tap1 = client.tryExecute(ScreenAction("screen_tap_element", buildJsonObject { put("x", 1085); put("y", 2405) }, displayWidth = 1080, displayHeight = 2400))
        assertTrue(tap1 is RootMainInputOutcome.Handled)
        assertEquals(ToolEffect.APPLIED, (tap1 as RootMainInputOutcome.Handled).reply.result.effect)
        assertEquals(1, transport.opens)
        assertEquals(listOf("init_main", "tap"), commands.map { it.first })
        assertEquals(1079, commands[1].second["x"]!!.jsonPrimitive.int)
        assertEquals(2399, commands[1].second["y"]!!.jsonPrimitive.int)

        // Subsequent key reuses the same connection after a non-write ping probe.
        val key = client.tryExecute(ScreenAction("screen_key", buildJsonObject { put("key", "back") }, displayWidth = 1080, displayHeight = 2400))
        assertEquals(ToolEffect.APPLIED, (key as RootMainInputOutcome.Handled).reply.result.effect)
        assertEquals(1, transport.opens)
        assertEquals(listOf("init_main", "tap", "ping", "key"), commands.map { it.first })

        // Rotation updates bounds via idempotent init_main without reopening transport.
        val rotatedTap = client.tryExecute(ScreenAction("screen_tap", buildJsonObject { put("x", 2000); put("y", 500) }, displayWidth = 2400, displayHeight = 1080))
        assertEquals(ToolEffect.APPLIED, (rotatedTap as RootMainInputOutcome.Handled).reply.result.effect)
        assertEquals(1, transport.opens)
        assertEquals(listOf("init_main", "tap", "ping", "key", "init_main", "tap"), commands.map { it.first })
        assertEquals(2000, commands.last().second["x"]!!.jsonPrimitive.int)

        // App launch + empty replace/submit flow over the same UID 0 daemon; non-empty text falls back to ScreenClipboardMain.
        val launch = client.tryExecute(ScreenAction("app_launch", buildJsonObject { put("packageName", "com.example.app") }, displayWidth = 2400, displayHeight = 1080))
        assertEquals(ToolEffect.APPLIED, (launch as RootMainInputOutcome.Handled).reply.result.effect)
        val clearInput = client.tryExecute(ScreenAction("screen_input_text", buildJsonObject { put("text", ""); put("mode", "replace"); put("submit", true) }, displayWidth = 2400, displayHeight = 1080))
        val clearResult = (clearInput as RootMainInputOutcome.Handled).reply.result
        assertEquals(ToolEffect.APPLIED, clearResult.effect)
        assertTrue(clearResult.structured!!.jsonObject["submitted"]!!.jsonPrimitive.boolean)
        val noopAppend = client.tryExecute(ScreenAction("screen_input_text", buildJsonObject { put("text", ""); put("mode", "append"); put("submit", false) }, displayWidth = 2400, displayHeight = 1080))
        assertEquals(ToolEffect.NONE, (noopAppend as RootMainInputOutcome.Handled).reply.result.effect)
        val nonEmptyText = client.tryExecute(ScreenAction("screen_input_text", buildJsonObject { put("text", "中文"); put("submit", true) }, displayWidth = 2400, displayHeight = 1080))
        assertSame(RootMainInputOutcome.FallbackToShell, nonEmptyText)
        assertEquals(1, transport.opens)

        // Idle timeout closes the daemon cleanly.
        advanceTimeBy(1_001L)
        runCurrent()
        assertTrue(connection!!.closed)
    }

    @Test fun deadIdleDaemonDetectedOnPingReconnectsWithoutFalseUnknown() = runTest {
        var firstDead = false
        val connections = mutableListOf<FakeConnection>()
        val transport = FakeTransport {
            val idx = connections.size
            FakeConnection({ cmd, _ ->
                if (idx == 0 && firstDead) throw VirtualDisplayFailure("CHANNEL_LOST", mayHaveExecuted = cmd.writes)
                buildJsonObject {
                    put("ok", true)
                    if (cmd.operation in setOf("init_main", "ping")) put("displayId", 0)
                }
            }).also { connections += it }
        }
        val client = RootMainScreenClient(
            transport = transport,
            resolveLaunchComponent = { null },
            actionSentText = { "sent" },
            appMissingText = { "missing" },
            actionUnknownText = { "unknown" },
            scope = backgroundScope,
        )

        val tap1 = client.tryExecute(ScreenAction("screen_tap", buildJsonObject { put("x", 10); put("y", 20) }))
        assertEquals(ToolEffect.APPLIED, (tap1 as RootMainInputOutcome.Handled).reply.result.effect)
        assertEquals(1, transport.opens)

        // Simulate daemon killed by LMK or 90s watchdog between actions.
        firstDead = true
        val tap2 = client.tryExecute(ScreenAction("screen_tap", buildJsonObject { put("x", 30); put("y", 40) }))
        assertEquals(ToolEffect.APPLIED, (tap2 as RootMainInputOutcome.Handled).reply.result.effect)
        assertEquals(2, transport.opens)
        assertTrue(connections[0].closed)
        assertFalse(connections[1].closed)
        client.close()
    }

    @Test fun unsupportedDaemonCachesFallbackToShellAndMidWriteLossNeverFallsBack() = runTest {
        val context = RuntimeEnvironment.getApplication() as Context
        val shellCommands = mutableListOf<String>()

        // Case 1: ROM reports UNSUPPORTED_INPUT_SIGNATURE during init_main -> falls back to RootBridge and caches unsupported.
        val unsupportedTransport = FakeTransport {
            FakeConnection({ cmd, _ ->
                if (cmd.operation == "init_main") {
                    buildJsonObject { put("ok", false); put("started", false); put("code", "UNSUPPORTED_INPUT_SIGNATURE") }
                } else error("Should not send $cmd after init_main failure")
            })
        }
        val unsupportedClient = RootMainScreenClient(
            transport = unsupportedTransport,
            resolveLaunchComponent = { null },
            actionSentText = { "sent" },
            appMissingText = { "missing" },
            actionUnknownText = { "unknown" },
            scope = backgroundScope,
        )
        val backend1 = RootScreenBackend(
            context = context,
            bridge = RootBridge(RootBackend { cmd -> shellCommands += cmd; FinishedProcess() }),
            authorized = { true },
            persistentInput = unsupportedClient,
        )
        assertEquals(ToolEffect.APPLIED, backend1.execute(ScreenAction("screen_tap", buildJsonObject { put("x", 10); put("y", 20) })).result.effect)
        assertEquals(ToolEffect.APPLIED, backend1.execute(ScreenAction("screen_tap", buildJsonObject { put("x", 30); put("y", 40) })).result.effect)
        assertEquals(1, unsupportedTransport.opens)
        assertEquals(listOf("input tap 10 20", "input tap 30 40"), shellCommands)

        // Case 2: Mid-write CHANNEL_LOST returns ToolEffect.UNKNOWN and NEVER replays via RootBridge shell!
        shellCommands.clear()
        val flakyTransport = FakeTransport {
            FakeConnection({ cmd, _ ->
                if (cmd.operation == "init_main") buildJsonObject { put("ok", true); put("displayId", 0) }
                else throw VirtualDisplayFailure("CHANNEL_LOST", mayHaveExecuted = true)
            })
        }
        val flakyClient = RootMainScreenClient(
            transport = flakyTransport,
            resolveLaunchComponent = { null },
            actionSentText = { "sent" },
            appMissingText = { "missing" },
            actionUnknownText = { "unknown" },
            scope = backgroundScope,
        )
        val backend2 = RootScreenBackend(
            context = context,
            bridge = RootBridge(RootBackend { cmd -> shellCommands += cmd; FinishedProcess() }),
            authorized = { true },
            persistentInput = flakyClient,
        )
        val lost = backend2.execute(ScreenAction("screen_tap", buildJsonObject { put("x", 50); put("y", 60) }))
        assertTrue(lost.result.isError)
        assertFalse(lost.unavailableBeforeStart)
        assertEquals(ToolEffect.UNKNOWN, lost.result.effect)
        assertTrue(shellCommands.isEmpty())

        // Case 3: First-event rejection on tap (started=false, UNSUPPORTED_INPUT_SIGNATURE) caches fallback to shell.
        shellCommands.clear()
        val firstEventRejectedTransport = FakeTransport {
            FakeConnection({ cmd, _ ->
                if (cmd.operation == "init_main") buildJsonObject { put("ok", true); put("displayId", 0) }
                else buildJsonObject { put("ok", false); put("started", false); put("code", "UNSUPPORTED_INPUT_SIGNATURE") }
            })
        }
        val firstEventClient = RootMainScreenClient(
            transport = firstEventRejectedTransport,
            resolveLaunchComponent = { null },
            actionSentText = { "sent" },
            appMissingText = { "missing" },
            actionUnknownText = { "unknown" },
            scope = backgroundScope,
        )
        val backend3 = RootScreenBackend(
            context = context,
            bridge = RootBridge(RootBackend { cmd -> shellCommands += cmd; FinishedProcess() }),
            authorized = { true },
            persistentInput = firstEventClient,
        )
        assertEquals(ToolEffect.APPLIED, backend3.execute(ScreenAction("screen_tap", buildJsonObject { put("x", 7); put("y", 8) })).result.effect)
        assertEquals(ToolEffect.APPLIED, backend3.execute(ScreenAction("screen_tap", buildJsonObject { put("x", 9); put("y", 10) })).result.effect)
        assertEquals(1, firstEventRejectedTransport.opens)
        assertEquals(listOf("input tap 7 8", "input tap 9 10"), shellCommands)
    }

    @Test fun firstEventGuardDistinguishesPreStartRejectionFromMidGestureFailure() {
        val directSec = assertThrows(VirtualDisplayFailure::class.java) {
            injectWithFirstEventGuard(isFirst = true) { throw SecurityException("denied") }
        }
        assertEquals("UNSUPPORTED_INPUT_SIGNATURE", directSec.code)
        assertFalse(directSec.mayHaveExecuted)

        val wrappedSec = assertThrows(VirtualDisplayFailure::class.java) {
            injectWithFirstEventGuard(isFirst = true) {
                throw java.lang.reflect.InvocationTargetException(SecurityException("miui blocked"))
            }
        }
        assertEquals("UNSUPPORTED_INPUT_SIGNATURE", wrappedSec.code)
        assertFalse(wrappedSec.mayHaveExecuted)

        val returnedFalse = assertThrows(VirtualDisplayFailure::class.java) {
            injectWithFirstEventGuard(isFirst = true) { false }
        }
        assertEquals("UNSUPPORTED_INPUT_SIGNATURE", returnedFalse.code)
        assertFalse(returnedFalse.mayHaveExecuted)

        // Once ACTION_DOWN has been accepted (isFirst=false), subsequent errors must NOT claim mayHaveExecuted=false.
        assertThrows(SecurityException::class.java) {
            injectWithFirstEventGuard(isFirst = false) { throw SecurityException("mid-gesture") }
        }
        assertThrows(IllegalStateException::class.java) {
            injectWithFirstEventGuard(isFirst = false) { false }
        }
    }

    @Test fun readActionsBypassPersistentInputAndCancellationJoinsClose() = runTest {
        val context = RuntimeEnvironment.getApplication() as Context
        val entered = CompletableDeferred<Unit>()
        val closeGate = CompletableDeferred<Unit>()
        var conn: FakeConnection? = null
        val transport = FakeTransport {
            FakeConnection({ cmd, _ ->
                if (cmd.operation == "init_main") buildJsonObject { put("ok", true); put("displayId", 0) }
                else { entered.complete(Unit); awaitCancellation() }
            }, closeGate).also { conn = it }
        }
        val client = RootMainScreenClient(
            transport = transport,
            resolveLaunchComponent = { null },
            actionSentText = { "sent" },
            appMissingText = { "missing" },
            actionUnknownText = { "unknown" },
            scope = backgroundScope,
        )
        val backend = RootScreenBackend(
            context = context,
            bridge = RootBridge(RootBackend { FinishedProcess(137) }),
            authorized = { true },
            persistentInput = client,
        )

        // Read action (screen_ui_tree) never touches persistent input transport.
        backend.execute(ScreenAction("screen_ui_tree", buildJsonObject {}))
        assertEquals(0, transport.opens)

        // Cancellation mid-write stops and joins daemon close before finishing.
        val job = launch { client.tryExecute(ScreenAction("screen_tap", buildJsonObject { put("x", 5); put("y", 6) })) }
        entered.await()
        job.cancel()
        runCurrent()
        val active = requireNotNull(conn)
        assertTrue(active.stopped)
        assertFalse(job.isCompleted)
        closeGate.complete(Unit)
        job.join()
        assertTrue(active.closed)
    }
}
