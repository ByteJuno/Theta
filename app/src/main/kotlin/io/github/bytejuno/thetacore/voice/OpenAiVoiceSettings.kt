package io.github.bytejuno.thetacore.voice

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import io.github.bytejuno.thetacore.R
import io.github.bytejuno.thetacore.settings.SettingsCard
import io.github.bytejuno.thetacore.settings.SettingsCardDivider
import io.github.bytejuno.thetacore.settings.SettingsChoiceTiles
import io.github.bytejuno.thetacore.settings.SettingsHintText
import io.github.bytejuno.thetacore.settings.SettingsLink
import io.github.bytejuno.thetacore.settings.SettingsSectionTitle
import io.github.bytejuno.thetacore.settings.SettingsSwitchRow
import io.github.bytejuno.thetacore.settings.ToolsPage
import io.github.bytejuno.thetacore.settings.settingsContentInset
import io.github.bytejuno.thetacore.ui.theme.LocalThetaThemeTokens
import io.github.bytejuno.thetacore.ui.theme.ThetaFilterChip
import io.github.bytejuno.thetacore.ui.theme.ThetaPrimaryButton
import io.github.bytejuno.thetacore.ui.theme.ThetaSecondaryButton
import io.github.bytejuno.thetacore.ui.theme.ThetaSecretTextField
import io.github.bytejuno.thetacore.ui.theme.ThetaTextField
import io.github.bytejuno.thetacore.ui.theme.thetaIconPainter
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
internal fun VoiceServiceEditor(state: VoiceConfigState, service: VoiceService, close: () -> Unit,
    sample: String, rate: Float, canPreview: Boolean) {
    val context = LocalContext.current.applicationContext
    val store = remember(context) { OpenAiVoiceConfigStore.forContext(context) }
    VoiceServicePage(state, service, close, sample, rate, canPreview) { target, revision, config, replacement ->
        withContext(Dispatchers.IO) { store.save(target, config, replacement, revision) }
    }
}

@Composable
internal fun VoiceServiceLinks(state: VoiceConfigState, open: (VoiceService) -> Unit) {
    val strings = uiStrings()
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
            SettingsLink(strings.get(service.title), summary, enabled = available) { open(service) }
        }
    }
    state.error?.let { SettingsHintText(strings.get(it)) }
}

@Composable
internal fun VoiceServicePage(state: VoiceConfigState, service: VoiceService, close: () -> Unit,
    sample: String, rate: Float, canPreview: Boolean,
    save: suspend (VoiceService, Long, OpenAiVoiceConfig, String?) -> Unit,
) {
    // Hold the revision and credentials seen when opening this page until save or cancel.
    val initial = remember(service) { state[service] }
    val profiles = remember(service) { if (service == VoiceService.INPUT) state.inputProfiles else state.readingProfiles }
    VoiceServiceForm(service, initial, profiles, sample, rate, canPreview, close) { config, replacement ->
        save(service, initial.revision, config, replacement)
    }
}

private val VoiceService.title: Int
    get() = if (this == VoiceService.INPUT) R.string.voice_asr_engine else R.string.voice_tts_engine

