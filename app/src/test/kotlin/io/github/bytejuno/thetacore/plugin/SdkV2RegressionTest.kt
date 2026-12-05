package io.github.bytejuno.thetacore.plugin

import androidx.sqlite.driver.bundled.BundledSQLiteDriver
import io.github.bytejuno.thetacore.agent.ledger.*
import io.github.bytejuno.thetacore.agent.protocol.ModelEventReducer
import io.github.bytejuno.thetacore.agent.run.*
import io.github.bytejuno.thetacore.provider.*
import io.github.bytejuno.thetacore.sdk.*
import io.github.bytejuno.thetacore.sdk.protocol.*
import java.nio.file.Files
import java.util.Base64
import java.util.UUID
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.test.*
import kotlinx.serialization.json.*
import org.junit.Assert.*
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class SdkV2RegressionTest {
    @Test fun providerSelectionSurvivesCollidingLegacyNamesAndReordering(): Unit = runBlocking {
        fun provider(plugin: String, extension: String) = BoundModelProvider(plugin, object : ModelProvider {
            override val id = extension
            override val displayName = plugin
            override suspend fun listModels(auth: Credentials) = listOf(modelInfo("shared"))
            override fun chat(request: ChatRequest, auth: Credentials) = modelEventFlow { }
        })
        val first = provider("a_b", "c")
        val second = provider("a", "b_c")
        val store = MemoryPluginModelSelectionStore()
        val registry = PluginModelProviderRegistry({ listOf(first, second) }, store)
        registry.refresh()
        assertNotEquals(first.providerId, second.providerId)
        val selected = ModelRef(first.providerId, "shared")
        registry.selectPluginModel(selected)
        val registeredAfterRestart = listOf(provider("a", "b_c"), provider("a_b", "c"))
        val reopened = PluginModelProviderRegistry({ registeredAfterRestart }, store)
        reopened.refresh()
        assertEquals(2, reopened.providers.value.size)
        assertEquals(selected, reopened.mergeCatalog(ProviderCatalog()).bindings.activeChatModelRef)
    }

    @Test fun blockedHookTimesOutAndLaterHookRunsBeforeActualExit(): Unit = runBlocking {
        val release = java.util.concurrent.CountDownLatch(1)
        val entered = CompletableDeferred<Unit>()
        val errors = mutableListOf<Throwable>()
        val blocked = object : AgentHook {
            override val id = "a"
            override suspend fun onCompactContext(ctx: ContextCompactionHookContext): String {
                entered.complete(Unit)
                release.await()
                return "late"
            }
        }
        val next = object : AgentHook {
            override val id = "b"
            override suspend fun onCompactContext(ctx: ContextCompactionHookContext) = "next"
        }
        val registry = HostAgentHookRegistry({ listOf(BoundAgentHook("p", blocked), BoundAgentHook("p", next)) },
            timeoutMillis = 300, onHookError = { _, _, error -> errors += error })
        try {
            val result = registry.onCompactContext(RunIdentity("c", "s", "r"), emptyList(), "ref", "goal", null)
            assertTrue(entered.isCompleted)
            assertEquals("next", result)
            assertEquals(1, errors.size)
        } finally { release.countDown() }
    }
    @Test fun providerBindingsSurviveRepeatedWireIdsAndSqliteReopen(): Unit = runBlocking {
        val root = Files.createTempDirectory("sdk-bindings").toFile()
        val calls = (0..1).map { turn ->
            ModelEventReducer("plugin-provider", "request-$turn").apply {
                listOf(ModelEvents.started("response-$turn", "m"),
                    ModelEvents.textDelta(0, "thinking"), ModelEvents.partEnd(0),
                    ModelEvents.reasoningDelta(1, "reason"), ModelEvents.partEnd(1),
                    ModelEvents.toolCallStart(2, "server-call", "tool"),
                    ModelEvents.toolCallDelta(2, "{}"), ModelEvents.partEnd(2),
                    ModelEvents.finished(FinishReason.TOOL_CALLS))
                    .forEach { accept(requireNotNull(SdkProtocolBridge.toProtoEvent(it))) }
            }.assistantMessage()
        }
        val messages = calls.flatMap { call ->
            val id = call.parts.filterIsInstance<io.github.bytejuno.thetacore.agent.protocol.ContentPart.ToolCall>().single().binding.callId
            listOf(call, io.github.bytejuno.thetacore.agent.protocol.message(
                io.github.bytejuno.thetacore.agent.protocol.Role.TOOL,
                io.github.bytejuno.thetacore.agent.protocol.toolResultPart(id, "ok")))
        }
        try {
            AndroidAgentStore.open(root, BundledSQLiteDriver()).use { store ->
                store.createHistory("s").use { it.append(0, messages) }
            }
            AndroidAgentStore.open(root, BundledSQLiteDriver()).use { store -> store.openHistory("s").use { history ->
                val request = SdkProtocolBridge.toSdkChatRequest(io.github.bytejuno.thetacore.agent.protocol.chatRequest("m") {
                    this.messages = history.snapshot().messages
                })
                val ids = mutableSetOf<String>()
                request.messages.chunked(2).forEachIndexed { turn, pair ->
                    val call = pair[0].parts.filterIsInstance<ContentPart.ToolCall>().single()
                    val result = pair[1].parts.single() as ContentPart.ToolResult
                    val binding = requireNotNull(call.binding)
                    assertTrue(ids.add(call.callId))
                    UUID.fromString(call.callId)
                    assertNotEquals("server-call", call.callId)
                    assertEquals(call.callId, result.callId)
                    assertEquals("plugin-provider", binding.provider)
                    assertEquals("request-$turn", binding.requestId)
                    assertEquals("response-$turn", binding.responseId)
                    assertEquals(2, binding.index)
                    assertEquals("server-call", binding.wireId)
                    assertEquals(binding.callId, result.binding!!.callId)
                    assertEquals(binding.wireId, result.binding!!.wireId)
                    assertEquals(binding.requestId, result.binding!!.requestId)
                    val roundTrip = SdkProtocolBridge.toProtoContentPart(call) as io.github.bytejuno.thetacore.agent.protocol.ContentPart.ToolCall
                    assertEquals(binding.wireId, roundTrip.binding.wireId)
                    assertEquals(binding.callId, roundTrip.binding.callId)
                }
            } }
        } finally { root.deleteRecursively() }
    }

    @Test fun incompleteCallNeverReachesToolExecution(): Unit = runBlocking {
        withService { service ->
            val definition = service.catalog.freezeSubset("run", setOf("host/clock")).values.first { it.toolKey == "host/clock" }
            val provider = object : ModelProvider {
                override val id = "incomplete"
                override val displayName = id
                override suspend fun listModels(auth: Credentials) = listOf(modelInfo("m"))
                override fun executionMode(request: ChatRequest) = ModelExecutionMode.GENERATION_ONLY
                override fun chat(request: ChatRequest, auth: Credentials) = modelEventFlow {
                    started("r", "m"); toolCallStart(0, "wire", definition.modelName)
                    toolCallDelta(0, "{}"); partEnd(0, complete = false); finished(FinishReason.LENGTH)
                }
            }
            val history = MemoryRunHistory(listOf(io.github.bytejuno.thetacore.agent.protocol.message(
                io.github.bytejuno.thetacore.agent.protocol.Role.USER, io.github.bytejuno.thetacore.agent.protocol.textPart("go"))))
            val result = AgentRunLoop(RunIdentity("chain", "s", "run"),
                ModelTarget("p", SdkModelProviderBridge("p", provider), io.github.bytejuno.thetacore.agent.protocol.Credentials { "" }),
                io.github.bytejuno.thetacore.agent.protocol.chatRequest("m") {
                    tools = listOf(io.github.bytejuno.thetacore.agent.protocol.modelTool(definition.modelName, definition.description,
                        Json.parseToJsonElement(definition.inputSchema).jsonObject))
                }, history,
                LedgerToolExecutor(service.ledger, service.catalog.gate, listOf(definition), service.runBridge())).run()
            assertNotEquals(RunState.COMPLETED, result.state)
            assertTrue(service.sessionStore!!.records().isEmpty())
        }
    }

    @Test fun opaqueAndReplaySurviveReductionSqliteReopenAndSdkRequest(): Unit = runBlocking {
        val root = Files.createTempDirectory("sdk-opaque").toFile()
        try {
            val reducer = ModelEventReducer("plugin", "request")
            listOf(ModelEvents.started("r", "m"), ModelEvents.opaquePart(0),
                ModelEvents.partEnd(0, replayData("private", "m", "opaque-payload")),
                ModelEvents.finished(FinishReason.PAUSED)).forEach { reducer.accept(requireNotNull(SdkProtocolBridge.toProtoEvent(it))) }
            AndroidAgentStore.open(root, BundledSQLiteDriver()).use { store ->
                store.createHistory("s").use { it.append(0, listOf(reducer.assistantMessage())) }
            }
            AndroidAgentStore.open(root, BundledSQLiteDriver()).use { store ->
                store.openHistory("s").use {
                    val sdk = SdkProtocolBridge.toSdkMessage(it.snapshot().messages.single()).parts.single()
                    assertTrue(sdk is ContentPart.Opaque)
                    assertEquals("opaque-payload", sdk.replay!!.payload)
                }
            }
        } finally { root.deleteRecursively() }
    }

    @Test fun resultReplaySurvivesSdkConversionAndDurableRoundTrip(): Unit = runBlocking {
        val root = Files.createTempDirectory("sdk-result-replay").toFile()
        val id = UUID.randomUUID().toString()
        val replay = replayData("private", "m", "result-replay")
        val patch = modelRequestPatch { messages = listOf(
            message(Role.ASSISTANT, toolCallPart(id, "tool", "{}", replay)),
            message(Role.TOOL, toolResultPart(id, "tool", listOf(textPart("value", replay)), replay = replay))) }
        val converted = SdkProtocolBridge.applyPatch(io.github.bytejuno.thetacore.agent.protocol.chatRequest("m"), patch)
        try {
            AndroidAgentStore.open(root, BundledSQLiteDriver()).use { store ->
                store.createHistory("s").use { it.append(0, converted.messages) }
            }
            AndroidAgentStore.open(root, BundledSQLiteDriver()).use { store -> store.openHistory("s").use {
                val restored = SdkProtocolBridge.toSdkMessage(it.snapshot().messages.last()).parts.single() as ContentPart.ToolResult
                assertEquals(replay.payload, restored.replay!!.payload)
                assertEquals(replay.payload, restored.content.single().replay!!.payload)
            } }
        } finally { root.deleteRecursively() }
    }

    @Test fun invalidHookPatchesFallBackAndContinueChain(): Unit = runBlocking {
        val call = UUID.randomUUID().toString()
        val other = UUID.randomUUID().toString()
        val pair = listOf(message(Role.ASSISTANT, listOf(toolCallPart(call, "tool", "{}"))),
            message(Role.TOOL, listOf(toolResultPart(call, "tool", listOf(textPart("ok"))))))
        val invalid = listOf(
            listOf(pair[1]), listOf(pair[0]),
            listOf(pair[0], message(Role.USER, listOf(textPart("interleaved"))), pair[1]),
            pair + pair,
            listOf(pair[0], message(Role.TOOL, listOf(toolResultPart(other, "tool", listOf(textPart("wrong")))))),
        )
        for (messages in invalid) {
            val errors = mutableListOf<Throwable>()
            val registry = HostAgentHookRegistry({ listOf(
                BoundAgentHook("p", object : AgentHook { override val id = "a"; override val priority = 10
                    override suspend fun beforeModelRequest(context: ModelRequestHookContext) = modelRequestPatch { this.messages = messages } }),
                BoundAgentHook("p", object : AgentHook { override val id = "b"
                    override suspend fun beforeModelRequest(context: ModelRequestHookContext): ModelRequestPatch {
                        assertEquals(1, context.request.messages.size)
                        return modelRequestPatch { system = "later" }
                    } }),
            ) }, onHookError = { _, _, error -> errors += error })
            val base = io.github.bytejuno.thetacore.agent.protocol.chatRequest("m") {
                this.messages = listOf(io.github.bytejuno.thetacore.agent.protocol.message(
                    io.github.bytejuno.thetacore.agent.protocol.Role.USER, io.github.bytejuno.thetacore.agent.protocol.textPart("keep")))
            }
            val result = registry.beforeModelRequest(RunIdentity("c", "s", "r"), 0, base)
            assertEquals("later", result.system); assertEquals(1, errors.size)
        }
        val base = io.github.bytejuno.thetacore.agent.protocol.chatRequest("m")
        assertEquals(2, SdkProtocolBridge.applyPatch(base, modelRequestPatch { messages = pair }).messages.size)
    }

    @Test fun hookTimeoutIsIsolatedButParentCancellationPropagates() = runBlocking {
        var later = 0
        val errors = mutableListOf<Throwable>()
        val registry = HostAgentHookRegistry({ listOf(
            BoundAgentHook("p", object : AgentHook { override val id = "a"
                override suspend fun beforeModelRequest(context: ModelRequestHookContext): ModelRequestPatch? = withTimeout(1) { awaitCancellation() } }),
            BoundAgentHook("p", object : AgentHook { override val id = "b"
                override suspend fun beforeModelRequest(context: ModelRequestHookContext): ModelRequestPatch? { later++; return null } }),
        ) }, onHookError = { _, _, error -> errors += error })
        registry.beforeModelRequest(RunIdentity("c", "s", "r"), 0, io.github.bytejuno.thetacore.agent.protocol.chatRequest("m"))
        assertEquals(1, later); assertEquals(1, errors.size); assertTrue(currentCoroutineContext().isActive)
        val entered = CompletableDeferred<Unit>()
        val blocked = HostAgentHookRegistry({ listOf(BoundAgentHook("p", object : AgentHook { override val id = "cancel"
            override suspend fun beforeModelRequest(context: ModelRequestHookContext): ModelRequestPatch? { entered.complete(Unit); awaitCancellation() } })) })
        val job = launch { blocked.beforeModelRequest(RunIdentity("c", "s", "r"), 0, io.github.bytejuno.thetacore.agent.protocol.chatRequest("m")) }
        entered.await(); job.cancelAndJoin(); assertTrue(job.isCancelled)
    }

    @Test fun queuedTemplateRevocationAndSameIdReplacementUseRegistrationIdentity(): Unit = runBlocking {
        withService { service ->
            val scheduler = TestCoroutineScheduler()
            val owner = CoroutineScope(SupervisorJob() + StandardTestDispatcher(scheduler))
            val errors = mutableListOf<Throwable>()
            val bridge = PluginSubagentBridge({ error("not invoked") }, owner, { _, _, error -> errors += error })
            val token = Any()
            val template = object : SubagentTemplate { override val id = "worker"; override val displayName = "Worker"
                override val description = "worker"; override val systemPrompt = "worker" }
            bridge.attachCatalog(service.catalog); bridge.attachPlugin("io.example.sub", "1", token)
            bridge.onRegistrationsChanged("io.example.sub", token, listOf(RegisteredExtension("worker", template, 1)), false)
            bridge.activatePlugin("io.example.sub", token); bridge.deactivatePlugin("io.example.sub", token)
            scheduler.runCurrent()
            assertFalse(service.catalog.registeredDefinitions().any { it.toolKey == "subagent/worker" })
            bridge.attachPlugin("io.example.sub", "1", token)
            bridge.onRegistrationsChanged("io.example.sub", token, listOf(RegisteredExtension("worker", template, 2)), false)
            bridge.activatePlugin("io.example.sub", token)
            bridge.onRegistrationsChanged("io.example.sub", token, listOf(RegisteredExtension("worker", template, 3)), false)
            withTimeout(5000) { while (service.catalog.registeredDefinitions().none { it.toolKey == "subagent/worker" }) { scheduler.runCurrent(); delay(5) } }
            assertTrue(errors.toString(), errors.isEmpty())
            bridge.deactivatePlugin("io.example.sub", token)
            assertFalse(service.catalog.registeredDefinitions().any { it.toolKey == "subagent/worker" })
            owner.cancel()
        }
    }

    @Test fun staleRegistrationCannotReserveOrEraseReplacement(): Unit = runBlocking {
        withService { service ->
            val tool = SubagentTemplateTool(object : SubagentTemplate {
                override val id = "atomic"; override val displayName = "Atomic"
                override val description = "Atomic"; override val systemPrompt = "Atomic"
            }) { error("not executed") }
            val installed = service.catalog.registerSubagent("atomic", "io.example.new", "1", tool)
            assertNotNull(installed)
            val stale = service.catalog.registerSubagent("atomic", "io.example.old", "1", tool, begin = { null })
            assertNull(stale)
            assertEquals(installed, service.catalog.registeredDefinitions().single { it.toolKey == "subagent/atomic" })
            val before = service.catalog.registeredDefinitions().size
            assertNull(service.catalog.registerSubagent("unpublished", "io.example.old", "1", tool, commit = { null }))
            assertEquals(before, service.catalog.registeredDefinitions().size)
        }
    }

    @Test fun oldModelRefreshCannotRestoreDisabledProvider(): Unit = runBlocking {
        val entered = CompletableDeferred<Unit>(); val release = CompletableDeferred<Unit>()
        val provider = object : ModelProvider { override val id = "p"; override val displayName = "Provider"
            override suspend fun listModels(auth: Credentials): List<ModelInfo> { entered.complete(Unit); release.await(); return listOf(modelInfo("old")) }
            override fun chat(request: ChatRequest, auth: Credentials) = modelEventFlow { } }
        var source = listOf(BoundModelProvider("io.example.p", provider))
        val registry = PluginModelProviderRegistry({ source })
        val old = async { registry.refresh() }; entered.await()
        source = emptyList(); registry.refresh(); release.complete(Unit); old.await()
        assertTrue(registry.providers.value.isEmpty())
        assertNull(registry.snapshotForModel(ModelRef(pluginModelProviderId("io.example.p", "p"), "old")))
    }

    @Test fun sdkBlobIsReadableByHostToolAndSurvivesReopen(): Unit = runBlocking {
        val root = Files.createTempDirectory("sdk-blob").toFile()
        val bytes = ByteArray(18003) { (it % 251).toByte() }
        var ref: io.github.bytejuno.thetacore.sdk.protocol.BlobRef? = null
        try { repeat(2) { pass ->
            val budget = PluginExecutionBudget()
            AndroidAgentStore.open(root, BundledSQLiteDriver()).use { store ->
                val service = HostToolBridgeRoot(budget).initialize { store }
                val blobs = HostBlobStore({ service })
                if (pass == 0) ref = blobs.putBytes("application/octet-stream", bytes)
                val saved = requireNotNull(ref)
                assertEquals(64, saved.id.length); assertTrue(store.sessionIds().isEmpty())
                assertArrayEquals(bytes, blobs.readBytes(saved))
                val reader = service.catalog.freeze("reader-$pass").values.single { it.toolKey == "host/blob_read" }
                val reducer = ModelEventReducer("p", "request-$pass").apply {
                    val events = io.github.bytejuno.thetacore.agent.protocol.Events
                    accept(events.started("r", "m")); accept(events.toolStart(0, "wire", reader.modelName))
                    accept(events.toolDelta(0, "{\"id\":\"${saved.id}\",\"offset\":0}")); accept(events.end(0))
                    accept(events.finished(io.github.bytejuno.thetacore.agent.protocol.FinishReason.TOOL_CALLS))
                }
                val result = service.executeStep(reducer, "c", "parent", "reader-$pass", "step")!!
                val call = (result.parts.single() as io.github.bytejuno.thetacore.agent.protocol.ContentPart.ToolResult).callId
                val record = requireNotNull(service.ledger.get(call))
                assertEquals(Status.SUCCEEDED, record.state)
                val text = requireNotNull(record.result).text
                val chunk = Base64.getDecoder().decode(Json.parseToJsonElement(text).jsonObject.getValue("data").jsonPrimitive.content)
                assertArrayEquals(bytes.copyOfRange(0, chunk.size), chunk)
            }
            budget.close()
        } } finally { root.deleteRecursively() }
    }

    private suspend fun withService(block: suspend (HostToolExecutionService) -> Unit) {
        val root = Files.createTempDirectory("sdk-regression").toFile(); val budget = PluginExecutionBudget()
        try { AndroidAgentStore.open(root, BundledSQLiteDriver()).use { store ->
            block(HostToolBridgeRoot(budget).initialize(policy = ApprovalPolicy(mode = { ApprovalMode.FULL_AUTO })) { store })
        } } finally { budget.close(); root.deleteRecursively() }
    }
}
