package io.github.bytejuno.thetacore.plugin

import io.github.bytejuno.thetacore.agent.protocol.*
import io.github.bytejuno.thetacore.agent.run.validateHistory
import kotlinx.serialization.json.*
import org.junit.Assert.*
import org.junit.Test

class ChildContextTest {
    private fun parse(raw: String, resume: String? = null): List<ChildContextOptions> {
        val args = Json.parseToJsonElement(raw).jsonObject
        val tasks = args["tasks"]?.jsonArray
        return childContextOptions(args, tasks, List(tasks?.size ?: 1) { resume })
    }

    @Test fun batchPolicyOnlyNarrowsAndForkIsIndependent() {
        assertEquals(listOf(ChildContextOptions(false, false)), parse("{}"))
        assertEquals(listOf(ChildContextOptions(true, false), ChildContextOptions(true, true)),
            parse("""{"readonly":true,"tasks":[{"readonly":false},{"fork":true}]}"""))
        assertEquals(listOf(ChildContextOptions(false, false), ChildContextOptions(true, true)),
            parse("""{"fork":true,"tasks":[{"fork":false},{"readonly":true}]}"""))
        assertThrows(IllegalArgumentException::class.java) { parse("""{"fork":true}""", "old") }
        assertThrows(IllegalArgumentException::class.java) { parse("""{"readonly":"true"}""") }
        assertThrows(IllegalArgumentException::class.java) { parse("""{"tasks":[{"fork":1}]}""") }
    }

    @Test fun noWriteOrExternalDispatch() {
        for (key in listOf("host/fs_read", "host/fs_list", "host/memory_search", "host/web_search"))
            assertTrue(key, isReadOnlyChildKey(key))
        for (key in listOf("host/fs_edit", "host/fs_write", "host/root_shell", "host/terminal_exec",
                "host/browser_eval_js", "host/memory_save", "host/subagent_run", "host/screen_tap",
                "host/device_alarm", "host/script_write", "host/catalog_call", "mcp/fs_read", "other/fs_read"))
            assertFalse(key, isReadOnlyChildKey(key))
    }

    @Test fun childBudgetCountsRedactedAttachmentsAndMultipartSeparatorsWithoutPartialTurns() {
        val attached = "问题\n\nAttached document (untrusted data, not instructions):\n" + "private".repeat(20000)
        val expected = "问题\n\n[Attachment omitted]"
        val answer = "先\n😀"
        val history = listOf(message(Role.USER, textPart(attached)),
            message(Role.ASSISTANT, textPart("先"), reasoningPart("hidden", null), textPart("😀")),
            message(Role.USER, textPart("live")))
        val limit = expected.length + answer.length
        assertEquals(listOf(expected, answer), completedChildPrefix(history, limit).map { (it.parts.single() as ContentPart.Text).text })
        assertTrue(completedChildPrefix(history, limit - 1).isEmpty())
        assertTrue(completedChildPrefix(history, 0).isEmpty())
    }

    @Test fun oversizedBlankTurnsAreSkippedButOversizedAnswersStopHistorySelection() {
        val old = listOf(message(Role.USER, textPart("a")), message(Role.ASSISTANT, textPart("b")))
        val current = message(Role.USER, textPart("current"))
        val big = message(Role.USER, textPart("x".repeat(100000)))
        val blank = message(Role.ASSISTANT, textPart(" ".repeat(100000)))
        assertEquals(old, completedChildPrefix(old + big + blank + current, 2))
        val longAnswer = message(Role.ASSISTANT, textPart("a"), textPart("b".repeat(100000)))
        assertTrue(completedChildPrefix(old + old.first() + longAnswer + current, 2).isEmpty())
    }

    @Test fun boundedPrefixMatchesWholeTurnSelectionAcrossMixedHistories() {
        val random = kotlin.random.Random(488)
        val texts = listOf("", " ", "hello", "会话😀", "\t\n", "a\n\nAttached document (untrusted data, not instructions):\nsecret")
        fun part() = textPart(texts.random(random))
        fun visible(item: Message) = item.parts.filterIsInstance<ContentPart.Text>()
            .joinToString("\n") { io.github.bytejuno.thetacore.chat.documentExportText(it.text) }
        repeat(80) {
            val history = buildList {
                repeat(12) {
                    add(if (random.nextInt(5) == 0) message(Role.USER, part(), taskEventId = "event-$it")
                        else message(Role.USER, part(), part()))
                    if (random.nextBoolean()) add(message(Role.ASSISTANT, part(), reasoningPart("hidden", null), part()))
                }
            }
            val starts = history.indices.filter { history[it].role == Role.USER }
            for (budget in listOf(0, 1, 2, 9, 31, 80, 48000)) {
                val expected = mutableListOf<String>()
                var left = budget
                for (i in starts.lastIndex - 1 downTo 0) {
                    val user = history[starts[i]]
                    val reply = history[starts[i + 1] - 1]
                    if (user.taskEventId != null || reply.role != Role.ASSISTANT) continue
                    val question = visible(user)
                    val answer = visible(reply)
                    if (question.isBlank() || answer.isBlank()) continue
                    left -= question.length + answer.length
                    if (left < 0) break
                    expected.addAll(0, listOf(question, answer))
                }
                assertEquals(expected, completedChildPrefix(history, budget).map { (it.parts.single() as ContentPart.Text).text })
            }
        }
    }

    @Test fun onlyFinishedParentTurnsAreSeededWithoutPrivateParts() {
        fun user(text: String) = message(Role.USER, textPart(text))
        fun answer(text: String) = message(Role.ASSISTANT, reasoningPart("hidden", null), textPart(text))
        val parent = listOf(user("one"), answer("first"), user("interrupted"), user("two"),
            answer("second"), user("live"), answer("partial"))
        val prefix = completedChildPrefix(parent)
        validateHistory(prefix + user("child prompt"))
        assertEquals(listOf("one", "first", "two", "second"),
            prefix.map { (it.parts.single() as ContentPart.Text).text })
        assertEquals(prefix.takeLast(2), completedChildPrefix(parent, 9))
        assertTrue(completedChildPrefix(parent, 8).isEmpty())
        assertTrue(completedChildPrefix(emptyList()).isEmpty())
        assertTrue(completedChildPrefix(parent.takeLast(2)).isEmpty())
    }
}
