package io.github.bytejuno.thetacore.chat

import io.github.bytejuno.thetacore.agent.ledger.*
import io.github.bytejuno.thetacore.agent.protocol.*
import androidx.compose.ui.unit.dp
import org.junit.Assert.*
import org.junit.Test

class ChatHistoryNavigationTest {
    private fun readAttempt(step: String, status: Status): InvocationRecord {
        val binding = callBinding("p", step, "resp$step", 0, "wire$step")
        val def = FrozenDefinition("host/read", "Read", "read", "read", "{}", Risk.READ, Source.FIRST_PARTY,
            "host", "1", 1, true, null, true, null)
        return InvocationRecord(2, 1,
            InvocationInput(BindingValue.copyOf(binding), "chain", "s", "run", step, 0, "{}", def, false, Risk.READ),
            def.digest, status, Risk.READ, "{}", null, emptyList(),
            ExecutionInstance(java.util.UUID.randomUUID().toString(), "epoch", InstanceState.EXIT_CONFIRMED),
            LogicalResult(status, Effect.NONE, "result", false), emptyList(), null, false, false)
    }

    @Test fun completedReadsRecoverOnlyAcrossMatchingIndependentSteps() {
        val first = readAttempt("first", Status.FAILED)
        val second = readAttempt("second", Status.FAILED)
        val last = readAttempt("last", Status.SUCCEEDED)
        fun match(vararg records: InvocationRecord) = recoveredReads(records.map {
            toolCallPart(it.input.binding, "Read", it.input.argsJson)
        }, ChatState(sessionId = "s", records = records.associateBy { it.callId }))
        assertEquals(setOf(first.callId, second.callId), match(first, second, last))
        assertTrue(match(last, first).isEmpty())
        val result = requireNotNull(first.result)
        for (bad in listOf(first.copy(effectiveRisk = Risk.WRITE), first.copy(state = Status.TIMED_OUT),
            first.copy(recoveryPending = true), first.copy(restartRequired = true), first.copy(instance = null),
            first.copy(executionArgs = "{\"path\":1}"), first.copy(input = first.input.copy(stepId = "last")),
            first.copy(input = first.input.copy(runId = "other")), first.copy(input = first.input.copy(sessionId = "other")),
            first.copy(input = first.input.copy(definition = first.input.definition!!.copy(generation = 2))),
            first.copy(result = result.copy(effect = Effect.UNKNOWN)), first.copy(result = result.copy(inconsistentRead = true)))) {
            assertTrue(match(bad, last).isEmpty())
        }
        assertTrue(match(first, last.copy(effectiveRisk = Risk.ROOT)).isEmpty())
        assertTrue(match(first, second.copy(executionArgs = "other"), last).isEmpty())
    }

    @Test fun onlyFinishedAnswersFoldRecoveredReadsAndQaPreservesUnrelatedFailures() {
        val records = listOf(readAttempt("first", Status.FAILED), readAttempt("second", Status.SUCCEEDED),
            readAttempt("third", Status.FAILED))
        val messages = records.map { message(Role.ASSISTANT, toolCallPart(it.input.binding, "Read", "{}")) } +
            message(Role.ASSISTANT, textPart("Answer"))
        val state = ChatState(sessionId = "s", loading = false, messages = messages, records = records.associateBy { it.callId })
        fun trace(s: ChatState, qa: Boolean = false) = buildTimelineEntries(s.messages.indices.toList(), s, qa).first() as ReadingTimelineEntry.WorkGroup
        assertEquals(setOf(records.first().callId), trace(state).recovered)
        assertEquals(listOf(0, 1, 2), trace(state).messageIndices)
        assertEquals(listOf(2), trace(state, true).messageIndices)
        assertTrue(trace(state.copy(active = true)).recovered.isEmpty())
        assertTrue(trace(state.copy(error = 1)).recovered.isEmpty())
        assertTrue(trace(state.copy(messages = messages.take(2))).recovered.isEmpty())
        val resolved = state.copy(messages = messages.take(2) + messages.last())
        assertEquals(ReadingTimelineEntry.Single(2, Role.ASSISTANT),
            buildTimelineEntries(listOf(0, 1, 2), resolved, qaOnly = true).single())
    }

