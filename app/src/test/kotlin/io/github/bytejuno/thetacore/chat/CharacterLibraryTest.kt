package io.github.bytejuno.thetacore.chat

import android.app.Application
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import androidx.activity.ComponentActivity
import androidx.compose.runtime.*
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.unit.Density
import io.github.bytejuno.thetacore.agent.ledger.*
import io.github.bytejuno.thetacore.modalCaptureTarget
import io.github.bytejuno.thetacore.ui.theme.*
import java.io.ByteArrayOutputStream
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
class CharacterLibraryTest {
    @get:Rule val rule = createEmptyComposeRule()
    private val first = CharacterCard("云岚", "沿着江岸寻找小城的故事", greeting = "{{user}}，今天想去哪里？",
        alternatives = listOf("{{user}}，要一起去码头吗？"), tags = listOf("向导", "旅行"), author = "River")
    private val cards = listOf(first, CharacterCard("青禾", tags = listOf("手作", "园艺")),
        CharacterCard("小满", tags = listOf("美食", "日常")), CharacterCard("乔木", tags = listOf("摄影", "旅行")),
        CharacterCard("知远", tags = listOf("星空")), CharacterCard("亦安", tags = listOf("音乐")))
        .mapIndexed { index, card -> LocalCharacter(index.toString(), 1L, card, index == 0, 1L) }.toMutableList()
    private var conflict = false
    private var shared = CharacterMemory("0", 1L, true, "第一段\n码头再见")
    private var started: CharacterChat? = null
    private var returned = false
    private val actions = CharacterLibraryActions({ cards.sortedByDescending { it.favorite } }, { null },
        { old, card, favorite, _ ->
            if (old != null && conflict) null else {
                val item = LocalCharacter(old?.id ?: "new", (old?.revision ?: 0L) + 1, card, favorite, 1L)
                cards.remove(old); cards.add(item); item
            }
        }, { cards.remove(it) }, { item, name, profile, greeting ->
            started = CharacterChat(item.id, item.card, name, profile, greeting)
        }, { id -> shared.takeIf { it.characterId == id } }, { expected, enabled, text ->
            if (conflict || shared != expected) null else expected.copy(revision = shared.revision + 1,
                enabled = enabled, content = text).also { shared = it }
        })

    private fun show(style: UiStyle = UiStyle.HYPER, scale: Float = 1f, content: @Composable () -> Unit = {
        CharacterLibraryScreen(actions, {}, { returned = true }, {})
    }, body: () -> Unit) {
        val controller = Robolectric.buildActivity(ComponentActivity::class.java).setup().visible()
        try {
            val activity = controller.get()
            runBlocking {
                themePreferenceStore(activity).setUiStyle(style)
                // Robolectric's API 33 renderer cannot compile Miuix's progressive blur shader.
                if (System.getenv("THETA_UI_EVIDENCE") != null) themePreferenceStore(activity).setEnableBlur(false)
            }
            activity.setContentView(ComposeView(activity).apply { setContent {
                CompositionLocalProvider(LocalDensity provides Density(1f, scale)) {
                    ThetaTheme(systemDark = style == UiStyle.HYPER) { content() }
                }
            } })
            settle()
            body()
        } finally { controller.pause().stop().destroy() }
    }
    private fun settle() { rule.mainClock.advanceTimeBy(850); rule.waitForIdle() }
    private fun capture(name: String, dialog: Boolean = false) {
        val dir = System.getenv("THETA_UI_EVIDENCE") ?: return
        val target = if (dialog) rule.modalCaptureTarget() else rule.onRoot()
        File(dir, "character-" + name + ".png").outputStream().use {
            check(target.captureToImage().asAndroidBitmap().compress(Bitmap.CompressFormat.PNG, 100, it))
        }
    }
    private fun text(label: String) = rule.onNodeWithText(label)
    private fun tap(label: String) { text(label).performClick(); settle() }
    private fun icon(label: String) { rule.onNodeWithContentDescription(label).performClick(); settle() }
    private fun enter(index: Int, value: String) {
        rule.onAllNodes(hasSetTextAction())[index].performTextReplacement(value)
        settle()
    }
    @Test fun memoryEditorFindsLinesPreservesConflictedDraftAndConfirmsClear() = show(UiStyle.MATERIAL3) {
        fun open() {
            tap(first.name)
            icon("导出角色卡")
            tap("角色记忆")
            text("跨故事共享").assertIsDisplayed()
        }
        open()
        val fields = rule.onAllNodes(hasSetTextAction() and hasAnyAncestor(isDialog()))
        fields[1].performTextReplacement("码头")
        settle()
        text("第 2 行 · 码头再见").assertExists()
        fields[0].performTextReplacement("星空")
        conflict = true
        tap("保存修改")
        fields[0].assertTextContains("星空")
        assertFalse(shared.content.contains("星空"))
        conflict = false
        tap("保存修改")
        assertEquals("星空", shared.content)
        open()
        tap("清空记忆")
        assertEquals("星空", shared.content)
        rule.onAllNodesWithText("清空记忆").onLast().performClick()
        settle()
        assertEquals("", shared.content)
        assertFalse(shared.enabled)
    }

