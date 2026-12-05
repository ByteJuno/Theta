package io.github.bytejuno.thetacore.plugin

import androidx.sqlite.driver.bundled.BundledSQLiteDriver
import io.github.bytejuno.thetacore.agent.ledger.*
import io.github.bytejuno.thetacore.agent.protocol.*
import io.github.bytejuno.thetacore.agent.provider.openai.*
import io.github.bytejuno.thetacore.agent.run.RunState
import io.github.bytejuno.thetacore.chat.ImageAttachments
import io.github.bytejuno.thetacore.plugin.tools.HostImageGenerationTool
import io.github.bytejuno.thetacore.sdk.*
import java.nio.file.Files
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.flow
import kotlinx.serialization.json.*
import org.junit.Assert.*
import org.junit.Test

class SubagentRuntimeRegressionTest {
    private fun snapshot(provider: ModelProvider, parameters: OpenAiParameters = OpenAiParameters(),
        image: OpenAiRunSnapshot? = null) = OpenAiRunSnapshot(
        OpenAiProviderSettings("local", "http://localhost/v1", "m", parameters, systemPrompt = "selected system"),
        NoAuthCredentials, protocol = "plugin", imageSnapshot = image, customProvider = { provider })

    private fun provider(body: suspend kotlinx.coroutines.flow.FlowCollector<ModelEvent>.(ChatRequest) -> Unit) =
        object : ModelProvider {
            override fun executionMode(request: ChatRequest) = ModelExecutionMode.GENERATION_ONLY
            override fun chat(request: ChatRequest, auth: Credentials) = flow { body(request) }
        }

    @Test fun selectedParametersAreInheritedBeforeExplicitChildOverrides(): Unit = runBlocking {
        val requests = mutableListOf<ChatRequest>()
        val config = snapshot(provider { request ->
            requests += request
            emit(Events.started("r", "m")); emit(Events.text(0, "done")); emit(Events.end(0))
            emit(Events.finished(FinishReason.STOP))
        }, OpenAiParameters(123, 0.35, 0.82, "low", false, listOf("END")))
        withService { service, _ ->
            val bridge = bridge(service, config)
            bridge.runSubagent(subagentTask("inherit") { allowedTools = emptySet() })
            bridge.runSubagent(subagentTask("override") {
                reasoningLevel = "high"; systemPrompt = "child system"; allowedTools = emptySet()
            })
            requests.forEach {
                assertEquals(123, it.maxOutputTokens); assertEquals(0.35, it.temperature!!, 0.0)
                assertEquals(0.82, it.topP!!, 0.0); assertEquals(false, it.parallelToolCalls)
                assertEquals(listOf("END"), it.stopSequences)
            }
            assertEquals("low", requests[0].reasoningLevel)
            assertEquals("high", requests[1].reasoningLevel)
            assertEquals("selected system\n\nchild system", requests[1].system)
            assertNotEquals(requests[0].requestId, requests[1].requestId)
        }
    }

    @Test fun failedReplyUsageAndResultSurviveReopenWithoutEnteringReplay(): Unit = runBlocking {
        val root = Files.createTempDirectory("child-journal").toFile()
        val budget = PluginExecutionBudget()
        var session = ""
        try {
            AndroidAgentStore.open(root, BundledSQLiteDriver()).use { store ->
                val service = HostToolBridgeRoot(budget).initialize { store }
                val config = snapshot(provider {
                    emit(Events.started("r", "m")); emit(Events.text(0, "partial answer"))
                    emit(Events.usage(tokenUsage(inputTokens = 11, outputTokens = 7)))
                    emit(Events.failed(modelError(ModelErrorCode.AUTH, "denied")))
                })
                val result = bridge(service, config).runSubagent(subagentTask("fail") { allowedTools = emptySet() })
                session = result.sessionId
                assertEquals(SubagentStatus.FAILED, result.status)
            }
            AndroidAgentStore.open(root, BundledSQLiteDriver()).use { store ->
                store.openHistory(session).use { history ->
                    assertEquals(RunState.FAILED, history.chatResult()!!.state)
                    val reply = history.journalPage().replies.single()
                    assertEquals("AUTH", reply.reason)
                    assertEquals("partial answer", (reply.partial.parts.single() as ContentPart.Text).text)
                    assertEquals(11L, reply.usage!!.inputTokens)
                    assertEquals(7L, reply.usage!!.outputTokens)
                    assertEquals(listOf(Role.USER), history.runSnapshot().messages.map { it.role })
                }
            }
        } finally { budget.close(); root.deleteRecursively() }
    }

