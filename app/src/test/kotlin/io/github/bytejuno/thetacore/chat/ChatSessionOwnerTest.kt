package io.github.bytejuno.thetacore.chat

import androidx.sqlite.driver.bundled.BundledSQLiteDriver
import io.github.bytejuno.thetacore.R
import io.github.bytejuno.thetacore.agent.ledger.*
import io.github.bytejuno.thetacore.agent.protocol.*
import io.github.bytejuno.thetacore.agent.provider.openai.*
import io.github.bytejuno.thetacore.agent.run.*
import io.github.bytejuno.thetacore.plugin.*
import io.github.bytejuno.thetacore.sdk.*
import io.github.bytejuno.thetacore.workspace.ProjectDirectories
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.last
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.*
import org.junit.Test
import java.io.File
import java.nio.file.Files
import java.util.concurrent.atomic.AtomicInteger

class ChatSessionOwnerTest {
    @Test fun failedNewChatAndRevokedShortcutLeaveTheSelectedDraftAndPreviousChatAlone() = runBlocking {
        val folder = Files.createTempDirectory("chat-rejected-selection").toFile()
        val f = fixture(folder, AtomicInteger(), provider(false))
        try {
            val owner = f.owner
            owner.open().join()
            owner.send("original").join()
            await { !owner.state.value.active }
            val original = requireNotNull(owner.state.value.sessionId)
            owner.sessions.createGroup("removed while opening").join()
            val group = owner.state.value.groups.single().id
            owner.sessions.selectGroup(SessionGroupFilter.Group(group)).join()
            owner.newSession().join()
            val current = requireNotNull(owner.state.value.sessionId)
            assertNotEquals(original, current)
            owner.composerDrafts[current].edit("unsent")
            f.store.sessionMetadata.deleteGroup(group)
            owner.newSession().join()
            assertTrue(f.failures.single() is IllegalArgumentException)
            assertEquals(current, owner.state.value.sessionId)
            val restored = owner.assistantSession(fresh = true)
            for (target in listOf(null, original, restored)) {
                var checks = 0
                try {
                    owner.entrySessions.open(EntryRequest("", target)) { ++checks == 1 }
                    fail("second admission must reject the entry")
                } catch (_: EntryUnavailableException) { assertEquals(2, checks) }
                assertEquals(0, owner.entrySessions.handleCount)
                assertEquals(current, owner.state.value.sessionId)
                assertEquals("unsent", owner.composerDrafts[current].input)
                assertTrue(f.store.sessionMetadata.isQuickDraft(restored))
                assertEquals(listOf(original), f.store.sessionIds())
            }
            val next = owner.wakeupSession("after-failure")
            assertNotEquals(current, next)
            assertNull(f.store.sessionPreview(next).groupId)
            assertFalse(f.store.sessionMetadata.hasSession(next))
            assertTrue(owner.state.value.messages.isEmpty())
            assertEquals("unsent", owner.composerDrafts[current].input)
        } finally { f.close(); folder.deleteRecursively() }
    }

    @Test fun blankSessionsStayTransientUntilFirstAcceptedTurnAndShortcutsStaySeparate() = runBlocking {
        val root = Files.createTempDirectory("new-chat").toFile()
        val f = fixture(root, AtomicInteger(), provider(false))
        try {
            val owner = f.owner
            owner.open().join()
            repeat(3) {
                owner.newSession().join()
                val id = requireNotNull(owner.state.value.sessionId)
                assertFalse(f.store.sessionMetadata.hasSession(id))
                assertTrue(owner.state.value.sessions.isEmpty())
            }
            val main = requireNotNull(owner.state.value.sessionId)
            owner.send("message in main").join()
            await { !owner.state.value.active }
            assertEquals(listOf(main), f.store.sessionIds())
            assertEquals(main, owner.state.value.sessions.single().sessionId)
            owner.composerDrafts[main].edit("do not send")
            val first = owner.assistantSession(fresh = true)
            owner.composerDrafts[first].edit("private workflow")
            owner.composerDrafts.checkpoint()
            val second = owner.assistantSession(fresh = true)
            assertNotEquals(first, second)
            assertEquals(first, owner.assistantSession(first, fresh = true))
            assertEquals("", owner.composerDrafts[second].input)
            assertEquals(main, owner.state.value.sessionId)
            val shortcut = owner.shortcutSession()
            assertTrue(owner.state.value.messages.isEmpty())
            assertEquals("", owner.composerDrafts[shortcut].input)
            assertEquals("do not send", owner.composerDrafts[main].input)
            assertEquals(main, f.store.initialChatId())
            owner.send("first shortcut message").join()
            await { !owner.state.value.active }
            assertEquals(setOf(main, shortcut), f.store.sessionIds().toSet())
            assertEquals(shortcut, f.store.initialChatId())
            assertEquals(1, owner.state.value.messages.count { it.role == Role.USER })
            owner.newSession().join()
            assertEquals(shortcut, f.store.initialChatId())
            assertEquals(2, owner.state.value.sessions.size)
            assertTrue(f.failures.toString(), f.failures.isEmpty())
        } finally { f.close(); root.deleteRecursively() }
    }

    @Test fun redeliveryUsesOnePrivateTargetAndNeverReselectsItAfterNavigation() = runBlocking {
        val root = Files.createTempDirectory("wakeup-receipt").toFile()
        val f = fixture(root, AtomicInteger(), provider(false))
        try {
            val owner = f.owner
            owner.open().join()
            val ids = List(4) { async { owner.wakeupSession("one") } }.awaitAll()
            val first = ids.distinct().single()
            assertEquals(first, owner.state.value.sessionId)
            owner.composerDrafts[first].edit("only here")
            val other = owner.wakeupSession("two")
            assertNotEquals(first, other)
            assertEquals(first, owner.wakeupSession("one"))
            assertEquals(other, owner.state.value.sessionId)
            assertEquals("", owner.composerDrafts[other].input)
            assertEquals("only here", owner.composerDrafts[first].input)
            assertTrue(f.store.sessionIds().isEmpty())
        } finally { f.close(); root.deleteRecursively() }
    }

    @Test fun coldContinuationCanRecallTheSameChainWithoutReplayingThePlanOrLeakingToNextTurn() = runBlocking<Unit> {
        val root = Files.createTempDirectory("plan-resume").toFile()
        val turns = AtomicInteger()
        val outputs = java.util.concurrent.CopyOnWriteArrayList<String>()
        val model = object : ModelProvider {
            override fun executionMode(request: ChatRequest) = ModelExecutionMode.GENERATION_ONLY
            override fun chat(request: ChatRequest, auth: Credentials): Flow<ModelEvent> = flow {
                val n = turns.incrementAndGet()
                emit(Events.started("response-$n", request.model))
                if (n == 1 || n == 2 || n == 4) {
                    val tool = if (n == 1) "host_conversation_plan" else "host_conversation_plan_read"
                    emit(Events.toolStart(0, "call-$n", tool))
                    emit(Events.toolDelta(0, if (n == 1) """{"items":[{"title":"Build","status":"completed","note":"artifact A"},{"title":"Verify","status":"in_progress"}]}""" else "{}"))
                    emit(Events.end(0)); emit(Events.finished(FinishReason.TOOL_CALLS))
                } else {
                    outputs += request.messages.last().parts.filterIsInstance<ContentPart.ToolResult>().single().text
                    emit(Events.text(0, "Answer")); emit(Events.end(0)); emit(Events.finished(FinishReason.STOP))
                }
            }
        }
        suspend fun open(steps: Int): Fixture {
            val f = fixture(root, AtomicInteger(), model, attendedStepBudget = steps,
                policy = ApprovalPolicy(mode = { ApprovalMode.FULL_AUTO }))
            f.host.catalog.registerHost(AGENT_PLAN_KEY, "1", AgentPlanTool())
            f.host.catalog.registerHost(PLAN_RECALL_KEY, "1", PlanRecallTool(f.host.ledger))
            f.owner.open().join()
            return f
        }
        val first = open(1)
        try {
            first.owner.send("Build and verify").join(); await { !first.owner.state.value.active }
            assertEquals("Step limit", first.owner.state.value.result?.reason)
        } finally { first.close() }
        val cold = open(4)
        try {
            val state = cold.owner.state.value
            assertEquals(1, turns.get())
            assertEquals(1, state.agentPlan?.current)
            val token = requireNotNull(state.recovery)
            cold.owner.recover(token, ChatRecoveryAction.CONTINUE).join(); await { !cold.owner.state.value.active }
            assertTrue(outputs.single().contains("artifact A"))
            assertTrue(outputs.single().contains("Verify"))
            assertEquals(1, cold.store.records().count { it.input.definition?.builtinToolKey == AGENT_PLAN_KEY })
            cold.owner.send("New task").join(); await { !cold.owner.state.value.active }
            assertEquals(2, outputs.size)
            assertFalse(outputs.last().contains("artifact A"))
            assertTrue(outputs.last().contains("No plan reported"))
        } finally { cold.close(); root.deleteRecursively() }
    }

    @Test fun agentPlanUpdatesLiveSurvivesReopenAndNeverChecksTheUserGoal() = runBlocking<Unit> {
        val root = Files.createTempDirectory("agent-plan").toFile()
        val turns = AtomicInteger()
        val resume = CompletableDeferred<Unit>()
        val model = object : ModelProvider {
            override fun executionMode(request: ChatRequest) = ModelExecutionMode.GENERATION_ONLY
            override fun chat(request: ChatRequest, auth: Credentials): Flow<ModelEvent> = flow {
                val n = turns.incrementAndGet()
                emit(Events.started("plan-$n", request.model))
                if (n <= 3) {
                    if (n == 2) resume.await()
                    val row = when (n) {
                        1 -> """{"title":"Check","status":"in_progress"}"""
                        2 -> """{"title":"Check","status":"completed","note":"12 passed"}"""
                        else -> """{"title":"Ignore","status":"completed"}"""
                    }
                    emit(Events.toolStart(0, "wire-$n", "host_conversation_plan"))
                    emit(Events.toolDelta(0, """{"items":[$row]}""")); emit(Events.end(0))
                    emit(Events.finished(FinishReason.TOOL_CALLS))
                } else {
                    emit(Events.text(0, "Answer")); emit(Events.end(0)); emit(Events.finished(FinishReason.STOP))
                }
            }
        }
        val goal = ChatGoal("Build", "Verified", plan = listOf(GoalItem("Check")))
        val f = fixture(root, AtomicInteger(), model, policy = ApprovalPolicy(mode = { ApprovalMode.FULL_AUTO }))
        try {
            f.host.catalog.registerHost(AGENT_PLAN_KEY, "1", AgentPlanTool())
            f.owner.open().join()
            f.owner.saveGoal(requireNotNull(f.owner.state.value.sessionId), null, goal).join()
            f.owner.send("Build and verify").join()
            await { f.owner.state.value.agentPlan?.items?.singleOrNull()?.status == PlanStatus.IN_PROGRESS }
            assertTrue(f.owner.state.value.active)
            resume.complete(Unit)
            await { !f.owner.state.value.active }
            assertEquals("12 passed", f.owner.state.value.agentPlan?.items?.single()?.note)
            assertEquals(goal, f.owner.state.value.chatGoal)
        } finally { resume.complete(Unit); f.close() }
        val cold = fixture(root, AtomicInteger(), model)
        try {
            cold.host.catalog.registerHost(AGENT_PLAN_KEY, "1", AgentPlanTool())
            cold.owner.open().join()
            assertEquals(PlanStatus.COMPLETED, cold.owner.state.value.agentPlan?.items?.single()?.status)
            assertEquals(4, turns.get())
            cold.owner.send("Unrelated question").join()
            await { !cold.owner.state.value.active }
            assertNull(cold.owner.state.value.agentPlan)
            assertEquals(goal, cold.owner.state.value.chatGoal)
        } finally { cold.close(); root.deleteRecursively() }
    }

    @Test fun goalRoundsAreExplicitBoundedAndNeverSelfCertify() = runBlocking<Unit> {
        val root = Files.createTempDirectory("goal-rounds").toFile()
        val requests = AtomicInteger()
        val provider = object : ModelProvider {
            override fun executionMode(request: ChatRequest) = ModelExecutionMode.GENERATION_ONLY
            override fun chat(request: ChatRequest, auth: Credentials): Flow<ModelEvent> = flow {
                val n = requests.incrementAndGet()
                emit(Events.started("goal-$n", request.model))
                emit(Events.text(0, if (n == 3) "GOAL_REVIEW: build #12" else "GOAL_NEXT: step $n"))
                emit(Events.end(0)); emit(Events.finished(FinishReason.STOP))
            }
        }
        val goal = ChatGoal("Build", "CI passes")
        val f = fixture(root, AtomicInteger(), provider)
        try {
            val owner = f.owner
            owner.open().join()
            val session = requireNotNull(owner.state.value.sessionId)
            owner.saveGoal(session, null, goal).join()
            owner.send("ordinary question").join()
            await { !owner.state.value.active }
            assertEquals(1, requests.get())
            owner.runGoal(session, goal).join()
            await { owner.state.value.chatGoal?.reviewCandidate == "build #12" }
            val review = requireNotNull(owner.state.value.chatGoal)
            assertEquals(GoalPhase.PAUSED, review.phase)
            assertEquals("", review.evidence)
            assertEquals(3, requests.get())
            owner.saveGoal(session, review, goal).join()
            owner.runGoal(session, goal).join()
            await { requests.get() >= 7 && !owner.state.value.active }
            owner.open().join()
            assertEquals(7, requests.get())
            assertEquals(1L, owner.state.value.acceptedMessages)
            assertEquals(6, owner.state.value.messages.count { it.taskEventId != null })
        } finally { f.close() }
        val reopened = fixture(root, AtomicInteger(), provider)
        try {
            reopened.owner.open().join()
            assertEquals(goal, reopened.owner.state.value.chatGoal)
            assertFalse(reopened.owner.state.value.active)
            assertEquals(7, requests.get())
        } finally { reopened.close(); root.deleteRecursively() }
    }

    @Test fun explicitPauseOnlyCancelsThisGoalAndReopenKeepsItsChecklist() = runBlocking<Unit> {
        val root = Files.createTempDirectory("paused-goal").toFile()
        val calls = AtomicInteger()
        val provider = object : ModelProvider {
            override fun executionMode(request: ChatRequest) = ModelExecutionMode.GENERATION_ONLY
            override fun chat(request: ChatRequest, auth: Credentials): Flow<ModelEvent> = flow {
                val n = calls.incrementAndGet()
                emit(Events.started("pause-$n", request.model))
                if (n == 1) awaitCancellation()
                emit(Events.text(0, "Review requested"))
                emit(Events.end(0)); emit(Events.finished(FinishReason.STOP))
            }
        }
        val goal = ChatGoal("Build", "CI passes", plan = listOf(GoalItem("Compile", done = true), GoalItem("Test")))
        val f = fixture(root, AtomicInteger(), provider)
        val execution: String
        try {
            val owner = f.owner
            owner.open().join()
            val id = requireNotNull(owner.state.value.sessionId)
            owner.saveGoal(id, null, goal, runAfterSave = true).join()
            await { calls.get() == 1 && owner.state.value.goalRound == 1 }
            execution = requireNotNull(owner.state.value.executionId)
            owner.pauseGoalRun("old").join()
            assertTrue(owner.state.value.active)
            owner.pauseGoalRun(execution).join()
            await { !owner.state.value.active }
            assertEquals(goal.copy(phase = GoalPhase.PAUSED), owner.state.value.chatGoal)
            assertNull(owner.state.value.interruptedGoal)
            assertEquals(1, calls.get())
        } finally { f.close() }
        val cold = fixture(root, AtomicInteger(), provider)
        try {
            val owner = cold.owner
            owner.open().join()
            val paused = goal.copy(phase = GoalPhase.PAUSED)
            assertEquals(paused, owner.state.value.chatGoal)
            assertFalse(owner.state.value.active)
            assertNull(owner.state.value.interruptedGoal)
            assertEquals(1, calls.get())
            val before = owner.state.value
            assertFalse(before.goalNeedsRecovery())
            val token = requireNotNull(before.recovery)
            assertTrue(before.copy(recovery = token.copy(identity = token.identity.copy(unattended = true))).goalNeedsRecovery())
            assertTrue(before.copy(result = requireNotNull(before.result).copy(serverExecutionUnknown = true)).goalNeedsRecovery())
            assertTrue(before.copy(result = requireNotNull(before.result).copy(reason = "unknown")).goalNeedsRecovery())
            assertTrue(before.copy(sessionId = "another").goalNeedsRecovery())
            assertTrue(before.copy(result = requireNotNull(before.result).copy(state = RunState.FAILED)).goalNeedsRecovery())
            owner.saveGoal(requireNotNull(owner.state.value.sessionId), paused, goal, runAfterSave = true).join()
            owner.pauseGoalRun(execution).join()
            val resumed = owner.state.value
            assertNull("resume error=" + resumed.error + " result=" + resumed.result + " recovery=" + resumed.recovery, resumed.error)
            await("explicit resume after pause") { !owner.state.value.active && calls.get() == 2 }
            assertEquals(goal, owner.state.value.chatGoal)
            assertEquals(2, calls.get())
        } finally { cold.close(); root.deleteRecursively() }
    }

    @Test fun goalSignalsRejectBlankRepeatedAndEmbeddedMarkers() {
        val loop = GoalContinuation(ChatGoal("Build", "CI passes"))
        val next = (loop.decide("GOAL_NEXT: check") as GoalDecision.Advance).next
        for (text in listOf("GOAL_NEXT: check", "GOAL_NEXT:", "GOAL_REVIEW: ", "GOAL_NEXT: do it\nblocked", "no progress")) {
            assertEquals(GoalDecision.Stop, next.decide(text))
        }
        assertEquals(GoalDecision.Stop, loop.copy(remaining = 0).decide("GOAL_NEXT: more"))
    }

    @Test fun quickWindowAndQueuedMessagesUseTheirOwnModelWithoutChangingTheNextFullChatTurn() = runBlocking {
        val root = Files.createTempDirectory("quick-window-routing").toFile()
        val release = CompletableDeferred<Unit>()
        val observed = java.util.concurrent.CopyOnWriteArrayList<Pair<String, String?>>()
        val backend = object : ModelProvider {
            override fun executionMode(request: ChatRequest) = ModelExecutionMode.GENERATION_ONLY
            override fun chat(request: ChatRequest, auth: Credentials): Flow<ModelEvent> = flow {
                observed += request.model to request.reasoningLevel
                emit(Events.started("quick-" + observed.size, request.model))
                emit(Events.text(0, "hello"))
                release.await()
                emit(Events.end(0))
                emit(Events.finished(FinishReason.STOP))
            }
        }
        val route = ChatModelRoute("test", "swift", "medium")
        val f = fixture(root, AtomicInteger(), backend, routed = { target ->
            OpenAiRunSnapshot(OpenAiProviderSettings(target.providerId, "https://example.invalid/v1", target.modelId,
                OpenAiParameters(reasoningLevel = target.reasoning)), NoAuthCredentials)
        })
        try {
            val owner = f.owner
            owner.open().join()
            val session = requireNotNull(owner.state.value.sessionId)
            owner.send("first", modelRoute = route).join()
            await { owner.state.value.draft == "hello" }
            assertEquals("swift", owner.state.value.streamingModel)
            val draft = owner.composerDrafts[session]
            draft.edit("queued")
            assertTrue(owner.transferDraft(owner.state.value, draft, modelRoute = route.copy(reasoning = "low")))
            release.complete(Unit)
            await { observed.size == 2 && !owner.state.value.active && owner.state.value.queued == null }
            owner.sendDirectText(session, "shortcut", route).join()
            await { !owner.state.value.active }
            owner.send("main").join()
            await { !owner.state.value.active }
            assertEquals(listOf("swift" to "medium", "swift" to "low", "swift" to "medium", "model" to null), observed)
            val state = owner.state.value
            assertNull(state.streamingModel)
            assertEquals(listOf("swift", "swift", "swift", "model"), state.messages.indices
                .filter { state.messages[it].role == Role.ASSISTANT }.map(state::replyModel))
            assertTrue(f.failures.toString(), f.failures.isEmpty())
        } finally { release.complete(Unit); f.close(); root.deleteRecursively() }
    }

    @Test fun firstTitleUsesTheAdmittedModelAndDoesNotFollowNavigation() = runBlocking {
        val root = Files.createTempDirectory("first-title").toFile()
        val started = CompletableDeferred<Pair<TitleSeed, String>>()
        val release = CompletableDeferred<Unit>()
        val requests = AtomicInteger()
        val titles = ChatTitles(TitlePreferences(enabled = true), {}) { seed, reply ->
            requests.incrementAndGet()
            started.complete(seed to reply)
            release.await()
            "“山城周末”"
        }
        val model = OpenAiRunSnapshot(OpenAiProviderSettings("test", "https://example.invalid/v1", "model"), ApiKeyCredentials("test-key"))
        val f = fixture(root, AtomicInteger(), provider(false), snapshot = { model }, titles = titles)
        try {
            f.owner.open().join()
            val first = requireNotNull(f.owner.state.value.sessionId)
            f.owner.send("Weekend in Chongqing").join()
            await("title request") { started.isCompleted }
            val (seed, answer) = started.await()
            assertSame(model, seed.chatModel)
            assertEquals("Weekend in Chongqing", seed.question)
            assertEquals("", answer)
            f.owner.newSession().join()
            val second = requireNotNull(f.owner.state.value.sessionId)
            assertNotEquals(first, second)
            release.complete(Unit)
            await("title in the original row") { f.owner.state.value.sessions.any { it.sessionId == first && it.customTitle == "山城周末" } }
            assertNull(f.store.sessionPreview(second).customTitle)
            assertEquals(second, f.owner.state.value.sessionId)
            f.owner.select(first).join()
            f.owner.sessions.rename(first, null).join()
            f.owner.send("What about Sunday?").join()
            await { !f.owner.state.value.active }
            assertNull(f.store.sessionPreview(first).customTitle)
            assertEquals(1, requests.get())
            assertTrue(f.failures.toString(), f.failures.isEmpty())
        } finally { release.complete(Unit); f.close(); root.deleteRecursively() }
    }

    @Test fun slowTitlesAreCancelledByRenameDeleteAnotherTurnOrDisablingTheFeature() = runBlocking {
        val root = Files.createTempDirectory("cancel-title").toFile()
        val started = AtomicInteger()
        val stopped = AtomicInteger()
        val titles = ChatTitles(TitlePreferences(enabled = true, includeReply = true), {}) { _, answer ->
            check(answer == "hello world")
            started.incrementAndGet()
            try { awaitCancellation() } finally { stopped.incrementAndGet() }
        }
        val f = fixture(root, AtomicInteger(), provider(false), titles = titles)
        try {
            f.owner.open().join()
            repeat(4) { index ->
                f.owner.newSession().join()
                val id = requireNotNull(f.owner.state.value.sessionId)
                f.owner.send("Question " + index).join()
                await("title started " + index) { started.get() == index + 1 }
                when (index) {
                    0 -> f.owner.sessions.rename(id, "Manual").join()
                    1 -> f.owner.deleteSession(id).join()
                    2 -> f.owner.send("Next question").join()
                    else -> titles.save(TitlePreferences())
                }
                await("title cancelled " + index) { stopped.get() == index + 1 && !f.owner.state.value.active }
                when (index) {
                    0 -> assertEquals("Manual", f.store.sessionPreview(id).customTitle)
                    1 -> assertFalse(id in f.store.sessionIds())
                    else -> assertNull(f.store.sessionPreview(id).customTitle)
                }
            }
            f.owner.newSession().join()
            f.owner.send("Disabled").join()
            await { !f.owner.state.value.active }
            assertEquals(4, started.get())
            assertTrue(f.failures.toString(), f.failures.isEmpty())
        } finally { f.close(); root.deleteRecursively() }
    }

    @Test fun titleModelDoesNotReceiveFirstTurnsWithFilesImagesOrExistingNames() = runBlocking {
        val root = Files.createTempDirectory("private-title").toFile()
        val requests = AtomicInteger()
        val titles = ChatTitles(TitlePreferences(enabled = true, includeReply = true), {}) { _, _ ->
            requests.incrementAndGet()
            "Unexpected"
        }
        val f = fixture(root, AtomicInteger(), visionProvider(), userImageValidator = ::acceptTestImage, titles = titles)
        try {
            f.owner.open().join()
            repeat(4) { index ->
                f.owner.newSession().join()
                val id = requireNotNull(f.owner.state.value.sessionId)
                when (index) {
                    0 -> f.owner.send("look", listOf(PendingUserImage("img", "image/png", byteArrayOf(1, 2, 3)))).join()
                    1 -> f.owner.send("read", documents = listOf(ComposerDocument("doc", "read.txt", "text/plain", 5, "hello"))).join()
                    2 -> {
                        f.owner.sessions.rename(id, "Manual").join()
                        f.owner.send("Question").join()
                    }
                    else -> f.owner.send("First eligible question").join()
                }
                await { !f.owner.state.value.active }
                assertEquals(2, f.owner.state.value.messages.size)
                if (index < 3) assertEquals(if (index == 2) "Manual" else null, f.store.sessionPreview(id).customTitle)
                else await { f.store.sessionPreview(id).customTitle == "Unexpected" }
            }
            assertEquals(1, requests.get())
            assertTrue(f.failures.toString(), f.failures.isEmpty())
        } finally { f.close(); root.deleteRecursively() }
    }

    @Test fun failedTitleLeavesChatUsableAndNeverRetriesOnNextTurn() = runBlocking {
        val root = Files.createTempDirectory("failed-title").toFile()
        val requests = AtomicInteger()
        val titles = ChatTitles(TitlePreferences(enabled = true), {}) { _, _ -> requests.incrementAndGet(); error("unavailable") }
        val f = fixture(root, AtomicInteger(), provider(false), titles = titles)
        try {
            f.owner.open().join()
            val id = requireNotNull(f.owner.state.value.sessionId)
            f.owner.send("Keep original").join()
            await { requests.get() == 1 && !f.owner.state.value.active }
            f.owner.send("Next").join()
            await { !f.owner.state.value.active }
            assertEquals(1, requests.get())
            assertNull(f.owner.state.value.error)
            assertNull(f.store.sessionPreview(id).customTitle)
            assertEquals(4, f.owner.state.value.messages.size)
        } finally { f.close(); root.deleteRecursively() }
    }

    @Test fun timelineClockWorksWithoutAndroidRuntime() {
        val start = timelineNowMillis()
        assertTrue(timelineNowMillis() >= start)
    }

    @Test fun sdkGeneratedImageUsesDefaultChatLoaderAfterReopen() = runBlocking {
        val root = Files.createTempDirectory("chat-sdk-image").toFile()
        val bytes = java.util.Base64.getDecoder().decode("iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAQAAAC1HAwCAAAAC0lEQVR42mP8/x8AAwMCAO+aMsYAAAAASUVORK5CYII=")
        lateinit var blob: io.github.bytejuno.thetacore.sdk.protocol.BlobRef
        val sdkProvider = object : io.github.bytejuno.thetacore.sdk.protocol.ModelProvider {
            override val id = "image"; override val displayName = "Image"
            override suspend fun listModels(auth: io.github.bytejuno.thetacore.sdk.protocol.Credentials) =
                listOf(io.github.bytejuno.thetacore.sdk.protocol.modelInfo("model"))
            override fun chat(request: io.github.bytejuno.thetacore.sdk.protocol.ChatRequest,
                auth: io.github.bytejuno.thetacore.sdk.protocol.Credentials) = io.github.bytejuno.thetacore.sdk.protocol.modelEventFlow {
                started("image-response", "model")
                mediaPart(0, io.github.bytejuno.thetacore.sdk.protocol.MediaKind.IMAGE, blob)
                partEnd(0); finished(io.github.bytejuno.thetacore.sdk.protocol.FinishReason.STOP)
            }
        }
        val model = SdkModelProviderBridge("io.example.image", sdkProvider,
            mapOf("model" to io.github.bytejuno.thetacore.sdk.protocol.modelInfo("model")))
        var session: String? = null
        try { repeat(2) { pass ->
            val f = fixture(root, AtomicInteger(), model)
            try {
                if (pass == 0) blob = HostBlobStore({ f.host }).putBytes("image/png", bytes)
                f.owner.open().join()
                if (pass == 0) {
                    session = requireNotNull(f.owner.state.value.sessionId)
                    f.owner.send("make an image").join(); await { !f.owner.state.value.active }
                    assertEquals(R.string.chat_complete, f.owner.state.value.notice)
                }
                assertEquals(session, f.owner.state.value.sessionId)
                val part = f.owner.state.value.messages.single { it.role == Role.ASSISTANT }
                    .parts.filterIsInstance<ContentPart.Media>().single()
                assertEquals(blob.id, part.blob.id)
                assertArrayEquals(bytes, f.owner.userImage(requireNotNull(session), part.blob.id))
                assertNull(f.owner.userImage(requireNotNull(session), "missing"))
                assertTrue(f.failures.toString(), f.failures.isEmpty())
            } finally { f.close() }
        } } finally { root.deleteRecursively() }
    }

    @Test fun assistantDraftSurvivesColdStartAndOnlyPublishesAfterAcceptedInput() = runBlocking {
        val root = Files.createTempDirectory("assistant-draft").toFile()
        var f = fixture(root, AtomicInteger(), provider(false))
        try {
            val id = f.owner.assistantSession()
            assertNull(f.owner.state.value.sessionId)
            assertNull(f.store.initialChatId())
            assertTrue(f.store.sessionIds().isEmpty())
            assertTrue(f.store.recentSessionPreviews().isEmpty())
            assertTrue(f.store.sessionMetadata.page().sessions.isEmpty())
            val draft = f.owner.composerDrafts[id]
            draft.edit("unrelated question")
            draft.images = listOf(PendingUserImage("scratch-image", "image/png", byteArrayOf(1, 2)))
            draft.documents = listOf(ComposerDocument("scratch-doc", "notes.txt", "text/plain", 5, "notes"))
            f.owner.composerDrafts.checkpoint()
            f.close()
            f = fixture(root, AtomicInteger(), provider(false))
            assertEquals(id, f.owner.assistantSession())
            val drafts = f.owner.composerDrafts
            val restored = drafts[id]
            assertEquals("unrelated question", restored.input)
            assertEquals("scratch-image", restored.images.single().localId)
            assertEquals("scratch-doc", restored.documents.single().id)
            f.owner.open().join()
            val main = requireNotNull(f.owner.state.value.sessionId)
            assertNotEquals(main, id)
            drafts[main].edit("main draft")
            drafts.checkpoint()
            var failure: Int? = null
            f.owner.sendAssistant(id, restored.input, restored.images, rejected = { failure = it }).join()
            assertNotNull(failure)
            assertEquals(main, f.store.initialChatId())
            assertEquals(main, f.owner.state.value.sessionId)
            assertEquals(id, f.owner.assistantSession())
            assertTrue(f.store.sessionIds().isEmpty())
            restored.images = emptyList()
            restored.documents = emptyList()
            drafts.checkpoint()
            val receipt = drafts.receiptForSend(id).receipt
            f.owner.sendAssistant(id, restored.input, draft = receipt, rejected = { fail("unexpected rejection") }).join()
            await { !f.owner.state.value.active }
            assertEquals(id, f.owner.state.value.sessionId)
            assertSame(receipt, f.owner.state.value.acceptedDraft)
            assertEquals("", f.store.composerDrafts.read(id).text)
            assertEquals("main draft", f.store.composerDrafts.read(main).text)
            assertEquals(listOf(id), f.store.sessionIds())
            assertTrue(f.store.sessionMetadata.isVisibleChat(id))
            assertEquals(1, f.owner.state.value.messages.count { it.role == Role.USER })
            val next = f.owner.assistantSession()
            assertNotEquals(id, next)
            assertEquals(next, f.owner.assistantSession())
            assertTrue(drafts[next].input.isEmpty())
            assertTrue(f.owner.state.value.forAssistant(next).messages.isEmpty())
            assertEquals(id, f.owner.assistantSession(id))
            assertEquals(1, f.store.sessionMetadata.page().sessions.size)
        } finally { f.close(); root.deleteRecursively() }
    }

    @Test fun assistantDoesNotJoinAnActiveRunAndExpansionWaitsForInputToPublish() = runBlocking {
        val root = Files.createTempDirectory("assistant-expand").toFile()
        val release = CompletableDeferred<Unit>()
        val f = fixture(root, AtomicInteger(), provider(false, release))
        try {
            f.owner.open().join()
            val main = requireNotNull(f.owner.state.value.sessionId)
            f.owner.send("keep running").join()
            val id = f.owner.assistantSession()
            assertTrue(f.owner.state.value.active)
            assertFalse(f.owner.state.value.forAssistant(id).active)
            f.owner.select(id).join()
            assertEquals(listOf(main), f.store.sessionIds())
            assertEquals(main, f.store.initialChatId())
            f.owner.send("new topic").join()
            assertTrue(main in f.owner.state.value.activeSessionIds)
            assertEquals(setOf(main, id), f.owner.state.value.sessions.map { it.sessionId }.toSet())
            assertEquals(id, f.store.initialChatId())
            release.complete(Unit)
            await { f.owner.state.value.activeSessionIds.isEmpty() }
            assertEquals(1, f.owner.state.value.messages.count { it.role == Role.USER })
        } finally { release.complete(Unit); f.close(); root.deleteRecursively() }
    }

    @Test fun directTextPreservesUnsentComposerAcrossReopenAndDoesNotFollowSessionSwitches() = runBlocking {
        val root = Files.createTempDirectory("chat-plugin-draft").toFile()
        val f = fixture(root, AtomicInteger(), provider(false))
        try {
            f.owner.open().join()
            val id = requireNotNull(f.owner.state.value.sessionId)
            val drafts = ChatComposerDrafts { f.store.composerDrafts }
            val draft = drafts[id]
            draft.edit("unsent draft")
            draft.images = listOf(PendingUserImage("keep-image", "image/png", byteArrayOf(1, 2)))
            draft.documents = listOf(ComposerDocument("keep-doc", "notes.txt", "text/plain", 5, "notes"))
            drafts.checkpoint()
            var submission: Job? = null
            assertTrue(draft.acceptWakeupText("plugin message", true) { submission = f.owner.sendDirectText(id, it) })
            requireNotNull(submission).join()
            await { !f.owner.state.value.active }
            val sent = f.owner.state.value.messages.single { it.role == Role.USER }
            assertEquals("plugin message", (sent.parts.single() as ContentPart.Text).text)
            val reopened = ChatComposerDrafts { f.store.composerDrafts }[id]
            assertEquals("unsent draft", reopened.input)
            assertEquals(listOf("keep-image"), reopened.images.map { it.localId })
            assertEquals(listOf("keep-doc"), reopened.documents.map { it.id })
            assertEquals("unsent draft", draft.input)
            assertNull(f.owner.state.value.acceptedDraft)
            f.owner.newSession().join()
            assertNotEquals(id, f.owner.state.value.sessionId)
            f.owner.sendDirectText(id, "late callback").join()
            assertTrue(f.owner.state.value.messages.isEmpty())
            assertTrue(f.failures.toString(), f.failures.isEmpty())
        } finally { f.close(); root.deleteRecursively() }
    }

    @Test fun shortcutPrefillPreservesOriginalTextAndAttachmentsEvenAtTheDraftLimit() {
        val draft = ChatComposerDraft("in progress")
        val doc = ComposerDocument("keep-doc", "notes.txt", "text/plain", 5, "notes")
        draft.documents = listOf(doc)
        val original = draft.textVersion
        assertFalse(draft.acceptWakeupText("new request", false) { fail("must not send") })
        assertEquals("in progress\nnew request", draft.input)
        assertNotEquals(original, draft.textVersion)
        val version = draft.textVersion
        assertFalse(draft.acceptWakeupText(" ", true) { fail("empty request") })
        assertFalse(draft.acceptWakeupText("a".repeat(32_000), false) { fail("must not send") })
        assertEquals(R.string.chat_wakeup_draft_full, draft.error)
        assertEquals("in progress\nnew request", draft.input)
        assertEquals(version, draft.textVersion)
        assertEquals(listOf(doc), draft.documents)
    }

    @Test fun implicitRemoteMessagesPublishOnlyTheirOwnFirstTurnAndPreserveTheOpenDraft() = runBlocking {
        val root = Files.createTempDirectory("remote-shortcuts").toFile()
        val model = provider(false)
        val f = fixture(root, AtomicInteger(), model)
        try {
            f.owner.open().join()
            val current = requireNotNull(f.owner.state.value.sessionId)
            f.owner.composerDrafts[current].edit("unsent")
            val bridge = HostSessionBridge({ f.host }, HostBlobStore({ f.host }), { provider, selected ->
                check(provider == "test" && selected == "other")
                OpenAiRunSnapshot(OpenAiProviderSettings(provider, "https://example.invalid/v1", selected),
                    ApiKeyCredentials("test-key"))
            }, { _, _ -> ModelTarget("test", model, Credentials { "test-key" }) },
                sendToSession = f.owner.sdkSessions::send)
            val plain = bridge.prepareRemoteMessage(null, "first", null, null, null)
            val custom = bridge.prepareRemoteMessage(null, "second", "instructions", "test", "other")
            val discarded = bridge.prepareRemoteMessage(null, "never sent", null, null, null)
            val failed = bridge.prepareRemoteMessage(null, "invalid", null, "test", "missing")
            val oversized = bridge.prepareRemoteMessage(null, "a".repeat(32_001), null, null, null)
            val ids = listOf(plain, custom, discarded, failed, oversized).map { it.sessionId }
            assertEquals(ids.size, ids.distinct().size)
            assertFalse(current in ids)
            assertTrue(runCatching { failed.send() }.exceptionOrNull() is IllegalStateException)
            assertTrue(runCatching { oversized.send() }.exceptionOrNull() is IllegalArgumentException)
            assertTrue(ids.none(f.store.sessionMetadata::hasSession))
            assertTrue(f.store.sessionIds().isEmpty())
            for ((request, text) in listOf(plain to "first", custom to "second")) {
                val result = withTimeout(10_000) { request.send() }
                assertEquals(SubagentStatus.COMPLETED, result.status)
                assertEquals(request.sessionId, result.sessionId)
                assertTrue(f.store.sessionMetadata.isVisibleChat(request.sessionId))
                val transcript = requireNotNull(f.store.sessionMetadata.readTranscript(request.sessionId))
                val user = transcript.messages.single { it.role == Role.USER }
                assertEquals(text, (user.parts.single() as ContentPart.Text).text)
                assertEquals(current, f.owner.state.value.sessionId)
                assertEquals("unsent", f.owner.composerDrafts[current].input)
            }
            assertEquals(setOf(plain.sessionId, custom.sessionId), f.store.sessionIds().toSet())
            assertTrue(ids.drop(2).none(f.store.sessionMetadata::hasSession))
            assertTrue(f.failures.toString(), f.failures.isEmpty())
        } finally { f.close(); root.deleteRecursively() }
    }

