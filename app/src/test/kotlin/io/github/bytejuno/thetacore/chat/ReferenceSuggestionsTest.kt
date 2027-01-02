package io.github.bytejuno.thetacore.chat

import android.app.Application
import android.graphics.Bitmap
import androidx.compose.ui.graphics.asAndroidBitmap
import io.github.bytejuno.thetacore.modalCaptureTarget
import io.github.bytejuno.thetacore.workspace.WorkspaceBrowser
import io.github.bytejuno.thetacore.mcp.McpReferenceServer
import io.github.bytejuno.thetacore.mcp.McpReferenceTool
import java.io.File
import androidx.activity.ComponentActivity
import androidx.compose.runtime.*
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createEmptyComposeRule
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
    // Queue reference IO completions on the test UI dispatcher before querying the dialog.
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

    @get:Rule val files = org.junit.rules.TemporaryFolder()

    private fun waitFor(label: String) {
        rule.waitUntil(6_000) { rule.onAllNodesWithText(label).fetchSemanticsNodes().isNotEmpty() }
        rule.onNodeWithText(label).assertIsDisplayed()
    }

    private fun localFiles() = object : ReferenceLookup {
        val browser = WorkspaceBrowser(files.root)
        override val kinds = ReferenceKind.entries
        override suspend fun search(kind: ReferenceKind, query: String, folder: String) =
            if (kind == ReferenceKind.FILE) browser.fileReferences(folder, query)
            else listOf(ReferenceChoice("chat:$folder:$query"))
    }

    private val docsServer = McpReferenceServer("docs", "项目资料", "v1", listOf(
        McpReferenceTool("find_guide", 1L, "按关键词查找使用指南"),
        McpReferenceTool("read_page", 2L, "读取指定页面的正文")))

    private fun directory(servers: () -> List<McpReferenceServer>) = object : ReferenceLookup {
        override val kinds = listOf(ReferenceKind.FILE, ReferenceKind.MCP)
        override suspend fun search(kind: ReferenceKind, query: String, folder: String) =
            if (kind == ReferenceKind.MCP) mcpReferences(query) { servers() } else emptyList()
    }

    @Test fun mcpDrillDownAndBackOnlyAttachTheConfirmedText() {
        val source = directory { listOf(docsServer) }
        var attached: Pair<String, String>? = null
        val draft = "帮我参考 @MCP:项目"
        screen(content = {
            androidx.compose.material3.Surface {
                ReferenceSuggestions(ChatDraftSnapshot(draft, emptyList(), null), source) { raw, doc ->
                    attached = raw.expected to doc.text
                }
            }
        }) {
            waitFor("项目资料")
            rule.onNodeWithText("工具（2）").performClick()
            waitFor("find_guide")
            waitFor("读取指定页面的正文")
            System.getenv("THETA_UI_EVIDENCE")?.let { root ->
                File(root, "reference-mcp.png").outputStream().use {
                    check(rule.onRoot().captureToImage().asAndroidBitmap().compress(Bitmap.CompressFormat.PNG, 100, it))
                }
            }
            rule.onNodeWithText("全部服务", substring = true).performClick()
            waitFor("项目资料")
            rule.onNodeWithText("工具（2）").performClick()
            rule.onNodeWithText("find_guide").performClick()
            rule.waitUntil(6_000) { rule.onAllNodes(hasSetTextAction()).fetchSemanticsNodes().isNotEmpty() }
            rule.onNode(hasSetTextAction()).assertTextContains("Key: mcp/docs/find_guide", substring = true)
            rule.onNodeWithText("添加引用不会调用工具或授予权限。").assertIsDisplayed()
            rule.onNode(hasSetTextAction()).performTextReplacement("仅引用 find_guide")
            assertNull(attached)
            rule.onNodeWithText("引用摘录").performClick()
            rule.waitUntil(6_000) { attached != null }
            assertEquals(draft to "仅引用 find_guide", attached)
        }
    }

    @Test fun identicalMcpMentionsDoNotShareAnExpandedDirectoryOrPreview() {
        val source = directory { listOf(docsServer) }
        val text = "对比 @mcp:项目 和 @mcp:项目"
        var cursor by mutableIntStateOf(text.indexOf(" 和"))
        var remaining: String? = null
        screen(content = {
            ReferenceSuggestions(ChatDraftSnapshot(text, emptyList(), null), source,
                token = referenceToken(text, cursor)) { selection, _ -> remaining = selection.removeFrom(text) }
        }) {
            waitFor("项目资料")
            rule.onNodeWithText("工具（2）").performClick()
            waitFor("find_guide")
            rule.onNodeWithText("find_guide").performClick()
            rule.waitUntil(6_000) { rule.onAllNodes(hasSetTextAction()).fetchSemanticsNodes().isNotEmpty() }
            rule.onNode(hasSetTextAction()).performTextReplacement("不应被带入后一个引用")
            rule.runOnIdle { cursor = text.length }
            waitFor("项目资料")
            rule.onNode(hasSetTextAction()).assertDoesNotExist()
            rule.onNodeWithText("find_guide").assertDoesNotExist()
            assertNull(remaining)
            rule.onNodeWithText("项目资料").performClick()
            rule.waitUntil(6_000) { rule.onAllNodes(hasSetTextAction()).fetchSemanticsNodes().isNotEmpty() }
            rule.onNode(hasSetTextAction()).assertTextContains("MCP server: 项目资料", substring = true)
            rule.onNodeWithText("引用摘录").performClick()
            rule.waitUntil(6_000) { remaining != null }
            assertEquals("对比 @mcp:项目 和 ", remaining)
        }
    }

    @Test fun disabledAfterPreviewCannotBeAttachedFromCompactPicker() {
        val enabled = java.util.concurrent.atomic.AtomicBoolean(true)
        val source = directory { if (enabled.get()) listOf(docsServer) else emptyList() }
        screen(style = UiStyle.MATERIAL3, content = {
            ReferenceSuggestions(ChatDraftSnapshot("@read", emptyList(), null), source, compact = true) { _, _ -> fail() }
        }) {
            rule.onNodeWithText("MCP").performClick()
            waitFor("项目资料")
            rule.onNodeWithText("工具（1）").performClick()
            waitFor("read_page")
            rule.onNodeWithText("find_guide").assertDoesNotExist()
            rule.onNodeWithText("read_page").performClick()
            rule.waitUntil(6_000) { rule.onAllNodes(hasSetTextAction()).fetchSemanticsNodes().isNotEmpty() }
            enabled.set(false)
            rule.onNodeWithText("引用摘录").performClick()
            waitFor("服务或工具已变更或不可用，请重新选择。")
            rule.onNodeWithText("引用摘录").assertIsNotEnabled()
            rule.onNodeWithContentDescription("取消").performClick()
            waitFor("暂无匹配项，请更换关键词或来源。")
            rule.onNodeWithText("read_page").assertDoesNotExist()
        }
    }

    @Test fun mcpPreviewIsDiscardedWhenSessionChangesDuringConfirmation() {
        val started = kotlinx.coroutines.CompletableDeferred<Unit>()
        val release = kotlinx.coroutines.CompletableDeferred<Unit>()
        val checks = java.util.concurrent.atomic.AtomicInteger()
        val first = object : ReferenceLookup {
            override val kinds = listOf(ReferenceKind.MCP)
            override suspend fun search(kind: ReferenceKind, query: String, folder: String) =
                mcpReferences(query) {
                    if (checks.incrementAndGet() == 3) {
                        started.complete(Unit)
                        release.await()
                    }
                    listOf(docsServer)
                }
        }
        val source = mutableStateOf<ReferenceLookup>(first)
        var attached = false
        screen(content = {
            ReferenceSuggestions(ChatDraftSnapshot("@mcp:", emptyList(), null), source.value) { _, _ -> attached = true }
        }) {
            waitFor("项目资料")
            rule.onNodeWithText("项目资料").performClick()
            rule.waitUntil(6_000) { rule.onAllNodes(hasSetTextAction()).fetchSemanticsNodes().isNotEmpty() }
            rule.onNodeWithText("引用摘录").performClick()
            rule.waitUntil(6_000) { started.isCompleted }
            rule.runOnIdle { source.value = directory { emptyList() } }
            waitFor("暂无匹配项，请更换关键词或来源。")
            release.complete(Unit)
            rule.waitForIdle()
            rule.onNode(hasSetTextAction()).assertDoesNotExist()
            assertFalse(attached)
        }
    }

    @Test fun typedPathCanJumpToAncestorsWithoutChangingTheDraftOrOtherTabs() {
        val deep = files.newFolder("文档", "手册", "入门")
        deep.resolve("示例.md").writeText("可选摘录")
        val longTitle = "示例-项目开发文档-配置与部署说明-本机调试与跨平台验收"
        deep.resolve("$longTitle-第一版.md").writeText("第一版")
        deep.resolve("$longTitle-第二版.md").writeText("第二版")
        deep.resolve("无关.md").writeText("无关")
        files.newFile("根文件.txt")
        files.root.resolve("文档/目录.md").writeText("目录")
        val lookup = localFiles()
        val draft = "参考 @文档/手册/入门/示"
        screen(content = {
            androidx.compose.material3.Surface {
                ReferenceSuggestions(ChatDraftSnapshot(draft, emptyList(), null), lookup) { _, _ -> fail() }
            }
        }) {
            waitFor("文档/手册/入门/示例.md")
            rule.onNodeWithText("文档/手册/入门/$longTitle-第一版.md").assertIsDisplayed()
            rule.onNodeWithText("文档/手册/入门/$longTitle-第二版.md").assertIsDisplayed()
            rule.onNodeWithText("文档/手册/入门/无关.md").assertDoesNotExist()
            System.getenv("THETA_UI_EVIDENCE")?.let { root ->
                File(root, "reference-path.png").outputStream().use {
                    check(rule.onRoot().captureToImage().asAndroidBitmap().compress(Bitmap.CompressFormat.PNG, 100, it))
                }
            }
            rule.onNodeWithText("会话").performClick()
            waitFor("chat::文档/手册/入门/示")
            rule.onNodeWithText("文件").performClick()
            waitFor("文档/手册/入门/示例.md")
            rule.onNodeWithText("文档").performClick()
            waitFor("文档/目录.md")
            rule.onNodeWithText("↑ 根目录").performClick()
            waitFor("根文件.txt")
        }
    }

    @Test fun matchedFolderShowsChildrenAndChangingTypedParentRetiresTheOldPreview() {
        files.newFolder("Product Notes").resolve("指南.md").writeText("旧项目")
        files.newFolder("docs").resolve("guide.md").writeText("新文件")
        val lookup = localFiles()
        val input = mutableStateOf("@prod")
        var attached: Pair<String, String>? = null
        screen(content = {
            ReferenceSuggestions(ChatDraftSnapshot(input.value, emptyList(), null), lookup, compact = true) { draft, doc ->
                attached = draft.expected to doc.text
            }
        }) {
            waitFor("Product Notes/")
            rule.onNodeWithText("Product Notes/").performClick()
            waitFor("Product Notes/指南.md")
            rule.onNodeWithText("Product Notes/指南.md").performClick()
            rule.waitUntil(6_000) { rule.onAllNodes(hasSetTextAction()).fetchSemanticsNodes().isNotEmpty() }
            rule.onNode(hasSetTextAction()).assertTextContains("旧项目")
            rule.runOnIdle { input.value = "@docs/" }
            waitFor("docs/guide.md")
            rule.onNodeWithText("旧项目").assertDoesNotExist()
            assertNull(attached)
            rule.onNodeWithText("docs/guide.md").performClick()
            rule.waitUntil(6_000) { rule.onAllNodes(hasSetTextAction()).fetchSemanticsNodes().isNotEmpty() }
            rule.onNodeWithText("引用摘录").performClick()
            assertEquals("@docs/" to "新文件", attached)
        }
    }

    @Test fun switchingBetweenIdenticalMentionsRetiresTheEditedPreview() {
        files.newFile("报告.md").writeText("原始摘录")
        val lookup = localFiles()
        val text = "@报告 和 @报告"
        var cursor by mutableIntStateOf(3)
        var attachment: Pair<String?, String>? = null
        screen(content = {
            ReferenceSuggestions(ChatDraftSnapshot(text, emptyList(), null), lookup, token = referenceToken(text, cursor)) { selection, doc ->
                attachment = selection.removeFrom(text) to doc.text
            }
        }) {
            fun preview() {
                waitFor("报告.md")
                rule.onNodeWithText("报告.md").performClick()
                rule.waitUntil(6_000) { rule.onAllNodes(hasSetTextAction()).fetchSemanticsNodes().isNotEmpty() }
                rule.onNode(hasSetTextAction()).assertTextContains("原始摘录")
            }
            preview()
            rule.onNode(hasSetTextAction()).performTextReplacement("旧预览")
            rule.runOnIdle { cursor = text.length }
            rule.onNodeWithText("旧预览").assertDoesNotExist()
            assertNull(attachment)
            preview()
            rule.onNodeWithText("引用摘录").performClick()
            assertEquals("@报告 和 " to "原始摘录", attachment)
        }
    }

    @Test fun invalidPathsDoNotListFilesAndCanBeCorrected() {
        val calls = java.util.concurrent.atomic.AtomicInteger()
        val lookup = object : ReferenceLookup {
            override val kinds = listOf(ReferenceKind.FILE)
            override suspend fun search(kind: ReferenceKind, query: String, folder: String): List<ReferenceChoice> {
                calls.incrementAndGet()
                return listOf(ReferenceChoice("$folder/$query"))
            }
        }
        val input = mutableStateOf("@docs/../other")
        screen(content = {
            ReferenceSuggestions(ChatDraftSnapshot(input.value, emptyList(), null), lookup) { _, _ -> fail() }
        }) {
            rule.mainClock.advanceTimeBy(600)
            waitFor("请使用相对路径，例如 docs/指南。")
            assertEquals(0, calls.get())
            rule.runOnIdle { input.value = "@docs/other" }
            waitFor("docs/other")
            assertEquals(1, calls.get())
        }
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

    @Test fun oversizedPasteStaysEditableAndOnlyTheCorrectionCanBeAttached() {
        files.newFile("note.txt").writeText("旧内容")
        val lookup = localFiles()
        var attached: String? = null
        screen(content = {
            ReferenceSuggestions(ChatDraftSnapshot("@note", emptyList(), null), lookup) { _, doc -> attached = doc.text }
        }) {
            waitFor("note.txt")
            rule.onNodeWithText("note.txt").performClick()
            rule.waitUntil(6_000) { rule.onAllNodes(hasSetTextAction()).fetchSemanticsNodes().isNotEmpty() }
            val field = rule.onNode(hasSetTextAction())
            val attach = rule.onNodeWithText("引用摘录")
            val warning = rule.onNodeWithText("摘录过长，请缩短至 64000 个字符以内再引用。")
            attach.assertIsEnabled()
            val pasted = "word ".repeat(12_800) + "尾"
            field.performTextReplacement(pasted)
            field.assertTextContains(pasted)
            warning.assertIsDisplayed()
            attach.assertIsNotEnabled()
            field.performTextReplacement(" ")
            warning.assertDoesNotExist()
            attach.assertIsNotEnabled()
            assertNull(attached)
            field.performTextReplacement("修改后的正文")
            attach.assertIsEnabled().performClick()
            assertEquals("修改后的正文", attached)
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
                    check(rule.modalCaptureTarget().captureToImage().asAndroidBitmap().compress(Bitmap.CompressFormat.PNG, 100, it))
                }
            }
            click("引用摘录")
            assertEquals("public", attached)
        }
    }
}
