package io.github.bytejuno.thetacore.agent.run

import io.github.bytejuno.thetacore.agent.ledger.Durability
import io.github.bytejuno.thetacore.agent.protocol.*
import org.junit.Test
import java.nio.file.Files
import kotlin.test.*

class StoredRunJournalTest {
    private val durability = Durability.PROCESS_CRASH_ONLY

    @Test fun tokenPagesKeepRequestBoundariesAndExcludeAuxiliaryUsageFromContextAfterReopen() {
        val root = Files.createTempDirectory("journal-usage")
        val mode = ModelExecutionMode.GENERATION_ONLY
        TestRunHistory.create(root, "session", durability).use { disk ->
            val journal = StoredRunJournal(disk)
            fun save(id: String, usage: TokenUsage?, disposition: HistoryDisposition?) {
                journal.submitted(id, "target", mode)
                journal.finished(ModelAttempt(id, "target", mode, message(Role.ASSISTANT, textPart(id)),
                    Events.finished(FinishReason.STOP), usage, false, disposition))
            }
            save("older", null, HistoryDisposition.KEEP)
            save("answer", tokenUsage(40, 12, 3, 9, 2), HistoryDisposition.KEEP)
            save("summary", tokenUsage(84, outputTokens = 24), null)
            journal.submitted("pending", "target", mode)
        }
        TestRunHistory.open(root, durability).use { disk ->
            val page = disk.journalPage(limit = 3)
            assertEquals(40L, page.lastInputTokens)
            assertEquals(listOf(RequestUsage(3, false, tokenUsage(84, outputTokens = 24)),
                RequestUsage(2, true, tokenUsage(40, 12, 3, 9, 2))), page.requests.items)
            val older = disk.journalPage(page.requests.older).requests
            assertEquals(listOf(RequestUsage(1, true, null)), older.items)
            assertNull(older.older)
            assertNull(disk.contextSummary())
        }
    }

    @Test fun discardedTruncationsPageAcrossReopenWithoutDuplicatingCommittedReplies() {
        val root = Files.createTempDirectory("journal-truncation")
        TestRunHistory.create(root, "session", durability).use { disk ->
            disk.append(0, listOf(message(Role.USER, textPart("original"))))
            val journal = StoredRunJournal(disk)
            repeat(25) { index ->
                val request = "truncated-$index"
                journal.submitted(request, "target", ModelExecutionMode.GENERATION_ONLY)
                journal.finished(ModelAttempt(request, "target", ModelExecutionMode.GENERATION_ONLY,
                    message(Role.ASSISTANT, textPart("partial-$index")),
                    Events.finished(if (index % 2 == 0) FinishReason.LENGTH else FinishReason.CONTEXT_EXCEEDED),
                    null, false, HistoryDisposition.DISCARD))
            }
            journal.submitted("committed", "target", ModelExecutionMode.GENERATION_ONLY)
            journal.finished(ModelAttempt("committed", "target", ModelExecutionMode.GENERATION_ONLY,
                message(Role.ASSISTANT, textPart("kept partial")), Events.finished(FinishReason.LENGTH),
                null, false, HistoryDisposition.KEEP))
            journal.submitted("legacy", "target", ModelExecutionMode.GENERATION_ONLY)
            journal.finished(ModelAttempt("legacy", "target", ModelExecutionMode.GENERATION_ONLY,
                message(Role.ASSISTANT, textPart("legacy partial")), Events.finished(FinishReason.LENGTH), null, false))
        }
        TestRunHistory.open(root, durability).use { disk ->
            val newest = disk.journalPage(limit = 20)
            val older = disk.journalPage(newest.older, 20)
            val replies = older.replies + newest.replies
            assertEquals(26, replies.size)
            assertNull(older.older)
            assertEquals("partial-0", (replies.first().partial.parts.single() as ContentPart.Text).text)
            assertEquals("legacy", replies.last().requestId)
            assertFalse(replies.any { it.requestId == "committed" })
            disk.deleteJournalReplies(replies.first().sequence)
            assertEquals(replies.drop(1).map { it.sequence }, disk.journalPage(limit = 100).replies.map { it.sequence })
            disk.deleteJournalReplies(null)
        }
        TestRunHistory.open(root, durability).use { disk ->
            val page = disk.journalPage()
            assertEquals(0, page.replies.size)
            assertNull(page.older)
            assertEquals(20, page.requests.items.size)
            assertEquals(7, disk.journalPage(page.requests.older).requests.items.size)
            assertEquals(1, disk.runSnapshot().messages.size)
        }
    }

    @Test fun uncertainJournalWriteRetainsOldOrCommittedReplyAndNeverChangesHistory() {
        for (stage in listOf(HistoryWriteStage.BEFORE_COMMIT, HistoryWriteStage.AFTER_COMMIT)) {
            val root = Files.createTempDirectory("journal-fault")
            TestRunHistory.create(root, "session", durability).use { disk ->
                disk.append(0, listOf(message(Role.USER, textPart("question"))))
                StoredRunJournal(disk).submitted("request", "target", ModelExecutionMode.GENERATION_ONLY)
            }
            var injected = false
            TestRunHistory.open(root, durability) { point ->
                if (point.file.startsWith("journal/") && point.stage == stage) {
                    injected = true; error("journal write fault")
                }
            }.use { disk ->
                assertFailsWith<HistoryStorageException> {
                    StoredRunJournal(disk).finished(ModelAttempt("request", "target", ModelExecutionMode.GENERATION_ONLY,
                        message(Role.ASSISTANT, textPart("拒答 \uD800")), Events.finished(FinishReason.REFUSAL), null, false))
                }
                assertTrue(injected)
                assertFails { disk.journalPage() }
            }
            TestRunHistory.open(root, durability).use { disk ->
                assertEquals(1, disk.snapshot().messages.size)
                val reply = disk.journalPage().replies.single()
                assertEquals(if (stage == HistoryWriteStage.BEFORE_COMMIT) "INTERRUPTED" else "REFUSAL", reply.reason)
                if (stage == HistoryWriteStage.AFTER_COMMIT)
                    assertEquals("拒答 \uD800", (reply.partial.parts.single() as ContentPart.Text).text)
            }
        }
    }

    @Test fun journalRejectsUnmatchedFinishesAndIsBoundedIndependentlyOfReplayHistory() {
        val root = Files.createTempDirectory("journal-history")
        TestRunHistory.create(root, "session", durability).use { disk ->
            val journal = StoredRunJournal(disk)
            journal.submitted("request", "target", ModelExecutionMode.GENERATION_ONLY)
            assertTrue(disk.journalPage(includeUnfinished = false).replies.isEmpty())
            assertEquals("INTERRUPTED", disk.journalPage().replies.single().reason)
            assertFails { journal.submitted("request", "target", ModelExecutionMode.GENERATION_ONLY) }
            assertFails { journal.finished(ModelAttempt("request", "wrong", ModelExecutionMode.GENERATION_ONLY,
                message(Role.ASSISTANT), Events.finished(FinishReason.REFUSAL), null, false)) }
            journal.finished(ModelAttempt("request", "target", ModelExecutionMode.GENERATION_ONLY,
                message(Role.ASSISTANT, textPart("blocked")), Events.finished(FinishReason.CONTENT_FILTER), tokenUsage(outputTokens = 2), false))
            assertEquals("CONTENT_FILTER", disk.journalPage(limit = 1).replies.single().reason)
            assertTrue(disk.runSnapshot().messages.isEmpty())
            assertEquals(0L, disk.revision())
        }
    }
}
