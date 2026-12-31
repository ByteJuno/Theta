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
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicInteger

class ChatMultiSessionParallelTest {
    private class RecordingPresence : ChatTaskPresence {
        val updates = CopyOnWriteArrayList<Pair<String, ChatTaskProgress>>()
        val finishes = CopyOnWriteArrayList<Pair<String, ChatTaskProgress?>>()
        override suspend fun update(executionId: String, progress: ChatTaskProgress) {
            updates += executionId to progress
        }
        override suspend fun finish(executionId: String, waiting: ChatTaskProgress?) {
            finishes += executionId to waiting
        }
    }

    private suspend fun await(predicate: () -> Boolean) = withTimeout(10_000) {
        while (!predicate()) delay(10)
    }

    private fun lastUserText(request: ChatRequest): String =
        request.messages.last { it.role == Role.USER }.parts.filterIsInstance<ContentPart.Text>().joinToString("") { it.text }

    @Test fun twoInteractiveSessionsRunConcurrentlyWithIsolatedStreamsAndSelectiveStop() = runBlocking {
        val root = Files.createTempDirectory("multi-session-parallel").toFile()
        val store = AndroidAgentStore.open(root, BundledSQLiteDriver())
        val budget = PluginExecutionBudget()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val failures = CopyOnWriteArrayList<Throwable>()
        val startedByPrompt = ConcurrentHashMap<String, CompletableDeferred<Unit>>()
        val releaseByPrompt = mapOf(
            "task-a" to CompletableDeferred<Unit>(),
            "task-b" to CompletableDeferred<Unit>(),
        )
        val requestedModels = java.util.concurrent.ConcurrentHashMap<String, String>()
        val modelForSession = java.util.concurrent.ConcurrentHashMap<String, String>()
        val requests = AtomicInteger()
        val model = object : ModelProvider {
            override fun executionMode(request: ChatRequest) = ModelExecutionMode.GENERATION_ONLY
            override fun chat(request: ChatRequest, auth: Credentials): Flow<ModelEvent> = flow {
                val prompt = lastUserText(request)
                requestedModels[prompt] = request.model
                val reply = if (prompt == "task-a") "alpha-stream" else "beta-stream"
                emit(Events.started("r-${requests.incrementAndGet()}", request.model))
                emit(Events.text(0, reply))
                startedByPrompt.computeIfAbsent(prompt) { CompletableDeferred() }.complete(Unit)
                releaseByPrompt[prompt]?.await()
                emit(Events.end(0))
                emit(Events.finished(FinishReason.STOP))
            }
        }
        val snapshot = OpenAiRunSnapshot(OpenAiProviderSettings("test", "https://example.invalid/v1", "model"), ApiKeyCredentials("test"))
        val host = HostToolBridgeRoot(budget).initialize { store }
        val owner = ChatSessionOwner(
            scope,
            { host },
            { snapshot },
            sessionConfiguration = { id -> OpenAiRunSnapshot(
                OpenAiProviderSettings("test", "https://example.invalid/v1", modelForSession[id] ?: "model"),
                ApiKeyCredentials("test")) },
            diagnostic = { failures += it },
            targetForRun = { ModelTarget("test", model, Credentials { "test" }) },
        )
        try {
            owner.open().join()
            val sessionA = requireNotNull(owner.state.value.sessionId)
            modelForSession[sessionA] = "alpha-model"
            owner.send("task-a").join()
            await { owner.previewText(sessionA) == "alpha-stream" }
            val execA = requireNotNull(owner.state.value.executionId)
            assertEquals(setOf(sessionA), owner.state.value.activeSessionIds)

            owner.newSession().join()
            val sessionB = requireNotNull(owner.state.value.sessionId)
            assertNotEquals(sessionA, sessionB)
            assertFalse(owner.state.value.active)
            assertNull(owner.state.value.executionId)
            assertEquals(setOf(sessionA), owner.state.value.activeSessionIds)
            assertEquals("", owner.previewText(sessionB))
            assertEquals("alpha-stream", owner.previewText(sessionA))

            modelForSession[sessionB] = "beta-model"
            owner.send("task-b").join()
            await { owner.previewText(sessionB) == "beta-stream" }
            assertEquals("alpha-model", requestedModels["task-a"])
            assertEquals("beta-model", requestedModels["task-b"])
            val execB = requireNotNull(owner.state.value.executionId)
            assertNotEquals(execA, execB)
            assertEquals(setOf(sessionA, sessionB), owner.state.value.activeSessionIds)
            assertEquals("alpha-stream", owner.previewText(sessionA))
            assertEquals("beta-stream", owner.previewText(sessionB))

            owner.select(sessionA).join()
            assertTrue(owner.state.value.active)
            assertEquals(execA, owner.state.value.executionId)
            assertEquals("alpha-stream", owner.state.value.draft)
            assertEquals("alpha-stream", owner.previewText())

            // Stop only the currently viewed session A; session B must continue running.
            owner.stop().join()
            await { sessionA !in owner.state.value.activeSessionIds }
            assertFalse(owner.state.value.active)
            assertEquals(R.string.chat_stopped, owner.state.value.notice)
            assertEquals(setOf(sessionB), owner.state.value.activeSessionIds)
            assertEquals("beta-stream", owner.previewText(sessionB))

            // Let session B finish in the background without stealing focus from session A.
            releaseByPrompt.getValue("task-b").complete(Unit)
            await { owner.state.value.activeSessionIds.isEmpty() }
            assertEquals(sessionA, owner.state.value.sessionId)
            assertFalse(owner.state.value.active)

            owner.select(sessionB).join()
            assertEquals(RunState.COMPLETED, owner.state.value.result?.state)
            val assistantText = owner.state.value.messages.last { it.role == Role.ASSISTANT }
                .parts.filterIsInstance<ContentPart.Text>().joinToString("") { it.text }
            assertEquals("beta-stream", assistantText)
            assertTrue(failures.toString(), failures.isEmpty())
        } finally {
            releaseByPrompt.values.forEach { it.complete(Unit) }
            owner.state.value.activeExecutionIds.values.forEach { owner.stop(it).join() }
            await { owner.state.value.activeSessionIds.isEmpty() }
            scope.coroutineContext[Job]!!.cancelAndJoin()
            budget.close(); store.close(); root.deleteRecursively()
        }
    }

