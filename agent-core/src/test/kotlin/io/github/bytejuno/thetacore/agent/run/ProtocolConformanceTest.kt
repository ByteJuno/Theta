package io.github.bytejuno.thetacore.agent.run

import io.github.bytejuno.thetacore.agent.ledger.*
import io.github.bytejuno.thetacore.agent.protocol.*
import io.github.bytejuno.thetacore.agent.provider.openai.OpenAiChatCodec
import io.github.bytejuno.thetacore.agent.provider.openai.OpenAiChatConfig
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.*
import org.junit.Test
import kotlin.test.*

class ProtocolConformanceTest {
    @Test fun duplicateWireIdKeepsEachSessionsResultAcrossTransportRetry() = runTest {
        val fixture = RunFixture(listOf(testDefinition()))
        val codec = OpenAiChatCodec(OpenAiChatConfig("provider", "https://example.invalid"))
        val executor = LedgerToolExecutor(fixture.ledger, fixture.gate, fixture.definitions, fixture.bridge)
        val call = listOf(Events.started("response", "m"), Events.toolStart(0, "call_1", "tool"),
            Events.toolDelta(0, "{}"), Events.end(0), Events.finished(FinishReason.TOOL_CALLS))
        val sessions = listOf("first", "second")
        for (session in sessions) {
            val history = MemoryRunHistory(listOf(message(Role.USER, textPart(session))))
            val model = ScriptProvider(listOf(call, failure(ModelErrorCode.NETWORK), answer()))
            fixture.onSubmit = { ticket ->
                fixture.ledger.complete(ticket.callId, ticket.attemptId, Status.SUCCEEDED, "result for $session")
            }
            val result = AgentRunLoop(RunIdentity(session, session, session),
                ModelTarget("provider", model, Credentials { "test" }), fixture.request(), history, executor).run()
            assertEquals(RunState.COMPLETED, result.state)
            assertEquals(3, model.requests.size)
            assertNotEquals(model.requests[1].requestId, model.requests[2].requestId)
            val record = fixture.store.records().single { it.input.sessionId == session }
            assertEquals("call_1", record.input.binding.wireId)
            assertEquals("result for $session", record.result!!.text)
            for (request in model.requests.drop(1)) {
                val callPart = assertIs<ContentPart.ToolCall>(request.messages[1].parts.single())
                assertEquals(record.callId, callPart.binding.callId)
                val resultPart = assertIs<ContentPart.ToolResult>(request.messages[2].parts.single())
                assertEquals(record.callId, resultPart.callId)
                val wire = Json.parseToJsonElement(codec.encode(request)).jsonObject.getValue("messages").jsonArray
                val function = wire[1].jsonObject.getValue("tool_calls").jsonArray.single().jsonObject
                assertEquals("call_1", function.getValue("id").jsonPrimitive.content)
                assertEquals("call_1", wire[2].jsonObject.getValue("tool_call_id").jsonPrimitive.content)
                assertEquals(ModelResultText.project(record.result), wire[2].jsonObject.getValue("content").jsonPrimitive.content)
            }
        }
        assertEquals(2, fixture.submitted.size)
        assertEquals(2, fixture.submitted.map { it.callId }.distinct().size)
    }

    @Test fun truncatedMixedCallsDiscardTheCompletedSiblingAndAllVisibleText() = runTest {
        for (reason in listOf(FinishReason.LENGTH, FinishReason.CONTEXT_EXCEEDED)) {
            val fixture = RunFixture(listOf(testDefinition()))
            val original = fixture.history.snapshot()
            val events = listOf(Events.started("response", "m"), Events.text(0, "partial"), Events.end(0),
                Events.toolStart(1, "complete", "tool"), Events.toolDelta(1, "{}"), Events.end(1),
                Events.toolStart(2, "unfinished", "tool"), Events.toolDelta(2, "{"), Events.toolEnd(2, false),
                Events.finished(reason))
            val provider = ScriptProvider(listOf(events))
            assertEquals(RunState.PAUSED, fixture.loop(provider).run().state)
            assertTrue(fixture.submitted.isEmpty())
            assertTrue(fixture.store.records().isEmpty())
            assertEquals(original, fixture.history.snapshot())
            val attempt = fixture.journal.attempts().single()
            assertEquals(reason, assertIs<ModelEvent.Finished>(attempt.terminal).reason)
            assertEquals(HistoryDisposition.DISCARD, attempt.disposition)
        }
    }

    @Test fun interruptedServerToolStreamUsesRegularRecoveryWithoutLockingSession() = runTest {
        for (timeout in listOf(false, true)) {
            val fixture = RunFixture()
            var submissions = 0
            var recoveries = 0
            val model = object : ModelProvider {
                override fun executionMode(request: ChatRequest) = ModelExecutionMode.MAY_EXECUTE_SERVER_TOOLS
                override fun chat(request: ChatRequest, auth: Credentials) = flow {
                    submissions++
                    emit(Events.started("response", "m"))
                    emit(Events.text(0, "partial"))
                    if (timeout) awaitCancellation()
                }
            }
            val original = fixture.history.snapshot()
            val result = fixture.loop(model, RecoveryStrategy { _, _, _, _ -> recoveries++; null }).run()
            assertEquals(RunState.FAILED, result.state)
            assertFalse(result.serverExecutionUnknown)
            assertEquals(if (timeout) 4 else 2, submissions)
            assertEquals(if (timeout) 1 else 0, recoveries)
            assertEquals(original, fixture.history.snapshot())
            val attempt = fixture.journal.attempts().first()
            assertEquals("partial", assertIs<ContentPart.Text>(attempt.partial.parts.single()).text)
            assertIs<ModelEvent.Failed>(attempt.terminal)
        }
    }
}
