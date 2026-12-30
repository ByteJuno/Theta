package io.github.bytejuno.thetacore.agent.run

import io.github.bytejuno.thetacore.agent.ledger.*
import io.github.bytejuno.thetacore.agent.protocol.*
import kotlinx.coroutines.test.runTest
import org.junit.Test
import java.nio.file.Files
import java.nio.file.Path
import java.util.UUID
import kotlin.test.*

class SqliteRunHistoryTest {
    private val durability = Durability.PROCESS_CRASH_ONLY
    private fun user(text: String) = message(Role.USER, textPart(text))
    private fun pair(id: String = UUID.randomUUID().toString()): List<Message> {
        val replay = replayData("provider", "model", "opaque\u0000 signature\n原样")
        return listOf(message(Role.ASSISTANT, reasoningPart("thought", replay), textPart("before", replay),
            toolCallPart(callBinding("p", "request", "response", 2, "wire", id), "tool", "{\"x\": 1}", replay)),
            message(Role.TOOL, toolResultPart(id, "unknown", true)))
    }
    private fun canonical(messages: List<Message>) = messages.map(HistoryCodec::encodeMessage)

    @Test fun wakeupScopeSurvivesRotationButDoesNotFollowUnrelatedHistoryChanges() {
        val path = Files.createTempDirectory("wake-receipt")
        TestRunHistory.create(path, durability = durability).use { disk ->
            val id = disk.sessionId
            assertNull(disk.wakeupEffectChains())
            disk.saveChatContext(ChatTaskContext(id, "Watch", 0))
            disk.appendChatInput(0, user("Watch"), RunIdentity(id, id, "first"))
            val callBatch = pair()
            val committedCallId = callBatch.first().parts.filterIsInstance<ContentPart.ToolCall>().single().binding!!.callId
            assertNull(disk.callRevision(committedCallId))
            disk.append(disk.revision(), callBatch)
            assertEquals(disk.revision(), disk.callRevision(committedCallId))
            disk.appendChatAnswer(disk.revision(), message(Role.ASSISTANT, textPart("Waiting")),
                RunAccounting(id, id, "first", 1, 0, false), rotateChain = true, replyModel = "primary")
            disk.saveChatResult(RunResult(RunState.COMPLETED, "done", 1, 0))
        }
        TestRunHistory.open(path, durability).use { disk ->
            assertNull(disk.chatContext())
            assertEquals(setOf(disk.sessionId, disk.chatTaskChainId()), disk.wakeupEffectChains())
            assertNotNull(disk.callRevision(disk.recent().messages.flatMap { it.parts }.filterIsInstance<ContentPart.ToolCall>().single().binding!!.callId))
            assertNull(disk.callRevision("missing-call"))
            disk.append(disk.revision(), listOf(user("new head")))
            assertNull(disk.wakeupEffectChains())
        }
    }

    @Test fun firstAdmissionRemainsIdentifiableAfterCompletionAndReopen() {
        for (background in listOf(true, false)) {
            val path = Files.createTempDirectory("history-admission")
            TestRunHistory.create(path, durability = durability).use { disk ->
                val id = disk.sessionId
                assertFalse(disk.startedUnattended())
                disk.saveChatContext(ChatTaskContext(id, "Read", 0))
                disk.appendChatInput(0, user("Read"), RunIdentity(id, id, "initial", background))
                disk.appendChatAnswer(disk.revision(), message(Role.ASSISTANT, textPart("Done")),
                    RunAccounting(id, id, "initial", 1, 0, background), rotateChain = true, replyModel = "primary")
                assertEquals(mapOf(1L to "primary"), disk.recent().replyModels)
                assertNotEquals(id, disk.chatTaskChainId())
                assertEquals(background, disk.startedUnattended())
            }
            TestRunHistory.open(path, durability).use { assertEquals(background, it.startedUnattended()) }
        }
    }

