package io.github.bytejuno.thetacore.chat

import androidx.sqlite.driver.bundled.BundledSQLiteDriver
import io.github.bytejuno.thetacore.agent.protocol.*
import io.github.bytejuno.thetacore.agent.provider.openai.*
import io.github.bytejuno.thetacore.agent.run.ModelTarget
import io.github.bytejuno.thetacore.automation.ScheduledStatus
import io.github.bytejuno.thetacore.plugin.*
import java.nio.file.Files
import java.util.concurrent.CopyOnWriteArrayList
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.flow
import org.junit.Assert.*
import org.junit.Test

class ChatScheduledPresenceTest {
    private class Presence : ChatTaskPresence {
        val updates = CopyOnWriteArrayList<String>()
        val finishes = CopyOnWriteArrayList<String>()
        override suspend fun update(executionId: String, progress: ChatTaskProgress) { updates += executionId }
        override suspend fun finish(executionId: String, waiting: ChatTaskProgress?) { finishes += executionId }
    }

    @Test fun scheduledRefreshAndCompletionUseOnePresence() = lifecycle("complete")
    @Test fun scheduledRefreshAndCancellationUseOnePresence() = lifecycle("cancel")
    @Test fun scheduledRefreshAndFailureUseOnePresence() = lifecycle("fail")

    private fun lifecycle(ending: String) = runBlocking {
        val store = AndroidAgentStore.open(Files.createTempDirectory("scheduled-presence").toFile(), BundledSQLiteDriver())
        val budget = PluginExecutionBudget()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val host = HostToolBridgeRoot(budget).initialize { store }
        val regular = Presence()
        val scheduled = Presence()
        val entered = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        val model = object : ModelProvider {
            override fun executionMode(request: ChatRequest) = ModelExecutionMode.GENERATION_ONLY
            override fun chat(request: ChatRequest, auth: Credentials) = flow<ModelEvent> {
                entered.complete(Unit); release.await()
                if (ending == "fail") error("fixture model failure")
                emit(Events.started("task", request.model)); emit(Events.text(0, "Done"))
                emit(Events.end(0)); emit(Events.finished(FinishReason.STOP))
            }
        }
        val snapshot = OpenAiRunSnapshot(OpenAiProviderSettings("test", "https://example.invalid/v1", "test"), ApiKeyCredentials("test"))
        val owner = ChatSessionOwner(scope, { host }, { snapshot }, presence = regular,
            targetForRun = { ModelTarget("test", model, Credentials { "test" }) })
        try {
            val run = scope.async { owner.scheduledRuns.run("Read", ScheduledChatContext(snapshot, ChatPromptSnapshot(), scheduled, testArchive()), { true }, {}) }
            withTimeout(10_000) { entered.await() }
            // Wait for multiple actual timer refreshes, not just initial foreground admission.
            withTimeout(10_000) { while (scheduled.updates.size + regular.updates.size < 3) delay(10) }
            val session = owner.state.value.activeSessionIds.single()
            val token = owner.state.value.activeExecutionIds.getValue(session)
            assertNull(owner.state.value.sessionId)
            if (ending == "cancel") owner.stop(token).join() else release.complete(Unit)
            val outcome = withTimeout(10_000) { run.await() }
            assertEquals(if (ending == "complete") ScheduledStatus.COMPLETE else if (ending == "fail")
                ScheduledStatus.FAILED else ScheduledStatus.STOPPED, outcome.status)
            assertTrue("scheduled ticker started ordinary chat presence", regular.updates.isEmpty())
            assertTrue(regular.finishes.isEmpty())
            assertTrue(scheduled.updates.size >= 3)
            assertEquals(setOf(token), scheduled.updates.toSet())
            assertEquals(listOf(token), scheduled.finishes)
            assertFalse(owner.state.value.active)
            owner.select(session).join()
            val composer = chatComposerAvailability(owner.state.value, false, ChatDraftSnapshot("Follow-up", emptyList(), null))
            assertEquals(ending == "complete", composer.edit)
            assertEquals(ending == "complete", composer.attach)
            assertEquals(ending == "complete", composer.send)
            // The next interactive execution must switch back to ordinary presence.
            if (ending == "complete") {
                owner.newSession().join(); owner.send("Interactive").join()
                withTimeout(10_000) { while (owner.state.value.active) delay(10) }
                assertFalse(regular.updates.isEmpty()); assertEquals(1, regular.finishes.size)
                assertEquals(listOf(token), scheduled.finishes)
            }
        } finally { release.complete(Unit); scope.coroutineContext[Job]!!.cancelAndJoin(); budget.close(); store.close() }
    }
}
