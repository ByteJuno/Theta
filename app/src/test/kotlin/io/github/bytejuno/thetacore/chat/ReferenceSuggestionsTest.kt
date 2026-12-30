package io.github.bytejuno.thetacore.chat

import android.app.Application
import android.graphics.Bitmap
import androidx.compose.ui.graphics.asAndroidBitmap
import java.io.File
import androidx.activity.ComponentActivity
import androidx.compose.runtime.*
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.unit.Density
import io.github.bytejuno.thetacore.ui.theme.*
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
class ReferenceSuggestionsTest {
    @get:Rule val rule = createEmptyComposeRule()

    private fun screen(style: UiStyle = UiStyle.HYPER, scale: Float = 1f, content: @Composable () -> Unit, test: () -> Unit) {
        val controller = Robolectric.buildActivity(ComponentActivity::class.java).setup().visible()
        try {
            val activity = controller.get()
            runBlocking { themePreferenceStore(activity).setUiStyle(style) }
            activity.setContentView(ComposeView(activity).apply { setContent {
                CompositionLocalProvider(LocalDensity provides Density(1f, scale)) {
                    ThetaTheme(systemDark = style == UiStyle.HYPER) { content() }
                }
            } })
            test()
        } finally { controller.pause().stop().destroy() }
    }

    @Test fun unchangedMentionNeverCarriesAnEditedPreviewIntoAnotherSource() {
        fun source(label: String) = object : ReferenceLookup {
            override val kinds = listOf(ReferenceKind.FILE)
            override suspend fun search(kind: ReferenceKind, query: String, folder: String) =
                if (folder.isEmpty()) listOf(ReferenceChoice("$label/", label))
                else listOf(ReferenceChoice("$label.txt") { "正文 $label" })
        }
        val owner = mutableStateOf<ReferenceLookup>(source("旧项目"))
        val compact = mutableStateOf(false)
        var attached: String? = null
        screen(content = {
            ReferenceSuggestions(ChatDraftSnapshot("@同名", emptyList(), null), owner.value, compact.value) { _, doc ->
                attached = doc.text
            }
        }) {
            fun enter(label: String) {
                rule.waitUntil(6_000) { rule.onAllNodesWithText(label).fetchSemanticsNodes().isNotEmpty() }
                rule.onNodeWithText(label).performClick()
            }
            enter("旧项目/")
            enter("旧项目.txt")
            rule.waitUntil(6_000) { rule.onAllNodes(hasSetTextAction()).fetchSemanticsNodes().isNotEmpty() }
            rule.onNode(hasSetTextAction()).performTextReplacement("私密修改")
            rule.runOnIdle { compact.value = true }
            rule.onNode(hasSetTextAction()).assertTextContains("私密修改")
            rule.runOnIdle { compact.value = false; owner.value = source("新项目") }
            rule.onNodeWithText("引用摘录").assertDoesNotExist()
            rule.onNodeWithText("私密修改").assertDoesNotExist()
            rule.onNodeWithText("旧项目.txt").assertDoesNotExist()
            enter("新项目/")
            enter("新项目.txt")
            rule.waitUntil(6_000) { rule.onAllNodes(hasSetTextAction()).fetchSemanticsNodes().isNotEmpty() }
            rule.onNode(hasSetTextAction()).assertTextContains("正文 新项目")
            assertNull(attached)
            rule.onNodeWithText("引用摘录").performClick()
            assertEquals("正文 新项目", attached)
        }
    }

