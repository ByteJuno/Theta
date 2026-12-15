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
}