    @Test fun backgroundQueuedFollowUpAndIdleDeletionWorkWhileOtherSessionsRun() = runBlocking {
        val root = Files.createTempDirectory("multi-session-queue-delete").toFile()
        val store = AndroidAgentStore.open(root, BundledSQLiteDriver())
        val budget = PluginExecutionBudget()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val failures = CopyOnWriteArrayList<Throwable>()
        val releaseFirstA = CompletableDeferred<Unit>()
        val releaseB = CompletableDeferred<Unit>()
        val followUpExecuted = CompletableDeferred<Unit>()
        val requests = AtomicInteger()
        val model = object : ModelProvider {
            override fun executionMode(request: ChatRequest) = ModelExecutionMode.GENERATION_ONLY
            override fun chat(request: ChatRequest, auth: Credentials): Flow<ModelEvent> = flow {
                val prompt = lastUserText(request)
                emit(Events.started("r-${requests.incrementAndGet()}", request.model))
                when (prompt) {
                    "first-a" -> {
                        emit(Events.text(0, "reply-first-a"))
                        releaseFirstA.await()
                    }
                    "follow-up-a" -> {
                        emit(Events.text(0, "reply-follow-up-a"))
                        followUpExecuted.complete(Unit)
                    }
                    "task-b" -> {
                        emit(Events.text(0, "reply-b"))
                        releaseB.await()
                    }
                    else -> emit(Events.text(0, "reply-other"))
                }
                emit(Events.end(0))
                emit(Events.finished(FinishReason.STOP))
            }
        }
        val snapshot = OpenAiRunSnapshot(OpenAiProviderSettings("test", "https://example.invalid/v1", "model"), ApiKeyCredentials("test"))
        val host = HostToolBridgeRoot(budget).initialize { store }
        val owner = ChatSessionOwner(
            scope,
            { host },
            { snapshot },
            diagnostic = { failures += it },
            targetForRun = { ModelTarget("test", model, Credentials { "test" }) },
        )
        try {
            store.createHistory("idle").close()
            owner.open().join()
            val idleSession = requireNotNull(owner.state.value.sessionId)
            owner.newSession().join()
            val sessionA = requireNotNull(owner.state.value.sessionId)
            owner.send("first-a").join()
            await { sessionA in owner.state.value.activeSessionIds }
            owner.controls.enqueue(sessionA, "follow-up-a", emptyList(), emptyList(), null, false).join()
            assertNotNull(owner.state.value.queued)

            owner.newSession().join()
            val sessionB = requireNotNull(owner.state.value.sessionId)
            owner.send("task-b").join()
            await { owner.state.value.activeSessionIds == setOf(sessionA, sessionB) }

            // An idle chat must not be removed if another selected chat is still running.
            owner.deleteSessions(setOf(idleSession, sessionA)).join()
            assertEquals(R.string.drawer_delete_busy, owner.state.value.error)
            assertTrue(store.sessionIds().containsAll(listOf(idleSession, sessionA, sessionB)))
            assertEquals(setOf(sessionA, sessionB), owner.state.value.activeSessionIds)
            assertTrue(failures.isEmpty())

            // Deleting an idle session succeeds while two other sessions run.
            owner.deleteSession(idleSession).join()
            assertFalse(idleSession in store.sessionIds())
            assertEquals(sessionB, owner.state.value.sessionId)
            assertEquals(setOf(sessionA, sessionB), owner.state.value.activeSessionIds)

            // Deleting a running session fails closed without interrupting it.
            owner.deleteSession(sessionA).join()
            assertTrue(sessionA in store.sessionIds())
            assertEquals(setOf(sessionA, sessionB), owner.state.value.activeSessionIds)
            assertEquals(R.string.chat_operation_failed, owner.state.value.error)
            assertEquals(1, failures.size)
            assertTrue(failures.single() is IllegalStateException)

            // Finishing session A in the background dispatches its queued follow-up without hijacking UI.
            releaseFirstA.complete(Unit)
            withTimeout(10_000) { followUpExecuted.await() }
            await { sessionA !in owner.state.value.activeSessionIds }
            assertEquals(sessionB, owner.state.value.sessionId)
            assertTrue(owner.state.value.active)

            releaseB.complete(Unit)
            await { owner.state.value.activeSessionIds.isEmpty() }

            owner.select(sessionA).join()
            val userTexts = owner.state.value.messages.filter { it.role == Role.USER }
                .map { it.parts.filterIsInstance<ContentPart.Text>().joinToString("") { p -> p.text } }
            assertEquals(listOf("first-a", "follow-up-a"), userTexts)
            assertEquals(RunState.COMPLETED, owner.state.value.result?.state)
            assertNull(owner.state.value.queued)
        } finally {
            releaseFirstA.complete(Unit)
            releaseB.complete(Unit)
            owner.state.value.activeExecutionIds.values.forEach { owner.stop(it).join() }
            await { owner.state.value.activeSessionIds.isEmpty() }
            scope.coroutineContext[Job]!!.cancelAndJoin()
            budget.close(); store.close(); root.deleteRecursively()
        }
    }

