package io.github.bytejuno.thetacore.memory

import android.app.Application
import android.graphics.Bitmap
import androidx.activity.ComponentActivity
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.unit.Density
import io.github.bytejuno.thetacore.agent.memory.MemoryStore
import io.github.bytejuno.thetacore.plugin.openTestStore
import io.github.bytejuno.thetacore.ui.theme.ThetaTheme
import io.github.bytejuno.thetacore.ui.theme.UiStyle
import io.github.bytejuno.thetacore.ui.theme.themePreferenceStore
import java.io.File
import java.nio.file.Files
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
class MemoryDocumentsTest {
    @get:Rule val rule = createEmptyComposeRule()
    private fun screen(dark: Boolean = false, scale: Float = 1f, style: UiStyle = UiStyle.HYPER,
        seed: (MemoryStore) -> Unit, check: (MemoryStore) -> Unit) {
        val controller = Robolectric.buildActivity(ComponentActivity::class.java).setup().visible()
        val db = openTestStore(Files.createTempDirectory("memory-docs").toFile())
        try {
            val activity = controller.get()
            runBlocking { themePreferenceStore(activity).setUiStyle(style) }
            seed(db.memories)
            activity.setContentView(ComposeView(activity).apply { setContent {
                CompositionLocalProvider(LocalDensity provides Density(1f, scale)) {
                    ThetaTheme(systemDark = dark) { MemoryContent(db.memories) {} }
                }
            } })
            rule.waitUntil(10000) { rule.onAllNodes(hasText("聊天记忆预览") and isEnabled()).fetchSemanticsNodes().isNotEmpty() }
            check(db.memories)
        } finally { controller.pause().stop().destroy(); db.close() }
    }
    private fun capture(name: String) {
        val root = System.getenv("THETA_UI_EVIDENCE") ?: return
        File(root, name).outputStream().use {
            check(rule.onRoot().captureToImage().asAndroidBitmap().compress(Bitmap.CompressFormat.PNG, 100, it))
        }
    }
    private fun text(value: String) = rule.onNodeWithText(value)
    private fun waitFor(value: String) = rule.waitUntil(10000) { rule.onAllNodesWithText(value).fetchSemanticsNodes().isNotEmpty() }
    private fun field(tag: String) = rule.onNode(hasSetTextAction() and (hasTestTag(tag) or hasAnyAncestor(hasTestTag(tag))))

    @Test fun hyperOversizedPasteCannotSavePreviousMemory() = checkOversizedEdit(UiStyle.HYPER)
    @Test fun materialOversizedPasteCannotSavePreviousMemory() = checkOversizedEdit(UiStyle.MATERIAL3)

    private fun checkOversizedEdit(style: UiStyle) = screen(style = style, seed = {
        it.save("原始内容", "原分类", pinned = true, sourceSessionId = "source")
    }) { store ->
        val before = store.search().single()
        text("原始内容").performScrollTo().performClick()
        val body = field(MemoryUiKeys.CONTENT)
        val category = field(MemoryUiKeys.CATEGORY)
        val exact = "🍵".repeat(MemoryStore.MAX_CONTENT_CHARS / 2)
        body.performTextReplacement(exact + "超")
        body.assertTextContains(exact + "超")
        text("2001 / 2000").assertExists()
        text("保存").assertIsNotEnabled()
        val label = "分".repeat(64)
        category.performScrollTo().performTextReplacement(label + "超")
        category.assertTextContains(label + "超")
        text("65 / 64").assertExists()
        body.performScrollTo().performTextReplacement(exact)
        text("保存").assertIsNotEnabled()
        assertEquals(before, store.search().single())
        category.performScrollTo().performTextReplacement(label)
        text("65 / 64").assertDoesNotExist()
        text("保存").performScrollTo().assertIsEnabled().performClick()
        waitFor("已保存")
        val after = store.search().single()
        assertEquals(before.id, after.id)
        assertEquals(before.sourceSessionId, after.sourceSessionId)
        assertTrue(after.pinned)
        assertEquals(exact, after.content)
        assertEquals(label, after.category)
    }

    @Test fun hyperLongSearchHidesStalePagesAndRecovers() = checkLongQuery(UiStyle.HYPER)
    @Test fun materialLongSearchHidesStalePagesAndRecovers() = checkLongQuery(UiStyle.MATERIAL3)

