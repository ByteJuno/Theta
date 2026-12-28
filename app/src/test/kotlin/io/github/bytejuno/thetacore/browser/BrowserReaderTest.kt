package io.github.bytejuno.thetacore.browser

import android.app.Activity
import android.app.Application
import android.content.ClipData
import android.content.Intent
import android.graphics.Bitmap
import android.net.Uri
import androidx.activity.ComponentActivity
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.collectAsState
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.unit.Density
import io.github.bytejuno.thetacore.sdk.browserPageInfo
import io.github.bytejuno.thetacore.ui.theme.*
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
class BrowserReaderTest {
    @get:Rule val rule = createEmptyComposeRule()
    private val backend = SharedBrowserAndBridgesTest.FakeBrowserBackend()
    private val reader = SharedBrowserController(backend)
    private fun show(style: UiStyle = UiStyle.HYPER, scale: Float = 1f, body: () -> Unit) {
        val controller = Robolectric.buildActivity(ComponentActivity::class.java).setup().visible()
        try {
            val activity = controller.get()
            runBlocking {
                themePreferenceStore(activity).setUiStyle(style)
                reader.requestManualTakeover()
            }
            activity.setContentView(ComposeView(activity).apply { setContent {
                CompositionLocalProvider(LocalDensity provides Density(1f, scale)) {
                    ThetaTheme(systemDark = style == UiStyle.HYPER) {
                        val state = reader.state.collectAsState().value
                        if (state.takeoverActive) BrowserReader(reader, state) {}
                    }
                }
            } })
            settle()
            body()
        } finally { controller.pause().stop().destroy() }
    }
    private fun settle() { rule.mainClock.advanceTimeBy(800); rule.waitForIdle() }
    private fun icon(label: String) { rule.onNodeWithContentDescription(label).assertIsDisplayed().performClick(); settle() }
    private fun tap(label: String) { rule.onNodeWithText(label).performClick(); settle() }
    private fun field() = rule.onNode(hasSetTextAction())
    private fun capture(name: String) {
        val dir = System.getenv("THETA_UI_EVIDENCE") ?: return
        File(dir, "reader-" + name + ".png").outputStream().use {
            check(rule.onRoot().captureToImage().asAndroidBitmap().compress(Bitmap.CompressFormat.PNG, 100, it))
        }
    }

    @Test fun editingIsLocalAndSurvivesTitleAndUrlCallbacks() = show {
        rule.onNodeWithText("浏览网页").assertIsDisplayed()
        capture("dark")
        icon("编辑网址")
        field().performTextReplacement("file:///test")
        icon("前往")
        rule.onNodeWithText("请检查网址，或输入搜索关键词。").assertIsDisplayed()
        field().performTextReplacement("docs.example.org/guide?draft=2")
        rule.runOnIdle { backend.pageListener!!(browserPageInfo("https://news.example.org/", "News")) }
        field().assertTextContains("docs.example.org/guide?draft=2")
        assertTrue(backend.url.isEmpty())
        field().performImeAction()
        settle()
        assertEquals("https://docs.example.org/guide?draft=2", backend.url)
        rule.onNodeWithText("docs.example.org").assertIsDisplayed()
        rule.onNodeWithText("draft=2", substring = true).assertDoesNotExist()
        icon("编辑网址")
        field().assertTextContains(backend.url)
        field().performTextReplacement("river trail")
        assertEquals("https://docs.example.org/guide?draft=2", backend.url)
        icon("前往")
        assertEquals("https://duckduckgo.com/?q=river%20trail", backend.url)
        icon("网页选项")
        tap("关闭当前网页")
        assertEquals(0, backend.clears)
        rule.onNodeWithText("浏览网页").assertIsDisplayed()
        icon("返回 Theta")
        assertFalse(reader.state.value.takeoverActive)
    }

    @Test fun clearingSharedDataRequiresAnExplicitConfirmation() = show {
        icon("编辑网址")
        field().performTextReplacement("docs.example.org")
        icon("前往")
        icon("网页选项")
        tap("清除浏览数据")
        tap("取消")
        assertEquals(0, backend.clears)
        rule.onNodeWithText("docs.example.org").assertIsDisplayed()
        icon("网页选项")
        tap("清除浏览数据")
        tap("清除")
        assertEquals(1, backend.clears)
        rule.onNodeWithText("浏览网页").assertIsDisplayed()
        assertFalse(reader.state.value.clearingData)
    }

    @Test fun returnToSourcesBypassesWebHistory() = show {
        rule.runOnIdle {
            runBlocking {
                reader.finishManualTakeover()
                reader.visitFromSource("https://docs.example.org/guide")
            }
            backend.pageListener!!(browserPageInfo(backend.url, "Guide", canGoBack = true))
        }
        rule.onNodeWithText("Guide").assertIsDisplayed()
        tap("返回来源")
        assertFalse(reader.state.value.takeoverActive)
        assertTrue(backend.actions.isEmpty())
    }

    @Test @Config(qualifiers = "en-w320dp-h640dp-mdpi")
    fun narrowReaderCanStopNavigateAndSearchWithoutChangingTheUrl() = show(UiStyle.MATERIAL3, 1.6f) {
        capture("narrow")
        rule.runOnIdle {
            backend.url = "https://example.org/"
            backend.pageListener!!(browserPageInfo(backend.url, "River", true, true, true))
        }
        icon("Stop loading")
        assertEquals(1, backend.stops)
        rule.runOnIdle { backend.pageListener!!(browserPageInfo(backend.url, "River", false, true, true)) }
        icon("Forward")
        icon("Back")
        icon("Reload")
        assertEquals(listOf("forward", "back", "reload"), backend.actions.map { it.action })
        icon("Page options")
        tap("Find on page")
        field().performTextReplacement("River valley")
        field().assertTextContains("River valley")
        assertEquals("https://example.org/", backend.url)
        icon("Close")
        icon("Page options")
        tap("Return to Theta")
        assertFalse(reader.state.value.takeoverActive)
    }

    @Test fun menuTogglesBetweenMobileAndDesktopSite() = show {
        assertEquals(BrowserViewportPreset.DESKTOP, reader.state.value.viewportPreset)
        icon("网页选项")
        tap("切换为移动版")
        assertEquals(BrowserViewportPreset.MOBILE, reader.state.value.viewportPreset)
        assertEquals(listOf(BrowserViewportPreset.MOBILE to true), backend.viewportUpdates)
        icon("网页选项")
        tap("切换为桌面版")
        assertEquals(BrowserViewportPreset.DESKTOP, reader.state.value.viewportPreset)
        assertEquals(
            listOf(BrowserViewportPreset.MOBILE to true, BrowserViewportPreset.DESKTOP to true),
            backend.viewportUpdates,
        )
    }

    @Test fun parseBrowserFileChooserResultHandlesSingleMultiAndCanceled() {
        val first = Uri.parse("content://example.org/a.txt")
        val second = Uri.parse("content://example.org/b.txt")

        assertNull(parseBrowserFileChooserResult(Activity.RESULT_CANCELED, Intent().setData(first)))
        assertNull(parseBrowserFileChooserResult(Activity.RESULT_OK, null))

        val single = parseBrowserFileChooserResult(Activity.RESULT_OK, Intent().setData(first))
        assertArrayEquals(arrayOf(first), single)

        val multiIntent = Intent().apply {
            clipData = ClipData.newRawUri("files", first).apply {
                addItem(ClipData.Item(second))
            }
        }
        val multi = parseBrowserFileChooserResult(Activity.RESULT_OK, multiIntent)
        assertArrayEquals(arrayOf(first, second), multi)
    }
}
