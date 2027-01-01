package io.github.bytejuno.thetacore.memory

import android.app.Application
import androidx.activity.ComponentActivity
import androidx.compose.material3.*
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.unit.Density
import io.github.bytejuno.thetacore.R
import io.github.bytejuno.thetacore.agent.memory.MemoryStore
import io.github.bytejuno.thetacore.plugin.openTestStore
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.nio.file.Files

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [33], qualifiers = "en-w360dp-h640dp-mdpi")
class MemoryScreenTest {
    @get:Rule val rule = createEmptyComposeRule()
    private fun screen(scale: Float = 1f, dark: Boolean = false, block: (ComponentActivity, MemoryStore) -> Unit) {
        val controller = Robolectric.buildActivity(ComponentActivity::class.java).setup().visible()
        val store = openTestStore(Files.createTempDirectory("memory-ui").toFile())
        try {
            val activity = controller.get()
            val view = ComposeView(activity); activity.setContentView(view)
            view.setContent {
                CompositionLocalProvider(LocalDensity provides Density(1f, scale)) {
                    MaterialTheme(colorScheme = if (dark) darkColorScheme() else lightColorScheme()) { MemoryContent(store.memories) {} }
                }
            }
            rule.waitUntil(10_000) { rule.onAllNodesWithText(activity.getString(R.string.settings_memory_empty_title)).fetchSemanticsNodes().isNotEmpty() }
            block(activity, store.memories)
        } finally { controller.pause().stop().destroy(); store.close() }
    }
    private fun click(activity: ComponentActivity, resource: Int) {
        rule.onNodeWithText(activity.getString(resource)).performScrollTo().performClick()
    }
    private fun menuAction(activity: ComponentActivity, resource: Int) {
        rule.onNodeWithContentDescription(activity.getString(R.string.item_actions, activity.getString(R.string.memory_category_general))).performScrollTo().performClick()
        rule.onNodeWithText(activity.getString(resource)).performClick()
    }
    private fun saved() {
        rule.waitUntil(10_000) { rule.onAllNodesWithTag(MemoryUiKeys.FEEDBACK).fetchSemanticsNodes().isNotEmpty() }
    }

    @Test fun restoredFieldsNeverSubstituteAnOlderDraftOrSaveAnOversizedPrefix() {
        val scope = androidx.compose.runtime.saveable.SaverScope { true }
        fun roundTrip(value: String) = with(memoryFieldSaver) { restore(requireNotNull(scope.save(value))) }
        for (size in listOf(64, 65, 2000, 2001, 32_768)) {
            val draft = "字".repeat(size)
            assertEquals(draft, roundTrip(draft))
        }
        assertEquals("", roundTrip("字".repeat(32_769)))
    }

    @Test fun addRejectsOversizedCategoryWithoutSavingTheDefault() = screen { activity, store ->
        rule.onNodeWithContentDescription(activity.getString(R.string.memory_add)).performClick()
        rule.onNodeWithTag(MemoryUiKeys.CONTENT).performTextReplacement("New fact")
        val category = rule.onNodeWithTag(MemoryUiKeys.CATEGORY)
        val save = rule.onNodeWithText(activity.getString(R.string.memory_save))
        save.assertIsEnabled()
        category.performTextReplacement("x".repeat(65))
        save.assertIsNotEnabled()
        category.performTextReplacement(" ")
        save.assertIsNotEnabled()
        assertTrue(store.search().isEmpty())
        category.performTextReplacement("Travel")
        save.performScrollTo().performClick()
        saved()
        assertEquals("Travel", store.search().single().category)
    }

