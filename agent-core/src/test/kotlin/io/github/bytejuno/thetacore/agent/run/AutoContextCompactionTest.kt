package io.github.bytejuno.thetacore.agent.run

import io.github.bytejuno.thetacore.agent.ledger.*
import io.github.bytejuno.thetacore.agent.protocol.*
import kotlinx.coroutines.test.runTest
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import kotlin.test.*

class AutoContextCompactionTest {
    @get:Rule val temporary = TemporaryFolder()
    private val root get() = temporary.root.toPath()
    private val durability = Durability.PROCESS_CRASH_ONLY
    private val identity = RunIdentity("chain", "session", "run")

    private fun user(text: String) = message(Role.USER, textPart(text))

    private fun cost(r: ChatRequest): Long = (r.system?.length ?: 0).toLong() +
        r.tools.sumOf { it.name.length + it.description.length + it.inputSchema.toString().length } +
        r.messages.sumOf { m ->
            m.parts.sumOf { p ->
                when (p) {
                    is ContentPart.Text -> p.text.length.toLong()
                    is ContentPart.Media -> 4096L + (p.blob.sizeBytes / 128L)
                    is ContentPart.Opaque -> 0
                    is ContentPart.Reasoning -> (p.summary?.length ?: 0).toLong() + (p.replay?.payload?.length ?: 0)
                    is ContentPart.ToolCall -> p.argsJson.length.toLong() + p.name.length
                    is ContentPart.ToolResult -> p.text.length.toLong()
                }
            }
        }

    private fun budget(window: Long?) = ContextBudget(::cost, { window })

    private fun summaryModel(provider: ModelProvider, window: Long = 20_000L) =
        SummaryModel(
            ModelTarget("summary", provider, Credentials { "test" }),
            chatRequest("m") {
                toolChoice = ToolChoice.None
                maxOutputTokens = 100
            },
            budget(window),
        )

    private fun toolCallStep(callNum: Int, payload: String): List<ModelEvent> = listOf(
        Events.started("step-$callNum", "m"),
        Events.toolStart(0, "w$callNum", "read_info"),
        Events.toolDelta(0, """{"query":"$payload"}"""),
        Events.end(0),
        Events.finished(FinishReason.TOOL_CALLS),
    )

    private fun finalAnswer(text: String = "all done"): List<ModelEvent> = listOf(
        Events.started("final", "m"),
        Events.text(0, text),
        Events.end(0),
        Events.finished(FinishReason.STOP),
    )

    @Test fun priorOnlyCompactionAdvancesTheSavedViewWithoutResendingItsOriginalPrefix() = runTest {
        val fixture = RunFixture()
        val main = ScriptProvider(listOf(finalAnswer("answer1"), finalAnswer("answer2")))
        val summaries = ScriptProvider(listOf(finalAnswer("first digest"), finalAnswer("updated digest")))
        val old = "ORIGINAL_PREFIX_45" + "x".repeat(2400)
        val delta = "NEW_DELTA_84" + "y".repeat(2100)
        TestRunHistory.create(root.resolve("incremental-prior"), "session", durability).use { history ->
            suspend fun turn(id: RunIdentity, prior: Int) {
                val result = AgentRunLoop(id, ModelTarget("provider", main, Credentials { "test" }),
                    fixture.request(), history, LedgerToolExecutor(fixture.ledger, fixture.gate, fixture.definitions,
                        fixture.bridge, RunApprovals { Decision.ALLOW_ONCE }), fixture.journal, budget = budget(1500L),
                    contextPolicy = ContextPolicy("work", prior, summaryModel(summaries), autoCompactActiveRun = false)).run()
                assertEquals(RunState.COMPLETED, result.state, result.reason)
            }
            history.append(0, listOf(user("initial"), message(Role.ASSISTANT, textPart(old)), user("task1")))
            turn(identity, 2)
            history.append(history.revision(), listOf(user("follow up"), message(Role.ASSISTANT, textPart(delta)), user("task2")))
            turn(identity.copy(taskChainId = "chain2", runId = "run2"), 6)
            assertEquals(2, summaries.requests.size)
            val sent = summaries.requests.last().messages.flatMap { it.parts }.filterIsInstance<ContentPart.Text>()
                .joinToString { it.text }
            assertContains(sent, "first digest")
            assertContains(sent, "NEW_DELTA_84")
            assertFalse(sent.contains("ORIGINAL_PREFIX_45"))
            assertFalse(sent.contains("task2"))
            assertEquals(user("task2"), main.requests.last().messages.last())
            val summary = assertNotNull(history.contextSummary())
            assertEquals(6, summary.coveredMessages)
            assertEquals(2, summary.remainingMessages)
            assertTrue(assertNotNull(summary.beforeEstimatedTokens) > assertNotNull(summary.afterEstimatedTokens))
            assertEquals(CompactionStatus.SUCCEEDED, history.compactionStatus()?.status)
            assertEquals(8, history.snapshot().messages.size)
            assertEquals(old, (history.snapshot().messages[1].parts.single() as ContentPart.Text).text)
        }
    }