    @Test fun sdkBridgeSendsToDisplayedIdleSessionAndQueuesDuringRun() = runBlocking {
        val root = Files.createTempDirectory("sdk-chat-owner").toFile()
        val release = CompletableDeferred<Unit>()
        val model = provider(false, release)
        val f = fixture(root, AtomicInteger(), model)
        try {
            f.owner.open().join()
            val session = requireNotNull(f.owner.state.value.sessionId)
            val blobs = HostBlobStore({ f.host })
            val bridge = HostSessionBridge({ f.host }, blobs,
                { _, _ -> error("send must use chat configuration") }, { _, _ -> error("send must use chat model") },
                sendToSession = f.owner.sdkSessions::send)
            val first = async { bridge.sendMessage(session, "sdk first") }
            await { model.requests == 1 }
            val queued = async { bridge.sendMessage(session, "sdk second") }
            await { f.owner.state.value.queued != null }
            assertEquals(1, model.requests)
            assertEquals(1, f.owner.state.value.messages.count { it.role == Role.USER })
            release.complete(Unit)
            assertEquals(SubagentStatus.COMPLETED, withTimeout(10000) { first.await() }.status)
            assertEquals(SubagentStatus.COMPLETED, withTimeout(10000) { queued.await() }.status)
            await { !f.owner.state.value.active }
            assertEquals(2, model.requests)
            assertEquals(listOf("sdk first", "sdk second"), f.owner.state.value.messages.filter { it.role == Role.USER }
                .map { (it.parts.single() as ContentPart.Text).text })
            assertNull(f.owner.state.value.queued)
            assertTrue(f.failures.toString(), f.failures.isEmpty())
        } finally { release.complete(Unit); f.close(); root.deleteRecursively() }
    }

    @Test fun sdkSessionResultReturnsOriginalReadableToolOutputBlobs() = runBlocking {
        val root = Files.createTempDirectory("sdk-chat-output").toFile()
        val count = AtomicInteger()
        val readableTool = object : Tool {
            override val id = "write"
            override val spec = ToolSpec("write", "test read", schema, risk = ToolRisk.READ)
            override suspend fun call(args: JsonObject, env: ToolEnv): ToolResult {
                count.incrementAndGet()
                return ToolResult("original tool output".repeat(4000), effect = ToolEffect.NONE)
            }
        }
        val f = fixture(root, count, provider(), readableTool)
        try {
            f.owner.open().join()
            val session = requireNotNull(f.owner.state.value.sessionId)
            val result = withTimeout(10000) { f.owner.sdkSessions.send(session, "read", emptyList()) }
            assertEquals(SubagentStatus.COMPLETED, result.status)
            assertEquals(1, count.get())
            val original = requireNotNull(f.store.records().single().result?.output).raw
            val returned = result.blobs.single { it.id == original.id }
            assertEquals(original.mimeType, returned.mimeType)
            assertEquals(original.sizeBytes, returned.sizeBytes)
            val raw = HostBlobStore({ f.host }).readBytes(returned).decodeToString()
            assertEquals("original tool output".repeat(4000), Json.decodeFromString(RawToolOutput.serializer(), raw).content.single().text)
            assertTrue(f.failures.toString(), f.failures.isEmpty())
        } finally { f.close(); root.deleteRecursively() }
    }

    @Test fun sdkQueuedMessageCancellationDoesNotCancelActiveRun() = runBlocking {
        val root = Files.createTempDirectory("sdk-chat-cancel").toFile()
        val release = CompletableDeferred<Unit>(); val model = provider(false, release)
        val f = fixture(root, AtomicInteger(), model)
        try {
            f.owner.open().join(); val session = requireNotNull(f.owner.state.value.sessionId)
            f.owner.send("ui first").join(); await { model.requests == 1 }
            val queued = async { f.owner.sdkSessions.send(session, "cancel me", emptyList()) }
            await { f.owner.state.value.queued != null }
            queued.cancelAndJoin()
            assertNull(f.owner.state.value.queued); assertTrue(f.owner.state.value.active)
            release.complete(Unit); await { !f.owner.state.value.active }
            assertEquals(1, model.requests)
            assertEquals(1, f.owner.state.value.messages.count { it.role == Role.USER })
        } finally { release.complete(Unit); f.close(); root.deleteRecursively() }
    }

    @Test fun sdkQueuedMessageIsHeldAfterPausedRunUntilExplicitAdmission() = runBlocking {
        val root = Files.createTempDirectory("sdk-chat-hold").toFile()
        val release = CompletableDeferred<Unit>()
        val model = object : ModelProvider {
            var requests = 0
            override fun executionMode(request: ChatRequest) = ModelExecutionMode.GENERATION_ONLY
            override fun chat(request: ChatRequest, auth: Credentials): Flow<ModelEvent> = flow {
                requests++; emit(Events.started("r", "m")); emit(Events.text(0, "partial")); release.await()
                emit(Events.end(0)); emit(Events.failed(modelError(ModelErrorCode.AUTH, "authentication required")))
            }
        }
        val f = fixture(root, AtomicInteger(), model)
        try {
            f.owner.open().join(); val session = requireNotNull(f.owner.state.value.sessionId)
            f.owner.send("ui first").join(); await { model.requests == 1 }
            val queued = async { f.owner.sdkSessions.send(session, "held", emptyList()) }
            await { f.owner.state.value.queued != null }; release.complete(Unit)
            assertEquals(SubagentStatus.PAUSED, withTimeout(10000) { queued.await() }.status)
            assertTrue(requireNotNull(f.owner.state.value.queued).held)
            assertEquals(1, model.requests)
            assertEquals(1, f.owner.state.value.messages.count { it.role == Role.USER })
        } finally { release.complete(Unit); f.close(); root.deleteRecursively() }
    }

    @Test fun ungroupedFilterResetsOnlyAfterTheLastGroupIsDeleted() = runBlocking {
        val root = Files.createTempDirectory("session-group-filter").toFile()
        val f = fixture(root, AtomicInteger(), provider(false))
        try {
            val owner = f.owner
            f.store.createHistory("existing").close()
            owner.open().join()
            val session = requireNotNull(owner.state.value.sessionId)
            owner.sessions.createGroup("Work", setOf(session)).join()
            owner.sessions.createGroup("Home").join()
            val (work, home) = owner.state.value.groups
            owner.sessions.selectGroup(SessionGroupFilter.Ungrouped).join()
            owner.sessions.deleteGroup(home.id).join()
            assertEquals(SessionGroupFilter.Ungrouped, owner.state.value.selectedGroup)
            assertTrue(owner.state.value.sessions.isEmpty())
            owner.sessions.deleteGroup(work.id).join()
            assertEquals(SessionGroupFilter.All, owner.state.value.selectedGroup)
            assertEquals(session, owner.state.value.sessions.single().sessionId)
            assertTrue(f.failures.toString(), f.failures.isEmpty())
        } finally { f.close(); root.deleteRecursively() }
    }

    @Test fun newSessionInheritsOnlyTheSelectedCustomGroup() = runBlocking {
        val root = Files.createTempDirectory("session-group-owner").toFile()
        val f = fixture(root, AtomicInteger(), provider(false))
        try {
            val owner = f.owner
            f.store.createHistory("existing").close()
            owner.open().join()
            val first = requireNotNull(owner.state.value.sessionId)
            owner.sessions.createGroup("Work", setOf(first)).join()
            val group = owner.state.value.groups.single()
            owner.sessions.selectGroup(SessionGroupFilter.Group(group.id)).join()
            owner.newSession().join()
            val second = requireNotNull(owner.state.value.sessionId)
            assertNotEquals(first, second)
            assertEquals(group.id, f.store.sessionPreview(second).groupId)
            assertFalse(f.store.sessionMetadata.isVisibleChat(second))
            owner.send("grouped").join()
            await { !owner.state.value.active }
            owner.sessions.assignSessionGroup(setOf(first), null).join()
            assertEquals(second, owner.state.value.sessions.single().sessionId)
            owner.sessions.selectGroup(SessionGroupFilter.Ungrouped).join()
            assertEquals(first, owner.state.value.sessions.single().sessionId)
            owner.newSession().join()
            assertNull(f.store.sessionPreview(requireNotNull(owner.state.value.sessionId)).groupId)
            owner.sessions.selectGroup(SessionGroupFilter.Group(group.id)).join()
            owner.sessions.assignSessionGroup(setOf(first, second), null).join()
            assertTrue(owner.state.value.sessions.isEmpty())
            owner.sessions.assignSessionGroup(setOf(first, second), group.id).join()
            assertEquals(setOf(first, second), owner.state.value.sessions.map { it.sessionId }.toSet())
            owner.sessions.deleteGroup(group.id).join()
            assertEquals(SessionGroupFilter.All, owner.state.value.selectedGroup)
            assertEquals(2, owner.state.value.sessions.size)
            assertTrue(f.failures.toString(), f.failures.isEmpty())
        } finally { f.close(); root.deleteRecursively() }
    }
    @Test fun drawerSearchReachesBeyondSessionPagesAndGuardsStaleSelections() = runBlocking {
        val root = Files.createTempDirectory("drawer-search").toFile()
        val f = fixture(root, AtomicInteger(), provider(false))
        try {
            val owner = f.owner
            val metadata = f.store.sessionMetadata
            repeat(55) { n -> f.store.createHistory(n.toString().padStart(3, '0')).use { disk ->
                disk.append(0, listOf(message(Role.USER, textPart("plan")),
                    message(Role.ASSISTANT, textPart(if (n == 0 || n == 54) "visit the lake $n" else "rest"))))
                if (n == 0) repeat(44) { disk.append(disk.revision(), listOf(message(Role.USER, textPart("day $it")))) }
            } }
            val group = SessionGroupFilter.Group(metadata.createGroup("Lake", "000").id)
            f.store.createDelegatedHistory("000").use { it.append(0, listOf(message(Role.USER, textPart("lake")))) }
            owner.open().join()
            owner.select("054").join()
            val all = SessionGroupFilter.All
            val results = owner.searchConversations(all, "LAKE").last()
            assertEquals(55, results.scanned)
            assertTrue(results.complete && !results.limited && !results.partial)
            assertEquals(listOf("054", "000"), results.items.map { it.preview.sessionId })
            val hit = results.items.last().hit
            assertEquals(1L, hit.absoluteIndex)
            assertEquals("054", owner.state.value.sessionId)
            assertEquals("054", metadata.selectedChat())
            assertEquals("054", owner.searchConversations(SessionGroupFilter.Ungrouped, "lake").last().items.single().hit.sessionId)
            assertEquals("000", owner.searchConversations(group, "lake").last().items.single().hit.sessionId)
            assertTrue(runCatching { owner.openConversationMatch("054", group, hit) }.isFailure)
            owner.sessions.selectGroup(group).join()
            metadata.assignGroup("000", null)
            assertTrue(runCatching { owner.openConversationMatch("054", group, hit) }.isFailure)
            metadata.assignGroup("000", group.groupId)
            assertTrue(runCatching { owner.openConversationMatch("wrong", group, hit) }.isFailure)
            val reading = owner.openConversationMatch("054", group, hit)
            assertEquals("000", metadata.selectedChat())
            assertTrue(reading.showingOlder)
            assertEquals("visit the lake 0", messageCopyText(reading.messages[1]))
            assertFalse(owner.state.value.showingOlder)
            assertEquals(6L, owner.state.value.messageOffset)
            owner.select("054").join()
            f.store.openHistory("000").use { it.append(it.revision(), listOf(message(Role.USER, textPart("change")))) }
            assertTrue(runCatching { owner.openConversationMatch("054", group, hit) }.isFailure)
            assertEquals("054", metadata.selectedChat())
            assertTrue(f.failures.toString(), f.failures.isEmpty())
        } finally { f.close(); root.deleteRecursively() }
    }

    @Test fun searchWindowDoesNotReplaceLiveTailAndRejectsSwitchesAndDeletion() = runBlocking {
        val root = Files.createTempDirectory("read-search").toFile()
        val f = fixture(root, AtomicInteger(), provider(false))
        try {
            f.store.createHistory("long").use { disk ->
                repeat(55) { n -> disk.append(disk.revision(), listOf(
                    message(Role.USER, textPart("question $n")),
                    message(Role.ASSISTANT, textPart(if (n == 4) "沿河散步" else "answer $n")))) }
            }
            val owner = f.owner
            owner.open().join()
            owner.select("long").join()
            val latest = owner.state.value
            assertEquals(70L, latest.messageOffset)
            val hit = owner.searchHistory("long", latest.historyRevision, "散步").items.single()
            val window = owner.readMatch(hit)
            assertTrue(window.showingOlder)
            assertEquals(9L, hit.absoluteIndex)
            assertEquals("沿河散步", messageCopyText(window.messages[(hit.absoluteIndex - window.messageOffset).toInt()]))
            assertSame(latest, owner.state.value)
            assertTrue(runCatching { owner.searchHistory("long", latest.historyRevision - 1, "散步") }.isFailure)
            owner.newSession().join()
            assertTrue(runCatching { owner.readMatch(hit) }.isFailure)
            assertTrue(runCatching { owner.searchHistory("long", latest.historyRevision, "散步") }.isFailure)
            owner.select("long").join()
            owner.deleteCurrentSession("long").join()
            assertFalse(owner.state.value.sessions.any { it.sessionId == "long" })
            assertTrue(runCatching { owner.readMatch(hit) }.isFailure)
            assertTrue(f.failures.toString(), f.failures.isEmpty())
        } finally { f.close(); root.deleteRecursively() }
    }

    @Test fun fullOutlineCachesByRevisionRefreshesOnAppendAndOpensEarliestTurnWindow() = runBlocking {
        val root = Files.createTempDirectory("read-outline").toFile()
        val f = fixture(root, AtomicInteger(), provider(false))
        try {
            f.store.createHistory("long").use { disk ->
                repeat(55) { n -> disk.append(disk.revision(), listOf(
                    message(Role.USER, textPart("question $n")),
                    message(Role.ASSISTANT, textPart("answer $n")))) }
            }
            val owner = f.owner
            owner.open().join()
            owner.select("long").join()
            val latest = owner.state.value
            // Live tail only loaded the latest 40 messages, not turn #1.
            assertEquals(70L, latest.messageOffset)
            val outline1 = owner.readOutline("long", latest.historyRevision)
            val outline2 = owner.readOutline("long", latest.historyRevision)
            assertSame(outline1, outline2)
            assertEquals(55, outline1.turns.size)
            assertEquals(1, outline1.turns.first().turnNumber)
            assertEquals(55, outline1.turns.last().turnNumber)

            // Cross-page jump opens turn #1 without replacing the live tail.
            val window = owner.readOutlineTurn(outline1.turns.first())
            assertTrue(window.showingOlder)
            assertEquals(0L, window.messageOffset)
            assertEquals("question 0", messageCopyText(window.messages[0]))
            assertSame(latest, owner.state.value)

            // Switch away before appending directly to disk, then re-select to verify refresh.
            owner.newSession().join()
            f.store.openHistory("long").use { disk ->
                disk.append(disk.revision(), listOf(
                    message(Role.USER, textPart("question 55")),
                    message(Role.ASSISTANT, textPart("answer 55"))))
            }
            owner.select("long").join()
            val refreshed = owner.state.value
            val outline3 = owner.readOutline("long", refreshed.historyRevision)
            assertNotSame(outline1, outline3)
            assertEquals(56, outline3.turns.size)
            assertTrue(runCatching { owner.readOutlineTurn(outline1.turns.first()) }.isFailure)
            assertTrue(f.failures.toString(), f.failures.isEmpty())
        } finally { f.close(); root.deleteRecursively() }
    }

    @Test fun batchDeleteRejectsStaleSelectionsAndReplacesTheCurrentChatOnlyOnce() = runBlocking {
        val root = Files.createTempDirectory("batch-delete").toFile()
        val f = fixture(root, AtomicInteger(), provider(false))
        try {
            val ids = setOf("one", "two", "three")
            for (id in ids) f.store.createHistory(id).close()
            f.owner.open().join()
            f.owner.select("one").join()
            f.owner.deleteSessions(setOf("one", "missing")).join()
            assertEquals(R.string.drawer_selection_changed, f.owner.state.value.error)
            assertEquals(ids, f.store.sessionIds().toSet())
            val both = setOf("one", "two")
            f.owner.sessions.pinSessions(both, true).join()
            assertEquals(both, f.owner.state.value.sessions.filter { it.pinned }.map { it.sessionId }.toSet())
            val sync = f.owner.state.value.draftSync
            f.owner.deleteSessions(both).join()
            assertEquals("three", f.owner.state.value.sessionId)
            assertEquals(sync + 1, f.owner.state.value.draftSync)
            assertEquals(listOf("three"), f.store.sessionIds().toList())
            f.owner.newSession().join()
            val last = requireNotNull(f.owner.state.value.sessionId)
            f.owner.deleteSessions(setOf("three", last)).join()
            assertTrue(f.store.sessionIds().isEmpty())
            val replacement = requireNotNull(f.owner.state.value.sessionId)
            assertNotEquals(last, replacement)
            assertTrue(f.store.sessionMetadata.isDraft(replacement))
            assertTrue(f.failures.toString(), f.failures.isEmpty())
        } finally { f.close(); root.deleteRecursively() }
    }

    @Test fun sessionListRefreshPreservesOldSearchHitsAfterDeletingAndSelecting() = runBlocking {
        val root=Files.createTempDirectory("session-delete-search").toFile()
        val f=fixture(root,AtomicInteger(),provider(false))
        try {
            repeat(80) { n -> f.store.createHistory(n.toString().padStart(3,'0')).use {
                it.append(0,listOf(message(Role.USER,textPart(if(n<2) "needle $n" else "other $n"))))
            } }
            f.owner.open().join(); f.owner.sessions.search("needle").join()
            f.owner.select("000").join(); f.owner.deleteCurrentSession("000").join()
            assertEquals(listOf("001"),f.owner.state.value.sessions.map { it.sessionId })
            assertFalse(f.owner.state.value.moreSessionsAvailable)
            f.owner.sessions.more().join()
            assertEquals(listOf("001"),f.owner.state.value.sessions.map { it.sessionId })
            assertTrue(f.failures.toString(),f.failures.isEmpty())
        } finally { f.close(); root.deleteRecursively() }
    }
    @Test fun sessionListRefreshResetsDeletedPinnedCursorAndKeepsLoadingMatchingPages() = runBlocking {
        val root=Files.createTempDirectory("session-delete-cursor").toFile()
        val f=fixture(root,AtomicInteger(),provider(false))
        try {
            repeat(130) { n -> val id=n.toString().padStart(3,'0');f.store.createHistory(id).use {
                it.append(0,listOf(message(Role.USER,textPart(if(n<110) "needle $n" else "other $n"))))
            }; if(n<55) f.store.sessionMetadata.pin(id,true) }
            f.owner.open().join(); f.owner.sessions.search("needle").join()
            val last=f.owner.state.value.sessions.last().sessionId
            f.owner.select(last).join(); f.owner.deleteCurrentSession(last).join()
            assertEquals(50,f.owner.state.value.sessions.size);assertTrue(f.owner.state.value.moreSessionsAvailable)
            while(f.owner.state.value.moreSessionsAvailable) f.owner.moreSessions().join()
            val expected=f.store.sessionMetadata.page(query="needle",limit=100).sessions +
                f.store.sessionMetadata.page(f.store.sessionMetadata.page(query="needle",limit=100).cursor,"needle",100).sessions
            assertEquals(expected.map { it.sessionId },f.owner.state.value.sessions.map { it.sessionId })
            assertEquals(109,f.owner.state.value.sessions.size)
            f.owner.sessions.search("missing").join();assertTrue(f.owner.state.value.sessions.isEmpty())
            f.owner.newSession().join();assertTrue(f.owner.state.value.sessions.isEmpty());assertFalse(f.owner.state.value.moreSessionsAvailable)
            assertTrue(f.failures.toString(),f.failures.isEmpty())
        } finally { f.close(); root.deleteRecursively() }
    }
    @Test fun freshDocumentOnlySendIgnoresPreviouslyConsumedEmptyTextIdentity() = runBlocking {
        val root = Files.createTempDirectory("chat-document-empty-receipt").toFile()
        val f = fixture(root, AtomicInteger(), provider(false))
        try {
            f.owner.open().join()
            val session = requireNotNull(f.owner.state.value.sessionId)
            val documents = listOf(
                ComposerDocument("first", "one.txt", "text/plain", 3, "one"),
                ComposerDocument("second", "two.txt", "text/plain", 3, "two"),
            )
            // Two pages can share an empty text version while adding independent attachments.
            for ((index, document) in documents.withIndex()) {
                val receipt = ChatDraftReceipt(session, "shared-empty-text", emptySet(), documentIds = setOf(document.id))
                f.owner.send("", draft = receipt, documents = listOf(document)).join()
                await { !f.owner.state.value.active }
                assertEquals((index + 1).toLong(), f.owner.state.value.acceptedMessages)
            }
            val inputs = f.owner.state.value.messages.filter { it.role == Role.USER }
            assertEquals(listOf("one.txt", "two.txt"), inputs.map {
                documentMessagePresentation((it.parts.single() as ContentPart.Text).text).documents.single().name
            })
            // Ignoring empty text must still reject reuse of a consumed document identity.
            f.owner.send("", draft = ChatDraftReceipt(session, "fresh-text", emptySet(),
                documentIds = setOf(documents.last().id)), documents = listOf(documents.last())).join()
            assertEquals(2L, f.owner.state.value.acceptedMessages)
            assertTrue(f.failures.toString(), f.failures.isEmpty())
        } finally { f.close(); root.deleteRecursively() }
    }

    @Test fun documentsSurviveRestoreAndOnlySuccessfulAdmissionConsumesThem() = runBlocking {
        val root = Files.createTempDirectory("chat-documents").toFile()
        var configured = false
        val f = fixture(root, AtomicInteger(), provider(false), snapshot = {
            check(configured)
            OpenAiRunSnapshot(OpenAiProviderSettings("test", "https://example.invalid/v1", "model"), ApiKeyCredentials("test-key"))
        })
        try {
            f.owner.open().join()
            val session = requireNotNull(f.owner.state.value.sessionId)
            var drafts = ChatComposerDrafts { f.store.composerDrafts }
            val text = "long document tail\n".repeat(9000)
            val document = ComposerDocument("document-id", "report.md", "text/markdown", text.length.toLong(), text)
            drafts[session].documents = listOf(document, ComposerDocument("remove", "discard.txt", "text/plain", 4, "drop"))
            drafts[session].removeDocument("remove")
            drafts.checkpoint()
            drafts = ChatComposerDrafts { f.store.composerDrafts }
            val restored = drafts[session]
            assertEquals(listOf("document-id"), restored.documents.map { it.id })
            assertEquals(text, restored.documents.single().text)
            assertTrue(chatComposerAvailability(f.owner.state.value, false, restored).send)
            f.owner.send("", draft = drafts.receipt(session), documents = restored.documents).join()
            assertEquals(0L, f.owner.state.value.acceptedMessages)
            assertEquals(1, f.store.composerDrafts.read(session).documents.size)
            configured = true
            f.owner.send("", draft = drafts.receipt(session), documents = restored.documents).join()
            await { !f.owner.state.value.active }
            drafts.reconcile(session, f.owner.state.value.acceptedDraft)
            assertTrue(restored.documents.isEmpty())
            assertTrue(f.store.composerDrafts.read(session).documents.isEmpty())
            val input = f.owner.state.value.messages.first { it.role == Role.USER }.parts.filterIsInstance<ContentPart.Text>().joinToString { it.text }
            assertTrue(input.length < 6000)
            assertTrue(input.contains("report.md")); assertTrue(input.contains("blob_read"))
            val presentation = documentMessagePresentation(input)
            assertEquals("", presentation.text)
            assertEquals("report.md", presentation.documents.single().name)
            assertEquals(text.length, presentation.documents.single().characters)
            val id = Regex("\"blobId\":\"([a-f0-9]{64})\"").find(input)!!.groupValues[1]
            val bytes = java.io.ByteArrayOutputStream()
            while (bytes.size() < text.toByteArray().size) bytes.write(f.host.ledger.readSessionBlob(session, id, bytes.size().toLong()).second)
            assertEquals(text, bytes.toString(Charsets.UTF_8.name()))
            assertEquals(1L, f.owner.state.value.acceptedMessages)
            // A stale page cannot submit or resurrect the already-consumed attachment.
            f.owner.send("", draft = ChatDraftReceipt(session, "stale", emptySet(), documentIds = setOf(document.id)), documents = listOf(document)).join()
            assertEquals(1L, f.owner.state.value.acceptedMessages)
            drafts.checkpoint()
            assertTrue(ChatComposerDrafts { f.store.composerDrafts }[session].documents.isEmpty())
        } finally { f.close(); root.deleteRecursively() }
    }

    @Test fun loweredEffortNoticeSurvivesToolLoopAndSavedEditsOnlyAffectNextRun() = runBlocking {
        val root = Files.createTempDirectory("chat-reasoning-selection").toFile()
        val delegate = provider()
        val efforts = java.util.concurrent.CopyOnWriteArrayList<String?>()
        val model = object : ModelProvider by delegate {
            override fun chat(request: ChatRequest, auth: Credentials): Flow<ModelEvent> {
                efforts += request.reasoningLevel
                return delegate.chat(request, auth)
            }
        }
        var selected = "medium"
        var snapshots = 0
        val f = fixture(root, AtomicInteger(), model, snapshot = {
            snapshots++
            OpenAiRunSnapshot(OpenAiProviderSettings("test", "https://example.invalid/v1", "model",
                OpenAiParameters(reasoningLevel = selected), reasoningLevels = listOf("low", "high")), ApiKeyCredentials("test-key"))
        })
        try {
            f.owner.open().join(); f.owner.send("use a tool").join()
            await { f.owner.state.value.records.values.any { it.pending != null } }
            assertEquals(ReasoningLevelAdjustment("medium", "low"), f.owner.state.value.reasoningAdjustment)
            selected = "high"
            val record = f.owner.state.value.records.values.single()
            f.owner.decide(record.callId, record.pending!!.id, Decision.ALLOW_ONCE).join()
            await { !f.owner.state.value.active }
            assertEquals(listOf("low", "low"), efforts.toList())
            assertEquals(1, snapshots)
            assertEquals(ReasoningLevelAdjustment("medium", "low"), f.owner.state.value.reasoningAdjustment)
            f.owner.send("new run").join(); await { !f.owner.state.value.active }
            assertEquals(listOf("low", "low", "high"), efforts.toList())
            assertNull(f.owner.state.value.reasoningAdjustment)
            assertEquals(2, snapshots)
            assertTrue(f.failures.toString(), f.failures.isEmpty())
        } finally { f.close(); root.deleteRecursively() }
    }

    @Test fun staleDrawerDeleteCannotDeleteAnotherSession() = runBlocking {
        val root = Files.createTempDirectory("chat-drawer-delete-identity").toFile()
        val f = fixture(root, AtomicInteger(), provider(tool = false))
        try {
            f.store.createHistory("existing").close()
            f.owner.open().join()
            val first = requireNotNull(f.owner.state.value.sessionId)
            f.owner.newSession().join()
            val second = requireNotNull(f.owner.state.value.sessionId)
            f.owner.send("second chat").join()
            await { !f.owner.state.value.active }
            f.owner.deleteCurrentSession(first).join()
            assertEquals(second, f.owner.state.value.sessionId)
            assertTrue(first in f.store.sessionIds())
            assertTrue(second in f.store.sessionIds())
            assertEquals(R.string.chat_operation_failed, f.owner.state.value.error)
            f.owner.deleteCurrentSession(second).join()
            assertFalse(second in f.store.sessionIds())
            assertTrue(first in f.store.sessionIds())
        } finally { f.close(); root.deleteRecursively() }
    }

    @Test fun deletingSessionReleasesCachedDraftAndAttachmentsWhilePreservingOtherSessions() = runBlocking {
        val root = Files.createTempDirectory("chat-draft-delete-lifecycle").toFile()
        val f = fixture(root, AtomicInteger(), provider(tool = false))
        try {
            f.owner.open().join()
            val keepId = requireNotNull(f.owner.state.value.sessionId)
            f.owner.send("existing conversation").join()
            await { !f.owner.state.value.active }
            f.owner.newSession().join()
            val deleteId = requireNotNull(f.owner.state.value.sessionId)
            assertNotEquals(keepId, deleteId)

            val activePage = ChatComposerDrafts { f.store.composerDrafts }
            val keepImg = PendingUserImage("keep-img", "image/png", byteArrayOf(7, 8, 9))
            val deleteImg = PendingUserImage("del-img", "image/png", byteArrayOf(1, 2, 3, 4))
            activePage[keepId].edit("unsent on other session")
            activePage[keepId].images = listOf(keepImg)
            val activeDeletedDraft = activePage[deleteId]
            activeDeletedDraft.edit("delete me")
            activeDeletedDraft.images = listOf(deleteImg)
            activePage.checkpoint()

            val oldPage = ChatComposerDrafts { f.store.composerDrafts }
            val oldDeletedDraft = oldPage[deleteId]
            val oldKeepDraft = oldPage[keepId]
            assertEquals("delete me", oldDeletedDraft.input)
            assertEquals(listOf("del-img"), oldDeletedDraft.images.map { it.localId })
            assertEquals("unsent on other session", oldKeepDraft.input)

            // Delete the current session; deletion succeeds and switches back to keepId.
            f.owner.deleteCurrentSession().join()
            assertFalse(deleteId in f.store.sessionIds())
            assertEquals(keepId, f.owner.state.value.sessionId)

            // Reconciling the active page after deletion releases the deleted draft and attachments
            // while preserving unsent edits and attachments on the other session.
            activePage.reconcile(f.owner.state.value.sessionId, f.owner.state.value.acceptedDraft)
            assertFalse(activePage.hasCachedDraft(deleteId))
            assertTrue(activePage.hasCachedDraft(keepId))
            assertEquals("", activeDeletedDraft.input)
            assertTrue(activeDeletedDraft.images.isEmpty())
            assertEquals("", activePage[deleteId].input)
            assertTrue(activePage[deleteId].images.isEmpty())
            assertFalse(activePage.hasCachedDraft(deleteId))
            assertEquals("unsent on other session", activePage[keepId].input)
            assertEquals(listOf("keep-img"), activePage[keepId].images.map { it.localId })
            assertArrayEquals(byteArrayOf(7, 8, 9), activePage[keepId].images.single().bytes)

            // An old page attempting late edits and checkpoint cannot write back to the deleted session,
            // releases its cached deleted draft/attachments, and still preserves other sessions' edits.
            oldDeletedDraft.edit("late stale write")
            oldDeletedDraft.images = listOf(PendingUserImage("late-img", "image/png", byteArrayOf(5, 6)))
            oldKeepDraft.edit("updated on other session")
            oldPage.checkpoint()

            assertFalse(oldPage.hasCachedDraft(deleteId))
            assertTrue(oldPage.hasCachedDraft(keepId))
            assertEquals("", oldDeletedDraft.input)
            assertTrue(oldDeletedDraft.images.isEmpty())
            val storedDeleted = f.store.composerDrafts.read(deleteId)
            assertNull(storedDeleted.version)
            assertEquals("", storedDeleted.text)
            assertTrue(storedDeleted.images.isEmpty())
            val storedKept = f.store.composerDrafts.read(keepId)
            assertEquals("updated on other session", storedKept.text)
            assertEquals(listOf("keep-img"), storedKept.images.map { it.id })
            assertTrue(f.failures.toString(), f.failures.isEmpty())
        } finally { f.close(); root.deleteRecursively() }
    }

    @Test fun blockedSessionDeletionRetainsCachedDraftAndAttachments() = runBlocking {
        val root = Files.createTempDirectory("chat-draft-delete-blocked").toFile()
        val executions = AtomicInteger()
        val entered = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        val heldTool = object : Tool {
            override val id = "clock"
            override val spec = ToolSpec(id, "held write", schema, risk = ToolRisk.WRITE)
            override suspend fun call(args: JsonObject, env: ToolEnv): ToolResult {
                executions.incrementAndGet()
                withContext(NonCancellable) { entered.complete(Unit); release.await() }
                return ToolResult("done", effect = ToolEffect.NONE)
            }
        }
        val f = fixture(root, executions, provider(), heldTool)
        try {
            f.owner.open().join()
            f.owner.send("trigger running").join()
            await { f.owner.state.value.records.values.any { it.pending != null } }
            val call = f.owner.state.value.records.values.single()
            f.owner.decide(call.callId, call.pending!!.id, Decision.ALLOW_ONCE).join()
            withTimeout(10_000) { entered.await() }
            val id = requireNotNull(f.owner.state.value.sessionId)

            val drafts = ChatComposerDrafts { f.store.composerDrafts }
            val img = PendingUserImage("blocked-img", "image/png", byteArrayOf(3, 4))
            drafts[id].edit("keep when blocked")
            drafts[id].images = listOf(img)
            drafts.checkpoint()

            f.owner.deleteCurrentSession().join()
            assertTrue(id in f.store.sessionIds())

            drafts.reconcile(f.owner.state.value.sessionId, f.owner.state.value.acceptedDraft)
            assertTrue(drafts.hasCachedDraft(id))
            assertEquals("keep when blocked", drafts[id].input)
            assertEquals(listOf("blocked-img"), drafts[id].images.map { it.localId })
        } finally { release.complete(Unit); f.close(); root.deleteRecursively() }
    }

    @Test fun twoPagesConsecutiveSendsClearReturnedDraftAndBlockDuplicateHistory() = runBlocking {
        val root = Files.createTempDirectory("chat-draft-two-pages-double-send").toFile()
        val model = visionProvider()
        val f = fixture(root, AtomicInteger(), model, userImageValidator = ::acceptTestImage)
        val id: String
        try {
            f.owner.open().join()
            id = requireNotNull(f.owner.state.value.sessionId)
            val pageA = ChatComposerDrafts { f.store.composerDrafts }
            val img1 = PendingUserImage("img-1", "image/png", byteArrayOf(1, 2, 3))
            pageA[id].edit("first")
            pageA[id].images = listOf(img1)
            pageA.checkpoint()

            val pageB = ChatComposerDrafts { f.store.composerDrafts }
            val draftB = pageB[id]
            assertEquals("first", draftB.input)
            assertEquals(listOf("img-1"), draftB.images.map { it.localId })

            f.owner.send(draftB.input, draftB.images, pageB.receipt(id)).join()
            await { !f.owner.state.value.active }
            draftB.acknowledge(requireNotNull(f.owner.state.value.acceptedDraft))
            assertEquals("", draftB.input)
            assertTrue(draftB.images.isEmpty())

            val img2 = PendingUserImage("img-2", "image/png", byteArrayOf(4, 5, 6))
            draftB.edit("second")
            draftB.images = listOf(img2)
            f.owner.send(draftB.input, draftB.images, pageB.receipt(id)).join()
            await { !f.owner.state.value.active }
            draftB.acknowledge(requireNotNull(f.owner.state.value.acceptedDraft))
            assertEquals("", draftB.input)
            assertTrue(draftB.images.isEmpty())

            // Stale Page A trying to re-send its already-consumed draft must not duplicate history.
            val staleA = pageA[id]
            f.owner.send(staleA.input, staleA.images, pageA.receipt(id)).join()
            await { !f.owner.state.value.active }
            assertEquals(2L, f.owner.state.value.acceptedMessages)
            assertEquals(2, model.requests)

            // When Page A re-displays with only the latest receipt, earlier consumed text & image must clear.
            staleA.acknowledge(requireNotNull(f.owner.state.value.acceptedDraft))
            assertEquals("", staleA.input)
            assertTrue(staleA.images.isEmpty())

            val userMessages = f.owner.state.value.messages.filter { it.role == Role.USER }
            assertEquals(listOf("first", "second"), userMessages.map {
                it.parts.filterIsInstance<ContentPart.Text>().single().text
            })
            assertEquals(listOf(1, 1), userMessages.map { it.parts.filterIsInstance<ContentPart.Media>().size })
            assertTrue(f.failures.toString(), f.failures.isEmpty())
        } finally { f.close() }
        val cold = fixture(root, AtomicInteger(), visionProvider(), userImageValidator = ::acceptTestImage)
        try {
            cold.owner.open().join()
            assertEquals(id, cold.owner.state.value.sessionId)
            val userMessages = cold.owner.state.value.messages.filter { it.role == Role.USER }
            assertEquals(listOf("first", "second"), userMessages.map {
                it.parts.filterIsInstance<ContentPart.Text>().single().text
            })
            val restored = ChatComposerDrafts { cold.store.composerDrafts }[id]
            assertEquals("", restored.input)
            assertTrue(restored.images.isEmpty())
        } finally { cold.close(); root.deleteRecursively() }
    }

