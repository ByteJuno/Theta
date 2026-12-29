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
