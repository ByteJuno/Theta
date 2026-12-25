package io.github.bytejuno.thetacore.agent.run

import io.github.bytejuno.thetacore.agent.ledger.*
import io.github.bytejuno.thetacore.agent.protocol.*
import io.github.bytejuno.thetacore.agent.provider.openai.OpenAiChatConfig
import io.github.bytejuno.thetacore.agent.provider.openai.OpenAiResponsesCodec
import io.github.bytejuno.thetacore.agent.provider.openai.OpenAiResponsesConfig
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.*
import org.junit.Test
import java.nio.file.Files

class ContextCompactionUpgradeTest {
    @Test fun structuredPromptAndOutputValidationWork() {
        val standard = buildStructuredSummaryPrompt(roleplay = false)
        assertTrue(standard.contains("1. Primary Goal"))
        assertFalse(standard.contains("6. Scene"))
        val rp = buildStructuredSummaryPrompt(roleplay = true)
        assertTrue(rp.contains("6. Scene"))

        assertFalse(isValidSummaryOutput(""))
        assertFalse(isValidSummaryOutput("  null  "))
        assertFalse(isValidSummaryOutput("x".repeat(MAX_SUMMARY_OUTPUT_CHARS + 1)))
        assertTrue(isValidSummaryOutput("Valid handoff summary"))
    }

    @Test fun truncatesOversizedSingleToolResultAndSelectsHotTail() {
        val big = "A".repeat(10_000)
        val truncated = truncateOversizedToolResultForSummary(big, maxChars = 4_000)
        assertTrue(truncated.length < 4_200)
        assertTrue(truncated.contains("truncated"))

        val messages = listOf(
            message(Role.USER, textPart("u1")),
            message(Role.ASSISTANT, textPart("a1")),
            message(Role.USER, textPart("u2")),
            message(Role.ASSISTANT, textPart("a2")),
            message(Role.USER, textPart("u3")),
            message(Role.ASSISTANT, textPart("a3")),
            message(Role.USER, textPart("u4")),
            message(Role.ASSISTANT, textPart("a4")),
        )
        val ends = (1..messages.size).toList()
        val split = selectRetainedTailIndex(messages, baseCount = 0, atomicEnds = ends, minTailTurns = 2, maxTailTurns = 4)
        assertNotNull(split)
        assertTrue(split!! in 4..6)
    }

    @Test fun responsesCodecClampsMinOutputTokensTo16() {
        val codec = OpenAiResponsesCodec(OpenAiResponsesConfig("p", "https://example.invalid/v1", setOf("m")))
        val req = chatRequest("m") {
            messages = listOf(message(Role.USER, textPart("hi")))
            maxOutputTokens = 4
        }
        val body = Json.parseToJsonElement(codec.encode(req)).jsonObject
        assertEquals(16, body.getValue("max_output_tokens").jsonPrimitive.int)
    }

    @Test fun summarizerRetriesConfirmedTransientFailureAndCallsOnAttemptEachTime() = runBlocking {
        var calls = 0
        var attempts = 0
        val delays = mutableListOf<Long>()
        val provider = ScriptProvider(
            listOf(
                listOf(
                    Events.started("s1", "m"),
                    Events.failed(modelError(ModelErrorCode.RATE_LIMIT, "429")),
                ),
                listOf(
                    Events.started("s2", "m"),
                    Events.text(0, "Structured summary"),
                    Events.end(0),
                    Events.finished(FinishReason.STOP),
                ),
            ),
        )
        val countingProvider = object : ModelProvider by provider {
            override fun chat(request: ChatRequest, credentials: Credentials) = flow {
                calls++
                provider.chat(request, credentials).collect { emit(it) }
            }
        }
        val tempDir = Files.createTempDirectory("theta-summary-test")
        try {
            val spoolPath = tempDir.resolve("s.tmp")
            val summaryModel = SummaryModel(
                target = ModelTarget("sum", countingProvider, Credentials { "" }),
                request = chatRequest("m") {
                    toolChoice = ToolChoice.None
                    maxOutputTokens = 256
                },
                budget = ContextBudget({ 100L }, { 10_000L }),
            )
            val summarizer = ContextSummarizer(
                model = summaryModel,
                journal = MemoryRunJournal(),
                timeouts = EventTimeouts(),
                createSpool = {
                    Files.write(spoolPath, byteArrayOf())
                    SummarySpool(spoolPath) { Files.deleteIfExists(spoolPath) }
                },
                retryDelay = { delays += it },
                onAttempt = { attempts++; true },
            )
            val result = summarizer.compact(
                listOf(message(Role.USER, textPart("hello")), message(Role.ASSISTANT, textPart("world"))),
                "s@1",
            )
            assertEquals("Structured summary", result)
            assertEquals(2, calls)
            assertEquals(2, attempts)
            assertEquals(listOf(1_500L), delays)
        } finally {
            tempDir.toFile().deleteRecursively()
        }
    }

