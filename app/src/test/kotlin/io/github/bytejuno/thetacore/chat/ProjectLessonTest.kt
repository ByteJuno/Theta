package io.github.bytejuno.thetacore.chat

import android.app.Application
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import io.github.bytejuno.thetacore.agent.ledger.SessionGroup
import io.github.bytejuno.thetacore.ui.theme.ThetaTheme
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [33], qualifiers = "zh-w360dp-h720dp-mdpi")
class ProjectLessonTest {
    @get:Rule val rule = createEmptyComposeRule()
    private val group = SessionGroup("g", "示例", 0, 0L, "原有指令")

    @Test fun appendPreservesOriginalAndRejectsInvalidOrOversizeText() {
        assertEquals("原有指令\n\n第一行\n第二行", group.withLesson(" 第一行\r\n第二行 "))
        assertNotNull(group.withLesson("😀".repeat(500)))
        for (bad in listOf(" ", "原有指令", "x".repeat(501), "a\u202eb", "x\u0000y", "\ud800")) assertNull(group.withLesson(bad))
        assertNull(group.copy(instructions = "x".repeat(3998)).withLesson("y"))
        val idle = ChatState(loading = false, sessionId = "s", currentGroup = group)
        assertEquals(group, idle.lessonTarget())
        assertNull(idle.copy(showingOlder = true).lessonTarget())
        assertNull(idle.copy(active = true).lessonTarget())
        assertNull(idle.copy(currentGroup = null).lessonTarget())
    }

    @Test fun projectCapacityIncludesTheSeparatorAndCountsCodePoints() {
        assertEquals(3, lessonLength(" 😀\r\n好 "))
        assertEquals(500, group.copy(instructions = "").lessonCapacity())
        val near = group.copy(instructions = "😀".repeat(3996))
        assertEquals(2, near.lessonCapacity())
        assertEquals(near.instructions + "\n\n😀好", near.withLesson(" 😀好 "))
        assertNull(near.withLesson("😀好啊"))
        assertEquals(0, group.copy(instructions = "x".repeat(4000)).lessonCapacity())
    }

    @Test fun shortReplyStillNeedsAnExcerptWhenProjectIsNearlyFull() {
        val controller = Robolectric.buildActivity(ComponentActivity::class.java).setup().visible()
        try {
            val near = group.copy(instructions = "x".repeat(3995))
            controller.get().setContent { ThetaTheme {
                ProjectLessonSheet("s", near, "超过三字", { _, _, _ -> error("no automatic save") }) {}
            } }
            val save = rule.onNodeWithText("追加到项目指令")
            save.assertIsNotEnabled()
            rule.onNodeWithText("超过三字").assertExists()
            rule.onNodeWithText("0 / 3").assertExists()
            rule.onNode(hasSetTextAction()).performScrollTo().performTextReplacement(" 😀好呀 ")
            rule.onNodeWithText("3 / 3").assertExists()
            save.assertIsEnabled()
        } finally { controller.pause().stop().destroy() }
    }

    @Test fun oversizedPasteReplacesOldLessonButCannotSaveUntilCorrected() {
        val controller = Robolectric.buildActivity(ComponentActivity::class.java).setup().visible()
        try {
            val saved = mutableListOf<String>()
            controller.get().setContent { ThetaTheme {
                ProjectLessonSheet("s", group, "旧摘录", { _, _, note -> saved.add(note) }) {}
            } }
            val editor = rule.onNode(hasSetTextAction())
            val save = rule.onNodeWithText("追加到项目指令")
            save.assertIsEnabled()
            val exact = "😀".repeat(500)
            editor.performTextReplacement(exact + "多")
            editor.assertTextContains(exact + "多")
            rule.onNodeWithText("501 / 500").assertExists()
            rule.onNodeWithText("摘录过长", substring = true).assertExists()
            save.assertIsNotEnabled()
            editor.performTextReplacement(" " + exact)
            save.assertIsNotEnabled()
            assertTrue(saved.isEmpty())
            editor.performTextReplacement(exact)
            rule.onNodeWithText("摘录过长", substring = true).assertDoesNotExist()
            save.assertIsEnabled().performClick()
            rule.runOnIdle { assertEquals(listOf(exact), saved) }
        } finally { controller.pause().stop().destroy() }
    }