@Composable
private fun VoiceServiceForm(service: VoiceService, initial: VoiceServiceState,
    profiles: Map<VoiceEngineMode, VoiceServiceState>, sample: String, rate: Float, canPreview: Boolean, close: () -> Unit,
    save: suspend (OpenAiVoiceConfig, String?) -> Unit,
) {
    val strings = uiStrings()
    val tokens = LocalThetaThemeTokens.current
    val scope = rememberCoroutineScope()
    val drafts = remember(service, initial) { VoiceDrafts(service, initial, profiles) }
    val draft = drafts.current
    var config by draft.config
    var key by draft.key
    var clearKey by draft.clearKey
    val engine = config.engine(service)
    val context = LocalContext.current.applicationContext
    val store = remember(context) { OpenAiVoiceConfigStore.forContext(context) }
    var picking by remember { mutableStateOf(false) }
    var testing by remember { mutableStateOf(false) }
    val replacement = draft.replacement()
    val preview = remember(context, config, replacement, initial, canPreview, sample, rate) {
        VoicePreview(context, store, initial.revision, config, replacement, sample, rate, canPreview)
    }
    ReleaseVoiceOnExit(preview, preview.reader::close, onPause = true)
    var failure by remember { mutableStateOf<Int?>(null) }
    var saving by remember { mutableStateOf(false) }
    val remote = engine != VoiceEngineMode.SYSTEM
    val scroll = rememberScrollState()
    fun back() {
        if (saving) return
        preview.reader.close()
        when {
            testing -> testing = false
            picking -> picking = false
            else -> close()
        }
    }
    val title = when {
        testing -> R.string.dictation_trial_title
        picking -> R.string.speech_voices
        else -> service.title
    }
    ToolsPage(strings.get(title), ::back, actions = {}, canGoBack = !saving) {
        Column(Modifier.fillMaxSize().imePadding().padding(horizontal = settingsContentInset()),
            verticalArrangement = Arrangement.spacedBy(12.dp)) {
            if (testing) {
                DictationTrial(config) {
                    if (engine == VoiceEngineMode.SYSTEM) SystemDictation(context)
                    else remoteDictation(config) { store.preview(config, replacement, initial.revision, VoiceService.INPUT) }
                }
                return@Column
            }
            if (picking) {
                VoiceDirectory(config, preview) { id ->
                    back()
                    config = config.copy(ttsVoice = id)
                }
                return@Column
            }
            if (service == VoiceService.INPUT || remote) Row(Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.End, verticalAlignment = Alignment.CenterVertically) {
                if (service == VoiceService.INPUT) {
                    ThetaSecondaryButton(enabled = !saving, onClick = { testing = true }) {
                        Text(strings.get(R.string.dictation_trial))
                    }
                } else if (remote) {
                    val playing = preview.reader.current != null
                    ThetaSecondaryButton(enabled = canPreview && !saving, onClick = { preview.toggle(config.ttsVoice) }) {
                        Icon(thetaIconPainter(if (playing) R.drawable.ic_chat_stop else R.drawable.ic_chat_speaker),
                            null, Modifier.size(18.dp))
                        Spacer(Modifier.width(6.dp))
                        Text(strings.get(if (playing) R.string.voice_stop_read else R.string.speech_preview))
                    }
                }
            }
            Column(Modifier.weight(1f).verticalScroll(scroll),
                verticalArrangement = Arrangement.spacedBy(12.dp)) {
                SettingsCard {
                    EngineChoices(service, engine, !saving) {
                        failure = null
                        drafts.select(it)
                    }
                }
                if (remote) {
                    if (service == VoiceService.READING) {
                        ReadingFields(config, !saving, { preview.reader.close(); picking = true }) { config = it }
                        if (!canPreview) SettingsHintText(strings.get(R.string.speech_preview_off))
                    }
                    if (service == VoiceService.INPUT) RecognitionFields(config, !saving) { config = it }
                    SettingsSectionTitle(strings.get(if (engine == VoiceEngineMode.OPENAI_COMPATIBLE)
                        R.string.batch_d_voice_connection else R.string.speech_connection))
                    SettingsCard {
                        SettingsSwitchRow(title = strings.get(R.string.voice_no_auth),
                            subtitle = strings.get(R.string.voice_no_auth_hint), checked = config.noAuth, enabled = !saving,
                            onCheckedChange = { config = config.copy(noAuth = it) })
                        SettingsCardDivider()
                        Column(Modifier.fillMaxWidth().padding(horizontal = tokens.pageInset, vertical = 12.dp),
                            verticalArrangement = Arrangement.spacedBy(10.dp)) {
                            VoiceConfigField(config.baseUrl, R.string.voice_base_url, !saving) {
                                if (config.baseUrl != it) key = ""
                                config = config.copy(baseUrl = it)
                            }
                            if (!config.noAuth) {
                                var keyVisible by remember(engine) { mutableStateOf(false) }
                                ThetaSecretTextField(
                                    value = key,
                                    onValueChange = { key = it; clearKey = false },
                                    visible = keyVisible,
                                    onToggleVisible = { keyVisible = !keyVisible },
                                    toggleDescription = strings.get(if (keyVisible) R.string.provider_key_hide else R.string.provider_key_show),
                                    modifier = Modifier.fillMaxWidth(),
                                    enabled = !saving,
                                    label = { Text(strings.get(R.string.voice_api_key)) },
                                    supportingText = { Text(strings.get(if (clearKey) R.string.voice_key_will_clear
                                        else if (draft.hasKey) R.string.voice_key_retained else R.string.voice_key_required)) },
                                )
                                if (draft.hasKey && !clearKey) ThetaSecondaryButton(enabled = !saving, onClick = {
                                    key = ""
                                    clearKey = true
                                }) { Text(strings.get(R.string.voice_clear_key)) }
                            }
                        }
                    }
                }
            }
            (failure ?: preview.error)?.let { Text(strings.get(it), Modifier.padding(horizontal = tokens.pageInset), color = MaterialTheme.colorScheme.error) }
            Row(Modifier.fillMaxWidth().padding(bottom = 12.dp), horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically) {
                ThetaSecondaryButton(enabled = !saving, onClick = ::back) { Text(strings.get(R.string.cancel)) }
                ThetaPrimaryButton(modifier = Modifier.weight(1f), enabled = !saving, onClick = {
                    preview.reader.close()
                    saving = true
                    failure = null
                    scope.launch {
                        try {
                            save(config, replacement)
                            close()
                        } catch (error: VoiceFailure) { failure = error.resource }
                        finally { saving = false }
                    }
                }) { Text(strings.get(R.string.voice_save_config)) }
            }
        }
    }
}