    @Test fun searchFavoriteAndChooseAlternateGreetingWithOwnIdentity() = show {
        text(first.name).assertIsDisplayed()
        capture("library")
        enter(0, "riVER 旅行")
        text("乔木").assertDoesNotExist()
        icon("取消收藏")
        assertFalse(cards.first { it.id == "0" }.favorite)
        tap("已收藏")
        text("没有匹配的角色").assertIsDisplayed()
        tap("全部角色")
        icon("收藏角色")
        tap(first.name)
        text("User，今天想去哪里？").assertIsDisplayed()
        tap("换一句")
        rule.onAllNodes(hasSetTextAction() and hasAnyAncestor(isDialog()))[0].performTextReplacement("小夏")
        rule.onAllNodes(hasSetTextAction() and hasAnyAncestor(isDialog()))[1].performTextReplacement("旅行作家")
        settle()
        text("小夏，要一起去码头吗？").assertIsDisplayed()
        capture("identity", true)
        tap("开始新对话")
        assertTrue(returned)
        assertEquals(CharacterChat("0", first, "小夏", "旅行作家", first.alternatives.single()), started)
    }
    @Test fun editingConflictDoesNotLoseDraftAndCanBeSavedAsCopy() = show {
        tap(first.name)
        icon("编辑角色")
        enter(0, "雨岚")
        capture("edit")
        conflict = true
        tap("保存")
        text("另存为新角色").assertIsDisplayed()
        assertEquals(6, cards.size)
        tap("另存为新角色")
        assertEquals("雨岚", cards.last().card.name)
        assertEquals(first, cards.first().card)
        icon("取消")
        text("雨岚").assertIsDisplayed()
    }
    @Test fun emptyLibraryCreationAndDeletionWithLargeType() = show(UiStyle.MATERIAL3, 1.3f) {
        icon("新建角色")
        text("保存").assertIsNotEnabled()
        enter(0, "春雨")
        text("保存").assertIsDisplayed().performClick()
        settle()
        text("开始新对话").assertIsDisplayed()
        capture("large", true)
        icon("导出角色卡")
        tap("删除角色")
        rule.onNode(hasText("删除角色") and hasClickAction()).performClick()
        settle()
        assertFalse(cards.any { it.card.name == "春雨" })
    }
    @Test fun storyConflictKeepsSessionFieldsAndDoesNotCloseTheSheet() {
        val original = CharacterChat("0", first, "阿南", "向导", notes = "初到港口")
        var dismissed = false
        var saved: List<String>? = null
        show(content = { CharacterStoryEditor("chat", original, { id, before, name, profile, notes ->
            assertEquals(original, before)
            saved = listOf(id, name, profile, notes)
            false
        }, dismiss = { dismissed = true }) }) {
            text("保存").assertIsNotEnabled()
            enter(2, "带着一张手绘地图，在港口和云岚碰面。")
            capture("notes", true)
            tap("保存")
            assertEquals(listOf("chat", "阿南", "向导", "带着一张手绘地图，在港口和云岚碰面。"), saved)
            assertFalse(dismissed)
            text("这段对话的设定已更改，请重新打开后再试。").assertIsDisplayed()
        }
    }
    @Test fun excerptCanBeReviewedAndTrimmedBeforeTheStoryChanges() {
        val original = CharacterChat("0", first, "小夏", notes = "云岚是镇上的向导。")
        var saved: String? = null
        val line = "我们在黄昏的码头碰面，一起等最后一班船。"
        show(content = { CharacterStoryEditor("chat", original, { _, _, _, _, notes -> saved = notes; true }, line) {} }) {
            val merged = original.notes + "\n\n" + line
            rule.onNode(hasSetTextAction()).assertTextContains(merged)
            assertEquals(merged, original.copy(notes = merged).withExcerpt(line))
            capture("excerpt", true)
            enter(0, "船".repeat(8001))
            text("保存").assertIsNotEnabled()
            assertNull(saved)
            enter(0, merged)
            tap("保存")
            assertEquals(merged, saved)
        }
    }

