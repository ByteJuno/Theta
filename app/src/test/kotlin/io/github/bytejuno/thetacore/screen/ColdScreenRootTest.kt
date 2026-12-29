package io.github.bytejuno.thetacore.screen

import io.github.bytejuno.thetacore.root.RootIdentityCheck
import io.github.bytejuno.thetacore.root.ScreenRootConfirmation
import io.github.bytejuno.thetacore.sdk.*
import java.io.*
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.*
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class ColdScreenRootTest {
    @get:Rule val temporary = TemporaryFolder()
    private val env = ToolEnv("run", "session", "call", false, { _, _ -> })
    private class Backend(val name: String, override var ready: Boolean) : ScreenControlBackend {
        val calls = mutableListOf<String>()
        override suspend fun execute(action: ScreenAction): ScreenReply {
            calls += action.name
            return ScreenReply(ToolResult(name))
        }
    }

    @Test fun coldCaptureAndWriteRequirePriorConfirmationAndLiveUidBeforeRouting() = runBlocking {
        val directory = temporary.root
        val calls = AtomicInteger()
        var uidConfirmed = false
        val cold = ScreenRootConfirmation { calls.incrementAndGet(); uidConfirmed }
        val root = Backend("root", false)
        val access = Backend("access", true)
        var permitted = true
        val controller = ScreenController(root, access, { "missing" }) {
            cold.confirm(directory, { root.ready }, { root.ready = true }, { permitted })
        }
        val captureTool = ScreenTool("screen_capture", controller)
        val tapTool = ScreenTool("screen_tap", controller)
        val emptyArgs = buildJsonObject {}
        val tapArgs = buildJsonObject { put("x", 10); put("y", 20) }

        // Read-only capture uses ready Accessibility directly without triggering cold su check.
        assertEquals("access", captureTool.call(emptyArgs, env).text)
        assertEquals(0, calls.get())
        // A different runtime made the explicit observation, before the simulated restart.
        ScreenRootConfirmation { error("unexpected check") }.record(directory, true)
        assertEquals("screen_capture", captureTool.spec.name)
        assertFalse(root.ready)
        assertEquals(0, calls.get())
        // Write action respects denial before live UID check.
        permitted = false
        assertEquals("access", tapTool.call(tapArgs, env).text)
        assertEquals(0, calls.get())
        permitted = true
        assertEquals("access", tapTool.call(tapArgs, env).text)
        assertEquals(1, calls.get())
        // When Accessibility is unavailable, capture falls back to cold Root check.
        access.ready = false
        assertTrue(captureTool.call(emptyArgs, env).isError)
        assertEquals(2, calls.get())
        uidConfirmed = true
        assertEquals("root", captureTool.call(emptyArgs, env).text)
        assertEquals("root", captureTool.call(emptyArgs, env).text)
        assertEquals(3, calls.get())
        assertEquals(listOf("screen_capture", "screen_capture"), root.calls)
    }

    @Test fun concurrentColdCallsShareOneIdentityResult() = runBlocking {
        val entered = CompletableDeferred<Unit>()
        val finish = CompletableDeferred<Boolean>()
        val permitted = CompletableDeferred<Unit>()
        val count = AtomicInteger()
        val ready = AtomicBoolean()
        val cold = ScreenRootConfirmation { count.incrementAndGet(); entered.complete(Unit); finish.await() }
        cold.record(temporary.root, true)
        val first = async { cold.confirm(temporary.root, ready::get, { ready.set(true) }, { true }) }
        entered.await()
        val second = async { cold.confirm(temporary.root, ready::get, { ready.set(true) }, { permitted.complete(Unit); true }) }
        permitted.await()
        finish.complete(true)
        assertTrue(first.await())
        assertTrue(second.await())
        assertEquals(1, count.get())
    }

    @Test fun coldRecheckHonorsHostRootApprovalInBothModes() = runBlocking {
        val gate = ScreenRootConfirmation { error("denial must prevent the identity check") }
        gate.record(temporary.root, true)
        for (unattended in listOf(false, true)) {
            val requests = mutableListOf<ToolRisk>()
            val caller = ToolEnv("run", "session", "call", unattended, { _, _ -> }, { _, risk ->
                requests.add(risk)
                false
            })
            assertFalse(gate.confirm(temporary.root, { false }, { error("unexpected confirmation") }) {
                caller.approveRootRecheck("Confirm root")
            })
            assertEquals(listOf(ToolRisk.ROOT), requests)
        }
    }

    private class Client(@Volatile var running: Boolean, val code: Int) : Process() {
        val killRequested = CompletableDeferred<Unit>()
        override fun isAlive() = running
        override fun exitValue(): Int { check(!running); return code }
        override fun destroy() { killRequested.complete(Unit) }
        override fun destroyForcibly(): Process { destroy(); return this }
        override fun waitFor() = error("must not block waiting for a receipt")
        override fun getOutputStream() = error("stdin is redirected")
        override fun getInputStream() = error("stdout is redirected")
        override fun getErrorStream() = error("stderr is redirected")
    }

    @Test fun noReceiptMissingSuNonRootAndMalformedOutputFailClosedThenRetry() = runBlocking {
        var code = 1
        var output = ""
        var missing = true
        val check = RootIdentityCheck { file ->
            if (missing) throw IOException("no su")
            file.writeText(output)
            Client(false, code)
        }
        assertFalse(check.check(temporary.root))
        missing = false
        assertFalse(check.check(temporary.root))
        code = 0
        for (bad in listOf("", "2000\n", "0\nextra")) {
            output = bad
            assertFalse(check.check(temporary.root))
        }
        output = "0\n"
        assertTrue(check.check(temporary.root))
        assertTrue(temporary.root.listFiles()!!.isEmpty())
    }

    @Test fun realClientCanExitWithoutReceiptThenReturnUidOnNextCall() = runBlocking {
        val windows = System.getProperty("os.name").startsWith("Windows")
        var deny = true
        val check = RootIdentityCheck { file ->
            val command = if (windows) listOf("cmd.exe", "/d", "/c", if (deny) "exit 1" else "echo 0")
                else listOf("/bin/sh", "-c", if (deny) "exit 1" else "echo 0")
            ProcessBuilder(command).redirectOutput(file).redirectErrorStream(true).start()
        }
        assertFalse(check.check(temporary.root))
        deny = false
        assertTrue(check.check(temporary.root))
        assertTrue(temporary.root.listFiles()!!.isEmpty())
    }

    @Test fun timeoutAndCancellationRetainRetiringClientAndCleanScratch() = runBlocking {
        var client = Client(true, 0)
        var starts = 0
        val started = CompletableDeferred<Unit>()
        val check = RootIdentityCheck(75) { starts++; client }
        val timed = async { check.check(temporary.root) }
        try {
            withTimeout(2_000) { client.killRequested.await() }
            assertFalse(timed.isCompleted)
        } finally {
            client.running = false
        }
        assertFalse(withTimeout(2_000) { timed.await() })
        assertEquals(1, starts)
        assertFalse(check.check(temporary.root))
        assertEquals(2, starts)
        client = Client(true, 0)
        val pending = RootIdentityCheck { started.complete(Unit); client }
        val job = launch { pending.check(temporary.root) }
        started.await()
        job.cancel()
        try {
            withTimeout(2_000) { client.killRequested.await() }
            assertFalse(job.isCompleted)
        } finally {
            client.running = false
        }
        withTimeout(2_000) { job.join() }
        assertTrue(temporary.root.listFiles()!!.isEmpty())
    }
}
