package io.github.bytejuno.thetacore.chat

import android.app.Application
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import androidx.activity.ComponentActivity
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.unit.Density
import io.github.bytejuno.thetacore.modalCaptureTarget
import io.github.bytejuno.thetacore.ui.theme.*
import io.github.bytejuno.thetacore.browser.SharedBrowserAndBridgesTest
import io.github.bytejuno.thetacore.browser.SharedBrowserController
import java.io.File
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [33], qualifiers = "zh-w360dp-h760dp-mdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class ChatSourcesSheetTest {
    @get:Rule val rule = createEmptyComposeRule()
    private val backend = SharedBrowserAndBridgesTest.FakeBrowserBackend()
    private val reader = SharedBrowserController(backend)
    private val rows = listOf(
        ReplySource("https://docs.example.org/guide", "项目入门指南", "docs.example.org", setOf(ReplySourceKind.ANSWER, ReplySourceKind.FETCH)),
        ReplySource("https://docs.example.org/changes", "版本更新记录", "docs.example.org", setOf(ReplySourceKind.ANSWER)),
        ReplySource("https://journal.example.org/review", "每周回顾", "journal.example.org", setOf(ReplySourceKind.SEARCH), "按周查看进度和待办事项"),
    ) + (1..8).map { ReplySource("https://example.org/post/$it", "参考文章 $it", "example.org", setOf(ReplySourceKind.SEARCH)) }

    private fun show(style: UiStyle, scale: Float = 1f, body: (ComponentActivity) -> Unit) {
        val controller = Robolectric.buildActivity(ComponentActivity::class.java).setup().visible()
        try {
            val activity = controller.get()
            runBlocking { themePreferenceStore(activity).setUiStyle(style) }
            activity.setContentView(ComposeView(activity).apply { setContent {
                CompositionLocalProvider(LocalDensity provides Density(1f, scale)) {
                    ThetaTheme(systemDark = style == UiStyle.HYPER) { ReplySourcesReader(rows, reader) {} }
                }
            } })
            rule.waitUntil(10000) { rule.onAllNodesWithText("项目入门指南").fetchSemanticsNodes().isNotEmpty() }
            rule.mainClock.advanceTimeBy(850)
            rule.waitForIdle()
            body(activity)
        } finally { controller.pause().stop().destroy() }
    }
    private fun text(value: String) = rule.onNodeWithText(value)
    private fun capture(name: String) {
        val dir = System.getenv("THETA_UI_EVIDENCE") ?: return
        File(dir, name).outputStream().use {
            check(rule.modalCaptureTarget().captureToImage().asAndroidBitmap().compress(Bitmap.CompressFormat.PNG, 100, it))
        }
    }

    @Test fun searchShowAddressAndCopyOnlyTheFilteredUrls() = show(UiStyle.HYPER) { activity ->
        capture("sources-dark.png")
        rule.onNode(hasSetTextAction()).performTextReplacement("docs")
        text("来源与链接 · 2").assertIsDisplayed()
        text("复制当前列表的 2 个网址").performClick()
        rule.waitForIdle()
        val clipboard = activity.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        assertEquals(rows.take(2).joinToString("\n") { it.url }, clipboard.primaryClip?.getItemAt(0)?.text.toString())
        rule.onAllNodesWithText("已读取")[0].performClick()
        text("来源与链接 · 1").assertIsDisplayed()
        text("完整网址").performScrollTo().performClick()
        text(rows.first().url).assertIsDisplayed()
        rule.onNodeWithContentDescription("在浏览器打开").performScrollTo().performClick()
        rule.runOnIdle {
            val intent = shadowOf(activity.application).nextStartedActivity
            assertEquals(Intent.ACTION_VIEW, intent.action)
            assertEquals(rows.first().url, intent.dataString)
            assertTrue(intent.hasCategory(Intent.CATEGORY_BROWSABLE))
        }
    }

    @Test @Config(qualifiers = "zh-w320dp-h640dp-mdpi")
    fun narrowScreenSearchAndClearRestoreTheFullList() = show(UiStyle.MATERIAL3, 1.6f) {
        val field = rule.onNode(hasSetTextAction())
        field.performTextReplacement("空结果")
        text("清空筛选").performScrollTo().performClick()
        text("来源与链接 · 11").assertIsDisplayed()
        field.performTextReplacement("Journal 待办")
        text("每周回顾").performScrollTo().assertIsDisplayed()
        rule.onNodeWithContentDescription("用内置浏览器阅读").performScrollTo().assertIsDisplayed()
        rule.onNodeWithContentDescription("在浏览器打开").assertIsDisplayed()
        capture("sources-narrow.png")
        rule.onNodeWithContentDescription("关闭").assertIsDisplayed()
        rule.onNodeWithContentDescription("用内置浏览器阅读").performClick()
        rule.waitForIdle()
        assertEquals(rows[2].url, backend.url)
        text("每周回顾").assertDoesNotExist()
        rule.runOnIdle { runBlocking { reader.finishManualTakeover() } }
        rule.mainClock.advanceTimeBy(850)
        text("来源与链接 · 1").assertIsDisplayed()
        text("Journal 待办").assertIsDisplayed()
    }

    @Test fun returningFromAnArticleKeepsTheLastCardInView() = show(UiStyle.HYPER) {
        rule.onNode(hasScrollToIndexAction()).performScrollToIndex(rows.size)
        rule.onAllNodesWithContentDescription("用内置浏览器阅读").onLast().performScrollTo().performClick()
        rule.waitForIdle()
        assertEquals(rows.last().url, backend.url)
        rule.runOnIdle { runBlocking { reader.finishManualTakeover() } }
        rule.mainClock.advanceTimeBy(850)
        text("参考文章 8").assertIsDisplayed()
    }
}
