package io.github.bytejuno.thetacore.agent.run

import androidx.sqlite.driver.bundled.BundledSQLiteDriver
import io.github.bytejuno.thetacore.agent.ledger.*
import io.github.bytejuno.thetacore.agent.protocol.*
import kotlinx.coroutines.runBlocking
import org.junit.Test
import java.io.IOException
import java.nio.file.Files
import kotlin.test.*

class ChatForkHistoryTest {
    private fun user(text: String) = message(Role.USER, textPart(text))

    @Test fun callResultPairsAndOpaqueReplaySurviveBatchBoundaries() {
        val path = Files.createTempDirectory("fork-replay").resolve("agent.db")
        val binding = callBinding("provider", "request", "response", 0, "wire")
        val replay = replayData("opaque-protocol", "model", " raw \\ \"\n原样😀 ")
        val messages = freezeMessages(listOf(user("goal"),
            message(Role.ASSISTANT, reasoningPart("reason", replay), toolCallPart(binding, "tool", " { } ", replay)),
            message(Role.TOOL, object : ContentPart.ToolResult by toolResultPart(binding.callId, "result") {
                override val replay = replay
            }),
            user("next")))
        AgentDatabase.open(path, BundledSQLiteDriver()).use { db ->
            SqliteRunHistory.create(db, "fork").use { fork ->
                fork.appendChatFork(messages, RunIdentity("fork", "fork", "run"), ChatTaskContext("fork", "next", 3))
                val pair = fork.page(fork.recent(1).older, 1)
                assertEquals(messages.subList(1, 3), pair.messages)
                validateHistory(pair.messages)
                assertEquals(messages.take(1), fork.page(pair.older, 1).messages)
                assertEquals(messages, fork.runSnapshot().messages)
                assertEquals(3, fork.revision())
            }
        }
        AgentDatabase.open(path, BundledSQLiteDriver()).use { db ->
            SqliteRunHistory.open(db, "fork").use { assertEquals(messages, it.runSnapshot().messages) }
        }
    }

    @Test fun interruptedImportCommitsAllBatchesAndRecoveryIdentityOrNone() {
        for (stage in listOf(HistoryWriteStage.AFTER_VALUE, HistoryWriteStage.BEFORE_COMMIT, HistoryWriteStage.AFTER_COMMIT)) {
            val path = Files.createTempDirectory("fork-atomic").resolve("agent.db")
            val identity = RunIdentity("fork", "fork", "run")
            val messages = List(3) { user("message-$it") }
            AgentDatabase.open(path, BundledSQLiteDriver()).use { db ->
                SqliteRunHistory.create(db, "fork").close()
                SqliteRunHistory.open(db, "fork") {
                    if (it.stage == stage && (if (stage == HistoryWriteStage.AFTER_VALUE) it.file == "batches/2" else it.file == "fork"))
                        throw IOException("injected fork interruption")
                }.use { fork ->
                    assertFailsWith<HistoryStorageException> {
                        fork.appendChatFork(messages, identity, ChatTaskContext("fork", "goal", 2))
                    }
                }
            }
            AgentDatabase.open(path, BundledSQLiteDriver()).use { db ->
                SqliteRunHistory.open(db, "fork").use { fork ->
                    if (stage == HistoryWriteStage.AFTER_COMMIT) {
                        assertEquals(messages, fork.runSnapshot().messages)
                        assertEquals(identity, fork.chatRecoveryIdentity())
                        assertEquals(2, fork.chatContext()!!.priorMessageCount)
                        assertEquals(RunState.PAUSED, fork.chatResult()!!.state)
                    } else {
                        assertEquals(0, fork.revision())
                        assertTrue(fork.runSnapshot().messages.isEmpty())
                        assertNull(fork.chatRecoveryIdentity())
                        assertNull(fork.chatContext())
                        assertNull(fork.chatResult())
                        assertFalse(fork.hasValue("batches/1"))
                    }
                }
            }
        }
    }