    @Test fun scopeWarningsStayOutsideTheEditedAttachment() {
        val lookup = object : ReferenceLookup {
            override val kinds = listOf(ReferenceKind.FILE, ReferenceKind.CHAT)
            override suspend fun search(kind: ReferenceKind, query: String, folder: String) =
                if (kind == ReferenceKind.CHAT) listOf(ReferenceChoice("会话示例", transcript = {
                    ReferenceExcerpt("可编辑的摘录", earlier = true, clipped = true)
                })) else emptyList()
        }
        var attached: String? = null
        screen(content = {
            ReferenceSuggestions(ChatDraftSnapshot("@示例", emptyList(), null), lookup) { _, doc -> attached = doc.text }
        }) {
            rule.onNodeWithText("会话").performClick()
            rule.waitUntil(6_000) { rule.onAllNodesWithText("会话示例").fetchSemanticsNodes().isNotEmpty() }
            rule.onNodeWithText("会话示例").performClick()
            rule.waitUntil(6_000) { rule.onAllNodes(hasSetTextAction()).fetchSemanticsNodes().isNotEmpty() }
            rule.onNodeWithText("本次摘录未包含更早的会话记录。").assertIsDisplayed()
            rule.onNodeWithText("本次摘录中有长消息被截短。").assertIsDisplayed()
            rule.onNode(hasSetTextAction()).performTextReplacement("确认的正文")
            assertNull(attached)
            rule.onNodeWithText("引用摘录").performClick()
            assertEquals("确认的正文", attached)
        }
    }

    @Test fun selectBriefingRequiresExplicitAttachment() {
        val lookup = object : ReferenceLookup {
            override val kinds = ReferenceKind.entries
            override suspend fun search(kind: ReferenceKind, query: String, folder: String): List<ReferenceChoice> =
                if (kind == ReferenceKind.BRIEF && query == "行程") listOf(ReferenceChoice("行程 · 今天") { "明早出发" })
                else emptyList()
        }
        var attached: String? = null
        screen(content = {
            ReferenceSuggestions(ChatDraftSnapshot("@行程", emptyList(), null), lookup) { _, doc -> attached = doc.text }
        }) {
            rule.onNodeWithText("简报").performScrollTo().performClick()
            rule.waitUntil(6_000) { rule.onAllNodesWithText("行程 · 今天").fetchSemanticsNodes().isNotEmpty() }
            rule.onNodeWithText("行程 · 今天").performClick()
            rule.waitUntil(6_000) { rule.onAllNodes(hasSetTextAction()).fetchSemanticsNodes().isNotEmpty() }
            rule.onNode(hasSetTextAction()).assertTextContains("明早出发")
            assertNull(attached)
            rule.onNodeWithText("引用摘录").performClick()
            assertEquals("明早出发", attached)
        }
    }

    @Test fun chooseFileThenPreviewAndEditBeforeAttaching() {
        val lookup = object : ReferenceLookup {
            override val kinds = ReferenceKind.entries
            override suspend fun search(kind: ReferenceKind, query: String, folder: String): List<ReferenceChoice> {
                if (query != "note" || kind != ReferenceKind.FILE) return emptyList()
                return if (folder.isEmpty()) listOf(ReferenceChoice("docs/", "docs"))
                else listOf(ReferenceChoice("docs/note.txt") { "private\npublic" })
            }
        }
        var attached: String? = null
        screen(content = {
            ReferenceSuggestions(ChatDraftSnapshot("看 @note", emptyList(), null), lookup) { _, doc ->
                attached = doc.text
            }
        }) {
            fun click(label: String) {
                rule.waitUntil(6_000) { rule.onAllNodesWithText(label).fetchSemanticsNodes().isNotEmpty() }
                rule.onNodeWithText(label).assertIsDisplayed().performClick()
            }
            click("docs/")
            click("docs/note.txt")
            rule.waitUntil(6_000) { rule.onAllNodes(hasSetTextAction()).fetchSemanticsNodes().isNotEmpty() }
            assertNull(attached)
            rule.onNode(hasSetTextAction()).performTextReplacement("public")
            System.getenv("THETA_UI_EVIDENCE")?.let { root ->
                File(root, "reference-preview.png").outputStream().use {
                    check(rule.onNode(isDialog()).captureToImage().asAndroidBitmap().compress(Bitmap.CompressFormat.PNG, 100, it))
                }
            }
            click("引用摘录")
            assertEquals("public", attached)
        }
    }
}
