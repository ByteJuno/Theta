package io.github.bytejuno.thetacore.chat

import io.github.bytejuno.thetacore.agent.ledger.*
import io.github.bytejuno.thetacore.agent.protocol.*
import androidx.compose.ui.unit.dp
import org.junit.Assert.*
import org.junit.Test

class ChatHistoryNavigationTest {
    @Test fun conversationGapsSeparateTurnsAndKeepProcessRowsTogether() {
        val user = ReadingTimelineEntry.Single(0, Role.USER)
        val answer = ReadingTimelineEntry.Single(1, Role.ASSISTANT)
        val process = ReadingTimelineEntry.WorkGroup(listOf(2))
        val state = ChatState(messages = listOf(message(Role.USER, textPart("Hello")),
            message(Role.ASSISTANT, textPart("Reply")), message(Role.ASSISTANT, reasoningPart("Steps", null))))
        assertEquals(0.dp, timelineGap(null, user, state, false))
        assertEquals(8.dp, timelineGap(user, user, state, false))
        assertEquals(8.dp, timelineGap(user, process, state, false))
        assertEquals(0.dp, timelineGap(process, process, state, false))
        assertEquals(8.dp, timelineGap(process, answer, state, false))
        assertEquals(24.dp, timelineGap(answer, user, state, false))
        assertEquals(16.dp, timelineGap(answer, user, state, true))
    }

    private fun succeededRecord(binding: CallBinding, name: String) = InvocationRecord(
        2, 1,
        InvocationInput(BindingValue.copyOf(binding), "chain", "s", "run", "step", 0, "{}", null, false, Risk.READ, modelName = name),
        null, Status.SUCCEEDED, Risk.READ, null, null, emptyList(), null,
        LogicalResult(Status.SUCCEEDED, Effect.NONE, "ok", false), emptyList(), null, false, false,
    )

    private fun failedRecord(binding: CallBinding, name: String) = InvocationRecord(
        2, 1,
        InvocationInput(BindingValue.copyOf(binding), "chain", "s", "run", "step", 0, "{}", null, false, Risk.READ, modelName = name),
        null, Status.FAILED, Risk.READ, null, null, emptyList(), null,
        LogicalResult(Status.FAILED, Effect.UNKNOWN, "err", true), emptyList(), null, false, false,
    )

    @Test fun buildConversationTurnsCountsToolsAndFiltersAcrossUserAndAssistantReplies() {
        val b1 = callBinding("p", "r1", "resp1", 0, "w1")
        val b2 = callBinding("p", "r2", "resp2", 0, "w2")
        val messages = listOf(
            message(Role.USER, textPart("Open WeChat and search weather")),
            message(Role.ASSISTANT, toolCallPart(b1, "app_launch", "{}")),
            message(Role.TOOL, toolResultPart(b1.callId, "ok")),
            message(Role.ASSISTANT, toolCallPart(b2, "screen_observe", "{}")),
            message(Role.TOOL, toolResultPart(b2.callId, "ok")),
            message(Role.ASSISTANT, textPart("Today is sunny 24°C in Beijing.")),
            message(Role.USER, textPart("Check my calendar"), mediaPart(io.github.bytejuno.thetacore.agent.protocol.MediaKind.IMAGE, blobRef("img1", "image/jpeg", 10))),
            message(Role.ASSISTANT, textPart("You have a meeting at 3 PM.")),
        )
        val turns = buildConversationTurns(messages, messageOffset = 20L)
        assertEquals(2, turns.size)
        assertEquals(1, turns[0].turnNumber)
        assertEquals(0, turns[0].messageIndex)
        assertEquals(20L, turns[0].absoluteIndex)
        assertEquals(2, turns[0].toolCount)
        assertFalse(turns[0].hasImages)
        assertTrue(turns[0].assistantPreview.contains("24°C"))

        assertEquals(2, turns[1].turnNumber)
        assertEquals(6, turns[1].messageIndex)
        assertEquals(26L, turns[1].absoluteIndex)
        assertEquals(0, turns[1].toolCount)
        assertTrue(turns[1].hasImages)

        assertEquals(listOf(1), filterConversationTurns(turns, "beijing").map { it.turnNumber })
        assertEquals(listOf(2), filterConversationTurns(turns, "calendar").map { it.turnNumber })
        assertTrue(filterConversationTurns(turns, "nonexistent").isEmpty())
        assertEquals(2, filterConversationTurns(turns, "   ").size)

        assertNull(resolveCurrentTurnNumber(emptyList(), 0L))
        assertNull(resolveCurrentTurnNumber(turns, null))
        assertEquals(1, resolveCurrentTurnNumber(turns, 5L))
        assertEquals(1, resolveCurrentTurnNumber(turns, 20L))
        assertEquals(1, resolveCurrentTurnNumber(turns, 25L))
        assertEquals(2, resolveCurrentTurnNumber(turns, 26L))
        assertEquals(2, resolveCurrentTurnNumber(turns, 99L))
    }

