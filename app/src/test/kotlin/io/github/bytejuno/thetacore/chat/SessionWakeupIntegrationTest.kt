package io.github.bytejuno.thetacore.chat

import androidx.sqlite.driver.bundled.BundledSQLiteDriver
import io.github.bytejuno.thetacore.agent.protocol.ChatRequest
import io.github.bytejuno.thetacore.agent.protocol.ContentPart
import io.github.bytejuno.thetacore.agent.protocol.Credentials
import io.github.bytejuno.thetacore.agent.protocol.Events
import io.github.bytejuno.thetacore.agent.protocol.FinishReason
import io.github.bytejuno.thetacore.agent.protocol.ModelEvent
import io.github.bytejuno.thetacore.agent.protocol.ModelExecutionMode
import io.github.bytejuno.thetacore.agent.protocol.ModelProvider
import io.github.bytejuno.thetacore.agent.protocol.Role
import io.github.bytejuno.thetacore.agent.provider.openai.ApiKeyCredentials
import io.github.bytejuno.thetacore.agent.provider.openai.OpenAiProviderSettings
import io.github.bytejuno.thetacore.agent.provider.openai.OpenAiRunSnapshot
import io.github.bytejuno.thetacore.agent.run.ModelTarget
import io.github.bytejuno.thetacore.plugin.AndroidAgentStore
import io.github.bytejuno.thetacore.plugin.HostToolBridgeRoot
import io.github.bytejuno.thetacore.plugin.PluginExecutionBudget
import io.github.bytejuno.thetacore.sdk.terminalExecRequest
import io.github.bytejuno.thetacore.terminal.HostTerminalExecutor
import io.github.bytejuno.thetacore.terminal.LinuxEnvironmentManager
import io.github.bytejuno.thetacore.terminal.PosixProcessGroupBackend
import java.nio.file.Files
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class SessionWakeupIntegrationTest {
    private class FakeScheduler : SessionWakeupScheduler {
        override suspend fun schedule(watch: SessionWakeupWatch) = Unit
        override suspend fun cancel(watchId: String) = Unit
    }

    private class RecordingPresence : ChatTaskPresence {
        data class ResultRecord(val sessionId: String, val executionId: String, val notice: Int, val attention: Boolean)
        val results = CopyOnWriteArrayList<ResultRecord>()
        override suspend fun update(executionId: String, progress: ChatTaskProgress) = Unit
        override suspend fun finish(executionId: String, waiting: ChatTaskProgress?) = Unit
        override suspend fun result(sessionId: String, executionId: String, state: ChatState, notice: Int, attention: Boolean) {
            results += ResultRecord(sessionId, executionId, notice, attention)
        }
    }

    private suspend fun await(predicate: () -> Boolean) = withTimeout(10_000) {
        while (!predicate()) delay(15)
    }

    private fun lastUserText(request: ChatRequest): String =
        request.messages.last { it.role == Role.USER }.parts.filterIsInstance<ContentPart.Text>().joinToString("") { it.text }

    @Test
    fun timerWakeupResumesBackgroundSessionSuppressingIntermediateResultAndDeliveringFinal() = runBlocking {
        val root = Files.createTempDirectory("wakeup-int-chat").toFile()
        val wakeupDir = Files.createTempDirectory("wakeup-int-store").toFile()
        val store = AndroidAgentStore.open(root, BundledSQLiteDriver())
        val budget = PluginExecutionBudget()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val presence = RecordingPresence()
        val seenPrompts = CopyOnWriteArrayList<String>()
        val requests = AtomicInteger()
        lateinit var owner: ChatSessionOwner
        val coordinator = SessionWakeupCoordinator(
            store = SessionWakeupStore(wakeupDir),
            scheduler = FakeScheduler(),
            scope = scope,
            presence = presence,
            wakeSession = { sid, ev -> owner.wakeFromEvent(sid, ev) },
        )
        val model = object : ModelProvider {
            override fun executionMode(request: ChatRequest) = ModelExecutionMode.GENERATION_ONLY
            override fun chat(request: ChatRequest, auth: Credentials): Flow<ModelEvent> = flow {
                val prompt = lastUserText(request)
                seenPrompts += prompt
                val reply = if (prompt.contains("background_task_event")) "PR merged!" else "Waiting for CI..."
                emit(Events.started("r-${requests.incrementAndGet()}", request.model))
                emit(Events.text(0, reply))
                emit(Events.end(0))
                emit(Events.finished(FinishReason.STOP))
            }
        }
        val snapshot = OpenAiRunSnapshot(OpenAiProviderSettings("test", "https://example.invalid/v1", "model"), ApiKeyCredentials("test"))
        val host = HostToolBridgeRoot(budget).initialize { store }
        owner = ChatSessionOwner(
            scope = scope,
            service = { host },
            configuration = { snapshot },
            targetForRun = { ModelTarget("test", model, Credentials { "test" }) },
            presence = presence,
            sessionWakeups = coordinator,
        )
        try {
            coordinator.initialize()
            owner.open().join()
            val sessionA = requireNotNull(owner.state.value.sessionId)
            val watch = coordinator.registerTimerWatch(
                sessionId = sessionA,
                delaySeconds = 60,
                prompt = "Check PR #42 and merge",
                label = "PR #42 CI",
                cancelCondition = WakeupCancelCondition.USER_MESSAGE,
            )
            // Send first turn on sessionA using a direct history append? No, owner.send triggers onUserMessageSent which drops USER_MESSAGE,
            // so register a NEVER watch instead (same as a tool registered during turn 1).
            coordinator.cancelWatch(sessionA, watch.id)
            owner.send("Open PR #42").join()
            await { seenPrompts.size == 1 && sessionA !in owner.state.value.activeSessionIds }
            await { presence.results.any { it.sessionId == sessionA } }
            val turn1ExecId = presence.results.single { it.sessionId == sessionA }.executionId

            // Register a NEVER watch so turn 2 completes with a pending wakeup (same as tool registered during turn 2).
            val persistentWatch = coordinator.registerTimerWatch(
                sessionId = sessionA,
                delaySeconds = 60,
                prompt = "Check PR #42 and merge",
                label = "PR #42 CI",
                cancelCondition = WakeupCancelCondition.NEVER,
            )
            presence.results.clear()
            owner.send("Wait for CI").join()
            await { seenPrompts.size == 2 && sessionA !in owner.state.value.activeSessionIds }
            delay(150)
            // Result notification suppressed because persistentWatch is still pending for sessionA.
            assertTrue(
                "Expected intermediate result suppressed (turn1=$turn1ExecId), got: ${presence.results}",
                presence.results.isEmpty(),
            )

            // Switch foreground UI to sessionB before waking sessionA.
            owner.newSession().join()
            val sessionB = requireNotNull(owner.state.value.sessionId)
            assertTrue(sessionA != sessionB)

            assertTrue(owner.state.value.runningSessionIds.isEmpty())
            coordinator.registerProcessWatch(sessionA, "build", "Build", true, 120, null)
            await { owner.state.value.monitoringSessionIds == setOf(sessionA) }
            assertTrue(owner.state.value.pendingWakeups.isEmpty())
            assertTrue(owner.state.value.activeSessionIds.isEmpty())
            coordinator.watchesBySession.value.getValue(sessionA).filter { it.isMonitoring }.forEach {
                coordinator.cancelWatch(sessionA, it.id)
            }
            await { owner.state.value.runningSessionIds.isEmpty() }

            coordinator.onTimerFired(persistentWatch.id)
            await { seenPrompts.size == 3 && sessionA !in owner.state.value.activeSessionIds }
            assertTrue(seenPrompts[2].contains("\"kind\":\"TIMER\""))
            assertTrue(seenPrompts[2].contains("Check PR #42 and merge"))

            await { presence.results.any { it.sessionId == sessionA } }
            assertEquals(1, presence.results.count { it.sessionId == sessionA })
            assertEquals(sessionB, owner.state.value.sessionId)
            store.openHistory(sessionA).use { disk ->
                val messages = disk.page(null, 40).messages
                val event = messages.single { it.taskEventId != null }
                assertEquals(event.taskEventId, disk.lastTaskEventId())
                assertEquals(2, buildConversationTurns(messages, 0L).size)
            }
        } finally {
            scope.cancel()
            store.close()
            root.deleteRecursively()
            wakeupDir.deleteRecursively()
        }
    }

    @Test
    fun realTerminalExitWakesSessionWithOutputTail() = runBlocking {
        val workDir = Files.createTempDirectory("wakeup-term-work").toFile()
        val scratchDir = Files.createTempDirectory("wakeup-term-scratch").toFile()
        val linuxDir = Files.createTempDirectory("wakeup-term-linux").toFile()
        val storeDir = Files.createTempDirectory("wakeup-term-store").toFile()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val delivered = CopyOnWriteArrayList<SessionWakeupEvent>()
        val executor = HostTerminalExecutor(
            defaultWorkingDirProvider = { workDir },
            localBackend = PosixProcessGroupBackend(scratchDir),
            linuxManager = LinuxEnvironmentManager(linuxDir),
        )
        val coordinator = SessionWakeupCoordinator(
            store = SessionWakeupStore(storeDir),
            scheduler = FakeScheduler(),
            scope = scope,
            observeProcessExit = { tid, cb -> executor.observeSessionExit(tid, cb) },
            unobserveProcessExit = { tid -> executor.unobserveSessionExit(tid) },
            isProcessRunning = { tid -> executor.isSessionRunning(tid) },
            readProcessTail = { tid -> executor.readSessionTail(tid) },
            wakeSession = { _, ev ->
                delivered += ev
                WakeDeliveryResult.DISPATCHED
            },
        )
        try {
            coordinator.initialize()
            val started = executor.startSession(terminalExecRequest("echo done-42"))
            coordinator.registerProcessWatch(
                sessionId = "s-term",
                terminalSessionId = started.sessionId,
                label = "Echo test",
                notifyOnExit = true,
                notifyAfterSeconds = null,
                wakeupPrompt = "Report output",
            )
            await { delivered.size == 1 }
            val ev = delivered.single()
            assertEquals(SessionWakeupKind.PROCESS_EXIT, ev.kind)
            assertEquals(0, ev.exitCode)
            assertTrue("Expected tail to contain done-42, got: ${ev.outputTail}", ev.outputTail.orEmpty().contains("done-42"))
        } finally {
            executor.stopAllSessions()
            scope.cancel()
            workDir.deleteRecursively()
            scratchDir.deleteRecursively()
            linuxDir.deleteRecursively()
            storeDir.deleteRecursively()
        }
    }
}
