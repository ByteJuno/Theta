package io.github.bytejuno.thetacore.voice

import android.app.Application
import android.graphics.Bitmap
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.Column
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.unit.Density
import io.github.bytejuno.thetacore.R
import io.github.bytejuno.thetacore.ui.theme.ThetaTheme
import java.io.File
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
class VoiceDirectoryTest {
    @get:Rule val rule = createEmptyComposeRule()
    private fun settle() { rule.mainClock.advanceTimeBy(850); rule.waitForIdle() }
    private fun capture(name: String) {
        val dir = System.getenv("THETA_UI_EVIDENCE") ?: return
        File(dir, "speech-$name.png").outputStream().use {
            check(rule.onRoot().captureToImage().asAndroidBitmap().compress(Bitmap.CompressFormat.PNG, 100, it))
        }
    }

    @Test fun searchAndSwitchKeepOnlyTheSelectedServiceDraft() {
        val controller = Robolectric.buildActivity(ComponentActivity::class.java).setup().visible()
        val activity = controller.get()
        fun node(label: Int) = rule.onNodeWithText(activity.getString(label))
        var saved: OpenAiVoiceConfig? = null
        var credential: String? = null
        try {
            activity.setContent {
                ThetaTheme(systemDark = true) {
                    Column {
                        VoiceTestDirectory(VoiceConfigState(loaded = true)) { service, _, config, key ->
                            assertEquals(VoiceService.READING, service)
                            saved = config
                            credential = key
                        }
                    }
                }
            }
            node(R.string.voice_tts_engine).performClick()
            settle()
            node(R.string.speech_minimax).performClick()
            settle()
            rule.onAllNodes(hasSetTextAction()).onLast().performScrollTo().performTextInput("temporary")
            node(R.string.speech_gemini).performScrollTo().performClick()
            settle()
            node(R.string.speech_voices).performScrollTo().performClick()
            settle()
            node(R.string.speech_load).assertIsDisplayed()
            capture("voices-zh")
            rule.onNode(hasSetTextAction()).performTextInput("轻快 pUc")
            settle()
            rule.onNodeWithText("Kore").assertDoesNotExist()
            rule.onNodeWithContentDescription(activity.getString(R.string.speech_preview_name, "Puck")).assertIsEnabled()
            rule.onNodeWithText("Puck").assertIsNotSelected()
                .assert(hasAnyAncestor(SemanticsMatcher.keyIsDefined(SemanticsProperties.SelectableGroup)))
                .performClick()
            settle()
            assertNull(saved)
            rule.onAllNodes(hasSetTextAction())[1].performScrollTo().performTextInput("轻快自然")
            node(R.string.speech_minimax).performScrollTo().performClick()
            settle()
            node(R.string.speech_style).assertDoesNotExist()
            node(R.string.speech_gemini).performScrollTo().performClick()
            settle()
            node(R.string.speech_system).performScrollTo()
            settle()
            node(R.string.speech_preview).assertIsDisplayed()
            capture("editor-zh")
            node(R.string.voice_save_config).assertIsDisplayed().performClick()
            settle()
            assertEquals("Puck", saved?.ttsVoice)
            assertEquals("轻快自然", saved?.style)
            assertNull(credential)
        } finally { controller.pause().stop().destroy() }
    }

    @Test fun inputTrialAndBackPreserveDraftOptionsWithoutSaving() {
        val controller = Robolectric.buildActivity(ComponentActivity::class.java).setup().visible()
        val activity = controller.get()
        var saved: OpenAiVoiceConfig? = null
        fun node(label: Int) = rule.onNodeWithText(activity.getString(label))
        try {
            activity.setContent {
                ThetaTheme(systemDark = true) {
                    Column {
                        VoiceTestDirectory(VoiceConfigState(loaded = true)) { service, _, config, _ ->
                            assertEquals(VoiceService.INPUT, service)
                            saved = config
                        }
                    }
                }
            }
            node(R.string.voice_asr_engine).performClick()
            settle()
            node(R.string.dictation_qwen).performClick()
            settle()
            node(R.string.dictation_zh).performScrollTo().performClick()
            rule.onAllNodes(hasSetTextAction())[2].performScrollTo().performTextInput("Theta，小米，千问")
            node(R.string.dictation_numbers).performScrollTo().performClick()
            node(R.string.dictation_qwen).performScrollTo()
            settle()
            capture("input-zh")
            node(R.string.dictation_trial).performClick()
            settle()
            node(R.string.dictation_begin).assertIsDisplayed()
            node(R.string.dictation_online).assertIsDisplayed()
            assertNull(saved)
            capture("trial-zh")
            rule.onNodeWithContentDescription(activity.getString(R.string.settings_back)).performClick()
            settle()
            node(R.string.dictation_mimo).performScrollTo().performClick()
            settle()
            node(R.string.dictation_numbers).assertDoesNotExist()
            node(R.string.dictation_context).assertDoesNotExist()
            node(R.string.dictation_qwen).performClick()
            settle()
            node(R.string.voice_save_config).performClick()
            settle()
            assertEquals("zh", saved?.asrLanguage)
            assertEquals("Theta，小米，千问", saved?.recognitionContext)
            assertTrue(saved!!.normalizeNumbers)
        } finally { controller.pause().stop().destroy() }
    }