    @Test fun messageSearchLocatesExactOldReplyWithoutMaterializingTheInterveningPages() {
        TestRunHistory.create(Files.createTempDirectory("history-search"), durability = durability).use { h ->
            val answer = "🙂".repeat(200) + "北京 River WALK" + "正文".repeat(200)
            h.append(0, listOf(user("old question"), message(Role.ASSISTANT, textPart(answer))))
            h.append(1, pair())
            repeat(85) { h.append(h.revision(), listOf(user("note $it"))) }
            assertTrue(h.searchMessages("thought").items.isEmpty())
            assertTrue(h.searchMessages("unknown").items.isEmpty())
            assertTrue(h.searchMessages("signature").items.isEmpty())
            val hit = h.searchMessages(" 北京 river ").items.single()
            assertEquals(1L, hit.absoluteIndex)
            assertEquals(Role.ASSISTANT, hit.role)
            assertEquals("北京 River", hit.excerpt.substring(hit.start, hit.end))
            assertTrue(hit.excerpt.length < 110)
            assertTrue(HistoryCodec.isUtf8(hit.excerpt))
            val page = h.readMatch(hit)
            assertTrue(page.messages.size in 3..14)
            assertEquals(answer, (page.messages[1].parts.single() as ContentPart.Text).text)
            val capped = h.searchMessages("note", 2)
            assertTrue(capped.truncated)
            assertEquals(listOf(88L, 87L), capped.items.map { it.absoluteIndex })
            assertFalse(h.searchMessages("note", 85).truncated)
            var checks = 0
            assertFailsWith<kotlinx.coroutines.CancellationException> {
                h.searchMessages("old question") {
                    assertFalse(Thread.holdsLock(h))
                    if (++checks == 4) throw kotlinx.coroutines.CancellationException()
                }
            }
            h.append(h.revision(), listOf(user("later")))
            assertFails { h.readMatch(hit) }
        }
    }

    @Test fun outlinePreviewStopsAtTheVisiblePrefixAndMatchesTrimJoinCollapse() {
        val parts = listOf(" \t", "  A\r\n\tB\u3000", "", "\u00a0C\u00a0D\u0085 E", "🙂end ",
            "a\u000b\u000c b\u001c\u001f c\u2028\u2029 d\u200b e\u3000z")
        val collapsed = parts.map { it.trim() }.filter { it.isNotEmpty() }.joinToString(" ")
            .replace(Regex("\\s+"), " ")
        for (limit in 1..collapsed.length + 1) {
            assertEquals(collapsed.take(limit).dropLastWhile { it.isHighSurrogate() },
                outlinePreview(parts.asSequence(), limit))
        }
        for (size in 139..140) {
            val texts = sequence {
                yield("a".repeat(size) + "🙂" + " tail".repeat(20_000))
                error("A clipped preview must not request the next text part")
            }
            assertEquals("a".repeat(size), outlinePreview(texts, 140))
        }
    }

    @Test fun outlineJoinsUserPartsButOnlyShowsTheLastNonblankAssistantText() {
        TestRunHistory.create(Files.createTempDirectory("history-outline-parts"), durability = durability).use { h ->
            val prefix = "答".repeat(199)
            h.append(0, listOf(
                message(Role.USER, textPart(" one\n"), textPart("  "), textPart("two\t three")),
                message(Role.ASSISTANT, textPart("earlier"), reasoningPart("private", null),
                    textPart(" $prefix🙂tail"), textPart("\u3000")),
            ))
            val turn = h.readOutline().turns.single()
            assertEquals("one two three", turn.userPreview)
            assertEquals(prefix, turn.assistantPreview)
        }
    }