    @Test fun addEditPinSearchDisableAndConfirmedClearUsePersistentStore() = screen { activity, store ->
        rule.onNodeWithText(activity.getString(R.string.settings_memory_empty_hint)).assertDoesNotExist()
        rule.onNodeWithContentDescription(activity.getString(R.string.memory_add)).assertIsEnabled().performClick()
        rule.onNodeWithTag(MemoryUiKeys.CONTENT).performTextInput("Prefers tea")
        click(activity, R.string.memory_save); saved()
        assertEquals("Prefers tea", store.search().single().content)
        rule.onNodeWithText("Prefers tea").performScrollTo().performClick()
        rule.onNodeWithTag(MemoryUiKeys.CONTENT).performTextReplacement("Prefers Chinese")
        click(activity, R.string.memory_save); saved()
        menuAction(activity, R.string.memory_pin); saved(); assertTrue(store.search().single().pinned)
        rule.onNodeWithTag(MemoryUiKeys.SEARCH).performScrollTo().performTextInput("missing")
        rule.waitUntil(10_000) { rule.onAllNodesWithText(activity.getString(R.string.settings_memory_no_matches)).fetchSemanticsNodes().isNotEmpty() }
        rule.onNodeWithText(activity.getString(R.string.settings_memory_empty_title)).assertDoesNotExist()
        rule.onNodeWithText(activity.getString(R.string.settings_memory_filter_hint)).assertDoesNotExist()
        rule.onNodeWithText(activity.getString(R.string.memory_clear)).assertDoesNotExist()
        rule.onNodeWithTag(MemoryUiKeys.ENABLED).performScrollTo().performClick(); saved()
        assertFalse(store.enabled()); assertEquals(1, store.usage().count)
        click(activity, R.string.memory_tab_manage)
        click(activity, R.string.memory_clear)
        rule.onNodeWithText(activity.getString(R.string.memory_clear_confirm)).assertExists()
        rule.onNodeWithText(activity.getString(R.string.memory_cancel)).performClick()
        assertEquals(1, store.usage().count)
        click(activity, R.string.memory_clear)
        rule.onNodeWithText(activity.getString(R.string.memory_confirm)).performClick(); saved()
        assertEquals(0, store.usage().count)
    }

    @Test @Config(qualifiers = "zh-w320dp-h640dp-mdpi")
    fun chineseSmallScreenLargeTextHasReachableEditorAndActions() = screen(2f, true) { activity, store ->
        rule.onNodeWithContentDescription(activity.getString(R.string.memory_add)).assertIsDisplayed().performClick()
        rule.onNodeWithTag(MemoryUiKeys.CONTENT).performTextInput("偏好中文与大字体")
        rule.onNodeWithTag(MemoryUiKeys.CATEGORY).performScrollTo().assertIsDisplayed()
        rule.onNodeWithText(activity.getString(R.string.memory_save)).performScrollTo().assertIsDisplayed().performClick()
        saved(); assertEquals("偏好中文与大字体", store.search().single().content)
        menuAction(activity, R.string.memory_delete)
        rule.onNodeWithText(activity.getString(R.string.memory_confirm)).performClick(); saved()
        assertEquals(0, store.usage().count)
    }

    @Test fun categoryChipsFilterAcrossPagesAndRecoverWhenSelectedCategoryDisappears() = screen { activity, store ->
        rule.onNodeWithText(activity.getString(R.string.memory_clear)).assertDoesNotExist()
        val oldest = store.save("Oldest fact", "older")
        repeat(21) { store.save("New fact $it", "newer") }
        val chip = hasText("older") and isSelectable()
        rule.waitUntil(10_000) { rule.onAllNodes(chip).fetchSemanticsNodes().isNotEmpty() }
        rule.onNode(chip).performScrollTo().performClick()
        rule.waitUntil(10_000) { rule.onAllNodesWithText("Oldest fact").fetchSemanticsNodes().isNotEmpty() }
        rule.onAllNodesWithTag(MemoryUiKeys.ENTRY).assertCountEquals(1)
        rule.onNode(chip).performScrollTo().assertIsSelected().performClick()
        rule.waitUntil(10_000) { rule.onAllNodesWithTag(MemoryUiKeys.ENTRY).fetchSemanticsNodes().size == 20 }
        rule.onNode(chip).performScrollTo().performClick()
        rule.waitUntil(10_000) { rule.onAllNodesWithText("Oldest fact").fetchSemanticsNodes().isNotEmpty() }
        store.delete(oldest.id)
        rule.waitUntil(10_000) { rule.onAllNodesWithTag(MemoryUiKeys.ENTRY).fetchSemanticsNodes().size == 20 }
        rule.onNode(chip).assertDoesNotExist()
        rule.onNodeWithText(activity.getString(R.string.memory_next)).performScrollTo().assertIsEnabled()
    }

