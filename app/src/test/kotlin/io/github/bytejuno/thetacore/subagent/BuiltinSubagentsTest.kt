package io.github.bytejuno.thetacore.subagent

import io.github.bytejuno.thetacore.agent.run.ToolCallAncestry
import io.github.bytejuno.thetacore.plugin.HostSubagentRunTool
import io.github.bytejuno.thetacore.provider.*
import io.github.bytejuno.thetacore.sdk.*
import io.github.bytejuno.thetacore.sdk.protocol.BlobRef
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.first
import kotlinx.serialization.json.*
import org.junit.Assert.*
import org.junit.Test

internal val primary = ModelRef("cloud", "standard")
internal val secondary = ModelRef("local", "compact")
internal val sampleCatalog = ProviderCatalog(listOf(
    ConfiguredProvider(ProviderConnection("cloud", "Cloud", "https://cloud.example.org"),
        listOf(EnabledModel("standard", "Standard", reasoningLevels = listOf("low", "medium", "high")),
            EnabledModel("image", chat = false, image = true))),
    ConfiguredProvider(ProviderConnection("local", "Local", "https://local.example.org"),
        listOf(EnabledModel("compact", "Compact", reasoningLevels = listOf("low", "medium")))),
    ConfiguredProvider(ProviderConnection("off", "Off", "https://off.example.org", enabled = false),
        listOf(EnabledModel("disabled"))),
), ModelBindings(primary))

class BuiltinSubagentsTest {
    private fun result(text: String) = subagentRunResult("child", "run", SubagentStatus.COMPLETED, text)
    private val task = subagentTask("draft")
    private val policy = SubagentPreferences(model = secondary, reasoning = "medium", parallel = 2, steps = 8)
    private fun runtime() = BuiltinSubagents(policy, {}) { sampleCatalog }

    @Test fun userChoiceAppliesToTheActualToolRequestAndPreservesToolScope() = runBlocking {
        val captured = mutableListOf<SubagentTaskRequest>()
        val bridge = object : SessionBridge {
            override suspend fun runSubagent(request: SubagentTaskRequest): SubagentRunResult {
                captured.add(request)
                return result(request.prompt)
            }
            override suspend fun runSubagents(requests: List<SubagentTaskRequest>) = error("bypassed scheduler")
            override suspend fun createSession(title: String?) = error("unused")
            override suspend fun listSessions(limit: Int) = error("unused")
            override suspend fun sendMessage(sessionId: String, text: String, blobs: List<BlobRef>) = error("unused")
        }
        val tool = HostSubagentRunTool(runtime()) { bridge }
        val env = ToolEnv("run", "home", "call", false, { _, _ -> })
        val response = tool.call(buildJsonObject {
            put("prompt", "write")
            put("provider_id", "cloud")
            put("model_id", "standard")
            put("reasoning_level", "high")
            put("max_steps", 100)
            putJsonArray("allowed_tools") { add("host/clock") }
        }, env)
        assertFalse(response.isError)
        val sent = captured.single()
        assertEquals(secondary, ModelRef(sent.providerId!!, sent.modelId!!))
        assertEquals("medium", sent.reasoningLevel)
        assertEquals(8, sent.maxSteps)
        assertEquals(setOf("host/clock"), sent.allowedTools)
        assertEquals("home", sent.parentSessionId)
    }

    @Test fun stricterBudgetAndTemplateSettingsAreRetained() {
        val simple = subagentTask("small") { maxSteps = 2 }
        assertEquals(2, policy.applyTo(simple, sampleCatalog).maxSteps)
        val template = subagentTask("preset") { templateId = "analyst" }
        assertSame(template, policy.applyTo(template, sampleCatalog))
        assertNull(policy.copy(reasoning = "high").select(secondary, sampleCatalog).reasoning)
        assertEquals("medium", policy.select(primary, sampleCatalog).reasoning)
        assertEquals("standard", SubagentPreferences().applyTo(simple, sampleCatalog).modelId)
    }

    @Test fun unavailableOrImageOnlyModelsCannotStartAnyChildren() = runBlocking {
        var calls = 0
        for (model in listOf(ModelRef("cloud", "image"), ModelRef("off", "disabled"), ModelRef("removed", "compact"))) {
            val runtime = BuiltinSubagents(policy.copy(model = model), {}) { sampleCatalog }
            assertTrue(runCatching { runtime.run("one", "home", listOf(task)) { calls++; result("unexpected") } }.isFailure)
        }
        assertEquals(0, calls)
    }