    private fun checkLongQuery(style: UiStyle) = screen(style = style, seed = { store ->
        repeat(21) { store.save("查找记录 $it") }
        store.save("唯一结果", pinned = true)
    }) { store ->
        val search = field(MemoryUiKeys.SEARCH)
        val over = "x".repeat(199) + "🍵"
        search.performScrollTo().performTextReplacement(over)
        search.assertTextContains(over)
        text("201 / 200").assertExists()
        rule.onAllNodesWithTag(MemoryUiKeys.ENTRY).assertCountEquals(0)
        text("没有匹配的记忆").assertDoesNotExist()
        text("下一页").assertDoesNotExist()
        search.performTextReplacement("x".repeat(198) + "🍵")
        waitFor("没有匹配的记忆")
        text("201 / 200").assertDoesNotExist()
        search.performTextReplacement("查找记录")
        search.performTextReplacement("唯一结果")
        rule.waitUntil(10000) { rule.onAllNodesWithTag(MemoryUiKeys.ENTRY).fetchSemanticsNodes().size == 1 }
        rule.onNode(hasText("唯一结果") and !hasSetTextAction()).assertExists()
        search.performTextClearance()
        rule.waitUntil(10000) { rule.onAllNodesWithTag(MemoryUiKeys.ENTRY).fetchSemanticsNodes().size == 20 }
        assertTrue(store.search().all { it.accessCount == 0L })
    }

    @Test fun oversizedPreviewNeverUsesAPrefixOrShowsPinnedResults() = screen(seed = {
        it.save("始终优先的内容", pinned = true)
    }) { store ->
        text("聊天记忆预览").performScrollTo().performClick()
        waitFor("始终优先的内容")
        val query = field(MemoryUiKeys.PREVIEW_QUERY)
        val over = "a".repeat(199) + "🍵"
        query.performTextReplacement(over)
        query.assertTextContains(over)
        rule.mainClock.advanceTimeBy(500)
        text("201 / 200").assertExists()
        text("始终优先的内容").assertDoesNotExist()
        rule.onNodeWithTag(MemoryUiKeys.PREVIEW_RESULT).assertDoesNotExist()
        query.performTextReplacement("a".repeat(198) + "🍵")
        waitFor("始终优先的内容")
        text("201 / 200").assertDoesNotExist()
        assertEquals(0L, store.search().single().accessCount)
    }

    @Test fun emptyPreviewDoesNotShowUsageOrBudgetUntilThereIsContent() = screen(seed = {}) { store ->
        text("聊天记忆预览").performScrollTo().performClick()
        waitFor("当前没有会带入的记忆。")
        rule.onNodeWithTag(MemoryUiKeys.PREVIEW_RESULT).assertDoesNotExist()
        store.save("新偏好")
        waitFor("新偏好")
        rule.onNodeWithTag(MemoryUiKeys.PREVIEW_RESULT).assertExists()
        text("当前没有会带入的记忆。").assertDoesNotExist()
        assertEquals(0L, store.search().single().accessCount)
    }

    @Test fun queryPreviewUsesLocalSelectionAndNeverRecordsAccess() = screen(seed = { store ->
        store.saveBlock("preferences", "优先使用中文，先给结论。")
        store.save("每周五整理本周工作", "计划", pinned = true)
        store.save("Enjoys green tea", "饮食")
        store.save("Owns a bicycle", "交通")
    }) { store ->
        capture("memory-home.png")
        text("聊天记忆预览").performScrollTo().performClick()
        waitFor("Owns a bicycle")
        field(MemoryUiKeys.PREVIEW_QUERY).performTextInput("green tea")
        rule.waitUntil(10000) { rule.onAllNodesWithText("Owns a bicycle").fetchSemanticsNodes().isEmpty() &&
            rule.onAllNodesWithText("Enjoys green tea").fetchSemanticsNodes().isNotEmpty() }
        text("每周五整理本周工作").assertExists()
        text("优先使用中文，先给结论。").assertExists()
        capture("memory-preview.png")
        assertTrue(store.search().all { it.accessCount == 0L })
        store.setEnabled(false)
        waitFor("长期记忆已关闭，新聊天不会带入记忆。")
        text("Enjoys green tea").assertDoesNotExist()
        text("优先使用中文，先给结论。").assertDoesNotExist()
    }

    @Test fun previewExplainsBudgetCutsWithoutShowingOmittedContentOrRecordingAccess() = screen(seed = { store ->
        store.saveBlock("preferences", "\"".repeat(1000) + "原文结尾")
        store.save("keep " + "a".repeat(1700), pinned = true)
        store.save("未选正文" + "b".repeat(1700))
    }) { store ->
        val skipped = "受字数限制，另有 1 条候选记忆未带入。已保存的记忆不变。"
        val shortened = "受字数限制，只带入开头部分。原文未修改。"
        text("聊天记忆预览").performScrollTo().performClick()
        waitFor(skipped)
        text(shortened).assertExists()
        rule.onNodeWithText("原文结尾", substring = true).assertDoesNotExist()
        rule.onNodeWithText("未选正文", substring = true).assertDoesNotExist()
        field(MemoryUiKeys.PREVIEW_QUERY).performTextInput("keep")
        rule.waitUntil(10000) { rule.onAllNodesWithText(skipped).fetchSemanticsNodes().isEmpty() &&
            rule.onAllNodesWithText(shortened).fetchSemanticsNodes().isNotEmpty() }
        assertTrue(store.getBlock("preferences")!!.content.endsWith("原文结尾"))
        assertTrue(store.search().all { it.accessCount == 0L })
    }

