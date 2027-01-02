package io.github.bytejuno.thetacore.chat

import android.app.Application
import android.graphics.Bitmap
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.compose.runtime.*
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.unit.Density
import io.github.bytejuno.thetacore.agent.ledger.SessionGroup
import io.github.bytejuno.thetacore.modalCaptureTarget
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
class SessionProjectTest {
    @get:Rule val rule = createEmptyComposeRule()
    private var group by mutableStateOf(SessionGroup("one", "城市漫步计划", 0, 1, "路线以步行为主，标注沿途的公共交通和休息点。"))
    private val saves = mutableListOf<Triple<String, String, String>>()
    private var accept = true
    private var compact by mutableStateOf(false)
    private fun show(style: UiStyle, scale: Float, editor: Boolean = true, body: () -> Unit) {
        val controller = Robolectric.buildActivity(ComponentActivity::class.java).setup().visible()
        try {
            val activity = controller.get()
            runBlocking { themePreferenceStore(activity).setUiStyle(style) }
            activity.setContentView(ComposeView(activity).apply { setContent {
                CompositionLocalProvider(LocalDensity provides Density(1f, scale)) {
                    ThetaTheme(systemDark = style == UiStyle.HYPER) {
                        androidx.compose.material3.Surface(color = LocalThetaThemeTokens.current.canvas) {
                            Column(Modifier.fillMaxWidth().padding(16.dp), horizontalAlignment = Alignment.CenterHorizontally,
                                verticalArrangement = Arrangement.spacedBy(16.dp)) {
                                ProjectWelcome(group, compact, files = {}, terminal = {}) { before, after, directory ->
                                    saves.add(Triple(before.id, before.instructions, after))
                                    if (accept) group = before.copy(instructions = after, workingDirectory = directory)
                                    if (!accept) group = group.copy(instructions = "其他窗口的版本")
                                    accept
                                }
                            }
                        }
                    }
                }
            } })
            if (editor) {
                rule.onNodeWithText(group.name).performClick()
                rule.waitUntil(10000) { rule.onAllNodes(hasSetTextAction()).fetchSemanticsNodes().isNotEmpty() }
            }
            rule.mainClock.advanceTimeBy(850)
            rule.waitForIdle()
            body()
        } finally { controller.pause().stop().destroy() }
    }
    private fun text(value: String) = rule.onNodeWithText(value)
    private fun capture(name: String, dialog: Boolean = true) {
        val dir = System.getenv("THETA_UI_EVIDENCE") ?: return
        File(dir, name).outputStream().use {
            val target = if (dialog) rule.modalCaptureTarget() else rule.onRoot()
            check(target.captureToImage().asAndroidBitmap().compress(Bitmap.CompressFormat.PNG, 100, it))
        }
    }
    private fun waitForText(label: String) {
        rule.waitUntil(10000) { rule.onAllNodesWithText(label).fetchSemanticsNodes().isNotEmpty() }
        rule.mainClock.advanceTimeBy(850)
        rule.waitForIdle()
    }

    @Test fun blankProjectShowsOnlyItsNameAndNoClearActionUntilEdited() {
        group = group.copy(instructions = "")
        show(UiStyle.HYPER, 1f, editor = false) {
            text("为这组会话添加目标或偏好").assertDoesNotExist()
            text(group.name).assertHasClickAction().performClick()
            waitForText("保存")
            text("清空").assertDoesNotExist()
            rule.onNode(hasSetTextAction()).performTextReplacement("只在这个项目使用")
            text("清空").performClick()
            text("清空").assertDoesNotExist()
            text("保存").assertIsNotEnabled()
            assertTrue(saves.isEmpty())
        }
    }

    @Test fun replacementProjectCannotInheritAnOpenDraftWithTheSameId() = show(UiStyle.MATERIAL3, 1f) {
        rule.onNode(hasSetTextAction()).performTextReplacement("仅限原项目")
        rule.runOnIdle { group = group.copy(createdAt = group.createdAt + 1, instructions = "新项目说明") }
        rule.waitUntil(5000) { rule.onAllNodes(hasSetTextAction()).fetchSemanticsNodes().isEmpty() }
        text(group.name).performClick()
        waitForText("保存")
        rule.onNode(hasSetTextAction()).assertTextContains("新项目说明")
        text("保存").assertIsNotEnabled()
        assertTrue(saves.isEmpty())
    }