    @Test fun hardMemoryPressureRetainsReservationOnProtocolFailure() = runTest {
        val fixture = RunFixture()
        val main = ScriptProvider(listOf(finalAnswer()))
        val summaries = ScriptProvider(listOf(listOf(Events.started("broken", "m"),
            Events.failed(modelError(ModelErrorCode.PROTOCOL, "broken stream")))))
        TestRunHistory.create(root.resolve("hard-memory"), "session", durability).use { history ->
            val original = listOf(user("old"), message(Role.ASSISTANT, textPart("answer")), user("now"))
            history.append(0, original)
            val result = AgentRunLoop(identity, ModelTarget("provider", main, Credentials { "test" }),
                fixture.request(), history, LedgerToolExecutor(fixture.ledger, fixture.gate, fixture.definitions,
                    fixture.bridge, RunApprovals { Decision.ALLOW_ONCE }), fixture.journal,
                budget = budget(1000000L), requestViewLimit = RequestViewLimit(maxMessages = 2),
                contextPolicy = ContextPolicy("task", 2, summaryModel(summaries), autoCompactActiveRun = true,
                    measuredProactive = true)).run()
            assertEquals(RunState.PAUSED, result.state)
            assertTrue(result.reason.endsWith("(memory)"))
            assertEquals("SUMMARY_RESERVED", history.loadCheckpoint()?.pauseClass)
            assertTrue(main.requests.isEmpty())
            assertEquals(original, history.snapshot().messages)
        }
    }

    @Test fun measuredPressureAndFailedOptionalSummaryDoNotReplayTools() = runTest {
        for (input in listOf(null, 392660L, 849950L, 860000L)) {
            val fixture = RunFixture(definitions = listOf(testDefinition("read_info")))
            var submitted = 0
            fixture.onSubmit = { ticket ->
                submitted++
                fixture.ledger.complete(ticket.callId, ticket.attemptId, Status.SUCCEEDED, "ok")
            }
            fun step(n: Int) = toolCallStep(n, "query$n").toMutableList().apply {
                if (input != null) add(size - 1, Events.usage(tokenUsage(inputTokens = input)))
            }
            val main = ScriptProvider(listOf(step(1), step(2), finalAnswer()))
            val summaries = ScriptProvider(listOf(listOf(Events.started("short", "m"), Events.text(0, "partial"),
                Events.failed(modelError(ModelErrorCode.PROTOCOL, "broken stream")))))
            TestRunHistory.create(root.resolve("measured-$input"), "session", durability).use { history ->
                history.append(0, listOf(user("history"), message(Role.ASSISTANT, textPart("old")), user("now")))
                val result = AgentRunLoop(identity, ModelTarget("provider", main, Credentials { "test" }),
                    fixture.request(), history, LedgerToolExecutor(fixture.ledger, fixture.gate, fixture.definitions,
                        fixture.bridge, RunApprovals { Decision.ALLOW_ONCE }), fixture.journal,
                    budget = ContextBudget({ 900000L }, { 1000000L }), limits = RunLimits(maxSteps = 20, maxRetries = 12),
                    contextPolicy = ContextPolicy("task", 2, summaryModel(summaries), autoCompactActiveRun = true,
                        measuredProactive = true)).run()
                assertEquals(RunState.COMPLETED, result.state, result.reason)
                assertEquals(if (input != null && input + 100 >= 850000L) 1 else 0, summaries.requests.size)
                assertEquals(2, submitted)
                assertEquals(3, main.requests.size)
                assertEquals(7, main.requests.last().messages.size)
                assertEquals("COMPLETE", history.loadCheckpoint()?.kind)
            }
        }
    }

