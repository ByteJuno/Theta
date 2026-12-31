package io.github.bytejuno.thetacore.chat

import io.github.bytejuno.thetacore.personal.PERSONAL_SEARCH_KEY
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.Assert.*
import org.junit.Test

class TimelinePreviewBoundaryTest {
    private fun preview(tool: String, key: String, text: String) =
        toolTimelineArgPreview(tool, buildJsonObject { put(key, text) }.toString())

    @Test fun keepsWholeEmojiAtEveryArgumentAndFailureBoundary() {
        for ((tool, key, limit) in listOf(Triple("host/fs_read", "path", 56),
            Triple("host/app_functions", "package", 80), Triple("host/scheduled_tasks", "name", 56),
            Triple("host/present_to_user", "reason", 56))) {
            val exact = "x".repeat(limit - 2) + "😀"
            assertEquals(exact, preview(tool, key, exact + "suffix"))
            val prefix = "x".repeat(limit - 1)
            assertEquals(prefix, preview(tool, key, prefix + "😀suffix"))
        }
        assertEquals("x".repeat(239), toolFailureSummary("error: " + "x".repeat(239) + "😀"))
        assertNull(preview(PERSONAL_SEARCH_KEY, "query", "private"))
    }

    @Test fun commandPreviewMatchesFirstNonblankLineWithoutPullingInLaterLines() {
        val spaces = " \t".repeat(8000)
        val cases = listOf("\r\n \t\n one\t two \r\nsecret", "a".repeat(55) + spaces + "b",
            "a".repeat(55) + spaces + "\nsecret", "\t\u3000A\u00a0B\u3000C  ", "x".repeat(90000), " \n ")
        for (text in cases) {
            val expected = text.lineSequence().map(String::trim).firstOrNull(String::isNotBlank)
                ?.replace(Regex("\\s+"), " ")?.take(56)
            assertEquals(expected, preview("host/terminal_exec", "command", text))
        }
    }
}