    @Test fun projectWelcomeShowsBothFilesAndOnlyLoadsCurrentTextOnTap() {
        val root = java.nio.file.Files.createTempDirectory("trip").toFile().canonicalFile
        try {
            val project = root.resolve("滨江步道").apply { mkdir() }
            val guide = project.resolve("AGENTS.md").apply { writeText("旧说明") }
            project.resolve("CLAUDE.md").writeText("另一份说明")
            group = group.copy(workingDirectory = project.path)
            val original = group.instructions
            val shortcut = "预览 AGENTS.md 和 CLAUDE.md"
            show(UiStyle.HYPER, 1f, editor = false) {
                waitForText(shortcut)
                text("旧说明").assertDoesNotExist()
                text(project.name).assertIsDisplayed()
                text(project.path).assertDoesNotExist()
                capture("project-home.png", dialog = false)
                guide.writeText("改用最新路线。")
                text(shortcut).performClick()
                waitForText("改用最新路线。")
                text("旧说明").assertDoesNotExist()
                text("改用最新路线。").performClick()
                capture("project-home-preview.png")
                text("追加到说明").performClick()
                waitForText("从文件导入说明")
                assertTrue(saves.isEmpty())
                assertEquals(original, group.instructions)
                text("保存").performClick()
                rule.waitForIdle()
                assertEquals(original + "\n\n改用最新路线。", saves.single().third)
            }
        } finally { root.deleteRecursively() }
    }

    @Test @Config(qualifiers = "en-w320dp-h640dp-mdpi")
    fun projectSwitchesDropOldHintsAndEditsAndCompactModeLeavesSpaceForChat() {
        val root = java.nio.file.Files.createTempDirectory("trips").toFile().canonicalFile
        try {
            val other = root.resolve("Other").apply { mkdir() }
            root.resolve("AGENTS.md").writeText("Initial plans")
            root.resolve("CLAUDE.md").writeText("Backup plans")
            other.resolve("CLAUDE.md").writeText("Other plans")
            group = group.copy(name = "Day trip", instructions = "Walk downtown.", workingDirectory = root.path)
            show(UiStyle.MATERIAL3, 1.45f, editor = false) {
                val both = "Preview AGENTS.md and CLAUDE.md"
                waitForText(both)
                text(both).assertIsDisplayed()
                capture("project-home-pair-large.png", dialog = false)
                rule.runOnIdle { compact = true }
                text(both).assertDoesNotExist()
                rule.runOnIdle { compact = false }
                waitForText(both)
                text(both).performClick()
                waitForText("Initial plans")
                rule.runOnIdle { group = group.copy(id = "two", workingDirectory = other.path) }
                waitForText("Preview CLAUDE.md")
                text("Initial plans").assertDoesNotExist()
                text(both).assertDoesNotExist()
                capture("project-home-large.png", dialog = false)
                text("Preview CLAUDE.md").performClick()
                waitForText("Other plans")
                rule.runOnIdle { group = group.copy(instructions = "Changed elsewhere") }
                rule.waitForIdle()
                text("Other plans").assertDoesNotExist()
                rule.onNode(hasSetTextAction()).assertTextContains("Walk downtown.")
                assertTrue(saves.isEmpty())
            }
        } finally { root.deleteRecursively() }
    }

    private fun openGuides() {
        // The editor button and the next sheet title share a label. Target the action even
        // while the IME and the scroll container are still settling after a text edit.
        val button = hasText("从文件导入说明") and hasClickAction()
        rule.waitUntil(10000) { rule.onAllNodes(button).fetchSemanticsNodes().size == 1 }
        rule.onNode(button).performScrollTo().assertIsDisplayed().assertIsEnabled()
            .performSemanticsAction(SemanticsActions.OnClick)
        rule.waitUntil(10000) { rule.onAllNodes(button).fetchSemanticsNodes().isEmpty() }
    }