    @Test fun duplicateChecksUseNormalizedWholeLinesAndPreserveTheSaveRules() {
        val project = group.copy(instructions = "first\nsecond\nthird\nlast")
        for (text in listOf("first", " second\r\nthird ", "last")) {
            assertEquals(LessonCheck.DUPLICATE, project.checkLesson(text))
            assertNull(project.withLesson(text))
        }
        assertEquals(LessonCheck.READY, project.checkLesson("sec"))
        assertEquals(LessonCheck.INVALID, project.checkLesson("sec\u200bond"))
    }

    @Test fun currentInstructionsAreOptInAndViewingChangesNeverApprovesThem() {
        val controller = Robolectric.buildActivity(ComponentActivity::class.java).setup().visible()
        try {
            val target = mutableStateOf(group)
            controller.get().setContent { ThetaTheme {
                ProjectLessonSheet("s", target.value, "摘录", { _, _, _ -> fail("automatic save"); false }) {}
            } }
            val show = rule.onNodeWithText("查看当前项目指令")
            val save = rule.onNodeWithText("追加到项目指令")
            rule.onNodeWithText("原有指令").assertDoesNotExist()
            show.performClick()
            rule.onNodeWithText("原有指令").assertExists()
            rule.runOnIdle { target.value = group.copy(instructions = "最新指令\n摘录") }
            rule.onNodeWithText("原有指令").assertDoesNotExist()
            rule.onNodeWithText("最新指令\n摘录").assertDoesNotExist()
            show.performClick()
            rule.onNodeWithText("最新指令\n摘录").assertExists()
            save.assertIsNotEnabled()
            rule.onNodeWithText("收起当前项目指令").performClick()
            rule.onNodeWithText("按「示例」的最新指令重新核对草稿").performScrollTo().performClick()
            rule.onNodeWithText("项目指令中已有这段内容，无需重复添加。").assertExists()
            save.assertIsNotEnabled()
            rule.onNode(hasSetTextAction()).performTextReplacement("更新的摘录")
            save.assertIsEnabled()
        } finally { controller.pause().stop().destroy() }
    }

    @Test fun rejectedSaveNeedsANewSnapshotThenExplicitReviewAndSave() {
        val controller = Robolectric.buildActivity(ComponentActivity::class.java).setup().visible()
        try {
            val target = mutableStateOf(group)
            val attempts = mutableListOf<Pair<SessionGroup, String>>()
            val open = mutableStateOf(true)
            controller.get().setContent { ThetaTheme {
                if (open.value) ProjectLessonSheet("s", target.value, "原文", { session, expected, note ->
                    assertEquals("s", session)
                    attempts.add(expected to note)
                    attempts.size > 1
                }) { open.value = false }
            } }
            val save = rule.onNodeWithText("追加到项目指令")
            val review = rule.onNodeWithText("按「示例」的最新指令重新核对草稿")
            val editor = rule.onNode(hasSetTextAction())
            editor.performTextReplacement("手动摘录")
            save.performClick()
            save.assertIsNotEnabled()
            review.assertDoesNotExist()
            editor.performTextReplacement("新草稿")
            save.assertIsNotEnabled()
            val latest = group.copy(instructions = "其他指令")
            rule.runOnIdle { target.value = latest }
            save.assertIsNotEnabled()
            review.performScrollTo().performClick()
            editor.assertTextContains("新草稿")
            rule.runOnIdle { assertEquals(listOf(group to "手动摘录"), attempts) }
            save.assertIsEnabled().performClick()
            rule.runOnIdle {
                assertEquals(listOf(group to "手动摘录", latest to "新草稿"), attempts)
                assertFalse(open.value)
            }
        } finally { controller.pause().stop().destroy() }
    }