    @Test fun activeRunCompactsRollingToolStepsWithoutPausing() = runTest {
        val fixture = RunFixture(definitions = listOf(testDefinition("read_info")))
        fixture.onSubmit = { ticket ->
            fixture.ledger.complete(ticket.callId, ticket.attemptId, Status.SUCCEEDED, "r".repeat(600))
        }
        val mainProvider = ScriptProvider(
            listOf(
                toolCallStep(1, "q1"),
                toolCallStep(2, "q2"),
                toolCallStep(3, "q3"),
                toolCallStep(4, "q4"),
                finalAnswer("completed after rolling compaction"),
            ),
        )
        val summaryProvider = ScriptProvider(
            listOf(
                finalAnswer("compact summary 1"),
                finalAnswer("compact summary 2"),
                finalAnswer("compact summary 3"),
            ),
        )
        TestRunHistory.create(root.resolve("rolling-active"), "session", durability).use { history ->
            history.append(0, listOf(user("solve multi-step task")))
            val result = AgentRunLoop(
                identity,
                ModelTarget("provider", mainProvider, Credentials { "test" }),
                fixture.request(),
                history,
                LedgerToolExecutor(fixture.ledger, fixture.gate, fixture.definitions, fixture.bridge, RunApprovals { Decision.ALLOW_ONCE }),
                fixture.journal,
                budget = budget(2200L),
                limits = RunLimits(maxSteps = 20, maxRetries = 12),
                timeouts = EventTimeouts(100, 100),
                contextPolicy = ContextPolicy(
                    goal = "solve multi-step task",
                    priorMessageCount = 0,
                    summaryModel = summaryModel(summaryProvider),
                    autoCompactActiveRun = true,
                    proactiveCompactPercent = 80,
                ),
            ).run()

            assertEquals(RunState.COMPLETED, result.state, result.reason)
            assertTrue(summaryProvider.requests.isNotEmpty(), "Expected active-run rolling compaction to invoke summary model")
            assertEquals(5, mainProvider.requests.size)
            // Original durable history remains intact (1 user + 4*(assistant+tool) + 1 final assistant = 10).
            assertEquals(10, history.snapshot().messages.size)
            // Every main request after compaction kept valid tool call/result pairing.
            mainProvider.requests.forEach { req -> validateHistory(req.messages) }
        }
    }

    @Test fun sustainedToolProgressSurvivesMoreThanTwelveRollingSummaries() = runTest {
        val fixture = RunFixture(definitions = listOf(testDefinition("read_info")))
        val submitted = mutableSetOf<String>()
        fixture.onSubmit = { ticket ->
            assertTrue(submitted.add(ticket.callId), "tool submitted twice")
            fixture.ledger.complete(ticket.callId, ticket.attemptId, Status.SUCCEEDED, "r".repeat(600))
        }
        val steps = 48
        val main = ScriptProvider(List(steps) { toolCallStep(it + 1, "q$it") } + listOf(
            listOf(Events.failed(modelError(ModelErrorCode.CONTEXT_TOO_LONG, "smaller provider window"))),
            listOf(Events.failed(modelError(ModelErrorCode.OVERLOADED, "temporary overload"))),
            finalAnswer(),
        ))
        val summaries = ScriptProvider(List(steps) { finalAnswer("compact summary $it") })
        TestRunHistory.create(root.resolve("sustained"), "session", durability).use { history ->
            history.append(0, listOf(user("solve multi-step task")))
            val result = AgentRunLoop(identity, ModelTarget("provider", main, Credentials { "test" }),
                fixture.request(), history,
                LedgerToolExecutor(fixture.ledger, fixture.gate, fixture.definitions, fixture.bridge, RunApprovals { Decision.ALLOW_ONCE }),
                fixture.journal, budget = budget(2200L), limits = RunLimits(maxSteps = 120, maxRetries = 12),
                timeouts = EventTimeouts(100, 100),
                contextPolicy = ContextPolicy(goal = "solve multi-step task", priorMessageCount = 0,
                    summaryModel = summaryModel(summaries), autoCompactActiveRun = true, proactiveCompactPercent = 80),
            ).run()
            assertEquals(RunState.COMPLETED, result.state, result.reason)
            assertTrue(summaries.requests.size > 12)
            assertEquals(steps + 3, main.requests.size)
            assertEquals(steps, submitted.size)
            assertEquals(2 * steps + 2, history.snapshot().messages.size)
            main.requests.forEach { validateHistory(it.messages) }
        }
    }