    @Test fun outboundMaxOutputClampingDoesNotMutateSettingsKeyAndUncertainSummaryNeverRetries() = runBlocking {
        val tempDir = Files.createTempDirectory("theta-settingskey-test")
        try {
            val baseReq = chatRequest("m") {
                maxOutputTokens = 16_384
            }
            val expectedKey = settingsKey("p", baseReq, "")
            val f = RunFixture()
            val provider = ScriptProvider(
                listOf(
                    listOf(
                        Events.started("r1", "m"),
                        Events.text(0, "ok"),
                        Events.end(0),
                        Events.finished(FinishReason.STOP),
                    ),
                ),
            )
            TestRunHistory.create(tempDir.resolve("clamp"), "session", Durability.PROCESS_CRASH_ONLY).use { h ->
                h.append(0, listOf(message(Role.USER, textPart("x".repeat(20_000)))))
                val result = AgentRunLoop(
                    identity = RunIdentity("chain", "session", "run"),
                    target = ModelTarget("p", provider, Credentials { "test" }),
                    request = baseReq,
                    history = h,
                    tools = LedgerToolExecutor(f.ledger, f.gate, f.definitions, f.bridge, RunApprovals { Decision.ALLOW_ONCE }),
                    budget = object : RequestBudget {
                        override fun tokens(request: ChatRequest) = 1_000L
                        override fun limit(model: String) = 12_000L
                    },
                    contextPolicy = ContextPolicy("goal"),
                ).run()
                assertEquals(result.reason, RunState.COMPLETED, result.state)
                // 20_000 + 16 framing chars (5_004 tokens), margin=4_096, window=12_000 -> room=2_900.
                // Outbound request is clamped while settingsKey stays bound to configured 16_384.
                assertEquals(2_900, provider.requests.single().maxOutputTokens)
                assertEquals(expectedKey, h.loadCheckpoint()!!.settingsKey)
            }

            // Uncertain summary failure must throw UncertainSummaryResponse without retrying and keep SUMMARY_RESERVED.
            var summaryCalls = 0
            val brokenSummary = ScriptProvider(
                listOf(
                    listOf(Events.started("bad", "m"), Events.failed(modelError(ModelErrorCode.PROTOCOL, "eof"))),
                ),
            )
            val countingBroken = object : ModelProvider by brokenSummary {
                override fun chat(request: ChatRequest, auth: Credentials) = flow {
                    summaryCalls++
                    brokenSummary.chat(request, auth).collect { emit(it) }
                }
            }
            val main = ScriptProvider(emptyList())
            TestRunHistory.create(tempDir.resolve("uncertain"), "session", Durability.PROCESS_CRASH_ONLY).use { h ->
                h.append(0, listOf(message(Role.USER, textPart("old")), message(Role.ASSISTANT, textPart("a")), message(Role.USER, textPart("now"))))
                val summaryModel = SummaryModel(
                    ModelTarget("sum", countingBroken, Credentials { "test" }),
                    chatRequest("m") { toolChoice = ToolChoice.None; maxOutputTokens = 100 },
                    ContextBudget({ 100L }, { 20_000L }),
                )
                val res = AgentRunLoop(
                    identity = RunIdentity("chain", "session", "run"),
                    target = ModelTarget("p", main, Credentials { "test" }),
                    request = chatRequest("m"),
                    history = h,
                    tools = LedgerToolExecutor(f.ledger, f.gate, f.definitions, f.bridge, RunApprovals { Decision.ALLOW_ONCE }),
                    budget = ContextBudget({ 100L }, { 1_000_000L }),
                    requestViewLimit = RequestViewLimit(maxMessages = 2),
                    contextPolicy = ContextPolicy("goal", 2, summaryModel, autoCompactActiveRun = true, measuredProactive = true),
                ).run()
                assertEquals(RunState.PAUSED, res.state)
                assertEquals(1, summaryCalls)
                assertEquals("SUMMARY_RESERVED", h.loadCheckpoint()?.pauseClass)
            }
        } finally {
            tempDir.toFile().deleteRecursively()
        }
    }
}