    @Test fun importsOnlySelectedParagraphsAndNeverSavesUntilTheEditorIsConfirmed() {
        val root = java.nio.file.Files.createTempDirectory("project-guides").toFile().canonicalFile
        try {
            group = group.copy(workingDirectory = root.path)
            File(root, "AGENTS.md").writeText("标注海拔。\n\n距离以公里为单位。\n\n补充雨天路线。\n\n步行\n\n公交\n\n驾车")
            File(root, "CLAUDE.md").writeText("建议休息点。\n\n标注海拔。")
            show(UiStyle.HYPER, 1f) {
                val edit = rule.onNode(hasSetTextAction())
                edit.performTextReplacement("骑行优先。")
                openGuides()
                waitForText("AGENTS.md")
                text("追加到说明").assertIsNotEnabled()
                text("已选 0 段").assertDoesNotExist()
                text("清空").assertDoesNotExist()
                text("AGENTS.md").assertHasClickAction()
                val switcher = text("CLAUDE.md").getUnclippedBoundsInRoot().top
                text("标注海拔。").performClick()
                edit.performTextReplacement("雨天")
                text("标注海拔。").assertDoesNotExist()
                assertEquals(switcher, text("CLAUDE.md").getUnclippedBoundsInRoot().top)
                text("补充雨天路线。").performClick()
                text("CLAUDE.md").performClick()
                assertEquals(switcher, text("CLAUDE.md").getUnclippedBoundsInRoot().top)
                text("标注海拔。").assertIsOn()
                text("建议休息点。").performClick()
                text("已选 3 段").assertExists()
                capture("guide-choices.png")
                File(root, "CLAUDE.md").writeText("没有预览的内容")
                text("追加到说明").performClick()
                val expected = "骑行优先。\n\n标注海拔。\n\n补充雨天路线。\n\n建议休息点。"
                // The picker shares the editor window. Wait for the editor content to return.
                waitForText("从文件导入说明")
                edit.assertTextContains(expected)
                assertTrue(saves.isEmpty())
                capture("guide-editor.png")
                repeat(3) {
                    openGuides()
                    waitForText("AGENTS.md")
                    text("标注海拔。").assertIsNotEnabled()
                    rule.onNodeWithContentDescription("返回").performClick()
                    waitForText("从文件导入说明")
                    edit.assertTextContains(expected)
                    assertTrue(saves.isEmpty())
                }
                text("保存").performClick()
                rule.waitForIdle()
                assertEquals(expected, saves.single().third)
            }
        } finally { root.deleteRecursively() }
    }

    @Test fun retryMissingGuideAndRefuseOverLimitWithoutChangingTheDraft() {
        val root = java.nio.file.Files.createTempDirectory("guide-retry").toFile().canonicalFile
        try {
            group = group.copy(workingDirectory = root.path, instructions = "🌲".repeat(3996))
            show(UiStyle.MATERIAL3, 1.2f) {
                text("从文件导入说明").performScrollTo().performClick()
                waitForText("重新读取")
                File(root, "CLAUDE.md").writeText("包含山路\n\n步行")
                text("重新读取").performClick()
                waitForText("CLAUDE.md")
                text("CLAUDE.md").assertHasNoClickAction()
                text("已选 0 段").assertDoesNotExist()
                text("包含山路").performClick()
                text("追加到说明").assertIsNotEnabled()
                text("超出 2 字，请减少所选段落。").assertExists()
                text("清空").performClick()
                text("清空").assertDoesNotExist()
                text("追加到说明").assertIsNotEnabled()
                text("步行").performClick()
                text("追加到说明").assertIsEnabled().performClick()
                rule.onNode(hasSetTextAction()).assertTextContains(group.instructions + "\n\n步行")
                assertTrue(saves.isEmpty())
            }
        } finally { root.deleteRecursively() }
    }