    @Test fun reasoningPlusToolStepsCollapseTogetherAndQaOnlyHidesCompletedStepsWhileKeepingFailures() {
        val b1 = callBinding("p", "r1", "resp1", 0, "w1")
        val b2 = callBinding("p", "r2", "resp2", 0, "w2")
        val b3 = callBinding("p", "r3", "resp3", 0, "w3")
        val messages = listOf(
            message(Role.USER, textPart("Run check")),
            message(Role.ASSISTANT, reasoningPart("Thinking about step 1", null), toolCallPart(b1, "screen_observe", "{}")),
            message(Role.ASSISTANT, reasoningPart("Thinking about step 2", null), toolCallPart(b2, "screen_tap_element", "{}")),
            message(Role.ASSISTANT, toolCallPart(b3, "screen_swipe", "{}")),
            message(Role.ASSISTANT, textPart("Finished check.")),
        )
        val state = ChatState(
            loading = false,
            sessionId = "s",
            messages = messages,
            records = mapOf(
                b1.callId to succeededRecord(b1, "screen_observe"),
                b2.callId to succeededRecord(b2, "screen_tap_element"),
                b3.callId to failedRecord(b3, "screen_swipe"),
            ),
        )
        val visible = messages.indices.filter { messages[it].parts.any(ContentPart::isTimelineContent) }

        // Full view: step 1 (reasoning+tool) and step 2 (reasoning+tool) collapse into one CompletedToolGroup(2),
        // while failed step 3 remains visible as a Single entry.
        val full = buildTimelineEntries(visible, state, qaOnly = false)
        assertEquals(4, full.size)
        assertTrue(full[0] is ReadingTimelineEntry.Single)
        val group = full[1] as ReadingTimelineEntry.CompletedToolGroup
        assertEquals(2, group.toolCount)
        assertEquals(listOf(1, 2), group.messageIndices)
        assertEquals(3, (full[2] as ReadingTimelineEntry.Single).messageIndex)
        assertEquals(4, (full[3] as ReadingTimelineEntry.Single).messageIndex)

        // Q&A-only view: CompletedToolGroup is hidden, while User, failed tool step 3, and Final Answer remain visible!
        val qa = buildTimelineEntries(visible, state, qaOnly = true)
        assertEquals(3, qa.size)
        assertEquals(listOf(0, 3, 4), qa.map { (it as ReadingTimelineEntry.Single).messageIndex })
    }

    @Test fun repeatsPreserveOrderAndBreakAtNotesThoughtsDifferentToolsAndRuns() {
        val bindings = (0..6).map { callBinding("p", "r$it", "resp$it", 0, "w$it") }
        val calls = bindings.mapIndexed { index, b -> toolCallPart(b, if (index == 5) "List" else "Read", "{}") }
        val records = calls.mapIndexed { i, call ->
            val value = succeededRecord(bindings[i], call.name)
            if (i == 4) value.copy(input = value.input.copy(runId = "another")) else value
        }.associateBy { it.callId }
        val parts = listOf(calls[0], calls[1], reasoningPart("why", null), calls[2], textPart("note"),
            calls[3], calls[4], calls[5], calls[6])
        assertEquals(listOf(WorkRow(0, 2)) + (2..8).map { WorkRow(it) }, workRows(parts, ChatState(records = records)))
    }

    @Test fun aProblemInTheMiddleNeverDisappearsInsideARepeat() {
        val bindings = (1..5).map { callBinding("p", "r$it", "resp$it", 0, "w$it") }
        val parts = bindings.map { toolCallPart(it, "Read", "{}") }
        val records = bindings.map { succeededRecord(it, "Read") }.associateBy { it.callId }
        val mid = records.getValue(bindings[2].callId)
        assertEquals(listOf(WorkRow(0, 5)), workRows(parts, ChatState(records = records)))
        val boundaries = listOf(WorkRow(0, 2), WorkRow(2), WorkRow(3, 2))
        assertEquals(boundaries, workRows(parts, ChatState(records = records - mid.callId)))
        listOf(failedRecord(bindings[2], "Read"), mid.copy(state = Status.RUNNING, result = null),
            mid.copy(state = Status.WAITING_APPROVAL, result = null), mid.copy(recoveryPending = true),
            mid.copy(result = requireNotNull(mid.result).copy(effect = Effect.UNKNOWN))).forEach { changed ->
            assertEquals(boundaries, workRows(parts, ChatState(records = records + (changed.callId to changed))))
        }
    }
}
