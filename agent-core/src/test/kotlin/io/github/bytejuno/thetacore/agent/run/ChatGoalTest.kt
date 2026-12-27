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

    @Test fun goalPersistsWithoutChangingTranscriptOrLeakingToAnotherSession() {
        val path = folder.root.toPath().resolve(AgentDatabase.FILE_NAME)
        val goal = ChatGoal("Ship", "CI passes", "Tests running")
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
                val done = goal.copy(phase = GoalPhase.COMPLETED, evidence = "CI #12 green")
                disk.replaceChatGoal(paused, done)
                assertEquals(done, disk.chatGoal())
                disk.replaceChatGoal(done, null)
                assertNull(disk.chatGoal())
                assertTrue(disk.snapshot().messages.isEmpty())
            }
        }
    }
}