    @Test fun trialShowsTemporaryTextAndClosesRecorderBeforeIgnoringLateResults() {
        val controller = Robolectric.buildActivity(ComponentActivity::class.java).setup().visible()
        val activity = controller.get()
        org.robolectric.Shadows.shadowOf(activity.application).grantPermissions(android.Manifest.permission.RECORD_AUDIO)
        fun node(label: Int) = rule.onNodeWithText(activity.getString(label))
        var closes = 0
        var stops = 0
        lateinit var complete: (String?, Int?) -> Unit
        try {
            activity.setContent {
                ThetaTheme(systemDark = true) {
                    Column {
                        DictationTrial(defaultInputConfig(VoiceEngineMode.MIMO)) {
                            object : DictationBackend {
                                override fun start(partial: (String) -> Unit, finish: (String?, Int?) -> Unit) {
                                    complete = finish
                                    partial("文字片段")
                                }
                                override fun stop() { stops++ }
                                override fun close() { closes++ }
                            }
                        }
                    }
                }
            }
            node(R.string.dictation_begin).performClick()
            rule.onNodeWithText("文字片段").assertIsDisplayed()
            node(R.string.dictation_finish).performClick()
            node(R.string.dictation_trial_cancel).performClick()
            rule.runOnIdle { complete("迟到", null) }
            rule.onNodeWithText("迟到").assertDoesNotExist()
            assertEquals(1, closes)
            assertEquals(1, stops)
            node(R.string.dictation_begin).performClick()
            rule.runOnIdle { complete("模拟听写结果", null) }
            rule.onNodeWithText("模拟听写结果").assertIsDisplayed()
            node(R.string.dictation_trial_clear).performClick()
            rule.onNodeWithText("模拟听写结果").assertDoesNotExist()
            assertEquals(2, closes)
        } finally { controller.pause().stop().destroy() }
    }

    @Test @Config(qualifiers = "en-w320dp-h540dp-mdpi")
    fun smallScreenWithLargeTypeAllowsBrowsingWithoutReadingOrSaving() {
        val controller = Robolectric.buildActivity(ComponentActivity::class.java).setup().visible()
        val activity = controller.get()
        fun node(label: Int) = rule.onNodeWithText(activity.getString(label))
        try {
            activity.setContent {
                CompositionLocalProvider(LocalDensity provides Density(1f, 1.3f)) {
                    ThetaTheme(systemDark = false) {
                        Column {
                            VoiceTestDirectory(VoiceConfigState(loaded = true), canPreview = false) { _, _, _, _ -> fail() }
                        }
                    }
                }
            }
            node(R.string.voice_tts_engine).performClick()
            settle()
            node(R.string.speech_minimax).performScrollTo().performClick()
            settle()
            node(R.string.speech_preview).assertIsNotEnabled()
            node(R.string.voice_save_config).assertIsDisplayed()
            node(R.string.speech_voices).performScrollTo().performClick()
            settle()
            rule.onNode(hasSetTextAction()).performTextInput("english lady")
            settle()
            rule.onNodeWithText("English Graceful Lady").performScrollTo().assertIsDisplayed()
            rule.onNodeWithContentDescription("Preview English Graceful Lady").assertIsNotEnabled()
            capture("compact-en")
            rule.onNodeWithContentDescription(activity.getString(R.string.settings_back)).performClick()
            settle()
            node(R.string.voice_api_key).performScrollTo().assertIsDisplayed()
            node(R.string.cancel).assertIsDisplayed().performClick()
            settle()
            node(R.string.voice_save_config).assertDoesNotExist()
        } finally { controller.pause().stop().destroy() }
    }
}
