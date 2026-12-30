package io.github.bytejuno.thetacore.voice

import android.app.Application
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.Column
import androidx.compose.runtime.*
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import io.github.bytejuno.thetacore.R
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [33], qualifiers = "en-w400dp-h900dp-mdpi")
class VoiceSettingsTest {
    @get:Rule val compose = createEmptyComposeRule()

    @org.robolectric.annotation.GraphicsMode(org.robolectric.annotation.GraphicsMode.Mode.LEGACY)
    @Test fun transcriptReviewOnlyInsertsOnConfirmationAndCanRestoreOriginal() {
        val activity = Robolectric.buildActivity(ComponentActivity::class.java).setup().visible()
        val context = activity.get()
        var appended: String? = null
        var dismissed = false
        try {
            val view = androidx.compose.ui.platform.ComposeView(context)
            context.setContentView(view)
            view.setContent {
                io.github.bytejuno.thetacore.ui.theme.ThetaTheme {
                    SpeechReviewDialog(null, "original", emptyList(), "draft", { appended = it }, { dismissed = true })
                }
            }
            compose.mainClock.advanceTimeBy(850)
            compose.waitForIdle()
            compose.onNode(hasSetTextAction()).performTextReplacement("adjusted")
            compose.mainClock.advanceTimeBy(150)
            compose.onNodeWithText(context.getString(R.string.file_voice_restore)).performClick()
            compose.mainClock.advanceTimeBy(150)
            compose.runOnIdle { assertNull(appended); assertFalse(dismissed) }
            compose.onNodeWithText(context.getString(R.string.file_voice_insert)).performClick()
            compose.runOnIdle { assertEquals("original", appended); assertTrue(dismissed) }
        } finally { activity.pause().stop().destroy() }
    }

    @Test fun automaticallyEditedTranscriptCanBeRestoredBeforeInsertion() {
        val activity = Robolectric.buildActivity(ComponentActivity::class.java).setup().visible()
        val context = activity.get()
        var appended: String? = null
        try {
            context.setContent {
                io.github.bytejuno.thetacore.ui.theme.ThetaTheme {
                    SpeechReviewDialog(null, "original", emptyList(), "", { appended = it }, {}, initialEdit = "corrected")
                }
            }
            compose.mainClock.advanceTimeBy(850)
            compose.onNode(hasSetTextAction()).assertTextContains("corrected")
            compose.onNodeWithText(context.getString(R.string.file_voice_restore)).performClick()
            compose.mainClock.advanceTimeBy(150)
            compose.onNode(hasSetTextAction()).assertTextContains("original")
            compose.runOnIdle { assertNull(appended) }
            compose.onNodeWithText(context.getString(R.string.file_voice_insert)).performClick()
            compose.runOnIdle { assertEquals("original", appended) }
        } finally { activity.pause().stop().destroy() }
    }

    @Test fun replacingVoiceOwnerImmediatelyReleasesTheOldBackend() {
        val activity = Robolectric.buildActivity(ComponentActivity::class.java).setup().visible()
        var owner by mutableStateOf(Any())
        val first = owner
        val released = mutableListOf<Any>()
        try {
            activity.get().setContent {
                val current = owner
                ReleaseVoiceOnExit(current, { released.add(current) })
            }
            compose.runOnIdle { owner = Any() }
            compose.runOnIdle { assertEquals(listOf(first), released) }
        } finally { activity.pause().stop().destroy() }
        assertTrue(released.contains(owner))
    }