    @Test fun knownWindowWithoutUsageCompactsNearCapacityButNotForShortRequests() = runTest {
        for (length in listOf(100, 4700)) {
            val fixture = RunFixture()
            val main = ScriptProvider(listOf(finalAnswer()))
            val summaries = ScriptProvider(listOf(finalAnswer("short history")))
            TestRunHistory.create(root.resolve("known-$length"), "session", durability).use { history ->
                history.append(0, listOf(user("prior"), message(Role.ASSISTANT, textPart("x".repeat(length))), user("now")))
                val result = AgentRunLoop(identity, ModelTarget("provider", main, Credentials { "test" }),
                    chatRequest("m") { maxOutputTokens = 100 }, history,
                    LedgerToolExecutor(fixture.ledger, fixture.gate, fixture.definitions, fixture.bridge,
                        RunApprovals { Decision.ALLOW_ONCE }), fixture.journal, budget = budget(5000L),
                    contextPolicy = ContextPolicy("now", 2, summaryModel(summaries), autoCompactActiveRun = true,
                        measuredProactive = true)).run()
                assertEquals(RunState.COMPLETED, result.state, result.reason)
                assertEquals(if (length == 100) 0 else 1, summaries.requests.size)
                assertEquals(1, main.requests.size)
                assertEquals(4, history.snapshot().messages.size)
            }
        }
    }

    @Test fun unknownWindowCanCompactBeforeFirstRequestWithoutCreatingAHardLimit() = runTest {
        for (hasHistory in listOf(true, false)) {
            val fixture = RunFixture(definitions = listOf(testDefinition("read_info")))
            val main = ScriptProvider(listOf(finalAnswer()))
            val summaries = ScriptProvider(listOf(finalAnswer("condensed prior steps")))
            TestRunHistory.create(root.resolve("advisory-$hasHistory"), "session", durability).use { history ->
                val prior = if (hasHistory) listOf(user("old"), message(Role.ASSISTANT, textPart("x".repeat(4000)))) else emptyList()
                history.append(0, prior + user(if (hasHistory) "now" else "y".repeat(4000)))
                val result = AgentRunLoop(identity, ModelTarget("provider", main, Credentials { "test" }),
                    fixture.request(), history, LedgerToolExecutor(fixture.ledger, fixture.gate, fixture.definitions,
                        fixture.bridge, RunApprovals { Decision.ALLOW_ONCE }), fixture.journal,
                    budget = ContextBudget(::cost, { null }, defaultOutputReserve = 256L),
                    limits = RunLimits(maxSteps = 20, maxRetries = 12),
                    contextPolicy = ContextPolicy("task", prior.size, summaryModel(summaries), autoCompactActiveRun = true,
                        measuredProactive = true, advisoryWindow = 3000L)).run()
                assertEquals(RunState.COMPLETED, result.state, result.reason)
                assertEquals(if (hasHistory) 1 else 0, summaries.requests.size)
                assertEquals(1, main.requests.size)
                assertEquals(if (hasHistory) 2 else 1, main.requests.single().messages.size)
            }
        }
    }