    @Test fun returningPageAfterConsecutiveSendsPreservesUnsentEditsAndAllowsFreshSend() = runBlocking {
        val root = Files.createTempDirectory("chat-draft-two-pages-unsent").toFile()
        val model = visionProvider()
        val f = fixture(root, AtomicInteger(), model, userImageValidator = ::acceptTestImage)
        try {
            f.owner.open().join()
            val id = requireNotNull(f.owner.state.value.sessionId)
            val pageA = ChatComposerDrafts { f.store.composerDrafts }
            val img1 = PendingUserImage("sent-1", "image/png", byteArrayOf(1, 1))
            pageA[id].edit("first")
            pageA[id].images = listOf(img1)
            pageA.checkpoint()

            val pageB = ChatComposerDrafts { f.store.composerDrafts }
            val draftB = pageB[id]
            f.owner.send(draftB.input, draftB.images, pageB.receipt(id)).join()
            await { !f.owner.state.value.active }
            draftB.acknowledge(requireNotNull(f.owner.state.value.acceptedDraft))

            draftB.edit("second")
            f.owner.send(draftB.input, draftB.images, pageB.receipt(id)).join()
            await { !f.owner.state.value.active }
            draftB.acknowledge(requireNotNull(f.owner.state.value.acceptedDraft))

            // Page A edited text and added a fresh attachment while still holding consumed img1.
            val imgNew = PendingUserImage("fresh-a", "image/png", byteArrayOf(9, 8, 7))
            val draftA = pageA[id]
            draftA.edit("unsent follow-up")
            draftA.images = listOf(img1, imgNew)

            // Attempting to send while consumed img1 is still attached must not duplicate img1 into history.
            f.owner.send(draftA.input, draftA.images, pageA.receipt(id)).join()
            await { !f.owner.state.value.active }
            assertEquals(2L, f.owner.state.value.acceptedMessages)
            assertEquals(2, model.requests)

            // Re-displaying Page A clears consumed img1 while retaining unsent text and fresh attachment.
            draftA.acknowledge(requireNotNull(f.owner.state.value.acceptedDraft))
            assertEquals("unsent follow-up", draftA.input)
            assertEquals(listOf("fresh-a"), draftA.images.map { it.localId })
            assertArrayEquals(byteArrayOf(9, 8, 7), draftA.images.single().bytes)

            // Sending the preserved unsent edits now succeeds cleanly.
            val freshReceipt = pageA.receipt(id)
            f.owner.send(draftA.input, draftA.images, freshReceipt).join()
            await { !f.owner.state.value.active }
            draftA.acknowledge(requireNotNull(f.owner.state.value.acceptedDraft))
            assertEquals("", draftA.input)
            assertTrue(draftA.images.isEmpty())

            // Re-sending the just-consumed receipt again is also blocked.
            f.owner.send("unsent follow-up", listOf(imgNew), freshReceipt).join()
            await { !f.owner.state.value.active }
            assertEquals(3L, f.owner.state.value.acceptedMessages)
            assertEquals(3, model.requests)

            val userMessages = f.owner.state.value.messages.filter { it.role == Role.USER }
            assertEquals(listOf("first", "second", "unsent follow-up"), userMessages.map {
                it.parts.filterIsInstance<ContentPart.Text>().single().text
            })
            assertEquals(listOf(1, 0, 1), userMessages.map { it.parts.filterIsInstance<ContentPart.Media>().size })
            assertTrue(f.failures.toString(), f.failures.isEmpty())
        } finally { f.close(); root.deleteRecursively() }
    }

    @Test fun coldStartAfterSendingReplacementDoesNotRestoreOldText() = runBlocking {
        checkColdDraftAfterSend { book, id ->
            book[id].edit("old text")
            book.checkpoint()
            book[id].edit("final text")
        }
    }

    @Test fun coldStartAfterSendingTextDoesNotRestoreRemovedImage() = runBlocking {
        checkColdDraftAfterSend { book, id ->
            book[id].images = listOf(PendingUserImage("removed", "image/png", byteArrayOf(1, 2, 3)))
            book.checkpoint()
            book[id].images = emptyList()
            book[id].edit("final text")
        }
    }

    private suspend fun checkColdDraftAfterSend(prepare: (ChatComposerDrafts, String) -> Unit) {
        val root = Files.createTempDirectory("chat-draft-replace").toFile()
        val first = fixture(root, AtomicInteger(), provider(tool = false))
        val id: String
        try {
            first.owner.open().join()
            id = requireNotNull(first.owner.state.value.sessionId)
            val drafts = ChatComposerDrafts { first.store.composerDrafts }
            prepare(drafts, id)
            val draft = drafts[id]
            first.owner.send(draft.input, draft.images, drafts.receipt(id)).join()
            await { !first.owner.state.value.active }
        } finally { first.close() }
        val cold = fixture(root, AtomicInteger(), provider(tool = false))
        try {
            cold.owner.open().join()
            assertEquals(id, cold.owner.state.value.sessionId)
            val parts = cold.owner.state.value.messages.single { it.role == Role.USER }.parts
            assertEquals("final text", (parts.single() as ContentPart.Text).text)
            val recovered = ChatComposerDrafts { cold.store.composerDrafts }[id]
            assertTrue(recovered.input.isEmpty())
            assertTrue(recovered.images.isEmpty())
        } finally { cold.close(); root.deleteRecursively() }
    }

    @Test fun admissionConsumesSavedDraftAcrossColdStartWithoutAnotherCheckpoint() = runBlocking {
        val root = Files.createTempDirectory("chat-draft-admission").toFile()
        val f = fixture(root, AtomicInteger(), provider(tool = false))
        val id: String
        try {
            f.owner.open().join()
            id = requireNotNull(f.owner.state.value.sessionId)
            val drafts = ChatComposerDrafts { f.store.composerDrafts }
            val draft = drafts[id]
            draft.edit("send once")
            drafts.checkpoint()
            val receipt = ChatDraftReceipt(id, draft.textVersion, emptySet())
            f.owner.send(draft.input, draft = receipt).join()
            await { !f.owner.state.value.active }
            draft.acknowledge(requireNotNull(f.owner.state.value.acceptedDraft))
            assertEquals("", draft.input)
        } finally { f.close() }
        val cold = fixture(root, AtomicInteger(), provider(tool = false))
        try {
            cold.owner.open().join()
            assertEquals(id, cold.owner.state.value.sessionId)
            assertEquals(listOf("send once"), cold.owner.state.value.messages.filter { it.role == Role.USER }
                .flatMap { it.parts.filterIsInstance<ContentPart.Text>() }.map { it.text })
            assertEquals("", ChatComposerDrafts { cold.store.composerDrafts }[id].input)
        } finally { cold.close(); root.deleteRecursively() }
    }

    @Test fun sessionDeletionRemovesDraftAndRejectsLatePageSave() = runBlocking {
        val root = Files.createTempDirectory("chat-draft-delete").toFile()
        val f = fixture(root, AtomicInteger(), provider(tool = false))
        try {
            f.owner.open().join()
            val id = requireNotNull(f.owner.state.value.sessionId)
            val book = ChatComposerDrafts { f.store.composerDrafts }
            val draft = book[id]
            draft.edit("unsubmitted")
            draft.images = listOf(PendingUserImage(mimeType = "image/png", bytes = byteArrayOf(1, 2)))
            book.checkpoint()
            assertEquals(1, f.store.composerDrafts.read(id).images.size)
            f.owner.deleteCurrentSession().join()
            assertFalse(id in f.store.sessionIds())
            draft.edit("late edit")
            draft.images = draft.images + PendingUserImage(mimeType = "image/png", bytes = byteArrayOf(3))
            book.checkpoint()
            val stored = f.store.composerDrafts.read(id)
            assertNull(stored.version)
            assertEquals("", stored.text)
            assertTrue(stored.images.isEmpty())
        } finally { f.close(); root.deleteRecursively() }
    }

    @Test fun stoppingSavedStepCommitsBeforeTimedOutWorkerExit() = runBlocking {
        stopSavedStepBeforeExit(cancel = false)
    }

    @Test fun stoppingSavedStepCommitsBeforeCancelledWorkerExit() = runBlocking {
        stopSavedStepBeforeExit(cancel = true)
    }

    private suspend fun stopSavedStepBeforeExit(cancel: Boolean) {
        val root = Files.createTempDirectory("chat-stop-saved").toFile()
        val entered = CompletableDeferred<String>()
        val release = CompletableDeferred<Unit>()
        val count = AtomicInteger()
        val controlled = object : Tool {
            override val id = "read"
            override val spec = ToolSpec(id, "controlled", schema, risk = ToolRisk.READ,
                timeoutMs = if (cancel) 30_000 else 150, exclusiveResource = "saved-resource")
            override suspend fun call(args: JsonObject, env: ToolEnv): ToolResult {
                count.incrementAndGet()
                withContext(NonCancellable) { entered.complete(env.callId); release.await() }
                return ToolResult("late result", effect = ToolEffect.UNKNOWN)
            }
        }
        val model = provider(calls = 2)
        val f = fixture(root, count, model, controlled)
        var firstId: String? = null
        try {
            f.owner.open().join(); f.owner.send("two reads").join()
            val id = withTimeout(10_000) { entered.await() }; firstId = id
            if (cancel) f.host.cancel(id)
            await { !f.owner.state.value.active }
            assertTrue(f.owner.state.value.pending)
            val before = f.owner.state.value.records.values.sortedBy { it.input.callOrder }
            val first = f.host.ledger.get(id)!!
            assertEquals(if (cancel) Status.CANCELLED else Status.TIMED_OUT, first.state)
            assertEquals(InstanceState.UNCONFIRMED, first.instance!!.state)
            val session = f.owner.state.value.sessionId!!
            f.owner.stop().join()
            assertFalse("Stop must commit without waiting for actual exit", f.owner.state.value.pending)
            assertEquals(R.string.chat_stopped, f.owner.state.value.notice)
            val stopped = f.host.ledger.get(id)!!
            assertEquals(first.result, stopped.result)
            assertEquals(first.instance, stopped.instance)
            assertEquals(first.isolation, stopped.isolation)
            assertEquals(Status.CANCELLED, f.host.ledger.get(before[1].callId)!!.state)
            assertNull(f.host.ledger.get(before[1].callId)!!.instance)
            assertEquals(1, f.budget.occupiedSlots()); assertEquals(1, count.get())
            assertEquals(1, model.requests)
            val committed = f.owner.state.value.messages
            assertEquals(before.map { it.callId }, committed.last().parts.filterIsInstance<ContentPart.ToolResult>().map { it.callId })
            validateHistory(committed)
            f.owner.stop().join(); f.owner.select(session).join()
            assertFalse(f.owner.state.value.pending)
            val expected = f.host.ledger.resultsForStep(session, first.input.runId,
                first.input.stepId, before.map { it.callId })!!.parts.filterIsInstance<ContentPart.ToolResult>()
            val actual = f.owner.state.value.messages.last().parts.filterIsInstance<ContentPart.ToolResult>()
            assertEquals(expected.map { Triple(it.callId, it.text, it.isError) },
                actual.map { Triple(it.callId, it.text, it.isError) })
            assertEquals(committed, f.owner.state.value.messages)
            assertEquals(1, f.budget.occupiedSlots())
            release.complete(Unit); f.host.awaitObservedExit(id)
            await { f.owner.state.value.records[id]?.instance?.state == InstanceState.EXIT_CONFIRMED }
            assertEquals(first.instance!!.attemptId, f.host.ledger.get(id)!!.instance!!.attemptId)
            assertEquals(first.result, f.host.ledger.get(id)!!.result)
            assertEquals(0, f.budget.occupiedSlots())
            assertTrue(f.failures.toString(), f.failures.isEmpty())
        } finally {
            release.complete(Unit); firstId?.let { f.host.awaitObservedExit(it) }
            f.close(); root.deleteRecursively()
        }
    }

    @Test fun stoppingRetainedSiblingCommitsWithoutReleasingItsLease() = runBlocking {
        val root = Files.createTempDirectory("chat-stop-retained").toFile()
        val entered = CompletableDeferred<String>()
        val release = CompletableDeferred<Unit>()
        val count = AtomicInteger()
        val controlled = object : Tool {
            override val id = "read"
            override val spec = ToolSpec(id, "controlled", schema, risk = ToolRisk.READ,
                timeoutMs = 30_000, parallelSafe = true)
            override suspend fun call(args: JsonObject, env: ToolEnv): ToolResult {
                count.incrementAndGet()
                withContext(NonCancellable) { entered.complete(env.callId); release.await() }
                return ToolResult("late", effect = ToolEffect.NONE)
            }
        }
        val model = provider(calls = 2)
        val f = fixture(root, count, model, controlled, budget = PluginExecutionBudget(1, 1))
        var firstId: String? = null
        try {
            f.owner.open().join(); f.owner.send("two parallel reads").join()
            val id = withTimeout(10_000) { entered.await() }; firstId = id
            await { f.owner.state.value.pending && f.owner.state.value.records.values.any { it.state == Status.READY } }
            val before = f.host.ledger.get(id)!!
            f.owner.stop().join(); await { !f.owner.state.value.active }
            assertFalse(f.owner.state.value.pending)
            assertEquals(R.string.chat_stopped, f.owner.state.value.notice)
            val stopped = f.host.ledger.get(id)!!
            assertEquals(Status.CANCELLED, stopped.state)
            assertEquals(before.input, stopped.input); assertEquals(before.instance, stopped.instance)
            assertEquals(1, f.budget.occupiedSlots()); assertEquals(1, count.get()); assertEquals(1, model.requests)
            val records = f.owner.state.value.records.values.sortedBy { it.input.callOrder }
            assertEquals(listOf(Status.CANCELLED, Status.CANCELLED), records.map { it.state })
            assertNull(records[1].instance)
            validateHistory(f.owner.state.value.messages)
            assertTrue(f.failures.toString(), f.failures.isEmpty())
        } finally {
            release.complete(Unit); firstId?.let { f.host.awaitObservedExit(it) }
            f.close(); root.deleteRecursively()
        }
    }

    @Test fun stoppingSavedContinuationDuringForegroundAdmissionCommitsBeforeWorkerExit() = runBlocking {
        val root = Files.createTempDirectory("chat-stop-saved-admission").toFile()
        val entered = CompletableDeferred<String>()
        val release = CompletableDeferred<Unit>()
        val admission = CompletableDeferred<Unit>()
        val presence = RecordingPresence()
        val count = AtomicInteger()
        val controlled = object : Tool {
            override val id = "read"
            override val spec = ToolSpec(id, "controlled", schema, risk = ToolRisk.READ,
                timeoutMs = 30_000, exclusiveResource = "saved-admission-resource")
            override suspend fun call(args: JsonObject, env: ToolEnv): ToolResult {
                count.incrementAndGet()
                withContext(NonCancellable) { entered.complete(env.callId); release.await() }
                return ToolResult("late", effect = ToolEffect.NONE)
            }
        }
        val model = provider(calls = 2)
        val f = fixture(root, count, model, controlled, presence)
        var firstId: String? = null
        try {
            f.owner.open().join(); f.owner.send("two reads").join()
            val id = withTimeout(10_000) { entered.await() }; firstId = id
            f.host.cancel(id)
            await { !f.owner.state.value.active }
            assertTrue(f.owner.state.value.pending)
            val original = f.host.ledger.get(id)!!
            val records = f.owner.state.value.records.values.sortedBy { it.input.callOrder }
            assertEquals(Status.READY, records[1].state)
            val session = f.owner.state.value.sessionId!!
            val eventsBefore = presence.events.size
            presence.admitted = admission
            f.owner.continueSavedStep().join()
            await { presence.events.size > eventsBefore }
            f.owner.stop().join(); await { !f.owner.state.value.active }
            assertFalse("Stop must settle a saved step even before foreground admission", f.owner.state.value.pending)
            assertEquals(R.string.chat_stopped, f.owner.state.value.notice)
            assertEquals(original.result, f.host.ledger.get(id)!!.result)
            assertEquals(original.instance, f.host.ledger.get(id)!!.instance)
            assertEquals(original.isolation, f.host.ledger.get(id)!!.isolation)
            assertEquals(Status.CANCELLED, f.host.ledger.get(records[1].callId)!!.state)
            assertNull(f.host.ledger.get(records[1].callId)!!.instance)
            assertEquals(1, f.budget.occupiedSlots())
            assertEquals(1, count.get()); assertEquals(1, model.requests)
            val committed = f.owner.state.value.messages
            assertEquals(records.map { it.callId }, committed.last().parts.filterIsInstance<ContentPart.ToolResult>().map { it.callId })
            validateHistory(committed)
            f.owner.select(session).join()
            assertEquals(committed, f.owner.state.value.messages)
            assertFalse(f.owner.state.value.pending)
            assertTrue(f.failures.toString(), f.failures.isEmpty())
        } finally {
            admission.complete(Unit); release.complete(Unit)
            firstId?.let { f.host.awaitObservedExit(it) }
            f.close(); root.deleteRecursively()
        }
    }

    @Test fun retainedSiblingApprovalKeepsExecutionIdentityAndForegroundAdmission() = runBlocking {
        val root = Files.createTempDirectory("chat-retained-approval").toFile()
        val requestApproval = CompletableDeferred<Unit>()
        val entered = CompletableDeferred<String>()
        val returned = CompletableDeferred<Boolean>()
        val admission = CompletableDeferred<Unit>()
        val presence = RecordingPresence()
        val count = AtomicInteger()
        val controlled = object : Tool {
            override val id = "read"
            override val spec = ToolSpec(id, "controlled", schema, risk = ToolRisk.READ,
                timeoutMs = 30_000, parallelSafe = true)
            override suspend fun call(args: JsonObject, env: ToolEnv): ToolResult {
                if (count.incrementAndGet() == 1) {
                    entered.complete(env.callId); requestApproval.await()
                    returned.complete(env.requestApproval("write after read", ToolRisk.WRITE))
                }
                return ToolResult("original result", effect = ToolEffect.NONE)
            }
        }
        val model = provider(calls = 2)
        val f = fixture(root, count, model, controlled, presence, budget = PluginExecutionBudget(1, 1))
        var firstId: String? = null
        try {
            f.owner.open().join(); f.owner.send("two parallel reads").join()
            val id = withTimeout(10_000) { entered.await() }; firstId = id
            await { f.owner.state.value.pending && f.owner.state.value.records.values.any { it.state == Status.READY } }
            val token = f.owner.state.value.executionId
            val original = f.host.ledger.get(id)!!
            requestApproval.complete(Unit)
            await { f.host.ledger.get(id)!!.pending != null }
            assertTrue("The live sibling still belongs to the original execution", f.owner.state.value.active)
            assertNotNull(token)
            presence.admitted = admission
            val request = f.host.ledger.get(id)!!.pending!!
            val decision = f.owner.decide(id, request.id, Decision.ALLOW_ONCE)
            await { presence.events.last().second == ChatTaskProgress.Model }
            assertFalse(returned.isCompleted)
            assertEquals(request, f.host.ledger.get(id)!!.pending)
            admission.complete(Unit); decision.join()
            assertTrue(withTimeout(10_000) { returned.await() })
            f.host.awaitObservedExit(id); await { !f.owner.state.value.active }
            assertTrue(f.owner.state.value.pending)
            val completed = f.host.ledger.get(id)!!
            assertEquals(Status.SUCCEEDED, completed.state)
            assertEquals(original.input, completed.input)
            assertEquals(original.instance!!.attemptId, completed.instance!!.attemptId)
            assertEquals(listOf(Decision.ALLOW_ONCE), completed.receipts.map { it.decision })
            assertEquals(listOf(token), presence.events.map { it.first }.distinct())
            assertEquals(1, count.get()); assertEquals(1, model.requests)
            f.owner.continueSavedStep().join(); await { !f.owner.state.value.active }
            assertFalse(f.owner.state.value.pending)
            assertEquals(2, count.get()); assertEquals(1, model.requests)
            assertEquals(completed, f.host.ledger.get(id))
            validateHistory(f.owner.state.value.messages)
            assertTrue(f.failures.toString(), f.failures.isEmpty())
        } finally {
            admission.complete(Unit); requestApproval.complete(Unit)
            firstId?.let { f.host.cancel(it); f.host.awaitObservedExit(it) }
            f.close(); root.deleteRecursively()
        }
    }

    @Test fun savedStepResumesAfterTimeoutExitWithoutReplayingSubmittedCall() = runBlocking {
        blockedStepResumes(cancel = false, sticky = false)
    }

    @Test fun savedStepResumesAfterCancelledExitWithoutReplayingSubmittedCall() = runBlocking {
        blockedStepResumes(cancel = true, sticky = false)
    }

    @Test fun savedStepRetainsIndependentRestartRestrictionAfterExit() = runBlocking {
        blockedStepResumes(cancel = false, sticky = true)
    }

    private suspend fun blockedStepResumes(cancel: Boolean, sticky: Boolean) {
        val root = Files.createTempDirectory("chat-step-resume").toFile()
        val entered = CompletableDeferred<String>()
        val release = CompletableDeferred<Unit>()
        val executions = AtomicInteger()
        val controlled = object : Tool {
            override val id = "read"
            override val spec = ToolSpec(id, "controlled read", schema, risk = ToolRisk.READ,
                timeoutMs = if (cancel) 30_000 else 150)
            override suspend fun call(args: JsonObject, env: ToolEnv): ToolResult {
                if (executions.incrementAndGet() == 1) withContext(NonCancellable) {
                    entered.complete(env.callId)
                    release.await()
                }
                return ToolResult("read", effect = ToolEffect.NONE)
            }
        }
        val model = provider(calls = 2)
        val f = fixture(root, executions, model, controlled)
        var firstCall: String? = null
        try {
            f.owner.open().join(); f.owner.send("two reads").join()
            val firstId = withTimeout(10_000) { entered.await() }
            firstCall = firstId
            if (cancel) f.host.cancel(firstId) // Cancel this invocation, not the user's whole run.
            await { !f.owner.state.value.active }
            assertTrue("Admission pause must retain the original step", f.owner.state.value.pending)
            val before = f.owner.state.value.records.values.sortedBy { it.input.callOrder }
            assertEquals(2, before.size)
            val first = f.host.ledger.get(firstId)!!
            val nextId = before[1].callId
            assertEquals(if (cancel) Status.CANCELLED else Status.TIMED_OUT, first.state)
            assertEquals(Status.READY, f.host.ledger.get(nextId)!!.state)
            assertNull(f.host.ledger.get(nextId)!!.instance)
            assertEquals(1, executions.get()); assertEquals(1, model.requests)
            await { f.host.ledger.get(firstId)!!.restartRequiredUntilExit }
            if (sticky) assertTrue(f.host.ledger.markRestartRequired(firstId, first.instance!!.attemptId) is Mutation.Applied)
            // An early explicit retry rechecks admission and preserves both bindings.
            f.owner.continueSavedStep().join(); await { !f.owner.state.value.active }
            assertTrue(f.owner.state.value.pending)
            assertEquals(Status.READY, f.host.ledger.get(nextId)!!.state)
            assertEquals(1, executions.get()); assertEquals(1, f.budget.occupiedSlots())
            release.complete(Unit); f.host.awaitObservedExit(firstId)
            val exited = f.host.ledger.get(firstId)!!
            assertEquals(first.result, exited.result)
            assertEquals(first.instance!!.attemptId, exited.instance!!.attemptId)
            assertEquals(InstanceState.EXIT_CONFIRMED, exited.instance!!.state)
            assertEquals(sticky, exited.restartRequired)
            f.owner.continueSavedStep().join(); await { !f.owner.state.value.active }
            assertEquals(sticky, f.owner.state.value.pending)
            assertEquals(if (sticky) 1 else 2, executions.get())
            assertEquals(1, model.requests) // Resuming a saved step never regenerates the response.
            if (sticky) {
                assertEquals(Status.READY, f.host.ledger.get(nextId)!!.state)
                assertNull(f.host.ledger.get(nextId)!!.instance)
                f.owner.stop().join()
                assertEquals(Status.CANCELLED, f.host.ledger.get(nextId)!!.state)
            } else {
                assertEquals(Status.SUCCEEDED, f.host.ledger.get(nextId)!!.state)
                val results = f.owner.state.value.messages.last().parts.filterIsInstance<ContentPart.ToolResult>()
                assertEquals(before.map { it.callId }, results.map { it.callId })
                assertEquals(first.result, f.host.ledger.get(firstId)!!.result)
                validateHistory(f.owner.state.value.messages)
            }
            assertEquals(0, f.budget.occupiedSlots())
            assertTrue(f.failures.toString(), f.failures.isEmpty())
        } finally {
            release.complete(Unit)
            firstCall?.let { f.host.awaitObservedExit(it) }
            f.close(); root.deleteRecursively()
        }
    }

    @Test fun diagnosticsFollowFailureColdOpenSessionSwitchAndLaterSuccess() = runBlocking {
        val root = Files.createTempDirectory("chat-diagnostics").toFile()
        val requests = AtomicInteger()
        val responseStarted = CompletableDeferred<Unit>()
        val responseAllowed = CompletableDeferred<Unit>()
        val model = object : ModelProvider {
            override fun executionMode(request: ChatRequest) = ModelExecutionMode.GENERATION_ONLY
            override fun chat(request: ChatRequest, auth: Credentials): Flow<ModelEvent> = flow {
                if (requests.incrementAndGet() == 1) {
                    emit(Events.failed(modelError(ModelErrorCode.AUTH, "Authorization: Bearer private-value")))
                } else {
                    emit(Events.started("success", "model"))
                    responseStarted.complete(Unit); responseAllowed.await()
                    emit(Events.text(0, "done")); emit(Events.end(0)); emit(Events.finished(FinishReason.STOP))
                }
            }
        }
        var live: Fixture? = null
        try {
            val first = fixture(root, AtomicInteger(), model).also { live = it }
            first.owner.open().join(); first.owner.send("first").join()
            await { !first.owner.state.value.active }
            assertEquals(RunState.FAILED, first.owner.state.value.result?.state)
            val failedSession = first.owner.state.value.sessionId!!
            val failedDiagnostic = requireNotNull(chatDiagnostic(first.owner.state.value))
            assertFalse(failedDiagnostic.toString().contains("private-value"))
            first.close(); live = null
            val cold = fixture(root, AtomicInteger(), model).also { live = it }
            cold.owner.open().join()
            assertEquals(failedSession, cold.owner.state.value.sessionId)
            assertEquals(failedDiagnostic, chatDiagnostic(cold.owner.state.value))
            assertEquals(1, requests.get())
            cold.owner.newSession().join()
            val emptySession = cold.owner.state.value.sessionId!!
            assertNull(chatDiagnostic(cold.owner.state.value))
            cold.owner.select(failedSession).join()
            assertEquals(failedDiagnostic, chatDiagnostic(cold.owner.state.value))
            cold.owner.send("try again").join()
            withTimeout(10_000) { responseStarted.await() }
            assertTrue(cold.owner.state.value.active)
            assertNull(chatDiagnostic(cold.owner.state.value))
            responseAllowed.complete(Unit)
            await { !cold.owner.state.value.active }
            assertEquals(RunState.COMPLETED, cold.owner.state.value.result?.state)
            assertNull(chatDiagnostic(cold.owner.state.value))
            cold.owner.select(emptySession).join(); cold.owner.select(failedSession).join()
            assertNull(chatDiagnostic(cold.owner.state.value))
            assertEquals(2, requests.get())
            assertTrue(cold.failures.toString(), cold.failures.isEmpty())
        } finally {
            responseAllowed.complete(Unit)
            live?.close(); root.deleteRecursively()
        }
    }

    @Test fun sessionPreviewsSurviveSendColdOpenPagingSelectionAndDeletion() = runBlocking {
        val root = Files.createTempDirectory("chat-session-previews").toFile()
        try {
            val first = fixture(root, AtomicInteger(), provider(false))
            repeat(52) { index ->
                first.store.createHistory("old-${index.toString().padStart(3, '0')}").use {
                    it.append(0, listOf(message(Role.USER, textPart("Previous $index"))))
                }
            }
            first.owner.open().join()
            first.owner.newSession().join()
            val id = first.owner.state.value.sessionId!!
            assertTrue(first.owner.state.value.sessions.none { it.sessionId == id })
            assertEquals("Previous 51", first.owner.state.value.sessions.first().text)
            first.owner.send("\n我的   长问题 " + "中".repeat(80)).join()
            await { !first.owner.state.value.active }
            val title = "我的 长问题 " + "中".repeat(52) + "…"
            assertEquals(title, first.owner.state.value.sessions.first().text)
            first.owner.send("Later question").join(); await { !first.owner.state.value.active }
            assertEquals(title, first.owner.state.value.sessions.first().text)
            first.close()
            val cold = fixture(root, AtomicInteger(), provider(false))
            cold.owner.open().join(); cold.owner.select(id).join()
            assertEquals(title, cold.owner.state.value.sessions.first().text)
            assertTrue(cold.owner.state.value.moreSessionsAvailable)
            cold.owner.moreSessions().join()
            assertEquals(53, cold.owner.state.value.sessions.size)
            assertEquals(53, cold.owner.state.value.sessions.map { it.sessionId }.distinct().size)
            assertFalse(cold.owner.state.value.moreSessionsAvailable)
            assertEquals("Previous 0", cold.owner.state.value.sessions.single { it.sessionId == "old-000" }.text)
            cold.owner.select("old-000").join()
            assertEquals("Previous 0", cold.owner.state.value.sessions.first().text)
            cold.owner.select(id).join(); cold.owner.deleteCurrentSession().join()
            assertNull(cold.store.sessionPreview(id).text)
            assertFalse(cold.owner.state.value.sessions.any { it.sessionId == id })
            cold.owner.newSession().join()
            assertTrue(cold.owner.state.value.sessions.none { it.sessionId == cold.owner.state.value.sessionId })
            assertEquals(52, cold.store.sessionMetadata.page(limit = 100).sessions.size)
            assertTrue(cold.failures.toString(), cold.failures.isEmpty())
            cold.close()
        } finally { root.deleteRecursively() }
    }

    @Test fun deletionAllowsRemovingSessionWithExitedUnknownEffectWithoutLock() = runBlocking {
        val root = Files.createTempDirectory("chat-delete-recovery").toFile()
        val executions = AtomicInteger()
        try {
            val first = fixture(root, executions, provider(), tool(executions, ToolResult("unknown", effect = ToolEffect.UNKNOWN)))
            first.owner.open().join(); first.owner.send("execute").join()
            await { first.owner.state.value.records.values.any { it.pending != null } }
            val call = first.owner.state.value.records.values.single()
            first.owner.decide(call.callId, call.pending!!.id, Decision.ALLOW_ONCE).join()
            await { !first.owner.state.value.active }
            val sessionId = first.owner.state.value.sessionId!!
            assertTrue(first.owner.state.value.recoveries.isEmpty())
            assertTrue(first.host.ledger.pendingRecoveries().isEmpty())
            assertEquals(Effect.UNKNOWN, first.host.ledger.get(call.callId)!!.result!!.effect)
            first.close()
            val cold = fixture(root, executions, provider(false))
            cold.owner.open().join()
            assertEquals(Effect.UNKNOWN, cold.host.ledger.get(call.callId)!!.result!!.effect)
            cold.owner.deleteCurrentSession().join()
            assertFalse(cold.store.sessionIds().contains(sessionId))
            assertEquals(1, executions.get())
            cold.close()
        } finally { root.deleteRecursively() }
    }

    @Test fun deletionAllowsRemovingPausedStoppedAndCheckpointedSessions() = runBlocking {
        val root = Files.createTempDirectory("chat-delete-paused").toFile()
        val requests = AtomicInteger()
        val model = object : ModelProvider {
            override fun executionMode(request: ChatRequest) = ModelExecutionMode.GENERATION_ONLY
            override fun chat(request: ChatRequest, auth: Credentials): Flow<ModelEvent> = flow {
                val count = requests.incrementAndGet()
                emit(Events.started("paused-$count", "model")); emit(Events.text(0, "partial")); emit(Events.end(0))
                emit(Events.finished(FinishReason.CONTEXT_EXCEEDED))
            }
        }
        try {
            val f = fixture(root, AtomicInteger(), model)
            f.owner.open().join()
            f.owner.send("unfinished goal").join()
            await { !f.owner.state.value.active }
            val pausedSession = requireNotNull(f.owner.state.value.sessionId)
            assertNotNull(f.owner.state.value.recovery)
            f.owner.newSession().join()
            val otherSession = requireNotNull(f.owner.state.value.sessionId)
            assertTrue(pausedSession != otherSession)
            assertFalse(f.store.sessionMetadata.hasSession(otherSession))
            f.owner.select(pausedSession).join()
            f.owner.deleteCurrentSession(pausedSession).join()
            assertFalse(pausedSession in f.store.sessionIds())
            assertTrue(f.store.sessionIds().isEmpty())
            val replacement = requireNotNull(f.owner.state.value.sessionId)
            assertNotEquals(pausedSession, replacement)
            assertTrue(f.store.sessionMetadata.isDraft(replacement))
            assertFalse(f.store.sessionMetadata.hasSession(replacement))
            assertNull(f.owner.state.value.error)
            f.close()
        } finally { root.deleteRecursively() }
    }

    @Test fun deletionStillBlocksSessionWithPendingApprovalAndReportsRecoveryRequired() = runBlocking {
        val root = Files.createTempDirectory("chat-delete-pending-approval").toFile()
        val executions = AtomicInteger()
        try {
            val seed = fixture(root, executions, provider(false), tool(executions))
            val d = seed.host.catalog.freeze("old-run").getValue("host_clock")
            val binding = callBinding("test", "request", "response", 0, "wire")
            seed.store.createHistory("blocked-session").use { history ->
                val chain = history.chatTaskChainId()
                history.append(history.revision(), listOf(message(Role.USER, textPart("goal"))))
                history.prepareStep(history.revision(), RunIdentity(chain, "blocked-session", "old-run"), "step",
                    message(Role.ASSISTANT, toolCallPart(binding, d.modelName, "{}")))
                val input = InvocationInput(BindingValue.copyOf(binding), chain, "blocked-session", "old-run", "step", 0,
                    "{}", d, false, Risk.WRITE)
                assertTrue(seed.host.prepare(input) is Mutation.Applied)
            }
            seed.close()
            val cold = fixture(root, executions, provider(false), tool(executions))
            cold.owner.open().join()
            assertEquals("blocked-session", cold.owner.state.value.sessionId)
            assertFalse(cold.owner.state.value.active)
            assertTrue(cold.owner.state.value.pending)
            cold.owner.deleteCurrentSession("blocked-session").join()
            assertTrue("blocked-session" in cold.store.sessionIds())
            assertEquals(R.string.chat_delete_recovery_required, cold.owner.state.value.error)
            cold.store.createHistory("other").close()
            cold.owner.select("other").join()
            cold.owner.deleteSessions(setOf("other", "blocked-session")).join()
            assertEquals(R.string.drawer_delete_busy, cold.owner.state.value.error)
            assertEquals("other", cold.owner.state.value.sessionId)
            assertEquals(setOf("other", "blocked-session"), cold.store.sessionIds().toSet())
            cold.close()
        } finally { root.deleteRecursively() }
    }
    @Test fun imageToolUsesNormalApprovalStoresPrivatelyAndColdOpenDoesNotGenerate() = runBlocking {
        val root = Files.createTempDirectory("chat-images").toFile()
        val executions = AtomicInteger()
        val payload = byteArrayOf(1, 2, 3)
        val toolAdmissionStarted = CompletableDeferred<Unit>()
        val toolAdmitted = CompletableDeferred<Unit>()
        val presence = object : ChatTaskPresence {
            @Volatile var ready: () -> Boolean = { false }
            override suspend fun update(executionId: String, progress: ChatTaskProgress) {
                if (progress == ChatTaskProgress.Model && ready()) {
                    toolAdmissionStarted.complete(Unit)
                    toolAdmitted.await()
                }
            }
            override suspend fun finish(executionId: String, waiting: ChatTaskProgress?) = Unit
        }
        fun imageTool(attachments: ImageAttachments) = io.github.bytejuno.thetacore.plugin.tools.HostImageGenerationTool(attachments, { _, prompt ->
            assertEquals("画一只在窗边睡觉的猫", prompt)
            executions.incrementAndGet(); payload
        }, { it })
        val requests = AtomicInteger()
        val model = object : ModelProvider {
            override fun executionMode(request: ChatRequest) = ModelExecutionMode.GENERATION_ONLY
            override fun chat(request: ChatRequest, auth: Credentials): Flow<ModelEvent> = flow {
                val index = requests.incrementAndGet()
                emit(Events.started("image-response-$index", "model"))
                if (index == 1) {
                    emit(Events.toolStart(0, "image-wire", "host_generate_image"))
                    emit(Events.toolDelta(0, """{"prompt":"画一只在窗边睡觉的猫"}"""))
                    emit(Events.end(0)); emit(Events.finished(FinishReason.TOOL_CALLS))
                } else {
                    emit(Events.text(0, "done")); emit(Events.end(0)); emit(Events.finished(FinishReason.STOP))
                }
            }
        }
        try {
            val first = fixture(root, executions, model, presence = presence)
            val attachments = ImageAttachments(first.store.privateImages)
            val images = imageTool(attachments)
            first.host.catalog.registerHost(IMAGE_TOOL_KEY, "1", images)
            first.owner.open().join(); first.owner.send("画一只在窗边睡觉的猫").join()
            await { first.owner.state.value.records.values.any { it.pending != null } }
            val call = first.owner.state.value.records.values.single()
            val imageSnapshot = OpenAiRunSnapshot(OpenAiProviderSettings("images", "https://example.invalid/v1", "images"), ApiKeyCredentials("image-key"))
            images.configurations.bind(call.input.runId, imageSnapshot.withImageSnapshot(imageSnapshot))
            assertEquals(0, executions.get())
            presence.ready = { first.host.ledger.get(call.callId)?.state == Status.READY }
            val approval = first.owner.decide(call.callId, call.pending!!.id, Decision.ALLOW_ONCE)
            try {
                withTimeout(10_000) { toolAdmissionStarted.await() }
                assertEquals(0, executions.get())
                assertEquals(1, requests.get())
                assertNull(attachments.read(first.owner.state.value.sessionId!!, call.callId))
            } finally { toolAdmitted.complete(Unit) }
            approval.join()
            await { !first.owner.state.value.active }
            assertEquals(1, executions.get())
            assertEquals(IMAGE_COMPLETE, first.owner.state.value.records.getValue(call.callId).result!!.text)
            val sessionId = first.owner.state.value.sessionId!!
            assertArrayEquals(payload, attachments.read(sessionId, call.callId))
            assertTrue(first.failures.toString(), first.failures.isEmpty())
            first.close()
            val cold = fixture(root, executions, model)
            cold.owner.open().join()
            assertEquals(sessionId, cold.owner.state.value.sessionId)
            assertEquals(2, requests.get()); assertEquals(1, executions.get())
            assertEquals(IMAGE_COMPLETE, cold.owner.state.value.records.getValue(call.callId).result!!.text)
            assertArrayEquals(payload, ImageAttachments(cold.store.privateImages).read(sessionId, call.callId))
            val gallery = GeneratedImages { cold.host }
            val stored = gallery.list().single()
            assertEquals("画一只在窗边睡觉的猫", stored.prompt)
            assertEquals("images", stored.image.model)
            assertNotNull(stored.image.generatedAt)
            assertArrayEquals(payload, gallery.read(stored))
            assertEquals(1, executions.get())
            cold.owner.deleteCurrentSession().join()
            assertTrue(gallery.list().isEmpty())
            assertFalse(cold.store.sessionIds().contains(sessionId))
            assertNull(ImageAttachments(cold.store.privateImages).read(sessionId, call.callId))
            assertTrue(cold.failures.toString(), cold.failures.isEmpty())
            cold.close()
        } finally { root.deleteRecursively() }
    }