    @Test fun worldPreviewUsesTheUnsavedDraftAndDoesNotSaveOrStartAChat() {
        val setup = first.copy(lore = listOf(CharacterLore(listOf("码头"), "最后一班船在日落时离开。", secondary = listOf("黄昏")),
            CharacterLore(listOf("船"), "船长和{{char}}是老朋友。")), recursive = true)
        val edit = CharacterEdit(imported = ImportedCharacter(setup, false, null))
        edit.lore.first().text = "最后一班船在日落前离港。"
        show(content = { CharacterEditor(edit, actions, {}, { fail() }) }) {
            rule.onNode(hasScrollToIndexAction()).performScrollToNode(hasText("试一试"))
            tap("试一试")
            val sample = rule.onNode(hasSetTextAction() and hasAnyAncestor(isDialog()))
            sample.performTextReplacement("港口的码头")
            settle()
            rule.waitUntil(10000) { rule.onAllNodesWithText("没有触发条目").fetchSemanticsNodes().isNotEmpty() }
            sample.performTextReplacement("黄昏时，我们在码头碰面。")
            settle()
            rule.waitUntil(10000) { rule.onAllNodesWithText("船长和云岚是老朋友。").fetchSemanticsNodes().isNotEmpty() }
            settle()
            text("最后一班船在日落前离港。").assertIsDisplayed()
            capture("world", true)
            rule.onNodeWithContentDescription("关闭").performClick()
            settle()
            assertEquals(6, cards.size)
            assertNull(started)
            assertTrue(edit.dirty())
        }
    }

    @Test fun probabilityIsEditableAndInvalidValuesPreventSaving() {
        val card = first.copy(lore = listOf(CharacterLore(listOf("码头"), "日落开船。")))
        val edit = CharacterEdit(imported = ImportedCharacter(card, false, null))
        show(content = { CharacterEditor(edit, actions, {}, {}) }) {
            val list = rule.onNode(hasScrollToIndexAction())
            list.performScrollToNode(hasText("世界书条目 1"))
            tap("世界书条目 1")
            list.performScrollToNode(hasText("匹配设置"))
            tap("匹配设置")
            list.performScrollToNode(hasText("触发概率，0 至 100%"))
            rule.onNode(hasSetTextAction() and hasText("100")).performScrollTo().performTextReplacement("101")
            settle()
            text("保存").assertIsNotEnabled()
            rule.onNode(hasSetTextAction() and hasText("101")).performTextReplacement("35")
            settle()
            capture("chance")
            tap("保存")
            assertEquals(35, cards.last().card.lore.single().probability)
        }
    }

    @Test fun importedImageIsResampledBeforeSavingAndRemainsExportable() {
        val original = Bitmap.createBitmap(1152, 576, Bitmap.Config.ARGB_8888)
        val png = ByteArrayOutputStream().apply { original.compress(Bitmap.CompressFormat.PNG, 100, this) }.toByteArray()
        original.recycle()
        val image = characterPortrait(CharacterFiles.withPortrait(png, first, true))
        assertTrue(image.size in 1..262144)
        val decoded = BitmapFactory.decodeByteArray(image, 0, image.size)
        assertEquals(224, decoded.width)
        assertEquals(112, decoded.height)
        assertThrows(IllegalArgumentException::class.java) { CharacterFiles.read(image.inputStream()) }
        assertEquals(first, CharacterFiles.read(CharacterFiles.withPortrait(image, first, false).inputStream()).card.copy(source = ""))
        assertThrows(IllegalArgumentException::class.java) { characterPortrait(ByteArray(3)) }
    }

    @Test fun switchingBetweenCharactersAndPersonasKeepsTabsStableWithoutReloading() {
        var listCalls = 0
        val countingActions = CharacterLibraryActions(
            list = { listCalls++; cards.sortedByDescending { it.favorite } },
            portrait = { null },
            save = actions.save,
            delete = actions.delete,
            start = actions.start,
        )
        var personas by mutableStateOf(false)
        show(content = {
            val charState = rememberCharacterLibraryState(countingActions)
            io.github.bytejuno.thetacore.settings.IdentitiesContent(
                personas = personas,
                onSelectTab = { personas = it },
                characterState = charState,
                characterActions = countingActions,
                personaState = ChatPersonaState(busy = false),
                personaEnabled = true,
                onReloadPersonas = {},
                onSelectPersona = {},
                back = {},
                onPlugins = {},
                onCharacterStarted = {},
            )
        }) {
            val initialBounds = text("我的角色").fetchSemanticsNode().boundsInRoot
            text(first.name).assertIsDisplayed()
            assertEquals(1, listCalls)
            tap("助手人设")
            assertEquals(initialBounds, text("我的角色").fetchSemanticsNode().boundsInRoot)
            tap("我的角色")
            text(first.name).assertIsDisplayed()
            assertEquals(initialBounds, text("我的角色").fetchSemanticsNode().boundsInRoot)
            assertEquals(1, listCalls)
        }
    }
}