    @Test fun imageSnapshotIsBoundAndReleasedOnlyAfterCancelledWorkerExits(): Unit = runBlocking {
        for (cancel in listOf(false, true)) {
            val entered = CompletableDeferred<Unit>(); val release = CompletableDeferred<Unit>()
            var imageTool: HostImageGenerationTool? = null
            val image = OpenAiRunSnapshot(OpenAiProviderSettings("image", "http://localhost/v1", "image-m"), NoAuthCredentials)
            val config = snapshot(toolProvider(), image = image)
            withService(imageFactory = { store ->
                HostImageGenerationTool(ImageAttachments(store.privateImages), { selected, _ ->
                    assertSame(image, selected); entered.complete(Unit)
                    withContext(NonCancellable) { release.await() }
                    byteArrayOf(1, 2, 3)
                }, { it }).also { imageTool = it }
            }) { service, budget ->
                try {
                    val child = async { bridge(service, config).runSubagent(subagentTask("draw") {
                        allowedTools = setOf("host/generate_image")
                    }) }
                    withTimeout(10000) { entered.await() }
                    val record = service.sessionStore!!.records().single()
                    if (cancel) {
                        child.cancelAndJoin()
                        assertSame(image, imageTool!!.configurations.image(record.input.runId))
                        assertEquals(1, budget.occupiedSlots())
                        assertEquals(InstanceState.UNCONFIRMED, service.ledger.get(record.callId)!!.instance!!.state)
                    }
                    release.complete(Unit)
                    if (!cancel) assertEquals(SubagentStatus.COMPLETED, withTimeout(10000) { child.await() }.status)
                    await { service.ledger.get(record.callId)!!.instance!!.state == InstanceState.EXIT_CONFIRMED }
                    await { runCatching { imageTool!!.configurations.image(record.input.runId) }.isFailure }
                    if (!cancel) assertEquals("image_generation_complete", service.ledger.get(record.callId)!!.result!!.text)
                } finally { release.complete(Unit) }
            }
        }
    }

    @Test fun customToolsDelegateAtProcessAndPluginCapacityWithNestedFanout(): Unit = runBlocking {
        withService(slots = 2) { service, budget ->
            val config = snapshot(toolProvider())
            val bridge = bridge(service, config)
            val parentEntered = AtomicInteger(); val startChildren = CompletableDeferred<Unit>()
            val leaves = AtomicInteger(); val runningLeaves = AtomicInteger(); val maxLeaves = AtomicInteger()
            fun tool(id: String, action: suspend (ToolEnv) -> ToolResult) = object : Tool {
                override val id = id
                override val spec = ToolSpec(id, id, buildJsonObject { put("type", "object") },
                    risk = ToolRisk.READ, parallelSafe = true)
                override suspend fun call(args: JsonObject, env: ToolEnv) = action(env)
            }
            val leaf = tool("leaf") {
                val active = runningLeaves.incrementAndGet(); maxLeaves.updateAndGet { maxOf(it, active) }
                delay(10); leaves.incrementAndGet(); runningLeaves.decrementAndGet()
                ToolResult("leaf", effect = ToolEffect.NONE)
            }
            val middle = tool("middle") {
                val results = bridge.runSubagents(List(2) { subagentTask("leaf") { allowedTools = setOf("io.example.delegate/leaf") } })
                assertTrue(results.all { it.status == SubagentStatus.COMPLETED })
                ToolResult("middle", effect = ToolEffect.NONE)
            }
            val parent = tool("parent") {
                if (parentEntered.incrementAndGet() == 2) startChildren.complete(Unit)
                startChildren.await()
                val results = bridge.runSubagents(List(2) { subagentTask("middle") { allowedTools = setOf("io.example.delegate/middle") } })
                assertTrue(results.all { it.status == SubagentStatus.COMPLETED })
                ToolResult("parent", effect = ToolEffect.NONE)
            }
            listOf(leaf, middle, parent).forEach { service.catalog.registerPlugin("io.example.delegate", "1", it, it.id) }
            val results = withTimeout(10000) { bridge.runSubagents(List(2) {
                subagentTask("parent") { allowedTools = setOf("io.example.delegate/parent") }
            }) }
            assertTrue(results.all { it.status == SubagentStatus.COMPLETED })
            assertEquals(8, leaves.get()); assertTrue(maxLeaves.get() <= 2)
            assertEquals(14, service.sessionStore!!.records().size)
            assertTrue(service.sessionStore.records().all { it.state == Status.SUCCEEDED && it.instance!!.state == InstanceState.EXIT_CONFIRMED })
            await { budget.occupiedSlots() == 0 }
        }
    }