    @Test fun ordinaryPromptWritingAndApiQuestionsDoNotGenerateWithoutModelToolCalls() = runBlocking {
        val root = Files.createTempDirectory("chat-image-text").toFile()
        val executions = AtomicInteger()
        try {
            val fixture = fixture(root, executions, provider(false))
            fixture.host.catalog.registerHost(IMAGE_TOOL_KEY, "1", tool(executions))
            fixture.owner.open().join()
            for (text in listOf("帮我写一个画猫的提示词", "解释生图 API")) {
                fixture.owner.send(text).join(); await { !fixture.owner.state.value.active }
                assertEquals(R.string.chat_complete, fixture.owner.state.value.notice)
                assertNotNull(fixture.owner.state.value.completedSpeechExecution)
            }
            assertEquals(0, executions.get())
            assertTrue(fixture.owner.state.value.records.isEmpty())
            fixture.close()
        } finally { root.deleteRecursively() }
    }

    @Test fun projectMoveDuringAToolCallUsesTheNewFolderOnlyOnTheNextTurn() = runBlocking {
        val root = Files.createTempDirectory("project-running").toFile().canonicalFile
        val original = File(root, "original").apply { mkdir() }
        val next = File(root, "next").apply { mkdir() }
        val called = CompletableDeferred<ToolEnv>()
        val proceed = CompletableDeferred<Unit>()
        val directories = ProjectDirectories()
        val visited = java.util.concurrent.CopyOnWriteArrayList<File?>()
        val reader = object : Tool {
            override val id = "write"
            override val spec = ToolSpec(id, "read location", schema, risk = ToolRisk.READ, timeoutMs = 15_000)
            override suspend fun call(args: JsonObject, env: ToolEnv): ToolResult {
                called.complete(env)
                proceed.await()
                visited.add(directories.directory(env))
                return ToolResult("done", effect = ToolEffect.NONE)
            }
        }
        val model = object : ModelProvider {
            private var index = 0
            override fun executionMode(request: ChatRequest) = ModelExecutionMode.GENERATION_ONLY
            override fun chat(request: ChatRequest, auth: Credentials): Flow<ModelEvent> = flow {
                assertFalse(root.path in request.system.orEmpty())
                emit(Events.started("request-$index", "model"))
                if (++index % 2 == 1) {
                    emit(Events.toolStart(0, "wire-$index", "host_clock"))
                    emit(Events.toolDelta(0, "{}"))
                    emit(Events.end(0))
                    emit(Events.finished(FinishReason.TOOL_CALLS))
                } else {
                    emit(Events.text(0, "done"))
                    emit(Events.end(0))
                    emit(Events.finished(FinishReason.STOP))
                }
            }
        }
        val f = fixture(root, AtomicInteger(), model, reader, projectDirectories = directories)
        try {
            with(f.owner) {
                open().join()
                val session = requireNotNull(state.value.sessionId)
                sessions.createGroup("original", setOf(session)).join()
                assertTrue(saveProject(requireNotNull(state.value.currentGroup), "", original.path))
                sessions.createGroup("next").join()
                val destination = state.value.groups.single { it.name == "next" }
                assertTrue(saveProject(destination, "", next.path))
                sendDirectText(session, "read first").join()
                val env = withTimeout(10000) { called.await() }
                assertEquals(original.path, f.store.sessionMetadata.runDirectory(session, env.runId))
                sessions.assignSessionGroup(setOf(session), destination.id).join()
                assertEquals(next.path, state.value.currentGroup?.workingDirectory)
                proceed.complete(Unit)
                await { !state.value.active }
                assertEquals(listOf(original), visited)
                assertNull(directories.directory(env))
                assertEquals("", f.store.sessionMetadata.runDirectory(session, env.runId))
                sendDirectText(session, "read again").join()
                await { !state.value.active }
                assertEquals(listOf(original, next), visited)
                assertTrue(f.failures.toString(), f.failures.isEmpty())
            }
        } finally {
            proceed.complete(Unit)
            f.close()
            root.deleteRecursively()
        }
    }

    @Test fun characterStoriesUseOnlyTheirOwnContextAndKeepOrdinaryChatsIntact() = runBlocking {
        val folder = Files.createTempDirectory("story-isolation").toFile()
        val requests = java.util.concurrent.CopyOnWriteArrayList<ChatRequest>()
        val extracted = java.util.concurrent.CopyOnWriteArrayList<String>()
        val model = object : ModelProvider {
            override fun executionMode(request: ChatRequest) = ModelExecutionMode.GENERATION_ONLY
            override fun chat(request: ChatRequest, auth: Credentials): Flow<ModelEvent> = flow {
                requests.add(request)
                emit(Events.started("reply", "model"))
                emit(Events.text(0, "received")); emit(Events.end(0)); emit(Events.finished(FinishReason.STOP))
            }
        }
        suspend fun ChatSessionOwner.ask(question: String): ChatRequest {
            val before = requests.size
            sendDirectText(requireNotNull(state.value.sessionId), question).join()
            await { !state.value.active }
            assertEquals(before + 1, requests.size)
            return requests.last()
        }
        val f = fixture(folder, AtomicInteger(), model, personalContext = {
            ChatPromptSnapshot(persona = DataPersona("default", "Default", "Personal assistant"), memorySection = "Home address")
        }, extracted = { sid, _ -> extracted.add(sid) })
        try {
            val storyId = try {
                f.host.catalog.registerHost("host/memory_save", "1", tool(AtomicInteger()))
                with(f.owner) {
                    open().join()
                    val normal = requireNotNull(state.value.sessionId)
                    val profile = requireNotNull(saveCharacter(null, CharacterCard("River", "Guide {{char}}",
                        greeting = "Welcome {{user}}", alternatives = listOf("Hello {{USER}}"),
                        lore = listOf(CharacterLore(listOf("harbor"), "Blue boat"), CharacterLore(listOf("forest"), "Treehouse"))),
                        true, byteArrayOf(4, 2)))
                    startCharacter(profile, "Visitor", "", profile.card.greeting)
                    val abandoned = requireNotNull(state.value.sessionId)
                    assertTrue(state.value.sessions.isEmpty())
                    assertTrue(f.store.sessionMetadata.isDraft(abandoned))
                    startCharacter(profile, "Lee", "Sailor", "Hello {{USER}}")
                    assertArrayEquals(byteArrayOf(4, 2), state.value.characterPortrait)
                    val story = requireNotNull(state.value.sessionId)
                    assertNotEquals(normal, story)
                    val bound = requireNotNull(state.value.character)
                    assertTrue(saveStory(story, bound, "Lee", "Sailor", "Red compass"))
                    assertNotEquals(abandoned, story)
                    assertTrue(state.value.sessions.isEmpty())
                    assertTrue(f.store.recentSessionPreviews().isEmpty())
                    val response = ask("To the HARBOR")
                    assertEquals(story, state.value.sessions.single().sessionId)
                    assertEquals("River", state.value.sessions.single().customTitle)
                    assertFalse(f.store.sessionMetadata.isVisibleChat(abandoned))
                    val system = response.system.orEmpty()
                    for (expected in listOf("Hello Lee", "Guide River", "Red compass", "Blue boat", "Sailor")) {
                        assertTrue(expected, expected in system)
                    }
                    for (absent in listOf("Treehouse", "Home address", "Personal assistant", "Welcome Lee")) {
                        assertFalse(absent, absent in system)
                    }
                    assertFalse(response.tools.any { it.name.contains("memory_save") })
                    assertNull(memoryConversation(story))
                    assertFalse(saveStory(story, bound, "stale", "", ""))
                    startCharacter(profile, "Kai", "", profile.card.greeting)
                    assertEquals(story, state.value.sessions.single().sessionId)
                    val next = ask("forest").system.orEmpty()
                    assertEquals(2, state.value.sessions.size)
                    assertTrue("Welcome Kai" in next && "Treehouse" in next)
                    assertFalse("Red compass" in next || "Lee" in next || "Blue boat" in next)
                    select(normal).join()
                    assertNull(state.value.character)
                    assertFalse(saveStory(story, bound, "late", "", ""))
                    assertNull(state.value.characterPortrait)
                    val ordinary = ask("ordinary")
                    assertTrue(ordinary.tools.any { it.name.contains("memory_save") })
                    assertTrue("Home address" in ordinary.system.orEmpty() && "Personal assistant" in ordinary.system.orEmpty())
                    assertFalse("Guide River" in ordinary.system.orEmpty())
                    await { normal in extracted }
                    assertEquals(listOf(normal), extracted.toList())
                    assertTrue(deleteCharacter(profile))
                    assertTrue(characterLibrary().isEmpty())
                    story
                }
            } finally { f.close() }
            val reopened = fixture(folder, AtomicInteger(), model)
            try {
                with(reopened.owner) {
                    open().join(); select(storyId).join()
                    assertEquals("Red compass", state.value.character?.notes)
                    assertNull(state.value.characterPortrait)
                    assertTrue("Guide River" in ask("Continue").system.orEmpty())
                    val point = requireNotNull(chatForkPoint(state.value, state.value.messages.last()))
                    controls.fork(point).join(); await { !state.value.active }
                    assertNotEquals(storyId, state.value.sessionId)
                    assertEquals("Red compass", state.value.character?.notes)
                    assertTrue("Guide River" in requests.last().system.orEmpty())
                }
            } finally { reopened.close() }
        } finally { folder.deleteRecursively() }
    }

    @Test fun reviewedLessonsFollowTheProjectNotTheFilterOrAStaleSession() = runBlocking<Unit> {
        val root = Files.createTempDirectory("project-lessons").toFile()
        val prompts = java.util.concurrent.CopyOnWriteArrayList<String>()
        val model = object : ModelProvider {
            override fun executionMode(request: ChatRequest) = ModelExecutionMode.GENERATION_ONLY
            override fun chat(request: ChatRequest, auth: Credentials): Flow<ModelEvent> = flow {
                prompts.add(request.system.orEmpty())
                emit(Events.started("reply-${prompts.size}", request.model))
                emit(Events.text(0, "OK")); emit(Events.end(0)); emit(Events.finished(FinishReason.STOP))
            }
        }
        val f = fixture(root, AtomicInteger(), model)
        try {
            with(f.owner) {
                open().join()
                val first = requireNotNull(state.value.sessionId)
                sessions.createGroup("A", setOf(first)).join()
                val initial = requireNotNull(state.value.currentGroup)
                assertTrue(saveProject(initial, "Keep existing", ""))
                val project = requireNotNull(state.value.currentGroup)
                sessions.createGroup("B").join()
                val other = state.value.groups.single { it.id != project.id }
                sessions.selectGroup(SessionGroupFilter.Group(other.id)).join()
                assertFalse(saveLesson(first, other, "Wrong destination"))
                assertTrue(f.store.sessionMetadata.updateProject(project, "Keep latest", ""))
                assertFalse(saveLesson(first, project, "Do not replay"))
                val reviewed = requireNotNull(state.value.currentGroup)
                assertEquals("Keep latest", reviewed.instructions)
                assertTrue(saveLesson(first, reviewed, "Use JDK 21"))
                assertFalse(saveLesson(first, project, "Stale snapshot"))
                val updated = requireNotNull(state.value.currentGroup)
                assertEquals("Keep latest\n\nUse JDK 21", updated.instructions)
                assertFalse(saveLesson(first, updated, "Use JDK 21"))
                newSession().join()
                val second = requireNotNull(state.value.sessionId)
                assertFalse(saveLesson(first, updated, "Stale session"))
                send("Check B").join(); await { !state.value.active }
                assertFalse("Use JDK 21" in prompts.last())
                sessions.assignSessionGroup(setOf(second), project.id).join()
                send("Check A").join(); await { !state.value.active }
                assertTrue(updated.instructions in prompts.last())
                assertEquals(2, prompts.size)
            }
        } finally { f.close(); root.deleteRecursively() }
    }

    @Test fun projectPreferencesFollowMembershipAcrossFiltersMovesAndReopening() = runBlocking {
        val root = Files.createTempDirectory("chat-projects").toFile()
        val systems = java.util.concurrent.CopyOnWriteArrayList<String>()
        val model = object : ModelProvider {
            override fun executionMode(request: ChatRequest) = ModelExecutionMode.GENERATION_ONLY
            override fun chat(request: ChatRequest, auth: Credentials): Flow<ModelEvent> = flow {
                systems.add(request.system.orEmpty())
                emit(Events.started("answer", "model"))
                emit(Events.text(0, "received"))
                emit(Events.end(0))
                emit(Events.finished(FinishReason.STOP))
            }
        }
        suspend fun ChatSessionOwner.checkTurn(expected: String?) {
            val count = systems.size
            sendDirectText(requireNotNull(state.value.sessionId), "Next question").join()
            await { !state.value.active }
            assertEquals(count + 1, systems.size)
            assertEquals(expected == "project-one", "project-one" in systems.last())
            assertEquals(expected == "project-two", "project-two" in systems.last())
            assertFalse("Hidden group name" in systems.last())
        }
        try {
            val f = fixture(root, AtomicInteger(), model)
            val first = try {
                with(f.owner) {
                    open().join()
                    val id = requireNotNull(state.value.sessionId)
                    sessions.createGroup("Hidden group name", setOf(id)).join()
                    val initial = requireNotNull(state.value.currentGroup)
                    val one = initial.id
                    assertTrue(saveProject(initial, " project-one ", ""))
                    assertFalse(saveProject(initial, "stale edit", ""))
                    sessions.createGroup("Another").join()
                    val two = state.value.groups.single { it.id != one }.id
                    assertTrue(saveProject(state.value.groups.single { it.id == two }, "project-two", ""))
                    sessions.selectGroup(SessionGroupFilter.Group(two)).join()
                    assertEquals(one, state.value.currentGroup?.id)
                    checkTurn("project-one")
                    newSession().join()
                    val second = requireNotNull(state.value.sessionId)
                    assertEquals(two, state.value.currentGroup?.id)
                    checkTurn("project-two")
                    sessions.assignSessionGroup(setOf(id, second), one).join()
                    checkTurn("project-one")
                    val count = systems.size
                    withTimeout(10000) { sdkSessions.send(second, "external", emptyList()) }
                    assertEquals(count + 1, systems.size)
                    assertFalse("project-one" in systems.last())
                    id
                }
            } finally { f.close() }
            val reopened = fixture(root, AtomicInteger(), model)
            try {
                with(reopened.owner) {
                    open().join()
                    select(first).join()
                    val project = requireNotNull(state.value.currentGroup)
                    checkTurn("project-one")
                    assertTrue(saveProject(project, "", ""))
                    checkTurn(null)
                    assertTrue(saveProject(requireNotNull(state.value.currentGroup), "project-one", ""))
                    sessions.deleteGroup(project.id).join()
                    assertNull(state.value.currentGroup)
                    assertFalse(saveProject(project, "stale edit", ""))
                    checkTurn(null)
                }
            } finally { reopened.close() }
        } finally { root.deleteRecursively() }
    }

    @Test fun usageReportsSurviveReopenAndStaleSessionReadersCannotCrossSessions() = runBlocking {
        val root = Files.createTempDirectory("chat-insights-reopen").toFile()
        val model = object : ModelProvider {
            override fun executionMode(request: ChatRequest) = ModelExecutionMode.GENERATION_ONLY
            override fun chat(request: ChatRequest, auth: Credentials): Flow<ModelEvent> = flow {
                emit(Events.started("answer", "model"))
                emit(Events.text(0, "review"))
                emit(Events.usage(tokenUsage(100, outputTokens = 8)))
                emit(Events.end(0))
                emit(Events.usage(tokenUsage(100, 40, 20, 12, 3)))
                emit(Events.finished(FinishReason.STOP))
            }
        }
        try {
            val f = fixture(root, AtomicInteger(), model)
            val id = try {
                f.owner.open().join()
                val session = requireNotNull(f.owner.state.value.sessionId)
                f.owner.sendDirectText(session, "report usage").join()
                await { !f.owner.state.value.active }
                assertEquals(112L, f.owner.state.value.usageStats.totalTokens)
                session
            } finally { f.close() }
            val reopened = fixture(root, AtomicInteger(), model)
            try {
                reopened.owner.open().join()
                val stats = reopened.owner.state.value.usageStats
                assertEquals(112L, stats.contextTokens)
                assertEquals(112L, stats.totalTokens)
                assertEquals(40, stats.cacheHitPercent)
                assertEquals(1, reopened.owner.readUsage(id, 2L).items.size)
                assertNull(reopened.owner.readSummary(id))
                reopened.owner.newSession().join()
                assertEquals(0L, reopened.owner.state.value.usageStats.totalTokens)
                assertTrue(runCatching { reopened.owner.readSummary(id) }.isFailure)
                assertTrue(runCatching { reopened.owner.readUsage(id, 2L) }.isFailure)
                reopened.owner.compactContext(id).join()
                assertNull(reopened.owner.state.value.notice)
            } finally { reopened.close() }
        } finally { root.deleteRecursively() }
    }

    @Test fun subagentWorkIsNotAChatAfterRestartOrAPersonalMemorySource() = runBlocking {
        val root = Files.createTempDirectory("delegated-chats").toFile()
        try {
            val f = fixture(root, AtomicInteger(), provider(false))
            val parent: String
            val child: String
            try {
                f.owner.open().join()
                parent = requireNotNull(f.owner.state.value.sessionId)
                f.owner.send("parent question").join()
                await { !f.owner.state.value.active }
                f.store.createHistory("z-existing").close()
                f.owner.select("z-existing").join()
                f.owner.select(parent).join()
                child = f.store.createDelegatedHistory(parent).use {
                    it.append(0, listOf(message(Role.USER, textPart("private scene"))))
                    it.sessionId
                }
            } finally { f.close() }
            val reopened = fixture(root, AtomicInteger(), provider(false))
            try {
                reopened.owner.open().join()
                assertEquals(parent, reopened.owner.state.value.sessionId)
                assertEquals(listOf(parent, "z-existing"), reopened.owner.state.value.sessions.map { it.sessionId })
                assertNull(reopened.owner.memoryConversation(child))
                reopened.owner.sessions.search("private scene").join()
                assertTrue(reopened.owner.state.value.sessions.isEmpty())
                reopened.owner.select(child).join()
                assertEquals(parent, reopened.owner.state.value.sessionId)
                reopened.owner.deleteCurrentSession(parent).join()
                assertTrue(reopened.store.isSessionDeleted(child))
                assertEquals("z-existing", reopened.store.sessionMetadata.selectedChat())
            } finally { reopened.close() }
        } finally { root.deleteRecursively() }
    }

    @Test fun subagentReportReadsAnOversizedPartialFailureOnlyFromTheSameChat() = runBlocking {
        val root = Files.createTempDirectory("chat-subagent-archive").toFile()
        val answer = "archived answer".repeat(3500)
        val delegate = object : Tool {
            override val id = "subagent_run"
            override val spec = ToolSpec(id, "Test batch", schema, risk = ToolRisk.READ, timeoutMs = 5_000)
            override suspend fun call(args: JsonObject, env: ToolEnv) = ToolResult(
                structured = Json.parseToJsonElement("""{"results":[
                    {"output":"$answer","steps":3,"status":"COMPLETED","activity":{"model":"m","tokens":107,"toolCalls":2}},
                    {"output":"","steps":1,"status":"FAILED","reason":"unavailable"}]}"""),
                isError = true, effect = ToolEffect.NONE)
        }
        val f = fixture(root, AtomicInteger(), provider(false), webTools = listOf(delegate),
            policy = ApprovalPolicy(mode = { ApprovalMode.FULL_AUTO }))
        try {
            f.owner.open().join()
            val session = requireNotNull(f.owner.state.value.sessionId)
            val run = "parent"
            val def = f.host.catalog.freeze(run).values.single { it.toolKey == "host/subagent_run" }
            val calls = ModelEventReducer("recorded", "request").apply {
                listOf(Events.started("response", "model"), Events.toolStart(0, "wire", def.modelName),
                    Events.toolDelta(0, "{}"), Events.end(0), Events.finished(FinishReason.TOOL_CALLS)).forEach(::accept)
            }
            val response = requireNotNull(f.host.executeStep(calls, "chain", session, run, "step"))
            val id = (response.parts.single() as ContentPart.ToolResult).callId
            val record = requireNotNull(f.host.ledger.get(id))
            assertTrue(requireNotNull(record.result?.output).raw.sizeBytes > 32768)
            assertTrue(subagentHistory(session, record, null).isEmpty())
            val rows = subagentHistory(session, record, f.owner::readSubagentResult)
            assertEquals(2, rows.size)
            assertEquals(answer, rows.first().output)
            assertEquals(107L, rows.first().tokens)
            assertEquals(2, rows.first().tools)
            assertTrue(rows.last().problem)
            assertNull(rows.last().tokens)
            assertEquals("unavailable", rows.last().reason)
            assertNull(f.owner.readWebResult(session, id))
            f.owner.newSession().join()
            assertNull(f.owner.readSubagentResult(session, id))
            assertNull(f.owner.readSubagentResult(requireNotNull(f.owner.state.value.sessionId), id))
        } finally { f.close(); root.deleteRecursively() }
    }

    @Test fun sourcesReadTruncatedHostFetchFromTheOriginalLedgerOnly() = runBlocking {
        val root = Files.createTempDirectory("chat-web-archive").toFile()
        val web = object : Tool {
            override val id = "web_fetch"
            override val spec = ToolSpec(id, "Fetch test page", schema, risk = ToolRisk.READ, timeoutMs = 5_000)
            override suspend fun call(args: JsonObject, env: ToolEnv) = ToolResult(
                structured = kotlinx.serialization.json.buildJsonObject {
                    put("url", kotlinx.serialization.json.JsonPrimitive("https://example.org/archive"))
                    put("title", kotlinx.serialization.json.JsonPrimitive("Archived title"))
                    put("text", kotlinx.serialization.json.JsonPrimitive("page content".repeat(8000)))
                }, effect = ToolEffect.NONE)
        }
        val f = fixture(root, AtomicInteger(), provider(false), webTools = listOf(web),
            policy = ApprovalPolicy(mode = { ApprovalMode.FULL_AUTO }))
        try {
            f.owner.open().join()
            val session = requireNotNull(f.owner.state.value.sessionId)
            val run = "web-run"
            val def = f.host.catalog.freeze(run).values.single { it.toolKey == "host/web_fetch" }
            val calls = ModelEventReducer("recorded", "request").apply {
                listOf(Events.started("response", "model"), Events.toolStart(0, "wire", def.modelName),
                    Events.toolDelta(0, "{}"), Events.end(0), Events.finished(FinishReason.TOOL_CALLS)).forEach(::accept)
            }
            val response = requireNotNull(f.host.executeStep(calls, "chain", session, run, "step"))
            val id = (response.parts.single() as ContentPart.ToolResult).callId
            val record = requireNotNull(f.host.ledger.get(id))
            assertTrue(requireNotNull(record.result?.output).raw.sizeBytes > 32768)
            assertEquals("Archived title", requireNotNull(f.owner.readWebResult(session, id))["title"]?.let {
                (it as kotlinx.serialization.json.JsonPrimitive).content
            })
            assertEquals("Archived title", webReplySources(session, listOf(record), null).single().title)
            val source = webReplySources(session, listOf(record), f.owner::readWebResult).single()
            assertEquals("Archived title", source.title)
            assertEquals("https://example.org/archive", source.url)
            f.owner.newSession().join()
            assertNull(f.owner.readWebResult(session, id))
            assertNull(f.owner.readWebResult(requireNotNull(f.owner.state.value.sessionId), id))
        } finally { f.close(); root.deleteRecursively() }
    }

    @Test fun staleSupplementCannotInterruptAnotherExecutionInTheSameSession() = runBlocking {
        val root = Files.createTempDirectory("chat-stale-supplement").toFile()
        val release = CompletableDeferred<Unit>()
        val model = provider(false, release)
        val f = fixture(root, AtomicInteger(), model)
        try {
            val owner = f.owner
            owner.open().join()
            owner.send("running").join()
            await { owner.state.value.draft == "hello" }
            val current = owner.state.value
            val execution = requireNotNull(current.executionId)
            assertTrue(current.acceptsTaskSupplement(execution))
            owner.controls.enqueue(requireNotNull(current.sessionId), "old draft", emptyList(), emptyList(), null,
                interrupt = true, expectedExecution = "previous-$execution").join()
            assertEquals(execution, owner.state.value.executionId)
            assertTrue(owner.state.value.active)
            assertNull(owner.state.value.queued)
            release.complete(Unit)
            await { !owner.state.value.active }
            assertEquals(1, model.requests)
            assertEquals(1L, owner.state.value.acceptedMessages)
            assertTrue(f.failures.toString(), f.failures.isEmpty())
        } finally { release.complete(Unit); f.close(); root.deleteRecursively() }
    }

    @Test fun steerAtToolBoundaryKeepsTheRunAndDequeuesOnlyTheSupplement() = runBlocking {
        val root = Files.createTempDirectory("chat-boundary-steer").toFile()
        val entered = CompletableDeferred<String>()
        val release = CompletableDeferred<Unit>()
        val reply = CompletableDeferred<Unit>()
        val count = AtomicInteger()
        val controlled = object : Tool {
            override val id = "read"
            override val spec = ToolSpec(id, "controlled", schema, risk = ToolRisk.READ, timeoutMs = 30_000)
            override suspend fun call(args: JsonObject, env: ToolEnv): ToolResult {
                count.incrementAndGet()
                entered.complete(env.callId)
                release.await()
                return ToolResult("done", effect = ToolEffect.NONE)
            }
        }
        val model = provider(streaming = reply)
        val f = fixture(root, count, model, controlled)
        val owner = f.owner
        try {
            owner.open().join()
            owner.send("first").join()
            val call = withTimeout(10_000) { entered.await() }
            val session = requireNotNull(owner.state.value.sessionId)
            val execution = requireNotNull(owner.state.value.executionId)
            val draft = owner.composerDrafts[session]
            draft.edit("after")
            assertTrue(owner.transferDraft(owner.state.value, draft))
            draft.edit("clarify")
            assertTrue(owner.transferDraft(owner.state.value, draft, interrupt = true))
            assertEquals(listOf("clarify", "after"), f.store.composerDrafts.followUps(session).map { it.text })
            val whileToolRunning = owner.state.value
            draft.edit("keep draft")
            owner.composerDrafts.checkpoint()
            release.complete(Unit)
            await("second model request") { owner.state.value.draft == "hello" && model.requests == 2 }
            assertEquals(Status.SUCCEEDED, f.host.ledger.get(call)!!.state)
            assertEquals(execution, owner.state.value.executionId)
            assertEquals(listOf(Role.USER, Role.ASSISTANT, Role.TOOL, Role.USER), model.inputs[1].map { it.role })
            assertEquals("clarify", messageCopyText(model.inputs[1].last()))
            assertEquals(listOf("after"), f.store.composerDrafts.followUps(session).map { it.text })
            // The first supplement crossed a tool boundary while the next draft was saving.
            // The execution has not changed, so the second correction is still addressed to it.
            assertTrue(owner.transferDraft(whileToolRunning, draft, interrupt = true))
            val extra = requireNotNull(owner.state.value.queued)
            assertTrue(extra.steering)
            assertEquals("keep draft", extra.text)
            assertTrue(owner.transferDraft(owner.state.value, draft, recall = extra.entry))
            reply.complete(Unit)
            await { !owner.state.value.active && model.requests == 3 && owner.state.value.queued == null }
            assertEquals(1, count.get())
            assertEquals(listOf("first", "clarify", "after"), owner.state.value.messages.filter { it.role == Role.USER }.map(::messageCopyText))
            assertEquals(3L, owner.state.value.acceptedMessages)
            assertEquals("keep draft", f.store.composerDrafts.read(session).text)
            validateHistory(owner.state.value.messages)
            assertTrue(f.failures.toString(), f.failures.isEmpty())
        } finally { release.complete(Unit); reply.complete(Unit); f.close(); root.deleteRecursively() }
    }

    @Test fun lateFollowUpFromJustCompletedExecutionDispatchesExactlyOnce() = runBlocking {
        for (steer in listOf(false, true)) {
            val root = Files.createTempDirectory("chat-late-followup").toFile()
            val release = CompletableDeferred<Unit>()
            val model = provider(false, release)
            val f = fixture(root, AtomicInteger(), model)
            val owner = f.owner
            try {
                owner.open().join()
                owner.send("first").join()
                await { owner.state.value.draft == "hello" }
                val initial = owner.state.value
                val session = requireNotNull(initial.sessionId)
                val draft = owner.composerDrafts[session]
                draft.edit("second")
                release.complete(Unit)
                await { !owner.state.value.active }
                assertTrue(owner.transferDraft(initial, draft, interrupt = steer))
                await { !owner.state.value.active && owner.state.value.queued == null }
                assertEquals(2, model.requests)
                assertTrue(f.store.composerDrafts.followUps(session).isEmpty())
                draft.edit("third")
                assertFalse(owner.transferDraft(initial, draft, interrupt = steer))
                assertEquals("third", draft.input)
                assertEquals(2, model.requests)
                assertTrue(f.failures.toString(), f.failures.isEmpty())
            } finally { release.complete(Unit); f.close(); root.deleteRecursively() }
        }
    }

    @Test fun repeatedSteeringStaysFifoBeforeOrdinaryMessagesAndPreservesDraft() = runBlocking {
        val root = Files.createTempDirectory("chat-steer-fifo").toFile()
        val release = CompletableDeferred<Unit>()
        val model = provider(false, release)
        val f = fixture(root, AtomicInteger(), model)
        val owner = f.owner
        try {
            owner.open().join()
            owner.send("first").join()
            await { owner.state.value.draft == "hello" }
            val session = requireNotNull(owner.state.value.sessionId)
            val execution = requireNotNull(owner.state.value.executionId)
            val draft = owner.composerDrafts[session]
            for (text in listOf("later", "a", "b")) {
                draft.edit(text)
                assertTrue(owner.transferDraft(owner.state.value, draft, interrupt = text != "later"))
            }
            draft.edit("unrelated")
            owner.composerDrafts.checkpoint()
            owner.controls.enqueue(session, "c", emptyList(), emptyList(), null, true, execution).join()
            assertEquals(listOf("a", "b", "c", "later"), owner.state.value.pendingMessages().map { it.text })
            assertEquals(owner.state.value.pendingMessages(), f.store.composerDrafts.followUps(session))
            assertEquals(execution, owner.state.value.executionId)
            release.complete(Unit)
            await { model.requests == 5 && !owner.state.value.active && owner.state.value.queued == null }
            assertEquals(listOf("first", "a", "b", "c", "later"),
                owner.state.value.messages.filter { it.role == Role.USER }.map(::messageCopyText))
            assertEquals("unrelated", f.store.composerDrafts.read(session).text)
            assertTrue(f.failures.toString(), f.failures.isEmpty())
        } finally { release.complete(Unit); f.close(); root.deleteRecursively() }
    }

    @Test fun steeringAnAttachmentDoesNotStopOrResumeThePausedTail() = runBlocking {
        val root = Files.createTempDirectory("chat-steer-attachment").toFile()
        val release = CompletableDeferred<Unit>()
        val model = provider(false, release)
        val f = fixture(root, AtomicInteger(), model)
        val owner = f.owner
        try {
            owner.open().join()
            owner.send("first").join()
            await { owner.state.value.draft == "hello" }
            val session = requireNotNull(owner.state.value.sessionId)
            val execution = requireNotNull(owner.state.value.executionId)
            val draft = owner.composerDrafts[session]
            draft.edit("paused")
            assertTrue(owner.transferDraft(owner.state.value, draft))
            owner.controls.pause(session, requireNotNull(owner.state.value.queued).id).join()
            draft.edit("attachment")
            draft.documents = listOf(ComposerDocument("d", "note.txt", "text/plain", 4, "body"))
            assertTrue(owner.transferDraft(owner.state.value, draft, interrupt = true))
            val head = requireNotNull(owner.state.value.queued)
            assertTrue(head.priority)
            assertFalse(head.steering)
            assertEquals(execution, owner.state.value.executionId)
            release.complete(Unit)
            await { model.requests == 2 && !owner.state.value.active && owner.state.value.queued?.held == true }
            assertEquals("paused", f.store.composerDrafts.followUps(session).single().text)
            val content = model.inputs[1].last().parts.single() as ContentPart.Text
            assertEquals("note.txt", documentMessagePresentation(content.text).documents.single().name)
            assertTrue(f.failures.toString(), f.failures.isEmpty())
        } finally { release.complete(Unit); f.close(); root.deleteRecursively() }
    }

    @Test fun steeringDuringApprovalCannotRejectOrBypassIt() = runBlocking {
        val root = Files.createTempDirectory("chat-steer-permission").toFile()
        val count = AtomicInteger()
        val model = provider()
        val f = fixture(root, count, model)
        val owner = f.owner
        try {
            owner.open().join()
            owner.send("first").join()
            await { owner.state.value.records.values.any { it.pending != null } }
            val state = owner.state.value
            val call = state.records.values.single()
            val draft = owner.composerDrafts[requireNotNull(state.sessionId)]
            draft.edit("review me")
            assertTrue(owner.transferDraft(state, draft, interrupt = true))
            assertTrue(requireNotNull(owner.state.value.queued).held)
            assertEquals(call.pending, f.host.ledger.get(call.callId)!!.pending)
            assertEquals(0, count.get())
            owner.decide(call.callId, call.pending!!.id, Decision.ALLOW_ONCE).join()
            await { !owner.state.value.active }
            assertEquals(1, count.get())
            assertEquals(1L, owner.state.value.acceptedMessages)
            assertEquals("review me", requireNotNull(owner.state.value.queued).text)
            assertTrue(f.failures.toString(), f.failures.isEmpty())
        } finally { f.close(); root.deleteRecursively() }
    }

    @Test fun multipleSupplementsRespectThePausedTailEvenWhenTheFirstStartsANewRun() = runBlocking {
        val root = Files.createTempDirectory("chat-steer-paused-tail").toFile()
        val first = CompletableDeferred<Unit>()
        val second = CompletableDeferred<Unit>()
        val count = AtomicInteger()
        val model = object : ModelProvider {
            override fun executionMode(request: ChatRequest) = ModelExecutionMode.GENERATION_ONLY
            override fun chat(request: ChatRequest, auth: Credentials): Flow<ModelEvent> = flow {
                val n = count.incrementAndGet()
                emit(Events.started("reply-$n", "model"))
                emit(Events.text(0, "answer-$n"))
                if (n == 1) first.await() else second.await()
                emit(Events.end(0))
                emit(Events.finished(FinishReason.STOP))
            }
        }
        val f = fixture(root, AtomicInteger(), model)
        val owner = f.owner
        try {
            owner.open().join()
            owner.send("start").join()
            await { owner.state.value.draft == "answer-1" }
            val sid = requireNotNull(owner.state.value.sessionId)
            val draft = owner.composerDrafts[sid]
            draft.edit("paused")
            assertTrue(owner.transferDraft(owner.state.value, draft))
            owner.controls.pause(sid, requireNotNull(owner.state.value.queued).id).join()
            for (text in listOf("a", "b")) {
                draft.edit(text)
                assertTrue(owner.transferDraft(owner.state.value, draft, interrupt = true))
            }
            first.complete(Unit)
            await { owner.state.value.draft == "answer-2" }
            val next = requireNotNull(owner.state.value.queued)
            assertEquals("b", next.text)
            assertFalse(next.held)
            assertFalse("Old supplements must not enter a new run", next.steering)
            second.complete(Unit)
            await { count.get() == 3 && !owner.state.value.active }
            assertEquals(listOf("start", "a", "b"), owner.state.value.messages.filter { it.role == Role.USER }.map(::messageCopyText))
            assertTrue(requireNotNull(owner.state.value.queued).held)
            assertEquals("paused", f.store.composerDrafts.followUps(sid).single().text)
            assertTrue(f.failures.toString(), f.failures.isEmpty())
        } finally { first.complete(Unit); second.complete(Unit); f.close(); root.deleteRecursively() }
    }