    @Test fun coreBlockEditingAndAutoExtractionToggle() = screen { activity, store ->
        click(activity, R.string.memory_tab_profile)
        rule.onNodeWithText(activity.getString(R.string.memory_block_empty)).assertDoesNotExist()
        rule.onNodeWithTag(MemoryUiKeys.BLOCK_PREFIX + "user_profile").performScrollTo().performClick()
        rule.onNodeWithTag(MemoryUiKeys.BLOCK_CONTENT).performTextInput("Prefers concise explanations")
        click(activity, R.string.memory_save); saved()
        assertEquals("Prefers concise explanations", store.getBlock("user_profile")!!.content)
        click(activity, R.string.memory_tab_manage)
        rule.onNodeWithText(activity.getString(R.string.memory_auto_extract)).performScrollTo().performClick(); saved()
        assertFalse(store.autoExtractEnabled())
        click(activity, R.string.memory_tab_profile)
        rule.onNodeWithTag(MemoryUiKeys.BLOCK_PREFIX + "user_profile").performScrollTo().performClick()
        rule.onNodeWithTag(MemoryUiKeys.BLOCK_CONTENT).performTextClearance()
        click(activity, R.string.memory_save); saved(); assertNull(store.getBlock("user_profile"))
    }

    @Test fun maintenanceAndResolvedSessionTitlesAreVisible() {
        val controller = Robolectric.buildActivity(ComponentActivity::class.java).setup().visible()
        val store = openTestStore(Files.createTempDirectory("memory-ui-v2").toFile())
        try {
            store.memories.save("User likes tea", sourceSessionId = "raw-session-id")
            store.memories.save("User likes coffee", sourceSessionId = "missing-id")
            var extracted = false; var consolidated = false
            val activity = controller.get(); val view = ComposeView(activity); activity.setContentView(view)
            view.setContent { MaterialTheme {
                MemoryContent(store.memories, {}, resolveSessionTitle = { if (it == "raw-session-id") "Tea discussion" else null },
                    extractRecent = { extracted = true; MemoryMaintenanceResult(1) },
                    consolidate = { consolidated = true; MemoryMaintenanceResult(2) })
            } }
            rule.waitUntil(10_000) { rule.onAllNodesWithTag(MemoryUiKeys.ENTRY).fetchSemanticsNodes().isNotEmpty() }
            rule.onNodeWithText(activity.getString(R.string.memory_source, "Tea discussion")).performScrollTo().assertIsDisplayed()
            rule.onNodeWithText("raw-session-id", substring = true).assertDoesNotExist()
            rule.onNodeWithText("missing-id", substring = true).assertDoesNotExist()
            rule.onNodeWithText(activity.getString(R.string.memory_source, activity.getString(R.string.memory_manual))).assertDoesNotExist()
            rule.onNode(hasText(activity.getString(R.string.memory_category_general)) and isSelectable()).assertDoesNotExist()
            click(activity, R.string.memory_tab_manage)
            click(activity, R.string.memory_extract_recent)
            rule.waitUntil(10_000) { extracted }
            rule.waitUntil(10_000) { rule.onAllNodesWithTag(MemoryUiKeys.MAINTENANCE_FEEDBACK).fetchSemanticsNodes().isNotEmpty() }
            click(activity, R.string.memory_consolidate); rule.waitUntil(10_000) { consolidated }
        } finally { controller.pause().stop().destroy(); store.close() }
    }
}