    @Test fun cancelledCustomParentAndChildRetainActualExitBarriers(): Unit = runBlocking {
        withService(slots = 1) { service, budget ->
            val bridge = bridge(service, snapshot(toolProvider()))
            val entered = CompletableDeferred<Unit>(); val release = CompletableDeferred<Unit>()
            val leaf = object : Tool {
                override val id = "leaf"
                override val spec = ToolSpec(id, id, buildJsonObject { put("type", "object") }, risk = ToolRisk.READ, parallelSafe = true)
                override suspend fun call(args: JsonObject, env: ToolEnv): ToolResult {
                    entered.complete(Unit)
                    withContext(NonCancellable) { release.await() }
                    return ToolResult("leaf", effect = ToolEffect.NONE)
                }
            }
            val parent = object : Tool {
                override val id = "parent"
                override val spec = leaf.spec.copy(name = id)
                override suspend fun call(args: JsonObject, env: ToolEnv): ToolResult {
                    coroutineScope {
                        listOf(
                            async { bridge.runSubagent(subagentTask("leaf") { allowedTools = setOf("io.example.cancel/leaf") }) },
                            async { bridge.runSubagents(List(2) { subagentTask("leaf") { allowedTools = setOf("io.example.cancel/leaf") } }) },
                        ).awaitAll()
                    }
                    error("Cancelled parent must not continue")
                }
            }
            listOf(parent, leaf).forEach { service.catalog.registerPlugin("io.example.cancel", "1", it, it.id) }
            try {
                val job = async { bridge.runSubagent(subagentTask("parent") { allowedTools = setOf("io.example.cancel/parent") }) }
                withTimeout(10000) { entered.await() }
                await { service.sessionStore!!.records().size == 4 }
                withTimeout(10000) { job.cancelAndJoin() }
                await { service.sessionStore!!.records().all { it.state == Status.CANCELLED } }
                assertEquals(2, budget.occupiedSlots())
                assertEquals(2, service.sessionStore!!.records().count { it.instance == null })
                assertEquals(2, service.sessionStore.records().count { it.instance?.state == InstanceState.UNCONFIRMED })
                release.complete(Unit)
                await { budget.occupiedSlots() == 0 && service.sessionStore.records().all {
                    it.instance == null || it.instance!!.state == InstanceState.EXIT_CONFIRMED
                } }
            } finally { release.complete(Unit) }
        }
    }

    @Test fun parallelSingleAndBatchDelegationsShareAdmissionBeforeResumingPluginCode() = parallelDelegations(true)
    @Test fun parallelSingleDelegationsShareAdmissionBeforeResumingPluginCode() = parallelDelegations(false)