    @Test fun queuedHeadCanAdvanceDuringDraftSaveButUnrelatedSendsCannotTakeItsPlace() = runBlocking {
        val root = Files.createTempDirectory("chat-queue-advancing").toFile()
        val first = CompletableDeferred<Unit>()
        val second = CompletableDeferred<Unit>()
        val count = AtomicInteger()
        val model = object : ModelProvider {
            override fun executionMode(request: ChatRequest) = ModelExecutionMode.GENERATION_ONLY
            override fun chat(request: ChatRequest, auth: Credentials): Flow<ModelEvent> = flow {
                val index = count.incrementAndGet()
                emit(Events.started("reply-$index", "model"))
                emit(Events.text(0, "answer-$index"))
                if (index == 1) first.await() else second.await()
                emit(Events.end(0))
                emit(Events.finished(FinishReason.STOP))
            }
        }
        val f = fixture(root, AtomicInteger(), model)
        val owner = f.owner
        try {
            owner.open().join()
            owner.send("first").join()
            await { owner.state.value.draft == "answer-1" }
            val draft = owner.composerDrafts[requireNotNull(owner.state.value.sessionId)]
            draft.edit("second")
            assertTrue(owner.transferDraft(owner.state.value, draft))
            val snapshot = owner.state.value
            draft.edit("third")
            first.complete(Unit)
            await { owner.state.value.draft == "answer-2" && owner.state.value.queued == null }
            // A delayed steer cannot inject into the successor. An ordinary append can
            // follow the exact accepted receipt the user saw in front of their draft.
            assertFalse(owner.transferDraft(snapshot, draft, interrupt = true))
            assertEquals("third", draft.input)
            assertEquals(R.string.queue_steer_changed, draft.error)
            assertTrue(owner.transferDraft(snapshot, draft))
            second.complete(Unit)
            await { !owner.state.value.active && count.get() == 3 }
            assertEquals(listOf("first", "second", "third"),
                owner.state.value.messages.filter { it.role == Role.USER }.map(::messageCopyText))
            assertTrue(f.failures.toString(), f.failures.isEmpty())
        } finally { first.complete(Unit); second.complete(Unit); f.close(); root.deleteRecursively() }
    }

    @Test fun userStopPausesManagedQueueAndLateSteerCannotRestartIt() = runBlocking {
        val root = Files.createTempDirectory("chat-queue-stop").toFile()
        val release = CompletableDeferred<Unit>()
        val model = provider(false, release)
        val f = fixture(root, AtomicInteger(), model)
        try {
            val owner = f.owner
            owner.open().join()
            owner.send("running").join()
            await { owner.state.value.draft == "hello" }
            val session = requireNotNull(owner.state.value.sessionId)
            val execution = requireNotNull(owner.state.value.executionId)
            val draft = owner.composerDrafts[session]
            for (text in listOf("one", "two")) {
                draft.edit(text)
                assertTrue(owner.transferDraft(owner.state.value, draft))
            }
            val pending = owner.state.value.pendingMessages()
            owner.stop(expectedExecutionId = execution).join()
            await { !owner.state.value.active && owner.state.value.queued?.held == true }
            owner.controls.steer(session, pending.first().id, execution).join()
            assertEquals(1, model.requests)
            assertEquals(pending, f.store.composerDrafts.followUps(session))
            assertTrue(owner.state.value.queued!!.held)
            assertTrue(f.failures.toString(), f.failures.isEmpty())
        } finally { release.complete(Unit); f.close(); root.deleteRecursively() }
    }

    @Test fun pauseDuringDraftSaveAllowsOnlyAnAppendToTheUnchangedHeldList() = runBlocking {
        val root = Files.createTempDirectory("chat-queue-hold-append").toFile()
        val release = CompletableDeferred<Unit>()
        val model = provider(false, release)
        val f = fixture(root, AtomicInteger(), model)
        try {
            val owner = f.owner
            owner.open().join()
            owner.send("first").join()
            await { owner.state.value.draft == "hello" }
            val session = requireNotNull(owner.state.value.sessionId)
            val draft = owner.composerDrafts[session]
            draft.edit("second")
            assertTrue(owner.transferDraft(owner.state.value, draft))
            val beforePause = owner.state.value
            val first = requireNotNull(beforePause.queued)
            draft.edit("third")
            owner.controls.pause(session, first.id).join()
            assertFalse(owner.transferDraft(beforePause, draft, interrupt = true))
            assertEquals("third", draft.input)
            assertEquals(R.string.queue_steer_changed, draft.error)
            assertTrue(owner.transferDraft(beforePause, draft))
            assertEquals("", draft.input)
            assertNull(draft.error)
            assertEquals(listOf("second", "third"), f.store.composerDrafts.followUps(session).map { it.text })
            assertTrue(requireNotNull(owner.state.value.queued).held)
            draft.edit("fourth")
            assertFalse(owner.transferDraft(beforePause, draft))
            assertEquals("fourth", draft.input)
            assertEquals(R.string.queue_conflict, draft.error)
            release.complete(Unit)
            await { !owner.state.value.active }
            assertEquals(1, model.requests)
            assertTrue(requireNotNull(owner.state.value.queued).held)
            assertEquals(listOf("second", "third"), f.store.composerDrafts.followUps(session).map { it.text })
            assertTrue(f.failures.toString(), f.failures.isEmpty())
        } finally { release.complete(Unit); f.close(); root.deleteRecursively() }
    }

    @Test fun pausedQueueAcceptsALateAppendAfterTheSameTurnFinishesWithoutRestarting() = runBlocking {
        val root = Files.createTempDirectory("chat-queue-late-pause").toFile()
        val release = CompletableDeferred<Unit>()
        val model = provider(false, release)
        val f = fixture(root, AtomicInteger(), model)
        try {
            val owner = f.owner
            owner.open().join()
            owner.send("first").join()
            await { owner.state.value.draft == "hello" }
            val session = requireNotNull(owner.state.value.sessionId)
            val draft = owner.composerDrafts[session]
            draft.edit("second")
            assertTrue(owner.transferDraft(owner.state.value, draft))
            val before = owner.state.value
            draft.edit("third")
            owner.controls.pause(session, requireNotNull(before.queued).id).join()
            release.complete(Unit)
            await { !owner.state.value.active && owner.state.value.completedSpeechExecution == before.executionId }
            val paused = requireNotNull(owner.state.value.queued)
            assertTrue(paused.held)
            assertFalse(owner.transferDraft(before, draft, interrupt = true))
            assertEquals("third", draft.input)
            assertEquals(R.string.queue_steer_changed, draft.error)
            assertTrue(owner.transferDraft(before, draft))
            assertNull(draft.error)
            assertEquals("", draft.input)
            assertEquals(paused, owner.state.value.queued)
            assertEquals(listOf("second", "third"), f.store.composerDrafts.followUps(session).map { it.text })
            assertEquals(1, model.requests)
            assertFalse(owner.state.value.active)
            assertTrue(f.failures.toString(), f.failures.isEmpty())
        } finally { release.complete(Unit); f.close(); root.deleteRecursively() }
    }

    @Test fun queueTransfersEachDraftAndResumesInOrderWithoutConsumingTheNextEdit() = runBlocking {
        val root = Files.createTempDirectory("chat-managed-queue").toFile()
        val release = CompletableDeferred<Unit>()
        val model = provider(false, release)
        val f = fixture(root, AtomicInteger(), model)
        try {
            val owner = f.owner
            owner.open().join()
            owner.send("first").join()
            await { owner.state.value.draft == "hello" }
            val initial = owner.state.value
            val session = requireNotNull(initial.sessionId)
            val draft = owner.composerDrafts[session]
            draft.edit("second")
            draft.documents = listOf(ComposerDocument("d", "note.txt", "text/plain", 4, "body"))
            draft.edit("long ".repeat(6_401))
            assertFalse(owner.transferDraft(initial, draft))
            assertFalse(owner.transferDraft(initial, draft, interrupt = true))
            assertNull(owner.state.value.queued)
            assertEquals("second", draft.input)
            assertEquals("d", draft.documents.single().id)
            draft.dismissReview(requireNotNull(draft.review))
            assertTrue(owner.transferDraft(initial, draft))
            assertEquals("", draft.input)
            assertTrue(draft.documents.isEmpty())
            val first = requireNotNull(owner.state.value.queued)
            assertEquals(1, first.attachmentCount)
            draft.edit("third")
            assertFalse(owner.transferDraft(initial, draft))
            assertEquals("third", draft.input)
            assertTrue(owner.transferDraft(owner.state.value, draft))
            val beforePause = owner.state.value.pendingMessages()
            assertEquals(listOf(1, 0), beforePause.map { it.attachments })
            owner.controls.pause(session, first.id).join()
            draft.edit("not yet")
            owner.composerDrafts.checkpoint()
            release.complete(Unit)
            await { !owner.state.value.active && owner.state.value.queued?.held == true }
            assertEquals(1, model.requests)
            owner.controls.sendHeld(session, first.id, beforePause.reversed()).join()
            assertEquals(1, model.requests)
            owner.controls.sendHeld(session, first.id, beforePause).join()
            await { !owner.state.value.active && model.requests == 3 && owner.state.value.queued == null }
            val messages = owner.state.value.messages.filter { it.role == Role.USER }
            assertEquals(listOf("first", "second", "third"), messages.map(::messageCopyText))
            val files = messages.map { documentMessagePresentation((it.parts.single() as ContentPart.Text).text).documents }
            assertEquals("note.txt", files[1].single().name)
            assertTrue(files[2].isEmpty())
            assertEquals("not yet", f.store.composerDrafts.read(session).text)
            assertTrue(f.store.composerDrafts.followUps(session).isEmpty())
            assertTrue(f.failures.toString(), f.failures.isEmpty())
        } finally { release.complete(Unit); f.close(); root.deleteRecursively() }
    }

    @Test fun reopenPreservesTheFirstAttachmentOnlyMessageAndRecallMergesItWithFreshText() = runBlocking {
        val root = Files.createTempDirectory("chat-restart-queue").toFile()
        val model = provider(false)
        val f = fixture(root, AtomicInteger(), model)
        val expected = try {
            f.owner.open().join()
            val draft = f.owner.composerDrafts[f.owner.state.value.sessionId]
            draft.images = listOf(PendingUserImage("photo", "image/png", byteArrayOf(1, 2, 3)))
            assertTrue(f.owner.transferDraft(f.owner.state.value, draft))
            draft.edit("second")
            assertTrue(f.owner.transferDraft(f.owner.state.value, draft))
            draft.edit("keep")
            f.owner.composerDrafts.checkpoint()
            f.owner.state.value.pendingMessages()
        } finally { f.close() }
        val next = fixture(root, AtomicInteger(), model)
        try {
            next.owner.open().join()
            val current = next.owner.state.value
            val draft = next.owner.composerDrafts[current.sessionId]
            assertEquals(expected, current.pendingMessages())
            assertTrue(requireNotNull(current.queued).held)
            assertTrue(next.owner.transferDraft(current, draft, expected.first()))
            assertEquals("keep", draft.input)
            assertArrayEquals(byteArrayOf(1, 2, 3), draft.images.single().bytes)
            assertEquals(expected.drop(1), next.owner.state.value.pendingMessages())
            assertFalse(next.owner.transferDraft(current, draft, expected.first()))
            assertEquals(1, draft.images.size)
            assertTrue(next.owner.transferDraft(next.owner.state.value, draft, expected.last()))
            assertEquals("keep\nsecond", draft.input)
            assertNull(next.owner.state.value.queued)
            assertEquals(0, model.requests)
            assertTrue(next.failures.toString(), next.failures.isEmpty())
        } finally { next.close(); root.deleteRecursively() }
    }

    @Test fun queuedTextsFollowTheEditedOrderAcrossSessionsAndConsumeOnlyTheirReceipts() = runBlocking {
        val root = Files.createTempDirectory("chat-queue-order").toFile()
        val release = CompletableDeferred<Unit>()
        val model = provider(false, release)
        val f = fixture(root, AtomicInteger(), model)
        try {
            val owner = f.owner
            owner.open().join(); owner.send("first").join()
            await { owner.state.value.draft == "hello" }
            val id = requireNotNull(owner.state.value.sessionId)
            val drafts = owner.composerDrafts
            drafts[id].edit("second")
            drafts[id].documents = listOf(ComposerDocument("doc", "note.txt", "text/plain", 4, "note"))
            drafts.checkpoint()
            owner.controls.enqueue(id, "second", emptyList(), drafts[id].documents, drafts.receipt(id), false).join()
            val head = requireNotNull(owner.state.value.queued).id
            val original = listOf(ComposerFollowUp("f4", "fourth"), ComposerFollowUp("f3", "third draft"), ComposerFollowUp("f5", "removed"))
            val initial = QueueRevision(id, head, emptyList(), original)
            owner.controls.revise(initial).join()
            val revised = listOf(original[1].copy(text = "third"), original[0])
            owner.controls.revise(QueueRevision(id, head, original, revised)).join()
            var accepted = true
            owner.controls.revise(initial) { accepted = it }.join()
            assertFalse(accepted)
            assertEquals(revised, owner.state.value.followUps)
            assertEquals(revised, f.store.composerDrafts.followUps(id))
            owner.newSession().join()
            val other = requireNotNull(owner.state.value.sessionId)
            assertNull(owner.state.value.queued)
            assertTrue(owner.state.value.followUps.isEmpty())
            owner.controls.revise(QueueRevision(id, head, revised, emptyList())) { accepted = it }.join()
            assertFalse(accepted)
            release.complete(Unit)
            await { model.requests == 4 && id !in owner.state.value.activeSessionIds && !owner.controls.hasQueued(id) }
            assertEquals(other, owner.state.value.sessionId)
            assertTrue(owner.state.value.messages.isEmpty())
            owner.select(id).join()
            assertEquals(listOf("first", "second", "third", "fourth"),
                owner.state.value.messages.filter { it.role == Role.USER }.map(::messageCopyText))
            assertTrue(f.store.composerDrafts.read(id).documents.isEmpty())
            assertTrue(f.store.composerDrafts.followUps(id).isEmpty())
            assertFalse(f.store.composerDrafts.replaceFollowUps(id, emptyList(), revised))
            assertTrue(f.failures.toString(), f.failures.isEmpty())
        } finally { release.complete(Unit); f.close(); root.deleteRecursively() }
    }

    @Test fun reopenedFollowUpsWaitForExplicitSendAndPreserveAnUnrelatedDraft() = runBlocking {
        val root = Files.createTempDirectory("chat-queue-reopen").toFile()
        val rows = listOf(ComposerFollowUp("a", "queued one"), ComposerFollowUp("b", "queued two"))
        val initial = fixture(root, AtomicInteger(), provider(false))
        val session = try {
            initial.owner.open().join()
            val id = requireNotNull(initial.owner.state.value.sessionId)
            initial.owner.composerDrafts[id].edit("unfinished")
            initial.owner.composerDrafts.checkpoint()
            assertTrue(initial.store.composerDrafts.replaceFollowUps(id, emptyList(), rows))
            id
        } finally { initial.close() }
        try {
            val model = provider(false)
            val f = fixture(root, AtomicInteger(), model)
            try {
                f.owner.open().join()
                assertEquals(rows, f.owner.state.value.pendingMessages())
                assertTrue(requireNotNull(f.owner.state.value.queued).held)
                assertEquals(0, model.requests)
                f.owner.controls.sendHeld(session, "a").join()
                await { !f.owner.state.value.active && f.owner.state.value.queued?.id == "b" }
                assertTrue(requireNotNull(f.owner.state.value.queued).held)
                assertEquals(rows.drop(1), f.store.composerDrafts.followUps(session))
                assertEquals("unfinished", f.store.composerDrafts.read(session).text)
                f.owner.controls.sendHeld(session, "a").join()
                assertEquals(1, model.requests)
                assertTrue(f.failures.toString(), f.failures.isEmpty())
            } finally { f.close() }
            val reopened = fixture(root, AtomicInteger(), model)
            try {
                reopened.owner.open().join()
                assertEquals(rows.drop(1), reopened.owner.state.value.pendingMessages())
                reopened.owner.controls.cancel(session, "b").join()
                assertNull(reopened.owner.state.value.queued)
                assertTrue(reopened.store.composerDrafts.followUps(session).isEmpty())
                assertEquals("unfinished", reopened.owner.composerDrafts[session].input)
                assertEquals(1, model.requests)
            } finally { reopened.close() }
        } finally { root.deleteRecursively() }
    }

    @Test fun queuedDraftSendsOnlyAfterCompletionAndConsumesAttachmentsOnce() = runBlocking {
        val root = Files.createTempDirectory("chat-queue").toFile()
        val release = CompletableDeferred<Unit>()
        val model = provider(false, release)
        val f = fixture(root, AtomicInteger(), model)
        try {
            f.owner.open().join(); f.owner.send("first").join()
            await { f.owner.state.value.draft == "hello" }
            val id = requireNotNull(f.owner.state.value.sessionId)
            val drafts = f.owner.composerDrafts
            drafts[id].edit("second")
            drafts[id].documents = listOf(ComposerDocument("queued-doc", "queue.txt", "text/plain", 5, "hello"))
            drafts.checkpoint()
            f.owner.controls.enqueue(id, "second", emptyList(), drafts[id].documents, drafts.receipt(id), false).join()
            assertEquals(1, model.requests)
            assertEquals(1L, f.owner.state.value.acceptedMessages)
            assertEquals("second", f.store.composerDrafts.read(id).text)
            release.complete(Unit)
            await { f.owner.state.value.acceptedMessages == 2L && !f.owner.state.value.active }
            assertEquals(2, model.requests); assertNull(f.owner.state.value.queued)
            assertTrue(f.store.composerDrafts.read(id).documents.isEmpty())
            assertEquals(listOf("first", "second"), f.owner.state.value.messages.filter { it.role == Role.USER }.map(::messageCopyText))
            assertTrue(f.failures.toString(), f.failures.isEmpty())
        } finally { release.complete(Unit); f.close(); root.deleteRecursively() }
    }

    @Test fun cancellingQueueKeepsEditableDraftAndNeverSendsIt() = runBlocking {
        val root = Files.createTempDirectory("chat-queue-cancel").toFile()
        val release = CompletableDeferred<Unit>()
        val f = fixture(root, AtomicInteger(), provider(false, release))
        try {
            f.owner.open().join(); f.owner.send("first").join()
            val id = requireNotNull(f.owner.state.value.sessionId)
            val drafts = f.owner.composerDrafts; drafts[id].edit("keep this"); drafts.checkpoint()
            f.owner.controls.enqueue(id, "keep this", emptyList(), emptyList(), drafts.receipt(id), false).join()
            val queued = requireNotNull(f.owner.state.value.queued)
            f.owner.controls.cancel(id, "stale").join(); assertNotNull(f.owner.state.value.queued)
            f.owner.controls.cancel(id, queued.id).join()
            release.complete(Unit); await { !f.owner.state.value.active }
            assertNull(f.owner.state.value.queued); assertEquals(1L, f.owner.state.value.acceptedMessages)
            assertEquals("keep this", f.store.composerDrafts.read(id).text)
        } finally { release.complete(Unit); f.close(); root.deleteRecursively() }
    }

    @Test fun queuedMessageWaitsForExplicitDecisionAfterApproval() = runBlocking {
        val root = Files.createTempDirectory("chat-queue-approval").toFile()
        val f = fixture(root, AtomicInteger(), provider())
        try {
            f.owner.open().join(); f.owner.send("tool").join()
            await { f.owner.state.value.records.values.any { it.pending != null } }
            val state = f.owner.state.value; val record = state.records.values.single()
            f.owner.controls.enqueue(state.sessionId!!, "after approval", emptyList(), emptyList(), null, false).join()
            assertTrue(f.owner.state.value.queued!!.held)
            assertEquals(1L, f.owner.state.value.acceptedMessages)
            f.owner.decide(record.callId, record.pending!!.id, Decision.ALLOW_ONCE).join()
            await { !f.owner.state.value.active }
            assertEquals(1L, f.owner.state.value.acceptedMessages)
            val queued = f.owner.state.value.queued!!
            f.owner.controls.sendHeld(queued.sessionId, queued.id).join()
            await { !f.owner.state.value.active }
            assertEquals(2L, f.owner.state.value.acceptedMessages)
        } finally { f.close(); root.deleteRecursively() }
    }

    @Test fun failedRunHoldsQueueAndCannotForkRecovery() = runBlocking {
        val root = Files.createTempDirectory("chat-queue-failure").toFile()
        val release = CompletableDeferred<Unit>()
        val entered = CompletableDeferred<Unit>()
        val model = object : ModelProvider {
            override fun executionMode(request: ChatRequest) = ModelExecutionMode.GENERATION_ONLY
            override fun chat(request: ChatRequest, auth: Credentials): Flow<ModelEvent> = flow {
                entered.complete(Unit); release.await()
                emit(Events.failed(modelError(ModelErrorCode.AUTH, "rejected")))
            }
        }
        val f = fixture(root, AtomicInteger(), model)
        try {
            f.owner.open().join(); f.owner.send("first").join(); entered.await()
            val id = f.owner.state.value.sessionId!!
            f.owner.controls.enqueue(id, "held", emptyList(), emptyList(), null, false).join()
            val pending = listOf(ComposerFollowUp("more", "no unattended retry"))
            f.owner.controls.revise(QueueRevision(id, f.owner.state.value.queued!!.id, emptyList(), pending)).join()
            release.complete(Unit); await { !f.owner.state.value.active && f.owner.state.value.queued?.held == true }
            assertEquals(pending, f.owner.state.value.pendingMessages())
            assertEquals(pending, f.store.composerDrafts.followUps(id))
            assertTrue(f.owner.state.value.queued!!.held); assertEquals(1L, f.owner.state.value.acceptedMessages)
            val held = requireNotNull(f.owner.state.value.queued)
            f.owner.controls.sendHeld(id, held.id).join()
            assertNotNull(f.owner.state.value.queued?.blockedReason)
            assertEquals(1L, f.owner.state.value.acceptedMessages)
            assertEquals(pending, f.store.composerDrafts.followUps(id))
            val before = f.store.sessionIds()
            val point = chatForkPoint(f.owner.state.value, f.owner.state.value.messages.first())!!
            f.owner.controls.fork(point, "edit").join()
            assertEquals(before, f.store.sessionIds()); assertEquals(R.string.chat_controls_recovery_required, f.owner.state.value.error)
        } finally { release.complete(Unit); f.close(); root.deleteRecursively() }
    }

    @Test fun stopAndSendFillsToolResultsBeforeAdmittingNextUser() = runBlocking {
        val root = Files.createTempDirectory("chat-interrupt-send").toFile()
        val count = AtomicInteger(); val f = fixture(root, count, provider())
        try {
            f.owner.open().join(); f.owner.send("tool").join()
            await { f.owner.state.value.records.values.any { it.pending != null } }
            val old = f.owner.state.value.records.values.single()
            val waiting = f.owner.state.value
            f.owner.controls.enqueue(requireNotNull(waiting.sessionId), "stale supplement", emptyList(), emptyList(), null,
                interrupt = true, expectedExecution = requireNotNull(waiting.executionId)).join()
            assertNull(f.owner.state.value.queued)
            assertEquals(old.pending, f.host.ledger.get(old.callId)!!.pending)
            f.owner.controls.enqueue(f.owner.state.value.sessionId!!, "instead", emptyList(), emptyList(), null, true).join()
            await { f.owner.state.value.acceptedMessages == 2L && !f.owner.state.value.active }
            assertEquals(2L, f.owner.state.value.acceptedMessages)
            val messages = f.owner.state.value.messages
            validateHistory(messages)
            assertEquals(listOf(Role.USER, Role.ASSISTANT, Role.TOOL, Role.USER, Role.ASSISTANT), messages.map { it.role })
            assertEquals(Status.CANCELLED, f.host.ledger.get(old.callId)!!.state)
            assertEquals(0, count.get()); assertNull(f.owner.state.value.queued)
        } finally { f.close(); root.deleteRecursively() }
    }

    @Test fun wakeupChecksLastCompletedTurnWithoutRevivingAnOlderUnknown() = runBlocking {
        val root = Files.createTempDirectory("chat-wake-retired").toFile()
        val count = AtomicInteger()
        val f = fixture(root, count, provider(), tool(count, ToolResult("unknown", effect = ToolEffect.UNKNOWN)))
        try {
            f.owner.open().join(); f.owner.send("tool").join()
            await { f.owner.state.value.records.values.any { it.pending != null } }
            val record = f.owner.state.value.records.values.single()
            f.owner.decide(record.callId, record.pending!!.id, Decision.ALLOW_ONCE).join()
            await { !f.owner.state.value.active }
            val id = requireNotNull(f.owner.state.value.sessionId)
            f.owner.newSession().join()
            f.store.openHistory(id).use { disk ->
                assertEquals(R.string.queue_block_unknown, chatBlockReason(disk, f.host, ignoreSupersededUnknown = true))
            }
            f.owner.select(id).join()
            f.owner.send("new independent task").join()
            await { !f.owner.state.value.active }
            f.owner.newSession().join()
            f.store.openHistory(id).use { disk ->
                assertNull(chatBlockReason(disk, f.host, ignoreSupersededUnknown = true))
                assertEquals(R.string.queue_block_unknown, chatBlockReason(disk, f.host))
            }
            assertEquals(1, count.get())
        } finally { f.close(); root.deleteRecursively() }
    }

    @Test fun wakeupRegisteredInLaterStepSupersedesEarlierStepUnknownInSameCompletedRun() = runBlocking {
        val root = Files.createTempDirectory("chat-wake-causal").toFile()
        val count = AtomicInteger()
        val callIds = java.util.concurrent.CopyOnWriteArrayList<String>()
        val twoStepTool = object : Tool {
            override val id = "write"
            override val spec = ToolSpec("write", "test write", schema, risk = ToolRisk.WRITE, timeoutMs = 5_000)
            override suspend fun call(args: JsonObject, env: ToolEnv): ToolResult {
                callIds += env.callId
                return if (count.incrementAndGet() == 1) {
                    ToolResult("timed out", effect = ToolEffect.UNKNOWN)
                } else {
                    ToolResult("watch registered", effect = ToolEffect.APPLIED)
                }
            }
        }
        val twoStepProvider = object : ModelProvider {
            var requests = 0
            override fun executionMode(request: ChatRequest) = ModelExecutionMode.GENERATION_ONLY
            override fun chat(request: ChatRequest, auth: Credentials): Flow<ModelEvent> = flow {
                emit(Events.started("resp-${++requests}", "model"))
                when (requests) {
                    1 -> {
                        emit(Events.toolStart(0, "wire-1", "host_clock")); emit(Events.toolDelta(0, "{}")); emit(Events.end(0))
                        emit(Events.finished(FinishReason.TOOL_CALLS))
                    }
                    2 -> {
                        emit(Events.toolStart(0, "wire-2", "host_clock")); emit(Events.toolDelta(0, "{}")); emit(Events.end(0))
                        emit(Events.finished(FinishReason.TOOL_CALLS))
                    }
                    else -> {
                        emit(Events.text(0, "Watching background job.")); emit(Events.end(0))
                        emit(Events.finished(FinishReason.STOP))
                    }
                }
            }
        }
        val f = fixture(root, count, twoStepProvider, twoStepTool)
        try {
            f.owner.open().join(); f.owner.send("merge and watch").join()
            // Step 1: UNKNOWN tool call.
            await { f.owner.state.value.records.values.any { it.pending != null } }
            val step1 = f.owner.state.value.records.values.single { it.pending != null }
            f.owner.decide(step1.callId, step1.pending!!.id, Decision.ALLOW_ONCE).join()
            // Step 2: model observes step 1 UNKNOWN and registers wakeup in a strictly later step.
            await { f.owner.state.value.records.values.any { it.pending != null && it.callId != step1.callId } }
            val step2 = f.owner.state.value.records.values.single { it.pending != null }
            f.owner.decide(step2.callId, step2.pending!!.id, Decision.ALLOW_ONCE).join()
            await { !f.owner.state.value.active }

            val id = requireNotNull(f.owner.state.value.sessionId)
            assertEquals(2, callIds.size)
            val unknownCallId = callIds[0]
            val wakeupOriginCallId = callIds[1]
            f.owner.newSession().join()
            f.store.openHistory(id).use { disk ->
                // Without originCallId (or with the UNKNOWN call itself), wakeup stays conservatively blocked.
                assertEquals(R.string.queue_block_unknown, chatBlockReason(disk, f.host, ignoreSupersededUnknown = true))
                assertEquals(
                    R.string.queue_block_unknown,
                    chatBlockReason(disk, f.host, ignoreSupersededUnknown = true, wakeupOriginCallId = unknownCallId),
                )
                // With the strictly later succeeded originCallId in the same completed run, wakeup is allowed.
                assertNull(
                    chatBlockReason(disk, f.host, ignoreSupersededUnknown = true, wakeupOriginCallId = wakeupOriginCallId),
                )
                // Ordinary user queue / fork safety check without ignoreSupersededUnknown remains blocked.
                assertEquals(R.string.queue_block_unknown, chatBlockReason(disk, f.host))
            }
        } finally { f.close(); root.deleteRecursively() }
    }

    @Test fun wakeupRegisteredBeforeLaterUnknownRemainsBlocked() = runBlocking {
        val root = Files.createTempDirectory("chat-wake-later-unknown").toFile()
        val count = AtomicInteger()
        val callIds = java.util.concurrent.CopyOnWriteArrayList<String>()
        val twoStepTool = object : Tool {
            override val id = "write"
            override val spec = ToolSpec("write", "test write", schema, risk = ToolRisk.WRITE, timeoutMs = 5_000)
            override suspend fun call(args: JsonObject, env: ToolEnv): ToolResult {
                callIds += env.callId
                return if (count.incrementAndGet() == 1) {
                    ToolResult("watch registered", effect = ToolEffect.APPLIED)
                } else {
                    ToolResult("timed out after watch", effect = ToolEffect.UNKNOWN)
                }
            }
        }
        val twoStepProvider = object : ModelProvider {
            var requests = 0
            override fun executionMode(request: ChatRequest) = ModelExecutionMode.GENERATION_ONLY
            override fun chat(request: ChatRequest, auth: Credentials): Flow<ModelEvent> = flow {
                emit(Events.started("resp-${++requests}", "model"))
                when (requests) {
                    1 -> {
                        emit(Events.toolStart(0, "wire-1", "host_clock")); emit(Events.toolDelta(0, "{}")); emit(Events.end(0))
                        emit(Events.finished(FinishReason.TOOL_CALLS))
                    }
                    2 -> {
                        emit(Events.toolStart(0, "wire-2", "host_clock")); emit(Events.toolDelta(0, "{}")); emit(Events.end(0))
                        emit(Events.finished(FinishReason.TOOL_CALLS))
                    }
                    else -> {
                        emit(Events.text(0, "Done.")); emit(Events.end(0))
                        emit(Events.finished(FinishReason.STOP))
                    }
                }
            }
        }
        val f = fixture(root, count, twoStepProvider, twoStepTool)
        try {
            f.owner.open().join(); f.owner.send("watch then unknown").join()
            await { f.owner.state.value.records.values.any { it.pending != null } }
            val step1 = f.owner.state.value.records.values.single { it.pending != null }
            f.owner.decide(step1.callId, step1.pending!!.id, Decision.ALLOW_ONCE).join()
            await { f.owner.state.value.records.values.any { it.pending != null && it.callId != step1.callId } }
            val step2 = f.owner.state.value.records.values.single { it.pending != null }
            f.owner.decide(step2.callId, step2.pending!!.id, Decision.ALLOW_ONCE).join()
            await { !f.owner.state.value.active }

            val id = requireNotNull(f.owner.state.value.sessionId)
            val earlierWatchCallId = callIds[0]
            f.owner.newSession().join()
            f.store.openHistory(id).use { disk ->
                assertEquals(
                    R.string.queue_block_unknown,
                    chatBlockReason(disk, f.host, ignoreSupersededUnknown = true, wakeupOriginCallId = earlierWatchCallId),
                )
            }
        } finally { f.close(); root.deleteRecursively() }
    }

    @Test fun unknownEffectsBlockForkAndAutomaticQueueDespiteCompletedAnswer() = runBlocking {
        val root = Files.createTempDirectory("chat-fork-unknown").toFile()
        val count = AtomicInteger(); val f = fixture(root, count, provider(), tool(count, ToolResult("unknown", effect = ToolEffect.UNKNOWN)))
        try {
            f.owner.open().join(); f.owner.send("tool").join()
            await { f.owner.state.value.records.values.any { it.pending != null } }
            val record = f.owner.state.value.records.values.single()
            f.owner.decide(record.callId, record.pending!!.id, Decision.ALLOW_ONCE).join()
            await { !f.owner.state.value.active }
            val state = f.owner.state.value
            val ids = f.store.sessionIds()
            f.owner.controls.fork(chatForkPoint(state, state.messages.last())!!).join()
            f.owner.controls.branchReply(chatForkPoint(state, state.messages.last())!!).join()
            assertEquals(ids, f.store.sessionIds())
            f.owner.controls.enqueue(state.sessionId!!, "blocked", emptyList(), emptyList(), null, false).join()
            assertTrue(f.owner.state.value.queued!!.held)
            assertEquals(1L, f.owner.state.value.acceptedMessages)
        } finally { f.close(); root.deleteRecursively() }
    }

    @Test fun branchEditAndRegenerationUseSourceProjectNotTheActiveDrawerFilter() = runBlocking<Unit> {
        val root = Files.createTempDirectory("fork-project").toFile()
        val prompts = java.util.concurrent.CopyOnWriteArrayList<String>()
        val model = object : ModelProvider {
            override fun executionMode(request: ChatRequest) = ModelExecutionMode.GENERATION_ONLY
            override fun chat(request: ChatRequest, auth: Credentials): Flow<ModelEvent> = flow {
                prompts.add(request.system.orEmpty())
                emit(Events.started("answer-${prompts.size}", request.model))
                emit(Events.text(0, "Ready")); emit(Events.end(0)); emit(Events.finished(FinishReason.STOP))
            }
        }
        val f = fixture(root, AtomicInteger(), model)
        try {
            with(f.owner) {
                open().join()
                val original = requireNotNull(state.value.sessionId)
                sessions.createGroup("A", setOf(original)).join()
                assertTrue(saveProject(requireNotNull(state.value.currentGroup), "source-only-guidance", ""))
                val source = requireNotNull(state.value.currentGroup)
                sessions.createGroup("B").join()
                val other = state.value.groups.single { it.id != source.id }
                assertTrue(saveProject(other, "wrong-project-guidance", ""))
                send("Question").join(); await { !state.value.active }
                val answer = requireNotNull(chatForkPoint(state.value, state.value.messages.last()))
                sessions.selectGroup(SessionGroupFilter.Group(other.id)).join()
                controls.branchReply(answer).join()
                assertNotEquals(original, state.value.sessionId)
                assertEquals(source, state.value.currentGroup)
                assertEquals(1, prompts.size) // History-only branch does not start a request.
                send("Follow up").join(); await { !state.value.active }
                select(original).join()
                controls.fork(answer).join(); await { !state.value.active }
                assertEquals(source, state.value.currentGroup)
                select(original).join()
                controls.fork(requireNotNull(chatForkPoint(state.value, state.value.messages.first())), "Edited").join()
                await { !state.value.active }
                assertEquals(source, state.value.currentGroup)
                assertEquals(4, prompts.size)
                assertTrue(prompts.all { "source-only-guidance" in it && "wrong-project-guidance" !in it })
                assertEquals(source, f.store.sessionMetadata.groupForSession(original))
                assertTrue(f.failures.toString(), f.failures.isEmpty())
            }
        } finally { f.close(); root.deleteRecursively() }
    }

    @Test fun staleProjectCannotRetargetAForkEvenWhenHistoryRevisionIsUnchanged() = runBlocking<Unit> {
        val root = Files.createTempDirectory("fork-stale-project").toFile()
        val model = provider(false)
        val f = fixture(root, AtomicInteger(), model)
        try {
            with(f.owner) {
                open().join(); send("Question").join(); await { !state.value.active }
                val id = requireNotNull(state.value.sessionId)
                val ids = f.store.sessionIds()
                val loose = requireNotNull(chatForkPoint(state.value, state.value.messages.last()))
                sessions.createGroup("Moved", setOf(id)).join()
                controls.branchReply(loose).join()
                assertEquals(R.string.reply_project_changed, state.value.error)
                val grouped = requireNotNull(chatForkPoint(state.value, state.value.messages.last()))
                assertTrue(saveProject(requireNotNull(state.value.currentGroup), "New settings", ""))
                controls.fork(grouped).join()
                assertEquals(R.string.reply_project_changed, state.value.error)
                val latest = requireNotNull(chatForkPoint(state.value, state.value.messages.last()))
                sessions.deleteGroup(requireNotNull(state.value.currentGroup).id).join()
                controls.branchReply(latest).join()
                assertEquals(loose.revision, state.value.historyRevision)
                assertEquals(id, state.value.sessionId)
                assertEquals(ids, f.store.sessionIds())
                assertEquals(1, model.requests)
                assertTrue(f.failures.toString(), f.failures.isEmpty())
            }
        } finally { f.close(); root.deleteRecursively() }
    }

