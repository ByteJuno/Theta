package io.github.bytejuno.thetacore.chat

import io.github.bytejuno.thetacore.agent.run.ChatGoal
import io.github.bytejuno.thetacore.agent.run.GoalItem
import io.github.bytejuno.thetacore.agent.run.GoalPhase
import io.github.bytejuno.thetacore.agent.run.GoalPlan
import io.github.bytejuno.thetacore.chat.markdown.MarkdownParser
import io.github.bytejuno.thetacore.chat.markdown.plainMarkdownDocument
import org.junit.Assert.*
import org.junit.Test

class ReplyChecklistTest {
    @Test fun appendInMessageOrderWithoutCopyingModelCompletionOrHiddenLinkTargets() {
        val docs = mapOf(4 to MarkdownParser.parse("- [x] 发布"),
            1 to MarkdownParser.parse("> - [x] 引用\n\n```\n- [ ] 示例\n```\n\n- [x] **构建**\n  - [X] [测试](https://example.com)"))
        val existing = listOf(GoalItem("原任务", done = true))
        val plan = requireNotNull(replyChecklist(docs, existing))
        assertEquals(existing + listOf(GoalItem("构建"), GoalItem("测试", child = true), GoalItem("发布")), plan)
        assertNull(replyChecklist(docs, plan))
    }

    @Test fun ambiguousTreesAndOutOfBoundsInputFailAsAWhole() {
        for (bad in listOf("- [ ] " + "a".repeat(121), "- [ ] a\u202eb", "- [ ] title\n  continued",
            "- [ ] root\n  - [ ] child\n    - [ ] too deep", "- plain\n  - [ ] orphan",
            "- [ ] parent\n  - plain", "- [ ] duplicate\n- [ ] duplicate")) {
            assertNull(bad, replyChecklist(mapOf(0 to MarkdownParser.parse("- [x] valid\n$bad")), emptyList()))
        }
        val docs = mapOf(1 to MarkdownParser.parse("- [ ] " + "a".repeat(120)))
        val full = List(GoalPlan.MAX_ITEMS) { GoalItem("item $it") }
        assertEquals(GoalPlan.MAX_ITEMS, replyChecklist(docs, full.dropLast(1))?.size)
        assertNull(replyChecklist(docs, full))
        assertNull(replyChecklist(docs + (2 to plainMarkdownDocument("fallback")), emptyList()))
    }

    @Test fun onlyEditableLiveSessionsCanStartAnImport() {
        val idle = ChatState(loading = false, sessionId = "s")
        val goal = ChatGoal("target", "test")
        assertTrue(idle.canImportChecklist())
        assertTrue(idle.copy(chatGoal = goal).canImportChecklist())
        for (locked in listOf(idle.copy(sessionId = null), idle.copy(loading = true), idle.copy(active = true),
            idle.copy(showingOlder = true), idle.copy(pending = true), idle.copy(compacting = true),
            idle.copy(goalRound = 1), idle.copy(error = 1), idle.copy(chatGoal = goal.copy(phase = GoalPhase.PAUSED)),
            idle.copy(chatGoal = goal.copy(phase = GoalPhase.COMPLETED, evidence = "done")),
            idle.copy(queued = QueuedChatMessage("q", "s", "wait", emptyList(), emptyList(), null, "run", false)))) {
            assertFalse(locked.canImportChecklist())
        }
    }
}