    @Test fun disablingMemoryPausesExtractionAndRestoresThePriorChoice() = screen(seed = {}) { store ->
        text("智能维护").performScrollTo().performClick()
        val extraction = text("对话后自动提炼记忆")
        for (previous in listOf(true, false)) {
            if (!previous) {
                extraction.performScrollTo().performClick()
                rule.waitUntil(10000) { !store.autoExtractEnabled() }
            }
            rule.waitUntil(10000) { rule.onAllNodes(hasTestTag(MemoryUiKeys.ENABLED) and isEnabled()).fetchSemanticsNodes().isNotEmpty() }
            rule.onNodeWithTag(MemoryUiKeys.ENABLED).performScrollTo().performClick()
            waitFor("重新启用长期记忆后，恢复之前的自动提炼设置。")
            extraction.assertIsNotEnabled()
            assertEquals(previous, store.autoExtractEnabled())
            rule.onNodeWithTag(MemoryUiKeys.ENABLED).performScrollTo().performClick()
            rule.waitUntil(10000) { rule.onAllNodes(hasText("对话后自动提炼记忆") and isEnabled()).fetchSemanticsNodes().isNotEmpty() }
            assertTrue(store.enabled())
            assertEquals(previous, store.autoExtractEnabled())
        }
    }

    private fun openPreferencesHistory(draft: String? = null) {
        text("核心画像").performScrollTo().performClick()
        rule.onNodeWithTag(MemoryUiKeys.BLOCK_PREFIX + "preferences").performScrollTo().performClick()
        waitFor("版本历史")
        draft?.let { field(MemoryUiKeys.BLOCK_CONTENT).performTextReplacement(it) }
        text("版本历史").performScrollTo().performClick()
        waitFor("当前版本")
    }

    private fun restoreConfirmation() = rule.onNode(
        hasText("恢复此版本") and hasAnyAncestor(isDialog()) and hasClickAction())

    @Test fun historyPreservesTheUnsavedDraftAndRequiresAnExplicitChoiceBeforeRestoring() = screen(seed = {
        it.saveBlock("preferences", "旧偏好")
        it.saveBlock("preferences", "新偏好")
    }) { store ->
        openPreferencesHistory("未保存的偏好")
        text("第 1 版 · 3 字符").assertExists()
        text("旧偏好").assertExists()
        text("新偏好").assertExists()
        text("恢复此版本").performScrollTo().assertIsNotEnabled()
        capture("memory-history-draft.png")
        rule.onNodeWithContentDescription("返回").performClick()
        field(MemoryUiKeys.BLOCK_CONTENT).assertTextContains("未保存的偏好")
        assertEquals("新偏好", store.getBlock("preferences")?.content)
    }

    @Test fun restoreCanBeCancelledAndKeepsTheDisplacedVersionOnConfirmation() = screen(dark = true, seed = {
        it.saveBlock("preferences", "偏好旧内容")
        it.saveBlock("preferences", "偏好新内容")
    }) { store ->
        openPreferencesHistory()
        capture("memory-history-restore.png")
        text("恢复此版本").performScrollTo().performClick()
        text("取消").performClick()
        assertEquals("偏好新内容", store.getBlock("preferences")?.content)
        text("恢复此版本").performScrollTo().performClick()
        restoreConfirmation().performClick()
        waitFor("已恢复画像版本")
        text("当前版本").assertDoesNotExist()
        assertEquals("偏好旧内容", store.getBlock("preferences")?.content)
        assertEquals("偏好新内容", store.blockHistory("preferences").first().content)
    }

    @Test fun restoreConfirmationCannotOverwriteAnInterveningEdit() = screen(style = UiStyle.MATERIAL3, seed = {
        it.saveBlock("preferences", "第一版")
        it.saveBlock("preferences", "第二版")
    }) { store ->
        openPreferencesHistory()
        text("恢复此版本").performScrollTo().performClick()
        restoreConfirmation().assertIsEnabled()
        store.saveBlock("preferences", "第三版")
        waitFor("画像或历史记录已更新，请取消后重新核对。")
        restoreConfirmation().assertIsNotEnabled()
        text("取消").performClick()
        text("第三版").assertExists()
        assertEquals("第三版", store.getBlock("preferences")?.content)
    }