    private fun viewer(step: String, key: String): InvocationRecord {
        val row = readAttempt(step, Status.SUCCEEDED)
        val definition = row.input.definition!!.copy(toolKey = key)
        return row.copy(input = row.input.copy(definition = definition), definitionDigest = definition.digest)
    }

    @Test fun finalReplyFoldsWorkBeforeIndependentViewersWithoutMovingThem() {
        val failed = readAttempt("failed", Status.FAILED)
        val image = viewer("image", IMAGE_TOOL_KEY)
        val child = viewer("child", io.github.bytejuno.thetacore.subagent.BUILTIN_SUBAGENT_KEY)
        val rows = listOf(failed, image, child)
        val messages = listOf(message(Role.ASSISTANT, textPart("Checking"))) + rows.map {
            message(Role.ASSISTANT, toolCallPart(it.input.binding, it.input.modelName, "{}"))
        } + message(Role.ASSISTANT, textPart("Final"))
        val state = ChatState(sessionId = "s", messages = messages, records = rows.associateBy { it.callId })
        fun entries(page: ChatState = state, qa: Boolean = false, reveal: Int? = null) =
            buildTimelineEntries(page.messages.indices.toList(), page, qaOnly = qa, revealIndex = reveal)
        fun first(page: ChatState = state, reveal: Int? = null) = entries(page, reveal = reveal).first() as ReadingTimelineEntry.WorkGroup
        for (qa in listOf(false, true)) {
            val timeline = entries(qa = qa)
            val work = timeline.first() as ReadingTimelineEntry.WorkGroup
            assertTrue(work.hasAnswer)
            assertFalse(work.keepOpen)
            assertEquals(if (qa) listOf(1) else listOf(0, 1), work.messageIndices)
            assertEquals(listOf(2, 3, 4), timeline.drop(1).map { (it as ReadingTimelineEntry.Single).messageIndex })
            assertTrue(work.recovered.isEmpty())
        }
        val foreign = child.copy(input = child.input.copy(runId = "other"))
        for (page in listOf(state.copy(active = true), state.copy(pending = true), state.copy(error = 1),
            state.copy(messages = messages.dropLast(1)),
            state.copy(messages = messages.dropLast(1) + message(Role.USER, textPart("Next")) + messages.last()),
            state.copy(records = state.records + (child.callId to foreign)), state.copy(records = state.records - child.callId))) {
            assertFalse(first(page).hasAnswer)
            assertTrue(first(page).keepOpen)
        }
        assertFalse(first(reveal = 2).hasAnswer)
        assertTrue(first(state.copy(active = true, messages = messages + message(Role.USER, textPart("Next")))).hasAnswer)
    }

    @Test fun liveReplyOnlyReachesEarlierStepsThroughSettledViewersInTheSameRun() {
        val read = readAttempt("read", Status.FAILED)
        val photo = viewer("photo", IMAGE_TOOL_KEY)
        val child = viewer("child", io.github.bytejuno.thetacore.subagent.BUILTIN_SUBAGENT_KEY)
        val rows = listOf(read, photo, child)
        val messages = listOf(message(Role.ASSISTANT, textPart("Checking"))) + rows.map {
            message(Role.ASSISTANT, toolCallPart(it.input.binding, it.input.modelName, "{}"))
        }
        val state = ChatState(sessionId = "s", active = true, messages = messages, timelineTiming = TimelineTiming("run", 0),
            records = rows.associateBy { it.callId })
        fun group(page: ChatState = state, reveal: Int? = null, qa: Boolean = false) =
            buildTimelineEntries(page.messages.indices.toList(), page, qaOnly = qa, revealIndex = reveal,
                streamingReply = true).first() as ReadingTimelineEntry.WorkGroup
        for (qa in listOf(false, true)) {
            val work = group(qa = qa)
            assertTrue(work.hasAnswer)
            assertFalse(work.keepOpen)
            assertEquals(if (qa) listOf(1) else listOf(0, 1), work.messageIndices)
            assertTrue(work.recovered.isEmpty())
        }
        assertFalse(group(reveal = 2).hasAnswer)
        assertFalse(group(state.copy(messages = messages + message(Role.USER, textPart("Next")) + messages.last())).hasAnswer)
        fun replace(row: InvocationRecord) = state.copy(records = state.records + (row.callId to row))
        for (page in listOf(state.copy(showingOlder = true), state.copy(active = false), state.copy(pending = true),
            state.copy(error = 1), state.copy(timelineTiming = TimelineTiming("different", 0)),
            state.copy(records = state.records - child.callId), state.copy(messages = messages + message(Role.USER, textPart("New"))),
            replace(child.copy(state = Status.RUNNING, result = null)), replace(child.copy(recoveryPending = true)),
            replace(photo.copy(state = Status.WAITING_APPROVAL, result = null)),
            replace(photo.copy(input = photo.input.copy(runId = "other"))), replace(read.copy(input = read.input.copy(sessionId = "other"))))) {
            val work = group(page)
            assertFalse(work.hasAnswer)
            assertTrue(work.keepOpen)
        }
    }

