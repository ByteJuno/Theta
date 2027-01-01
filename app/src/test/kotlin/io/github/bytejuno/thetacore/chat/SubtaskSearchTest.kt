package io.github.bytejuno.thetacore.chat

import io.github.bytejuno.thetacore.subagent.Subtask
import io.github.bytejuno.thetacore.subagent.TaskStage
import kotlin.random.Random
import kotlinx.coroutines.CancellationException
import org.junit.Assert.*
import org.junit.Test

class SubtaskSearchTest {
    @Test fun progressDoesNotInvalidateTextAndFieldsNeverJoin() {
        val task = Subtask("start", model = "Standard", reason = "failure", output = "End", receiptPrompt = "start extra")
        val text = TaskSearchText(task)
        assertEquals(text, TaskSearchText(task.copy(steps = 12, tools = 7, elapsedMs = 900, stage = TaskStage.RUNNING)))
        assertNotEquals(text, TaskSearchText(task.copy(output = "updated")))
        val rows = listOf(text)
        for (term in listOf("EXTRA", "standard", "Fail", "end")) assertEquals(listOf(0), rows.taskMatches(term))
        assertTrue(rows.taskMatches("failureEnd").isEmpty())
        assertTrue(rows.smallTaskSearch("start"))
        assertFalse(rows.smallTaskSearch("a".repeat(33)))
        assertFalse(List(64) { text.copy(output = "x".repeat(150)) }.smallTaskSearch("x"))
    }

    @Test fun matchesTheLiteralReferenceAcrossOverlappingPrefixesAndMixedScripts() {
        val random = Random(381)
        fun sample(n: Int) = buildString { repeat(n) { append("ABab汉üÜσΣς.[*]".random(random)) } }
        val rows = List(64) { TaskSearchText(sample(8), null, sample(2), sample(120) + "😀AaAaAb") }
        for (term in List(150) { sample(random.nextInt(1, 6)) } + listOf("😀", "aAab", "😀aaaaaB", "", "[*]")) {
            val expected = rows.indices.filter { i ->
                val row = rows[i]
                listOf(row.prompt, row.reason, row.output).any { it.contains(term, ignoreCase = true) }
            }
            assertEquals(term, expected, rows.taskMatches(term))
        }
    }

    @Test fun multiMegabyteRepeatedPrefixIsCancellableBeforeTheLastCharacter() {
        val rows = listOf(TaskSearchText("", null, "", "a".repeat(2 * 1024 * 1024) + "b"))
        val term = "A".repeat(4095) + "B"
        var checks = 0
        try {
            rows.taskMatches(term) { if (++checks == 4) throw CancellationException() }
            fail("cancelled scan returned results")
        } catch (_: CancellationException) { assertEquals(4, checks) }
        assertEquals(listOf(0), rows.taskMatches(term))
        assertTrue(rows.taskMatches(term + "c").isEmpty())
    }
}
