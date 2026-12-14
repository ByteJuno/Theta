package io.github.bytejuno.thetacore.agent.run

import io.github.bytejuno.thetacore.agent.ledger.*
import io.github.bytejuno.thetacore.agent.protocol.*
import io.github.bytejuno.thetacore.agent.provider.openai.*
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.test.runTest
import org.junit.Rule
import org.junit.rules.TemporaryFolder
import kotlin.test.*

class CrossModelReasoningAndCompactionTest {
    @get:Rule val temp = TemporaryFolder()

    private class FirstModelProvider : ModelProvider {
        private var turn = 0
        override fun executionMode(request: ChatRequest) = ModelExecutionMode.GENERATION_ONLY
        override fun canReplay(data: ReplayData, targetModel: String): Boolean =
            data.protocol == "first-model" && data.model == targetModel
        override fun chat(request: ChatRequest, auth: Credentials): Flow<ModelEvent> = flow {
            val replay = replayData("first-model", "deepseek-r1", """{"v":1,"text":"chain-of-thought"}""")
            if (turn++ == 0) {
                emit(Events.started("r1", "deepseek-r1"))
                emit(Events.reasoning(0, "Checking clock first"))
                emit(Events.end(0, replay))
                emit(Events.toolStart(1, "call_1", "clock"))
                emit(Events.toolDelta(1, "{}"))
                emit(Events.end(1))
                emit(Events.finished(FinishReason.TOOL_CALLS))
            } else {
                emit(Events.started("r2", "deepseek-r1"))
                emit(Events.reasoning(0, "Got time"))
                emit(Events.end(0, replay))
                emit(Events.text(1, "It is 12:00"))
                emit(Events.end(1))
                emit(Events.finished(FinishReason.STOP))
            }
        }
    }

    private class CapturingStrictProvider(private val targetModel: String) : ModelProvider {
        val seenRequests = mutableListOf<ChatRequest>()
        override fun executionMode(request: ChatRequest) = ModelExecutionMode.GENERATION_ONLY
        override fun canReplay(data: ReplayData, targetModel: String): Boolean =
            data.protocol == "strict" && data.model == targetModel
        override fun canReplayMessage(message: Message, targetModel: String): Boolean =
            super.canReplayMessage(message, targetModel) &&
                message.parts.none { it is ContentPart.Reasoning && (it.replay == null || !canReplay(it.replay!!, targetModel)) }
        override fun chat(request: ChatRequest, auth: Credentials): Flow<ModelEvent> = flow {
            seenRequests += request
            emit(Events.started("resp-2", targetModel))
            emit(Events.text(0, "Continued smoothly on $targetModel"))
            emit(Events.end(0))
            emit(Events.finished(FinishReason.STOP))
        }
    }

    @Test fun `dropIncompatibleReasoning lets cross-model turns continue without checkpoint deadlock`() = runTest {
        val f = RunFixture(listOf(testDefinition("clock")))
        val folder = temp.newFolder("cross-model").toPath()
        TestRunHistory.create(folder, "session", Durability.PROCESS_CRASH_ONLY).use { history ->
            history.append(0, listOf(message(Role.USER, textPart("What time is it?"))))
            val executor1 = LedgerToolExecutor(f.ledger, f.gate, f.definitions, f.bridge, RunApprovals { Decision.ALLOW_ONCE })
            val firstResult = AgentRunLoop(
                identity = RunIdentity("chain-1", "session", "run-1"),
                target = ModelTarget("first", FirstModelProvider(), NoAuthCredentials),
                request = chatRequest("deepseek-r1") { tools = f.request().tools },
                history = history,
                tools = executor1,
                contextPolicy = ContextPolicy("Check time"),
            ).run()
            assertEquals(RunState.COMPLETED, firstResult.state)

            val rev = history.revision()
            history.append(rev, listOf(message(Role.USER, textPart("Follow up on another model"))))

            val targetProvider = CapturingStrictProvider("gpt-new")
            val executor2 = LedgerToolExecutor(f.ledger, f.gate, f.definitions, f.bridge, RunApprovals { Decision.ALLOW_ONCE })
            val secondResult = AgentRunLoop(
                identity = RunIdentity("chain-2", "session", "run-2"),
                target = ModelTarget("new-provider", targetProvider, NoAuthCredentials),
                request = chatRequest("gpt-new") { tools = f.request().tools },
                history = history,
                tools = executor2,
                contextPolicy = ContextPolicy("Follow up", dropIncompatibleReasoning = true),
            ).run()
            assertEquals(RunState.COMPLETED, secondResult.state)
            assertEquals(1, targetProvider.seenRequests.size)
            val sentMessages = targetProvider.seenRequests.single().messages
            assertTrue(sentMessages.flatMap { it.parts }.none { it is ContentPart.Reasoning })
            // ToolCall and ToolResult pairing remains 100% intact.
            assertEquals(1, sentMessages.flatMap { it.parts }.count { it is ContentPart.ToolCall })
            assertEquals(1, sentMessages.flatMap { it.parts }.count { it is ContentPart.ToolResult })
            // Original SQLite history still preserves the original reasoning parts untouched.
            assertEquals(2, history.snapshot().messages.flatMap { it.parts }.count { it is ContentPart.Reasoning })
        }
    }

