package io.github.bytejuno.thetacore.voice

import android.app.Application
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.layout.Column
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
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

    @Test fun replacingVoiceOwnerImmediatelyReleasesTheOldBackend() {
        val activity = Robolectric.buildActivity(ComponentActivity::class.java).setup().visible()
        var owner by mutableStateOf(Any())
        val first = owner
        val released = mutableListOf<Any>()
        try {
            activity.get().setContent {
                val current = owner
                ReleaseVoiceOnExit(current) { released.add(current) }
            }
            compose.runOnIdle { owner = Any() }
            compose.runOnIdle { assertEquals(listOf(first), released) }
        } finally { activity.pause().stop().destroy() }
        assertTrue(released.contains(owner))
    }

    @Test fun independentlySwitchesEnginesAndKeepsOrClearsSavedMaskedKey() {
        val activity = Robolectric.buildActivity(ComponentActivity::class.java).setup().visible()
        val context = activity.get()
        var state by mutableStateOf(VoiceConfigState(hasKey = true, loaded = true))
        var saved: OpenAiVoiceConfig? = null
        var replacement: String? = "not saved"
        fun text(id: Int) = context.getString(id)
        fun save() { compose.onNodeWithText(text(R.string.voice_save_config)).performScrollTo().performClick() }
        try {
            context.setContent {
                Column(Modifier.verticalScroll(rememberScrollState())) {
                    OpenAiVoiceSettingsContent(state) { config, key ->
                        saved = config; replacement = key
                        state = VoiceConfigState(config, key?.isNotEmpty() ?: state.hasKey, loaded = true)
                    }
                }
            }
            compose.onNodeWithText(text(R.string.voice_base_url)).assertDoesNotExist()
            compose.onAllNodesWithText(text(R.string.voice_engine_openai))[0].performClick()
            compose.onNodeWithText(text(R.string.voice_base_url)).assertExists()
            compose.onNodeWithText(text(R.string.voice_key_retained)).assertExists()
            save()
            compose.runOnIdle {
                assertEquals(VoiceEngineMode.OPENAI_COMPATIBLE, saved!!.asrEngine)
                assertEquals(VoiceEngineMode.SYSTEM, saved!!.ttsEngine)
                assertNull(replacement)
            }
            compose.onAllNodesWithText(text(R.string.voice_engine_openai))[1].performScrollTo().performClick()
            compose.onNodeWithText(text(R.string.voice_api_key)).performScrollTo().performTextInput("new-key")
            compose.onNodeWithText(text(R.string.voice_api_key)).assert(SemanticsMatcher.keyIsDefined(SemanticsProperties.Password))
            save()
            compose.runOnIdle {
                assertEquals(VoiceEngineMode.OPENAI_COMPATIBLE, saved!!.ttsEngine)
                assertEquals("new-key", replacement)
            }
            compose.onNodeWithText(text(R.string.voice_clear_key)).performScrollTo().performClick()
            compose.onNodeWithText(text(R.string.voice_key_will_clear)).assertExists()
            save()
            compose.runOnIdle { assertEquals("", replacement) }
            compose.onAllNodesWithText(text(R.string.voice_engine_system))[0].performScrollTo().performClick()
            compose.onAllNodesWithText(text(R.string.voice_engine_system))[1].performScrollTo().performClick()
            compose.onNodeWithText(text(R.string.voice_base_url)).assertDoesNotExist()
            save()
            compose.runOnIdle { assertEquals(VoiceEngineMode.SYSTEM, saved!!.asrEngine); assertEquals(VoiceEngineMode.SYSTEM, saved!!.ttsEngine) }
        } finally { activity.pause().stop().destroy() }
    }

    @Test @Config(qualifiers = "zh-w400dp-h900dp-mdpi")
    fun rendersChineseConfigurationErrorAndExplicitNoAuthChoice() {
        val activity = Robolectric.buildActivity(ComponentActivity::class.java).setup().visible()
        val context = activity.get()
        val state = VoiceConfigState(OpenAiVoiceConfig(asrEngine = VoiceEngineMode.OPENAI_COMPATIBLE), loaded = true)
        try {
            context.setContent { Column(Modifier.verticalScroll(rememberScrollState())) {
                OpenAiVoiceSettingsContent(state, failure = R.string.voice_invalid_config) { _, _ -> }
            } }
            compose.onNodeWithText(context.getString(R.string.voice_no_auth)).assertExists()
            compose.onNodeWithText(context.getString(R.string.voice_invalid_config)).performScrollTo().assertIsDisplayed()
            compose.onNodeWithText(context.getString(R.string.voice_no_auth)).performScrollTo().performClick()
            compose.onNodeWithText(context.getString(R.string.voice_api_key)).assertDoesNotExist()
        } finally { activity.pause().stop().destroy() }
    }
}