    @Test fun branchIncludesSelectedReplyWithoutNewRunAndNextSendIsIndependent() = runBlocking {
        val root = Files.createTempDirectory("chat-branch-reply").toFile()
        val count = AtomicInteger()
        val model = provider()
        var configured = true
        val f = fixture(root, count, model, snapshot = {
            check(configured) { "Branching must not require a model" }
            OpenAiRunSnapshot(OpenAiProviderSettings("test", "https://example.invalid/v1", "model"), ApiKeyCredentials("key"))
        })
        try {
            f.owner.open().join(); f.owner.send("first").join()
            await { f.owner.state.value.records.values.any { it.pending != null } }
            val pending = f.owner.state.value.records.values.single()
            f.owner.decide(pending.callId, pending.pending!!.id, Decision.ALLOW_ONCE).join()
            await { !f.owner.state.value.active }
            val first = f.owner.state.value
            f.owner.send("later").join(); await { !f.owner.state.value.active }
            val old = f.owner.state.value
            val ids = f.store.sessionIds()
            val records = f.store.records()
            val requests = model.requests
            configured = false
            f.owner.controls.branchReply(chatForkPoint(first, first.messages.last())!!).join()
            assertEquals(ids, f.store.sessionIds()) // stale revision
            val point = chatForkPoint(old, old.messages[first.messages.lastIndex])!!
            f.owner.controls.branchReply(point).join()
            val branch = f.owner.state.value
            assertNotEquals(old.sessionId, branch.sessionId)
            assertEquals(first.messages, branch.messages)
            assertEquals(first.messageTimes, branch.messageTimes)
            assertEquals(first.replyModels, branch.replyModels)
            assertFalse(branch.active || branch.pending || branch.forkBlocked)
            assertNull(branch.recovery); assertNull(branch.queued); assertNull(branch.result)
            assertEquals(records, f.store.records()); assertEquals(1, count.get())
            assertEquals(requests, model.requests)
            f.owner.controls.branchReply(point).join() // stale session
            assertEquals(ids.size + 1, f.store.sessionIds().size)
            f.owner.select(old.sessionId!!).join()
            assertEquals(old.messages, f.owner.state.value.messages)
            f.store.openHistory(branch.sessionId!!).use { disk ->
                assertNull(disk.chatRecoveryIdentity()); assertNull(disk.chatContext())
                assertNull(disk.chatResult()); assertFalse(disk.hasPendingIntent())
                assertEquals(first.messages, disk.snapshot().messages)
            }
            configured = true
            f.owner.select(branch.sessionId).join()
            f.owner.send("new direction").join(); await { !f.owner.state.value.active }
            assertEquals(requests + 1, model.requests)
            assertEquals(listOf("first", "new direction"), f.owner.state.value.messages
                .filter { it.role == Role.USER }.map(::messageCopyText))
            assertEquals(records, f.store.records()); assertEquals(1, count.get())
            f.store.openHistory(old.sessionId).use { assertEquals(old.messages, it.snapshot().messages) }
            assertTrue(f.failures.toString(), f.failures.isEmpty())
        } finally { f.close(); root.deleteRecursively() }
    }

    @Test fun branchRejectsToolCallOrUserInsteadOfPublishingPartialHistory() = runBlocking {
        val root = Files.createTempDirectory("chat-branch-invalid").toFile()
        val f = fixture(root, AtomicInteger(), provider())
        try {
            f.owner.open().join(); f.owner.send("first").join()
            await { f.owner.state.value.records.values.any { it.pending != null } }
            val pending = f.owner.state.value.records.values.single()
            val ids = f.store.sessionIds()
            val active = f.owner.state.value
            f.owner.controls.branchReply(chatForkPoint(active, active.messages.last())!!).join()
            assertEquals(ids, f.store.sessionIds())
            f.owner.decide(pending.callId, pending.pending!!.id, Decision.ALLOW_ONCE).join()
            await { !f.owner.state.value.active }
            val old = f.owner.state.value
            val call = old.messages.first { msg -> msg.parts.any { it is ContentPart.ToolCall } }
            for (message in listOf(old.messages.first(), call)) {
                f.owner.controls.branchReply(chatForkPoint(old, message)!!).join()
                assertEquals(ids, f.store.sessionIds())
                assertEquals(old.sessionId, f.owner.state.value.sessionId)
            }
        } finally { f.close(); root.deleteRecursively() }
    }

    @Test fun editingOldTurnCopiesCompletePrefixAndBlobsWithoutMutatingSourceLedger() = runBlocking {
        val root = Files.createTempDirectory("chat-fork-prefix").toFile()
        val count = AtomicInteger(); val f = fixture(root, count, provider(), tool(count, ToolResult("body".repeat(20000), effect = ToolEffect.APPLIED)))
        try {
            f.owner.open().join(); f.owner.send("first").join()
            await { f.owner.state.value.records.values.any { it.pending != null } }
            val pending = f.owner.state.value.records.values.single()
            f.owner.decide(pending.callId, pending.pending!!.id, Decision.ALLOW_ONCE).join()
            await { !f.owner.state.value.active }
            f.owner.send("typo", documents = listOf(ComposerDocument("doc", "read.txt", "text/plain", 5, "hello"))).join()
            await { !f.owner.state.value.active }
            f.owner.send("later").join(); await { !f.owner.state.value.active }
            val old = f.owner.state.value
            val ledger = f.store.records()
            val point = chatForkPoint(old, old.messages.filter { it.role == Role.USER }[1])!!
            f.owner.controls.fork(point, "corrected").join(); await { !f.owner.state.value.active }
            val fork = f.owner.state.value
            assertNotEquals(old.sessionId, fork.sessionId)
            assertEquals(listOf("first", "corrected"), fork.messages.filter { it.role == Role.USER }.map(::messageCopyText))
            validateHistory(fork.messages)
            assertEquals(ledger, f.store.records()); assertEquals(1, count.get())
            f.store.openHistory(old.sessionId!!).use { assertEquals(old.messages, it.snapshot().messages) }
            val raw = ledger.single().result!!.output!!.raw
            assertEquals(raw, f.host.ledger.readSessionBlob(fork.sessionId!!, raw.id, 0).first)
            val doc = fork.messages.filter { it.role == Role.USER }.last().parts.filterIsInstance<ContentPart.Text>().single().text
            assertEquals("hello", String(f.host.ledger.readSessionBlob(fork.sessionId, documentMessageBlobIds(doc).single(), 0).second))
            // A second fork inherits owned content, and deleting the original cannot orphan it.
            f.owner.controls.fork(chatForkPoint(fork, fork.messages.last())!!).join(); await { !f.owner.state.value.active }
            val nested = f.owner.state.value.sessionId!!
            f.owner.select(old.sessionId).join(); f.owner.deleteCurrentSession(old.sessionId).join()
            assertEquals(raw, f.host.ledger.readSessionBlob(nested, raw.id, 0).first)
            assertEquals(1, count.get())
            assertTrue(f.failures.toString(), f.failures.isEmpty())
        } finally { f.close(); root.deleteRecursively() }
    }

    @Test fun largeHistoryForksFromActualChatEntryWithoutMaterializingThePrefix() = runBlocking {
        val root = Files.createTempDirectory("chat-large-fork").toFile()
        val f = fixture(root, AtomicInteger(), provider(false))
        try {
            val sourceId = "large-source"
            f.store.createHistory(sourceId).use { source ->
                repeat(18) { source.append(source.revision(), listOf(message(Role.USER, textPart("old-$it".padEnd(500_000, 'x'))))) }
                source.append(source.revision(), listOf(message(Role.USER, textPart("last"))))
                source.append(source.revision(), listOf(message(Role.ASSISTANT, textPart("answer"))))
                val revision = source.revision()
                for ((index, role, edit) in listOf(Triple(19L, Role.ASSISTANT, null), Triple(18L, Role.USER, "corrected"))) {
                    val identity = createChatFork(source, f.host, ChatForkPoint(sourceId, revision, index, role), edit)
                    f.store.openHistory(identity.sessionId).use { fork ->
                        assertEquals(identity, fork.chatRecoveryIdentity())
                        assertEquals(19, fork.runSnapshot().messages.size)
                        assertEquals(edit ?: "last", messageCopyText(fork.recent(1).messages.single()))
                        assertNotNull(fork.recent(1).older)
                        assertEquals(18, fork.chatContext()!!.priorMessageCount)
                    }
                }
                assertEquals(revision, source.revision())
                val unchanged = source.runSnapshot().messages
                repeat(18) { assertEquals("old-$it".padEnd(500_000, 'x'), messageCopyText(unchanged[it])) }
                assertEquals("last", messageCopyText(unchanged[18]))
                assertEquals("answer", messageCopyText(unchanged[19]))
                assertTrue(f.store.records().isEmpty())
            }
        } finally { f.close(); root.deleteRecursively() }
    }

    @Test fun regenerationPreservesUserImageAndRejectsStaleForkPoint() = runBlocking {
        val root = Files.createTempDirectory("chat-fork-image").toFile()
        val f = fixture(root, AtomicInteger(), visionProvider(), userImageValidator = ::acceptTestImage)
        try {
            f.owner.open().join(); f.owner.send("look", listOf(PendingUserImage("img", "image/png", byteArrayOf(1, 2, 3)))).join()
            await { !f.owner.state.value.active }
            val old = f.owner.state.value
            val point = chatForkPoint(old, old.messages.last())!!
            f.owner.controls.fork(point).join(); await { !f.owner.state.value.active }
            val fork = f.owner.state.value
            val image = fork.messages.first().parts.filterIsInstance<ContentPart.Media>().single()
            assertArrayEquals(byteArrayOf(1, 2, 3), f.owner.userImage(fork.sessionId!!, image.blob.id))
            assertEquals(old.messages.first(), fork.messages.first())
            val ids = f.store.sessionIds(); f.owner.controls.fork(point).join()
            assertEquals(ids, f.store.sessionIds()); assertEquals(fork.sessionId, f.owner.state.value.sessionId)
        } finally { f.close(); root.deleteRecursively() }
    }

    @Test fun regenerateFinalAnswerRetainsToolResultsAndNeverReexecutesImportedCalls() = runBlocking {
        val root = Files.createTempDirectory("chat-regenerate-tools").toFile()
        val count = AtomicInteger()
        val model = object : ModelProvider {
            override fun executionMode(request: ChatRequest) = ModelExecutionMode.GENERATION_ONLY
            override fun chat(request: ChatRequest, auth: Credentials): Flow<ModelEvent> = flow {
                emit(Events.started(java.util.UUID.randomUUID().toString(), "model"))
                if (request.messages.none { it.role == Role.TOOL }) {
                    emit(Events.toolStart(0, "wire", "host_clock")); emit(Events.toolDelta(0, "{}")); emit(Events.end(0))
                    emit(Events.finished(FinishReason.TOOL_CALLS))
                } else { emit(Events.text(0, "answer")); emit(Events.end(0)); emit(Events.finished(FinishReason.STOP)) }
            }
        }
        val f = fixture(root, count, model)
        try {
            f.owner.open().join(); f.owner.send("tool").join()
            await { f.owner.state.value.records.values.any { it.pending != null } }
            val pending = f.owner.state.value.records.values.single()
            f.owner.decide(pending.callId, pending.pending!!.id, Decision.ALLOW_ONCE).join()
            await { !f.owner.state.value.active }
            val old = f.owner.state.value; val ledger = f.store.records()
            f.owner.controls.fork(chatForkPoint(old, old.messages.last())!!).join()
            await { !f.owner.state.value.active }
            assertEquals(1, count.get()); assertEquals(ledger, f.store.records())
            assertEquals(old.messages.dropLast(1), f.owner.state.value.messages.dropLast(1))
            f.store.openHistory(old.sessionId!!).use { assertEquals(old.messages, it.snapshot().messages) }
        } finally { f.close(); root.deleteRecursively() }
    }

    @Test fun deletedSessionReleasesQueuedAttachments() = runBlocking {
        val root = Files.createTempDirectory("queue-delete").toFile()
        val f = fixture(root, AtomicInteger(), provider())
        try {
            f.owner.open().join(); f.owner.send("tool").join()
            await { f.owner.state.value.records.values.any { it.pending != null } }
            val pending = f.owner.state.value.records.values.single()
            val id = f.owner.state.value.sessionId!!
            val image = PendingUserImage("queued-image", "image/png", ByteArray(1024 * 1024))
            f.owner.controls.enqueue(id, "held", listOf(image), emptyList(), null, false).join()
            assertTrue(f.owner.state.value.queued!!.held)
            f.owner.decide(pending.callId, pending.pending!!.id, Decision.ALLOW_ONCE).join()
            await { !f.owner.state.value.active }
            assertTrue(f.owner.state.value.queued!!.held)
            f.owner.deleteCurrentSession(id).join()
            assertFalse(id in f.store.sessionIds())
            val field = ChatControls::class.java.getDeclaredField("queued").apply { isAccessible = true }
            val retained = field.get(f.owner.controls) as Map<*, *>
            assertFalse("Deleted session must release its queued attachments", id in retained)
        } finally { f.close(); root.deleteRecursively() }
    }

    @Test fun failedForkLeavesNoVisibleSessionOrCopiedAttachments() = runBlocking {
        val root = Files.createTempDirectory("fork-reject").toFile()
        val f = fixture(root, AtomicInteger(), provider(false))
        try {
            val sourceId = "source"
            val doc = ComposerDocument("doc", "data.txt", "text/plain", 5, "hello")
            f.store.createHistory(sourceId).use { source ->
                val documentText = documentMessage("first", listOf(doc), f.store.documentBlobs, sourceId)
                source.append(0, listOf(message(Role.USER, textPart(documentText))))
                source.append(1, listOf(message(Role.USER, mediaPart(
                    io.github.bytejuno.thetacore.agent.protocol.MediaKind.IMAGE,
                    blobRef("missing-image", "image/png", 3)))))
                source.append(2, listOf(message(Role.ASSISTANT, textPart("answer"))))
                val before = f.store.sessionIds()
                val failed = runCatching { createChatFork(source, f.host,
                    ChatForkPoint(sourceId, source.revision(), 2, Role.ASSISTANT), null) }.exceptionOrNull()
                assertNotNull(failed)
                val added = f.store.sessionIds() - before.toSet()
                val docId = documentMessageBlobIds(documentText).single()
                val leaked = added.count { f.store.documentBlobs.read(it, docId, 0) != null }
                assertEquals(0, leaked)
                assertEquals(3L, source.revision())
                assertEquals("hello", String(f.store.documentBlobs.read(sourceId, docId, 0)!!.second))
                assertTrue("Rejected fork must not publish an empty session", added.isEmpty())
            }
        } finally { f.close(); root.deleteRecursively() }
    }

    private val schema = Json.parseToJsonElement("""{"type":"object","additionalProperties":false}""").jsonObject
    private fun tool(count: AtomicInteger, output: ToolResult = ToolResult("done", effect = ToolEffect.APPLIED)) = object : Tool {
        override val id = "write"
        override val spec = ToolSpec("write", "test write", schema, risk = ToolRisk.WRITE, timeoutMs = 5_000)
        override suspend fun call(args: JsonObject, env: ToolEnv): ToolResult {
            count.incrementAndGet(); return output
        }
    }
    private suspend fun await(describe: String = "condition", predicate: () -> Boolean) {
        try { withTimeout(10_000) { while (!predicate()) delay(10) } }
        catch (error: TimeoutCancellationException) {
            throw AssertionError("Timed out waiting for $describe", error)
        }
    }
    @Test fun coldImageApprovalCannotAdoptNewProviderButNewRunUsesNewBinding() = runBlocking {
        val root = Files.createTempDirectory("chat-cold-image-binding").toFile()
        val count = AtomicInteger()
        fun snapshot(id: String): OpenAiRunSnapshot {
            val image = OpenAiRunSnapshot(OpenAiProviderSettings(id, "https://$id.invalid/v1", "image-$id"), ApiKeyCredentials("key-$id"))
            return OpenAiRunSnapshot(OpenAiProviderSettings("chat", "https://chat.invalid/v1", "chat"), ApiKeyCredentials("chat-key"))
                .withImageSnapshot(image)
        }
        fun model() = object : ModelProvider {
            var requests = 0
            override fun executionMode(request: ChatRequest) = ModelExecutionMode.GENERATION_ONLY
            override fun chat(request: ChatRequest, auth: Credentials): Flow<ModelEvent> = flow {
                emit(Events.started("response-${requests++}", "chat"))
                if (requests == 1) {
                    emit(Events.toolStart(0, "image-wire", "host_generate_image"))
                    emit(Events.toolDelta(0, """{"prompt":"cat"}""")); emit(Events.end(0))
                    emit(Events.finished(FinishReason.TOOL_CALLS))
                } else {
                    emit(Events.text(0, "done")); emit(Events.end(0)); emit(Events.finished(FinishReason.STOP))
                }
            }
        }
        fun imageTool(store: InvocationStore): Tool = io.github.bytejuno.thetacore.plugin.tools.HostImageGenerationTool(
            ImageAttachments((store as AndroidAgentStore).privateImages), { config, _ ->
                assertEquals("image-b", config.settings.model)
                assertEquals("https://b.invalid/v1", config.settings.baseUrl)
                assertEquals("key-b", config.target().credentials.accessToken())
                count.incrementAndGet(); byteArrayOf(1, 2, 3)
            }, { it })
        try {
            val live = File(root, "live").also { it.mkdir() }
            val saved = File(root, "saved").also { it.mkdir() }
            val seed = fixture(live, count, model(), imageTool = ::imageTool, snapshot = { snapshot("a") })
            seed.owner.open().join(); seed.owner.send("draw cat").join()
            await { seed.owner.state.value.records.values.any { it.pending != null } }
            val original = seed.owner.state.value.records.values.single()
            BundledSQLiteDriver().open(File(live, AgentDatabase.FILE_NAME).path).use { db ->
                db.prepare("VACUUM INTO ?").use {
                    it.bindText(1, File(saved, AgentDatabase.FILE_NAME).path); it.step()
                }
            }
            seed.close()
            val cold = fixture(saved, count, model(), imageTool = ::imageTool, snapshot = { snapshot("b") })
            try {
                cold.owner.open().join()
                val pending = cold.host.ledger.get(original.callId)!!.pending!!
                cold.owner.decide(original.callId, pending.id, Decision.ALLOW_ONCE).join()
                await { !cold.owner.state.value.active }
                val result = cold.host.ledger.get(original.callId)!!.result!!
                assertEquals(IMAGE_CONFIGURE, result.text)
                assertEquals(Effect.NONE, result.effect)
                assertEquals(0, count.get())
                assertFalse(cold.store.privateImages.hasAttempt(original.input.sessionId, original.callId))
                cold.owner.send("draw a new cat").join()
                await { cold.owner.state.value.records.values.any { it.pending != null } }
                val next = cold.owner.state.value.records.values.single { it.pending != null }
                assertNotEquals(original.input.runId, next.input.runId)
                cold.owner.decide(next.callId, next.pending!!.id, Decision.ALLOW_ONCE).join()
                await { !cold.owner.state.value.active }
                assertEquals(1, count.get())
                assertEquals(IMAGE_COMPLETE, cold.host.ledger.get(next.callId)!!.result!!.text)
                assertTrue(cold.failures.toString(), cold.failures.isEmpty())
            } finally { cold.close() }
        } finally { root.deleteRecursively() }
    }

    private fun acceptTestImage(bytes: ByteArray) = ValidatedUserImage("image/png", 2, 2, bytes)
    private fun visionProvider() = object : ModelProvider {
        var requests = 0
        override fun executionMode(request: ChatRequest) = ModelExecutionMode.GENERATION_ONLY
        override fun chat(request: ChatRequest, auth: Credentials): Flow<ModelEvent> = flow {
            emit(Events.started("vision-${requests++}", "model"))
            emit(Events.text(0, "ok")); emit(Events.end(0))
            emit(Events.finished(FinishReason.STOP))
        }
    }
    private suspend fun fixture(root: File, count: AtomicInteger, provider: ModelProvider, hostTool: Tool = tool(count),
        presence: ChatTaskPresence = ChatTaskPresence.None, budget: PluginExecutionBudget = PluginExecutionBudget(),
        imageTool: ((InvocationStore) -> Tool)? = null,
        snapshot: () -> OpenAiRunSnapshot = { OpenAiRunSnapshot(OpenAiProviderSettings("test", "https://example.invalid/v1", "model"), ApiKeyCredentials("test-key")) },
        userImageValidator: (ByteArray) -> ValidatedUserImage = ::validateAndDecodeAndroidUserImage,
        attendedStepBudget: Int = DEFAULT_ATTENDED_STEP_BUDGET,
        policy: ApprovalPolicy = ApprovalPolicy(mode = { ApprovalMode.STRICT }),
        webTools: List<Tool> = emptyList(),
        projectDirectories: ProjectDirectories = ProjectDirectories(),
        personalContext: suspend () -> ChatPromptSnapshot = { ChatPromptSnapshot() },
        extracted: (suspend (String, List<Message>) -> Unit)? = null,
        titles: ChatTitles? = null,
        routed: (ChatModelRoute) -> OpenAiRunSnapshot = { error("Unexpected quick window model") },
        fault: (SqliteWriteStage) -> Unit = {}): Fixture {
        val store = AndroidAgentStore.open(root, BundledSQLiteDriver(), fault)
        val host = HostToolBridgeRoot(budget, hostTool).initialize(imageTool = imageTool, policy = policy, webTools = webTools) { store }
        return Fixture(store, budget, host, provider, ImageAttachments(store.privateImages), presence, snapshot,
            userImageValidator, attendedStepBudget, projectDirectories, personalContext, extracted, titles, routed)
    }
    private inner class Fixture(val store: AndroidAgentStore, val budget: PluginExecutionBudget,
        val host: HostToolExecutionService, provider: ModelProvider, images: ImageAttachments,
        presence: ChatTaskPresence = ChatTaskPresence.None,
        snapshot: () -> OpenAiRunSnapshot,
        userImageValidator: (ByteArray) -> ValidatedUserImage = ::validateAndDecodeAndroidUserImage,
        attendedStepBudget: Int = DEFAULT_ATTENDED_STEP_BUDGET,
        projectDirectories: ProjectDirectories = ProjectDirectories(),
        personalContext: suspend () -> ChatPromptSnapshot = { ChatPromptSnapshot() },
        extracted: (suspend (String, List<Message>) -> Unit)? = null, titles: ChatTitles? = null,
        routed: (ChatModelRoute) -> OpenAiRunSnapshot = { error("Unexpected quick window model") }) {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val failures = mutableListOf<Throwable>()
        val owner = ChatSessionOwner(scope, { host }, snapshot,
            { synchronized(failures) { failures += it } }, { ModelTarget("test", provider, Credentials { "test-key" }) },
            imageAttachments = images, presence = presence, userImageValidator = userImageValidator,
            attendedStepBudget = attendedStepBudget, projectDirectories = projectDirectories,
            promptSnapshot = personalContext, onAssistantTurnCompleted = extracted, chatTitles = titles, routedConfiguration = routed)
        suspend fun close() {
            owner.stop().join()
            await { !owner.state.value.active }
            scope.coroutineContext[Job]!!.cancelAndJoin()
            budget.close(); store.close()
        }
    }
    private fun provider(tool: Boolean = true, streaming: CompletableDeferred<Unit>? = null, calls: Int = 1) = object : ModelProvider {
        var requests = 0
        val inputs = java.util.concurrent.CopyOnWriteArrayList<List<Message>>()
        override fun executionMode(request: ChatRequest) = ModelExecutionMode.GENERATION_ONLY
        override fun chat(request: ChatRequest, auth: Credentials): Flow<ModelEvent> = flow {
            inputs.add(request.messages.toList())
            emit(Events.started("response-${requests++}", "model"))
            if (tool && requests == 1) {
                repeat(calls) { index ->
                    emit(Events.toolStart(index, "wire-$index", "host_clock")); emit(Events.toolDelta(index, "{}")); emit(Events.end(index))
                }
                emit(Events.finished(FinishReason.TOOL_CALLS))
            } else {
                emit(Events.text(0, "hello")); streaming?.await(); emit(Events.text(0, " world")); emit(Events.end(0))
                emit(Events.finished(FinishReason.STOP))
            }
        }
    }
    private class RecordingPresence : ChatTaskPresence {
        val events = java.util.concurrent.CopyOnWriteArrayList<Pair<String, ChatTaskProgress?>>()
        var failure = false
        var admitted: CompletableDeferred<Unit>? = null
        override suspend fun update(executionId: String, progress: ChatTaskProgress) {
            events += executionId to progress
            if (failure) throw ChatTaskPresenceException(IllegalStateException("service rejected"))
            admitted?.await()
        }
        override suspend fun finish(executionId: String, waiting: ChatTaskProgress?) {
            events += executionId to waiting
        }
    }

    @Test fun foregroundAdmissionPrecedesModelAndCompletionStopsPresence() = runBlocking {
        val root = Files.createTempDirectory("chat83-").toFile()
        val presence = RecordingPresence().also { it.admitted = CompletableDeferred() }
        val model = provider(false)
        val fixture = fixture(root, AtomicInteger(), model, presence = presence)
        try {
            fixture.owner.open().join(); fixture.owner.send("goal").join()
            await { presence.events.isNotEmpty() }
            assertEquals(0, model.requests)
            presence.admitted!!.complete(Unit)
            await { !fixture.owner.state.value.active }
            assertEquals(1, model.requests)
            assertEquals(ChatTaskProgress.Model, presence.events.first().second)
            assertNull(presence.events.last().second)
            assertEquals(1, presence.events.map { it.first }.distinct().size)
        } finally { fixture.close(); root.deleteRecursively() }
    }

    @Test fun foregroundAdmissionFailureNeverSubmitsModelAndStopsPresence() = runBlocking {
        val root = Files.createTempDirectory("chat83-").toFile()
        val presence = RecordingPresence().also { it.failure = true }
        val model = provider(false)
        val fixture = fixture(root, AtomicInteger(), model, presence = presence)
        try {
            fixture.owner.open().join(); fixture.owner.send("goal").join()
            await { !fixture.owner.state.value.active }
            assertEquals(0, model.requests)
            assertEquals(R.string.chat_background_failed, fixture.owner.state.value.error)
            assertEquals(RunState.PAUSED, fixture.owner.state.value.result?.state)
            assertNull(presence.events.last().second)
            assertNotNull(fixture.owner.state.value.recovery)
            assertTrue(ChatRecoveryAction.CONTINUE in recoveryActions(fixture.owner.state.value))
        } finally { fixture.close(); root.deleteRecursively() }
    }

    @Test fun firstAdmissionFailureRetainsTrustedIdentityAcrossColdOpen() = runBlocking {
        val root = Files.createTempDirectory("chat-first-admission").toFile()
        val model = provider(false)
        val first = fixture(root, AtomicInteger(), model, presence = RecordingPresence().also { it.failure = true })
        val token: ChatRecoveryToken
        try {
            first.owner.open().join(); first.owner.send("original goal").join()
            await { !first.owner.state.value.active }
            token = requireNotNull(first.owner.state.value.recovery)
            assertFalse(token.identity.unattended)
            assertEquals(0, model.requests)
        } finally { first.close() }
        val admission = CompletableDeferred<Unit>()
        val presence = RecordingPresence().also { it.admitted = admission }
        val cold = fixture(root, AtomicInteger(), model, presence = presence)
        try {
            cold.owner.open().join()
            assertEquals(token, cold.owner.state.value.recovery)
            assertEquals(0, model.requests)
            cold.owner.recover(token.copy(identity = token.identity.copy(runId = "forged")), ChatRecoveryAction.CONTINUE).join()
            assertEquals(0, model.requests)
            assertEquals(token, cold.owner.state.value.recovery)
            cold.owner.recover(token, ChatRecoveryAction.CONTINUE).join()
            await { presence.events.isNotEmpty() }
            assertEquals(0, model.requests)
            admission.complete(Unit)
            await { !cold.owner.state.value.active }
            assertEquals(1, model.requests)
            assertEquals(RunState.COMPLETED, cold.owner.state.value.result?.state)
            assertEquals(1, cold.owner.state.value.messages.count { it.role == Role.USER })
            assertEquals("original goal", (cold.owner.state.value.messages.first().parts.single() as ContentPart.Text).text)
        } finally { admission.complete(Unit); cold.close(); root.deleteRecursively() }
    }

    @Test fun parallelInternalApprovalAndApprovedToolWaitForDelayedAdmission() = runBlocking {
        parallelApprovalAdmission(false)
    }

    @Test fun acceptedInputOnRetainedChainOffersColdContinuationWithoutToolReplay() = runBlocking {
        val root = Files.createTempDirectory("chat-retained-chain-input").toFile()
        val calls = AtomicInteger()
        val model = provider()
        val uncertainRead = object : Tool {
            override val id = "read"
            override val spec = ToolSpec(id, "uncertain read", schema, risk = ToolRisk.READ)
            override suspend fun call(args: JsonObject, env: ToolEnv): ToolResult {
                calls.incrementAndGet()
                return ToolResult("uncertain result retained", effect = ToolEffect.UNKNOWN)
            }
        }
        val first = fixture(root, calls, model, hostTool = uncertainRead)
        val session: String
        val original: InvocationRecord
        try {
            first.owner.open().join(); first.owner.send("first goal").join()
            await { !first.owner.state.value.active }
            val state = first.owner.state.value
            session = requireNotNull(state.sessionId)
            original = state.records.values.single()
            assertEquals(RunState.COMPLETED, state.result?.state)
            assertEquals(Effect.UNKNOWN, original.result!!.effect)
            assertEquals(InstanceState.EXIT_CONFIRMED, original.instance!!.state)
        } finally { first.close() }
        try {
            // Crash boundary: send's accepted input is durable, but foreground admission
            // and creation of the next run have not happened yet.
            AndroidAgentStore.open(root, BundledSQLiteDriver()).use { store ->
                store.openHistory(session).use { disk ->
                    val chain = disk.chatTaskChainId()
                    if (disk.chatContext() == null) {
                        disk.saveChatContext(ChatTaskContext(chain, "second goal", disk.snapshot().messages.size))
                    }
                    disk.appendChatInput(disk.revision(), message(Role.USER, textPart("second goal")),
                        RunIdentity(chain, session, "accepted-second-run"))
                }
            }
            val cold = fixture(root, calls, model, hostTool = uncertainRead)
            try {
                cold.owner.open().join()
                val state = cold.owner.state.value
                assertEquals(RunState.PAUSED, state.result?.state)
                assertEquals(2, model.requests)
                assertEquals(1, calls.get())
                assertEquals(original, cold.host.ledger.get(original.callId))
                assertEquals(2, state.messages.count { it.role == Role.USER })
                assertTrue(ChatRecoveryAction.CONTINUE in recoveryActions(state))
                cold.owner.recover(requireNotNull(state.recovery), ChatRecoveryAction.CONTINUE).join()
                await { !cold.owner.state.value.active }
                assertEquals(3, model.requests)
                assertEquals(1, calls.get())
                assertEquals(original, cold.host.ledger.get(original.callId))
                assertEquals(2, cold.owner.state.value.messages.count { it.role == Role.USER })
                assertEquals(RunState.COMPLETED, cold.owner.state.value.result?.state)
            } finally { cold.close() }
        } finally { root.deleteRecursively() }
    }

    @Test fun parallelInternalApprovalAndApprovedToolRejectFailedAdmission() = runBlocking {
        parallelApprovalAdmission(true)
    }

    private suspend fun parallelApprovalAdmission(reject: Boolean) {
        val root = Files.createTempDirectory("chat-parallel-admission").toFile()
        val restart = CompletableDeferred<Unit>()
        val written = CompletableDeferred<Boolean>()
        val release = CompletableDeferred<Unit>()
        val read = object : Tool {
            override val id = "read"
            override val spec = ToolSpec(id, "internal approval", schema, risk = ToolRisk.READ, parallelSafe = true)
            override suspend fun call(args: JsonObject, env: ToolEnv): ToolResult {
                env.requestApproval("internal write", ToolRisk.WRITE)
                return ToolResult("done", effect = ToolEffect.NONE)
            }
        }
        val presence = object : ChatTaskPresence {
            @Volatile var protected = false
            @Volatile var waiting = false
            @Volatile var restarting = false
            @Volatile var rejectRestart = reject
            @Volatile var approved = false
            override suspend fun update(executionId: String, progress: ChatTaskProgress) {
                if (progress == ChatTaskProgress.Approval) {
                    protected = false
                    waiting = true
                    if (approved) withTimeout(5_000) { written.await() }
                } else {
                    if (!protected && waiting) {
                        restarting = true
                        restart.await()
                        if (rejectRestart) throw ChatTaskPresenceException(IllegalStateException("restart rejected"))
                    }
                    protected = true
                }
            }
            override suspend fun finish(executionId: String, waiting: ChatTaskProgress?) { protected = false }
        }
        val write = object : Tool {
            override val id = "write"
            override val spec = ToolSpec(id, "approved write", schema, risk = ToolRisk.WRITE, parallelSafe = true)
            override suspend fun call(args: JsonObject, env: ToolEnv): ToolResult {
                written.complete(presence.protected)
                release.await()
                return ToolResult("done", effect = ToolEffect.APPLIED)
            }
        }
        val model = object : ModelProvider {
            override fun executionMode(request: ChatRequest) = ModelExecutionMode.GENERATION_ONLY
            override fun chat(request: ChatRequest, auth: Credentials): Flow<ModelEvent> = flow {
                emit(Events.started("response", "model"))
                for ((index, name) in listOf("host_clock", "host_write").withIndex()) {
                    emit(Events.toolStart(index, "wire-$index", name)); emit(Events.toolDelta(index, "{}")); emit(Events.end(index))
                }
                emit(Events.finished(FinishReason.TOOL_CALLS))
            }
        }
        val fixture = fixture(root, AtomicInteger(), model, hostTool = read, presence = presence)
        try {
            fixture.host.catalog.registerHost("host/write", "1", write)
            val owner = fixture.owner
            owner.open().join(); owner.send("goal").join()
            await { owner.state.value.records.values.count { it.pending != null } == 2 && presence.waiting }
            val external = owner.state.value.records.values.single { it.pending?.internal == false }
            val decision = owner.decide(external.callId, external.pending!!.id, Decision.ALLOW_ONCE)
            await { presence.restarting }
            assertFalse(written.isCompleted)
            assertEquals(external.pending, fixture.host.ledger.get(external.callId)!!.pending)
            presence.approved = !reject
            restart.complete(Unit)
            decision.join()
            if (reject) {
                assertFalse(written.isCompleted)
                assertEquals(external.pending, fixture.host.ledger.get(external.callId)!!.pending)
                presence.rejectRestart = false
                presence.approved = true
                owner.decide(external.callId, external.pending!!.id, Decision.ALLOW_ONCE).join()
            }
            assertTrue("approved tool ran without foreground acknowledgement", withTimeout(5_000) { written.await() })
            assertTrue(presence.protected)
            assertTrue(fixture.host.ledger.get(external.callId)!!.receipts.any { it.decision == Decision.ALLOW_ONCE })
        } finally {
            presence.approved = false
            restart.complete(Unit); release.complete(Unit)
            fixture.close(); root.deleteRecursively()
        }
    }

    @Test fun approvalStopsForegroundAndResumesBeforeToolExecution() = runBlocking {
        val root = Files.createTempDirectory("chat83-").toFile()
        val presence = RecordingPresence()
        val count = AtomicInteger()
        val fixture = fixture(root, count, provider(), presence = presence)
        try {
            fixture.owner.open().join(); fixture.owner.send("goal").join()
            await { presence.events.any { it.second == ChatTaskProgress.Approval } }
            assertEquals(0, count.get())
            val record = fixture.owner.state.value.records.values.single()
            val before = presence.events.size
            fixture.owner.decide(record.callId, record.pending!!.id, Decision.ALLOW_ONCE).join()
            await { !fixture.owner.state.value.active }
            assertEquals(ChatTaskProgress.Model, presence.events[before].second)
            assertEquals(1, count.get())
            assertNull(presence.events.last().second)
        } finally { fixture.close(); root.deleteRecursively() }
    }

    @Test fun failedForegroundRestartDoesNotApproveOrExecuteAndCanRetry() = runBlocking {
        val root = Files.createTempDirectory("chat83-").toFile()
        val presence = RecordingPresence()
        val count = AtomicInteger()
        val fixture = fixture(root, count, provider(), presence = presence)
        try {
            fixture.owner.open().join(); fixture.owner.send("goal").join()
            await { presence.events.any { it.second == ChatTaskProgress.Approval } }
            val record = fixture.owner.state.value.records.values.single()
            presence.failure = true
            fixture.owner.decide(record.callId, record.pending!!.id, Decision.ALLOW_ONCE).join()
            assertEquals(0, count.get())
            assertEquals(record.pending, fixture.host.ledger.get(record.callId)!!.pending)
            assertTrue(fixture.host.ledger.get(record.callId)!!.receipts.isEmpty())
            presence.failure = false
            fixture.owner.decide(record.callId, record.pending!!.id, Decision.ALLOW_ONCE).join()
            await { !fixture.owner.state.value.active }
            assertEquals(1, count.get())
            assertNull(presence.events.last().second)
        } finally { fixture.close(); root.deleteRecursively() }
    }