    @Test fun `short target compacts foreign replay using encodable estimates and retains the latest input`() = runTest {
        val f = RunFixture()
        val folder = temp.newFolder("short-target").toPath()
        TestRunHistory.create(folder, "session", Durability.PROCESS_CRASH_ONLY).use { history ->
            val replay = replayData("old", "large", "foreign")
            history.append(0, listOf(message(Role.USER, textPart("old task")),
                message(Role.ASSISTANT, reasoningPart("summary", replay), textPart("x".repeat(5000))),
                message(Role.USER, textPart("continue here"))))
            val provider = CapturingStrictProvider("small")
            val hooks = object : AgentRunHooks {
                override val hasCompactionHook = true
                override suspend fun onCompactContext(identity: RunIdentity, messages: List<Message>,
                    reference: String, goal: String, contextWindowTokens: Long?) = "Old task completed"
            }
            val budget = ContextBudget({ request ->
                val parts = request.messages.flatMap { it.parts }
                check(parts.none { it.replay != null }) { "Cannot encode foreign metadata" }
                parts.filterIsInstance<ContentPart.Text>().sumOf { it.text.length.toLong() }
            }, { 1024L }, 128L)
            val result = AgentRunLoop(RunIdentity("chain", "session", "small-run"),
                ModelTarget("small-provider", provider, NoAuthCredentials), chatRequest("small") { tools = f.request().tools }, history,
                LedgerToolExecutor(f.ledger, f.gate, f.definitions, f.bridge, RunApprovals { Decision.ALLOW_ONCE }),
                budget = budget, hooks = hooks,
                contextPolicy = ContextPolicy("continue", priorMessageCount = 2, dropIncompatibleReasoning = true)
            ).run()
            assertEquals(RunState.COMPLETED, result.state)
            val sent = provider.seenRequests.single().messages
            assertEquals(2, sent.size)
            assertEquals("continue here", (sent.last().parts.single() as ContentPart.Text).text)
            assertEquals(2, history.loadView()?.sourceCount)
            assertEquals("foreign", history.snapshot().messages[1].parts.first().replay?.payload)
        }
    }

    @Test fun `manual context compaction writes derived VIEW without altering source history`() = runTest {
        val f = RunFixture()
        val folder = temp.newFolder("manual-compact").toPath()
        TestRunHistory.create(folder, "session", Durability.PROCESS_CRASH_ONLY).use { history ->
            history.append(
                0,
                listOf(
                    message(Role.USER, textPart("Explain quantum computing in detail")),
                    message(Role.ASSISTANT, textPart("Quantum computing uses qubits and superposition.")),
                    message(Role.USER, textPart("Now explain error correction")),
                    message(Role.ASSISTANT, textPart("Quantum error correction encodes logical qubits across physical qubits.")),
                ),
            )
            val summarizerProvider = object : ModelProvider {
                override fun executionMode(request: ChatRequest) = ModelExecutionMode.GENERATION_ONLY
                override fun chat(request: ChatRequest, auth: Credentials): Flow<ModelEvent> = flow {
                    emit(Events.started("sum-1", "m"))
                    emit(Events.text(0, "Summary: discussed quantum computing basics."))
                    emit(Events.end(0))
                    emit(Events.finished(FinishReason.STOP))
                }
            }
            val target = ModelTarget("p", summarizerProvider, NoAuthCredentials)
            val budget = ContextBudget({ req -> req.messages.sumOf { it.parts.size.toLong() * 50L } + 50L }, { 16_000L })
            val summaryModel = SummaryModel(
                target,
                chatRequest("m") {
                    toolChoice = ToolChoice.None
                    maxOutputTokens = 512
                },
                budget,
            )
            val result = compactSessionContext(
                disk = history,
                identity = RunIdentity("chain-1", "session", "compact-1"),
                target = target,
                request = chatRequest("m"),
                summaryModel = summaryModel,
                definitions = emptyList(),
                ledger = f.ledger,
                budget = budget,
                goal = "Quantum Q&A",
            )
            assertTrue(result.compacted)
            assertEquals(3, result.summarizedMessages)
            val view = assertNotNull(history.loadView())
            assertEquals("VIEW", view.kind)
            assertTrue(view.summary!!.contains("quantum computing basics"))
            // Original 4 messages remain intact in durable history.
            assertEquals(4, history.snapshot().messages.size)
        }
    }
}