    @Test fun independentlySwitchesEnginesAndKeepsOrClearsSavedMaskedKey() {
        val activity = Robolectric.buildActivity(ComponentActivity::class.java).setup().visible()
        val context = activity.get()
        var state by mutableStateOf(VoiceConfigState(input = VoiceServiceState(hasKey = true), loaded = true))
        var replacement: String? = "not saved"
        fun text(id: Int) = context.getString(id)
        fun node(id: Int) = compose.onNodeWithText(text(id))
        fun save() = node(R.string.voice_save_config).performClick()
        try {
            context.setContent {
                Column {
                    VoiceTestDirectory(state) { service, revision, config, key ->
                        replacement = key
                        val profile = VoiceServiceState(config, key?.isNotEmpty() ?: state[service].hasKey, revision + 1)
                        state = if (service == VoiceService.INPUT) state.copy(input = profile) else state.copy(reading = profile)
                    }
                }
            }
            node(R.string.voice_base_url).assertDoesNotExist()
            node(R.string.voice_asr_engine).performClick()
            node(R.string.speech_openai).performClick()
            node(R.string.voice_base_url).assertExists()
            node(R.string.voice_key_retained).assertExists()
            node(R.string.voice_tts_voice).assertDoesNotExist()
            save()
            compose.runOnIdle {
                assertEquals(VoiceEngineMode.OPENAI_COMPATIBLE, state.input.config.asrEngine)
                assertEquals(VoiceEngineMode.SYSTEM, state.reading.config.ttsEngine)
                assertNull(replacement)
            }
            node(R.string.voice_tts_engine).performClick()
            node(R.string.speech_openai).performClick()
            node(R.string.voice_api_key).performScrollTo().performTextInput("new-key")
            node(R.string.voice_api_key).assert(SemanticsMatcher.keyIsDefined(SemanticsProperties.Password))
            node(R.string.voice_asr_model).assertDoesNotExist()
            save()
            compose.runOnIdle {
                assertEquals(VoiceEngineMode.OPENAI_COMPATIBLE, state.reading.config.ttsEngine)
                assertEquals("new-key", replacement)
            }
            node(R.string.voice_tts_engine).performClick()
            node(R.string.voice_clear_key).performScrollTo().performClick()
            node(R.string.voice_key_will_clear).assertExists()
            save()
            compose.runOnIdle { assertEquals("", replacement); assertTrue(state.input.hasKey); assertFalse(state.reading.hasKey) }
        } finally { activity.pause().stop().destroy() }
    }

    @Test @Config(qualifiers = "zh-w400dp-h900dp-mdpi")
    fun rendersChineseConfigurationErrorAndExplicitNoAuthChoice() {
        val activity = Robolectric.buildActivity(ComponentActivity::class.java).setup().visible()
        val context = activity.get()
        val state = VoiceConfigState(input = VoiceServiceState(OpenAiVoiceConfig(asrEngine = VoiceEngineMode.OPENAI_COMPATIBLE)), loaded = true)
        try {
            context.setContent { Column {
                VoiceTestDirectory(state) { _, _, _, _ -> throw VoiceFailure(R.string.voice_invalid_config) }
            } }
            compose.onNodeWithText(context.getString(R.string.voice_asr_engine)).performClick()
            compose.onNodeWithText(context.getString(R.string.voice_no_auth)).assertExists()
            compose.onNodeWithText(context.getString(R.string.voice_save_config)).performClick()
            compose.onNodeWithText(context.getString(R.string.voice_invalid_config)).assertIsDisplayed()
            compose.onNodeWithText(context.getString(R.string.voice_no_auth)).performScrollTo().performClick()
            compose.onNodeWithText(context.getString(R.string.voice_api_key)).assertDoesNotExist()
        } finally { activity.pause().stop().destroy() }
    }
}

@Composable
internal fun VoiceTestDirectory(state: VoiceConfigState, canPreview: Boolean = true,
    save: suspend (VoiceService, Long, OpenAiVoiceConfig, String?) -> Unit,
) {
    var editing by remember { mutableStateOf<VoiceService?>(null) }
    val selected = editing
    if (selected == null) {
        VoiceServiceLinks(state) { editing = it }
    } else {
        VoiceServicePage(state, selected, { editing = null }, "Test", 1f, canPreview, save)
    }
}
