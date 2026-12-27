package io.github.bytejuno.thetacore.agent.run

import androidx.sqlite.driver.bundled.BundledSQLiteDriver
import io.github.bytejuno.thetacore.agent.ledger.AgentDatabase
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import kotlin.test.*

class ChatGoalTest {
    @get:Rule val folder = TemporaryFolder()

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