    @Test fun simultaneousBatchesShareCapacityAndCancelWaitingWithoutLeakingSlots() = runBlocking {
        withTimeout(5000) {
            val runtime = runtime()
            val finish = CompletableDeferred<Unit>()
            val first = async { runtime.run("a", "chat", List(3) { subagentTask(it.toString()) }) {
                finish.await(); result(it.prompt)
            } }
            runtime.activity.first { it == SubagentActivity(2, 1) }
            val second = async { runtime.run("b", "other", listOf(task, task)) { error("over capacity") } }
            runtime.activity.first { it == SubagentActivity(2, 3) }
            second.cancelAndJoin()
            assertEquals(SubagentActivity(2, 1), runtime.activity.value)
            runtime.save(policy.copy(parallel = 1))
            assertEquals(2, runtime.activity.value.running)
            finish.complete(Unit)
            assertEquals(listOf("0", "1", "2"), first.await().map { it.outputText })
            assertEquals(SubagentActivity(), runtime.activity.value)
        }
    }

    @Test fun increasingTheLimitWakesTheNextJobAndCancellingReleasesEverySlot() = runBlocking {
        withTimeout(5000) {
            val runtime = runtime()
            val running = launch { runtime.run("busy", "chat", List(5) { task }) { awaitCancellation() } }
            runtime.activity.first { it == SubagentActivity(2, 3) }
            val rows = runtime.observe("chat", "busy").first()
            assertEquals(2, rows.count { it.stage == TaskStage.RUNNING })
            assertEquals(3, rows.count { it.stage == TaskStage.QUEUED })
            runtime.save(policy.copy(parallel = 3))
            runtime.activity.first { it == SubagentActivity(3, 2) }
            running.cancelAndJoin()
            assertEquals(SubagentActivity(), runtime.activity.value)
            assertTrue(runtime.observe("chat", "busy").first().isEmpty())
            assertEquals("fresh", runtime.run("busy", "chat", listOf(task)) { result("fresh") }.single().outputText)
        }
    }

    @Test fun disablingCancelsOnlyQueuedJobsWithoutStoppingAnActiveSibling() = runBlocking {
        withTimeout(5000) {
            val runtime = runtime()
            val finish = CompletableDeferred<Unit>()
            val running = async { runtime.run("batch", "chat", List(4) { task }) {
                finish.await(); result("ok")
            } }
            runtime.activity.first { it == SubagentActivity(2, 2) }
            runtime.save(policy.copy(enabled = false))
            runtime.activity.first { it == SubagentActivity(2, 0) }
            finish.complete(Unit)
            val outcomes = running.await()
            assertEquals(2, outcomes.count { it.status == SubagentStatus.COMPLETED })
            assertEquals(2, outcomes.count { it.status == SubagentStatus.CANCELLED })
            assertEquals(SubagentActivity(), runtime.activity.value)
        }
    }

    @Test fun failedSaveKeepsPreviousPolicyAndDisabledRuntimeStartsNothing() = runBlocking {
        val runtime = BuiltinSubagents(policy, { error("disk full") }) { sampleCatalog }
        assertTrue(runCatching { runtime.save(policy.copy(enabled = false)) }.isFailure)
        assertEquals(policy, runtime.preferences.value)
        val disabled = BuiltinSubagents(policy.copy(enabled = false), {}) { error("must not read catalog") }
        val failure = runCatching { disabled.run("off", "s", listOf(task)) { error("must not start") } }.exceptionOrNull()
        assertEquals("Built-in subagents disabled", failure?.message)
    }

    @Test fun nestedTaskCannotWaitForItsParentInSingleSlotMode() = runBlocking {
        val runtime = runtime()
        runtime.save(policy.copy(parallel = 1))
        withTimeout(5000) {
            runtime.run("parent", "s", listOf(task)) {
                withContext(ToolCallAncestry().withCall("parent").withCall("child")) {
                    val failure = runCatching { runtime.run("child", "s", listOf(task)) { result("nested") } }.exceptionOrNull()
                    assertEquals("Nested delegation is unavailable", failure?.message)
                }
                result("ok")
            }
        }
        assertEquals(SubagentActivity(), runtime.activity.value)
    }

