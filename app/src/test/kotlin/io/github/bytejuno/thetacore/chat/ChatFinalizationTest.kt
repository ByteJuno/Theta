package io.github.bytejuno.thetacore.chat

import androidx.sqlite.driver.bundled.BundledSQLiteDriver
import io.github.bytejuno.thetacore.R
import io.github.bytejuno.thetacore.agent.protocol.*
import io.github.bytejuno.thetacore.agent.provider.openai.*
import io.github.bytejuno.thetacore.agent.run.*
import io.github.bytejuno.thetacore.automation.ScheduledStatus
import io.github.bytejuno.thetacore.plugin.*
import io.github.bytejuno.thetacore.sdk.SubagentStatus
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import org.junit.Assert.*
import org.junit.Test
import java.nio.file.Files
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicInteger

class ChatFinalizationTest {
    private class Fixture(
        presence: ChatTaskPresence,
        val diagnosticThrows: Boolean = false,
        val beforeAnswer: suspend (String) -> Unit = {},
    ) {
        val root = Files.createTempDirectory("chat-finalization").toFile()
        val store = AndroidAgentStore.open(root, BundledSQLiteDriver())
        val budget = PluginExecutionBudget()
        val failures = CopyOnWriteArrayList<Throwable>()
        val uncaught = CopyOnWriteArrayList<Throwable>()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO + CoroutineExceptionHandler { _, e -> uncaught += e })
        val requests = AtomicInteger()
        val snapshot = OpenAiRunSnapshot(OpenAiProviderSettings("test", "https://example.invalid/v1", "model"), ApiKeyCredentials("test"))
        val model = object : ModelProvider {
            override fun executionMode(request: ChatRequest) = ModelExecutionMode.GENERATION_ONLY
            override fun chat(request: ChatRequest, auth: Credentials): Flow<ModelEvent> = flow {
                val prompt = request.messages.last { it.role == Role.USER }.parts
                    .filterIsInstance<ContentPart.Text>().joinToString("") { it.text }
                emit(Events.started("response-${requests.incrementAndGet()}", request.model))
                beforeAnswer(prompt)
                emit(Events.text(0, "reply:$prompt"))
                emit(Events.end(0))
                emit(Events.finished(FinishReason.STOP))
            }
        }
        private lateinit var host: HostToolExecutionService
        val owner = ChatSessionOwner(scope, { host }, { snapshot },
            diagnostic = { failures += it; if (diagnosticThrows) error("logger failed") },
            targetForRun = { ModelTarget("test", model, Credentials { "test" }) }, presence = presence)
        suspend fun open() {
            // Host initialization suspends; run it from the test coroutine, not a constructor.
            // Callers keep open inside try/finally so failed setup also releases resources.
            check(!::host.isInitialized)
            host = HostToolBridgeRoot(budget).initialize { store }
            owner.open().join()
        }

