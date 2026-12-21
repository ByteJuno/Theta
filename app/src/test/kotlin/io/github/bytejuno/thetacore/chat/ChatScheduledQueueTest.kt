package io.github.bytejuno.thetacore.chat

import androidx.sqlite.driver.bundled.BundledSQLiteDriver
import io.github.bytejuno.thetacore.agent.protocol.*
import io.github.bytejuno.thetacore.agent.provider.openai.*
import io.github.bytejuno.thetacore.agent.run.ModelTarget
import io.github.bytejuno.thetacore.automation.ScheduledStatus
import io.github.bytejuno.thetacore.automation.ScheduledOutcome
import io.github.bytejuno.thetacore.plugin.*
import java.nio.file.Files
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.flow
import org.junit.Assert.*
import org.junit.Test

class ChatScheduledQueueTest {
    private class Presence : ChatTaskPresence {
        val updates = CopyOnWriteArrayList<String>()
        val finishes = CopyOnWriteArrayList<String>()
        override suspend fun update(executionId: String, progress: ChatTaskProgress) { updates += executionId }
        override suspend fun finish(executionId: String, waiting: ChatTaskProgress?) { finishes += executionId }
    }

    @Test fun completedScheduleHandsQueuedRequestToInteractivePresence() = queued("complete")
    @Test fun cancelledScheduleHoldsQueuedRequestBehindRecovery() = queued("cancel")
    @Test fun failedScheduleHoldsQueuedRequestBehindRecovery() = queued("fail")

    private fun queued(ending: String) = runBlocking {
        val store = AndroidAgentStore.open(Files.createTempDirectory("scheduled-queue").toFile(), BundledSQLiteDriver())
        val budget = PluginExecutionBudget()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val host = HostToolBridgeRoot(budget).initialize { store }
        val regular = Presence()
        val scheduled = Presence()
        val requests = AtomicInteger()
        val entered = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        val nextEntered = CompletableDeferred<Unit>()
        val nextRelease = CompletableDeferred<Unit>()
        val model = object : ModelProvider {
            override fun executionMode(request: ChatRequest) = ModelExecutionMode.GENERATION_ONLY
            override fun chat(request: ChatRequest, auth: Credentials) = flow<ModelEvent> {
                if (requests.incrementAndGet() == 1) {
                    entered.complete(Unit); release.await()
                    if (ending == "fail") {
                        // A terminal failure does not turn a network retry into the queued successor.
                        emit(Events.failed(modelError(ModelErrorCode.INVALID_REQUEST, "fixture model failure")))
                        return@flow
                    }
                } else {
                    nextEntered.complete(Unit); nextRelease.await()
                }
                emit(Events.started("task", request.model)); emit(Events.text(0, "Done"))
                emit(Events.end(0)); emit(Events.finished(FinishReason.STOP))
            }
        }
        val snapshot = OpenAiRunSnapshot(OpenAiProviderSettings("test", "https://example.invalid/v1", "test"), ApiKeyCredentials("test"))
        val owner = ChatSessionOwner(scope, { host }, { snapshot }, presence = regular,
            targetForRun = { ModelTarget("test", model, Credentials { "test" }) })
        try {
            val cancellation = CompletableDeferred<ScheduledOutcome>()
            val run = scope.async { owner.scheduledRuns.run("Read", ScheduledChatContext(snapshot, ChatPromptSnapshot(), scheduled, testArchive(),
                onCancelledOutcome = { cancellation.complete(it) }), { true }, {}) }
            withTimeout(10_000) { entered.await() }
            owner.select(owner.state.value.activeSessionIds.single()).join()
            val initial = owner.state.value
            // A background run never acknowledges a draft in the foreground composer.
            assertEquals(0L, initial.acceptedMessages)
            val token = requireNotNull(initial.executionId)
            val session = requireNotNull(initial.sessionId)
            assertEquals(ChatComposerAvailability(true, true, false, true),
                chatComposerAvailability(initial, false, ChatDraftSnapshot("Follow-up", emptyList(), null)))
            owner.controls.enqueue(session, "Follow-up", emptyList(), emptyList(), null, false).join()
            assertNotNull(owner.state.value.queued)
            assertFalse(chatComposerAvailability(owner.state.value, false, ChatDraftSnapshot("Other", emptyList(), null)).edit)
            val outcome = withTimeout(10_000) {
                if (ending == "worker") {
                    run.cancelAndJoin()
                    cancellation.await().also { assertTrue(it.cleanInterruption) }
                } else {
                    if (ending == "cancel") owner.stop(token).join() else release.complete(Unit)
                    run.await()
                }
            }
            assertEquals(when (ending) {
                "complete" -> ScheduledStatus.COMPLETE
                "fail" -> ScheduledStatus.FAILED
                "cancel" -> ScheduledStatus.STOPPED
                else -> ScheduledStatus.ATTENTION
            }, outcome.status)
            assertEquals(listOf(token), scheduled.finishes)
            if (ending == "complete") {
                withTimeout(10_000) { nextEntered.await() }
                assertEquals(2, requests.get())
                assertNull(owner.state.value.queued)
                val successor = requireNotNull(owner.state.value.executionId)
                assertNotEquals(token, successor)
                assertFalse(regular.updates.isEmpty())
                assertEquals(setOf(successor), regular.updates.toSet())
                assertFalse(successor in scheduled.updates)
                // Scheduled-run cleanup and its stale notification cannot stop the queued successor.
                owner.stop(token).join()
                assertTrue(owner.state.value.active)
                assertEquals(successor, owner.state.value.executionId)
                nextRelease.complete(Unit)
                withTimeout(10_000) { while (owner.state.value.active) delay(10) }
                assertEquals(listOf(successor), regular.finishes)
                assertNull(owner.state.value.recovery)
            } else {
                val held = requireNotNull(owner.state.value.queued)
                assertTrue(held.held)
                assertTrue(owner.state.value.forkBlocked)
                assertTrue(owner.state.value.recovery!!.identity.unattended)
                owner.controls.sendHeld(session, held.id).join()
                assertEquals(1, requests.get())
                assertEquals(initial.acceptedMessages, owner.state.value.acceptedMessages)
                assertTrue(owner.state.value.queued!!.held)
                assertTrue(regular.updates.isEmpty())
                owner.controls.cancel(session, held.id).join()
                assertEquals(ChatComposerAvailability(false, false, false, false),
                    chatComposerAvailability(owner.state.value, false, ChatDraftSnapshot("Follow-up", emptyList(), null)))
            }
        } finally {
            release.complete(Unit); nextRelease.complete(Unit)
            scope.coroutineContext[Job]!!.cancelAndJoin(); budget.close(); store.close()
        }
    }

    @Test fun cancellingAWorkerReturnsConfirmedInterruptionWithoutSendingAHeldMessage() = queued("worker")
}