    @Test fun idleDeadlineStartsOnAdmissionAndQueueHasOnlyTotalLimit() {
        val tracker = TaskProgress(Subtask("test")) {}
        val batch = DelegationBatch("s", "call", listOf(tracker))
        val sixMinutes = 360_000_000_000L
        assertTrue(batch.remainingMs(System.nanoTime() + sixMinutes, tracker, policy) > 0)
        tracker.running()
        assertEquals(300_000L, batch.remainingMs(tracker.lastActivity, tracker, policy))
        assertTrue(batch.remainingMs(tracker.lastActivity + sixMinutes, tracker, policy) <= 0)
        assertTrue(batch.remainingMs(tracker.lastActivity + sixMinutes, tracker, policy.copy(idleMinutes = 10)) > 0)
        assertTrue(batch.remainingMs(tracker.lastActivity + 6 * sixMinutes, tracker, policy) <= 0)
    }

    @Test fun mixedBatchPreservesOrderAndSuccessfulSibling() = runBlocking {
        val runtime = runtime()
        val pulses = java.util.concurrent.atomic.AtomicInteger()
        val results = runtime.runResumable("mix", "home", listOf(task, subagentTask("bad")),
            listOf(null, null), { pulses.incrementAndGet() }) { request, _ ->
            if (request.prompt == "bad") error("sensitive exception detail")
            result("ok")
        }
        assertEquals(listOf(SubagentStatus.COMPLETED, SubagentStatus.FAILED), results.map { it.status })
        assertEquals("ok", results.first().outputText)
        assertFalse(results.last().reason.contains("sensitive"))
        assertTrue(pulses.get() >= 4)
        assertTrue(runtime.manage("other", "result", "mix", null).isError)
        assertEquals(2, runtime.batches("home").getValue("mix").size)
        runtime.forget("home")
        assertTrue(runtime.batches("home").isEmpty())
    }

    @Test fun singleCancellationDoesNotCancelBatchOrLeakPermit() = runBlocking {
        val runtime = runtime()
        val ready = CompletableDeferred<Unit>()
        withTimeout(5_000) {
            val batch = async {
                runtime.run("cancel", "home", listOf(task, subagentTask("ok"))) { request ->
                    if (request.prompt == task.prompt) {
                        bind("child-x", "run-x")
                        ready.complete(Unit)
                        awaitCancellation()
                    }
                    result("done")
                }
            }
            ready.await()
            assertFalse(runtime.stop("other", "cancel", 0))
            assertTrue(runtime.stop("home", "cancel", 0))
            val outcomes = batch.await()
            assertEquals(SubagentStatus.CANCELLED, outcomes.first().status)
            assertEquals("child-x", outcomes.first().sessionId)
            assertEquals("done", outcomes.last().outputText)
            assertEquals(SubagentActivity(), runtime.activity.value)
        }
    }

    @Test fun cancellationDuringQueueingLeavesNoRunningJobs() = runBlocking {
        val runtime = runtime()
        runtime.save(policy.copy(parallel = 1))
        withTimeout(5000) {
            val started = CompletableDeferred<Unit>()
            val batch = async {
                runtime.run("queued", "home", listOf(task, task)) {
                    started.complete(Unit)
                    awaitCancellation()
                }
            }
            started.await()
            batch.cancelAndJoin()
            assertEquals(SubagentActivity(), runtime.activity.value)
            assertTrue(runtime.batches("home").getValue("queued").all { it.stage == TaskStage.CANCELLED })
        }
    }

    @Test fun boardCombinesLiveAndRecentBatchesOnlyForItsParent() = runBlocking {
        withTimeout(5000) {
            val runtime = runtime()
            runtime.run("old", "home", listOf(task)) { result("saved") }
            runtime.run("foreign", "other", listOf(task)) { result("private") }
            val job = launch { runtime.run("new", "home", listOf(task)) { awaitCancellation() } }
            val board = runtime.board("home")
            val active = board.first { it["new"]?.single()?.stage == TaskStage.RUNNING }
            assertEquals(setOf("old", "new"), active.keys)
            assertEquals("saved", active.getValue("old").single().output)
            assertTrue(runtime.stop("home", "new", 0))
            job.join()
            assertEquals(TaskStage.CANCELLED, board.first().getValue("new").single().stage)
            runtime.forget("home")
            assertTrue(board.first().isEmpty())
            assertEquals(setOf("foreign"), runtime.board("other").first().keys)
        }
    }
}