    @Test fun scheduledAndSdkRunsExecuteConcurrentlyAlongsideActiveInteractiveChat() = runBlocking {
        val root = Files.createTempDirectory("multi-session-bg-channels").toFile()
        val store = AndroidAgentStore.open(root, BundledSQLiteDriver())
        val budget = PluginExecutionBudget()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val failures = CopyOnWriteArrayList<Throwable>()
        val regularPresence = RecordingPresence()
        val scheduledPresence = RecordingPresence()
        val releaseInteractive = CompletableDeferred<Unit>()
        val releaseSdkFirst = CompletableDeferred<Unit>()
        val sdkFirstEntered = CompletableDeferred<Unit>()
        val requests = AtomicInteger()
        val model = object : ModelProvider {
            override fun executionMode(request: ChatRequest) = ModelExecutionMode.GENERATION_ONLY
            override fun chat(request: ChatRequest, auth: Credentials): Flow<ModelEvent> = flow {
                val prompt = lastUserText(request)
                emit(Events.started("r-${requests.incrementAndGet()}", request.model))
                when (prompt) {
                    "interactive" -> {
                        emit(Events.text(0, "interactive-reply"))
                        releaseInteractive.await()
                    }
                    "scheduled" -> emit(Events.text(0, "scheduled-reply"))
                    "sdk-first" -> {
                        emit(Events.text(0, "sdk-first-reply"))
                        sdkFirstEntered.complete(Unit)
                        releaseSdkFirst.await()
                    }
                    "sdk-second" -> emit(Events.text(0, "sdk-second-reply"))
                    else -> emit(Events.text(0, "other"))
                }
                emit(Events.end(0))
                emit(Events.finished(FinishReason.STOP))
            }
        }
        val snapshot = OpenAiRunSnapshot(OpenAiProviderSettings("test", "https://example.invalid/v1", "model"), ApiKeyCredentials("test"))
        val host = HostToolBridgeRoot(budget).initialize { store }
        val owner = ChatSessionOwner(
            scope,
            { host },
            { snapshot },
            diagnostic = { failures += it },
            targetForRun = { ModelTarget("test", model, Credentials { "test" }) },
            presence = regularPresence,
        )
        try {
            owner.open().join()
            val sdkSession = requireNotNull(owner.state.value.sessionId)
            owner.newSession().join()
            val interactiveSession = requireNotNull(owner.state.value.sessionId)

            owner.send("interactive").join()
            await { owner.state.value.active && interactiveSession in owner.state.value.activeSessionIds }

            // Scheduled run executes in a background session without returning BUSY or hijacking UI.
            var scheduledSession: String? = null
            val scheduledOutcome = withTimeout(10_000) {
                owner.scheduledRuns.run(
                    "scheduled",
                    ScheduledChatContext(snapshot, ChatPromptSnapshot(), scheduledPresence, testArchive()),
                    { true },
                    { scheduledSession = it },
                )
            }
            assertEquals(ScheduledStatus.COMPLETE, scheduledOutcome.status)
            assertNotNull(scheduledSession)
            assertNotEquals(interactiveSession, scheduledSession)
            assertEquals(interactiveSession, owner.state.value.sessionId)
            assertTrue(owner.state.value.active)
            assertTrue(scheduledPresence.updates.isNotEmpty())
            assertEquals(1, scheduledPresence.finishes.size)
            assertTrue(regularPresence.updates.none { it.first == scheduledPresence.finishes.single().first })

            // SDK sends concurrently to an idle background session and queues a follow-up on it while interactive runs.
            val sdkFirst = async { owner.sdkSessions.send(sdkSession, "sdk-first", emptyList()) }
            withTimeout(10_000) { sdkFirstEntered.await() }
            assertEquals(interactiveSession, owner.state.value.sessionId)
            assertEquals(setOf(interactiveSession, sdkSession), owner.state.value.activeSessionIds)

            val sdkSecond = async { owner.sdkSessions.send(sdkSession, "sdk-second", emptyList()) }
            await { owner.controls.hasQueued(sdkSession) }
            releaseSdkFirst.complete(Unit)

            val firstResult = withTimeout(10_000) { sdkFirst.await() }
            val secondResult = withTimeout(10_000) { sdkSecond.await() }
            assertEquals(SubagentStatus.COMPLETED, firstResult.status)
            assertEquals("sdk-first-reply", firstResult.outputText)
            assertEquals(SubagentStatus.COMPLETED, secondResult.status)
            assertEquals("sdk-second-reply", secondResult.outputText)
            assertEquals(interactiveSession, owner.state.value.sessionId)
            assertTrue(owner.state.value.active)

            releaseInteractive.complete(Unit)
            await { owner.state.value.activeSessionIds.isEmpty() }
            assertEquals(RunState.COMPLETED, owner.state.value.result?.state)
            assertTrue(failures.toString(), failures.isEmpty())
        } finally {
            releaseInteractive.complete(Unit)
            releaseSdkFirst.complete(Unit)
            owner.state.value.activeExecutionIds.values.forEach { owner.stop(it).join() }
            await { owner.state.value.activeSessionIds.isEmpty() }
            scope.coroutineContext[Job]!!.cancelAndJoin()
            budget.close(); store.close(); root.deleteRecursively()
        }
    }
}
