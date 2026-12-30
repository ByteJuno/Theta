package io.github.bytejuno.thetacore.plugin

import androidx.sqlite.driver.bundled.BundledSQLiteDriver
import io.github.bytejuno.thetacore.agent.ledger.*
import io.github.bytejuno.thetacore.agent.protocol.*
import io.github.bytejuno.thetacore.agent.provider.openai.*
import io.github.bytejuno.thetacore.agent.run.RunState
import io.github.bytejuno.thetacore.chat.ImageAttachments
import io.github.bytejuno.thetacore.chat.chatDefinitions
import io.github.bytejuno.thetacore.plugin.tools.HostImageGenerationTool
import io.github.bytejuno.thetacore.sdk.*
import io.github.bytejuno.thetacore.subagent.BUILTIN_SUBAGENT_KEY
import io.github.bytejuno.thetacore.subagent.BuiltinSubagents
import io.github.bytejuno.thetacore.subagent.SubagentPreferences
import io.github.bytejuno.thetacore.subagent.sampleCatalog
import java.nio.file.Files
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.first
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

    @Test fun forkSeedsCompletedTurnsAndReadonlyFiltersEvenMislabelledTools(): Unit = runBlocking {
        val requests = mutableListOf<ChatRequest>()
        val config = snapshot(provider { request ->
            requests += request
            emit(Events.started("fork", "m"))
            emit(Events.text(0, "OK"))
            emit(Events.end(0))
            emit(Events.finished(FinishReason.STOP))
        })
        withService { service, _ ->
            val store = requireNotNull(service.sessionStore)
            store.createHistory("parent").use { history ->
                history.append(history.revision(), listOf(
                    message(Role.USER, textPart("earlier")),
                    message(Role.ASSISTANT, textPart("answer")),
                    message(Role.USER, textPart("current"))))
            }
            val bridge = bridge(service, config)
            val runtime = BuiltinSubagents(SubagentPreferences(), {}) { sampleCatalog }
            val tool = HostSubagentRunTool(runtime) { bridge }
            service.catalog.registerHost(BUILTIN_SUBAGENT_KEY, "1", tool)
            service.catalog.registerHost("host/memory_save", "1", object : Tool {
                override val id = "memory_save"
                override val spec = ToolSpec(id, id, buildJsonObject { put("type", "object") }, risk = ToolRisk.READ)
                override suspend fun call(args: JsonObject, env: ToolEnv) = error("Read-only child wrote memory")
            })
            service.chatDefinitions("run", false)
            val result = tool.call(buildJsonObject {
                put("prompt", "inspect")
                put("fork", true)
                put("readonly", true)
                putJsonArray("allowed_tools") { add("host/memory_save"); add("host/clock") }
            }, ToolEnv("run", "parent", "call", false, { _, _ -> }))
            assertFalse(result.text, result.isError)
            assertEquals(listOf("earlier", "answer", "inspect"), requests.single().messages.map {
                (it.parts.single() as ContentPart.Text).text
            })
            assertTrue(requests.single().tools.single().name.contains("clock"))
            val row = runtime.batches("parent").getValue("call").single()
            assertEquals(true, row.readonly)
            assertEquals(1, row.inheritedTurns)
            val metrics = requireNotNull(result.structured).jsonObject.getValue("results").jsonArray.single()
                .jsonObject.getValue("activity").jsonObject
            assertEquals(true, metrics.getValue("readonly").jsonPrimitive.boolean)
            assertEquals(1, metrics.getValue("inheritedTurns").jsonPrimitive.int)
            assertFalse(metrics.toString().contains("earlier"))
        }
    }

    @Test fun forkReviewAppliesOnlyToRequestedTasksAndRunsBeforeAdmission(): Unit = runBlocking {
        val requests = java.util.concurrent.CopyOnWriteArrayList<List<String>>()
        val config = snapshot(provider { request ->
            requests.add(request.messages.map { (it.parts.single() as ContentPart.Text).text })
            emit(Events.started("review", "m"))
            emit(Events.text(0, "OK"))
            emit(Events.end(0))
            emit(Events.finished(FinishReason.STOP))
        })
        withService { service, _ ->
            requireNotNull(service.sessionStore).createHistory("parent").use { history ->
                history.append(history.revision(), listOf(
                    message(Role.USER, textPart("first")), message(Role.ASSISTANT, textPart("private reply")),
                    message(Role.USER, textPart("second")), message(Role.ASSISTANT, textPart("shared reply")),
                    message(Role.USER, textPart("current"))))
            }
            val runtime = BuiltinSubagents(SubagentPreferences(reviewFork = true), {}) { sampleCatalog }
            val tool = HostSubagentRunTool(runtime) { bridge(service, config) }
            service.catalog.registerHost(BUILTIN_SUBAGENT_KEY, "1", tool)
            service.chatDefinitions("run", false)
            val args = Json.parseToJsonElement("""{"tasks":[{"prompt":"inspect","fork":true},{"prompt":"alone"}]}""").jsonObject
            fun env(call: String, unattended: Boolean = false, select: Set<Int>? = null) =
                ToolEnv("run", "parent", call, unattended, { _, _ -> }, onInput = { prompt, schema ->
                    assertFalse(unattended)
                    assertFalse((prompt + schema).contains("private reply"))
                    assertTrue(runtime.batches("parent")[call].isNullOrEmpty())
                    val review = requireNotNull(runtime.forkReviews.find(call, "parent", "run"))
                    assertNull(runtime.forkReviews.find(call, "other", "run"))
                    assertNull(runtime.forkReviews.find(call, "parent", "previous"))
                    assertEquals(mapOf(1 to "inspect"), review.recipients)
                    assertEquals(listOf("first" to "private reply", "second" to "shared reply"), review.turns)
                    select?.let { review.confirm(it) }
                })
            for (call in listOf("cancel", "unattended")) {
                val result = tool.call(args, env(call, call == "unattended"))
                assertTrue(result.isError)
                assertEquals(ToolEffect.NONE, result.effect)
                assertTrue(requests.isEmpty())
                assertNull(runtime.forkReviews.find(call, "parent", "run"))
            }
            val selected = tool.call(args, env("share", select = setOf(1)))
            assertFalse(selected.text, selected.isError)
            assertEquals(setOf(listOf("second", "shared reply", "inspect"), listOf("alone")), requests.toSet())
            assertEquals(listOf(1, 0), runtime.batches("parent").getValue("share").map { it.inheritedTurns })
            assertNull(runtime.forkReviews.find("share", "parent", "run"))
            requests.clear()
            val skip = tool.call(args, env("skip", select = emptySet()))
            assertFalse(skip.text, skip.isError)
            assertEquals(setOf(listOf("inspect"), listOf("alone")), requests.toSet())
        }
    }

    @Test fun builtInChildSessionResumesItsHistoryAndCannotBeTakenAcrossParents() = runBlocking {
        val requests = mutableListOf<ChatRequest>()
        val config = snapshot(provider { request ->
            requests += request
            emit(Events.started("resume-${requests.size}", "m"))
            emit(Events.text(0, if (requests.size == 1) "First checkpoint" else "Continuation completed"))
            emit(Events.end(0)); emit(Events.finished(FinishReason.STOP))
        })
        withService { service, _ ->
            val store = requireNotNull(service.sessionStore)
            store.createHistory("parent-a").close()
            store.createHistory("parent-b").close()
            val bridge = bridge(service, config)
            val runtime = BuiltinSubagents(SubagentPreferences(), {}) { sampleCatalog }
            val tool = HostSubagentRunTool(runtime) { bridge }
            service.catalog.registerHost(BUILTIN_SUBAGENT_KEY, "1", tool)
            service.chatDefinitions("parent-a", false)
            service.chatDefinitions("parent-b", false)

            fun environment(parent: String, call: String) = ToolEnv(parent, parent, call, false, { _, _ -> })
            val first = tool.call(buildJsonObject {
                put("prompt", "Research the first chapter")
                putJsonArray("allowed_tools") {}
            }, environment("parent-a", "call-1"))
            assertFalse(first.text, first.isError)
            val child = first.structured!!.jsonObject.getValue("results").jsonArray.single().jsonObject
                .getValue("sessionId").jsonPrimitive.content

            val resumed = tool.call(buildJsonObject {
                put("prompt", "Continue from the saved chapter")
                put("resume_session_id", child)
                putJsonArray("allowed_tools") {}
            }, environment("parent-a", "call-2"))
            assertFalse(resumed.text, resumed.isError)
            val result = resumed.structured!!.jsonObject.getValue("results").jsonArray.single().jsonObject
            assertEquals(child, result.getValue("sessionId").jsonPrimitive.content)
            assertEquals("Continuation completed", result.getValue("output").jsonPrimitive.content)
            val priorMessages = requests.last().messages
            assertEquals(listOf(Role.USER, Role.ASSISTANT, Role.USER), priorMessages.map { it.role })
            assertEquals("Research the first chapter", (priorMessages[0].parts.single() as ContentPart.Text).text)
            assertEquals("First checkpoint", (priorMessages[1].parts.single() as ContentPart.Text).text)
            assertEquals("Continue from the saved chapter", (priorMessages[2].parts.single() as ContentPart.Text).text)

            val stolen = runCatching {
                tool.call(buildJsonObject {
                    put("prompt", "Try another parent")
                    put("resume_session_id", child)
                }, environment("parent-b", "call-3"))
            }
            assertTrue(stolen.isFailure)
            assertEquals(2, requests.size)
        }
    }

    @Test fun builtinTasksCannotRestoreToolsMissingFromAStoryOrFromTheUserSelection(): Unit = runBlocking {
        val requests = mutableListOf<ChatRequest>()
        val config = snapshot(provider { request ->
            requests += request
            emit(Events.started("r", "m")); emit(Events.text(0, "done")); emit(Events.end(0))
            emit(Events.finished(FinishReason.STOP))
        })
        val clockOnly = object : SubagentTemplate {
            override val id = "clock_only"
            override val displayName = "Time"
            override val description = "Clock only"
            override val systemPrompt = "Report the time"
            override val allowedTools = setOf("host/clock")
        }
        withService { service, _ ->
            requireNotNull(service.sessionStore).createHistory("s").close()
            val bridge = HostSessionBridge({ service }, HostBlobStore({ service }), { _, _ -> config },
                { snapshot, reader -> snapshot.target(mediaReader = reader) },
                templateLookup = { id -> clockOnly.takeIf { it.id == id } })
            val runtime = BuiltinSubagents(SubagentPreferences(), {}) { sampleCatalog }
            val tool = HostSubagentRunTool(runtime) { bridge }
            service.catalog.registerHost(BUILTIN_SUBAGENT_KEY, "1", tool)
            val reader = RunSkillReader { _, _, _ -> error("not available") }
            service.catalog.registerHost(INSTALLED_SKILLS, "1", InstalledSkillSearch(reader) { emptySet() })
            service.catalog.registerHost("host/memory_save", "1", object : Tool {
                override val id = "memory_save"
                override val spec = ToolSpec(id, id, buildJsonObject { put("type", "object") }, risk = ToolRisk.READ)
                override suspend fun call(args: JsonObject, env: ToolEnv) = ToolResult("unused")
            })
            val story = service.chatDefinitions("story", story = true)
            assertFalse(story.any { it.toolKey == "host/memory_save" })
            assertTrue(service.chatDefinitions("ordinary", false).any { it.toolKey == "host/memory_save" })
            val disabled = service.chatDefinitions("disabled", story = false, subagents = false)
            assertTrue(disabled.any { it.toolKey == "host/memory_save" })
            assertFalse(disabled.any { it.toolKey == BUILTIN_SUBAGENT_KEY })
            val broad = listOf("host/clock", "host/memory_save", BUILTIN_SUBAGENT_KEY, INSTALLED_SKILLS)
            suspend fun send(run: String, keys: List<String>? = broad, template: String? = null) {
                val result = tool.call(buildJsonObject {
                    put("prompt", "draft")
                    if (template != null) put("template_id", template)
                    if (keys != null) putJsonArray("allowed_tools") { keys.forEach { add(it) } }
                }, ToolEnv(run, "s", "call", false, { _, _ -> }))
                assertFalse(result.text, result.isError)
            }
            send("story")
            send("ordinary")
            send("ordinary", template = clockOnly.id)
            send("story", listOf("host/memory_save"))
            send("story", null)
            send("ordinary", emptyList())
            assertFalse(requests.any { request -> request.tools.any { it.name.contains("skills_list") } })
            assertTrue(requests[0].tools.single().name.contains("clock"))
            assertEquals(2, requests[1].tools.size)
            assertTrue(requests[1].tools.any { it.name.contains("memory_save") })
            assertTrue(requests[2].tools.single().name.contains("clock"))
            assertTrue(requests[3].tools.isEmpty())
            assertEquals(story.size - 1, requests[4].tools.size)
            assertFalse(requests[4].tools.any { it.name.contains("memory_save") })
            assertTrue(requests[5].tools.isEmpty())
            assertFalse(requests.any { request -> request.tools.any { it.name.contains("subagent_run") } })
            assertTrue(runCatching { send("missing") }.exceptionOrNull() is IllegalArgumentException)
            assertTrue(runCatching { send("disabled") }.exceptionOrNull() is IllegalArgumentException)
            assertEquals(6, requests.size)
        }
    }

    @Test fun builtinActivityUsesActualModelStepsAndUsageAndDropsLiveRowsOnExit(): Unit = runBlocking {
        val gate = CompletableDeferred<Unit>()
        val config = snapshot(provider { request ->
            emit(Events.started("r", "m"))
            if (request.messages.none { it.role == Role.TOOL }) {
                emit(Events.toolStart(0, "wire", request.tools.single().name))
                emit(Events.toolDelta(0, "{}")); emit(Events.end(0))
                emit(Events.usage(tokenUsage(inputTokens = 7, outputTokens = 3)))
                emit(Events.finished(FinishReason.TOOL_CALLS))
            } else {
                gate.await()
                emit(Events.text(0, "now")); emit(Events.end(0))
                emit(Events.usage(tokenUsage(inputTokens = 18, outputTokens = 4)))
                emit(Events.finished(FinishReason.STOP))
            }
        })
        withService { service, _ ->
            val store = requireNotNull(service.sessionStore)
            store.createHistory("home").close()
            val runtime = BuiltinSubagents(SubagentPreferences(), {}) { sampleCatalog }
            val tool = HostSubagentRunTool(runtime) { bridge(service, config) }
            service.catalog.registerHost(BUILTIN_SUBAGENT_KEY, "1", tool)
            service.chatDefinitions("parent", false)
            val rows = runtime.observe("home", "call")
            val running = async {
                tool.call(buildJsonObject {
                    put("prompt", "time")
                    putJsonArray("allowed_tools") { add("host/clock") }
                }, ToolEnv("parent", "home", "call", false, { _, _ -> }))
            }
            try {
                val live = withTimeout(10000) { rows.first { it.singleOrNull()?.steps == 2 }.single() }
                assertEquals("m", live.model)
                assertEquals(10L, live.tokens)
                assertEquals(1, live.tools)
                assertTrue(runtime.observe("other", "call").first().isEmpty())
                assertTrue(runtime.observe("home", "different").first().isEmpty())
            } finally { gate.complete(Unit) }
            val output = running.await()
            assertFalse(output.text, output.isError)
            val row = output.structured!!.jsonObject.getValue("results").jsonArray.single().jsonObject
            val metrics = row.getValue("activity").jsonObject
            assertEquals(32L, metrics.getValue("tokens").jsonPrimitive.long)
            assertEquals(1, metrics.getValue("toolCalls").jsonPrimitive.int)
            assertEquals(2, row.getValue("steps").jsonPrimitive.int)
            assertTrue(rows.first().isEmpty())
            val child = row.getValue("sessionId").jsonPrimitive.content
            assertTrue(store.sessionMetadata.isDelegated(child))
            assertEquals(listOf("home"), store.sessionIds())
            assertEquals("home", store.recentSessionPreviews().single().sessionId)
            assertEquals("home", store.sessionMetadata.page().sessions.single().sessionId)
            service.ledger.deleteSession("home")
            assertTrue(store.isSessionDeleted(child))
        }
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