@Composable
private fun EngineChoices(service: VoiceService, selected: VoiceEngineMode, enabled: Boolean, change: (VoiceEngineMode) -> Unit) {
    val strings = uiStrings()
    val choices = service.modes.map { engine ->
        val label = when (engine) {
            VoiceEngineMode.SYSTEM -> if (service == VoiceService.INPUT) R.string.dictation_system else R.string.speech_system
            VoiceEngineMode.OPENAI_COMPATIBLE -> R.string.speech_openai
            VoiceEngineMode.MINIMAX -> R.string.speech_minimax
            VoiceEngineMode.GEMINI -> R.string.speech_gemini
            VoiceEngineMode.DEEPSEEK -> if (service == VoiceService.INPUT) R.string.live_deepseek else R.string.reading_deepseek
            VoiceEngineMode.DOUBAO_TTS -> R.string.reading_doubao
            VoiceEngineMode.DOUBAO_TTS_V3 -> R.string.reading_doubao3
            VoiceEngineMode.QWEN_REALTIME -> R.string.live_qwen
            VoiceEngineMode.DOUBAO_REALTIME -> R.string.live_doubao
            VoiceEngineMode.QWEN_FLASH -> R.string.dictation_qwen
            VoiceEngineMode.MIMO -> R.string.dictation_mimo
        }
        engine to strings.get(label)
    }
    SettingsChoiceTiles(choices, selected, enabled, minimum = 126.dp, onSelect = change)
}

@Composable
private fun ReadingFields(config: OpenAiVoiceConfig, enabled: Boolean, pick: () -> Unit, change: (OpenAiVoiceConfig) -> Unit) {
    val strings = uiStrings()
    val inset = LocalThetaThemeTokens.current.pageInset
    SettingsCard {
        SettingsLink(strings.get(R.string.speech_voices), null, enabled = enabled, onClick = pick)
        Column(Modifier.fillMaxWidth().padding(horizontal = inset).padding(bottom = 12.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)) {
            VoiceConfigField(config.ttsVoice, R.string.voice_tts_voice, enabled) { change(config.copy(ttsVoice = it)) }
            if (config.supportsStyle) ThetaTextField(value = config.style,
                onValueChange = { change(config.copy(style = it.take(500))) }, enabled = enabled,
                modifier = Modifier.fillMaxWidth(), maxLines = 3, label = { Text(strings.get(R.string.speech_style)) })
        }
    }
    if (config.ttsEngine == VoiceEngineMode.DEEPSEEK) return
    SettingsCard {
        Column(Modifier.fillMaxWidth().padding(horizontal = inset, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)) {
            VoiceConfigField(config.ttsModel, R.string.voice_tts_model, enabled) { change(config.copy(ttsModel = it)) }
            FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                readingModels(config.ttsEngine).forEach { model ->
                    ThetaFilterChip(config.ttsModel == model, { change(config.copy(ttsModel = model)) }, model, enabled = enabled)
                }
            }
        }
    }
}

@Composable
internal fun VoiceConfigField(value: String, label: Int, enabled: Boolean, change: (String) -> Unit) {
    val strings = uiStrings()
    ThetaTextField(value = value, onValueChange = change, enabled = enabled, singleLine = true,
        label = { Text(strings.get(label)) }, modifier = Modifier.fillMaxWidth())
}