    @Test fun internalApprovalSuspendsPresenceAndResumesBeforeAuthorizedWork() = runBlocking {
        for (decision in listOf(Decision.ALLOW_ONCE, Decision.DENY)) {
            val root = Files.createTempDirectory("chat-internal-presence").toFile()
            val presence = RecordingPresence()
            val writes = AtomicInteger()
            val release = CompletableDeferred<Unit>()
            val read = object : Tool {
                override val id = "read"
                override val spec = ToolSpec(id, "read with internal write", schema, risk = ToolRisk.READ)
                override suspend fun call(args: JsonObject, env: ToolEnv): ToolResult {
                    val allowed = env.requestApproval("write step", ToolRisk.WRITE)
                    if (allowed) writes.incrementAndGet()
                    release.await()
                    return ToolResult("done", effect = if (allowed) ToolEffect.APPLIED else ToolEffect.NONE)
                }
            }
            val fixture = fixture(root, AtomicInteger(), provider(), hostTool = read, presence = presence)
            try {
                val owner = fixture.owner
                owner.open().join(); owner.send("goal").join()
                await { owner.state.value.records.values.any { it.pending?.internal == true } }
                owner.latest().join()
                val record = owner.state.value.records.values.single()
                assertEquals(Status.RUNNING, record.state)
                assertEquals(InstanceState.UNCONFIRMED, record.instance!!.state)
                assertEquals(ChatTaskProgress.Approval, presence.events.last().second)
                assertEquals(0, writes.get())
                val before = presence.events.size
                owner.decide(record.callId, record.pending!!.id, decision).join()
                await { presence.events.drop(before).any { it.second is ChatTaskProgress.Tool } }
                assertEquals(ChatTaskProgress.Model,
                    presence.events.drop(before).first { it.second != ChatTaskProgress.Approval }.second)
                release.complete(Unit)
                await { !owner.state.value.active }
                assertEquals(if (decision == Decision.ALLOW_ONCE) 1 else 0, writes.get())
                assertNull(presence.events.last().second)
                assertTrue(fixture.failures.toString(), fixture.failures.isEmpty())
            } finally { release.complete(Unit); fixture.close(); root.deleteRecursively() }
        }
    }

    @Test fun withdrawnInternalApprovalWaitsBeforeSameToolContinues() = runBlocking {
        withdrawnApprovalToolContinuation(false)
    }

    @Test fun withdrawnInternalApprovalFailureRetainsResultsAndWorkerLease() = runBlocking {
        withdrawnApprovalToolContinuation(true)
    }

    private suspend fun withdrawnApprovalToolContinuation(reject: Boolean) {
        val root = Files.createTempDirectory("chat-withdrawn-tool").toFile()
        val withdraw = CompletableDeferred<Unit>()
        val restartEntered = CompletableDeferred<Unit>()
        val restart = CompletableDeferred<Unit>()
        val cleanupEntered = CompletableDeferred<Unit>()
        val cleanup = CompletableDeferred<Unit>()
        val entered = AtomicInteger()
        val continued = AtomicInteger()
        val presence = object : ChatTaskPresence {
            @Volatile var protected = false
            @Volatile var suspended = false
            override suspend fun update(executionId: String, progress: ChatTaskProgress) {
                if (progress == ChatTaskProgress.Approval) {
                    protected = false
                    suspended = true
                } else {
                    if (!protected && suspended) {
                        restartEntered.complete(Unit)
                        restart.await()
                        if (reject) throw ChatTaskPresenceException(IllegalStateException("tool restart rejected"))
                    }
                    protected = true
                }
            }
            override suspend fun finish(executionId: String, waiting: ChatTaskProgress?) { protected = false }
        }
        val read = object : Tool {
            override val id = "read"
            override val spec = ToolSpec(id, "continued read", schema, risk = ToolRisk.READ, exclusiveResource = "continued-read")
            override suspend fun call(args: JsonObject, env: ToolEnv): ToolResult = coroutineScope {
                if (entered.incrementAndGet() == 1) return@coroutineScope ToolResult("first result retained", effect = ToolEffect.NONE)
                try {
                    val approval = launch { env.requestApproval("optional write", ToolRisk.WRITE) }
                    withdraw.await()
                    approval.cancelAndJoin()
                    continued.incrementAndGet()
                    assertTrue("tool continued without foreground acknowledgement", presence.protected)
                    ToolResult("continued read result", effect = ToolEffect.NONE)
                } finally {
                    withContext(NonCancellable) { cleanupEntered.complete(Unit); cleanup.await() }
                }
            }
        }
        val model = provider(calls = 2)
        val fixture = fixture(root, AtomicInteger(), model, hostTool = read, presence = presence)
        var closed = false
        fun journalBytes() = BundledSQLiteDriver().open(File(root, AgentDatabase.FILE_NAME).path).use { connection ->
            connection.prepare("SELECT name, ordinal, hex(bytes) FROM history_chunks WHERE name LIKE 'journal/%' ORDER BY name, ordinal").use { query ->
                buildList { while (query.step()) add("${query.getText(0)}:${query.getLong(1)}:${query.getText(2)}") }
            }
        }
        try {
            val owner = fixture.owner
            owner.open().join(); owner.send("original goal").join()
            await { presence.suspended && owner.state.value.records.values.any { it.pending?.internal == true } }
            val waiting = owner.state.value.records.values.single { it.pending?.internal == true }
            val originalJournal = journalBytes()
            assertTrue(originalJournal.isNotEmpty())
            withdraw.complete(Unit)
            withTimeout(10_000) { restartEntered.await() }
            delay(100)
            assertEquals(0, continued.get())
            assertEquals(1, model.requests)
            assertEquals(originalJournal, journalBytes())
            assertEquals(waiting.instance, fixture.host.ledger.get(waiting.callId)!!.instance)
            assertTrue(fixture.budget.occupiedSlots() > 0)
            restart.complete(Unit)
            withTimeout(10_000) { cleanupEntered.await() }
            if (reject) {
                await { !owner.state.value.active }
                assertEquals(0, continued.get())
                assertEquals(1, model.requests)
                assertEquals(2, entered.get())
                assertEquals(originalJournal, journalBytes())
                assertEquals(RunState.PAUSED, owner.state.value.result?.state)
                assertEquals(R.string.chat_background_failed, owner.state.value.error)
                val stopped = fixture.host.ledger.get(waiting.callId)!!
                assertEquals(Status.CANCELLED, stopped.state)
                assertEquals(waiting.instance, stopped.instance)
                assertTrue(fixture.budget.occupiedSlots() > 0)
                assertTrue(owner.state.value.messages.any { message -> message.parts.any {
                    it is ContentPart.ToolResult && it.text.contains("first result retained")
                } })
            } else assertEquals(1, continued.get())
            cleanup.complete(Unit)
            fixture.host.awaitObservedExit(waiting.callId)
            await { !owner.state.value.active }
            assertEquals(InstanceState.EXIT_CONFIRMED, fixture.host.ledger.get(waiting.callId)!!.instance!!.state)
            assertEquals(if (reject) 1 else 2, model.requests)
            assertEquals(2, entered.get())
            if (!reject) assertEquals(RunState.COMPLETED, owner.state.value.result?.state)
            else {
                fixture.close(); closed = true
                val cold = fixture(root, AtomicInteger(), model, hostTool = read)
                try {
                    cold.owner.open().join()
                    assertEquals(1, model.requests)
                    assertEquals(2, entered.get())
                    assertEquals(originalJournal, journalBytes())
                    assertEquals(Status.CANCELLED, cold.owner.state.value.records.getValue(waiting.callId).state)
                    assertTrue(cold.owner.state.value.messages.any { message -> message.parts.any {
                        it is ContentPart.ToolResult && it.text.contains("first result retained")
                    } })
                } finally { cold.close() }
            }
        } finally {
            withdraw.complete(Unit); restart.complete(Unit); cleanup.complete(Unit)
            if (!closed) fixture.close()
            root.deleteRecursively()
        }
    }

    @Test fun withdrawnInternalApprovalWaitsForModelAdmission() = runBlocking {
        withdrawnApprovalModelAdmission(false)
    }

    @Test fun withdrawnInternalApprovalRejectsModelAndRetainsColdExplicitRetry() = runBlocking {
        withdrawnApprovalModelAdmission(true)
    }

    private suspend fun withdrawnApprovalModelAdmission(reject: Boolean) {
        val root = Files.createTempDirectory("chat-withdrawn-admission").toFile()
        fun submittedJournal() = BundledSQLiteDriver().open(File(root, AgentDatabase.FILE_NAME).path).use { connection ->
            connection.prepare("SELECT name, ordinal, hex(bytes) FROM history_chunks WHERE name LIKE 'journal/%' ORDER BY name, ordinal").use { query ->
                buildList {
                    while (query.step()) add("${query.getText(0)}:${query.getLong(1)}:${query.getText(2)}")
                }
            }
        }
        val withdraw = CompletableDeferred<Unit>()
        val restartEntered = CompletableDeferred<Unit>()
        val restart = CompletableDeferred<Unit>()
        val toolCalls = AtomicInteger()
        val requests = AtomicInteger()
        val protectedRequests = java.util.concurrent.CopyOnWriteArrayList<Boolean>()
        val presence = object : ChatTaskPresence {
            @Volatile var protected = false
            @Volatile var suspended = false
            override suspend fun update(executionId: String, progress: ChatTaskProgress) {
                if (progress == ChatTaskProgress.Approval) {
                    protected = false
                    suspended = true
                } else {
                    if (suspended && progress == ChatTaskProgress.Model) {
                        restartEntered.complete(Unit)
                        restart.await()
                        if (reject) throw ChatTaskPresenceException(IllegalStateException("restart rejected"))
                    }
                    protected = true
                }
            }
            override suspend fun finish(executionId: String, waiting: ChatTaskProgress?) { protected = false }
        }
        val read = object : Tool {
            override val id = "read"
            override val spec = ToolSpec(id, "withdrawn internal approval", schema, risk = ToolRisk.READ)
            override suspend fun call(args: JsonObject, env: ToolEnv): ToolResult = coroutineScope {
                toolCalls.incrementAndGet()
                val approval = launch { env.requestApproval("optional write", ToolRisk.WRITE) }
                withdraw.await()
                approval.cancelAndJoin()
                ToolResult("read result retained", effect = ToolEffect.NONE)
            }
        }
        val model = object : ModelProvider {
            override fun executionMode(request: ChatRequest) = ModelExecutionMode.GENERATION_ONLY
            override fun chat(request: ChatRequest, auth: Credentials): Flow<ModelEvent> = flow {
                protectedRequests += presence.protected
                val count = requests.incrementAndGet()
                emit(Events.started("response-$count", "model"))
                if (count == 1) {
                    emit(Events.toolStart(0, "wire", "host_clock")); emit(Events.toolDelta(0, "{}")); emit(Events.end(0))
                    emit(Events.finished(FinishReason.TOOL_CALLS))
                } else {
                    assertTrue(request.messages.any { message -> message.parts.any {
                        it is ContentPart.ToolResult && it.text.contains("read result retained")
                    } })
                    restart.await()
                    emit(Events.text(0, "complete")); emit(Events.end(0)); emit(Events.finished(FinishReason.STOP))
                }
            }
        }
        val fixture = fixture(root, toolCalls, model, hostTool = read, presence = presence)
        var closed = false
        try {
            val owner = fixture.owner
            owner.open().join(); owner.send("original goal").join()
            await { owner.state.value.records.values.any { it.pending?.internal == true } && presence.suspended }
            val originalJournal = submittedJournal()
            assertTrue(originalJournal.isNotEmpty())
            withdraw.complete(Unit)
            withTimeout(10_000) { restartEntered.await() }
            delay(100)
            assertEquals(1, requests.get())
            assertEquals(listOf(true), protectedRequests.toList())
            assertEquals(originalJournal, submittedJournal())
            restart.complete(Unit)
            await { !owner.state.value.active }
            assertEquals(if (reject) 1 else 2, requests.get())
            assertEquals(1, toolCalls.get())
            assertEquals(Status.SUCCEEDED, owner.state.value.records.values.single().state)
            assertTrue(owner.state.value.messages.any { message -> message.parts.any {
                it is ContentPart.ToolResult && it.text.contains("read result retained")
            } })
            assertTrue(owner.state.value.journal.isEmpty())
            if (reject) {
                assertEquals(originalJournal, submittedJournal())
                assertEquals(R.string.chat_background_failed, owner.state.value.error)
                assertEquals(RunState.PAUSED, owner.state.value.result?.state)
                val token = requireNotNull(owner.state.value.recovery)
                assertTrue(ChatRecoveryAction.CONTINUE in recoveryActions(owner.state.value))
                fixture.close(); closed = true
                val cold = fixture(root, toolCalls, model, hostTool = read)
                try {
                    cold.owner.open().join()
                    assertEquals(token, cold.owner.state.value.recovery)
                    assertEquals(1, requests.get())
                    assertEquals(originalJournal, submittedJournal())
                    assertTrue(cold.owner.state.value.journal.isEmpty())
                    cold.owner.recover(token, ChatRecoveryAction.CONTINUE).join()
                    await { !cold.owner.state.value.active }
                    assertEquals(2, requests.get())
                    assertTrue(submittedJournal().containsAll(originalJournal))
                    assertEquals(1, toolCalls.get())
                    assertEquals(1, cold.owner.state.value.messages.count { it.role == Role.USER })
                    assertEquals(RunState.COMPLETED, cold.owner.state.value.result?.state)
                } finally { cold.close() }
            } else {
                assertEquals(listOf(true, true), protectedRequests.toList())
                assertEquals(RunState.COMPLETED, owner.state.value.result?.state)
                assertTrue(fixture.failures.toString(), fixture.failures.isEmpty())
            }
        } finally {
            withdraw.complete(Unit); restart.complete(Unit)
            if (!closed) fixture.close()
            root.deleteRecursively()
        }
    }

    @Test fun internalApprovalKeepsForegroundUntilOtherParallelWorkerStops() = runBlocking {
        val root = Files.createTempDirectory("chat-parallel-presence").toFile()
        val presence = RecordingPresence()
        val entered = AtomicInteger()
        val release = CompletableDeferred<Unit>()
        val read = object : Tool {
            override val id = "read"
            override val spec = ToolSpec(id, "parallel read", schema, risk = ToolRisk.READ, parallelSafe = true)
            override suspend fun call(args: JsonObject, env: ToolEnv): ToolResult {
                if (entered.incrementAndGet() == 1) release.await()
                else env.requestApproval("write step", ToolRisk.WRITE)
                return ToolResult("done", effect = ToolEffect.NONE)
            }
        }
        val fixture = fixture(root, AtomicInteger(), provider(calls = 2), hostTool = read, presence = presence)
        try {
            val owner = fixture.owner
            owner.open().join(); owner.send("goal").join()
            await { owner.state.value.records.values.any { it.pending?.internal == true } }
            owner.latest().join()
            assertTrue(presence.events.last().second is ChatTaskProgress.Tool)
            val working = owner.state.value.records.values.single { it.state == Status.RUNNING && it.pending == null }
            release.complete(Unit)
            fixture.host.awaitObservedExit(working.callId)
            owner.latest().join()
            assertEquals(ChatTaskProgress.Approval, presence.events.last().second)
            val waiting = owner.state.value.records.values.single { it.pending != null }
            assertEquals(InstanceState.UNCONFIRMED, waiting.instance!!.state)
            owner.decide(waiting.callId, waiting.pending!!.id, Decision.DENY).join()
            await { !owner.state.value.active }
            assertNull(presence.events.last().second)
            assertTrue(fixture.failures.toString(), fixture.failures.isEmpty())
        } finally { release.complete(Unit); fixture.close(); root.deleteRecursively() }
    }

    @Test fun staleNotificationCannotCancelLaterExecutionAndCurrentStopSettles() = runBlocking {
        val root = Files.createTempDirectory("chat83-").toFile()
        val presence = RecordingPresence()
        val hold = CompletableDeferred<Unit>()
        val fixture = fixture(root, AtomicInteger(), provider(false, hold), presence = presence)
        try {
            fixture.owner.open().join(); fixture.owner.send("goal").join()
            await { fixture.owner.previewText().isNotEmpty() }
            fixture.owner.stop("old-execution").join()
            assertTrue(fixture.owner.state.value.active)
            // A saved-step overlay action queued before this run started must not stop it.
            fixture.owner.stop(expectedPendingSessionId = fixture.owner.state.value.sessionId).join()
            assertTrue(fixture.owner.state.value.active)
            val current = fixture.owner.state.value
            io.github.bytejuno.thetacore.overlay.stopFloatingTask(
                io.github.bytejuno.thetacore.overlay.FloatingTask(current.executionId!!, TaskPhase.MODEL, null),
                current.sessionId, current) { execution, pendingSession, request -> fixture.owner.stop(execution, pendingSession, request) }
            await { !fixture.owner.state.value.active }
            assertEquals(R.string.chat_stopped, fixture.owner.state.value.notice)
            assertNull(presence.events.last().second)
        } finally { fixture.close(); root.deleteRecursively() }
    }

    @Test fun modelFailureAndContextPauseBothStopForegroundPresence() = runBlocking {
        for (reason in listOf(FinishReason.CONTENT_FILTER, FinishReason.CONTEXT_EXCEEDED)) {
            val root = Files.createTempDirectory("chat83-").toFile()
            val presence = RecordingPresence()
            val model = object : ModelProvider {
                override fun executionMode(request: ChatRequest) = ModelExecutionMode.GENERATION_ONLY
                override fun chat(request: ChatRequest, auth: Credentials): Flow<ModelEvent> = flow {
                    emit(Events.started("response", "model")); emit(Events.finished(reason))
                }
            }
            val fixture = fixture(root, AtomicInteger(), model, presence = presence)
            try {
                fixture.owner.open().join(); fixture.owner.send("goal").join()
                await { !fixture.owner.state.value.active }
                assertNotEquals(R.string.chat_complete, fixture.owner.state.value.notice)
                assertNull(fixture.owner.state.value.completedSpeechExecution)
                assertEquals(ChatTaskProgress.Model, presence.events.first().second)
                assertNull(presence.events.last().second)
            } finally { fixture.close(); root.deleteRecursively() }
        }
    }

    @Test fun runningToolReportsProgressAndCancellationDoesNotReleaseWorkerResourcesEarly() = runBlocking {
        val root = Files.createTempDirectory("chat83-").toFile()
        val presence = RecordingPresence()
        val release = CompletableDeferred<Unit>()
        val count = AtomicInteger()
        val held = object : Tool {
            override val id = "held"
            override val spec = ToolSpec("held", "test", schema, risk = ToolRisk.WRITE, timeoutMs = 5_000)
            override suspend fun call(args: JsonObject, env: ToolEnv): ToolResult = withContext(NonCancellable) {
                count.incrementAndGet(); release.await(); ToolResult("done", effect = ToolEffect.APPLIED)
            }
        }
        val fixture = fixture(root, count, provider(), hostTool = held, presence = presence)
        try {
            fixture.owner.open().join(); fixture.owner.send("goal").join()
            await { presence.events.any { it.second == ChatTaskProgress.Approval } }
            val record = fixture.owner.state.value.records.values.single()
            fixture.owner.decide(record.callId, record.pending!!.id, Decision.ALLOW_ONCE).join()
            await { presence.events.any { it.second is ChatTaskProgress.Tool } }
            fixture.owner.stop(fixture.owner.state.value.executionId!!).join()
            await { !fixture.owner.state.value.active }
            assertEquals(InstanceState.UNCONFIRMED, fixture.host.ledger.get(record.callId)!!.instance!!.state)
            assertEquals(1, count.get())
            release.complete(Unit)
            fixture.host.awaitObservedExit(record.callId)
        } finally { release.complete(Unit); fixture.close(); root.deleteRecursively() }
    }

    @Test fun completedQuestionsHaveIndependentBudgetsInOnePersistentSession() = runBlocking {
        val root = Files.createTempDirectory("chat-budgets").toFile()
        val requests = AtomicInteger()
        val model = countingProvider(requests) { FinishReason.STOP }
        try {
            var f = fixture(root, AtomicInteger(), model)
            f.owner.open().join()
            val session = f.owner.state.value.sessionId
            repeat(51) { index ->
                if (index == 50) {
                    f.close()
                    f = fixture(root, AtomicInteger(), model)
                    f.owner.open().join()
                }
                f.owner.send("question $index").join()
                await { !f.owner.state.value.active }
                assertEquals(R.string.chat_complete, f.owner.state.value.notice)
                assertEquals(index + 1, requests.get())
            }
            assertEquals(session, f.owner.state.value.sessionId)
            assertTrue(f.failures.toString(), f.failures.isEmpty())
            f.close()
        } finally { root.deleteRecursively() }
    }

    @Test fun refusedFilteredAndInterruptedRepliesSurviveColdOpenButNeverReplay() = runBlocking {
        for (finish in listOf(FinishReason.REFUSAL, FinishReason.CONTENT_FILTER, null)) {
            val root = Files.createTempDirectory("chat-retained").toFile()
            val requests = mutableListOf<ChatRequest>()
            val allowSuccess = java.util.concurrent.atomic.AtomicBoolean(false)
            val model = object : ModelProvider {
                override fun executionMode(request: ChatRequest) = ModelExecutionMode.GENERATION_ONLY
                override fun chat(request: ChatRequest, auth: Credentials): Flow<ModelEvent> = flow {
                    requests += request
                    emit(Events.started("retained-${requests.size}", "model"))
                    if (!allowSuccess.get()) {
                        emit(Events.text(0, "private non-replayable reply"))
                        if (finish == null) throw java.io.IOException("connection interrupted")
                        emit(Events.end(0)); emit(Events.finished(finish))
                    } else {
                        emit(Events.text(0, "safe answer")); emit(Events.end(0)); emit(Events.finished(FinishReason.STOP))
                    }
                }
            }
            try {
                val first = fixture(root, AtomicInteger(), model)
                first.owner.open().join(); first.owner.send("question").join(); await { !first.owner.state.value.active }
                val reply = first.owner.state.value.journal.first()
                assertEquals("private non-replayable reply", (reply.partial.parts.single() as ContentPart.Text).text)
                assertEquals(finish?.name ?: "NETWORK", reply.reason)
                assertEquals(1, first.owner.state.value.messages.size)
                val session = first.owner.state.value.sessionId
                first.close()
                val cold = fixture(root, AtomicInteger(), model)
                cold.owner.open().join()
                assertEquals(session, cold.owner.state.value.sessionId)
                assertEquals(reply.requestId, cold.owner.state.value.journal.first().requestId)
                allowSuccess.set(true)
                cold.owner.send("next question").join(); await { !cold.owner.state.value.active }
                assertEquals(R.string.chat_complete, cold.owner.state.value.notice)
                assertFalse(requests.last().messages.any { message -> message.parts.any { part ->
                    part is ContentPart.Text && part.text.contains("non-replayable")
                } })
                assertTrue(cold.failures.toString(), cold.failures.isEmpty())
                cold.close()
            } finally { root.deleteRecursively() }
        }
    }

    @Test fun oversizedHistoryOffersExplicitBoundedRecoveryWithoutLosingOriginals() = runBlocking {
        val root = Files.createTempDirectory("chat-context").toFile()
        val requests = mutableListOf<ChatRequest>()
        val model = object : ModelProvider {
            override fun executionMode(request: ChatRequest) = ModelExecutionMode.GENERATION_ONLY
            override fun chat(request: ChatRequest, auth: Credentials): Flow<ModelEvent> = flow {
                requests += request
                emit(Events.started("bounded-${requests.size}", "model"))
                emit(Events.text(0, if (request.tools.isEmpty()) "Prior conversation summary" else "final answer"))
                emit(Events.end(0)); emit(Events.finished(FinishReason.STOP))
            }
        }
        try {
            val seed = fixture(root, AtomicInteger(), model)
            seed.store.createHistory("session").use { disk ->
                repeat(34) { disk.append(disk.revision(), listOf(message(Role.USER, textPart("u".repeat(32_000))),
                    message(Role.ASSISTANT, textPart("a".repeat(32_000))))) }
            }
            seed.owner.open().join(); seed.owner.send("Continue this conversation").join(); await { !seed.owner.state.value.active }
            assertTrue(requests.isEmpty())
            assertEquals(R.string.chat_pause_context, chatOutcome(seed.owner.state.value.result!!))
            assertEquals("BUDGET", seed.owner.state.value.checkpoint!!.pauseClass)
            seed.close()
            val cold = fixture(root, AtomicInteger(), model)
            cold.owner.open().join()
            assertEquals("BUDGET", cold.owner.state.value.checkpoint!!.pauseClass)
            assertTrue(requests.isEmpty())
            val selection = requireNotNull(cold.owner.state.value.recovery)
            cold.owner.recover(selection, ChatRecoveryAction.SUMMARIZE, 1_000_000, confirmed = true).join()
            await { !cold.owner.state.value.active }
            assertEquals(cold.failures.toString(), R.string.chat_complete, cold.owner.state.value.notice)
            assertTrue(requests.any { it.tools.isEmpty() })
            assertTrue(requests.last().tools.isNotEmpty())
            assertTrue(requests.last().messages.size < 69)
            assertEquals(0L, cold.owner.state.value.acceptedMessages)
            assertTrue(cold.failures.toString(), cold.failures.isEmpty())
            cold.close()
            val verify = fixture(root, AtomicInteger(), model)
            verify.store.openHistory("session").use { disk ->
                val stored = disk.snapshot().messages
                assertEquals(70, stored.size)
                assertEquals("u".repeat(32_000), (stored.first().parts.single() as ContentPart.Text).text)
                assertEquals("a".repeat(32_000), (stored[67].parts.single() as ContentPart.Text).text)
                assertTrue(disk.chatResult()!!.steps > 1)
            }
            verify.close()
        } finally { root.deleteRecursively() }
    }

    @Test fun activeSummaryDefersRecoveryInspectionUntilStopped() = runBlocking {
        val root = Files.createTempDirectory("chat-active-checkpoint").toFile()
        val entered = CompletableDeferred<Unit>()
        val model = object : ModelProvider {
            override fun executionMode(request: ChatRequest) = ModelExecutionMode.GENERATION_ONLY
            override fun chat(request: ChatRequest, auth: Credentials): Flow<ModelEvent> = flow {
                assertTrue(request.tools.isEmpty())
                entered.complete(Unit)
                awaitCancellation()
            }
        }
        val fixture = fixture(root, AtomicInteger(), model)
        try {
            fixture.store.createHistory("session").use { disk ->
                repeat(34) {
                    disk.append(disk.revision(), listOf(message(Role.USER, textPart("u".repeat(32_000))),
                        message(Role.ASSISTANT, textPart("a".repeat(32_000)))))
                }
            }
            fixture.owner.open().join()
            fixture.owner.send("Continue this conversation").join()
            await { !fixture.owner.state.value.active }
            assertEquals("BUDGET", fixture.owner.state.value.checkpoint!!.pauseClass)
            fixture.owner.resume(summaryWindowTokens = 8192).join()
            withTimeout(10_000) { entered.await() }
            fixture.owner.latest().join()
            assertTrue(fixture.owner.state.value.active)
            assertNull(fixture.owner.state.value.checkpoint)
            assertNull(fixture.owner.state.value.reconciliation)
            assertNull(fixture.owner.state.value.recovery)
            fixture.owner.stop().join()
            await { !fixture.owner.state.value.active }
            assertNotNull(fixture.owner.state.value.checkpoint)
            assertNotNull(fixture.owner.state.value.reconciliation)
            assertNotNull(fixture.owner.state.value.recovery)
            assertTrue(fixture.failures.toString(), fixture.failures.isEmpty())
        } finally {
            fixture.close()
            root.deleteRecursively()
        }
    }

    @Test fun savedContextCheckpointRequiresSelectionAndPreservesTaskBudget() = runBlocking {
        val root = Files.createTempDirectory("chat-checkpoint").toFile()
        val requests = AtomicInteger()
        val model = object : ModelProvider {
            override fun executionMode(request: ChatRequest) = ModelExecutionMode.GENERATION_ONLY
            override fun chat(request: ChatRequest, auth: Credentials): Flow<ModelEvent> = flow {
                val count = requests.incrementAndGet()
                emit(Events.started("checkpoint-$count", "model")); emit(Events.text(0, "bounded answer")); emit(Events.end(0))
                emit(Events.finished(if (request.tools.isNotEmpty() && count <= 2) FinishReason.CONTEXT_EXCEEDED else FinishReason.STOP))
            }
        }
        try {
            val first = fixture(root, AtomicInteger(), model)
            first.owner.open().join(); first.owner.send("unfinished goal").join(); await { !first.owner.state.value.active }
            first.owner.resume(summaryWindowTokens = 8192).join(); await { !first.owner.state.value.active }
            val checkpoint = requireNotNull(first.owner.state.value.checkpoint)
            assertTrue(first.failures.toString(), checkpoint.canContinue)
            val count = requests.get()
            first.close()
            val presence = RecordingPresence().also { it.admitted = CompletableDeferred() }
            val cold = fixture(root, AtomicInteger(), model, presence = presence)
            cold.owner.open().join()
            assertEquals(count, requests.get())
            assertEquals(checkpoint.id, cold.owner.state.value.checkpoint!!.id)
            val selection = requireNotNull(cold.owner.state.value.recovery)
            cold.owner.recover(selection, ChatRecoveryAction.CONTINUE_SUMMARY, confirmed = false).join()
            assertEquals(count, requests.get())
            cold.owner.recover(selection, ChatRecoveryAction.CONTINUE_SUMMARY, confirmed = true).join()
            await { presence.events.isNotEmpty() }
            assertEquals(ChatTaskProgress.Model, presence.events.first().second)
            assertEquals(count, requests.get())
            presence.admitted!!.complete(Unit)
            await { !cold.owner.state.value.active }
            assertNull(presence.events.last().second)
            assertEquals(cold.failures.toString(), R.string.chat_complete, cold.owner.state.value.notice)
            assertTrue(cold.owner.state.value.result!!.steps > checkpoint.steps)
            assertEquals(1, cold.failures.size)
            cold.owner.recover(selection, ChatRecoveryAction.CONTINUE_SUMMARY, confirmed = true).join()
            assertEquals(count + 1, requests.get())
            cold.close()
        } finally { root.deleteRecursively() }
    }

    @Test fun largerWindowReadmissionPreservesRawHistoryWithoutSummaryCalls() = runBlocking {
        val root = Files.createTempDirectory("chat-window-readmit").toFile()
        val requests = AtomicInteger()
        val presence = RecordingPresence()
        try {
            val first = fixture(root, AtomicInteger(), countingProvider(requests) { FinishReason.STOP }, presence = presence)
            first.store.createHistory("session").use { disk ->
                disk.saveChatContext(ChatTaskContext("session", "goal", 0, null, 1024))
            }
            first.owner.open().join(); first.owner.send("goal ".repeat(400)).join()
            await { !first.owner.state.value.active }
            assertEquals(0, requests.get())
            assertEquals("BUDGET", first.owner.state.value.checkpoint!!.pauseClass)
            val token = requireNotNull(first.owner.state.value.recovery)
            first.owner.recover(token, ChatRecoveryAction.READMIT, 1024, true).join()
            assertEquals(0, requests.get())
            presence.events.clear()
            presence.admitted = CompletableDeferred()
            first.owner.recover(token, ChatRecoveryAction.READMIT, 8192, true).join()
            await { presence.events.isNotEmpty() }
            assertEquals(ChatTaskProgress.Model, presence.events.first().second)
            assertEquals(0, requests.get())
            presence.admitted!!.complete(Unit)
            await { !first.owner.state.value.active }
            assertNull(presence.events.last().second)
            assertEquals(1, requests.get())
            assertEquals(R.string.chat_complete, first.owner.state.value.notice)
            assertEquals("goal ".repeat(400), (first.owner.state.value.messages.first().parts.single() as ContentPart.Text).text)
            first.owner.recover(token, ChatRecoveryAction.READMIT, 8192, true).join()
            assertEquals(1, requests.get())
            first.close()
            val reopened = fixture(root, AtomicInteger(), countingProvider(requests) { FinishReason.STOP })
            reopened.store.openHistory("session").use { disk ->
                assertNull(disk.chatSummaryWindow())
                assertEquals(8192L, disk.chatContextWindow())
            }
            reopened.close()
        } finally { root.deleteRecursively() }
    }

    @Test fun coldUnattendedRunsCannotBePromotedByUiOrDirectResume() = runBlocking {
        for (uncertain in listOf(false, true)) {
            val root = Files.createTempDirectory("chat-unattended-recovery").toFile()
            val requests = AtomicInteger()
            val model = object : ModelProvider {
                override fun executionMode(request: ChatRequest) = ModelExecutionMode.MAY_EXECUTE_SERVER_TOOLS
                override fun chat(request: ChatRequest, auth: Credentials): Flow<ModelEvent> = flow {
                    requests.incrementAndGet()
                    emit(Events.started("uncertain", "model"))
                    throw java.io.IOException("unknown outcome")
                }
            }
            try {
                val seed = fixture(root, AtomicInteger(), model)
                seed.store.createHistory("session").use { disk ->
                    disk.saveChatContext(ChatTaskContext("session", "goal", 0))
                    disk.append(0, listOf(message(Role.USER, textPart("goal"))))
                    val identity = RunIdentity("session", "session", "unattended", true)
                    val definitions = seed.host.catalog.freeze(identity.runId).values.toList()
                    val result = AgentRunLoop(identity, ModelTarget("test", model, Credentials { "test" }),
                        chatRequest("model") {
                            maxOutputTokens = 100
                            tools = definitions.map { modelTool(it.modelName, it.description, Json.parseToJsonElement(it.inputSchema).jsonObject) }
                        }, disk,
                        LedgerToolExecutor(seed.host.ledger, seed.host.catalog.gate, definitions,
                            seed.host.runBridge(), RunApprovals { error("No tool should request approval") }),
                        journal = StoredRunJournal(disk),
                        budget = ContextBudget({ 100L }, { if (uncertain) 8192L else 10L }),
                        contextPolicy = ContextPolicy("goal")).runChatTask()
                    disk.saveChatResult(result)
                }
                val submitted = requests.get()
                seed.close()
                val cold = fixture(root, AtomicInteger(), model)
                cold.owner.open().join()
                val token = requireNotNull(cold.owner.state.value.recovery)
                assertTrue(token.identity.unattended)
                assertTrue(recoveryActions(cold.owner.state.value).isEmpty())
                val action = if (uncertain) ChatRecoveryAction.RETRY else ChatRecoveryAction.READMIT
                cold.owner.recover(token, action, 8192, true).join()
                cold.owner.recover(token.copy(identity = token.identity.copy(unattended = false)), action, 8192, true).join()
                cold.owner.resume(summaryWindowTokens = 8192, reconcileId = token.reconciliation?.id).join()
                cold.owner.send("continue this unattended task").join()
                assertEquals(submitted, requests.get())
                assertEquals(token, cold.owner.state.value.recovery)
                cold.close()
            } finally { root.deleteRecursively() }
        }
    }

    @Test fun cancellationRetainsPartialReplyAndJournalPagingSurvivesReopen() = runBlocking {
        val root = Files.createTempDirectory("chat-journal-pages").toFile()
        val arrived = CompletableDeferred<Unit>()
        val model = object : ModelProvider {
            override fun executionMode(request: ChatRequest) = ModelExecutionMode.GENERATION_ONLY
            override fun chat(request: ChatRequest, auth: Credentials): Flow<ModelEvent> = flow {
                emit(Events.started("cancelled", "model")); emit(Events.text(0, "unfinished text"))
                arrived.complete(Unit); awaitCancellation()
            }
        }
        try {
            val first = fixture(root, AtomicInteger(), model)
            first.owner.open().join(); first.owner.send("start").join(); arrived.await()
            await { first.owner.previewText() == "unfinished text" }
            first.owner.stop().join(); await { !first.owner.state.value.active }
            assertEquals("INTERRUPTED", first.owner.state.value.journal.single().reason)
            assertEquals("unfinished text", (first.owner.state.value.journal.single().partial.parts.single() as ContentPart.Text).text)
            val session = first.owner.state.value.sessionId!!
            first.close()
            val seed = fixture(root, AtomicInteger(), provider(false))
            seed.store.openHistory(session).use { disk ->
                val journal = StoredRunJournal(disk)
                repeat(25) { index ->
                    journal.submitted("refusal-$index", "test", ModelExecutionMode.GENERATION_ONLY)
                    journal.finished(ModelAttempt("refusal-$index", "test", ModelExecutionMode.GENERATION_ONLY,
                        message(Role.ASSISTANT, textPart("refusal-$index")), Events.finished(FinishReason.REFUSAL), null, false))
                }
            }
            seed.owner.open().join()
            assertEquals(20, seed.owner.state.value.journal.size)
            seed.owner.olderReplies().join()
            assertEquals(26, seed.owner.state.value.journal.size)
            assertNull(seed.owner.state.value.olderJournal)
            assertEquals(1, seed.owner.state.value.messages.size)
            seed.close()
        } finally { root.deleteRecursively() }
    }

