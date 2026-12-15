package io.github.bytejuno.thetacore.voice

import io.github.bytejuno.thetacore.ui.theme.ThetaTextField
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import io.github.bytejuno.thetacore.R
import io.github.bytejuno.thetacore.settings.SettingsCard
import io.github.bytejuno.thetacore.settings.SettingsCardDivider
import io.github.bytejuno.thetacore.settings.SettingsLink
import io.github.bytejuno.thetacore.settings.SettingsHintText
import io.github.bytejuno.thetacore.settings.SettingsRadioRow
import io.github.bytejuno.thetacore.settings.SettingsSectionTitle
import io.github.bytejuno.thetacore.settings.SettingsSwitchRow
import io.github.bytejuno.thetacore.ui.theme.ThetaBottomSheet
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
internal fun OpenAiVoiceSettings(state: VoiceConfigState, onOpen: () -> Unit) {
    val context = LocalContext.current.applicationContext
    val store = remember(context) { OpenAiVoiceConfigStore.forContext(context) }
    OpenAiVoiceSettingsContent(state, onOpen) { service, revision, config, replacement ->
        withContext(Dispatchers.IO) { store.save(service, config, replacement, revision) }
    }
}

@Composable
internal fun OpenAiVoiceSettingsContent(state: VoiceConfigState, onOpen: () -> Unit = {},
    save: suspend (VoiceService, Long, OpenAiVoiceConfig, String?) -> Unit,
) {
    val strings = uiStrings()
    var editing by remember { mutableStateOf<VoiceService?>(null) }
    SettingsSectionTitle(strings.get(R.string.voice_engines_title))
    SettingsCard {
        VoiceService.entries.forEachIndexed { index, service ->
            if (index > 0) SettingsCardDivider()
            val config = state[service].config
            val available = state.loaded && state.error == null
            val summary = if (!available) null else if (config.engine(service) == VoiceEngineMode.SYSTEM)
                strings.get(R.string.voice_engine_system)
            else if (service == VoiceService.INPUT) config.asrModel
            else strings.get(R.string.voice_reading_service_summary, config.ttsModel, config.ttsVoice)
            SettingsLink(strings.get(service.title), summary, enabled = available, onClick = {
                onOpen()
                editing = service
            })
        }
    }
    state.error?.let { SettingsHintText(strings.get(it)) }
    editing?.let { service ->
        // Keep the original revision while editing so changes from another window cannot be lost.
        val initial = remember(service) { state[service] }
        VoiceServiceSheet(service, initial, close = { editing = null }) { config, replacement ->
            save(service, initial.revision, config, replacement)
        }
    }
}

private val VoiceService.title: Int
    get() = if (this == VoiceService.INPUT) R.string.voice_asr_engine else R.string.voice_tts_engine

@Composable
private fun VoiceServiceSheet(service: VoiceService, initial: VoiceServiceState, close: () -> Unit,
    save: suspend (OpenAiVoiceConfig, String?) -> Unit,
) {
    val strings = uiStrings()
    val tokens = LocalThetaThemeTokens.current
    val scope = rememberCoroutineScope()
    var config by remember(service, initial) { mutableStateOf(initial.config) }
    // Keep credentials out of saved-instance state and never populate the field from disk.
    var key by remember(service, initial) { mutableStateOf("") }
    var clearKey by remember(service, initial) { mutableStateOf(false) }
    var failure by remember { mutableStateOf<Int?>(null) }
    var saving by remember { mutableStateOf(false) }
    val remote = config.engine(service) == VoiceEngineMode.OPENAI_COMPATIBLE
    ThetaBottomSheet(onDismissRequest = { if (!saving) close() }, skipPartiallyExpanded = true) {
        Column(Modifier.fillMaxWidth().navigationBarsPadding().imePadding()
            .padding(horizontal = if (tokens.hyper) 0.dp else tokens.pageInset),
            verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Text(strings.get(service.title), Modifier.padding(horizontal = tokens.pageInset),
                style = MaterialTheme.typography.titleLarge)
            Column(Modifier.weight(1f, fill = false).verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(12.dp)) {
                SettingsCard {
                    EngineChoices(config.engine(service), !saving) { config = config.withEngine(service, it) }
                }
                if (remote) {
                    SettingsSectionTitle(strings.get(R.string.batch_d_voice_connection))
                    SettingsCard {
                        SettingsSwitchRow(title = strings.get(R.string.voice_no_auth),
                            subtitle = strings.get(R.string.voice_no_auth_hint), checked = config.noAuth, enabled = !saving,
                            onCheckedChange = { config = config.copy(noAuth = it) })
                        SettingsCardDivider()
                        Column(Modifier.fillMaxWidth().padding(horizontal = tokens.pageInset, vertical = 12.dp),
                            verticalArrangement = Arrangement.spacedBy(10.dp)) {
                            VoiceConfigField(config.baseUrl, R.string.voice_base_url, !saving) { config = config.copy(baseUrl = it) }
                            if (!config.noAuth) {
                                ThetaTextField(value = key, onValueChange = { key = it; clearKey = false },
                                    modifier = Modifier.fillMaxWidth(), enabled = !saving, singleLine = true,
                                    label = { Text(strings.get(R.string.voice_api_key)) },
                                    visualTransformation = PasswordVisualTransformation(),
                                    supportingText = { Text(strings.get(if (clearKey) R.string.voice_key_will_clear
                                        else if (initial.hasKey) R.string.voice_key_retained else R.string.voice_key_required)) })
                                if (initial.hasKey && !clearKey) ThetaSecondaryButton(enabled = !saving, onClick = {
                                    key = ""
                                    clearKey = true
                                }) { Text(strings.get(R.string.voice_clear_key)) }
                            }
                            if (service == VoiceService.INPUT) {
                                VoiceConfigField(config.asrModel, R.string.voice_asr_model, !saving) { config = config.copy(asrModel = it) }
                                VoiceConfigField(config.asrLanguage, R.string.voice_asr_language, !saving) { config = config.copy(asrLanguage = it) }
                            } else {
                                VoiceConfigField(config.ttsModel, R.string.voice_tts_model, !saving) { config = config.copy(ttsModel = it) }
                                VoiceConfigField(config.ttsVoice, R.string.voice_tts_voice, !saving) { config = config.copy(ttsVoice = it) }
                            }
                        }
                    }
                }
            }
            failure?.let { Text(strings.get(it), Modifier.padding(horizontal = tokens.pageInset), color = MaterialTheme.colorScheme.error) }
            Column(Modifier.fillMaxWidth().padding(bottom = 12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                ThetaPrimaryButton(modifier = Modifier.fillMaxWidth(), enabled = !saving, onClick = {
                    saving = true
                    failure = null
                    scope.launch {
                        try {
                            save(config, if (clearKey || key.isNotEmpty()) key else null)
                            close()
                        } catch (error: VoiceFailure) { failure = error.resource }
                        finally { saving = false }
                    }
                }) { Text(strings.get(R.string.voice_save_config)) }
                ThetaSecondaryButton(modifier = Modifier.fillMaxWidth(), enabled = !saving, onClick = close) {
                    Text(strings.get(R.string.cancel))
                }
            }
        }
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
