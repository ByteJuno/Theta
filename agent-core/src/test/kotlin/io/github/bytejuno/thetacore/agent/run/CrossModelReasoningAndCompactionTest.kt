package io.github.bytejuno.thetacore.agent.run

import io.github.bytejuno.thetacore.agent.ledger.*
import io.github.bytejuno.thetacore.agent.protocol.*
import io.github.bytejuno.thetacore.agent.protocol.MediaKind as ProtocolMediaKind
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
            assertNull(history.contextSummary()?.beforeEstimatedTokens)
            // A later oversized summary may incur usage, but must never replace the existing view.
            for (candidate in listOf(1000L, 1800L)) {
                val fixed = ContextBudget({ req -> if (req.messages.size == 1) candidate else 1000L }, { 16000L })
                val skipped = compactSessionContext(history, RunIdentity("chain-1", "session", "next-$candidate"),
                    target, chatRequest("m") { maxOutputTokens = 512 }, summaryModel, emptyList(), f.ledger,
                    fixed, "Quantum Q&A")
                assertTrue(skipped.noReduction)
                assertFalse(skipped.compacted)
                assertEquals(1512L, skipped.beforeEstimatedTokens)
                assertEquals(candidate + 512, skipped.afterEstimatedTokens)
                assertEquals(view, history.loadView())
                assertEquals(view.id, history.loadCheckpoint()?.id)
            }
            // Original 4 messages remain intact in durable history.
            assertEquals(4, history.snapshot().messages.size)
        }
    }

    @Test fun memoryBudgetDiagnosesImageAndCharOverflowsWithoutSecrets() {
        val fiveBigImages = (1..5).map { idx ->
            message(Role.USER, mediaPart(ProtocolMediaKind.IMAGE, blobRef("img-$idx", "image/jpeg", 1_000_000L)))
        }
        val imageRej = assertNotNull(RequestViewLimit().diagnose(fiveBigImages))
        assertEquals(RequestMemoryRejection.Kind.IMAGES, imageRej.kind)
        assertEquals(5, imageRej.imageCount)
        assertTrue(imageRej.summary().contains("Images: 5"))

        val hugeReplay = listOf(
            message(Role.USER, textPart("hi")),
            message(
                Role.ASSISTANT,
                reasoningPart("thought", replayData("openai-responses", "gpt-6.3", "R".repeat(30_000))),
                textPart("ok"),
            ),
        )
        val charRej = assertNotNull(RequestViewLimit(maxChars = 10_000L).diagnose(hugeReplay))
        assertEquals(RequestMemoryRejection.Kind.CHARS, charRej.kind)
        assertTrue(charRej.replayChars >= 30_000L)
        assertTrue(charRej.summary().contains("reasoning replay"))
        assertNull(RequestViewLimit(maxChars = 100_000L).diagnose(hugeReplay))
    }

    @Test fun trimMemoryInRequestViewEvictsOldestImagesAndStaleReasoningWithoutMutatingHistory() = runTest {
        val f = RunFixture()
        val folder = temp.newFolder("trim-mem-history").toPath()
        TestRunHistory.create(folder, "session", Durability.PROCESS_CRASH_ONLY).use { history ->
            // 5 turns × 1 MB image (= 5 MB raw > 3.76 MB ImagePayloadBudget) + stale reasoning replay > 8 KB char limit.
            val seed = buildList {
                for (i in 1..4) {
                    add(message(Role.USER, mediaPart(ProtocolMediaKind.IMAGE, blobRef("img-$i", "image/jpeg", 1_000_000L)), textPart("turn $i")))
                    add(
                        message(
                            Role.ASSISTANT,
                            reasoningPart("step $i", replayData("test-proto", "m", "X".repeat(4_000))),
                            textPart("reply $i"),
                        ),
                    )
                }
                add(message(Role.USER, mediaPart(ProtocolMediaKind.IMAGE, blobRef("img-5", "image/jpeg", 1_000_000L)), textPart("latest turn")))
            }
            history.append(0, seed)

            val seen = mutableListOf<ChatRequest>()
            val provider = object : ModelProvider {
                override fun executionMode(request: ChatRequest) = ModelExecutionMode.GENERATION_ONLY
                override fun supportsMediaInput(kind: ProtocolMediaKind, model: String) = true
                override fun canReplay(data: ReplayData, targetModel: String) = data.protocol == "test-proto"
                override fun chat(request: ChatRequest, auth: Credentials): Flow<ModelEvent> = flow {
                    seen += request
                    emit(Events.started("trim-ok", "m"))
                    emit(Events.text(0, "Handled cleanly"))
                    emit(Events.end(0))
                    emit(Events.finished(FinishReason.STOP))
                }
            }
            val executor = LedgerToolExecutor(f.ledger, f.gate, f.definitions, f.bridge, RunApprovals { Decision.ALLOW_ONCE })
            val result = AgentRunLoop(
                identity = RunIdentity("chain-trim", "session", "run-trim"),
                target = ModelTarget("p", provider, NoAuthCredentials),
                request = chatRequest("m") { tools = f.request().tools },
                history = history,
                tools = executor,
                requestViewLimit = RequestViewLimit(maxChars = 8_000L),
                contextPolicy = ContextPolicy(
                    goal = "latest turn",
                    priorMessageCount = 8,
                    trimMemoryInRequestView = true,
                ),
            ).run()

            assertEquals(RunState.COMPLETED, result.state)
            assertEquals(1, seen.size)
            val sent = seen.single()
            // Newest image (img-5) kept; oldest excess images evicted to placeholders so total fits 64 MiB peak.
            assertTrue(sent.messages.last().mediaParts().any { it.blob.id == "img-5" })
            assertTrue(sent.messages.first().mediaParts().isEmpty())
            assertTrue(sent.messages.first().parts.filterIsInstance<ContentPart.Text>().any { it.text.contains("omitted") })
            assertTrue(ImagePayloadBudget.admitsMessages(sent.messages))
            // Durable SQLite history still retains all 5 original user images untouched.
            assertEquals(5, history.snapshot().messages.sumOf { it.mediaParts().size })
        }
    }

    @Test fun manualCompactionFallsBackOnOversizedImagesAndClearsPausedResult() = runTest {
        val f = RunFixture()
        val folder = temp.newFolder("manual-compact-images").toPath()
        TestRunHistory.create(folder, "session", Durability.PROCESS_CRASH_ONLY).use { history ->
            history.append(
                0,
                listOf(
                    message(Role.USER, mediaPart(ProtocolMediaKind.IMAGE, blobRef("huge-1", "image/png", 5_000_000L)), textPart("Look at this")),
                    message(Role.ASSISTANT, textPart("I saw the screenshot")),
                    message(Role.USER, textPart("Continue")),
                ),
            )
            history.saveChatResult(RunResult(RunState.PAUSED, "Request memory budget exceeded; checkpoint required", 4, 4))
            val nonVisionProvider = object : ModelProvider {
                override fun executionMode(request: ChatRequest) = ModelExecutionMode.GENERATION_ONLY
                override fun supportsMediaInput(kind: ProtocolMediaKind, model: String) = false
                override fun chat(request: ChatRequest, auth: Credentials): Flow<ModelEvent> = flow {
                    emit(Events.started("sum-img", "m"))
                    emit(Events.text(0, "Summary: reviewed earlier screenshot and continued."))
                    emit(Events.end(0))
                    emit(Events.finished(FinishReason.STOP))
                }
            }
            val target = ModelTarget("p", nonVisionProvider, NoAuthCredentials)
            val budget = ContextBudget({ req -> req.messages.sumOf { it.parts.size.toLong() * 50L } + 50L }, { 16_000L })
            val summaryModel = SummaryModel(
                target,
                chatRequest("m") { toolChoice = ToolChoice.None; maxOutputTokens = 512 },
                budget,
            )
            val result = compactSessionContext(
                disk = history,
                identity = RunIdentity("chain-img", "session", "compact-img"),
                target = target,
                request = chatRequest("m") { maxOutputTokens = 512 },
                summaryModel = summaryModel,
                definitions = emptyList(),
                ledger = f.ledger,
                budget = budget,
                goal = "Continue",
            )
            assertTrue(result.compacted)
            history.clearCompactedPauseResult()
            assertNull(history.chatResult())
            assertEquals("VIEW", history.checkpointInfo()?.kind)
            assertEquals(3, history.snapshot().messages.size)
            val summary = requireNotNull(history.contextSummary())
            assertTrue(summary.text.contains("reviewed earlier screenshot"))
            assertEquals(result.summarizedMessages, summary.coveredMessages)
            assertEquals(3 - result.summarizedMessages, summary.remainingMessages)
            assertEquals(result.beforeEstimatedTokens, summary.beforeEstimatedTokens)
            assertEquals(result.afterEstimatedTokens, summary.afterEstimatedTokens)
            assertTrue(summary.beforeEstimatedTokens != null && summary.afterEstimatedTokens != null)
        }
        TestRunHistory.open(folder, Durability.PROCESS_CRASH_ONLY).use { reopened ->
            val original = requireNotNull(reopened.contextSummary())
            assertTrue(original.beforeEstimatedTokens != null && original.afterEstimatedTokens != null)
            val previous = requireNotNull(reopened.loadView())
            reopened.saveCheckpoint(previous.copy(id = "replacement", summary = "Updated summary"))
            val updated = requireNotNull(reopened.contextSummary())
            assertEquals("Updated summary", updated.text)
            assertNull(updated.beforeEstimatedTokens)
            assertNull(updated.afterEstimatedTokens)
            reopened.append(reopened.revision(), listOf(message(Role.ASSISTANT, textPart("Next reply"))))
            assertEquals(updated.copy(remainingMessages = updated.remainingMessages + 1), reopened.contextSummary())
        }
    }
}