    @Test fun savedTextCanArriveBeforeIdleOnlyForTheCurrentSettledRun() {
        val step = readAttempt("step", Status.SUCCEEDED)
        val preview = viewer("preview", IMAGE_TOOL_KEY)
        val messages = listOf(step, preview).map {
            message(Role.ASSISTANT, toolCallPart(it.input.binding, it.input.modelName, "{}"))
        } + message(Role.ASSISTANT, textPart("Result"))
        val state = ChatState(sessionId = "s", active = true, timelineTiming = TimelineTiming("run", 0),
            messages = messages, records = listOf(step, preview).associateBy { it.callId })
        fun answered(page: ChatState) = (buildTimelineEntries(page.messages.indices.toList(), page).first()
            as ReadingTimelineEntry.WorkGroup).hasAnswer
        assertTrue(answered(state))
        for (page in listOf(state.copy(timelineTiming = null), state.copy(timelineTiming = TimelineTiming("other", 0)),
            state.copy(pending = true), state.copy(notice = io.github.bytejuno.thetacore.R.string.chat_paused),
            state.copy(messages = messages.dropLast(1) + message(Role.ASSISTANT, textPart("  "))),
            state.copy(records = state.records + (preview.callId to preview.copy(state = Status.RUNNING, result = null))))) {
            assertFalse(answered(page))
        }
    }

    @Test fun mixedStepsRespectCardOrderAndNeverFoldAnActionOrSearchResult() {
        val before = readAttempt("before", Status.SUCCEEDED)
        val photo = viewer("photo", IMAGE_TOOL_KEY)
        val child = viewer("child", io.github.bytejuno.thetacore.subagent.BUILTIN_SUBAGENT_KEY)
        val after = readAttempt("after", Status.SUCCEEDED)
        fun call(row: InvocationRecord) = toolCallPart(row.input.binding, row.input.modelName, "{}")
        val mixed = message(Role.ASSISTANT, textPart("Before"), call(before), call(photo), textPart("Caption"),
            call(child), call(after), textPart("After"))
        val messages = listOf(mixed, message(Role.ASSISTANT, textPart("Done")))
        val state = ChatState(sessionId = "s", messages = messages,
            records = listOf(before, photo, child, after).associateBy { it.callId })
        fun ranges(page: ChatState = state, reveal: Int? = null, qa: Boolean = false, compact: Boolean = true) =
            (buildTimelineEntries(page.messages.indices.toList(), page, qa, compact, reveal).first()
                as ReadingTimelineEntry.Single).mixedWork
        for (qa in listOf(false, true)) assertEquals(listOf(0..1, 5..6), ranges(qa = qa))
        assertTrue(ranges(reveal = 0).isEmpty())
        assertTrue(ranges(compact = false).isEmpty())
        assertTrue(ranges(state.copy(messages = listOf(mixed))).isEmpty())
        assertTrue(ranges(state.copy(messages = listOf(mixed, message(Role.USER, textPart("Next")), messages.last()))).isEmpty())
        val result = requireNotNull(before.result)
        for (row in listOf(before.copy(input = before.input.copy(runId = "other")),
            before.copy(input = before.input.copy(sessionId = "other")), before.copy(recoveryPending = true),
            before.copy(restartRequired = true), before.copy(state = Status.WAITING_APPROVAL, result = null),
            before.copy(result = result.copy(effect = Effect.UNKNOWN)), before.copy(result = result.copy(inconsistentRead = true)),
            child.copy(recoveryPending = true), photo.copy(state = Status.RUNNING, result = null))) {
            assertTrue(ranges(state.copy(records = state.records + (row.callId to row))).isEmpty())
        }
    }