    @Test fun folderPickerKeepsDraftAndCanRestoreDefaultAfterAFolderDisappears() {
        val root = java.nio.file.Files.createTempDirectory("project-picker").toFile().canonicalFile
        try {
            val entries = List(8) { index -> File(root, "步道$index").apply { mkdir() } }
            group = group.copy(workingDirectory = root.path)
            show(UiStyle.HYPER, 1f) {
                val edit = rule.onNode(hasSetTextAction())
                edit.performTextReplacement("每段路线标注海拔。")
                text("工作目录").performScrollTo().performClick()
                rule.waitUntil(10000) { rule.onAllNodesWithText("步道0").fetchSemanticsNodes().isNotEmpty() }
                rule.mainClock.advanceTimeBy(850)
                edit.performTextReplacement("步道7")
                text("步道0").assertDoesNotExist()
                rule.onNode(hasText("步道7") and !hasSetTextAction()).performClick()
                rule.waitUntil(10000) { rule.onAllNodesWithText("这里没有子文件夹").fetchSemanticsNodes().isNotEmpty() }
                text("使用此文件夹").performClick()
                edit.assertTextContains("每段路线标注海拔。")
                text("保存").performClick()
                rule.waitForIdle()
                assertEquals(entries.last().path, group.workingDirectory)
                assertTrue(entries.last().delete())
                text(group.name).performClick()
                text("工作目录").performScrollTo().performClick()
                rule.waitUntil(10000) { rule.onAllNodesWithText("文件夹不可用，请重新选择。").fetchSemanticsNodes().isNotEmpty() }
                text("使用此文件夹").assertIsNotEnabled()
                text("恢复默认").performClick()
                text("保存").performClick()
                rule.waitForIdle()
                assertEquals("", group.workingDirectory)
                assertEquals("每段路线标注海拔。", group.instructions)
            }
        } finally { root.deleteRecursively() }
    }

    @Test fun conflictKeepsEditsAndReloadIsExplicit() = show(UiStyle.HYPER, 1f) {
        val initial = group.instructions
        text("保存").assertIsNotEnabled()
        capture("project-editor.png")
        accept = false
        val edit = rule.onNode(hasSetTextAction())
        edit.performTextReplacement("改用公交出行")
        text("保存").performClick()
        rule.waitForIdle()
        edit.assertTextContains("改用公交出行")
        text("保存").assertIsNotEnabled()
        assertEquals(Triple("one", initial, "改用公交出行"), saves.single())
        capture("project-conflict.png")
        text("载入已保存的版本").performScrollTo().performClick()
        text("核对已保存的设置").assertIsDisplayed()
        text("继续编辑").performClick()
        edit.assertTextContains("改用公交出行")
        text("保存").assertIsNotEnabled()
        assertEquals(1, saves.size)
        text("载入已保存的版本").performScrollTo().performClick()
        text("放弃修改并载入").performClick()
        edit.assertTextContains("其他窗口的版本")
        accept = true
        text("清空").performClick()
        text("保存").performClick()
        rule.waitForIdle()
        assertEquals(Triple("one", "其他窗口的版本", ""), saves.last())
    }
    @Test fun anotherExternalChangeInvalidatesReloadConfirmation() = show(UiStyle.MATERIAL3, 1f) {
        val edit = rule.onNode(hasSetTextAction())
        edit.performTextReplacement("本地修改")
        rule.runOnIdle { group = group.copy(instructions = "外部修改", workingDirectory = "/saved/a") }
        text("载入已保存的版本").performScrollTo().performClick()
        text("/saved/a").assertExists()
        rule.runOnIdle { group = group.copy(instructions = "", workingDirectory = "/saved/b") }
        text("放弃修改并载入").assertDoesNotExist()
        edit.assertTextContains("本地修改")
        text("载入已保存的版本").performScrollTo().performClick()
        text("/saved/b").assertExists()
        text("暂无项目指令").assertExists()
        text("放弃修改并载入").performClick()
        text("保存").assertIsNotEnabled()
        assertTrue(saves.isEmpty())
    }

    @Test fun largeTextKeepsSaveVisibleAndCountsUnicodeCharacters() = show(UiStyle.MATERIAL3, 1.4f) {
        val edit = rule.onNode(hasSetTextAction())
        text("清空").performClick()
        edit.performTextReplacement("🌲".repeat(4001))
        text("保存").assertIsDisplayed().assertIsNotEnabled()
        edit.performTextReplacement("🌲".repeat(4000))
        text("保存").assertIsDisplayed().assertIsEnabled()
        edit.performTextReplacement("  每段路线标注距离和坡度。  ")
        capture("project-large.png")
        text("保存").performClick()
        rule.waitForIdle()
        assertEquals("每段路线标注距离和坡度。", saves.single().third)
    }
}