    @Test fun activeRunAutoCompactsOnServerContextTooLongEvenWhenWindowUnknown() = runTest {
        val fixture = RunFixture(definitions = listOf(testDefinition("read_info")))
        fixture.onSubmit = { ticket ->
            fixture.ledger.complete(ticket.callId, ticket.attemptId, Status.SUCCEEDED, "x".repeat(800))
        }
        val mainProvider = ScriptProvider(
            listOf(
                toolCallStep(1, "step1"),
                toolCallStep(2, "step2"),
                listOf(Events.failed(modelError(ModelErrorCode.CONTEXT_TOO_LONG, "prompt too long"))),
                finalAnswer("recovered seamlessly"),
            ),
        )
        val summaryProvider = ScriptProvider(listOf(finalAnswer("condensed prior steps")))
        TestRunHistory.create(root.resolve("server-too-long"), "session", durability).use { history ->
            history.append(0, listOf(user("long task")))
            val result = AgentRunLoop(
                identity,
                ModelTarget("provider", mainProvider, Credentials { "test" }),
                fixture.request(),
                history,
                LedgerToolExecutor(fixture.ledger, fixture.gate, fixture.definitions, fixture.bridge, RunApprovals { Decision.ALLOW_ONCE }),
                fixture.journal,
                budget = budget(null),
                limits = RunLimits(maxSteps = 20, maxRetries = 12),
                timeouts = EventTimeouts(100, 100),
                contextPolicy = ContextPolicy(
                    goal = "long task",
                    priorMessageCount = 0,
                    summaryModel = summaryModel(summaryProvider),
                    autoCompactActiveRun = true,
                ),
            ).run()

            assertEquals(RunState.COMPLETED, result.state, result.reason)
            assertEquals(1, summaryProvider.requests.size)
            assertEquals(4, mainProvider.requests.size)
            val recoveredMessages = mainProvider.requests.last().messages
            assertTrue(recoveredMessages.first().parts.filterIsInstance<ContentPart.Text>().single().text.contains("condensed prior steps"))
            validateHistory(recoveredMessages)
        }
    }

    @Test fun repeatedRejectionsShrinkToolsThenSummarizeWithoutReplaying() = runTest {
        val fixture = RunFixture(definitions = listOf(testDefinition("read_info")))
        var executions = 0
        fixture.onSubmit = { ticket ->
            executions++
            fixture.ledger.complete(ticket.callId, ticket.attemptId, Status.SUCCEEDED, "x".repeat(2500))
        }
        val mainProvider = ScriptProvider(
            listOf(
                toolCallStep(1, "step1"),
                toolCallStep(2, "step2"),
                listOf(Events.failed(modelError(ModelErrorCode.CONTEXT_TOO_LONG, "prompt too long"))),
                listOf(Events.failed(modelError(ModelErrorCode.CONTEXT_TOO_LONG, "prompt too long"))),
                listOf(Events.failed(modelError(ModelErrorCode.CONTEXT_TOO_LONG, "prompt too long"))),
                finalAnswer("recovered seamlessly"),
            ),
        )
        val summaryProvider = ScriptProvider(listOf(finalAnswer("condensed prior steps")))
        TestRunHistory.create(root.resolve("multiple-rejections"), "session", durability).use { history ->
            history.append(0, listOf(user("long task")))
            val result = AgentRunLoop(
                identity,
                ModelTarget("provider", mainProvider, Credentials { "test" }),
                fixture.request(),
                history,
                LedgerToolExecutor(fixture.ledger, fixture.gate, fixture.definitions, fixture.bridge, RunApprovals { Decision.ALLOW_ONCE }),
                fixture.journal,
                budget = budget(null),
                limits = RunLimits(maxSteps = 20, maxRetries = 12),
                timeouts = EventTimeouts(100, 100),
                contextPolicy = ContextPolicy(
                    goal = "long task",
                    priorMessageCount = 0,
                    summaryModel = summaryModel(summaryProvider),
                    autoCompactActiveRun = true,
                ),
            ).run()

            assertEquals(RunState.COMPLETED, result.state, result.reason)
            assertEquals(1, summaryProvider.requests.size)
            assertEquals(2, executions)
            assertEquals(6, mainProvider.requests.size)
            mainProvider.requests.drop(2).zipWithNext().forEach { (before, after) ->
                assertTrue(cost(after) < cost(before))
                validateHistory(after.messages)
            }
            val recoveredMessages = mainProvider.requests.last().messages
            assertTrue(recoveredMessages.first().parts.filterIsInstance<ContentPart.Text>().single().text.contains("condensed prior steps"))
            validateHistory(recoveredMessages)
        }
    }