    @Test fun monitorCountsTrackLiveWorkIndependentlyOfExecutionAndDelivery() {
        val watch = SessionWakeupSummary("ci", SessionWakeupKind.CONDITION_WATCH, "CI", null, null, 1)
        val state = ChatState(sessionId = "a", activeSessionIds = setOf("b")).withSessionWatches(mapOf(
            "a" to listOf(watch.copy(held = true)),
            "b" to listOf(watch, watch.copy(id = "exit", kind = SessionWakeupKind.PROCESS_EXIT)),
            "c" to listOf(watch.copy(awaitingDelivery = true)),
            "d" to listOf(watch.copy(blocked = true)),
            "e" to listOf(watch.copy(kind = SessionWakeupKind.TIMER)),
            "f" to listOf(watch.copy(kind = SessionWakeupKind.PROCESS_HEARTBEAT)),
        ))
        assertEquals(setOf("a", "b", "f"), state.runningSessionIds)
        assertTrue(state.pendingWakeups.single().held)
        assertFalse(state.isExecuting("a"))
        assertTrue(state.isExecuting("b"))
        assertEquals(setOf("b"), state.withSessionWatches(emptyMap()).runningSessionIds)
    }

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

        val full = buildTimelineEntries(visible, state)
        assertEquals(3, full.size)
        assertEquals(listOf(1, 2, 3), (full[1] as ReadingTimelineEntry.WorkGroup).messageIndices)
        val qa = buildTimelineEntries(visible, state, qaOnly = true)
        assertEquals(3, qa.size)
        assertEquals(listOf(3), (qa[1] as ReadingTimelineEntry.WorkGroup).messageIndices)
        assertEquals(4, (qa.last() as ReadingTimelineEntry.Single).messageIndex)

