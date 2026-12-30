package io.github.bytejuno.thetacore.browser

import io.github.bytejuno.thetacore.sdk.*
import kotlinx.coroutines.*
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.*
import org.junit.Assert.*
import org.junit.Test

class BrowserControlsTest {
    private val backend = SharedBrowserAndBridgesTest.FakeBrowserBackend()
    private val controller = SharedBrowserController(backend)
    private val tool = browserBuiltInTools(controller).single { it.id == "browser_act" }
    private suspend fun call(json: String, unattended: Boolean = false) = tool.call(
        Json.parseToJsonElement(json).jsonObject,
        ToolEnv(runId = "run", sessionId = "session", callId = "call", unattended = unattended,
            onProgress = { _, _ -> }, onApproval = { _, _ -> true }),
    )

    @Test fun controlsReachSharedBridgeWithoutChangingExistingActions() = runBlocking {
        for (key in listOf("value", "label", "index")) {
            val option = if (key == "index") "0" else "\"City\""
            assertFalse(call("""{"action":"select_option","elementIndex":0,"$key":$option}""").isError)
            val action = backend.actions.last() as ControlAction
            assertEquals(key, action.option)
            assertTrue(controlScript(action).contains("data-theta-idx"))
        }
        assertFalse(call("""{"action":"set_checked","selector":"#choice","checked":false}""").isError)
        assertEquals(JsonPrimitive(false), (backend.actions.last() as ControlAction).desired)
        assertFalse(call("""{"action":"wait_for_selector","selector":"#ready","timeoutMs":350}""").isError)
        assertEquals(350, (backend.actions.last() as ControlAction).timeout)
        assertFalse(call("""{"action":"wait","amount":10}""").isError)
        assertEquals(10, backend.actions.last().amount)
    }

    @Test fun invalidArgumentsNeverActOnThePage() = runBlocking {
        listOf(
            """{"action":"select_option","selector":"select","index":-1}""",
            """{"action":"select_option","selector":"select","label":"x","value":"y"}""",
            """{"action":"select_option","selector":"select"}""",
            """{"action":"set_checked","selector":"input","checked":"true"}""",
            """{"action":"set_checked","elementIndex":5,"selector":"input","checked":true}""",
            """{"action":"set_checked","checked":true}""",
            """{"action":"wait_for_selector","selector":" ","timeoutMs":100}""",
            """{"action":"wait_for_selector","selector":"input","timeoutMs":30000}""",
            """{"action":"handle_dialog","accept":true}""",
            """{"action":"handle_dialog","dialogId":1,"accept":true,"text":"sample"}""",
        ).forEach { assertTrue(it, call(it).isError) }
        assertTrue(call("""{"action":"handle_dialog","dialogId":1,"accept":true}""", true).isError)
        assertTrue(backend.actions.isEmpty())
    }

    @Test fun selectorPollingStopsAtSuccessTimeoutInvalidSelectorOrCancellation() = runTest {
        val req = ControlAction(browserAction("wait_for_selector") { selector = "#late" }, timeout = 500)
        var polls = 0
        applyControl(req) { if (++polls == 3) "ok" else "not_found" }
        assertEquals(3, polls)
        assertTrue(runCatching { applyControl(req) { "not_found" } }.exceptionOrNull()!!.message!!.contains("selector_timeout"))
        var failures = 0
        assertTrue(runCatching { applyControl(req) { failures++; "invalid_selector" } }.isFailure)
        assertEquals(1, failures)
        val entered = CompletableDeferred<Unit>()
        val job = launch { applyControl(req) { entered.complete(Unit); awaitCancellation() } }
        entered.await()
        job.cancelAndJoin()
        assertTrue(job.isCancelled)
    }

