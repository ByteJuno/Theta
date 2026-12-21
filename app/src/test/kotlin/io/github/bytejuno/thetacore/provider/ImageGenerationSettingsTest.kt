package io.github.bytejuno.thetacore.provider

import android.app.Application
import androidx.activity.ComponentActivity
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import io.github.bytejuno.thetacore.settings.ImageGenerationSettingsContent
import io.github.bytejuno.thetacore.ui.theme.ThetaTheme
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
