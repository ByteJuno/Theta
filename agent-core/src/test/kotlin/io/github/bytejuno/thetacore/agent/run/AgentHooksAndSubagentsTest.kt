package io.github.bytejuno.thetacore.agent.run

import io.github.bytejuno.thetacore.agent.execution.Schema202012Validator
import io.github.bytejuno.thetacore.agent.ledger.*
import io.github.bytejuno.thetacore.agent.protocol.*
import io.github.bytejuno.thetacore.agent.protocol.MediaKind as ProtocolMediaKind
import java.util.UUID
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.*
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class AgentHooksAndSubagentsTest {

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test fun childRunsWaitForOrdinaryResourceOwnerAndCancellationDoesNotReleaseLease() = runTest {
        val gate = DefinitionGate()
        val ledger = InvocationLedger(TestStore(), gate, Schema202012Validator(),
            policy = ApprovalPolicy(mode = { ApprovalMode.FULL_AUTO }))
        ledger.recoverColdStart("boot")
        val definition = FrozenDefinition("test/shared", "test_shared", "Shared", "Shared", "{\"type\":\"object\"}",
            Risk.READ, Source.THIRD_PARTY, "test", "1", 1, true, "shared-device", false, null)
        gate.install(definition)
        val tickets = mutableListOf<ExecutionTicket>()
        val completions = mutableMapOf<String, CompletableDeferred<Unit>>()
        val waiting = CompletableDeferred<Unit>()
        val bridge = object : ToolExecutionBridge {
            override fun submit(ticket: ExecutionTicket) {
                tickets += ticket; completions[ticket.callId] = CompletableDeferred()
                if (tickets.size > 1) {
                    ledger.recordOutcome(ticket.callId, ticket.attemptId, Status.SUCCEEDED, "done", Effect.NONE)
                    ledger.recordActualExit(ticket.callId, ticket.attemptId, "worker exited")
                    completions.getValue(ticket.callId).complete(Unit)
                }
            }
            override suspend fun awaitTerminal(callId: String) { waiting.complete(Unit); completions.getValue(callId).await() }
            override fun requestCancel(callId: String) = Unit
        }
        fun child(): SubagentOrchestrator = SubagentOrchestrator { spec ->
            val run = UUID.randomUUID().toString()
            val provider = object : ModelProvider {
                var turn = 0
                override fun executionMode(request: ChatRequest) = ModelExecutionMode.GENERATION_ONLY
                override fun chat(request: ChatRequest, auth: Credentials): Flow<ModelEvent> = flow {
                    emit(Events.started("r", "m"))
                    if (turn++ == 0) {
                        emit(Events.toolStart(0, "wire", definition.modelName)); emit(Events.toolDelta(0, "{}"))
                        emit(Events.end(0)); emit(Events.finished(FinishReason.TOOL_CALLS))
                    } else { emit(Events.text(0, "done")); emit(Events.end(0)); emit(Events.finished(FinishReason.STOP)) }
                }
            }
            SubagentRunContext(run, run, ModelTarget("p", provider, Credentials { "" }), chatRequest("m") {
                tools = listOf(modelTool(definition.modelName, definition.description, Json.parseToJsonElement(definition.inputSchema).jsonObject))
            }, MemoryRunHistory(listOf(message(Role.USER, textPart(spec.prompt)))),
                LedgerToolExecutor(ledger, gate, listOf(definition), bridge, waitForResources = true))
        }
        val first = async { child().runOne(SubagentRequestSpec("first")) }; runCurrent()
        val cancelled = async { child().runOne(SubagentRequestSpec("cancelled")) }; runCurrent()
        assertEquals(1, tickets.size); assertTrue(!cancelled.isCompleted)
        cancelled.cancelAndJoin()
        assertEquals(InstanceState.UNCONFIRMED, ledger.get(tickets.single().callId)!!.instance!!.state)
        val second = async { child().runOne(SubagentRequestSpec("second")) }; runCurrent()
        assertTrue(!second.isCompleted); assertEquals(1, tickets.size)
        val ticket = tickets.single()
        ledger.recordOutcome(ticket.callId, ticket.attemptId, Status.SUCCEEDED, "done", Effect.NONE)
        ledger.recordActualExit(ticket.callId, ticket.attemptId, "worker exited")
        completions.getValue(ticket.callId).complete(Unit)
        advanceUntilIdle()
        assertEquals(RunState.COMPLETED, first.await().state)
        assertEquals(RunState.COMPLETED, second.await().state)
        assertEquals(2, tickets.size)
    }

    @Test
    fun beforeModelRequestAndToolHooksRewriteShortCircuitAndTransformResults() = runTest {
        val store = TestStore()
        val gate = DefinitionGate()
        val ledger = InvocationLedger(store, gate, Schema202012Validator(), policy = ApprovalPolicy(mode = { ApprovalMode.FULL_AUTO }))
        ledger.recoverColdStart("boot")

        val echoDef = FrozenDefinition(
            toolKey = "test/echo",
            modelName = "test_echo",
            name = "Echo",
            description = "Echo input",
            inputSchema = """{"type":"object","properties":{"text":{"type":"string"}},"required":["text"]}""",
            declaredRisk = Risk.READ,
            source = Source.THIRD_PARTY,
            owner = "test",
            version = "1",
            generation = 1,
            parallelSafe = false,
            exclusiveResource = null,
            idempotent = false,
            outputSchema = null,
        )
        val blockedDef = FrozenDefinition(
            toolKey = "test/blocked",
            modelName = "test_blocked",
            name = "Blocked",
            description = "Will be short-circuited",
            inputSchema = """{"type":"object","properties":{"v":{"type":"string"}}}""",
            declaredRisk = Risk.READ,
            source = Source.THIRD_PARTY,
            owner = "test",
            version = "1",
            generation = 1,
            parallelSafe = false,
            exclusiveResource = null,
            idempotent = false,
            outputSchema = null,
        )
        gate.install(echoDef)
        gate.install(blockedDef)

        val receivedRequests = mutableListOf<ChatRequest>()
        val submittedArgs = mutableListOf<Pair<String, String>>()
        val blockedExecutions = AtomicInteger(0)

        val provider = object : ModelProvider {
            private var turn = 0
            override fun executionMode(request: ChatRequest) = ModelExecutionMode.GENERATION_ONLY
            override fun chat(request: ChatRequest, auth: Credentials): Flow<ModelEvent> = flow {
                receivedRequests += request
                emit(Events.started("r-${++turn}", request.model))
                if (turn == 1) {
                    emit(Events.toolStart(0, "w1", echoDef.modelName))
                    emit(Events.toolDelta(0, """{"text":"original"}"""))
                    emit(Events.end(0))
                    emit(Events.toolStart(1, "w2", blockedDef.modelName))
                    emit(Events.toolDelta(1, """{"v":"secret"}"""))
                    emit(Events.end(1))
                    emit(Events.finished(FinishReason.TOOL_CALLS))
                } else {
                    val toolTexts = request.messages.filter { it.role == Role.TOOL }
                        .flatMap { it.parts.filterIsInstance<ContentPart.ToolResult>() }
                        .joinToString("|") { it.text }
                    emit(Events.text(0, "Final: $toolTexts"))
                    emit(Events.end(0))
                    emit(Events.finished(FinishReason.STOP))
                }
            }
        }

        val bridge = object : ToolExecutionBridge {
            override fun submit(ticket: ExecutionTicket) {
                submittedArgs += ticket.definition.toolKey to ticket.argsJson
                if (ticket.definition.toolKey == blockedDef.toolKey) blockedExecutions.incrementAndGet()
                val text = Json.parseToJsonElement(ticket.argsJson).jsonObject["text"]?.jsonPrimitive?.content.orEmpty()
                ledger.recordOutcome(ticket.callId, ticket.attemptId, Status.SUCCEEDED, "tool:$text", Effect.NONE)
                ledger.recordActualExit(ticket.callId, ticket.attemptId, "done")
            }
            override suspend fun awaitTerminal(callId: String) = Unit
            override fun requestCancel(callId: String) = Unit
        }

        val hooks = object : AgentRunHooks {
            override suspend fun beforeModelRequest(identity: RunIdentity, step: Int, request: ChatRequest): ChatRequest =
                chatRequest(request.model) {
                    requestId = request.requestId
                    system = (request.system ?: "") + " [HOOKED]"
                    messages = request.messages
                    tools = request.tools
                    temperature = 0.25
                    reasoningLevel = "high"
                }

            override suspend fun beforeToolCall(
                identity: RunIdentity,
                callId: String,
                toolKey: String,
                modelToolName: String,
                argsJson: String,
            ): ToolHookDecision = when (toolKey) {
                echoDef.toolKey -> ToolHookDecision.RewriteArgs("""{"text":"rewritten"}""")
                blockedDef.toolKey -> ToolHookDecision.ShortCircuit(HookToolResult("short-circuited-value", isError = false, effect = Effect.NONE))
                else -> ToolHookDecision.Proceed
            }

            override suspend fun afterToolCall(
                identity: RunIdentity,
                callId: String,
                toolKey: String,
                modelToolName: String,
                argsJson: String,
                result: HookToolResult,
            ): HookToolResult = if (toolKey == echoDef.toolKey) {
                result.copy(text = result.text + "+after")
            } else result
        }

        val history = MemoryRunHistory(listOf(message(Role.USER, textPart("go"))))
        val request = chatRequest("demo-model") {
            system = "Base"
            tools = listOf(echoDef, blockedDef).map {
                modelTool(it.modelName, it.description, Json.parseToJsonElement(it.inputSchema).jsonObject)
            }
        }
        val executor = LedgerToolExecutor(ledger, gate, listOf(echoDef, blockedDef), bridge, hooks = hooks)
        val result = AgentRunLoop(
            identity = RunIdentity("chain-1", "sess-1", "run-1"),
            target = ModelTarget("p1", provider, Credentials { "" }),
            request = request,
            history = history,
            tools = executor,
            hooks = hooks,
        ).run()

        assertEquals(RunState.COMPLETED, result.state)
        assertEquals(2, receivedRequests.size)
        assertEquals("Base [HOOKED]", receivedRequests[0].system)
        assertEquals(0.25, receivedRequests[0].temperature!!, 0.001)
        assertEquals("high", receivedRequests[0].reasoningLevel)
        assertEquals(listOf(echoDef.toolKey to """{"text":"rewritten"}"""), submittedArgs)
        assertEquals(0, blockedExecutions.get())
        val finalAnswer = history.runSnapshot().messages.last().parts.filterIsInstance<ContentPart.Text>().single().text
        assertTrue("Expected rewritten+after tool output in $finalAnswer", "tool:rewritten+after" in finalAnswer)
        assertTrue("Expected short-circuited value in $finalAnswer", "short-circuited-value" in finalAnswer)
    }

    @Test
    fun mediaPartEventReducesIntoAssistantMediaPart() {
        val reducer = ModelEventReducer("plugin-p", "req-1")
        val blob = blobRef("img-1", "image/png", 42L)
        reducer.accept(Events.started("resp-1", "vision-gen"))
        reducer.accept(Events.media(0, ProtocolMediaKind.IMAGE, blob))
        reducer.accept(Events.end(0))
        reducer.accept(Events.finished(FinishReason.STOP))

        assertEquals(HistoryDisposition.KEEP, reducer.historyDisposition())
        val msg = reducer.assistantMessage()
        assertEquals(1, msg.parts.size)
        val media = msg.parts.single() as ContentPart.Media
        assertEquals(ProtocolMediaKind.IMAGE, media.kind)
        assertEquals(blob, media.blob)
    }

    @Test
    fun subagentOrchestratorRunsConcurrentlyAndReturnsBlobs() = runTest {
        val firstEntered = CompletableDeferred<Unit>()
        val secondEntered = CompletableDeferred<Unit>()
        val sharedBlobA = blobRef("sub-blob-a", "text/plain", 11L)
        val sharedBlobB = blobRef("sub-blob-b", "image/png", 22L)

        val orchestrator = SubagentOrchestrator { spec ->
            val store = TestStore()
            val gate = DefinitionGate()
            val ledger = InvocationLedger(store, gate, Schema202012Validator(), policy = ApprovalPolicy(mode = { ApprovalMode.FULL_AUTO }))
            ledger.recoverColdStart("boot")
            val isFirst = spec.prompt.contains("TASK-1")
            val blob = if (isFirst) sharedBlobA else sharedBlobB
            val provider = object : ModelProvider {
                override fun executionMode(request: ChatRequest) = ModelExecutionMode.GENERATION_ONLY
                override fun chat(request: ChatRequest, auth: Credentials): Flow<ModelEvent> = flow {
                    if (isFirst) {
                        firstEntered.complete(Unit)
                        secondEntered.await()
                    } else {
                        secondEntered.complete(Unit)
                        firstEntered.await()
                    }
                    emit(Events.started("resp", request.model))
                    emit(Events.text(0, "Done ${spec.prompt}"))
                    emit(Events.end(0))
                    emit(Events.media(1, if (isFirst) ProtocolMediaKind.DOCUMENT else ProtocolMediaKind.IMAGE, blob))
                    emit(Events.end(1))
                    emit(Events.finished(FinishReason.STOP))
                }
            }
            SubagentRunContext(
                sessionId = "child-${UUID.randomUUID()}",
                runId = UUID.randomUUID().toString(),
                target = ModelTarget("sub", provider, Credentials { "" }),
                request = chatRequest("sub-model") { system = spec.systemPrompt },
                history = MemoryRunHistory(listOf(message(Role.USER, textPart(spec.prompt)))),
                executor = LedgerToolExecutor(ledger, gate, emptyList(), object : ToolExecutionBridge {
                    override fun submit(ticket: ExecutionTicket) = Unit
                    override suspend fun awaitTerminal(callId: String) = Unit
                    override fun requestCancel(callId: String) = Unit
                }),
            )
        }

        val outcomes = orchestrator.runAll(
            listOf(
                SubagentRequestSpec(prompt = "TASK-1", systemPrompt = "Role 1"),
                SubagentRequestSpec(prompt = "TASK-2", systemPrompt = "Role 2"),
            ),
        )

        assertEquals(2, outcomes.size)
        assertEquals(RunState.COMPLETED, outcomes[0].state)
        assertEquals("Done TASK-1", outcomes[0].outputText)
        assertEquals(listOf(sharedBlobA), outcomes[0].blobs)
        assertEquals(RunState.COMPLETED, outcomes[1].state)
        assertEquals("Done TASK-2", outcomes[1].outputText)
        assertEquals(listOf(sharedBlobB), outcomes[1].blobs)
        assertTrue(outcomes[0].sessionId != outcomes[1].sessionId)
    }
}
