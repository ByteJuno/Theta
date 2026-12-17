package io.github.bytejuno.thetacore.voice

import io.github.bytejuno.thetacore.ui.theme.ThetaTextField
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.Alignment
import androidx.compose.ui.res.painterResource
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
import io.github.bytejuno.thetacore.ui.theme.ThetaFilterChip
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
internal fun OpenAiVoiceSettings(state: VoiceConfigState, onOpen: () -> Unit,
    sample: String, rate: Float, canPreview: Boolean) {
    val context = LocalContext.current.applicationContext
    val store = remember(context) { OpenAiVoiceConfigStore.forContext(context) }
    OpenAiVoiceSettingsContent(state, onOpen, sample, rate, canPreview) { service, revision, config, replacement ->
        withContext(Dispatchers.IO) { store.save(service, config, replacement, revision) }
    }
}

@Composable
internal fun OpenAiVoiceSettingsContent(state: VoiceConfigState, onOpen: () -> Unit = {},
    sample: String? = null, rate: Float = 1f, canPreview: Boolean = true,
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
        val profiles = remember(service) { state.readingProfiles }
        VoiceServiceSheet(service, initial, profiles, sample ?: strings.get(R.string.system_settings_voice_sample),
            rate, canPreview, close = { editing = null }) { config, replacement ->
            save(service, initial.revision, config, replacement)
        }
    }
}

private val VoiceService.title: Int
    get() = if (this == VoiceService.INPUT) R.string.voice_asr_engine else R.string.voice_tts_engine

@Composable
private fun VoiceServiceSheet(service: VoiceService, initial: VoiceServiceState,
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
        if (picking) picking = false else close()
    }
    ThetaBottomSheet(onDismissRequest = ::back, skipPartiallyExpanded = true) {
        Column(Modifier.fillMaxWidth().navigationBarsPadding().imePadding()
            .padding(horizontal = if (tokens.hyper) 0.dp else tokens.pageInset),
            verticalArrangement = Arrangement.spacedBy(12.dp)) {
            if (picking) {
                VoiceDirectory(config, preview, ::back) { id ->
                    back()
                    config = config.copy(ttsVoice = id)
                }
                return@Column
            }
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Text(strings.get(service.title), Modifier.weight(1f).padding(start = tokens.pageInset),
                    style = MaterialTheme.typography.titleLarge)
                if (service == VoiceService.READING && remote) {
                    val playing = preview.reader.current != null
                    ThetaSecondaryButton(enabled = canPreview && !saving, onClick = { preview.toggle(config.ttsVoice) }) {
                        Icon(painterResource(if (playing) R.drawable.ic_chat_stop else R.drawable.ic_chat_speaker),
                            null, Modifier.size(18.dp))
                        Spacer(Modifier.width(6.dp))
                        Text(strings.get(if (playing) R.string.voice_stop_read else R.string.speech_preview))
                    }
                }
            }
            Column(Modifier.weight(1f, fill = false).verticalScroll(scroll),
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
                    SettingsSectionTitle(strings.get(if (service == VoiceService.INPUT || engine == VoiceEngineMode.OPENAI_COMPATIBLE)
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
                                ThetaTextField(value = key, onValueChange = { key = it; clearKey = false },
                                    modifier = Modifier.fillMaxWidth(), enabled = !saving, singleLine = true,
                                    label = { Text(strings.get(R.string.voice_api_key)) },
                                    visualTransformation = PasswordVisualTransformation(),
                                    supportingText = { Text(strings.get(if (clearKey) R.string.voice_key_will_clear
                                        else if (draft.hasKey) R.string.voice_key_retained else R.string.voice_key_required)) })
                                if (draft.hasKey && !clearKey) ThetaSecondaryButton(enabled = !saving, onClick = {
                                    key = ""
                                    clearKey = true
                                }) { Text(strings.get(R.string.voice_clear_key)) }
                            }
                            if (service == VoiceService.INPUT) {
                                VoiceConfigField(config.asrModel, R.string.voice_asr_model, !saving) { config = config.copy(asrModel = it) }
                                VoiceConfigField(config.asrLanguage, R.string.voice_asr_language, !saving) { config = config.copy(asrLanguage = it) }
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
    if (service == VoiceService.READING) {
        Column(Modifier.fillMaxWidth().padding(8.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            VoiceEngineMode.entries.chunked(2).forEach { engines ->
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    engines.forEach { engine ->
                        val label = when (engine) {
                            VoiceEngineMode.SYSTEM -> R.string.speech_system
                            VoiceEngineMode.OPENAI_COMPATIBLE -> R.string.speech_openai
                            VoiceEngineMode.MINIMAX -> R.string.speech_minimax
                            VoiceEngineMode.GEMINI -> R.string.speech_gemini
                        }
                        ThetaFilterChip(selected == engine, { change(engine) }, strings.get(label),
                            modifier = Modifier.weight(1f), enabled = enabled)
                    }
                }
            }
        }
        return
    }
    SettingsRadioRow(label = strings.get(R.string.voice_engine_system), selected = selected == VoiceEngineMode.SYSTEM, enabled = enabled,
        onClick = { if (enabled) change(VoiceEngineMode.SYSTEM) })
    SettingsCardDivider()
    SettingsRadioRow(label = strings.get(R.string.voice_engine_openai), selected = selected == VoiceEngineMode.OPENAI_COMPATIBLE, enabled = enabled,
        onClick = { if (enabled) change(VoiceEngineMode.OPENAI_COMPATIBLE) })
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
private fun VoiceConfigField(value: String, label: Int, enabled: Boolean, change: (String) -> Unit) {
    val strings = uiStrings()
    ThetaTextField(value = value, onValueChange = change, enabled = enabled, singleLine = true,
        label = { Text(strings.get(label)) }, modifier = Modifier.fillMaxWidth())
}
