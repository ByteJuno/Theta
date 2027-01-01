package io.github.bytejuno.thetacore.provider

import android.app.Application
import androidx.activity.ComponentActivity
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import io.github.bytejuno.thetacore.R
import io.github.bytejuno.thetacore.settings.ImageGenerationSettingsContent
import io.github.bytejuno.thetacore.ui.theme.ThetaTheme
import io.github.bytejuno.thetacore.ui.theme.UiStyle
import io.github.bytejuno.thetacore.ui.theme.themePreferenceStore
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [33], qualifiers = "en-w360dp-h760dp-mdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class ImageGenerationSettingsTest {
    @get:Rule val rule = createEmptyComposeRule()

    @Test fun preferenceStorePersistsDefaultsAndValidatesOptions() {
        val store = ImageGenerationPreferenceStore(RuntimeEnvironment.getApplication())
        assertEquals(ImageGenerationPreferences(), store.read())

        val custom = ImageGenerationPreferences(aspectRatio = "16:9", resolution = "2K")
        store.write(custom)
        assertEquals(custom, store.read())
        assertEquals("16:9 / 2K", custom.summaryOptions())

        assertThrows(IllegalArgumentException::class.java) {
            ImageGenerationPreferences(aspectRatio = "21:9")
        }
        assertThrows(IllegalArgumentException::class.java) {
            ImageGenerationPreferences(resolution = "8K")
        }
        store.write(ImageGenerationPreferences())
        assertEquals(ImageGenerationPreferences(), store.read())
    }

    @Test fun hyperEmptyCatalogHasOnlyManagementAndNoConflictingStatus() = emptyCatalog(UiStyle.HYPER)
    @Test fun materialEmptyCatalogHasOnlyManagementAndNoConflictingStatus() = emptyCatalog(UiStyle.MATERIAL3)

    private fun emptyCatalog(style: UiStyle) {
        val controller = Robolectric.buildActivity(ComponentActivity::class.java).setup().visible()
        try {
            val activity = controller.get()
            runBlocking { themePreferenceStore(activity).setUiStyle(style) }
            val catalog = mutableStateOf<ProviderCatalog?>(null)
            val failed = mutableStateOf(false)
            var managed = false
            var cleared = false
            activity.setContentView(ComposeView(activity).apply { setContent {
                ThetaTheme {
                    ImageGenerationSettingsContent(catalog.value, ImageGenerationPreferences(), false, failed.value, {},
                        { managed = true }, { cleared = it == null }, { error("No defaults should change") })
                }
            } })
            fun node(id: Int) = rule.onNodeWithText(activity.getString(id))
            node(R.string.image_settings_model_empty).assertDoesNotExist()
            node(R.string.image_settings_model_none).assertDoesNotExist()
            rule.runOnIdle { failed.value = true }
            node(R.string.image_settings_error).assertIsDisplayed()
            node(R.string.image_settings_model_empty).assertDoesNotExist()
            rule.runOnIdle { failed.value = false; catalog.value = ProviderCatalog() }
            node(R.string.image_settings_error).assertDoesNotExist()
            node(R.string.image_settings_model_empty).assertExists()
            node(R.string.image_settings_reset).assertDoesNotExist()
            node(R.string.image_settings_aspect).assertDoesNotExist()
            node(R.string.image_settings_resolution).assertDoesNotExist()
            node(R.string.image_settings_manage_providers).performScrollTo().performClick()
            assertTrue(managed)
            assertFalse(cleared)
            rule.runOnIdle {
                catalog.value = ProviderCatalog(bindings = ModelBindings(activeImageModelRef = ModelRef("gone", "old")))
            }
            node(R.string.image_settings_model_none).performScrollTo().performClick()
            assertTrue(cleared)
        } finally { controller.pause().stop().destroy() }
    }

    @Test fun modelRowsShowRequiredReferencesAndOnlyOfferSupportedSizes() {
        val models = listOf("qwen-image", "qwen-image-edit", "qwen-image-edit-plus", "qwen-image-3.0-pro", "qwen-image-3.5")
        val catalog = ProviderCatalog(
            providers = listOf(ConfiguredProvider(
                ProviderConnection("qwen", "Qwen", "https://dashscope.aliyuncs.com/compatible-mode/v1"),
                models.map { EnabledModel(it, chat = false, image = true) },
            )),
            bindings = ModelBindings(activeImageModelRef = ModelRef("qwen", models.last())),
        )
        var choice = ImageGenerationPreferences()
        val controller = Robolectric.buildActivity(ComponentActivity::class.java).setup().visible()
        try {
            controller.get().setContentView(ComposeView(controller.get()).apply {
                setContent {
                    ThetaTheme {
                        ImageGenerationSettingsContent(catalog, choice, busy = false, error = false, back = {},
                            manageProviders = {}, onSelectModel = {}, onUpdatePrefs = { choice = it })
                    }
                }
            })
            for (label in listOf("Generation only", "Edit only · 1 reference image required",
                "Edit only · Reference images required (1–3)", "Generate or edit · up to 3 reference images",
                "Generate or edit · up to 4 reference images")) {
                rule.onNodeWithText(label, substring = true).performScrollTo().assertIsDisplayed()
            }
            rule.onNodeWithText("4K").assertDoesNotExist()
            rule.onNodeWithText("2:3").performScrollTo().performClick()
            assertEquals("2:3", choice.aspectRatio)
            rule.onNodeWithText("3:2").performScrollTo().performClick()
            assertEquals("3:2", choice.aspectRatio)
        } finally {
            controller.pause().stop().destroy()
        }
    }

    @Test fun automaticOnlyEditorsDoNotOfferManualDimensionsOrPreviousDefaults() {
        val id = "Qwen/Qwen-Image-Edit-2509"
        val catalog = ProviderCatalog(
            providers = listOf(ConfiguredProvider(
                ProviderConnection("sf", "SiliconFlow", "https://api.siliconflow.cn/v1"),
                listOf(EnabledModel(id, chat = false, image = true)),
            )),
            bindings = ModelBindings(activeImageModelRef = ModelRef("sf", id)),
        )
        val controller = Robolectric.buildActivity(ComponentActivity::class.java).setup().visible()
        try {
            controller.get().setContentView(ComposeView(controller.get()).apply {
                setContent {
                    ThetaTheme {
                        ImageGenerationSettingsContent(catalog, ImageGenerationPreferences("16:9", "2K"),
                            busy = false, error = false, back = {}, manageProviders = {},
                            onSelectModel = {}, onUpdatePrefs = {})
                    }
                }
            })
            rule.onNodeWithText("Edit only · Reference images required (1–3) · Auto (model default)", substring = true)
                .performScrollTo().assertIsDisplayed()
            rule.onAllNodesWithText("Auto (model default)").assertCountEquals(0)
            rule.onNodeWithText(controller.get().getString(R.string.image_settings_aspect)).assertDoesNotExist()
            rule.onNodeWithText(controller.get().getString(R.string.image_settings_resolution)).assertDoesNotExist()
            rule.onNodeWithText(controller.get().getString(R.string.image_output_bound)).assertExists()
            for (label in listOf("1:1", "16:9", "1K", "2K", "4K")) rule.onNodeWithText(label).assertDoesNotExist()
        } finally {
            controller.pause().stop().destroy()
        }
    }

    @Test fun settingsContentListsImageModelsAndUpdatesDefaults() {
        val catalog = ProviderCatalog(
            providers = listOf(
                ConfiguredProvider(
                    ProviderConnection("gemini", "Gemini", "https://generativelanguage.googleapis.com/v1beta", protocol = "gemini"),
                    listOf(
                        EnabledModel("gemini-2.5-flash", chat = true, image = false),
                        EnabledModel("gemini-2.5-flash-image", alias = "Gemini Image", chat = false, image = true),
                    ),
                ),
            ),
            bindings = ModelBindings(),
        )
        var selectedModel: ModelRef? = null
        var updatedPrefs = ImageGenerationPreferences()
        val controller = Robolectric.buildActivity(ComponentActivity::class.java).setup().visible()
        try {
            controller.get().setContentView(ComposeView(controller.get()).apply {
                setContent {
                    ThetaTheme {
                        ImageGenerationSettingsContent(
                            catalog = catalog,
                            prefs = updatedPrefs,
                            busy = false,
                            error = false,
                            back = {},
                            manageProviders = {},
                            onSelectModel = { selectedModel = it },
                            onUpdatePrefs = { updatedPrefs = it },
                        )
                    }
                }
            })
            rule.onNodeWithText("Gemini Image").performScrollTo().performClick()
            assertEquals(ModelRef("gemini", "gemini-2.5-flash-image"), selectedModel)
            rule.onNodeWithText("16:9").performScrollTo().performClick()
            assertEquals("16:9", updatedPrefs.aspectRatio)
            rule.onNodeWithText("2K").performScrollTo().performClick()
            assertEquals("2K", updatedPrefs.resolution)
        } finally {
            controller.pause().stop().destroy()
        }
    }
}