    @Test fun serverToolStreamInterruptionRetriesNormallyAndExplicitBarrierReconciles() = runBlocking {
        val root = Files.createTempDirectory("chat-reconciliation").toFile()
        val requests = AtomicInteger()
        val model = object : ModelProvider {
            override fun executionMode(request: ChatRequest) = ModelExecutionMode.MAY_EXECUTE_SERVER_TOOLS
            override fun chat(request: ChatRequest, auth: Credentials): Flow<ModelEvent> = flow {
                val count = requests.incrementAndGet()
                emit(Events.started("remote-$count", "model")); emit(Events.text(0, "remote reply"))
                if (count == 1) throw java.io.IOException("transient server disconnect")
                emit(Events.end(0)); emit(Events.finished(FinishReason.STOP))
            }
        }
        try {
            val first = fixture(root, AtomicInteger(), model)
            first.owner.open().join(); first.owner.send("goal").join(); await { !first.owner.state.value.active }
            assertNull(first.owner.state.value.reconciliation)
            assertEquals(R.string.chat_complete, first.owner.state.value.notice)
            assertEquals(2, requests.get())
            first.close()
        } finally { root.deleteRecursively() }
    }

    @Test fun coldFirstUncertainRequestDoesNotLockSessionOnColdOpen() = runBlocking { crashWhileSubmitted(false) }
    @Test fun coldUncertainRequestAfterCompletedTurnDoesNotLockSessionOnColdOpen() = runBlocking { crashWhileSubmitted(true) }

    private suspend fun crashWhileSubmitted(priorCompleted: Boolean) {
        val root = Files.createTempDirectory("chat-cold-recovery").toFile()
        val entered = CompletableDeferred<Unit>()
        val requests = AtomicInteger()
        val model = object : ModelProvider {
            override fun executionMode(request: ChatRequest) = ModelExecutionMode.MAY_EXECUTE_SERVER_TOOLS
            override fun chat(request: ChatRequest, auth: Credentials): Flow<ModelEvent> = flow {
                val count = requests.incrementAndGet()
                emit(Events.started("cold-$count", "model"))
                if (count == if (priorCompleted) 2 else 1) {
                    entered.complete(Unit)
                    awaitCancellation()
                } else {
                    emit(Events.text(0, "answer")); emit(Events.end(0)); emit(Events.finished(FinishReason.STOP))
                }
            }
        }
        try {
            val live = File(root, "live").also { it.mkdir() }
            val saved = File(root, "saved").also { it.mkdir() }
            val seed = fixture(live, AtomicInteger(), model)
            try {
                seed.owner.open().join()
                if (priorCompleted) {
                    seed.owner.send("completed goal").join(); await { !seed.owner.state.value.active }
                    assertEquals(RunState.COMPLETED, seed.owner.state.value.result!!.state)
                }
                seed.owner.send("uncertain goal").join()
                withTimeout(10_000) { entered.await() }
                BundledSQLiteDriver().open(File(live, AgentDatabase.FILE_NAME).path).use { db ->
                    db.prepare("VACUUM INTO ?").use {
                        it.bindText(1, File(saved, AgentDatabase.FILE_NAME).path); it.step()
                    }
                }
            } finally { seed.close() }
            val cold = fixture(saved, AtomicInteger(), model)
            try {
                cold.owner.open().join()
                val state = cold.owner.state.value
                assertNull("MAY_EXECUTE_SERVER_TOOLS crash must not lock session with server barrier", state.reconciliation)
                val count = requests.get()
                cold.owner.send("continue cleanly").join()
                await { !cold.owner.state.value.active }
                assertEquals(count + 1, requests.get())
                assertEquals(RunState.COMPLETED, cold.owner.state.value.result!!.state)
            } finally { cold.close() }
        } finally { root.deleteRecursively() }
    }

    @Test fun checkpointResumeRejectsChangedCatalogInsteadOfGuessingAliases() = runBlocking {
        val root = Files.createTempDirectory("chat-catalog-checkpoint").toFile()
        val requests = AtomicInteger()
        val model = object : ModelProvider {
            override fun executionMode(request: ChatRequest) = ModelExecutionMode.GENERATION_ONLY
            override fun chat(request: ChatRequest, auth: Credentials): Flow<ModelEvent> = flow {
                val count = requests.incrementAndGet()
                emit(Events.started("catalog-$count", "model")); emit(Events.text(0, "summary")); emit(Events.end(0))
                emit(Events.finished(if (request.tools.isNotEmpty()) FinishReason.CONTEXT_EXCEEDED else FinishReason.STOP))
            }
        }
        try {
            val first = fixture(root, AtomicInteger(), model)
            first.owner.open().join(); first.owner.send("goal").join(); await { !first.owner.state.value.active }
            first.owner.resume(summaryWindowTokens = 8192).join(); await { !first.owner.state.value.active }
            assertTrue(first.owner.state.value.checkpoint!!.canContinue)
            val count = requests.get()
            first.close()
            val cold = fixture(root, AtomicInteger(), model)
            cold.host.catalog.registerHost("host/clock", "2", tool(AtomicInteger()))
            cold.owner.open().join(); cold.owner.resume().join(); await { !cold.owner.state.value.active }
            assertEquals(count, requests.get())
            assertNotNull(cold.owner.state.value.error)
            assertTrue(cold.owner.state.value.checkpoint!!.canContinue)
            cold.close()
        } finally { root.deleteRecursively() }
    }

    private fun countingProvider(requests: AtomicInteger, finish: (Int) -> FinishReason) = object : ModelProvider {
        override fun executionMode(request: ChatRequest) = ModelExecutionMode.GENERATION_ONLY
        override fun chat(request: ChatRequest, auth: Credentials): Flow<ModelEvent> = flow {
            val number = requests.incrementAndGet()
            emit(Events.started("response-$number", "model"))
            emit(Events.text(0, "reply")); emit(Events.end(0)); emit(Events.finished(finish(number)))
        }
    }

    @Test fun attendedStepLimitGrantsFreshBudgetOnContinueAndFollowUpAfterColdOpen() = runBlocking {
        val root = Files.createTempDirectory("chat-paused-budget").toFile()
        val requests = AtomicInteger()
        val toolCalls = AtomicInteger()
        val model = object : ModelProvider {
            override fun executionMode(request: ChatRequest) = ModelExecutionMode.GENERATION_ONLY
            override fun chat(request: ChatRequest, auth: Credentials): Flow<ModelEvent> = flow {
                val n = requests.incrementAndGet()
                emit(Events.started("step-$n", "model"))
                if (n <= 4) {
                    emit(Events.toolStart(0, "call-$n", "host_clock"))
                    emit(Events.toolDelta(0, """{"n":$n}"""))
                    emit(Events.end(0))
                    emit(Events.finished(FinishReason.TOOL_CALLS))
                } else {
                    emit(Events.text(0, "finished after step extensions"))
                    emit(Events.end(0))
                    emit(Events.finished(FinishReason.STOP))
                }
            }
        }
        try {
            val f = fixture(root, toolCalls, model, attendedStepBudget = 2)
            f.owner.open().join()
            f.owner.send("long task").join(); await { !f.owner.state.value.active }
            assertEquals(R.string.chat_paused, f.owner.state.value.notice)
            assertEquals("Step limit", f.owner.state.value.result?.reason)
            assertEquals(2, f.owner.state.value.result?.steps)
            assertEquals(2, requests.get())
            f.close()

            val cold = fixture(root, toolCalls, model, attendedStepBudget = 2)
            cold.owner.open().join()
            val token = requireNotNull(cold.owner.state.value.recovery)
            cold.owner.recover(token, ChatRecoveryAction.CONTINUE, null, false).join()
            await { !cold.owner.state.value.active }
            assertEquals("Step limit", cold.owner.state.value.result?.reason)
            assertEquals(4, cold.owner.state.value.result?.steps)
            assertEquals(4, requests.get())

            cold.owner.send("continue").join()
            await { !cold.owner.state.value.active }
            assertEquals(R.string.chat_complete, cold.owner.state.value.notice)
            assertEquals(5, requests.get())
            assertTrue(cold.failures.toString(), cold.failures.isEmpty())
            cold.close()
        } finally { root.deleteRecursively() }
    }

    @Test fun completedQuestionDoesNotCancelSubsequentApproval() = runBlocking {
        for (decision in listOf(Decision.ALLOW_ONCE, Decision.DENY)) {
            val root = Files.createTempDirectory("chat-next-approval").toFile()
            val executions = AtomicInteger()
            val requests = AtomicInteger()
            val delegate = provider()
            val model = object : ModelProvider {
                override fun executionMode(request: ChatRequest) = ModelExecutionMode.GENERATION_ONLY
                override fun chat(request: ChatRequest, auth: Credentials): Flow<ModelEvent> = flow {
                    if (requests.incrementAndGet() == 1) {
                        emit(Events.started("first", "model")); emit(Events.text(0, "first answer"))
                        emit(Events.end(0)); emit(Events.finished(FinishReason.STOP))
                    } else delegate.chat(request, auth).collect { emit(it) }
                }
            }
            try {
                val fixture = fixture(root, executions, model)
                try {
                    fixture.owner.open().join(); fixture.owner.send("first question").join()
                    await { !fixture.owner.state.value.active }
                    fixture.owner.send("write after first answer").join()
                    await { fixture.owner.state.value.records.values.any { it.pending != null } || !fixture.owner.state.value.active }
                    fixture.owner.latest().join()
                    assertTrue(fixture.failures.toString(), fixture.owner.state.value.active)
                    val record = fixture.owner.state.value.records.values.single()
                    assertNotNull(record.pending); assertEquals(0, executions.get())
                    assertNull(fixture.owner.state.value.checkpoint)
                    fixture.owner.decide(record.callId, record.pending!!.id, decision).join()
                    await { !fixture.owner.state.value.active }
                    assertEquals(if (decision == Decision.ALLOW_ONCE) 1 else 0, executions.get())
                    assertEquals(decision, fixture.host.ledger.get(record.callId)!!.receipts.single().decision)
                    assertEquals(6, fixture.owner.state.value.messages.size)
                    assertTrue(fixture.failures.toString(), fixture.failures.isEmpty())
                } finally { fixture.close() }
            } finally { root.deleteRecursively() }
        }
    }

    @Test fun rejectedContextRecoveryShrinksBeforeGenerationEvenWhenNewWindowWouldFit() = runBlocking {
        for (window in listOf(8192L, 32768L)) {
            val root = Files.createTempDirectory("chat-rejected-context").toFile()
            val requests = mutableListOf<ChatRequest>()
            val model = object : ModelProvider {
                override fun executionMode(request: ChatRequest) = ModelExecutionMode.GENERATION_ONLY
                override fun chat(request: ChatRequest, auth: Credentials): Flow<ModelEvent> = flow {
                    requests += request
                    if (requests.size == 1) {
                        emit(Events.failed(modelError(ModelErrorCode.CONTEXT_TOO_LONG, "window rejected")))
                    } else {
                        emit(Events.started("recovered-${requests.size}", "model"))
                        emit(Events.text(0, if (request.tools.isEmpty()) "summary of earlier answers" else "final answer"))
                        emit(Events.end(0)); emit(Events.finished(FinishReason.STOP))
                    }
                }
            }
            try {
                val first = fixture(root, AtomicInteger(), model)
                first.store.createHistory("session").use { disk ->
                    disk.append(0, listOf(message(Role.USER, textPart("u".repeat(5000))),
                        message(Role.ASSISTANT, textPart("a".repeat(5000)))))
                }
                first.owner.open().join(); first.owner.send("continue goal").join(); await { !first.owner.state.value.active }
                assertEquals(1, requests.size)
                val retries = first.owner.state.value.result!!.retries
                first.close()
                val cold = fixture(root, AtomicInteger(), model)
                try {
                    cold.owner.open().join(); assertEquals(1, requests.size)
                    cold.owner.resume(summaryWindowTokens = window).join(); await { !cold.owner.state.value.active }
                    assertEquals(cold.failures.toString(), R.string.chat_complete, cold.owner.state.value.notice)
                    assertTrue(requests[1].tools.isEmpty())
                    val generation = requests.last()
                    assertTrue(generation.tools.isNotEmpty())
                    val codec = OpenAiChatCodec(OpenAiChatConfig("test", "https://example.invalid/v1", setOf("model")))
                    assertTrue(codec.encode(generation).length < codec.encode(requests.first()).length)
                    assertTrue(256L + codec.encode(generation).toByteArray(Charsets.UTF_8).size + generation.maxOutputTokens!! <= window)
                    assertTrue(cold.owner.state.value.result!!.retries >= retries)
                    assertTrue(cold.failures.toString(), cold.failures.isEmpty())
                } finally { cold.close() }
                val verified = fixture(root, AtomicInteger(), model)
                try {
                    verified.store.openHistory("session").use { disk ->
                        assertEquals(4, disk.snapshot().messages.size)
                        assertEquals("u".repeat(5000), (disk.snapshot().messages.first().parts.single() as ContentPart.Text).text)
                    }
                } finally { verified.close() }
            } finally { root.deleteRecursively() }
        }
    }

    @Test fun contextExceededReadmissionSummarizesBeforeGenerationAcrossColdOpen() = runBlocking {
        for (incomplete in listOf(false, true)) {
            val root = Files.createTempDirectory("chat-context-exceeded").toFile()
            val requests = mutableListOf<ChatRequest>()
            val executions = AtomicInteger()
            val model = object : ModelProvider {
                override fun executionMode(request: ChatRequest) = ModelExecutionMode.GENERATION_ONLY
                override fun chat(request: ChatRequest, auth: Credentials): Flow<ModelEvent> = flow {
                    requests += request
                    emit(Events.started("context-${requests.size}", "model"))
                    if (requests.size == 1) {
                        emit(Events.text(0, "truncated reply")); emit(Events.end(0))
                        if (incomplete) {
                            emit(Events.toolStart(1, "wire", "host_clock"))
                            emit(Events.toolDelta(1, "{")); emit(Events.end(1))
                        }
                        emit(Events.finished(FinishReason.CONTEXT_EXCEEDED))
                    } else {
                        emit(Events.text(0, if (request.tools.isEmpty()) "prior summary" else "final answer"))
                        emit(Events.end(0)); emit(Events.finished(FinishReason.STOP))
                    }
                }
            }
            try {
                val first = fixture(root, executions, model)
                try {
                    first.store.createHistory("session").use { disk ->
                        disk.append(0, listOf(message(Role.USER, textPart("u".repeat(5000))),
                            message(Role.ASSISTANT, textPart("a".repeat(5000)))))
                    }
                    first.owner.open().join(); first.owner.send("continue goal").join()
                    await { !first.owner.state.value.active }
                    assertEquals(1, requests.size)
                    assertEquals("BUDGET", first.owner.state.value.checkpoint!!.pauseClass)
                    assertTrue(first.failures.toString(), first.failures.isEmpty())
                } finally { first.close() }
                val cold = fixture(root, executions, model)
                try {
                    cold.owner.open().join(); assertEquals(1, requests.size)
                    cold.owner.resume(summaryWindowTokens = 32768).join()
                    await { !cold.owner.state.value.active }
                    assertEquals(cold.failures.toString(), R.string.chat_complete, cold.owner.state.value.notice)
                    assertTrue(requests[1].tools.isEmpty())
                    assertTrue(requests.last().tools.isNotEmpty())
                    val codec = OpenAiChatCodec(OpenAiChatConfig("test", "https://example.invalid/v1", setOf("model")))
                    assertTrue(codec.encode(requests.last()).length < codec.encode(requests.first()).length)
                    assertFalse(requests.last().messages.any { m -> m.parts.any { it is ContentPart.ToolCall } })
                    assertEquals(0, executions.get())
                    assertEquals(if (incomplete) 4 else 5, cold.owner.state.value.messages.size)
                    assertEquals("u".repeat(5000), (cold.owner.state.value.messages.first().parts.single() as ContentPart.Text).text)
                    assertTrue(cold.owner.state.value.result!!.steps >= 2)
                    assertTrue(cold.failures.toString(), cold.failures.isEmpty())
                } finally { cold.close() }
            } finally { root.deleteRecursively() }
        }
    }

    @Test fun reasoningOnlyRepliesSurviveRetryAndColdOpenWithoutReplay() = runBlocking {
        for (retrySucceeds in listOf(false, true)) {
            val root = Files.createTempDirectory("chat-reasoning-reply").toFile()
            val requests = mutableListOf<ChatRequest>()
            val model = object : ModelProvider {
                override fun executionMode(request: ChatRequest) = ModelExecutionMode.GENERATION_ONLY
                override fun canReplay(data: ReplayData, targetModel: String) = false
                override fun chat(request: ChatRequest, auth: Credentials): Flow<ModelEvent> = flow {
                    requests += request
                    emit(Events.started("response-${requests.size}", "model"))
                    if (requests.size == 1 || !retrySucceeds) {
                        emit(Events.reasoning(0, "retained reasoning"))
                        emit(Events.end(0, replayData("test", "model", "retained signature")))
                    } else {
                        emit(Events.text(0, "visible answer")); emit(Events.end(0))
                    }
                    emit(Events.finished(FinishReason.STOP))
                }
            }
            try {
                val first = fixture(root, AtomicInteger(), model)
                val replies = try {
                    first.owner.open().join(); first.owner.send("question").join()
                    await { !first.owner.state.value.active }
                    assertEquals(if (retrySucceeds) RunState.COMPLETED else RunState.FAILED, first.owner.state.value.result?.state)
                    assertEquals(2, requests.size)
                    assertTrue(requests.all { request -> request.messages.flatMap { it.parts }.none { it is ContentPart.Reasoning } })
                    assertTrue(first.failures.toString(), first.failures.isEmpty())
                    first.owner.state.value.journal.also { replies ->
                        assertEquals(if (retrySucceeds) 1 else 2, replies.size)
                        replies.forEach { reply ->
                            assertEquals("EMPTY_RESPONSE", reply.reason)
                            assertEquals(R.string.chat_diagnostic_empty, replyReason(reply.reason))
                            val part = reply.partial.parts.single() as ContentPart.Reasoning
                            assertEquals("retained reasoning", part.summary)
                            assertEquals("retained signature", part.replay?.payload)
                        }
                    }
                } finally { first.close() }
                val cold = fixture(root, AtomicInteger(), model)
                try {
                    cold.owner.open().join()
                    assertEquals(replies, cold.owner.state.value.journal)
                    assertTrue(cold.owner.state.value.messages.flatMap { it.parts }.none { it is ContentPart.Reasoning })
                    assertEquals(2, requests.size)
                    assertTrue(cold.failures.toString(), cold.failures.isEmpty())
                } finally { cold.close() }
            } finally { root.deleteRecursively() }
        }
    }

    @Test fun incompleteTruncatedRepliesSurviveColdOpenAndNeverReplay() = runBlocking {
        for (finish in listOf(FinishReason.LENGTH, FinishReason.CONTEXT_EXCEEDED)) {
            val root = Files.createTempDirectory("chat-truncated-reply").toFile()
            val requests = mutableListOf<ChatRequest>()
            val model = object : ModelProvider {
                override fun executionMode(request: ChatRequest) = ModelExecutionMode.GENERATION_ONLY
                override fun chat(request: ChatRequest, auth: Credentials): Flow<ModelEvent> = flow {
                    requests += request; emit(Events.started("truncated-${requests.size}", "model"))
                    if (requests.size == 1) {
                        emit(Events.text(0, "discarded partial reply")); emit(Events.end(0))
                        emit(Events.toolStart(1, "incomplete", "host_clock")); emit(Events.toolDelta(1, "{"))
                        emit(Events.end(1))
                        emit(Events.finished(finish))
                    } else {
                        emit(Events.text(0, "safe answer")); emit(Events.end(0)); emit(Events.finished(FinishReason.STOP))
                    }
                }
            }
            try {
                val first = fixture(root, AtomicInteger(), model)
                first.owner.open().join(); first.owner.send("question").join(); await { !first.owner.state.value.active }
                val reply = first.owner.state.value.journal.single()
                assertEquals(finish.name, reply.reason)
                assertEquals(if (finish == FinishReason.LENGTH) R.string.chat_reply_length else R.string.chat_reply_context,
                    replyReason(reply.reason))
                assertEquals(1, first.owner.state.value.messages.size)
                assertTrue(first.failures.toString(), first.failures.isEmpty()); first.close()
                val cold = fixture(root, AtomicInteger(), model)
                try {
                    cold.owner.open().join(); assertEquals(reply.requestId, cold.owner.state.value.journal.single().requestId)
                    cold.owner.send("new question").join(); await { !cold.owner.state.value.active }
                    assertEquals(R.string.chat_complete, cold.owner.state.value.notice)
                    assertFalse(requests.last().messages.any { message -> message.parts.any { part ->
                        part is ContentPart.ToolCall || part is ContentPart.Text && part.text.contains("discarded partial")
                    } })
                    assertTrue(cold.failures.toString(), cold.failures.isEmpty())
                } finally { cold.close() }
            } finally { root.deleteRecursively() }
        }
    }

    @Test fun realLoopApprovesThroughHostApiAndPersistsAcrossReopen() = runBlocking {
        val root = Files.createTempDirectory("chat24-").toFile(); val count = AtomicInteger()
        try {
            val f = fixture(root, count, provider())
            f.owner.open().join(); f.owner.send("goal").join()
            await { f.owner.state.value.records.values.any { it.pending != null } }
            val record = f.owner.state.value.records.values.single()
            assertEquals(0, count.get()); assertTrue(showApproval(record)); assertEquals(R.string.chat_tool_approval, toolState(record))
            f.owner.decide(record.callId, record.pending!!.id, Decision.ALLOW_ONCE).join()
            await { !f.owner.state.value.active }
            assertEquals(1, count.get()); assertTrue(f.failures.toString(), f.failures.isEmpty())
            assertEquals(Decision.ALLOW_ONCE, f.host.ledger.get(record.callId)!!.receipts.single().decision)
            assertTrue(f.owner.state.value.messages.last().parts.filterIsInstance<ContentPart.Text>().single().text.contains("hello"))
            val session = f.owner.state.value.sessionId
            f.close()
            val reopened = fixture(root, count, provider(false)); reopened.owner.open().join()
            assertEquals(session, reopened.owner.state.value.sessionId)
            assertEquals(4, reopened.owner.state.value.messages.size); assertEquals(1, count.get())
            reopened.close()
        } finally { root.deleteRecursively() }
    }
    @Test fun rejectionRecordsReceiptAndDoesNotExecute() = runBlocking {
        val root = Files.createTempDirectory("chat24-").toFile(); val count = AtomicInteger()
        try {
            val f = fixture(root, count, provider()); f.owner.open().join(); f.owner.send("goal").join()
            await { f.owner.state.value.records.values.any { it.pending != null } }
            val record = f.owner.state.value.records.values.single()
            f.owner.decide(record.callId, record.pending!!.id, Decision.DENY).join(); await { !f.owner.state.value.active }
            assertEquals(0, count.get()); assertEquals(Status.REJECTED, f.host.ledger.get(record.callId)!!.state)
            assertEquals(Decision.DENY, f.host.ledger.get(record.callId)!!.receipts.single().decision)
            assertTrue(f.failures.toString(), f.failures.isEmpty()); f.close()
        } finally { root.deleteRecursively() }
    }
    @Test fun storedApprovalSurvivesColdOpenAndUsesOriginalCallForBothDecisions() = runBlocking {
        for (decision in listOf(Decision.ALLOW_ONCE, Decision.DENY)) {
            val root = Files.createTempDirectory("chat24-").toFile(); val count = AtomicInteger()
            try {
                val completed = fixture(root, count, provider(false))
                completed.store.createHistory("session").close()
                completed.owner.open().join(); completed.owner.send("earlier question").join()
                await { !completed.owner.state.value.active }
                assertEquals(R.string.chat_complete, completed.owner.state.value.notice)
                completed.close()
                val seed = fixture(root, count, provider(false))
                val d = seed.host.catalog.freeze("old-run").getValue("host_clock")
                val binding = callBinding("test", "request", "response", 0, "wire")
                seed.store.openHistory("session").use { history ->
                    val chain = history.chatTaskChainId()
                    history.append(history.revision(), listOf(message(Role.USER, textPart("goal"))))
                    history.prepareStep(history.revision(), RunIdentity(chain, "session", "old-run"), "step",
                        message(Role.ASSISTANT, toolCallPart(binding, d.modelName, "{}")))
                    val input = InvocationInput(BindingValue.copyOf(binding), chain, "session", "old-run", "step", 0,
                        "{}", d, false, Risk.WRITE)
                    assertTrue(seed.host.prepare(input) is Mutation.Applied)
                }
                val original = seed.host.ledger.get(binding.callId)!!
                seed.close()
                val presence = RecordingPresence()
                val cold = fixture(root, count, provider(false), presence = presence); cold.owner.open().join()
                assertTrue(presence.events.isEmpty())
                assertEquals(original, cold.host.ledger.get(binding.callId)); assertEquals(0, count.get())
                assertTrue(cold.owner.state.value.pending)
                assertTrue(showApproval(cold.owner.state.value.records.getValue(binding.callId)))
                assertEquals(R.string.chat_tool_approval, toolState(cold.owner.state.value.records[binding.callId]))
                cold.owner.decide(binding.callId, original.pending!!.id, decision).join()
                await { !cold.owner.state.value.active }
                assertEquals(ChatTaskProgress.Model, presence.events.first().second)
                assertNull(presence.events.last().second)
                assertEquals(if (decision == Decision.DENY) 0 else 1, count.get())
                assertEquals(decision, cold.host.ledger.get(binding.callId)!!.receipts.single().decision)
                assertFalse(cold.owner.state.value.pending)
                assertEquals(5, cold.owner.state.value.messages.size)
                assertTrue(cold.failures.toString(), cold.failures.isEmpty()); cold.close()
            } finally { root.deleteRecursively() }
        }
    }
    @Test fun coldApprovalPreservesStructuredAndOversizedOutputAndOriginalRetrievalAlias() = runBlocking {
        for (large in listOf(false, true)) {
            val root = Files.createTempDirectory("chat-cold-output").toFile()
            val count = AtomicInteger()
            val payload = ToolResult(if (large) "x".repeat(68000) else "done",
                structured = Json.parseToJsonElement("""{"ok":true}"""), effect = ToolEffect.APPLIED)
            val write = tool(count, payload)
            try {
                val live = File(root, "live").also { it.mkdir() }
                val saved = File(root, "saved").also { it.mkdir() }
                val seed = fixture(live, count, provider(), write)
                // Aliases collide only in the original process. Capture the real pending transaction
                // before stopping its owner, so teardown cannot inject cancellation into the copy.
                seed.host.catalog.registerHost("host/blob/read", "1", write)
                seed.owner.open().join(); seed.owner.send("goal").join()
                await { seed.owner.state.value.records.values.any { it.pending != null } }
                val original = seed.owner.state.value.records.values.single()
                val run = original.input.runId
                val reader = seed.host.catalog.frozen(run)!!.values.single { it.toolKey == "host/blob_read" }
                assertNotEquals("host_blob_read", reader.modelName)
                BundledSQLiteDriver().open(File(live, AgentDatabase.FILE_NAME).path).use { db ->
                    db.prepare("VACUUM INTO ?").use {
                        it.bindText(1, File(saved, AgentDatabase.FILE_NAME).path); it.step()
                    }
                }
                seed.close()
                val cold = fixture(saved, count, provider(), write)
                cold.owner.open().join()
                val request = cold.host.ledger.get(original.callId)!!.pending!!
                assertEquals(reader, cold.host.catalog.definition(run, reader.modelName))
                cold.owner.decide(original.callId, request.id, Decision.ALLOW_ONCE).join()
                await { !cold.owner.state.value.active }
                val record = cold.host.ledger.get(original.callId)!!
                assertEquals(Status.SUCCEEDED, record.state)
                val result = requireNotNull(record.result)
                assertEquals(Effect.APPLIED, result.effect)
                assertEquals(1, record.receipts.size)
                assertEquals(1, count.get())
                val part = cold.owner.state.value.messages.last().parts.single() as ContentPart.ToolResult
                assertEquals(ModelResultText.encode(result.status, result.effect, result.text), part.text)
                assertFalse(part.isError)
                assertTrue(part.text.contains(if (large) "Retrieve with ${reader.modelName}(" else "[structured JSON]"))
                val raw = requireNotNull(result.output).raw
                assertEquals(raw, cold.host.ledger.readBlob(run, raw.id, 0).first)
                cold.owner.send("again").join()
                await { cold.owner.state.value.records.values.any { it.pending != null } }
                val next = cold.owner.state.value.records.values.single { it.pending != null }
                cold.owner.decide(next.callId, next.pending!!.id, Decision.ALLOW_ONCE).join()
                await { !cold.owner.state.value.active }
                assertEquals(2, count.get()); assertEquals(Status.SUCCEEDED, cold.host.ledger.get(next.callId)!!.state)
                assertTrue(cold.failures.toString(), cold.failures.isEmpty()); cold.close()
            } finally { root.deleteRecursively() }
        }
    }

    @Test fun failedApprovalWriteSettlesWithoutWorkerOrUncaughtFailure() = runBlocking {
        for (stage in listOf(SqliteWriteStage.BEFORE_COMMIT, SqliteWriteStage.AFTER_COMMIT)) {
            val root = Files.createTempDirectory("chat-write-failure").toFile()
            val inject = java.util.concurrent.atomic.AtomicBoolean(false)
            val count = AtomicInteger()
            val fixture = fixture(root, count, provider()) {
                if (it == stage && inject.compareAndSet(true, false)) error("Injected approval write failure")
            }
            try {
                val owner = fixture.owner
                owner.open().join(); owner.send("goal").join()
                await { owner.state.value.records.values.any { it.pending != null } }
                val record = owner.state.value.records.values.single()
                inject.set(true); owner.decide(record.callId, record.pending!!.id, Decision.ALLOW_ONCE).join()
                await { !owner.state.value.active }
                assertFalse(inject.get()); assertEquals(0, count.get()); assertNotNull(owner.state.value.error)
                assertTrue(fixture.host.submissionsClosed)
            } finally { fixture.close(); root.deleteRecursively() }
        }
    }

    @Test fun lateToolExitPublishesRecoveryOnIdleChat() = runBlocking {
        val root = Files.createTempDirectory("chat-late-recovery").toFile()
        val entered = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        val write = object : Tool {
            override val id = "write"
            override val spec = ToolSpec(id, "test write", schema, risk = ToolRisk.WRITE)
            override suspend fun call(args: JsonObject, env: ToolEnv): ToolResult {
                withContext(NonCancellable) { entered.complete(Unit); release.await() }
                return ToolResult("late", effect = ToolEffect.UNKNOWN)
            }
        }
        val fixture = fixture(root, AtomicInteger(), provider(), write)
        try {
            val owner = fixture.owner
            owner.open().join(); owner.send("goal").join()
            await { owner.state.value.records.values.any { it.pending != null } }
            val record = owner.state.value.records.values.single()
            owner.decide(record.callId, record.pending!!.id, Decision.ALLOW_ONCE).join()
            withTimeout(10_000) { entered.await() }
            owner.stop().join(); await { !owner.state.value.active }
            assertNull(owner.state.value.recoveries[record.callId])
            release.complete(Unit); fixture.host.awaitObservedExit(record.callId)
            assertTrue(fixture.host.ledger.pendingRecoveries().isEmpty())
            await { owner.state.value.records.getValue(record.callId).instance?.state == InstanceState.EXIT_CONFIRMED }
            assertTrue(owner.state.value.recoveries.isEmpty())
            assertFalse(owner.state.value.active)
        } finally { release.complete(Unit); fixture.close(); root.deleteRecursively() }
    }

    @Test fun completedTextTasksReleaseBothRunDirectories() = runBlocking {
        val root = Files.createTempDirectory("chat-catalog-lifetime").toFile()
        try {
            val f = fixture(root, AtomicInteger(), provider(false)); f.owner.open().join()
            repeat(24) {
                f.owner.send("question $it").join(); await { !f.owner.state.value.active }
                assertEquals(R.string.chat_complete, f.owner.state.value.notice)
            }
            f.owner.newSession().join()
            assertEquals(0, f.host.catalog.frozenRunCount)
            assertEquals(0, f.host.catalog.gate.frozenRunCount)
            f.close()
        } finally { root.deleteRecursively() }
    }

    @Test fun parallelUnknownResultRenewsInlineApprovalWithoutLosingTheCall() = runBlocking {
        for (decision in listOf(Decision.DENY, Decision.ALLOW_ONCE)) {
            val root = Files.createTempDirectory("chat-renewal").toFile()
            val count = AtomicInteger()
            val release = CompletableDeferred<Unit>()
            val parallelTool = object : Tool {
                override val id = "write"
                override val spec = ToolSpec(id, "test write", schema, risk = ToolRisk.WRITE, parallelSafe = true, timeoutMs = 30_000)
                override suspend fun call(args: JsonObject, env: ToolEnv): ToolResult = if (count.incrementAndGet() == 1) {
                    release.await(); ToolResult("interrupted", isError = true, effect = ToolEffect.UNKNOWN)
                } else ToolResult("done", effect = ToolEffect.APPLIED)
            }
            val fixture = fixture(root, count, provider(calls = 2), parallelTool)
            try {
                val owner = fixture.owner
                owner.open().join(); owner.send("two writes").join()
                suspend fun pending(order: Int): InvocationRecord {
                    await { owner.state.value.records.values.any { it.pending != null && it.input.callOrder == order } }
                    return owner.state.value.records.values.single { it.input.callOrder == order }
                }
                val first = pending(0)
                owner.decide(first.callId, first.pending!!.id, Decision.ALLOW_ONCE).join()
                val second = pending(1)
                val oldId = second.pending!!.id
                release.complete(Unit)
                await { fixture.host.ledger.get(first.callId)?.instance?.state == InstanceState.EXIT_CONFIRMED }
                owner.decide(second.callId, oldId, decision).join()
                await { !owner.state.value.active }
                val final = requireNotNull(fixture.host.ledger.get(second.callId))
                assertEquals(oldId, final.receipts.single().request.id)
                assertEquals(decision, final.receipts.single().decision)
                assertEquals(if (decision == Decision.DENY) Status.REJECTED else Status.SUCCEEDED, final.state)
                assertEquals(if (decision == Decision.DENY) 1 else 2, count.get())
                assertEquals(R.string.chat_complete, owner.state.value.notice)
            } finally { release.complete(Unit); fixture.close(); root.deleteRecursively() }
        }
    }

    @Test fun validatedStreamingAppearsBeforeFinishAndCancellationSettlesOwner() = runBlocking {
        val root = Files.createTempDirectory("chat24-").toFile(); val hold = CompletableDeferred<Unit>()
        try {
            val f = fixture(root, AtomicInteger(), provider(false, hold)); f.owner.open().join(); f.owner.send("goal").join()
            await { f.owner.state.value.draft == "hello" }
            assertTrue(f.owner.state.value.active); assertEquals(1, f.owner.state.value.messages.size)
            f.owner.stop().join(); await { !f.owner.state.value.active }
            assertEquals(R.string.chat_stopped, f.owner.state.value.notice); assertEquals("", f.owner.state.value.draft)
            f.close()
        } finally { root.deleteRecursively() }
    }
    @Test fun historyPagingAndNewSessionStaySeparate() = runBlocking {
        val root = Files.createTempDirectory("chat24-").toFile()
        try {
            val f = fixture(root, AtomicInteger(), provider(false))
            f.store.createHistory("session").use { h -> repeat(85) { h.append(h.revision(), listOf(message(Role.USER, textPart("message-$it")))) } }
            f.owner.open().join(); assertEquals(40, f.owner.state.value.messages.size)
            f.owner.older().join(); assertEquals("message-5", (f.owner.state.value.messages.first().parts.single() as ContentPart.Text).text)
            f.owner.newSession().join(); assertTrue(f.owner.state.value.messages.isEmpty())
            f.owner.select("session").join(); assertEquals(40, f.owner.state.value.messages.size)
            f.close()
        } finally { root.deleteRecursively() }
    }
    @Test fun staleUiApprovalCannotGrantAndUnattendedNeverShowsActions() = runBlocking {
        val root = Files.createTempDirectory("chat24-").toFile(); val count = AtomicInteger()
        try {
            val f = fixture(root, count, provider()); f.owner.open().join(); f.owner.send("goal").join()
            await { f.owner.state.value.records.values.any { it.pending != null } }
            val record = f.owner.state.value.records.values.single()
            assertFalse(showApproval(record.copy(input = record.input.copy(unattended = true))))
            f.owner.decide(record.callId, "stale-id", Decision.ALLOW_ONCE).join()
            assertEquals(record.pending, f.host.ledger.get(record.callId)!!.pending)
            assertEquals(0, count.get()); assertNotNull(f.owner.state.value.error)
            f.owner.stop().join(); await { !f.owner.state.value.active }
            assertEquals(Status.CANCELLED, f.host.ledger.get(record.callId)!!.state)
            assertNull(f.host.ledger.get(record.callId)!!.instance)
            f.close()
        } finally { root.deleteRecursively() }
    }

    @Test fun hotUpdatedDefinitionAdoptsSmoothlyAndRevokedDefinitionRejects() = runBlocking {
        val root = Files.createTempDirectory("chat24-").toFile(); val count = AtomicInteger()
        try {
            val f = fixture(root, count, provider()); f.owner.open().join(); f.owner.send("goal").join()
            await { f.owner.state.value.records.values.any { it.pending != null } }
            val original = f.owner.state.value.records.values.single()
            f.host.catalog.registerHost("host/clock", "2", tool(count))
            f.owner.decide(original.callId, original.pending!!.id, Decision.ALLOW_ONCE).join()
            await { !f.owner.state.value.active }
            assertEquals(1, count.get())
            assertEquals(Status.SUCCEEDED, f.host.ledger.get(original.callId)!!.state)
            f.close()
        } finally { root.deleteRecursively() }
    }

}