        suspend fun close() {
            scope.coroutineContext[Job]!!.cancelAndJoin()
            budget.close(); store.close(); root.deleteRecursively()
        }
    }

    private open class Presence : ChatTaskPresence {
        override suspend fun update(executionId: String, progress: ChatTaskProgress) = Unit
        override suspend fun finish(executionId: String, waiting: ChatTaskProgress?) = Unit
    }

    private suspend fun await(condition: () -> Boolean) = withTimeout(10_000) {
        while (!condition()) delay(10)
    }

    @Test fun failedResultObserverCannotStrandIdleStateOrQueuedFollowUp() = runBlocking {
        val entered = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        val deliveries = AtomicInteger()
        val presence = object : Presence() {
            override suspend fun result(sessionId: String, executionId: String, state: ChatState, notice: Int, attention: Boolean) {
                assertFalse(state.active)
                deliveries.incrementAndGet()
                error("notification failed")
            }
        }
        val f = Fixture(presence, diagnosticThrows = true) { prompt ->
            if (prompt == "first") { entered.complete(Unit); release.await() }
        }
        try {
            f.open()
            val session = requireNotNull(f.owner.state.value.sessionId)
            f.owner.send("first").join()
            withTimeout(10_000) { entered.await() }
            f.owner.controls.enqueue(session, "second", emptyList(), emptyList(), null, false).join()
            release.complete(Unit)
            await { f.requests.get() == 2 && f.owner.state.value.activeSessionIds.isEmpty() && deliveries.get() == 2 }
            assertFalse(f.owner.state.value.active)
            assertNull(f.owner.state.value.executionId)
            assertNull(f.owner.state.value.queued)
            assertNull(f.owner.state.value.error)
            assertEquals(RunState.COMPLETED, f.owner.state.value.result?.state)
            assertEquals(listOf("first", "second"), f.owner.state.value.messages.filter { it.role == Role.USER }
                .map { it.parts.filterIsInstance<ContentPart.Text>().joinToString("") { p -> p.text } })
            await { f.failures.size == 2 }
            assertTrue(f.uncaught.toString(), f.uncaught.isEmpty())
        } finally { release.complete(Unit); f.close() }
    }

    @Test fun resultObserverCanSynchronouslySendAndAwaitNextTurnWithoutOwnerDeadlock() = runBlocking {
        val callbackDone = CompletableDeferred<Unit>()
        val seen = AtomicInteger()
        lateinit var f: Fixture
        val presence = object : Presence() {
            override suspend fun result(sessionId: String, executionId: String, state: ChatState, notice: Int, attention: Boolean) {
                if (seen.incrementAndGet() != 1) return
                assertFalse(f.owner.state.value.active)
                assertNull(f.owner.activeExecutionId(executionId))
                val next = f.owner.sdkSessions.send(sessionId, "from callback", emptyList())
                assertEquals(SubagentStatus.COMPLETED, next.status)
                assertEquals("reply:from callback", next.outputText)
                callbackDone.complete(Unit)
            }
        }
        f = Fixture(presence)
        try {
            f.open()
            f.owner.send("first").join()
            withTimeout(10_000) { callbackDone.await() }
            await { f.owner.state.value.activeSessionIds.isEmpty() && seen.get() == 2 }
            assertEquals(2, f.requests.get())
            assertTrue(f.failures.toString(), f.failures.isEmpty())
            assertTrue(f.uncaught.toString(), f.uncaught.isEmpty())
        } finally { f.close() }
    }

    @Test fun presenceReleaseFailureDoesNotTurnCommittedSdkAnswerIntoPause() = runBlocking {
        val presence = object : Presence() {
            override suspend fun finish(executionId: String, waiting: ChatTaskProgress?) { error("release notification failed") }
            override suspend fun result(sessionId: String, executionId: String, state: ChatState, notice: Int, attention: Boolean) {
                error("result notification failed")
            }
        }
        val f = Fixture(presence)
        try {
            f.open()
            val session = requireNotNull(f.owner.state.value.sessionId)
            val answer = withTimeout(10_000) { f.owner.sdkSessions.send(session, "sdk", emptyList()) }
            assertEquals(SubagentStatus.COMPLETED, answer.status)
            assertEquals("reply:sdk", answer.outputText)
            assertFalse(f.owner.state.value.active)
            assertEquals(R.string.chat_complete, f.owner.state.value.notice)
            assertNull(f.owner.state.value.error)
            await { f.failures.size == 2 }
            assertEquals(1, f.requests.get())
            assertTrue(f.uncaught.toString(), f.uncaught.isEmpty())
        } finally { f.close() }
    }

    @Test fun resultFailureCannotLeaveScheduledCallerWaiting() = runBlocking {
        val presence = object : Presence() {
            override suspend fun result(sessionId: String, executionId: String, state: ChatState, notice: Int, attention: Boolean) {
                error("scheduled result failed")
            }
        }
        val f = Fixture(presence)
        try {
            f.open()
            val outcome = withTimeout(10_000) {
                f.owner.scheduledRuns.run("scheduled", ScheduledChatContext(f.snapshot, ChatPromptSnapshot(), presence, testArchive()), { true }, {})
            }
            assertEquals(ScheduledStatus.COMPLETE, outcome.status)
            assertTrue(f.owner.state.value.activeSessionIds.isEmpty())
            await { f.failures.size == 1 }
            assertEquals(1, f.requests.get())
            assertTrue(f.uncaught.toString(), f.uncaught.isEmpty())
        } finally { f.close() }
    }

    @Test fun stopAndSendSurvivesThrowingResultObserverWithoutReplayingOldRequest() = runBlocking {
        val entered = CompletableDeferred<Unit>()
        val notices = CopyOnWriteArrayList<Int>()
        val presence = object : Presence() {
            override suspend fun result(sessionId: String, executionId: String, state: ChatState, notice: Int, attention: Boolean) {
                notices += notice
                error("result failed")
            }
        }
        val f = Fixture(presence) { prompt -> if (prompt == "stop me") { entered.complete(Unit); awaitCancellation() } }
        try {
            f.open()
            val session = requireNotNull(f.owner.state.value.sessionId)
            f.owner.send("stop me").join()
            withTimeout(10_000) { entered.await() }
            val firstExecution = requireNotNull(f.owner.state.value.executionId)
            f.owner.controls.enqueue(session, "replacement", emptyList(), emptyList(), null, true).join()
            await { f.requests.get() == 2 && f.owner.state.value.activeSessionIds.isEmpty() && notices.size == 2 }
            assertTrue(notices.contains(R.string.chat_stopped))
            assertTrue(notices.contains(R.string.chat_complete))
            assertNull(f.owner.activeExecutionId(firstExecution))
            assertEquals(RunState.COMPLETED, f.owner.state.value.result?.state)
            assertNull(f.owner.state.value.queued)
            assertTrue(f.uncaught.toString(), f.uncaught.isEmpty())
        } finally { f.close() }
    }
}
