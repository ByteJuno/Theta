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