    private fun parallelDelegations(useBatch: Boolean): Unit = runBlocking {
        // One worker exposes both the former duplicate-delegation failure and a parent
        // continuation resuming while a different child's non-cooperative body owns the slot.
        withService(slots = 1) { service, budget ->
            val bridge = bridge(service, snapshot(toolProvider()))
            val held = CompletableDeferred<Unit>(); val release = CompletableDeferred<Unit>()
            val completed = AtomicInteger(); val pluginRunning = AtomicInteger(); val maximum = AtomicInteger()
            fun enter() { maximum.updateAndGet { maxOf(it, pluginRunning.incrementAndGet()) } }
            fun tool(id: String, body: suspend () -> Unit) = object : Tool {
                override val id = id
                override val spec = ToolSpec(id, id, buildJsonObject { put("type", "object") }, risk = ToolRisk.READ, parallelSafe = true)
                override suspend fun call(args: JsonObject, env: ToolEnv): ToolResult { body(); return ToolResult(id, effect = ToolEffect.NONE) }
            }
            val fast = tool("fast") { enter(); completed.incrementAndGet(); pluginRunning.decrementAndGet() }
            val slow = tool("slow") {
                enter(); held.complete(Unit)
                withContext(NonCancellable) { release.await() }
                completed.incrementAndGet(); pluginRunning.decrementAndGet()
            }
            val parent = tool("parent") {
                coroutineScope {
                    val single = async {
                        val result = bridge.runSubagent(subagentTask("fast") { allowedTools = setOf("io.example.parallel/fast") })
                        enter(); assertEquals(SubagentStatus.COMPLETED, result.status); pluginRunning.decrementAndGet()
                    }
                    val batch = async {
                        val request = subagentTask("slow") { allowedTools = setOf("io.example.parallel/slow") }
                        val results = if (useBatch) bridge.runSubagents(listOf(request, request)) else listOf(bridge.runSubagent(request))
                        enter(); assertTrue(results.all { it.status == SubagentStatus.COMPLETED }); pluginRunning.decrementAndGet()
                    }
                    single.await(); batch.await()
                }
            }
            listOf(fast, slow, parent).forEach { service.catalog.registerPlugin("io.example.parallel", "1", it, it.id) }
            try {
                val result = async { bridge.runSubagent(subagentTask("parent") { allowedTools = setOf("io.example.parallel/parent") }) }
                withTimeout(10000) { held.await() }
                assertFalse(result.isCompleted)
                release.complete(Unit)
                assertEquals(SubagentStatus.COMPLETED, withTimeout(10000) { result.await() }.status)
                assertEquals(if (useBatch) 3 else 2, completed.get()); assertEquals(1, maximum.get())
                await { budget.occupiedSlots() == 0 }
                assertEquals(if (useBatch) 4 else 3, service.sessionStore!!.records().size)
                assertTrue(service.sessionStore.records().all { it.state == Status.SUCCEEDED && it.instance!!.state == InstanceState.EXIT_CONFIRMED })
            } finally { release.complete(Unit) }
        }
    }

    private fun toolProvider() = provider { request ->
        emit(Events.started("r", "m"))
        if (request.messages.none { it.role == Role.TOOL }) {
            emit(Events.toolStart(0, "wire", request.tools.single().name))
            emit(Events.toolDelta(0, "{\"prompt\":\"draw\"}")); emit(Events.end(0))
            emit(Events.finished(FinishReason.TOOL_CALLS))
        } else {
            emit(Events.text(0, "done")); emit(Events.end(0)); emit(Events.finished(FinishReason.STOP))
        }
    }

    private fun bridge(service: HostToolExecutionService, config: OpenAiRunSnapshot) = HostSessionBridge(
        { service }, HostBlobStore({ service }), { _, _ -> config }, { snapshot, reader -> snapshot.target(mediaReader = reader) })

    private suspend fun withService(slots: Int = 8, imageFactory: ((AndroidAgentStore) -> Tool)? = null,
        block: suspend (HostToolExecutionService, PluginExecutionBudget) -> Unit) {
        val root = Files.createTempDirectory("child-runtime").toFile(); val budget = PluginExecutionBudget(processSlots = slots)
        try { AndroidAgentStore.open(root, BundledSQLiteDriver()).use { store ->
            block(HostToolBridgeRoot(budget).initialize(policy = ApprovalPolicy(mode = { ApprovalMode.FULL_AUTO }),
                imageTool = imageFactory?.let { factory -> { factory(it as AndroidAgentStore) } }) { store }, budget)
        } } finally { budget.close(); root.deleteRecursively() }
    }

    private suspend fun await(condition: () -> Boolean) = withTimeout(10000) { while (!condition()) delay(5) }
}
