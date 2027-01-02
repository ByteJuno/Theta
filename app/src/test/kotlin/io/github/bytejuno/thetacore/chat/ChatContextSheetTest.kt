package io.github.bytejuno.thetacore.chat

import android.app.Application
import android.content.ClipboardManager
import android.content.Context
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
import io.github.bytejuno.thetacore.agent.protocol.tokenUsage
import io.github.bytejuno.thetacore.agent.run.ContextSummary
import io.github.bytejuno.thetacore.agent.run.RequestUsage
import io.github.bytejuno.thetacore.agent.run.RequestUsagePage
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
class ChatContextSheetTest {
    @get:Rule val rule = createEmptyComposeRule()
    private val requests = RequestUsagePage(listOf(
        RequestUsage(22, false, tokenUsage(380, outputTokens = 31)),
        RequestUsage(21, true, tokenUsage(17830, 8900, 300, 492, 150)),
    ), older = 21)
    private val stats = ChatUsageStats().withRequests(requests.items)
    private val summary = ContextSummary("已核对项目进度，待补充测试结果。", 36, 4, 19000, 2860)
    private var failOnce = false
    private var reads = 0
    private val actions = ChatUiActions({}, {}, {}, {}, {}, {}, {}, {}, {}, {}, {}, {}, {}, {}, {}, {}, {}, {}, {}, {},
        { _, _, _ -> }, { _, _, _ -> }, { _, _, _, _ -> }, { _, _, _ -> }, { _, _ -> null }, { _, _ -> null },
        readUsage = { session, cursor ->
            assertEquals("session", session)
            assertEquals(21L, cursor)
            RequestUsagePage(listOf(RequestUsage(20, true, null)))
        }, readSummary = { session ->
            assertEquals("session", session)
            reads++
            if (failOnce && reads == 1) error("unavailable")
            summary
        })

    private fun show(style: UiStyle, scale: Float = 1f, body: (ComponentActivity) -> Unit) {
        val controller = Robolectric.buildActivity(ComponentActivity::class.java).setup().visible()
        try {
            val activity = controller.get()
            runBlocking { themePreferenceStore(activity).setUiStyle(style) }
            activity.setContentView(ComposeView(activity).apply { setContent {
                CompositionLocalProvider(LocalDensity provides Density(1f, scale)) {
                    ThetaTheme(systemDark = style == UiStyle.HYPER) {
                        ChatContextSheet(ChatState(sessionId = "session", requests = requests), actions, stats, 32000, true) {}
                    }
                }
            } })
            rule.waitUntil(10000) { rule.onAllNodesWithText("最近一次对话请求").fetchSemanticsNodes().isNotEmpty() }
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

    @Test fun overviewAndRequestsShareLoadedTotalsAndCopyOnlyTheSummary() = show(UiStyle.HYPER) { activity ->
        text("预计剩余空间").assertIsDisplayed()
        text("已加载的请求").assertIsDisplayed()
        capture("context-overview.png")
        text("请求").performClick()
        text("其他请求 · 22").assertIsDisplayed()
        text("对话请求 · 21").assertIsDisplayed()
        capture("context-requests.png")
        rule.onNode(hasScrollToIndexAction()).performScrollToNode(hasText("加载更早的请求"))
        text("加载更早的请求").performClick()
        rule.onNode(hasScrollToIndexAction()).performScrollToNode(hasText("对话请求 · 20"))
        text("未上报用量").performScrollTo().assertIsDisplayed()
        text("概览").performClick()
        text("全部已记录的请求").assertIsDisplayed()
        text("3 次请求中有 2 次上报用量").assertIsDisplayed()
        assertEquals(0, reads)
        text("摘要").performClick()
        text(summary.text).assertIsDisplayed()
        text("已摘要 36 条消息 · 后续 4 条").assertIsDisplayed()
        capture("context-summary.png")
        text("复制摘要").performClick()
        rule.waitForIdle()
        val clipboard = activity.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        assertEquals(summary.text, clipboard.primaryClip?.getItemAt(0)?.text.toString())
    }

    @Test @Config(qualifiers = "zh-w320dp-h640dp-mdpi")
    fun summaryRetriesLocallyAndKeepsActionsVisibleAtLargeFont() {
        failOnce = true
        show(UiStyle.MATERIAL3, 1.5f) {
            text("摘要").performClick()
            text("重试").performClick()
            text("复制摘要").performScrollTo().assertIsDisplayed()
            text("压缩上下文").assertIsDisplayed()
            rule.onNodeWithContentDescription("关闭").assertIsDisplayed()
            capture("context-narrow.png")
            assertEquals(2, reads)
        }
    }
}