    @Test fun outlineScansFullMultiBatchHistoryAndReadsArbitraryHistoricalTurn() {
        TestRunHistory.create(Files.createTempDirectory("history-outline"), durability = durability).use { h ->
            val longReply = "🙂".repeat(120) + " trailing answer details " + "正".repeat(120)
            // Turn 1 spans multiple batches with tool call + image + long assistant reply.
            h.append(0, listOf(message(Role.USER, textPart("first question"), mediaPart(io.github.bytejuno.thetacore.agent.protocol.MediaKind.IMAGE, blobRef("img1", "image/jpeg", 10)))))
            h.append(h.revision(), pair())
            h.append(h.revision(), listOf(message(Role.ASSISTANT, textPart(longReply))))
            // Add 54 more simple turns (55 total).
            repeat(54) { n ->
                h.append(h.revision(), listOf(user("question ${n + 2}"), message(Role.ASSISTANT, textPart("answer ${n + 2}"))))
            }
            val outline = h.readOutline()
            assertEquals(55, outline.turns.size)
            assertEquals(1, outline.turns.first().turnNumber)
            assertEquals(55, outline.turns.last().turnNumber)
            assertEquals(0L, outline.turns.first().absoluteIndex)
            assertEquals("first question", outline.turns.first().userPreview)
            assertEquals(1, outline.turns.first().toolCount)
            assertTrue(outline.turns.first().hasImages)
            assertTrue(outline.turns.first().assistantPreview.length <= 200)
            assertTrue(HistoryCodec.isUtf8(outline.turns.first().assistantPreview))
            assertEquals("question 55", outline.turns.last().userPreview)
            assertEquals("answer 55", outline.turns.last().assistantPreview)
            assertFalse(outline.turns.last().hasImages)

            // Cancellation check runs without holding the synchronized monitor.
            var checks = 0
            assertFailsWith<kotlinx.coroutines.CancellationException> {
                h.readOutline {
                    assertFalse(Thread.holdsLock(h))
                    if (++checks == 4) throw kotlinx.coroutines.CancellationException()
                }
            }

            // Cross-page direct read for turn #1 and mid-turn #25.
            val firstWindow = h.readOutlineTurn(outline.turns.first())
            val firstOffset = firstWindow.totalMessages - firstWindow.messages.size
            assertEquals(0L, firstOffset)
            assertEquals("first question", (firstWindow.messages[0].parts.first() as ContentPart.Text).text)

            val midTurn = outline.turns[24]
            val midWindow = h.readOutlineTurn(midTurn)
            val midIndex = (midTurn.absoluteIndex - (midWindow.totalMessages - midWindow.messages.size)).toInt()
            assertEquals(midTurn.userPreview, (midWindow.messages[midIndex].parts.single() as ContentPart.Text).text)

            // Stale revision is rejected.
            h.append(h.revision(), listOf(user("new message")))
            assertFails { h.readOutlineTurn(midTurn) }
        }
    }

    @Test fun pagingIsOrderedStableAtomicAndLossless() {
        val path = Files.createTempDirectory("history-pages")
        TestRunHistory.create(path, "session", durability).use { h ->
            h.append(0, listOf(user("first")))
            val pair = pair()
            h.append(1, pair)
            h.append(2, listOf(user("last")))
            val latest = h.recent(1)
            assertEquals("last", (latest.messages.single().parts.single() as ContentPart.Text).text)
            h.append(3, listOf(user("newer")))
            val previous = h.page(latest.older, 1)
            assertEquals(canonical(pair), canonical(previous.messages))
            assertEquals(2, previous.messages.size) // soft limit does not split the pair
            assertEquals(canonical(listOf(user("first"))), canonical(h.page(previous.older, 1).messages))
            assertEquals(5, h.snapshot().messages.size)
            assertFails { h.append(3, listOf(user("stale"))) }
            assertFails { h.append(4, pair) }
            assertFails { h.append(4, listOf(pair.first())) }
            assertFails { h.append(4, listOf(pair.last())) }
            assertFails { TestRunHistory.open(path, durability) }
        }
        TestRunHistory.open(path, durability).use { assertEquals(5, it.snapshot().messages.size) }
        val other = Files.createTempDirectory("history-other")
        TestRunHistory.create(other, "other", durability).use { h ->
            assertFails { h.page(HistoryCursor("session", 1, "x", 1)) }
        }
    }

    @Test fun everyWritePhaseLeavesWholeOldOrNewTransaction() {
        for (file in listOf("append")) for (stage in HistoryWriteStage.entries) {
            val path = Files.createTempDirectory("history-fault")
            TestRunHistory.create(path, "session", durability).use { it.append(0, listOf(user("base"))) }
            var hit = false
            val pair = pair()
            TestRunHistory.open(path, durability) { p ->
                if ((p.file == file || stage in setOf(HistoryWriteStage.AFTER_CHUNK, HistoryWriteStage.AFTER_VALUE) && p.file == "batches/2") && p.stage == stage) {
                    hit = true; throw java.io.IOException("fault $p")
                }
            }.use { h ->
                assertFailsWith<HistoryStorageException> { h.append(1, pair) }
                assertTrue(hit)
                assertFails { h.append(1, listOf(user("must not continue"))) }
            }
            TestRunHistory.open(path, durability).use { h ->
                val s = h.snapshot()
                val committed = file == "append" && stage in setOf(HistoryWriteStage.AFTER_COMMIT)
                assertEquals(if (committed) 2L else 1L, s.revision, "$file $stage")
                assertEquals(if (committed) canonical(listOf(user("base")) + pair) else canonical(listOf(user("base"))), canonical(s.messages))
                validateHistory(s.messages)
                if (!committed) h.append(1, pair) // speculative files are not promoted; safe explicit retry
            }
        }
    }

