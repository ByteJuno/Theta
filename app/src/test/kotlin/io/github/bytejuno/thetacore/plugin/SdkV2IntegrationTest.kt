package io.github.bytejuno.thetacore.plugin

import androidx.sqlite.driver.bundled.BundledSQLiteDriver
import io.github.bytejuno.thetacore.agent.ledger.ApprovalMode
import io.github.bytejuno.thetacore.agent.ledger.ApprovalPolicy
import io.github.bytejuno.thetacore.agent.protocol.ChatRequest as ProtoChatRequest
import io.github.bytejuno.thetacore.agent.protocol.ContentPart as ProtoContentPart
import io.github.bytejuno.thetacore.agent.protocol.MediaContentReader
import io.github.bytejuno.thetacore.agent.protocol.Role as ProtoRole
import io.github.bytejuno.thetacore.agent.protocol.chatRequest as protoChatRequest
import io.github.bytejuno.thetacore.agent.protocol.message as protoMessage
import io.github.bytejuno.thetacore.agent.protocol.textPart as protoTextPart
import io.github.bytejuno.thetacore.agent.run.AgentRunLoop
import io.github.bytejuno.thetacore.agent.run.ContextBudget
import io.github.bytejuno.thetacore.agent.run.ContextPolicy
import io.github.bytejuno.thetacore.agent.run.LedgerToolExecutor
import io.github.bytejuno.thetacore.agent.run.RunApprovals
import io.github.bytejuno.thetacore.agent.run.RunIdentity
import io.github.bytejuno.thetacore.agent.run.RunState
import io.github.bytejuno.thetacore.provider.BoundModelProvider
import io.github.bytejuno.thetacore.provider.ModelRef
import io.github.bytejuno.thetacore.provider.PluginModelProviderRegistry
import io.github.bytejuno.thetacore.provider.ProviderCatalog
import io.github.bytejuno.thetacore.sdk.*
import io.github.bytejuno.thetacore.sdk.protocol.*
import java.io.File
import java.nio.file.Files
import java.util.UUID
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SdkV2IntegrationTest {

    @Test
    fun manifestValidationAcceptsApi1AndApi2AndRejectsOutOfRange() {
        assertFalse(isSupportedPluginApiLevel(0))
        assertTrue(isSupportedPluginApiLevel(1))
        assertTrue(isSupportedPluginApiLevel(2))
        assertFalse(isSupportedPluginApiLevel(3))

        val v1 = parsePluginManifest(
            """{"schema":1,"type":"dex","id":"io.example.v1","name":"V1","version":"1.0","versionCode":1,"apiLevel":1,"entry":"io.example.V1"}""".toByteArray(),
        )
        val v2 = parsePluginManifest(
            """{"schema":1,"type":"dex","id":"io.example.v2","name":"V2","version":"2.0","versionCode":2,"apiLevel":2,"entry":"io.example.V2"}""".toByteArray(),
        )
        assertTrue(isSupportedPluginApiLevel(v1.apiLevel))
        assertTrue(isSupportedPluginApiLevel(v2.apiLevel))
    }

    @Test
    fun pluginModelProviderStreamsToolsAndAggregatesIntoModelCatalog(): Unit = runBlocking {
        val dir = Files.createTempDirectory("sdk-v2-provider").toFile()
        val budget = PluginExecutionBudget()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        try {
            val toolInvocations = AtomicInteger(0)
            val customTool = object : Tool {
                override val id = "ping"
                override val spec = ToolSpec(
                    name = "ping",
                    description = "Returns pong",
                    inputSchema = buildJsonObject {
                        put("type", "object")
                        put("properties", buildJsonObject { put("msg", buildJsonObject { put("type", "string") }) })
                    },
                    risk = ToolRisk.READ,
                    parallelSafe = true,
                )
                override suspend fun call(args: JsonObject, env: ToolEnv): ToolResult {
                    toolInvocations.incrementAndGet()
                    return ToolResult("pong:${args["msg"]?.jsonPrimitive?.content.orEmpty()}")
                }
            }

            val pluginProvider = object : ModelProvider {
                override val id = "local_gguf"
                override val displayName = "Local GGUF Engine"
                private var turn = 0

                override suspend fun listModels(auth: Credentials): List<ModelInfo> = listOf(
                    modelInfo("qwen-local") {
                        displayName = "Qwen Local 7B"
                        contextWindow = 32768
                        maxOutputTokens = 2048
                        tools = toolSupport(true) { parallel = true }
                    },
                )

                override fun executionMode(request: ChatRequest) = ModelExecutionMode.GENERATION_ONLY

                override fun chat(request: ChatRequest, auth: Credentials): Flow<ModelEvent> = modelEventFlow {
                    started("local-${++turn}", request.model)
                    if (turn == 1) {
                        val pingToolName = request.tools.first { it.name.contains("ping") }.name
                        reasoningDelta(0, "Need to call ping tool")
                        partEnd(0)
                        toolCallStart(1, "call-1", pingToolName)
                        toolCallDelta(1, """{"msg":"hello"}""")
                        partEnd(1)
                        finished(FinishReason.TOOL_CALLS)
                    } else {
                        val call = request.messages.flatMap { it.parts }.filterIsInstance<ContentPart.ToolCall>().single()
                        val result = request.messages.flatMap { it.parts }.filterIsInstance<ContentPart.ToolResult>().single()
                        assertEquals("call-1", call.binding!!.wireId)
                        assertEquals("call-1", result.binding!!.wireId)
                        assertEquals(call.callId, result.callId)
                        assertTrue(call.callId != "call-1")
                        val toolOut = request.messages
                            .filter { it.role == Role.TOOL }
                            .flatMap { it.parts.filterIsInstance<ContentPart.ToolResult>() }
                            .flatMap { it.content.filterIsInstance<ContentPart.Text>() }
                            .joinToString(",") { it.text }
                        textDelta(0, "Answered via plugin provider: $toolOut")
                        partEnd(0)
                        usage(tokenUsage(inputTokens = 12, outputTokens = 8))
                        finished(FinishReason.STOP)
                    }
                }
            }

            val registry = PluginModelProviderRegistry(
                source = { listOf(BoundModelProvider("io.example.gguf", pluginProvider)) },
                scope = scope,
            )
            registry.refresh()

            val merged = registry.mergeCatalog(ProviderCatalog())
            assertEquals(1, merged.providers.size)
            val providerId = merged.providers.single().connection.providerId
            assertEquals("Local GGUF Engine", merged.providers.single().connection.displayName)
            assertEquals("Qwen Local 7B", merged.providers.single().models.single().label)

            val selectedRef = ModelRef(providerId, "qwen-local")
            registry.selectPluginModel(selectedRef)
            assertEquals(selectedRef, registry.mergeCatalog(ProviderCatalog()).bindings.activeChatModelRef)

            val snapshot = registry.snapshotForActiveChat { error("Should resolve plugin model") }
            val service = HostToolBridgeRoot(budget).initialize(
                policy = ApprovalPolicy(mode = { ApprovalMode.FULL_AUTO }),
            ) { AndroidAgentStore.open(dir, BundledSQLiteDriver()) }
            service.catalog.registerPlugin("io.example.gguf", "1", customTool, "ping")

            val sessionId = "sess-${UUID.randomUUID()}"
            val history = service.sessionStore!!.createHistory(sessionId)
            try {
                history.append(history.revision(), listOf(protoMessage(ProtoRole.USER, protoTextPart("Run ping"))))
                val identity = RunIdentity("chain-ping", sessionId, "run-ping")
                val defs = service.catalog.freeze(identity.runId).values.toList()
                val req = snapshot.request {
                    tools = defs.map {
                        io.github.bytejuno.thetacore.agent.protocol.modelTool(
                            it.modelName,
                            it.description,
                            Json.parseToJsonElement(it.inputSchema).jsonObject,
                        )
                    }
                }
                val executor = LedgerToolExecutor(
                    service.ledger,
                    service.catalog.gate,
                    defs,
                    service.runBridge(),
                    RunApprovals { io.github.bytejuno.thetacore.agent.ledger.Decision.ALLOW_ONCE },
                )
                val runResult = AgentRunLoop(
                    identity = identity,
                    target = snapshot.target(),
                    request = req,
                    history = history,
                    tools = executor,
                ).run()

                assertEquals(RunState.COMPLETED, runResult.state)
                assertEquals(1, toolInvocations.get())
                val lastText = history.runSnapshot().messages.last()
                    .parts.filterIsInstance<ProtoContentPart.Text>().single().text
                assertTrue("Expected pong:hello in $lastText", "pong:hello" in lastText)
            } finally {
                history.close()
                service.sessionStore.close()
            }
        } finally {
            scope.cancel()
            budget.close()
            dir.deleteRecursively()
        }
    }

    @Test
    fun hostAgentHookRegistryRespectsPriorityShortCircuitCompactionAndRecoveryMode(): Unit = runBlocking {
        val order = mutableListOf<String>()
        var recoveryMode = false

        val lowPriority = object : AgentHook {
            override val id = "low"
            override val priority = 10
            override suspend fun beforeModelRequest(ctx: ModelRequestHookContext): ModelRequestPatch {
                order += "low"
                return modelRequestPatch { system = "${ctx.request.system}|low" }
            }
            override suspend fun onCompactContext(ctx: ContextCompactionHookContext): String = "custom-summary-from-low"
        }
        val highPriority = object : AgentHook {
            override val id = "high"
            override val priority = 100
            override suspend fun beforeModelRequest(ctx: ModelRequestHookContext): ModelRequestPatch {
                order += "high"
                return modelRequestPatch { system = "${ctx.request.system}|high" }
            }
            override suspend fun beforeToolCall(ctx: ToolCallHookContext): ToolCallDecision {
                return if (ctx.toolKey == "host/short") {
                    ToolCallDecision.shortCircuit(ToolResult("cached-by-hook", effect = ToolEffect.NONE))
                } else {
                    ToolCallDecision.rewriteArgs(buildJsonObject { put("x", "patched") })
                }
            }
            override suspend fun afterToolCall(ctx: ToolResultHookContext): ToolResult =
                ctx.result.copy(text = ctx.result.text + "|post")
            override suspend fun onCompactContext(ctx: ContextCompactionHookContext): String? = null
        }

        val registry = HostAgentHookRegistry(
            provider = {
                listOf(
                    BoundAgentHook("plugin.b", lowPriority),
                    BoundAgentHook("plugin.a", highPriority),
                )
            },
            isRecoveryMode = { recoveryMode },
        )

        val identity = RunIdentity("c1", "s1", "r1")
        val baseReq = protoChatRequest("m") { system = "base" }
        val patched = registry.beforeModelRequest(identity, 0, baseReq)
        assertEquals(listOf("high", "low"), order)
        assertEquals("base|high|low", patched.system)

        // Wrap tool: rewrite args + afterToolCall
        var seenArg = ""
        val realTool = object : Tool {
            override val id = "echo"
            override val spec = ToolSpec("echo", "echo", buildJsonObject { put("type", "object") })
            override suspend fun call(args: JsonObject, env: ToolEnv): ToolResult {
                seenArg = args["x"]?.jsonPrimitive?.content.orEmpty()
                return ToolResult("ran:$seenArg")
            }
        }
        val env = ToolEnv("r1", "s1", "c1", false, { _, _ -> })
        val wrappedEcho = registry.wrapTool(realTool, "plugin.a/echo", "plugin_a_echo")
        val echoRes = wrappedEcho.call(buildJsonObject { put("x", "raw") }, env)
        assertEquals("patched", seenArg)
        assertEquals("ran:patched|post", echoRes.text)

        // Wrap tool: short-circuit skips tool.call entirely
        var shortCalled = false
        val skippedTool = object : Tool {
            override val id = "short"
            override val spec = ToolSpec("short", "short", buildJsonObject { put("type", "object") })
            override suspend fun call(args: JsonObject, env: ToolEnv): ToolResult {
                shortCalled = true
                return ToolResult("should-not-run")
            }
        }
        val shortRes = registry.wrapTool(skippedTool, "host/short", "host_short").call(buildJsonObject {}, env)
        assertFalse(shortCalled)
        assertEquals("cached-by-hook", shortRes.text)

        // onCompactContext falls through null highPriority to lowPriority
        val summary = registry.onCompactContext(
            identity,
            listOf(protoMessage(ProtoRole.USER, protoTextPart("long history"))),
            "s1@1",
            "goal",
            4096L,
        )
        assertEquals("custom-summary-from-low", summary)

        // Recovery mode automatically disables all custom AgentHooks!
        recoveryMode = true
        assertTrue(registry.activeHooks().isEmpty())
        val untouched = registry.beforeModelRequest(identity, 0, baseReq)
        assertEquals("base", untouched.system)
        assertNull(registry.onCompactContext(identity, emptyList(), "ref", "goal", null))

        // Verify AgentRunLoop compaction hook end-to-end on real SQLite history
        recoveryMode = false
        val dir = Files.createTempDirectory("sdk-v2-compact").toFile()
        val budget = PluginExecutionBudget()
        try {
            val service = HostToolBridgeRoot(budget).initialize(
                policy = ApprovalPolicy(mode = { ApprovalMode.FULL_AUTO }),
                agentHooks = registry,
            ) { AndroidAgentStore.open(dir, BundledSQLiteDriver()) }
            val history = service.sessionStore!!.createHistory("compact-sess")
            try {
                history.append(0L, listOf(
                    protoMessage(ProtoRole.USER, protoTextPart("old " + "a".repeat(200))),
                    protoMessage(ProtoRole.ASSISTANT, protoTextPart("old reply " + "b".repeat(200))),
                    protoMessage(ProtoRole.USER, protoTextPart("new question")),
                ))
                var sawSummary = false
                val compactProvider = object : io.github.bytejuno.thetacore.agent.protocol.ModelProvider {
                    override fun executionMode(request: ProtoChatRequest) =
                        io.github.bytejuno.thetacore.agent.protocol.ModelExecutionMode.GENERATION_ONLY
                    override fun chat(
                        request: ProtoChatRequest,
                        auth: io.github.bytejuno.thetacore.agent.protocol.Credentials,
                    ) = kotlinx.coroutines.flow.flow {
                        sawSummary = request.messages.any { msg ->
                            msg.parts.filterIsInstance<ProtoContentPart.Text>().any { "custom-summary-from-low" in it.text }
                        }
                        emit(io.github.bytejuno.thetacore.agent.protocol.Events.started("c-1", request.model))
                        emit(io.github.bytejuno.thetacore.agent.protocol.Events.text(0, "compacted ok"))
                        emit(io.github.bytejuno.thetacore.agent.protocol.Events.end(0))
                        emit(io.github.bytejuno.thetacore.agent.protocol.Events.finished(
                            io.github.bytejuno.thetacore.agent.protocol.FinishReason.STOP,
                        ))
                    }
                }
                val tokenBudget = ContextBudget(
                    inputTokens = { req -> req.messages.sumOf { m -> m.parts.filterIsInstance<ProtoContentPart.Text>().sumOf { it.text.length.toLong() } } },
                    contextWindow = { 300L },
                    defaultOutputReserve = 50L,
                )
                val exec = LedgerToolExecutor(service.ledger, service.catalog.gate, emptyList(), service.runBridge())
                val loopResult = AgentRunLoop(
                    identity = RunIdentity("chain-c", "compact-sess", "run-c"),
                    target = io.github.bytejuno.thetacore.agent.run.ModelTarget("p", compactProvider, io.github.bytejuno.thetacore.agent.protocol.Credentials { "" }),
                    request = protoChatRequest("m") { maxOutputTokens = 50 },
                    history = history,
                    tools = exec,
                    budget = tokenBudget,
                    contextPolicy = ContextPolicy(goal = "answer", priorMessageCount = 2, autoCompactActiveRun = true),
                    hooks = registry,
                ).run()
                assertEquals(RunState.COMPLETED, loopResult.state)
                assertTrue("Expected AgentHook.onCompactContext summary to be injected", sawSummary)
            } finally {
                history.close()
                service.sessionStore.close()
            }
        } finally {
            budget.close()
            dir.deleteRecursively()
        }
    }

    @Test
    fun subagentTemplatesAndConcurrentOrchestrationShareBlobRefs(): Unit = runBlocking {
        val dir = Files.createTempDirectory("sdk-v2-subagents").toFile()
        val blobDir = File(dir, "shared-blobs")
        val budget = PluginExecutionBudget()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        try {
            lateinit var service: HostToolExecutionService
            val blobStore = HostBlobStore({ service })
            lateinit var inputBlob: BlobRef
            lateinit var outBlobA: BlobRef
            lateinit var outBlobB: BlobRef

            val startedA = CompletableDeferred<Unit>()
            val startedB = CompletableDeferred<Unit>()

            val subModelProvider = object : ModelProvider {
                override val id = "sub_engine"
                override val displayName = "Sub Engine"
                override suspend fun listModels(auth: Credentials) = listOf(modelInfo("sub-m"))
                override fun executionMode(request: ChatRequest) = ModelExecutionMode.GENERATION_ONLY
                override fun chat(request: ChatRequest, auth: Credentials): Flow<ModelEvent> = modelEventFlow {
                    val userText = request.messages.flatMap { it.parts.filterIsInstance<ContentPart.Text>() }
                        .joinToString(" ") { it.text }
                    val isA = "ALPHA" in userText
                    val isB = "BETA" in userText
                    if (isA) {
                        startedA.complete(Unit)
                        startedB.await()
                    } else if (isB) {
                        startedB.complete(Unit)
                        startedA.await()
                    }
                    started("sub-${UUID.randomUUID()}", request.model)
                    textDelta(0, "Sys=${request.system.orEmpty()}|Prompt=$userText")
                    partEnd(0)
                    val outBlob = if (isA) outBlobA else outBlobB
                    mediaPart(1, MediaKind.DOCUMENT, outBlob)
                    partEnd(1)
                    finished(FinishReason.STOP)
                }
            }

            val providerRegistry = PluginModelProviderRegistry(
                source = { listOf(BoundModelProvider("io.example.sub", subModelProvider)) },
                scope = scope,
            )
            providerRegistry.refresh()
            val providerId = providerRegistry.providers.value.single().connection.providerId
            providerRegistry.selectPluginModel(ModelRef(providerId, "sub-m"))

            val analystTemplate = object : SubagentTemplate {
                override val id = "analyst"
                override val displayName = "Analyst"
                override val description = "Analyzes datasets"
                override val systemPrompt = "ANALYST_ROLE"
                override val allowedTools = setOf("host/clock")
            }

            lateinit var sessionBridge: HostSessionBridge
            val subagentBridge = PluginSubagentBridge(bridgeProvider = { sessionBridge }, scope = scope)
            service = HostToolBridgeRoot(budget).initialize(
                policy = ApprovalPolicy(mode = { ApprovalMode.FULL_AUTO }),
                subagentTool = HostSubagentRunTool { sessionBridge },
            ) { AndroidAgentStore.open(dir, BundledSQLiteDriver()) }

            inputBlob = blobStore.putBytes("text/plain", "shared-context-data".toByteArray())
            outBlobA = blobStore.putBytes("text/plain", "result-from-subagent-A".toByteArray())
            outBlobB = blobStore.putBytes("text/plain", "result-from-subagent-B".toByteArray())
            sessionBridge = HostSessionBridge(
                serviceProvider = { service },
                blobStore = blobStore,
                resolveSnapshot = { _, _ -> providerRegistry.snapshotForActiveChat { error("missing") } },
                targetForSnapshot = { snapshot, reader -> snapshot.target(mediaReader = reader) },
                templateLookup = { id -> if (id == analystTemplate.id) analystTemplate else null },
            )

            subagentBridge.attachCatalog(service.catalog)
            val token = Any()
            subagentBridge.attachPlugin("io.example.sub", "1", token)
            subagentBridge.onRegistrationsChanged(
                "io.example.sub",
                token,
                listOf(RegisteredExtension(analystTemplate.id, analystTemplate, 1L)),
                closed = false,
            )
            subagentBridge.activatePlugin("io.example.sub", token)
            // Wait briefly for async catalog registration of subagent/analyst
            var attempts = 0
            while (service.catalog.registeredDefinitions().none { it.toolKey == "subagent/analyst" } && attempts++ < 50) {
                kotlinx.coroutines.delay(20)
            }
            assertTrue(service.catalog.registeredDefinitions().any { it.toolKey == "host/subagent_run" })
            assertTrue(service.catalog.registeredDefinitions().any { it.toolKey == "subagent/analyst" })

            // Execute concurrent fan-out via host/subagent_run tool with shared inputBlob
            val runTool = HostSubagentRunTool { sessionBridge }
            val batchArgs = buildJsonObject {
                putJsonArray("tasks") {
                    add(buildJsonObject {
                        put("prompt", "Run ALPHA")
                        put("template_id", "analyst")
                        putJsonArray("input_blobs") {
                            add(buildJsonObject {
                                put("id", inputBlob.id)
                                put("mimeType", inputBlob.mimeType)
                                put("sizeBytes", inputBlob.sizeBytes)
                            })
                        }
                    })
                    add(buildJsonObject {
                        put("prompt", "Run BETA")
                        put("system_prompt", "CUSTOM_BETA")
                    })
                }
            }
            val toolResult = runTool.call(batchArgs, ToolEnv("parent-run", "parent-sess", "call-1", false, { _, _ -> }))
            assertFalse(toolResult.isError)
            val resultsJson = toolResult.structured!!.jsonObject["results"]!!.jsonArray
            assertEquals(2, resultsJson.size)
            val firstOut = resultsJson[0].jsonObject["output"]!!.jsonPrimitive.content
            val secondOut = resultsJson[1].jsonObject["output"]!!.jsonPrimitive.content
            assertTrue(firstOut.contains("ANALYST_ROLE") && firstOut.contains("Run ALPHA"))
            assertTrue(secondOut.contains("CUSTOM_BETA") && secondOut.contains("Run BETA"))

            // Parent reads shared BlobRefs returned by both child subagents!
            val firstBlobs = resultsJson[0].jsonObject["blobs"]!!.jsonArray
            val secondBlobs = resultsJson[1].jsonObject["blobs"]!!.jsonArray
            val blobIdA = firstBlobs.first().jsonObject["id"]!!.jsonPrimitive.content
            val blobIdB = secondBlobs.first().jsonObject["id"]!!.jsonPrimitive.content
            assertEquals("result-from-subagent-A", blobStore.readBytes(blobRef(blobIdA, "text/plain", outBlobA.sizeBytes)).decodeToString())
            assertEquals("result-from-subagent-B", blobStore.readBytes(blobRef(blobIdB, "text/plain", outBlobB.sizeBytes)).decodeToString())

            // SessionBridge createSession & listSessions work against SQLite
            val createdId = sessionBridge.createSession("Orchestrated Session")
            val listed = sessionBridge.listSessions(20)
            assertTrue(listed.any { it.sessionId == createdId })

            // Deactivating plugin revokes subagent/analyst immediately
            subagentBridge.deactivatePlugin("io.example.sub", token)
            assertTrue(service.catalog.registeredDefinitions().none { it.toolKey == "subagent/analyst" })
            service.sessionStore?.close()
        } finally {
            scope.cancel()
            budget.close()
            dir.deleteRecursively()
        }
    }
}