    @Test fun oversizedAtomicPairAndDuplicateCallsRollbackWithoutRelaxingReadLimit() {
        val binding = callBinding("p", "request", "response", 0, "wire")
        fun pair(text: String) = listOf(message(Role.ASSISTANT, toolCallPart(binding, "tool", "{}")),
            message(Role.TOOL, toolResultPart(binding.callId, text)))
        // Escaping expands these control bytes past the existing encoded 8 MiB ceiling.
        for (suffix in listOf(pair("\u0000".repeat(1_500_000)), pair("done") + pair("done"), pair("done").take(1))) {
            val path = Files.createTempDirectory("fork-reject").resolve("agent.db")
            AgentDatabase.open(path, BundledSQLiteDriver()).use { db ->
                SqliteRunHistory.create(db, "fork").use { fork ->
                    assertFailsWith<HistoryStorageException> {
                        fork.appendChatFork(listOf(user("goal")) + suffix, RunIdentity("fork", "fork", "run"),
                            ChatTaskContext("fork", "goal", 0))
                    }
                }
            }
            AgentDatabase.open(path, BundledSQLiteDriver()).use { db ->
                SqliteRunHistory.open(db, "fork").use {
                    assertEquals(0, it.revision())
                    assertTrue(it.runSnapshot().messages.isEmpty())
                    assertNull(it.chatRecoveryIdentity())
                }
            }
        }
    }

    @Test fun historyBeyondEightMiBPagesReopensAndSummarizesWithoutChangingSource() = runBlocking {
        val path = Files.createTempDirectory("fork-large").resolve("agent.db")
        val identity = RunIdentity("fork", "fork", "run")
        var originalDigest = ""
        AgentDatabase.open(path, BundledSQLiteDriver()).use { db ->
            SqliteRunHistory.create(db, "source").use { source ->
                repeat(18) { source.append(source.revision(), listOf(user("old-$it".padEnd(500_000, 'x')))) }
                source.append(source.revision(), listOf(user("goal")))
                assertTrue(source.io().bytesWritten > MAX_RUNTIME_BATCH_BYTES)
                val original = source.runSnapshot()
                originalDigest = sourceDigest(original.messages)
                SqliteRunHistory.create(db, "fork").use { fork ->
                    fork.appendChatFork(original.messages, identity, ChatTaskContext("fork", "goal", 18))
                    assertEquals(originalDigest, sourceDigest(fork.runSnapshot().messages))
                    assertEquals(identity, fork.chatRecoveryIdentity())
                    val page = fork.recent(1)
                    assertEquals(listOf(user("goal")), page.messages)
                    assertNotNull(page.older)
                    assertEquals(listOf(user("old-17".padEnd(500_000, 'x'))), fork.page(page.older, 1).messages)
                }
                assertEquals(original.revision, source.revision())
                assertEquals(originalDigest, sourceDigest(source.runSnapshot().messages))
            }
        }
        AgentDatabase.open(path, BundledSQLiteDriver()).use { db ->
            SqliteRunHistory.open(db, "fork").use { fork ->
                assertEquals(identity, fork.chatRecoveryIdentity())
                assertEquals(originalDigest, sourceDigest(fork.runSnapshot().messages))
                val f = RunFixture()
                val provider = ScriptProvider(listOf(answer("continued")))
                val summarizer = ScriptProvider(List(100) { answer("prior work retained") })
                val budget = ContextBudget({ request -> request.messages.sumOf { m ->
                    m.parts.sumOf { (it as ContentPart.Text).text.length.toLong() }
                } }, { 20_000_000 })
                val summary = SummaryModel(ModelTarget("summary", summarizer, Credentials { "test" }),
                    chatRequest("m") { toolChoice = ToolChoice.None; maxOutputTokens = 100 }, budget)
                val result = AgentRunLoop(identity, ModelTarget("provider", provider, Credentials { "test" }),
                    f.request(), fork, LedgerToolExecutor(f.ledger, f.gate, f.definitions, f.bridge,
                        RunApprovals { Decision.ALLOW_ONCE }), budget = budget,
                    contextPolicy = ContextPolicy("goal", 18, summary)).run()
                assertEquals(RunState.COMPLETED, result.state)
                assertTrue(summarizer.requests.size > 1)
                summarizer.requests.forEach { assertTrue(summary.memoryLimit.admits(it.messages)) }
                assertTrue(RequestViewLimit().admits(provider.requests.single().messages))
                assertEquals(18, fork.loadView()!!.sourceCount)
                assertEquals(20, fork.runSnapshot().messages.size)
            }
            SqliteRunHistory.open(db, "source").use {
                assertEquals(19, it.revision())
                assertEquals(originalDigest, sourceDigest(it.runSnapshot().messages))
            }
        }
    }
}