    @Test fun abandonedCallIndexDoesNotReserveAnIdentityAfterDifferentCommit() {
        val path = Files.createTempDirectory("history-abandoned-index")
        val pair = pair()
        TestRunHistory.create(path, "session", durability).close()
        TestRunHistory.open(path, durability) {
            if (it.file == "append" && it.stage == HistoryWriteStage.AFTER_BEGIN) throw java.io.IOException("abort")
        }.use { h -> assertFails { h.append(0, pair) } }
        TestRunHistory.open(path, durability).use { h ->
            h.append(0, listOf(user("different transaction")))
            h.append(1, pair)
            assertEquals(3, h.snapshot().messages.size)
        }
    }

    @Test fun missingOrCorruptedCallIndexAndBrokenHashLinksFailClosed() {
        val path = Files.createTempDirectory("history-index-corrupt")
        val id = UUID.randomUUID().toString()
        TestRunHistory.create(path, "session", durability).use { it.append(0, pair(id)) }
        TestRunHistory.delete(path, "calls/${java.security.MessageDigest.getInstance("SHA-256").digest(id.toByteArray()).joinToString("") { "%02x".format(it) }}")
        assertFails { TestRunHistory.open(path, durability) }
        val chain = Files.createTempDirectory("history-chain-corrupt")
        TestRunHistory.create(chain, "session", durability).use { h ->
            h.append(0, listOf(user("first"))); h.append(1, listOf(user("last")))
        }
        // A valid checked file at the wrong position still cannot pass the chained identity check.
        TestRunHistory.corrupt(chain, "batches/1")
        TestRunHistory.open(chain, durability).use { h -> assertFails { h.snapshot() } }
    }

    @Test fun corruptionFailsClosedWhenReachedAndAppendDoesNotScanHistory() {
        val path = Files.createTempDirectory("history-corrupt")
        TestRunHistory.create(path, "session", durability).use { h ->
            repeat(100) { h.append(it.toLong(), listOf(user("m$it"))) }
            val before = h.io()
            h.append(100, listOf(user("last")))
            assertEquals(before.messagesDecoded, h.io().messagesDecoded)
            assertEquals(before.bytesRead, h.io().bytesRead)
        }
        TestRunHistory.corrupt(path, "batches/1")
        TestRunHistory.open(path, durability).use { h ->
            assertEquals(1, h.io().messagesDecoded)
            assertEquals(10, h.recent(10).messages.size)
            assertFails { h.snapshot() }
        }
        TestRunHistory.corrupt(path, "head")
        assertFails { TestRunHistory.open(path, durability) }
        TestRunHistory.delete(path, "head")
        assertFails { TestRunHistory.open(path, durability) }
        assertFails { TestRunHistory.create(path, "session", durability) }
    }

    @Test fun diskHistoryIntegratesWithRunLoopWithoutReloadAfterAppend() = runTest {
        val path = Files.createTempDirectory("history-loop")
        val f = RunFixture(listOf(testDefinition()))
        TestRunHistory.create(path, "session", durability).use { h ->
            h.append(0, listOf(user("goal")))
            val provider = ScriptProvider(listOf(calls("tool"), answer()))
            assertEquals(RunState.COMPLETED, f.loop(provider, history = h).run().state)
            assertEquals(1, f.submitted.size)
            assertEquals(4, h.snapshot().messages.size)
            assertFalse(h.hasValue("pending"))
            validateHistory(provider.requests.last().messages)
        }
    }