    @Test fun manualViewReadmitsOnlyTheBoundBudgetPauseWithoutAutoCompaction() = runTest {
        val fixture = RunFixture()
        val main = ScriptProvider(listOf(finalAnswer()))
        val target = ModelTarget("provider", main, Credentials { "test" })
        val summaries = ScriptProvider(listOf(finalAnswer("condensed prior steps")))
        TestRunHistory.create(root.resolve("manual-budget"), "session", durability).use { history ->
            history.append(0, listOf(user("old".repeat(500)), message(Role.ASSISTANT, textPart("answer")), user("now")))
            fun loop(run: String, pauseId: String? = null, model: ModelTarget = target) = AgentRunLoop(
                identity.copy(runId = run), model, fixture.request(), history,
                LedgerToolExecutor(fixture.ledger, fixture.gate, fixture.definitions, fixture.bridge,
                    RunApprovals { Decision.ALLOW_ONCE }), fixture.journal,
                budget = budget(20_000L), requestViewLimit = RequestViewLimit(maxMessages = 2),
                contextPolicy = ContextPolicy("goal", priorMessageCount = 0, readmitBudgetCheckpointId = pauseId),
            )
            val first = loop("initial").run()
            assertEquals(RunState.PAUSED, first.state)
            history.saveChatResult(first)
            val pause = assertNotNull(history.loadCheckpoint())
            assertEquals("BUDGET", pause.pauseClass)
            assertTrue(compactSessionContext(history, identity.copy(runId = "compact"), target, fixture.request(),
                summaryModel(summaries), fixture.definitions, fixture.ledger, budget(20_000L), "goal").compacted)
            history.clearCompactedPauseResult()
            assertEquals(first, history.chatResult())
            assertEquals(pause, history.loadCheckpoint())
            val view = assertNotNull(history.loadView())
            assertEquals(view.id, history.checkpointInfo()?.manualViewId)
            assertFailsWith<UnchangedBudgetReadmissionException> {
                loop("wrong-settings", pause.id, ModelTarget("other", main, Credentials { "test" })).run()
            }
            // A second pause on identical source must not reuse the first admission.
            history.saveCheckpoint(pause.copy(id = "later"))
            assertNull(history.checkpointInfo()?.manualViewId)
            assertFailsWith<UnchangedBudgetReadmissionException> { loop("stale", "later").run() }
            assertTrue(main.requests.isEmpty())
            history.saveCheckpoint(pause)
            assertEquals(RunState.COMPLETED, loop("resume", pause.id).run().state)
            val sent = main.requests.single().messages
            assertEquals(2, sent.size)
            assertTrue(sent.first().parts.filterIsInstance<ContentPart.Text>().single().text.contains("condensed prior steps"))
            assertEquals("now", sent.last().parts.filterIsInstance<ContentPart.Text>().single().text)
        }
    }

    @Test fun unchangedBudgetReadmissionThrowsTypedException() = runTest {
        val fixture = RunFixture()
        val provider = ScriptProvider(listOf(finalAnswer()))
        TestRunHistory.create(root.resolve("unchanged-budget"), "session", durability).use { history ->
            history.append(0, listOf(user("x".repeat(2000))))
            val first = AgentRunLoop(
                identity,
                ModelTarget("provider", provider, Credentials { "test" }),
                fixture.request(),
                history,
                LedgerToolExecutor(fixture.ledger, fixture.gate, fixture.definitions, fixture.bridge, RunApprovals { Decision.ALLOW_ONCE }),
                fixture.journal,
                budget = budget(500L),
                contextPolicy = ContextPolicy("goal", priorMessageCount = 0),
            ).run()
            assertEquals(RunState.PAUSED, first.state)
            val saved = assertNotNull(history.loadCheckpoint())
            assertEquals("BUDGET", saved.pauseClass)

            assertFailsWith<UnchangedBudgetReadmissionException> {
                AgentRunLoop(
                    identity.copy(runId = "retry-same-budget"),
                    ModelTarget("provider", provider, Credentials { "test" }),
                    fixture.request(),
                    history,
                    LedgerToolExecutor(fixture.ledger, fixture.gate, fixture.definitions, fixture.bridge, RunApprovals { Decision.ALLOW_ONCE }),
                    fixture.journal,
                    budget = budget(500L),
                    contextPolicy = ContextPolicy("goal", priorMessageCount = 0, readmitBudgetCheckpointId = saved.id),
                ).run()
            }
        }
    }
}
