package io.github.bytejuno.thetacore.voice

import io.github.bytejuno.thetacore.ui.theme.ThetaTextField
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import io.github.bytejuno.thetacore.R
import io.github.bytejuno.thetacore.settings.SettingsCard
import io.github.bytejuno.thetacore.settings.SettingsCardDivider
import io.github.bytejuno.thetacore.settings.SettingsRadioRow
import io.github.bytejuno.thetacore.settings.SettingsSectionTitle
import io.github.bytejuno.thetacore.settings.SettingsSwitchRow
import io.github.bytejuno.thetacore.ui.theme.ThetaSecondaryButton
import io.github.bytejuno.thetacore.ui.theme.ThetaPrimaryButton
import io.github.bytejuno.thetacore.ui.theme.LocalThetaThemeTokens
import io.github.bytejuno.thetacore.uiStrings
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@Composable
internal fun remoteVoiceState(): VoiceConfigState {
    val context = LocalContext.current.applicationContext
    val store = remember(context) { OpenAiVoiceConfigStore.forContext(context) }
    LaunchedEffect(store) { withContext(Dispatchers.IO) { store.refresh() } }
    return store.state.collectAsState().value
}

@Composable
internal fun OpenAiVoiceSettings(state: VoiceConfigState) {
    val context = LocalContext.current.applicationContext
    val store = remember(context) { OpenAiVoiceConfigStore.forContext(context) }
    val scope = rememberCoroutineScope()
    var failure by remember { mutableStateOf<Int?>(null) }
    var saving by remember { mutableStateOf(false) }
    OpenAiVoiceSettingsContent(state, saving, failure) { config, replacement ->
        saving = true
        scope.launch {
            try {
                withContext(Dispatchers.IO) { store.save(config, replacement) }
                failure = null
            } catch (error: VoiceFailure) { failure = error.resource }
            finally { saving = false }
        }
    }
}

@Composable
internal fun OpenAiVoiceSettingsContent(state: VoiceConfigState, saving: Boolean = false, failure: Int? = null,
    save: (OpenAiVoiceConfig, String?) -> Unit) {
    val strings = uiStrings()
    val tokens = LocalThetaThemeTokens.current
    val empty = strings.get(R.string.voice_empty_value)
    var config by remember(state) { mutableStateOf(state.config) }
    // Credentials must never enter saved-instance state or be read back into an editable field.
    var key by remember(state) { mutableStateOf(empty) }
    var clearKey by remember(state) { mutableStateOf(false) }
    val enabled = state.loaded && state.error == null && !saving
    SettingsSectionTitle(strings.get(R.string.voice_engines_title))
    SettingsCard {
        Text(strings.get(R.string.voice_asr_engine), Modifier.padding(horizontal = tokens.pageInset, vertical = 10.dp),
            style = MaterialTheme.typography.titleSmall)
        EngineChoices(config.asrEngine, enabled) { config = config.copy(asrEngine = it) }
        SettingsCardDivider(insetStart = 0.dp)
        Text(strings.get(R.string.voice_tts_engine), Modifier.padding(horizontal = tokens.pageInset, vertical = 10.dp),
            style = MaterialTheme.typography.titleSmall)
        EngineChoices(config.ttsEngine, enabled) { config = config.copy(ttsEngine = it) }
    }
    if (config.remote) {
        SettingsSectionTitle(strings.get(R.string.batch_d_voice_connection))
        SettingsCard {
            SettingsSwitchRow(title = strings.get(R.string.voice_no_auth),
                subtitle = strings.get(R.string.voice_no_auth_hint), checked = config.noAuth, enabled = enabled,
                onCheckedChange = { if (enabled) config = config.copy(noAuth = it) })
            SettingsCardDivider(insetStart = 0.dp)
            Column(Modifier.fillMaxWidth().padding(horizontal = tokens.pageInset, vertical = 12.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp)) {
                VoiceConfigField(config.baseUrl, R.string.voice_base_url, enabled) { config = config.copy(baseUrl = it) }
                if (!config.noAuth) {
                    ThetaTextField(value = key, onValueChange = { key = it; clearKey = false },
                        modifier = Modifier.fillMaxWidth(), enabled = enabled, singleLine = true,
                        label = { Text(strings.get(R.string.voice_api_key)) },
                        visualTransformation = PasswordVisualTransformation(),
                        supportingText = { Text(strings.get(if (state.hasKey && !clearKey) R.string.voice_key_retained else R.string.voice_key_required)) })
                    if (state.hasKey) ThetaSecondaryButton(enabled = enabled, onClick = { key = empty; clearKey = true }) {
                        Text(strings.get(if (clearKey) R.string.voice_key_will_clear else R.string.voice_clear_key))
                    }
                }
                if (config.asrEngine == VoiceEngineMode.OPENAI_COMPATIBLE) {
                    VoiceConfigField(config.asrModel, R.string.voice_asr_model, enabled) { config = config.copy(asrModel = it) }
                    VoiceConfigField(config.asrLanguage, R.string.voice_asr_language, enabled) { config = config.copy(asrLanguage = it) }
                }
                if (config.ttsEngine == VoiceEngineMode.OPENAI_COMPATIBLE) {
                    VoiceConfigField(config.ttsModel, R.string.voice_tts_model, enabled) { config = config.copy(ttsModel = it) }
                    VoiceConfigField(config.ttsVoice, R.string.voice_tts_voice, enabled) { config = config.copy(ttsVoice = it) }
                }
            }
        }
    }
    (failure ?: state.error)?.let { Text(strings.get(it), color = MaterialTheme.colorScheme.error) }
    // Keep a way to commit a pending switch back to System without showing remote fields.
    if (config.remote || config != state.config) {
        ThetaPrimaryButton(modifier = Modifier.fillMaxWidth(), enabled = enabled, onClick = {
            save(config, if (clearKey || key.isNotEmpty()) key else null)
        }) { Text(strings.get(R.string.voice_save_config)) }
    }
}

@Composable
private fun EngineChoices(selected: VoiceEngineMode, enabled: Boolean, change: (VoiceEngineMode) -> Unit) {
    val strings = uiStrings()
    SettingsRadioRow(label = strings.get(R.string.voice_engine_system), selected = selected == VoiceEngineMode.SYSTEM, enabled = enabled,
        onClick = { if (enabled) change(VoiceEngineMode.SYSTEM) })
    SettingsCardDivider()
    SettingsRadioRow(label = strings.get(R.string.voice_engine_openai), selected = selected == VoiceEngineMode.OPENAI_COMPATIBLE, enabled = enabled,
        onClick = { if (enabled) change(VoiceEngineMode.OPENAI_COMPATIBLE) })
}

@Composable
private fun VoiceConfigField(value: String, label: Int, enabled: Boolean, change: (String) -> Unit) {
    val strings = uiStrings()
    ThetaTextField(value = value, onValueChange = change, enabled = enabled, singleLine = true,
        label = { Text(strings.get(label)) }, modifier = Modifier.fillMaxWidth())
}
