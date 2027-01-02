package io.github.bytejuno.thetacore.chat

import android.app.Application
import android.graphics.Bitmap
import androidx.activity.ComponentActivity
import androidx.compose.runtime.*
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.unit.Density
import io.github.bytejuno.thetacore.agent.ledger.ComposerFollowUp
import io.github.bytejuno.thetacore.ui.theme.ThetaTheme
import io.github.bytejuno.thetacore.ui.theme.UiStyle
import io.github.bytejuno.thetacore.ui.theme.themePreferenceStore
import java.io.File
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [33], qualifiers = "zh-w360dp-h760dp-mdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class ChatFollowUpsTest {
    @get:Rule val rule = createEmptyComposeRule()
    private val first = ComposerFollowUp("a", "按优先级整理这周的任务", images = 1, documents = 1)
    private val second = ComposerFollowUp("b", "列出还需要确认的时间")
    private var rows by mutableStateOf(listOf(first, second))
    private var savedDraft: String? = null
    private var closed = false
    private var recalled: ComposerFollowUp? = null
    private var conflict = false
    private var interrupted = false
    private var execution by mutableStateOf("run")
    private fun show(style: UiStyle = UiStyle.HYPER, scale: Float = 1f, test: () -> Unit) {
        val controller = Robolectric.buildActivity(ComponentActivity::class.java).setup().visible()
        try {
            val activity = controller.get()
            runBlocking { themePreferenceStore(activity).setUiStyle(style) }
            val actions = ChatUiActions({}, {}, {}, {}, {}, {}, {}, {}, {}, {}, {}, {}, {}, {}, {}, {}, {}, {}, {}, {},
                { _, _, _ -> }, { _, _, _ -> }, { _, _, _, _ -> }, { _, _, _ -> }, { _, _ -> null }, { _, _ -> null },
                reviseQueue = { change, done ->
                    assertEquals(rows, change.before)
                    if (!conflict) rows = change.after
                    interrupted = change.interrupt
                    done(!conflict)
                }, recallEntry = { item, done -> recalled = item; done(true) },
                appendQueueEdit = { savedDraft = it; true })
            activity.setContentView(ComposeView(activity).apply { setContent {
                CompositionLocalProvider(LocalDensity provides Density(1f, scale)) {
                    ThetaTheme(systemDark = style == UiStyle.HYPER) {
                        val head = rows.firstOrNull()?.let {
                            QueuedChatMessage(it.id, "s", it.text, emptyList(), emptyList(), null, execution, false, entry = it)
                        }
                        FollowUpSheet(ChatState(loading = false, sessionId = "s", active = true, queued = head,
                            executionId = execution, followUps = rows.drop(1)), actions) { closed = true }
                    }
                }
            } })
            rule.waitUntil(10000) { rule.onAllNodesWithContentDescription("关闭").fetchSemanticsNodes().isNotEmpty() }
            test()
        } finally { controller.pause().stop().destroy() }
    }
    private fun text(value: String) = rule.onNodeWithText(value)
    private fun field() = rule.onNode(hasSetTextAction())
    private fun capture(name: String, glass: Boolean = false) {
        val root = System.getenv("THETA_UI_EVIDENCE") ?: return
        rule.mainClock.advanceTimeBy(850)
        rule.waitForIdle()
        File(root, name).outputStream().use {
            // Miuix marks the sheet content as a dialog inside its host window.
            val window = if (glass) rule.onNode(isRoot() and hasAnyDescendant(isDialog())) else rule.onNode(isDialog())
            check(window.captureToImage().asAndroidBitmap()
                .compress(Bitmap.CompressFormat.PNG, 100, it))
        }
    }

    @Test fun savedEditorRetainsTheQuickWindowModelAndReadsLegacyRows() {
        val scope = androidx.compose.runtime.saveable.SaverScope { true }
        val route = io.github.bytejuno.thetacore.agent.run.ChatModelRoute("local", "swift", null)
        for (saved in listOf(null, route, route.copy(reasoning = "low"))) {
            val row = ComposerFollowUp("queued", "text", 1, 2, saved)
            val output = with(queueEditSaver) { requireNotNull(scope.save(row)) }
            assertEquals(row, queueEditSaver.restore(output))
        }
    }

    @Test fun editAndMoveKeepAttachmentIdentityAndConflictKeepsInput() = show {
        text("1 张图片 · 1 份文档").assertIsDisplayed()
        capture("queue-dark.png", glass = true)
        text("上移").performClick()
        rule.runOnIdle { assertEquals(second, rows.first()) }
        rule.onAllNodesWithText("编辑")[1].performClick()
        field().performTextReplacement("新的清单")
        conflict = true
        text("保存").performClick()
        field().assertTextContains("新的清单")
        conflict = false
        text("保存").performClick()
        rule.runOnIdle { assertEquals(first.copy(text = "新的清单"), rows.last()) }
        field().performTextReplacement("按日期汇总")
        text("加入待发列表").performClick()
        rule.runOnIdle { assertEquals("按日期汇总", rows.last().text) }
        text("待发列表 · 3/8").assertIsDisplayed()
    }

    @Test @Config(qualifiers = "zh-w320dp-h640dp-mdpi")
    fun largeTypeMaterialEditorKeepsUnsentChangesAfterHeadAdvances() = show(UiStyle.MATERIAL3, 1.6f) {
        rule.onAllNodesWithText("编辑")[0].performScrollTo().performClick()
        field().performTextReplacement("这条还没写完")
        rule.runOnIdle { rows = rows.drop(1) }
        field().assertTextContains("这条还没写完")
        capture("queue-large.png")
        text("保存为新草稿").assertIsDisplayed().performClick()
        rule.runOnIdle { assertEquals("这条还没写完", savedDraft); assertTrue(closed); assertEquals(listOf(second), rows) }
    }

    @Test fun menuCanPromoteASelectedMessageToInterruptAndRetainTheRest() = show {
        rule.onAllNodesWithContentDescription("消息操作")[1].performClick()
        text("插话优先发送").performClick()
        rule.runOnIdle { assertEquals(listOf(second, first), rows); assertTrue(interrupted); assertTrue(closed) }
    }

    @Test fun queueItemMenuCannotPromoteAcrossTurnsOrRemoveAnEditedMessage() = show {
        fun open() = rule.onAllNodesWithContentDescription("消息操作")[1].performClick()
        open()
        text("插话优先发送").assertIsDisplayed()
        rule.runOnIdle { execution = "next" }
        text("插话优先发送").assertDoesNotExist()
        open()
        text("移除").assertIsDisplayed()
        val changed = second.copy(text = "已在另一个窗口修改")
        rule.runOnIdle { rows = listOf(first, changed) }
        text("移除").assertDoesNotExist()
        rule.runOnIdle { assertFalse(interrupted); assertFalse(closed); assertEquals(listOf(first, changed), rows) }
        open()
        text("插话优先发送").performClick()
        rule.runOnIdle { assertTrue(interrupted); assertEquals(listOf(changed, first), rows) }
    }

    @Test fun fullQueueStillAllowsRecallAndRemoval() {
        rows = (1..8).map { ComposerFollowUp("$it", "任务 $it") }
        show {
            text("待发列表已满").assertIsNotEnabled()
            rule.onAllNodesWithContentDescription("消息操作")[0].performClick()
            text("移除").performClick()
            rule.runOnIdle { assertEquals(7, rows.size) }
            rule.onAllNodesWithText("撤回到草稿")[0].performClick()
            rule.runOnIdle { assertEquals("任务 2", recalled?.text); assertTrue(closed) }
        }
    }
}
