package io.github.bytejuno.thetacore.agent.run

import androidx.sqlite.driver.bundled.BundledSQLiteDriver
import io.github.bytejuno.thetacore.agent.ledger.AgentDatabase
import io.github.bytejuno.thetacore.agent.protocol.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import kotlin.test.*

class ChatGoalTest {
    @get:Rule val folder = TemporaryFolder()

    @Test fun goalDraftValidationMatchesPersistedLimitsIncludingSurrogatePairs() {
        val limit = "会".repeat(1022) + "📅"
        assertTrue(ChatGoal.isValidField(limit))
        assertEquals(limit, ChatGoal(limit, "OK").objective)
        for (bad in listOf(limit + "字", limit.dropLast(1), "\uDC00")) {
            assertFalse(ChatGoal.isValidField(bad))
            assertFailsWith<IllegalArgumentException> { ChatGoal(bad, "OK") }
        }
        val outline = "task".padEnd(3400)
        assertNotNull(GoalPlan.parse(outline))
        assertNull(GoalPlan.parse(outline + " "))
    }

    @Test fun roundAndAnswerAreBoundToTheSameDurableAdmission() {
        val path = folder.root.toPath().resolve(AgentDatabase.FILE_NAME)
        val event = java.util.UUID.randomUUID().toString()
        val point = GoalCheckpoint(event, "run", 2, setOf("progress"), "provider", "model", "project", 42L)
        val goal = ChatGoal("Ship", "CI passes")
        AgentDatabase.open(path, BundledSQLiteDriver()).use { db ->
            SqliteRunHistory.create(db, "session").use { disk ->
                disk.replaceChatGoal(null, goal)
                val chain = disk.chatTaskChainId()
                disk.saveChatContext(ChatTaskContext(chain, goal.objective, 0))
                val input = message(Role.USER, textPart("continue"), taskEventId = event)
                val identity = RunIdentity(chain, "session", "run")
                assertFailsWith<IllegalArgumentException> {
                    disk.appendChatInput(0, input, identity, goalRound = point.copy(runId = "other"))
                }
                assertNull(disk.goalCheckpoint())
                disk.appendChatInput(0, input, identity, goalRound = point)
            }
        }
        AgentDatabase.open(path, BundledSQLiteDriver()).use { db ->
            SqliteRunHistory.open(db, "session").use { disk ->
                assertEquals(point, disk.goalCheckpoint())
                disk.appendChatAnswer(1, message(Role.ASSISTANT, textPart("GOAL_NEXT: test")),
                    RunAccounting("session", disk.chatTaskChainId(), "run", 1, 0, false), true, "model")
            }
        }
        AgentDatabase.open(path, BundledSQLiteDriver()).use { db ->
            SqliteRunHistory.open(db, "session").use { disk ->
                val saved = assertNotNull(disk.goalCheckpoint())
                assertEquals(point.copy(answerRevision = 2L), saved)
                assertFailsWith<IllegalStateException> { disk.dismissGoalCheckpoint(point) }
                disk.dismissGoalCheckpoint(saved)
                assertNull(disk.goalCheckpoint())
                assertEquals(goal, disk.chatGoal())
                assertEquals(2, disk.snapshot().messages.size)
            }
        }
    }

    @Test fun checklistDerivesParentCompletionWithoutDoubleCountingOrGrantingCompletion() {
        val items = assertNotNull(GoalPlan.parse("Build\n  [x] Compile\n  Test\nPublish"))
        assertEquals(3, GoalPlan.leaves(items).size)
        assertEquals(1, GoalPlan.leaves(items).count { it.done })
        assertFalse(items.first().done)
        val next = GoalPlan.toggle(items, 2)
        assertTrue(next.first().done)
        assertTrue(GoalPlan.toggle(next, 0).none { it.done })
        assertEquals(next, GoalPlan.parse(GoalPlan.render(next)))
        assertFalse(GoalPlan.toggle(items, 0).last().done)
        assertNull(GoalPlan.parse("  orphan"))
        assertNull(GoalPlan.parse("a".repeat(121)))
        assertNull(GoalPlan.parse("task\n".repeat(25)))
        assertTrue(ChatGoal("Build", "Tests pass", plan = next).guidance().contains("[x] Test"))
        assertFailsWith<IllegalArgumentException> { ChatGoal("Build", "Tests pass", phase = GoalPhase.COMPLETED, plan = next) }
        assertFailsWith<IllegalArgumentException> {
            ChatGoal("Build", "Tests pass", evidence = "passed", phase = GoalPhase.COMPLETED, plan = next)
        }
    }

    @Test fun goalPersistsWithoutChangingTranscriptOrLeakingToAnotherSession() {
        val path = folder.root.toPath().resolve(AgentDatabase.FILE_NAME)
        val goal = ChatGoal("Ship", "CI passes", "Tests running", plan = requireNotNull(GoalPlan.parse("Build\n  [x] Compile\n  Test")))
        AgentDatabase.open(path, BundledSQLiteDriver()).use { db ->
            SqliteRunHistory.create(db, "first").use { disk ->
                val revision = disk.revision()
                disk.replaceChatGoal(null, goal)
                assertEquals(revision, disk.revision())
                assertFailsWith<IllegalStateException> { disk.replaceChatGoal(null, goal) }
            }
            SqliteRunHistory.create(db, "second").use { assertNull(it.chatGoal()) }
        }
        AgentDatabase.open(path, BundledSQLiteDriver()).use { db ->
            SqliteRunHistory.open(db, "first").use { disk ->
                assertEquals(goal, disk.chatGoal())
                val paused = goal.copy(phase = GoalPhase.PAUSED)
                disk.replaceChatGoal(goal, paused)
                assertTrue(disk.chatGoal()!!.guidance().isEmpty())
                assertFailsWith<IllegalArgumentException> { goal.copy(phase = GoalPhase.COMPLETED) }
                val done = goal.copy(phase = GoalPhase.COMPLETED, evidence = "CI #12 green", plan = GoalPlan.toggle(goal.plan, 2))
                disk.replaceChatGoal(paused, done)
                assertEquals(done, disk.chatGoal())
                disk.replaceChatGoal(done, null)
                assertNull(disk.chatGoal())
                assertTrue(disk.snapshot().messages.isEmpty())
            }
        }
    }
}