    @Test fun swipeBackFromAnEditedDocumentKeepsTheDraftUntilDiscardIsConfirmed() = screen(seed = {
        it.saveBlock("preferences", "原来的偏好")
    }) { store ->
        text("核心画像").performScrollTo().performClick()
        rule.onNodeWithTag(MemoryUiKeys.BLOCK_PREFIX + "preferences").performScrollTo().performClick()
        val value = "本地编辑中的偏好"
        field(MemoryUiKeys.BLOCK_CONTENT).performTextReplacement(value)
        rule.onRoot().performTouchInput { swipeRight(startX = width * .15f, endX = width * .85f) }
        waitFor("继续编辑")
        text("继续编辑").performClick()
        field(MemoryUiKeys.BLOCK_CONTENT).assertTextContains(value)
        assertEquals("原来的偏好", store.getBlock("preferences")!!.content)
    }

    @Test fun draftSurvivesMarkdownPreviewBackAndConcurrentUpdate() = screen(dark = true, seed = {
        it.saveBlock("preferences", "原来的偏好")
    }) { store ->
        text("清空全部记忆").assertDoesNotExist()
        text("智能维护").performScrollTo().performClick()
        text("清空全部记忆").performScrollTo().assertIsEnabled()
        text("核心画像").performScrollTo().performClick()
        text("清空全部记忆").assertDoesNotExist()
        rule.onNodeWithTag(MemoryUiKeys.BLOCK_PREFIX + "preferences").performScrollTo().performClick()
        val value = "## 写作偏好\n\n- 使用中文\n- 先给结论，随后附上来源"
        field(MemoryUiKeys.BLOCK_CONTENT).performTextReplacement(value)
        text("预览").performClick()
        waitFor("写作偏好")
        text("使用中文").assertIsDisplayed()
        text("先给结论，随后附上来源").assertIsDisplayed()
        text(value).assertDoesNotExist()
        capture("memory-markdown.png")
        rule.onNodeWithContentDescription("返回").performClick()
        text("继续编辑").performClick()
        text("编辑").performClick()
        field(MemoryUiKeys.BLOCK_CONTENT).assertTextContains(value)
        store.saveBlock("preferences", "后台新增的偏好")
        waitFor("后台新增的偏好")
        capture("memory-conflict.png")
        text("使用最新版本").performScrollTo().performClick()
        text("继续编辑").performClick()
        field(MemoryUiKeys.BLOCK_CONTENT).assertTextContains(value)
        assertEquals("后台新增的偏好", store.getBlock("preferences")!!.content)
        text("用草稿替换").performScrollTo().performClick()
        waitFor("已保存")
        assertEquals(value, store.getBlock("preferences")!!.content)
    }

    @Test fun manyCategoriesUseASearchableDirectoryAndReturningKeepsTheFilter() = screen(seed = { store ->
        repeat(30) { store.save("记录 $it", "项目组 $it") }
    }) {
        text("全部分类").performScrollTo().performClick()
        rule.onAllNodes(hasSetTextAction()).onLast().performTextInput("项目组 23")
        rule.onAllNodesWithText("项目组 23").onLast().performClick()
        waitFor("记录 23")
        rule.waitUntil(10000) { rule.onAllNodesWithTag(MemoryUiKeys.ENTRY).fetchSemanticsNodes().size == 1 }
        text("记录 23").performScrollTo().performClick()
        rule.onNodeWithContentDescription("返回").performClick()
        text("记录 23").assertExists()
        rule.onAllNodesWithText("项目组 23").onFirst().performScrollTo().performClick()
        text("全部分类").performClick()
        rule.waitUntil(10000) { rule.onAllNodesWithTag(MemoryUiKeys.ENTRY).fetchSemanticsNodes().size == 20 }
    }

    @Test @Config(qualifiers = "zh-w320dp-h640dp-mdpi")
    fun largeTextMaterialPreservesOverLimitPasteUntilShortened() = screen(dark = true, scale = 1.6f,
        style = UiStyle.MATERIAL3, seed = {}) { store ->
        text("核心画像").performScrollTo().performClick()
        rule.onNodeWithTag(MemoryUiKeys.BLOCK_PREFIX + "user_profile").performScrollTo().performClick()
        val long = "字".repeat(1201)
        field(MemoryUiKeys.BLOCK_CONTENT).performTextReplacement(long)
        field(MemoryUiKeys.BLOCK_CONTENT).assertTextContains(long)
        text("保存").performScrollTo().assertIsNotEnabled()
        field(MemoryUiKeys.BLOCK_CONTENT).performScrollTo().performTextReplacement("已精简")
        text("保存").performScrollTo().performClick()
        waitFor("已保存")
        assertEquals("已精简", store.getBlock("user_profile")!!.content)
    }
}