        // No part renderer or exact search result may be swallowed by a disclosure.
        val plugin = buildTimelineEntries(visible, state, compactThinking = false)
        assertEquals(visible, plugin.map { (it as ReadingTimelineEntry.Single).messageIndex })
        val history = buildTimelineEntries(visible, state.copy(showingOlder = true), revealIndex = 2)
        assertEquals(2, (history.single { it.containsMessageIndex(2) } as ReadingTimelineEntry.Single).messageIndex)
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
        assertEquals(parts.indices.map { WorkRow(it) }, workRows(parts, ChatState(records = records)))
    }

    @Test fun observationFrameKeepsItsParallelDeviceCheckOnTheRailWithoutSwallowingMedia() {
        for (key in listOf("screen_observe", "screen_capture", "screen_zoom")) checkFrame(key)
    }

    private fun checkFrame(key: String) {
        val base = readAttempt("frame", Status.SUCCEEDED)
        val def = requireNotNull(base.input.definition).copy(toolKey = "host/$key", modelName = "host_$key")
        val frame = BlobWrite(byteArrayOf(1, 2), "image/jpeg").ref
        val output = StoredToolOutput(BlobWrite(byteArrayOf(3), "application/json").ref, listOf(frame))
        val result = requireNotNull(base.result).copy(output = output)
        val observed = base.copy(input = base.input.copy(definition = def, modelName = def.modelName),
            definitionDigest = def.digest, result = result)
        val sibling = readAttempt("device", Status.SUCCEEDED)
        val deviceDef = def.copy(toolKey = "host/device_status", modelName = "host_device_status")
        val device = sibling.copy(input = sibling.input.copy(definition = deviceDef, modelName = deviceDef.modelName,
            stepId = observed.input.stepId), definitionDigest = deviceDef.digest)
        val observe = toolCallPart(observed.input.binding, def.modelName, "{}")
        val check = toolCallPart(device.input.binding, deviceDef.modelName, "{}")
        val messages = listOf(message(Role.ASSISTANT, textPart("Checking"), observe, check),
            message(Role.ASSISTANT, textPart("Done")))
        val state = ChatState(sessionId = "s", messages = messages, records = listOf(observed, device).associateBy { it.callId })
        val indices = listOf(0, 1)
        for (qa in listOf(false, true)) {
            val entries = buildTimelineEntries(indices, state, qaOnly = qa)
            val work = entries.first() as ReadingTimelineEntry.WorkGroup
            assertEquals(listOf(0), work.messageIndices)
            assertTrue(work.hasAnswer)
            assertEquals(1, (entries.last() as ReadingTimelineEntry.Single).messageIndex)
        }
        assertFalse(observe.canFoldInHistory(state))
        assertTrue(buildTimelineEntries(indices, state, revealIndex = 0).first() is ReadingTimelineEntry.Single)
        assertTrue(buildTimelineEntries(indices, state, compactThinking = false).first() is ReadingTimelineEntry.Single)
        for (other in listOf(observed.copy(effectiveRisk = Risk.WRITE), observed.copy(recoveryPending = true),
            observed.copy(restartRequired = true), observed.copy(instance = null),
            observed.copy(input = observed.input.copy(sessionId = "elsewhere")),
            observed.copy(input = observed.input.copy(definition = def.copy(toolKey = "host/other"))),
            observed.copy(input = observed.input.copy(definition = def.copy(owner = "plugin"))),
            observed.copy(input = observed.input.copy(definition = def.copy(toolKey = IMAGE_TOOL_KEY))),
            observed.copy(result = result.copy(effect = Effect.UNKNOWN)), observed.copy(result = result.copy(inconsistentRead = true)),
            observed.copy(result = result.copy(output = output.copy(warning = "check"))),
            observed.copy(result = result.copy(output = output.copy(media = listOf(frame, frame)))),
            observed.copy(result = result.copy(output = output.copy(media = listOf(output.raw)))))) {
            val changed = state.copy(records = state.records + (observed.callId to other))
            assertTrue(buildTimelineEntries(indices, changed).first() is ReadingTimelineEntry.Single)
        }
    }

    @Test fun aProblemInTheMiddleNeverDisappearsInsideARepeat() {
        val bindings = (1..5).map { callBinding("p", "r$it", "resp$it", 0, "w$it") }
        val parts = bindings.map { toolCallPart(it, "Read", "{}") }
        val records = bindings.map { succeededRecord(it, "Read") }.associateBy { it.callId }
        val mid = records.getValue(bindings[2].callId)
        assertEquals(listOf(WorkRow(0, 5)), workRows(parts, ChatState(records = records)))
        val boundaries = parts.indices.map { WorkRow(it) }
        assertEquals(boundaries, workRows(parts, ChatState(records = records - mid.callId)))
        listOf(failedRecord(bindings[2], "Read"), mid.copy(state = Status.RUNNING, result = null),
            mid.copy(state = Status.WAITING_APPROVAL, result = null), mid.copy(recoveryPending = true),
            mid.copy(result = requireNotNull(mid.result).copy(effect = Effect.UNKNOWN))).forEach { changed ->
            assertEquals(boundaries, workRows(parts, ChatState(records = records + (changed.callId to changed))))
        }
    }

    @Test fun completedTurnProjectsLongNotesAndTheFinalThoughtOnceAndKeepsTheForkIndex() {
        val binding = callBinding("p", "r", "resp", 0, "w")
        val messages = listOf(
            message(Role.USER, textPart("Audit")),
            message(Role.ASSISTANT, textPart("Status ".repeat(100))),
            message(Role.ASSISTANT, reasoningPart("Plan", null), toolCallPart(binding, "Read", "{}")),
            message(Role.TOOL, toolResultPart(binding.callId, "result")),
            message(Role.ASSISTANT, textPart("Results received")),
            message(Role.ASSISTANT, reasoningPart("Verify", null), textPart("Report")),
        )
        val state = ChatState(sessionId = "s", messageOffset = 40, messages = messages,
            records = mapOf(binding.callId to succeededRecord(binding, "Read")))
        val indices = listOf(0, 1, 2, 4, 5)
        val entries = buildTimelineEntries(indices, state, compactThinking = true)
        val live = buildTimelineEntries(indices, state.copy(active = true))
        assertEquals(entries, live)
        assertEquals(5, (live.last() as ReadingTimelineEntry.Single).messageIndex)
        val continued = state.copy(active = true, messages = messages + message(Role.ASSISTANT,
            toolCallPart(callBinding("p", "later", "r2", 0, "next"), "Read", "{}")))
        val running = buildTimelineEntries(indices + 6, continued).last() as ReadingTimelineEntry.WorkGroup
        assertTrue(running.keepOpen)
        assertFalse(running.hasAnswer)
        assertEquals(listOf(1, 2, 4, 5, 6), running.messageIndices)
        assertEquals(3, entries.size)
        val work = entries[1] as ReadingTimelineEntry.WorkGroup
        assertEquals(listOf(1, 2, 4), work.messageIndices)
        assertEquals(5, work.answerReasoningIndex)
        assertFalse(work.keepOpen)
        assertFalse(work.containsMessageIndex(5))
        assertTrue((entries[2] as ReadingTimelineEntry.Single).reasoningInProcess)
        assertEquals(3, entries.map { it.stableKey(40) }.toSet().size)
        assertEquals(listOf(0, 5), buildTimelineEntries(indices, state, qaOnly = true, compactThinking = true)
            .map { (it as ReadingTimelineEntry.Single).messageIndex })
        assertEquals(ChatForkPoint("s", 0, 45, Role.ASSISTANT), chatForkPoint(state, messages[5]))
    }

    @Test fun interruptionNeverCollapsesEarlierNarrationOrCrossesUsersMediaAndRuns() {
        val a = callBinding("p", "a", "ra", 0, "a")
        val b = callBinding("p", "b", "rb", 0, "b")
        val other = succeededRecord(b, "Read")
        val messages = listOf(
            message(Role.ASSISTANT, textPart("Only explanation")),
            message(Role.ASSISTANT, toolCallPart(a, "Read", "{}")),
            message(Role.ASSISTANT, toolCallPart(b, "Read", "{}")),
            message(Role.ASSISTANT, mediaPart(io.github.bytejuno.thetacore.agent.protocol.MediaKind.IMAGE, blobRef("id", "image/png", 5))),
            message(Role.USER, textPart("Wait")),
            message(Role.ASSISTANT, textPart("Update")),
            message(Role.ASSISTANT, textPart("Partial answer")),
        )
        val state = ChatState(messages = messages, records = mapOf(a.callId to succeededRecord(a, "Read"),
            b.callId to other.copy(input = other.input.copy(runId = "other"))))
        fun trace(page: ChatState) = buildTimelineEntries(messages.indices.toList(), page, compactThinking = true)
        val entries = trace(state)
        assertEquals(listOf(0, 1), (entries.first() as ReadingTimelineEntry.WorkGroup).messageIndices)
        assertTrue((entries.first() as ReadingTimelineEntry.WorkGroup).keepOpen)
        assertEquals(listOf(2), (entries[1] as ReadingTimelineEntry.WorkGroup).messageIndices)
        assertEquals(listOf(3, 4, 6), entries.filterIsInstance<ReadingTimelineEntry.Single>().map { it.messageIndex })
        assertFalse((entries[4] as ReadingTimelineEntry.WorkGroup).keepOpen)
        for (page in listOf(state.copy(pending = true), state.copy(error = 1),
            state.copy(notice = io.github.bytejuno.thetacore.R.string.chat_stopped))) {
            assertTrue((trace(page)[4] as ReadingTimelineEntry.WorkGroup).keepOpen)
        }
    }

    @Test fun thoughtSummaryIsPlainAndFootnoteShrinksWithoutDroppingTheTotal() {
        assertEquals("Review changes", thoughtPreview("\n  ## **Review changes**\nDetails"))
        val labels = turnStatsLabels(ChatUsageStats(lastTurnTtftMs = 150, lastTurnDurationMs = 2400,
            lastTurnOutputTokens = 180, lastTurnDecodeMs = 2000))
        assertEquals(3, labels.size)
        assertEquals("2.4s", labels.last())
        assertTrue(labels.first().contains("180 tok"))
        assertTrue(turnStatsLabels(ChatUsageStats()).isEmpty())
    }
}
