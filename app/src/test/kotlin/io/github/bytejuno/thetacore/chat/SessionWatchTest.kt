package io.github.bytejuno.thetacore.chat

import androidx.sqlite.driver.bundled.BundledSQLiteDriver
import io.github.bytejuno.thetacore.plugin.AndroidAgentStore
import io.github.bytejuno.thetacore.plugin.HostToolBridgeRoot
import io.github.bytejuno.thetacore.plugin.PluginExecutionBudget
import io.github.bytejuno.thetacore.sdk.Tool
import io.github.bytejuno.thetacore.sdk.ToolEffect
import io.github.bytejuno.thetacore.sdk.ToolEnv
import io.github.bytejuno.thetacore.sdk.ToolResult
import io.github.bytejuno.thetacore.sdk.ToolRisk
import io.github.bytejuno.thetacore.sdk.ToolSpec
import io.github.bytejuno.thetacore.web.WebHttp
import java.nio.file.Files
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SessionWatchTest {
    private class FakeScheduler : SessionWakeupScheduler {
        val scheduled = CopyOnWriteArrayList<SessionWakeupWatch>()
        val cancelled = CopyOnWriteArrayList<String>()
        override suspend fun schedule(watch: SessionWakeupWatch) {
            scheduled += watch
        }
        override suspend fun cancel(watchId: String) {
            cancelled += watchId
        }
    }

    private class RecordingPresence : ChatTaskPresence {
        val updates = CopyOnWriteArrayList<Pair<String, ChatTaskProgress>>()
        val finishes = CopyOnWriteArrayList<Pair<String, ChatTaskProgress?>>()
        override suspend fun update(executionId: String, progress: ChatTaskProgress) {
            updates += executionId to progress
        }
        override suspend fun finish(executionId: String, waiting: ChatTaskProgress?) {
            finishes += executionId to waiting
        }
    }

    private suspend fun await(predicate: () -> Boolean) = withTimeout(5_000) {
        while (!predicate()) delay(15)
    }

    private fun testEnv(
        runId: String = "r1",
        sessionId: String = "s1",
        unattended: Boolean = false,
        onApproval: suspend (String, ToolRisk) -> Boolean = { _, _ -> true },
    ) = ToolEnv(
        runId = runId,
        sessionId = sessionId,
        callId = "call1",
        unattended = unattended,
        onProgress = { _, _ -> },
        onApproval = onApproval,
    )

    private fun dummyTool(
        toolId: String,
        risk: ToolRisk,
        schema: JsonObject = buildJsonObject {
            put("type", "object")
            put("additionalProperties", false)
            putJsonObject("properties") {
                putJsonObject("pr") { put("type", "integer") }
            }
            put("required", kotlinx.serialization.json.buildJsonArray { add(kotlinx.serialization.json.JsonPrimitive("pr")) })
        },
    ): Tool = object : Tool {
        override val id = toolId
        override val spec = ToolSpec(toolId, "Test tool $toolId", schema, risk = risk)
        override suspend fun call(args: JsonObject, env: ToolEnv) = ToolResult("status: in_progress", effect = ToolEffect.NONE)
    }

    @Test
    fun changedWatchPollsSilentlyUntilOutputChangesThenWakesWithTail() = runBlocking {
        val dir = Files.createTempDirectory("watch-changed").toFile()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val presence = RecordingPresence()
        val delivered = CopyOnWriteArrayList<SessionWakeupEvent>()
        val probeCount = AtomicInteger()
        val outputs = listOf("status: pending", "status: pending", "status: pending", "status: success\nAll green!")
        try {
            val coordinator = SessionWakeupCoordinator(
                store = SessionWakeupStore(dir),
                scheduler = FakeScheduler(),
                scope = scope,
                pollIntervalMs = { 50L },
                presence = presence,
                runToolProbe = { _, _, _ ->
                    val idx = probeCount.getAndIncrement().coerceAtMost(outputs.lastIndex)
                    WatchProbeResult(outputs[idx], isError = false)
                },
                wakeSession = { _, ev ->
                    // Real chat admission suspends on storage/model configuration.
                    delay(5)
                    delivered += ev
                    WakeDeliveryResult.DISPATCHED
                },
            )
            coordinator.initialize()
            val watch = coordinator.registerConditionWatch(
                sessionId = "s1",
                label = "PR #359 CI",
                prompt = "Merge PR #359 once green",
                intervalSeconds = 10,
                spec = SessionWatchSpec(
                    probeKind = WatchProbeKind.TOOL,
                    toolKey = "host/test_status",
                    toolArgsJson = "{}",
                    triggerMode = WatchTriggerMode.CHANGED,
                    baselineHash = canonicalWatchHash("status: pending"),
                    expiresAtMs = System.currentTimeMillis() + 60_000L,
                ),
            )
            assertTrue(presence.updates.any { it.second == ChatTaskProgress.BackgroundWait("PR #359 CI") })
            await { delivered.size == 1 }
            assertEquals(4, probeCount.get())
            assertEquals(4, delivered[0].checkCount)
            assertEquals(SessionWakeupKind.CONDITION_WATCH, delivered[0].kind)
            assertTrue(delivered[0].taskPayload().contains("CONDITION_WATCH"))
            assertTrue(delivered[0].taskPayload().contains("All green!"))
            assertTrue(coordinator.listWatches("s1").isEmpty())
            assertTrue(presence.finishes.any { it.first == "wakeup-watch:${watch.id}" })
        } finally {
            scope.cancel()
            dir.deleteRecursively()
        }
    }

    @Test
    fun transientErrorsRecoverAndThreeConsecutiveErrorsWake() = runBlocking {
        val dir = Files.createTempDirectory("watch-errors").toFile()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val delivered = CopyOnWriteArrayList<SessionWakeupEvent>()
        val probeCount = AtomicInteger()
        val results = listOf(
            WatchProbeResult("err-1", isError = true, errorMessage = "timeout"),
            WatchProbeResult("err-2", isError = true, errorMessage = "timeout"),
            WatchProbeResult("in_progress", isError = false),
            WatchProbeResult("err-3", isError = true, errorMessage = "502"),
            WatchProbeResult("err-4", isError = true, errorMessage = "502"),
            WatchProbeResult("err-5", isError = true, errorMessage = "502"),
        )
        try {
            val coordinator = SessionWakeupCoordinator(
                store = SessionWakeupStore(dir),
                scheduler = FakeScheduler(),
                scope = scope,
                pollIntervalMs = { 50L },
                runToolProbe = { _, _, _ ->
                    results[probeCount.getAndIncrement().coerceAtMost(results.lastIndex)]
                },
                wakeSession = { _, ev ->
                    delivered += ev
                    WakeDeliveryResult.DISPATCHED
                },
            )
            coordinator.initialize()
            coordinator.registerConditionWatch(
                sessionId = "s1",
                label = "Flaky CI",
                prompt = "Inspect probe errors",
                intervalSeconds = 10,
                spec = SessionWatchSpec(
                    probeKind = WatchProbeKind.TOOL,
                    toolKey = "host/status",
                    triggerMode = WatchTriggerMode.NOT_MATCHES,
                    matchRegex = "in_progress",
                    expiresAtMs = System.currentTimeMillis() + 60_000L,
                ),
            )
            await { delivered.size == 1 }
            assertEquals(6, probeCount.get())
            assertEquals(6, delivered[0].checkCount)
            assertTrue(delivered[0].triggerReason.orEmpty().contains("3 consecutive times"))
            assertTrue(coordinator.listWatches("s1").isEmpty())
        } finally {
            scope.cancel()
            dir.deleteRecursively()
        }
    }

    @Test
    fun manualTriggerNowProbesImmediatelyAndWakesSession() = runBlocking {
        val dir = Files.createTempDirectory("watch-manual").toFile()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val delivered = CopyOnWriteArrayList<SessionWakeupEvent>()
        try {
            val coordinator = SessionWakeupCoordinator(
                store = SessionWakeupStore(dir),
                scheduler = FakeScheduler(),
                scope = scope,
                runToolProbe = { _, _, _ -> WatchProbeResult("manual-snapshot", isError = false) },
                wakeSession = { _, ev ->
                    delivered += ev
                    WakeDeliveryResult.DISPATCHED
                },
            )
            coordinator.initialize()
            val watch = coordinator.registerConditionWatch(
                sessionId = "s1",
                label = "Manual check",
                prompt = "Check snapshot",
                intervalSeconds = 60,
                spec = SessionWatchSpec(
                    probeKind = WatchProbeKind.TOOL,
                    toolKey = "host/status",
                    triggerMode = WatchTriggerMode.NOT_MATCHES,
                    matchRegex = "manual",
                    expiresAtMs = System.currentTimeMillis() + 600_000L,
                ),
            )
            coordinator.triggerNow("s1", watch.id)
            await { delivered.size == 1 }
            assertTrue(delivered[0].taskPayload().contains("Manual check requested"))
            assertTrue(delivered[0].taskPayload().contains("manual-snapshot"))
            assertTrue(coordinator.listWatches("s1").isEmpty())
        } finally {
            scope.cancel()
            dir.deleteRecursively()
        }
    }

    @Test
    fun conditionEvaluatorHandlesNotMatchesAndFailFast429() {
        val spec = SessionWatchSpec(
            probeKind = WatchProbeKind.TOOL,
            toolKey = "host/pr_checks",
            triggerMode = WatchTriggerMode.NOT_MATCHES,
            matchRegex = "in_progress|queued|pending",
            alsoWakeOnRegex = "failure|cancelled|timed_out|429",
            ignoreCase = true,
            expiresAtMs = 999_999L,
        )
        // Still running -> stay silent (null)
        assertEquals(null, evaluateWatchCondition(spec, WatchProbeResult("build: in_progress\nsize: success", false)))
        // Fail-fast even while another check is still in_progress!
        val reason429 = evaluateWatchCondition(spec, WatchProbeResult("build: in_progress\nMaven Central HTTP 429", false))
        assertNotNull(reason429)
        assertTrue(reason429!!.contains("429"))
        // Fail-fast inspects errorMessage too
        val reasonErr = evaluateWatchCondition(spec, WatchProbeResult("", isError = true, errorMessage = "RATE_LIMITED 429"))
        assertNotNull(reasonErr)
        // All checks finished -> trigger immediately
        val reasonDone = evaluateWatchCondition(spec, WatchProbeResult("build: success\nsize: success", false))
        assertNotNull(reasonDone)
        assertTrue(reasonDone!!.contains("no longer matches"))

        val changedSpec = SessionWatchSpec(
            probeKind = WatchProbeKind.HTTP,
            url = "https://example.com/status",
            triggerMode = WatchTriggerMode.CHANGED,
            baselineHash = canonicalWatchHash("queued  build"),
            expiresAtMs = 999_999L,
        )
        assertEquals(null, evaluateWatchCondition(changedSpec, WatchProbeResult("queued build\n", false)))
        assertNotNull(evaluateWatchCondition(changedSpec, WatchProbeResult("completed build", false)))
    }

    @Test
    fun watchExpiresImmediatelyWhenDeadlinePasses() = runBlocking {
        val dir = Files.createTempDirectory("watch-timeout").toFile()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val delivered = CopyOnWriteArrayList<SessionWakeupEvent>()
        var clock = 10_000L
        try {
            val coordinator = SessionWakeupCoordinator(
                store = SessionWakeupStore(dir),
                scheduler = FakeScheduler(),
                scope = scope,
                now = { clock },
                runToolProbe = { _, _, _ -> WatchProbeResult("in_progress", false) },
                wakeSession = { _, ev ->
                    delivered += ev
                    WakeDeliveryResult.DISPATCHED
                },
            )
            coordinator.initialize()
            val watch = coordinator.registerConditionWatch(
                sessionId = "s1",
                label = "Short timeout",
                prompt = "Report timeout",
                intervalSeconds = 10,
                spec = SessionWatchSpec(
                    probeKind = WatchProbeKind.TOOL,
                    toolKey = "host/status",
                    triggerMode = WatchTriggerMode.NOT_MATCHES,
                    matchRegex = "in_progress",
                    expiresAtMs = clock + 120L,
                ),
            )
            delay(50)
            clock += 200L
            await { delivered.size == 1 }
            val ev = delivered.single()
            assertTrue(ev.timedOut)
            assertTrue(ev.taskPayload().contains("WATCH_TIMEOUT"))
            assertTrue(coordinator.listWatches("s1").isEmpty())
            assertEquals(watch.id, ev.watchId)
        } finally {
            scope.cancel()
            dir.deleteRecursively()
        }
    }

    @Test
    fun storeRoundTripAndRestartRecoverActiveAndExpiredWatches() = runBlocking {
        val dir = Files.createTempDirectory("watch-restart").toFile()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val presence = RecordingPresence()
        val delivered = CopyOnWriteArrayList<SessionWakeupEvent>()
        val baseTime = 1_000L
        try {
            val store = SessionWakeupStore(dir)
            val activeWatch = SessionWakeupWatch(
                id = "wake-active",
                sessionId = "s-live",
                kind = SessionWakeupKind.CONDITION_WATCH,
                label = "Active CI",
                prompt = "Merge when green",
                createdAtMs = baseTime,
                triggerAtMs = baseTime + 120_000L,
                intervalSeconds = 20,
                exactWakeup = false,
                watchSpec = SessionWatchSpec(
                    probeKind = WatchProbeKind.TOOL,
                    toolKey = "mcp/gh/checks",
                    toolArgsJson = "{\"pr\":359}",
                    triggerMode = WatchTriggerMode.NOT_MATCHES,
                    matchRegex = "in_progress",
                    alsoWakeOnRegex = "failure|429",
                    ignoreCase = true,
                    baselineHash = "abc123",
                    expiresAtMs = baseTime + 120_000L,
                ),
            )
            val expiredWatch = activeWatch.copy(
                id = "wake-expired",
                sessionId = "s-exp",
                label = "Expired CI",
                triggerAtMs = baseTime + 10_000L,
                watchSpec = activeWatch.watchSpec!!.copy(expiresAtMs = baseTime + 10_000L),
            )
            val event = SessionWakeupEvent(
                id = "ev-watch",
                sessionId = "s-other",
                watchId = "wake-prev",
                kind = SessionWakeupKind.CONDITION_WATCH,
                label = "Prev CI",
                prompt = "Check result",
                createdAtMs = baseTime,
                triggerReason = "Fail-fast pattern matched (429)",
                timedOut = false,
                checkCount = 5,
            )
            store.write(SessionWakeupBook(watches = listOf(activeWatch, expiredWatch), pendingEvents = listOf(event)))
            val loaded = store.read()
            assertEquals(2, loaded.watches.size)
            assertEquals(activeWatch, loaded.watches[0])
            assertEquals(event, loaded.pendingEvents.single())

            val coordinator = SessionWakeupCoordinator(
                store = store,
                scheduler = FakeScheduler(),
                scope = scope,
                now = { baseTime + 60_000L },
                presence = presence,
                runToolProbe = { _, _, _ -> WatchProbeResult("in_progress", false) },
                wakeSession = { _, ev ->
                    delivered += ev
                    WakeDeliveryResult.DISPATCHED
                },
            )
            coordinator.initialize()
            assertEquals(listOf("wake-active"), coordinator.listWatches("s-live").map { it.id })
            assertTrue(presence.updates.any { it.first == "wakeup-watch:wake-active" })
            assertTrue(delivered.any { it.sessionId == "s-exp" && it.timedOut })
            assertTrue(delivered.any { it.sessionId == "s-other" && it.checkCount == 5 })
        } finally {
            scope.cancel()
            dir.deleteRecursively()
        }
    }

    @Test
    fun backupTimerOnlyFiresAfterExpiry() = runBlocking {
        val dir = Files.createTempDirectory("watch-backup-timer").toFile()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val delivered = CopyOnWriteArrayList<SessionWakeupEvent>()
        var clock = 1_000L
        try {
            val coordinator = SessionWakeupCoordinator(
                store = SessionWakeupStore(dir),
                scheduler = FakeScheduler(),
                scope = scope,
                now = { clock },
                runToolProbe = { _, _, _ -> WatchProbeResult("in_progress", false) },
                wakeSession = { _, ev ->
                    delivered += ev
                    WakeDeliveryResult.DISPATCHED
                },
            )
            coordinator.initialize()
            val watch = coordinator.registerConditionWatch(
                sessionId = "s1",
                label = "PR watch",
                prompt = "Check PR",
                intervalSeconds = 20,
                spec = SessionWatchSpec(
                    probeKind = WatchProbeKind.TOOL,
                    toolKey = "host/status",
                    triggerMode = WatchTriggerMode.NOT_MATCHES,
                    matchRegex = "in_progress",
                    expiresAtMs = clock + 60_000L,
                ),
            )
            coordinator.onTimerFired(watch.id)
            assertTrue(delivered.isEmpty())
            assertEquals(1, coordinator.listWatches("s1").size)

            clock = 70_000L
            coordinator.onTimerFired(watch.id)
            assertEquals(1, delivered.size)
            assertTrue(delivered[0].timedOut)
            assertTrue(coordinator.listWatches("s1").isEmpty())
        } finally {
            scope.cancel()
            dir.deleteRecursively()
        }
    }

    @Test
    fun sessionWatchToolValidatesPermissionsSchemaUnattendedAndBaseline() = runBlocking {
        val root = Files.createTempDirectory("watch-tool-db").toFile()
        val storeDir = Files.createTempDirectory("watch-tool-store").toFile()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val agentStore = AndroidAgentStore.open(root, BundledSQLiteDriver())
        val host = HostToolBridgeRoot(PluginExecutionBudget()).initialize { agentStore }
        try {
            host.catalog.registerHost("host/read_status", "1", dummyTool("read_status", ToolRisk.READ))
            host.catalog.registerHost("host/write_status", "1", dummyTool("write_status", ToolRisk.WRITE))
            host.catalog.registerHost("host/root_shell", "1", dummyTool("root_shell", ToolRisk.ROOT))
            host.catalog.registerHost("host/terminal_exec", "1", dummyTool("terminal_exec", ToolRisk.WRITE))
            host.catalog.freeze("r1")

            val coordinator = SessionWakeupCoordinator(
                store = SessionWakeupStore(storeDir),
                scheduler = FakeScheduler(),
                scope = scope,
                wakeSession = { _, _ -> WakeDeliveryResult.DISPATCHED },
            )
            val currentProbeOutput = java.util.concurrent.atomic.AtomicReference("status: in_progress")
            val approvalCalled = AtomicBoolean(false)
            val tool = SessionWatchTool(
                coordinator = coordinator,
                hostTools = { host },
                webHttp = WebHttp(),
                toolProbe = { _, _, _ -> WatchProbeResult(currentProbeOutput.get(), isError = false) },
                httpProbe = { url ->
                    if (url.startsWith("http://") || url.contains("127.0.0.1")) {
                        WatchProbeResult("HTTP error: ADDRESS", isError = true, errorMessage = "ADDRESS")
                    } else {
                        WatchProbeResult("pending", isError = false)
                    }
                },
            )

            // Rejects unattended
            assertTrue(tool.call(buildJsonObject { put("action", "list") }, testEnv(unattended = true)).isError)

            // Rejects disallowed & high-risk tools
            for (badTool in listOf("host/terminal_exec", "host/root_shell", "host/missing")) {
                val res = tool.call(
                    buildJsonObject {
                        put("action", "watch_tool")
                        put("tool", badTool)
                        putJsonObject("toolArgs") { put("pr", 1) }
                        put("prompt", "Check")
                    },
                    testEnv(),
                )
                assertTrue("Expected error for $badTool", res.isError)
            }

            // Rejects invalid schema arguments
            assertTrue(
                tool.call(
                    buildJsonObject {
                        put("action", "watch_tool")
                        put("tool", "host/read_status")
                        putJsonObject("toolArgs") { put("pr", "not-an-int") }
                        put("prompt", "Check")
                    },
                    testEnv(),
                ).isError,
            )

            // WRITE tool fails closed when approval denied
            val denied = tool.call(
                buildJsonObject {
                    put("action", "watch_tool")
                    put("tool", "host/write_status")
                    putJsonObject("toolArgs") { put("pr", 42) }
                    put("prompt", "Check")
                },
                testEnv(onApproval = { _, risk ->
                    approvalCalled.set(true)
                    assertEquals(ToolRisk.WRITE, risk)
                    false
                }),
            )
            assertTrue(approvalCalled.get())
            assertTrue(denied.isError)

            // WRITE tool succeeds when approval granted
            val allowed = tool.call(
                buildJsonObject {
                    put("action", "watch_tool")
                    put("tool", "host/write_status")
                    putJsonObject("toolArgs") { put("pr", 42) }
                    put("prompt", "Merge PR #42")
                    put("label", "PR #42 CI")
                    put("triggerWhen", "not_matches")
                    put("matchRegex", "in_progress")
                    put("alsoWakeOnRegex", "429|failure")
                },
                testEnv(onApproval = { _, _ -> true }),
            )
            assertFalse(allowed.isError)
            coordinator.onUserMessageSent("s1")
            assertEquals(WakeupCancelCondition.NEVER, coordinator.listWatches("s1").single().cancelCondition)
            assertEquals(1, coordinator.listWatches("s1").size)

            // Baseline already matches -> short-circuits with alreadyTriggered=true
            currentProbeOutput.set("status: success")
            val immediate = tool.call(
                buildJsonObject {
                    put("action", "watch_tool")
                    put("tool", "host/read_status")
                    putJsonObject("toolArgs") { put("pr", 43) }
                    put("prompt", "Done")
                    put("triggerWhen", "not_matches")
                    put("matchRegex", "in_progress")
                },
                testEnv(),
            )
            assertFalse(immediate.isError)
            assertTrue(immediate.structured!!.let { it as JsonObject }["alreadyTriggered"]!!.jsonPrimitive.boolean)
            assertEquals(1, coordinator.listWatches("s1").size)

            // watch_http rejects unsafe URL and registers valid HTTPS URL
            assertTrue(
                tool.call(
                    buildJsonObject {
                        put("action", "watch_http")
                        put("url", "http://127.0.0.1:8080/status")
                        put("prompt", "Check")
                    },
                    testEnv(),
                ).isError,
            )
            val httpWatch = tool.call(
                buildJsonObject {
                    put("action", "watch_http")
                    put("url", "https://example.com/ci/status")
                    put("prompt", "Check CI")
                    put("label", "Example CI")
                },
                testEnv(),
            )
            assertFalse(httpWatch.isError)
            assertEquals(2, coordinator.listWatches("s1").size)
        } finally {
            scope.cancel()
            agentStore.close()
            root.deleteRecursively()
            storeDir.deleteRecursively()
        }
    }
}