    @Test fun conditionWaitUsesReadOnlyEffectAndRejectsAmbiguousTargets() = runBlocking {
        for (args in listOf(
            """{"action":"wait_for","selector":"#next","state":"enabled"}""",
            """{"action":"wait_for","role":"button","name":"保存","stableMs":200}""",
            """{"action":"wait_for","text":"Loading","state":"hidden"}""",
            """{"action":"wait_for","urlContains":"/done"}""",
            """{"action":"wait_for","name":"继续","state":"present"}"""
        )) {
            val result = call(args)
            assertFalse(result.isError)
            assertEquals(ToolEffect.NONE, result.effect)
            val request = backend.actions.last() as ControlAction
            assertNotNull(request.condition)
            assertEquals(6000, request.timeout)
        }
        val before = backend.actions.size
        for (args in listOf(
            """{"action":"wait_for"}""", """{"action":"wait_for","text":"  "}""",
            """{"action":"wait_for","role":"button","selector":"#target"}""",
            """{"action":"wait_for","name":"submit","urlContains":"app"}""",
            """{"action":"wait_for","name":"go","timeoutMs":"1000"}""",
            """{"action":"wait_for","text":"go","stableMs":200,"timeoutMs":200}""",
            """{"action":"wait_for","text":"go","stableMs":3001}""",
            """{"action":"wait_for","text":"go","state":"enabled"}""",
            """{"action":"wait_for","selector":"input","state":"checked"}""",
            """{"action":"wait_for","text":"go","elementIndex":0}""",
            """{"action":"wait_for","selector":true}"""
        )) {
            val result = call(args)
            assertTrue(args, result.isError)
            assertEquals(ToolEffect.NONE, result.effect)
        }
        assertEquals(before, backend.actions.size)
    }

    @Test fun waitNeedsContinuousMatchesAndReturnsOnlyAfterTheStableInterval() = runTest {
        val args = Json.parseToJsonElement(
            """{"action":"wait_for","role":"button","state":"enabled","timeoutMs":1000,"stableMs":250}"""
        ).jsonObject
        val request = structuredAction(browserAction("wait_for"), args) as ControlAction
        var count = 0
        applyControl(request, nowMs = { testScheduler.currentTime }) {
            if (++count == 2) "not_found" else "ok"
        }
        assertEquals(550L, testScheduler.currentTime)
        assertEquals(5, count)
        val failure = runCatching {
            applyControl(request, nowMs = { testScheduler.currentTime }) { "not_found" }
        }.exceptionOrNull()
        assertTrue(failure?.message.orEmpty().contains("condition_timeout"))
        assertEquals(1550L, testScheduler.currentTime)
        val pending = launch { applyControl(request) { awaitCancellation() } }
        yield()
        pending.cancelAndJoin()
        assertTrue(pending.isCancelled)
    }

    @Test fun conditionArgumentsAreQuotedAndNotInsertedAsExpressions() {
        val literal = "保存 \"明天\" \\ 文字\n第二行"
        val args = buildJsonObject { put("name", literal) }
        val script = BrowserCondition.parse(args).script()
        assertTrue(script.contains(JsonPrimitive(literal).toString()))
        assertFalse(script.contains(literal))
    }

    @Test fun modalResolutionIsBoundToDialogIdAndUserConsent() {
        val dialogs = BrowserDialogs()
        val replies = mutableListOf<Pair<Boolean, String>>()
        fun open(kind: BrowserDialogKind) = dialogs.open(kind, "https://example.com:444/path?q=a", "message", "initial") { ok, value ->
            replies += ok to value
        }
        val first = open(BrowserDialogKind.ALERT)
        assertEquals("example.com:444", dialogs.current!!.site)
        val second = open(BrowserDialogKind.CONFIRM)
        assertEquals(listOf(false to ""), replies)
        assertFalse(dialogs.respond(first, true, user = true))
        assertFalse(dialogs.respond(second, true))
        assertTrue(dialogs.respond(second, true, user = true))
        val prompt = open(BrowserDialogKind.PROMPT)
        assertFalse(dialogs.respond(prompt, true, "auto"))
        assertTrue(dialogs.respond(prompt, true, "chosen", user = true))
        assertFalse(dialogs.respond(prompt, false))
        assertTrue(dialogs.respond(open(BrowserDialogKind.ALERT), true))
        open(BrowserDialogKind.PROMPT)
        dialogs.cancel()
        dialogs.cancel()
        assertEquals(listOf(false to "", true to "", true to "chosen", true to "", false to ""), replies)
        assertNull(dialogs.current)
    }
}
