package io.github.bytejuno.thetacore.chat

import io.github.bytejuno.thetacore.sdk.TerminalMode
import io.github.bytejuno.thetacore.sdk.ToolEffect
import io.github.bytejuno.thetacore.sdk.ToolEnv
import io.github.bytejuno.thetacore.terminal.TerminalSessionExitEvent
import java.nio.file.Files
import java.util.concurrent.CopyOnWriteArrayList
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SessionWakeupCoordinatorTest {
    private class FakeScheduler : SessionWakeupScheduler {
        val scheduled = CopyOnWriteArrayList<SessionWakeupWatch>()
        val cancelled = CopyOnWriteArrayList<String>()
        override suspend fun schedule(watch: SessionWakeupWatch) {
            scheduled += watch
        }
        override suspend fun cancel(watchId: String) {
            cancelled += watchId
        }
    }

    private class RecordingPresence : ChatTaskPresence {
        val owners = CopyOnWriteArrayList<Pair<String, String?>>()
        override suspend fun update(executionId: String, progress: ChatTaskProgress, meta: ChatTaskRunMeta?) {
            owners += executionId to meta?.sessionId
            update(executionId, progress)
        }
        val updates = CopyOnWriteArrayList<Pair<String, ChatTaskProgress>>()
        val finishes = CopyOnWriteArrayList<Pair<String, ChatTaskProgress?>>()
        override suspend fun update(executionId: String, progress: ChatTaskProgress) {
            updates += executionId to progress
        }
        override suspend fun finish(executionId: String, waiting: ChatTaskProgress?) {
            finishes += executionId to waiting
        }
    }

    private suspend fun await(predicate: () -> Boolean) = withTimeout(5_000) {
        while (!predicate()) delay(10)
    }

    private fun testEnv(sessionId: String = "s1", unattended: Boolean = false) = ToolEnv(
        runId = "r1",
        sessionId = sessionId,
        callId = "call1",
        unattended = unattended,
        onProgress = { _, _ -> },
        onApproval = { _, _ -> true },
    )

    @Test fun liveBatchesAreDistinctFromDeadlineTimersAndClearOnStopOrCompletion() = runBlocking<Unit> {
        val dir = Files.createTempDirectory("background-batches").toFile()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val presence = RecordingPresence()
        val delivered = CopyOnWriteArrayList<String>()
        try {
            val coordinator = SessionWakeupCoordinator(SessionWakeupStore(dir), FakeScheduler(), scope,
                presence = presence) { session, _ -> delivered += session; WakeDeliveryResult.DISPATCHED }
            val background = io.github.bytejuno.thetacore.subagent.DelegationBackground(scope) { coordinator }
            val release = CompletableDeferred<Unit>()
            for (session in listOf("one", "two")) {
                background.submit(session, "batch", 2, io.github.bytejuno.thetacore.agent.run.ToolCallAncestry()) {
                    if (session == "one") awaitCancellation() else release.await()
                }
            }
            await { presence.updates.size == 2 }
            fun state() = ChatState(sessionId = "other").withSessionWatches(coordinator.watchesBySession.value,
                coordinator.liveDelegations.value)
            assertEquals(setOf("one", "two"), state().runningSessionIds)
            assertFalse(state().isExecuting("one"))
            assertTrue(ChatState().withSessionWatches(coordinator.watchesBySession.value).runningSessionIds.isEmpty())
            val second = presence.owners.single { it.second == "two" }.first
            assertTrue(isDelegationPresence(second))
            assertEquals("two", state().monitorSessions[second])
            background.stopSession("one")
            await { presence.finishes.size == 1 && coordinator.watchesBySession.value["one"].isNullOrEmpty() }
            assertEquals(setOf("two"), state().runningSessionIds)
            release.complete(Unit)
            await { delivered.isNotEmpty() && coordinator.watchesBySession.value.isEmpty() }
            assertEquals(listOf("two"), delivered.toList())
            assertTrue(state().monitorSessions.isEmpty())
            assertEquals(presence.owners.map { it.first }.toSet(), presence.finishes.map { it.first }.toSet())
        } finally { scope.cancel(); dir.deleteRecursively() }
    }

    @Test fun displayFailureDoesNotRetryOrSuppressTheBatch() = runBlocking<Unit> {
        val dir = Files.createTempDirectory("batch-presence-denied").toFile()
        var calls = 0
        var finishes = 0
        val denied = object : ChatTaskPresence {
            override suspend fun update(executionId: String, progress: ChatTaskProgress) = error("service denied")
            override suspend fun finish(executionId: String, waiting: ChatTaskProgress?) { finishes++ }
        }
        try {
            val coordinator = SessionWakeupCoordinator(SessionWakeupStore(dir), FakeScheduler(), this,
                presence = denied) { _, _ -> error("unexpected wake") }
            val failure = runCatching {
                coordinator.runWithDelegationPresence("parent") {
                    calls++
                    assertEquals("parent", coordinator.liveDelegations.value.values.single())
                    error("worker failure")
                }
            }.exceptionOrNull()
            assertEquals("worker failure", failure?.message)
            assertEquals(1, calls)
            assertEquals(1, finishes)
            assertTrue(coordinator.liveDelegations.value.isEmpty())
        } finally { dir.deleteRecursively() }
    }

    @Test fun cancelledDispatchRetainsIdentityAndUnlocksQueueForRetry() = runBlocking<Unit> {
        val dir = Files.createTempDirectory("wake-cancel").toFile()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val attempted = mutableListOf<String>()
        try {
            val store = SessionWakeupStore(dir)
            val coordinator = SessionWakeupCoordinator(store, FakeScheduler(), scope) { _, event ->
                attempted += event.id
                if (attempted.size == 1) throw kotlinx.coroutines.CancellationException("interrupted admission")
                WakeDeliveryResult.DISPATCHED
            }
            val watch = coordinator.registerTimerWatch("home", 60, "resume")
            val failure = runCatching { coordinator.onTimerFired(watch.id) }.exceptionOrNull()
            assertTrue(failure is kotlinx.coroutines.CancellationException)
            assertEquals(WakeupTaskPhase.INTERRUPTED, store.read().trail.last().phase)
            assertEquals(attempted.single(), store.read().pendingEvents.single().id)
            coordinator.drainSession("home")
            coordinator.drainSession("home")
            assertEquals(2, attempted.size)
            assertEquals(attempted.first(), attempted.last())
            assertTrue(store.read().pendingEvents.isEmpty())
            assertEquals(1, store.read().autoWakeCounts["home"])
        } finally { scope.cancel(); dir.deleteRecursively() }
    }

    @Test fun queuedLongTaskSurvivesRepeatedRestartAndPauseWithoutDuplicateDelivery() = runBlocking<Unit> {
        val dir = Files.createTempDirectory("wake-stress").toFile()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val delivered = mutableListOf<String>()
        try {
            fun open() = SessionWakeupCoordinator(SessionWakeupStore(dir), FakeScheduler(), scope) { _, event ->
                delay(1)
                delivered += event.id
                WakeDeliveryResult.DISPATCHED
            }
            var coordinator = open()
            repeat(30) { n ->
                val watch = coordinator.registerTimerWatch("home", 60, "step-$n")
                coordinator.holdDelivery("home", true)
                coordinator.onTimerFired(watch.id)
                if (n % 3 == 0) coordinator = open().also { it.initialize() }
                assertEquals(n, delivered.size)
                coordinator.holdDelivery("home", false)
                coordinator.finishContinuation("home", true)
                coordinator.onTimerFired(watch.id)
                assertEquals(n + 1, delivered.size)
            }
            assertEquals(30, delivered.toSet().size)
            assertEquals(30, SessionWakeupStore(dir).read().autoWakeCounts["home"])
        } finally { scope.cancel(); dir.deleteRecursively() }
    }

    @Test fun heldResultsSurviveRestartAndResumeOnce() = runBlocking {
        val dir = Files.createTempDirectory("hold-restart").toFile()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val delivered = CopyOnWriteArrayList<SessionWakeupEvent>()
        fun coordinator() = SessionWakeupCoordinator(
            store = SessionWakeupStore(dir), scheduler = FakeScheduler(), scope = scope,
            wakeSession = { _, event -> delivered += event; WakeDeliveryResult.DISPATCHED },
        )
        try {
            val original = coordinator()
            original.initialize()
            val watch = original.registerTimerWatch("home", 60, "resume")
            original.holdDelivery("home", true)
            original.onTimerFired(watch.id)
            val restarted = coordinator()
            restarted.initialize()
            assertTrue(delivered.isEmpty())
            assertTrue(restarted.watchesBySession.value.getValue("home").single().held)
            restarted.holdDelivery("home", false)
            restarted.drainSession("home")
            assertEquals(watch.id, delivered.single().watchId)
            restarted.finishContinuation("home", true)
            val rows = restarted.timeline.value.getValue("home")
            assertEquals(WakeupTaskPhase.FINISHED, rows.last().phase)
            assertTrue(rows.all { it.group == watch.id })
            restarted.onSessionDeleted("home")
            assertTrue(restarted.timeline.value.isEmpty())
        } finally {
            scope.cancel()
            dir.deleteRecursively()
        }
    }

    @Test
    fun storeRoundTripPersistsWatchesEventsAndCounts() {
        val dir = Files.createTempDirectory("wakeup-store").toFile()
        try {
            val store = SessionWakeupStore(dir)
            val watch = SessionWakeupWatch(
                id = "wake-1",
                sessionId = "s1",
                kind = SessionWakeupKind.TIMER,
                label = "PR #42 CI",
                prompt = "Check CI status",
                createdAtMs = 1000L,
                triggerAtMs = 61_000L,
                intervalSeconds = 60,
                remainingIterations = 3,
                cancelCondition = WakeupCancelCondition.USER_MESSAGE,
            )
            val event = SessionWakeupEvent(
                id = "ev-1",
                sessionId = "s1",
                watchId = "wake-1",
                kind = SessionWakeupKind.TIMER,
                label = "PR #42 CI",
                prompt = "Check CI status",
                createdAtMs = 61_000L,
                iterationRemaining = 2,
            )
            val book = SessionWakeupBook(
                watches = listOf(watch),
                pendingEvents = listOf(event),
                autoWakeCounts = mapOf("s1" to 4),
            )
            store.write(book)
            val read = store.read()
            assertEquals(book, read)
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun recurringTimerReschedulesAndCompletesAfterMaxIterations() = runBlocking {
        val dir = Files.createTempDirectory("wakeup-recurring").toFile()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val scheduler = FakeScheduler()
        val delivered = CopyOnWriteArrayList<SessionWakeupEvent>()
        var clock = 1_000L
        try {
            val coordinator = SessionWakeupCoordinator(
                store = SessionWakeupStore(dir),
                scheduler = scheduler,
                scope = scope,
                now = { clock },
                wakeSession = { _, ev ->
                    delivered += ev
                    WakeDeliveryResult.DISPATCHED
                },
            )
            coordinator.initialize()
            val watch = coordinator.registerTimerWatch(
                sessionId = "s1",
                delaySeconds = 30,
                prompt = "Check PR checks",
                label = "PR checks",
                intervalSeconds = 60,
                maxIterations = 2,
            )
            assertEquals(1, scheduler.scheduled.size)

            clock = 31_000L
            coordinator.onTimerFired(watch.id)
            assertEquals(1, delivered.size)
            assertEquals(1, delivered[0].iterationRemaining)
            assertEquals(2, scheduler.scheduled.size)
            assertEquals(91_000L, scheduler.scheduled[1].triggerAtMs)
            assertEquals(1, coordinator.listWatches("s1").size)

            clock = 91_000L
            coordinator.onTimerFired(watch.id)
            assertEquals(2, delivered.size)
            assertEquals(0, delivered[1].iterationRemaining)
            assertTrue(coordinator.listWatches("s1").isEmpty())
            assertFalse(coordinator.hasPendingWakeupsNow("s1"))
        } finally {
            scope.cancel()
            dir.deleteRecursively()
        }
    }

    @Test
    fun processExitDeliversTailCancelsHeartbeatAndAnyEventWatchesAndReleasesPresence() = runBlocking {
        val dir = Files.createTempDirectory("wakeup-exit").toFile()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val scheduler = FakeScheduler()
        val presence = RecordingPresence()
        val delivered = CopyOnWriteArrayList<SessionWakeupEvent>()
        val listeners = mutableMapOf<String, (TerminalSessionExitEvent) -> Unit>()
        var running = true
        try {
            val coordinator = SessionWakeupCoordinator(
                store = SessionWakeupStore(dir),
                scheduler = scheduler,
                scope = scope,
                now = { 10_000L },
                observeProcessExit = { tid, cb -> listeners[tid] = cb },
                unobserveProcessExit = { tid -> listeners.remove(tid) },
                isProcessRunning = { running },
                readProcessTail = { "still building..." },
                presence = presence,
                wakeSession = { _, ev ->
                    delivered += ev
                    WakeDeliveryResult.DISPATCHED
                },
            )
            coordinator.initialize()
            coordinator.registerProcessWatch("s1", "term-1", "Gradle build", true, 120, "Check build result")
            val fallbackTimer = coordinator.registerTimerWatch(
                sessionId = "s1",
                delaySeconds = 300,
                prompt = "Fallback poll",
                cancelCondition = WakeupCancelCondition.ANY_EVENT,
            )
            val persistentTimer = coordinator.registerTimerWatch(
                sessionId = "s1",
                delaySeconds = 600,
                prompt = "Keep me",
                cancelCondition = WakeupCancelCondition.NEVER,
            )
            assertTrue(presence.updates.any { it.second == ChatTaskProgress.BackgroundWait("Gradle build") })

            running = false
            listeners.getValue("term-1")(
                TerminalSessionExitEvent(
                    sessionId = "term-1",
                    label = "Gradle build",
                    mode = TerminalMode.SHELL,
                    workingDirectory = "/tmp",
                    exitCode = 0,
                    durationMs = 42_000L,
                    outputTail = "BUILD SUCCESSFUL",
                    outputTruncated = false,
                    stoppedExplicitly = false,
                ),
            )
            await { delivered.size == 1 }
            val msg = delivered[0].taskPayload()
            assertTrue(msg.contains("PROCESS_EXIT"))
            assertTrue(msg.contains("\"exitCode\":0"))
            assertTrue(msg.contains("BUILD SUCCESSFUL"))
            assertTrue(scheduler.cancelled.contains(fallbackTimer.id))
            assertFalse(scheduler.cancelled.contains(persistentTimer.id))
            assertEquals(listOf(persistentTimer.id), coordinator.listWatches("s1").map { it.id })
            assertTrue(presence.finishes.any { it.first == "wakeup-bg:term-1" })
        } finally {
            scope.cancel()
            dir.deleteRecursively()
        }
    }

    @Test fun heartbeatOnlyAndExitShareOneSlotUntilLastMonitorLeaves() = runBlocking<Unit> {
        val dir = Files.createTempDirectory("monitor-slot").toFile()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val presence = RecordingPresence()
        try {
            val coordinator = SessionWakeupCoordinator(SessionWakeupStore(dir), FakeScheduler(), scope,
                presence = presence, isProcessRunning = { false }) { _, _ -> error("no delivery") }
            coordinator.registerTimerWatch("s", 60, "later")
            assertTrue(presence.updates.isEmpty())
            coordinator.registerProcessWatch("s", "term", "job", true, 60, null)
            assertEquals("wakeup-bg:term" to "s", presence.owners.single())
            val exit = coordinator.listWatches("s").single { it.kind == SessionWakeupKind.PROCESS_EXIT }
            val heartbeat = coordinator.listWatches("s").single { it.kind == SessionWakeupKind.PROCESS_HEARTBEAT }
            assertTrue(coordinator.cancelWatch("s", exit.id))
            assertTrue(presence.finishes.isEmpty())
            assertEquals(ChatTaskProgress.BackgroundWait("job", alarmOnly = true), presence.updates.last().second)
            coordinator.onTimerFired(heartbeat.id)
            assertEquals("wakeup-bg:term", presence.finishes.single().first)
            coordinator.registerProcessWatch("s", "other", "other job", false, 60, null)
            assertEquals("wakeup-bg:other" to "s", presence.owners.last())
            coordinator.onUserMessageSent("s")
            assertEquals("wakeup-bg:other", presence.finishes.last().first)
        } finally { scope.cancel(); dir.deleteRecursively() }
    }

    @Test
    fun explicitStopAndDeadHeartbeatDoNotWakeSession() = runBlocking {
        val dir = Files.createTempDirectory("wakeup-silent").toFile()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val scheduler = FakeScheduler()
        val delivered = CopyOnWriteArrayList<SessionWakeupEvent>()
        val listeners = mutableMapOf<String, (TerminalSessionExitEvent) -> Unit>()
        try {
            val coordinator = SessionWakeupCoordinator(
                store = SessionWakeupStore(dir),
                scheduler = scheduler,
                scope = scope,
                observeProcessExit = { tid, cb -> listeners[tid] = cb },
                isProcessRunning = { false },
                wakeSession = { _, ev ->
                    delivered += ev
                    WakeDeliveryResult.DISPATCHED
                },
            )
            coordinator.initialize()
            coordinator.registerProcessWatch("s1", "term-2", "Long job", true, 30, null)
            val heartbeat = coordinator.listWatches("s1").first { it.kind == SessionWakeupKind.PROCESS_HEARTBEAT }
            coordinator.onTimerFired(heartbeat.id)
            assertTrue(delivered.isEmpty())

            listeners.getValue("term-2")(
                TerminalSessionExitEvent(
                    sessionId = "term-2",
                    label = "Long job",
                    mode = TerminalMode.SHELL,
                    workingDirectory = "/tmp",
                    exitCode = 143,
                    durationMs = 5_000L,
                    outputTail = "",
                    outputTruncated = false,
                    stoppedExplicitly = true,
                ),
            )
            delay(100)
            assertTrue(delivered.isEmpty())
            assertTrue(coordinator.listWatches("s1").isEmpty())
        } finally {
            scope.cancel()
            dir.deleteRecursively()
        }
    }

    @Test
    fun fastExitInsideObserveCallbackStillWakesSession() = runBlocking {
        val dir = Files.createTempDirectory("wakeup-fast-exit").toFile()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val delivered = CopyOnWriteArrayList<SessionWakeupEvent>()
        try {
            val coordinator = SessionWakeupCoordinator(
                store = SessionWakeupStore(dir),
                scheduler = FakeScheduler(),
                scope = scope,
                observeProcessExit = { tid, cb ->
                    cb(
                        TerminalSessionExitEvent(
                            sessionId = tid,
                            label = "Quick echo",
                            mode = TerminalMode.SHELL,
                            workingDirectory = "/tmp",
                            exitCode = 0,
                            durationMs = 50L,
                            outputTail = "done-fast",
                            outputTruncated = false,
                            stoppedExplicitly = false,
                        ),
                    )
                },
                wakeSession = { _, ev ->
                    delivered += ev
                    WakeDeliveryResult.DISPATCHED
                },
            )
            coordinator.initialize()
            coordinator.registerProcessWatch("s1", "term-fast", "Quick echo", true, null, null)
            await { delivered.size == 1 }
            assertEquals("done-fast", delivered[0].outputTail)
            assertTrue(coordinator.listWatches("s1").isEmpty())
        } finally {
            scope.cancel()
            dir.deleteRecursively()
        }
    }

    @Test
    fun deferredBusyEventDrainsOnSessionIdle() = runBlocking {
        val dir = Files.createTempDirectory("wakeup-busy").toFile()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val delivered = CopyOnWriteArrayList<SessionWakeupEvent>()
        var busy = true
        try {
            val coordinator = SessionWakeupCoordinator(
                store = SessionWakeupStore(dir),
                scheduler = FakeScheduler(),
                scope = scope,
                wakeSession = { _, ev ->
                    if (busy) WakeDeliveryResult.DEFERRED_BUSY else {
                        delivered += ev
                        WakeDeliveryResult.DISPATCHED
                    }
                },
            )
            coordinator.initialize()
            val watch = coordinator.registerTimerWatch("s1", 10, "Check now")
            coordinator.onTimerFired(watch.id)
            assertTrue(delivered.isEmpty())
            assertTrue(coordinator.hasPendingWakeupsNow("s1"))

            assertTrue(coordinator.watchesBySession.value.getValue("s1").single().awaitingDelivery)
            busy = false
            coordinator.onSessionIdle("s1")
            // The callback records delivery before drainSession persists and publishes the empty queue.
            await { !coordinator.hasPendingWakeupsNow("s1") }
            assertEquals(listOf(watch.id), delivered.map { it.watchId })
        } finally {
            scope.cancel()
            dir.deleteRecursively()
        }
    }

    @Test
    fun userMessageResetsCapPreservesNeverAndClearsLimit() = runBlocking {
        val dir = Files.createTempDirectory("wakeup-cap").toFile()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val delivered = CopyOnWriteArrayList<SessionWakeupEvent>()
        var clock = 1_000L
        try {
            val coordinator = SessionWakeupCoordinator(
                store = SessionWakeupStore(dir),
                scheduler = FakeScheduler(),
                scope = scope,
                now = { clock },
                autoWakeCap = 2,
                wakeSession = { _, ev ->
                    delivered += ev
                    WakeDeliveryResult.DISPATCHED
                },
            )
            coordinator.initialize()
            val neverWatch = coordinator.registerTimerWatch(
                sessionId = "s1",
                delaySeconds = 60,
                prompt = "Persistent",
                intervalSeconds = 60,
                maxIterations = 5,
                cancelCondition = WakeupCancelCondition.NEVER,
            )
            val userWatch = coordinator.registerTimerWatch(
                sessionId = "s1",
                delaySeconds = 60,
                prompt = "Cancel on user",
                cancelCondition = WakeupCancelCondition.USER_MESSAGE,
            )
            // Hit cap = 2
            clock += 60_000L
            coordinator.onTimerFired(neverWatch.id)
            clock += 60_000L
            coordinator.onTimerFired(neverWatch.id)
            assertEquals(2, delivered.size)

            // Third fire hits autoWakeCap
            clock += 60_000L
            coordinator.onTimerFired(neverWatch.id)
            assertEquals(2, delivered.size)
            assertTrue("s1" in coordinator.autoWakeLimitReached.value)
            assertTrue(coordinator.listWatches("s1").isEmpty())

            // Re-register both condition types and send user message: NEVER stays, USER_MESSAGE dropped, limit cleared
            val keep = coordinator.registerTimerWatch("s1", 60, "Keep", cancelCondition = WakeupCancelCondition.NEVER)
            val drop = coordinator.registerTimerWatch("s1", 60, "Drop", cancelCondition = WakeupCancelCondition.USER_MESSAGE)
            assertEquals(userWatch.cancelCondition, WakeupCancelCondition.USER_MESSAGE)
            coordinator.onUserMessageSent("s1")
            assertFalse("s1" in coordinator.autoWakeLimitReached.value)
            assertEquals(listOf(keep.id), coordinator.listWatches("s1").map { it.id })
            assertFalse(coordinator.listWatches("s1").any { it.id == drop.id })
        } finally {
            scope.cancel()
            dir.deleteRecursively()
        }
    }

    @Test
    fun stopAndDeleteCancelAllWatchesAndPendingEvents() = runBlocking {
        val dir = Files.createTempDirectory("wakeup-stop-delete").toFile()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val scheduler = FakeScheduler()
        try {
            val coordinator = SessionWakeupCoordinator(
                store = SessionWakeupStore(dir),
                scheduler = scheduler,
                scope = scope,
                wakeSession = { _, _ -> WakeDeliveryResult.DEFERRED_BUSY },
            )
            coordinator.initialize()
            val w1 = coordinator.registerTimerWatch("s1", 30, "A")
            coordinator.registerTimerWatch("s2", 30, "B")
            coordinator.onTimerFired(w1.id)
            assertTrue(coordinator.hasPendingWakeupsNow("s1"))

            coordinator.onSessionStoppedByUser("s1")
            assertFalse(coordinator.hasPendingWakeupsNow("s1"))
            assertEquals(1, coordinator.listWatches("s2").size)

            coordinator.onSessionDeleted("s2")
            assertTrue(coordinator.listWatches("s2").isEmpty())
        } finally {
            scope.cancel()
            dir.deleteRecursively()
        }
    }

    @Test
    fun restartRecoversOverdueTimersDeadProcessesAndLiveProcesses() = runBlocking {
        val dir = Files.createTempDirectory("wakeup-restart").toFile()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val scheduler = FakeScheduler()
        val presence = RecordingPresence()
        val delivered = CopyOnWriteArrayList<SessionWakeupEvent>()
        val observed = CopyOnWriteArrayList<String>()
        val baseTime = 1_000L
        try {
            val store = SessionWakeupStore(dir)
            val overdue = SessionWakeupWatch(
                id = "wake-overdue",
                sessionId = "s-timer",
                kind = SessionWakeupKind.TIMER,
                label = "Overdue check",
                prompt = "Check PR",
                createdAtMs = baseTime,
                triggerAtMs = baseTime + 10_000L,
            )
            val deadProc = SessionWakeupWatch(
                id = "wake-dead",
                sessionId = "s-dead",
                kind = SessionWakeupKind.PROCESS_EXIT,
                label = "Old build",
                createdAtMs = baseTime,
                terminalSessionId = "term-dead",
                cancelCondition = WakeupCancelCondition.NEVER,
            )
            val liveProc = SessionWakeupWatch(
                id = "wake-live",
                sessionId = "s-live",
                kind = SessionWakeupKind.PROCESS_EXIT,
                label = "Live build",
                createdAtMs = baseTime,
                terminalSessionId = "term-live",
                cancelCondition = WakeupCancelCondition.NEVER,
            )
            store.write(SessionWakeupBook(watches = listOf(overdue, deadProc, liveProc)))

            val coordinator = SessionWakeupCoordinator(
                store = store,
                scheduler = scheduler,
                scope = scope,
                now = { baseTime + 60_000L },
                observeProcessExit = { tid, _ -> observed += tid },
                isProcessRunning = { it == "term-live" },
                presence = presence,
                wakeSession = { _, ev ->
                    delivered += ev
                    WakeDeliveryResult.DISPATCHED
                },
            )
            // Calling onUserMessageSent before initialize() must not lose restart recovery.
            coordinator.onUserMessageSent("unrelated-session")
            coordinator.initialize()

            assertEquals(listOf("term-live"), observed)
            assertTrue(presence.updates.any { it.second == ChatTaskProgress.BackgroundWait("Live build") })
            assertTrue(presence.finishes.any { it.first == "wakeup-bg:term-dead" })
            val resetEvent = delivered.firstOrNull { it.sessionId == "s-dead" }
            assertNotNull(resetEvent)
            assertTrue(resetEvent!!.processLostAfterRestart)
            assertTrue(resetEvent.taskPayload().contains("PROCESS_RESET"))
            assertTrue(delivered.any { it.sessionId == "s-timer" && it.watchId == "wake-overdue" })
            assertEquals(listOf("wake-live"), coordinator.listWatches("s-live").map { it.id })
        } finally {
            scope.cancel()
            dir.deleteRecursively()
        }
    }

    @Test
    fun sessionScheduleToolValidatesAndRejectsUnattended() = runBlocking {
        val dir = Files.createTempDirectory("wakeup-tool").toFile()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        try {
            val coordinator = SessionWakeupCoordinator(
                store = SessionWakeupStore(dir),
                scheduler = FakeScheduler(),
                scope = scope,
                wakeSession = { _, _ -> WakeDeliveryResult.DISPATCHED },
            )
            val tool = SessionScheduleTool(coordinator)

            val unattended = tool.call(
                buildJsonObject {
                    put("action", "set")
                    put("delaySeconds", 60)
                    put("prompt", "Nope")
                },
                testEnv(unattended = true),
            )
            assertTrue(unattended.isError)

            val tooShort = tool.call(
                buildJsonObject {
                    put("action", "set")
                    put("delaySeconds", 3)
                    put("prompt", "Too fast")
                },
                testEnv(),
            )
            assertTrue(tooShort.isError)

            val created = tool.call(
                buildJsonObject {
                    put("action", "set")
                    put("delaySeconds", 60)
                    put("prompt", "Check GitHub CI")
                    put("label", "PR #99")
                },
                testEnv(),
            )
            assertFalse(created.isError)
            assertEquals(ToolEffect.APPLIED, created.effect)
            val watchId = coordinator.listWatches("s1").single().id

            val listed = tool.call(buildJsonObject { put("action", "list") }, testEnv())
            assertFalse(listed.isError)
            assertTrue(listed.text.contains(watchId))

            val cancelled = tool.call(
                buildJsonObject {
                    put("action", "cancel")
                    put("watchId", watchId)
                },
                testEnv(),
            )
            assertFalse(cancelled.isError)
            assertTrue(coordinator.listWatches("s1").isEmpty())
        } finally {
            scope.cancel()
            dir.deleteRecursively()
        }
    }

    @Test
    fun cancelTerminalWatchesClearsQueuedEventsAndBlockedReasonIsExposed() = kotlinx.coroutines.test.runTest {
        val dir = Files.createTempDirectory("wakeup-stop-block").toFile()
        val scope = CoroutineScope(SupervisorJob() + kotlinx.coroutines.test.StandardTestDispatcher(testScheduler))
        try {
            val listeners = mutableMapOf<String, (TerminalSessionExitEvent) -> Unit>()
            var deliveryMode = WakeDeliveryResult.DEFERRED_BUSY
            var blockReason: Int? = null
            val delivered = mutableListOf<SessionWakeupEvent>()
            val coordinator = SessionWakeupCoordinator(
                store = SessionWakeupStore(dir),
                scheduler = FakeScheduler(),
                scope = scope,
                observeProcessExit = { tid, listener -> listeners[tid] = listener },
                unobserveProcessExit = { tid -> listeners.remove(tid) },
                wakeBlockReason = { blockReason },
                wakeSession = { _, event ->
                    if (deliveryMode == WakeDeliveryResult.DISPATCHED) delivered += event
                    deliveryMode
                },
            )
            // 1. Terminal exits while session is busy, leaving a pending event queued.
            coordinator.registerProcessWatch(
                sessionId = "s1",
                terminalSessionId = "term-old",
                label = "Old CI watch",
                notifyOnExit = true,
                notifyAfterSeconds = null,
                wakeupPrompt = null,
            )
            listeners["term-old"]?.invoke(
                TerminalSessionExitEvent(
                    sessionId = "term-old",
                    label = "Old CI watch",
                    mode = io.github.bytejuno.thetacore.sdk.TerminalMode.LINUX,
                    workingDirectory = "/workspace",
                    exitCode = 1,
                    durationMs = 5000L,
                    outputTail = "cancelled",
                    outputTruncated = false,
                    stoppedExplicitly = false,
                ),
            )
            testScheduler.runCurrent()
            assertEquals(1, coordinator.watchesBySession.value["s1"]?.size)
            assertTrue(coordinator.watchesBySession.value["s1"]!!.single().awaitingDelivery)

            // Explicit terminal stop clears the already-queued stale event so idle never resumes it.
            val cleared = coordinator.cancelTerminalWatches("s1", "term-old")
            assertEquals(1, cleared)
            assertTrue(coordinator.watchesBySession.value["s1"].isNullOrEmpty())

            deliveryMode = WakeDeliveryResult.DISPATCHED
            coordinator.onSessionIdle("s1")
            testScheduler.runCurrent()
            assertTrue(delivered.isEmpty())

            // 2. When wakeSession returns BLOCKED, the specific reason resource is propagated into summary.
            deliveryMode = WakeDeliveryResult.BLOCKED
            blockReason = io.github.bytejuno.thetacore.R.string.queue_block_unknown
            coordinator.registerProcessWatch(
                sessionId = "s1",
                terminalSessionId = "term-new",
                label = "New CI watch",
                notifyOnExit = true,
                notifyAfterSeconds = null,
                wakeupPrompt = null,
                originCallId = "call-origin-1",
            )
            listeners["term-new"]?.invoke(
                TerminalSessionExitEvent(
                    sessionId = "term-new",
                    label = "New CI watch",
                    mode = io.github.bytejuno.thetacore.sdk.TerminalMode.LINUX,
                    workingDirectory = "/workspace",
                    exitCode = 0,
                    durationMs = 2000L,
                    outputTail = "ok",
                    outputTruncated = false,
                    stoppedExplicitly = false,
                ),
            )
            testScheduler.runCurrent()
            val blockedSummary = coordinator.watchesBySession.value["s1"]?.single()
            assertEquals(true, blockedSummary?.blocked)
            assertEquals(io.github.bytejuno.thetacore.R.string.queue_block_unknown, blockedSummary?.blockedReasonRes)
            val persistedEvent = SessionWakeupStore(dir).read().pendingEvents.single()
            assertEquals("call-origin-1", persistedEvent.originCallId)
        } finally {
            scope.cancel()
            dir.deleteRecursively()
        }
    }
}
