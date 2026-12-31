package io.github.bytejuno.thetacore.agent.ledger

import androidx.sqlite.driver.bundled.BundledSQLiteDriver
import io.github.bytejuno.thetacore.agent.protocol.callBinding
import io.github.bytejuno.thetacore.agent.run.SqliteRunHistory
import java.nio.file.Files
import kotlin.test.*
import org.junit.Test

class ComposerInvocationTest {
    @Test fun failedFirstCallLeavesQuickEditorUsableUntilRetry() = checkFirstCall(SqliteWriteStage.BEFORE_COMMIT)
    @Test fun interruptedPublishRecoversBothTargetAndCall() = checkFirstCall(SqliteWriteStage.AFTER_COMMIT)

    private fun checkFirstCall(stage: SqliteWriteStage) {
        val dir = Files.createTempDirectory("composer-call")
        val file = dir.resolve(AgentDatabase.FILE_NAME)
        try {
            val id = AgentDatabase.open(file, BundledSQLiteDriver()).use { db ->
                val metadata = SessionMetadataStore(db)
                SqliteRunHistory.create(db, "existing").close()
                metadata.selectChat("existing")
                val editor = metadata.newComposer(quick = true)
                var inject = false
                SqliteInvocationStore.open(db) { if (inject && it == stage) error("interrupted") }.use { store ->
                    val gate = DefinitionGate()
                    val tool = definition()
                    gate.install(tool)
                    gate.freezeRun("run", listOf(tool))
                    val ledger = InvocationLedger(store, gate, ArgumentsValidator { _, _ -> true })
                    ledger.recoverColdStart("first")
                    val input = InvocationInput(BindingValue.copyOf(callBinding("provider", "request", null, 0, "wire")),
                        "chain", editor, "run", "step", 0, "{}", tool, false, Risk.READ, false)
                    inject = true
                    val failed = assertIs<Mutation.StorageFailure>(ledger.recordInvocation(input))
                    assertEquals(stage == SqliteWriteStage.AFTER_COMMIT, failed.uncertain)
                    if (!failed.uncertain) {
                        assertFalse(metadata.hasSession(editor))
                        assertTrue(metadata.isQuickDraft(editor))
                        assertTrue(store.records().isEmpty())
                        assertEquals("existing", metadata.selectedChat())
                        inject = false
                        assertIs<Mutation.Applied>(ledger.recordInvocation(input))
                        assertTrue(metadata.hasSession(editor))
                        assertFalse(editor in db.emptyComposers)
                        assertIs<Mutation.AlreadyApplied>(ledger.recordInvocation(input))
                    }
                }
                editor
            }
            AgentDatabase.open(file, BundledSQLiteDriver()).use { db ->
                val metadata = SessionMetadataStore(db)
                assertTrue(metadata.hasSession(id))
                assertTrue(metadata.isQuickDraft(id))
                assertEquals("existing", metadata.selectedChat())
                assertEquals(listOf("existing"), db.sessionIds())
                SqliteRunHistory.open(db, id).close()
                SqliteInvocationStore.open(db).use { store ->
                    assertEquals(id, store.records().single().input.sessionId)
                }
            }
        } finally { dir.toFile().deleteRecursively() }
    }
}