    @Test fun durableLedgerRecoveryPreservesLostUnknownAndUnregisteredCalls() {
        val path = Files.createTempDirectory("history-recovery")
        val ledgerPath = Files.createTempDirectory("history-ledger")
        val first = UUID.randomUUID().toString()
        val second = UUID.randomUUID().toString()
        val assistant = message(Role.ASSISTANT,
            toolCallPart(callBinding("p", "request", "response", 0, "w", first), "tool", "{}"),
            toolCallPart(callBinding("p", "request", "response", 1, "w2", second), "tool", "{}"))
        val definition = testDefinition(risk = Risk.WRITE)
        TestInvocationStore.create(ledgerPath).use { store ->
            val gate = DefinitionGate().apply { install(definition); freezeRun("run", listOf(definition)) }
            val ledger = InvocationLedger(store, gate, ArgumentsValidator { _, _ -> true },
                policy = ApprovalPolicy(mode = { ApprovalMode.STRICT }))
            ledger.recoverColdStart("old-process")
            TestRunHistory.create(path, "session", durability).use { h ->
                h.prepareStep(0, RunIdentity("chain", "session", "run"), "step", assistant)
                val call = assistant.parts.first() as ContentPart.ToolCall
                ledger.recordInvocation(InvocationInput(BindingValue.copyOf(call.binding), "chain", "session", "run", "step", 0,
                    "{}", definition, false, Risk.WRITE, false, "tool"))
                ledger.validateAndPrepare(first)
                ledger.resolveApproval(first, ledger.get(first)!!.pending!!, Decision.ALLOW_ONCE)
                assertIs<Mutation.Applied>(ledger.claimExecution(first, ledger.get(first)!!.revision))
                assertFails { h.snapshot() }
            }
        }
        TestInvocationStore.open(ledgerPath).use { store ->
            val ledger = InvocationLedger(store, DefinitionGate(), ArgumentsValidator { _, _ -> true })
            TestRunHistory.open(path, durability).use { h ->
                assertFails { h.recoverPending(ledger) } // never guess a RUNNING result
                ledger.recoverColdStart("new-process")
                val result = h.recoverPending(ledger)
                assertTrue(result.recovered); assertFalse(result.requiresDecision)
                val results = h.snapshot().messages.last().parts.map { it as ContentPart.ToolResult }
                assertEquals(listOf(first, second), results.map { it.callId })
                assertTrue(results[0].text.contains("\"status\":\"lost\""))
                assertTrue(results[0].text.contains("\"effect\":\"unknown\""))
                assertTrue(results[1].text.contains("\"status\":\"cancelled\""))
                assertTrue(results[1].text.contains("\"effect\":\"none\""))
                assertFalse(h.recoverPending(ledger).recovered)
                assertEquals(1, h.revision())
            }
        }
    }

    @Test fun pendingIntentFaultsNeverBecomeReplayableHalfMessages() {
        for (stage in HistoryWriteStage.entries) {
            val path = Files.createTempDirectory("history-intent")
            TestRunHistory.create(path, "session", durability).close()
            TestRunHistory.open(path, durability) { if (it.file == "pending" && it.stage == stage) throw java.io.IOException("intent") }.use { h ->
                assertFails { h.prepareStep(0, RunIdentity("chain", "session", "run"), "step", pair().first()) }
            }
            TestRunHistory.open(path, durability).use { h ->
                assertTrue(h.recent().messages.isEmpty())
                val ledger = InvocationLedger(TestStore(), DefinitionGate(), ArgumentsValidator { _, _ -> true })
                ledger.recoverColdStart("new")
                val committed = stage in setOf(HistoryWriteStage.AFTER_COMMIT)
                assertEquals(committed, h.recoverPending(ledger).recovered)
                assertEquals(if (committed) 2 else 0, h.snapshot().messages.size)
            }
        }
    }

    @Test fun committedPendingCleanupIsIdempotentEvenAfterLostAcknowledgement() {
        val path = Files.createTempDirectory("history-cleanup")
        TestRunHistory.create(path, "session", durability).close()
        val ledger = InvocationLedger(TestStore(), DefinitionGate(), ArgumentsValidator { _, _ -> true })
        ledger.recoverColdStart("epoch")
        TestRunHistory.open(path, durability) { if (it.file == "append" && it.stage == HistoryWriteStage.AFTER_COMMIT) throw java.io.IOException("ack lost") }.use { h ->
            h.prepareStep(0, RunIdentity("chain", "session", "run"), "step", pair().first())
            assertFails { h.recoverPending(ledger) }
        }
        TestRunHistory.open(path, durability).use { h ->
            assertTrue(h.recoverPending(ledger).recovered)
            assertEquals(1, h.revision())
            assertEquals(2, h.snapshot().messages.size)
        }
    }
}