    @Test fun reviewRevalidatesExcerptWithoutReplacingItEvenWhenFull() {
        val controller = Robolectric.buildActivity(ComponentActivity::class.java).setup().visible()
        try {
            val target = mutableStateOf(group.copy(instructions = "x".repeat(3995)))
            controller.get().setContent { ThetaTheme {
                ProjectLessonSheet("s", target.value, "超过三字", { _, _, _ -> fail("automatic save"); false }) {}
            } }
            val editor = rule.onNode(hasSetTextAction())
            val save = rule.onNodeWithText("追加到项目指令")
            editor.performScrollTo().performTextReplacement("新草稿")
            fun review(instructions: String) {
                rule.runOnIdle { target.value = group.copy(instructions = instructions) }
                save.assertIsNotEnabled()
                rule.onNodeWithText("按「示例」的最新指令重新核对草稿").performScrollTo().performClick()
                rule.onNodeWithText("新草稿").assertExists()
            }
            review("新草稿")
            rule.onNodeWithText("3 / 500").assertExists()
            save.assertIsNotEnabled()
            review("x".repeat(3996))
            rule.onNodeWithText("3 / 2").assertExists()
            save.assertIsNotEnabled()
            review("x".repeat(4000))
            rule.onNodeWithText("3 / 0").assertExists()
            save.assertIsNotEnabled()
            review("其他指令")
            save.assertIsEnabled()
        } finally { controller.pause().stop().destroy() }
    }

    @Test fun changingSessionOrProjectCannotRetargetAnOpenDraft() {
        assertFalse(group.sameLessonProject(group.copy(createdAt = 1L)))
        val controller = Robolectric.buildActivity(ComponentActivity::class.java).setup().visible()
        try {
            val session = mutableStateOf("s")
            val target = mutableStateOf(group)
            controller.get().setContent { ThetaTheme {
                ProjectLessonSheet(session.value, target.value, "原文", { _, _, _ -> fail("automatic save"); false }) {}
            } }
            rule.onNode(hasSetTextAction()).performTextReplacement("私密草稿")
            rule.runOnIdle { target.value = group.copy(id = "other") }
            rule.onNodeWithText("追加到项目指令").assertDoesNotExist()
            rule.runOnIdle { session.value = "other"; target.value = group }
            rule.onNodeWithText("追加到项目指令").assertDoesNotExist()
        } finally { controller.pause().stop().destroy() }
    }

    @Test fun hugeTaskSourceCanBeReadWithoutPrefillingOrSavingIt() {
        val controller = Robolectric.buildActivity(ComponentActivity::class.java).setup().visible()
        try {
            val source = "开头" + "内容".repeat(20_000) + "结尾"
            val saved = mutableListOf<String>()
            controller.get().setContent { ThetaTheme {
                ProjectLessonSheet("s", group, source, { _, _, note -> saved.add(note) }, taskNumber = 2) {}
            } }
            val save = rule.onNodeWithText("追加到项目指令")
            save.assertIsNotEnabled()
            rule.onNodeWithText("结尾", substring = true).assertDoesNotExist()
            rule.onNode(hasScrollToIndexAction()).performScrollToIndex(source.resultSliceCount() - 1)
            rule.onNodeWithText("结尾", substring = true).assertExists()
            save.assertIsNotEnabled()
            rule.onNodeWithText("0 / 500").assertExists()
            rule.onNode(hasSetTextAction()).performScrollTo().performTextReplacement("手动摘录")
            assertTrue(saved.isEmpty())
            save.assertIsEnabled().performClick()
            rule.runOnIdle { assertEquals(listOf("手动摘录"), saved) }
        } finally { controller.pause().stop().destroy() }
    }

    @Test fun longReplyRequiresAnExplicitExcerptAndSave() {
        val controller = Robolectric.buildActivity(ComponentActivity::class.java).setup().visible()
        try {
            val saved = mutableListOf<String>()
            val open = mutableStateOf(true)
            controller.get().setContent { ThetaTheme {
                if (open.value) ProjectLessonSheet("s", group, "长".repeat(501), { session, target, note ->
                    assertEquals("s", session); assertEquals(group, target); saved.add(note)
                }) { open.value = false }
            } }
            val save = rule.onNodeWithText("追加到项目指令")
            save.assertIsNotEnabled()
            rule.onNode(hasSetTextAction()).performScrollTo().performTextReplacement("测试使用 JDK 21")
            assertTrue(saved.isEmpty())
            save.assertIsEnabled().performClick()
            rule.runOnIdle { assertEquals(listOf("测试使用 JDK 21"), saved); assertFalse(open.value) }
        } finally { controller.pause().stop().destroy() }
    }
}
