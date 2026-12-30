package io.github.bytejuno.thetacore.voice

import android.Manifest
import android.content.pm.PackageManager
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import io.github.bytejuno.thetacore.R
import io.github.bytejuno.thetacore.settings.*
import io.github.bytejuno.thetacore.ui.theme.*
import io.github.bytejuno.thetacore.uiStrings

@Composable
internal fun RecognitionFields(config: OpenAiVoiceConfig, enabled: Boolean, change: (OpenAiVoiceConfig) -> Unit) {
    val strings = uiStrings()
    val inset = LocalThetaThemeTokens.current.pageInset
    SettingsCard {
        Column(Modifier.fillMaxWidth().padding(horizontal = inset, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)) {
            if (config.asrEngine == VoiceEngineMode.DEEPSEEK) {
                SettingsHintText(strings.get(R.string.live_deepseek_hint))
                return@Column
            }
            if (config.asrEngine.realtime) SettingsHintText(strings.get(R.string.live_voice_hint))
            val modelLabel = when (config.asrEngine) {
                VoiceEngineMode.DOUBAO_REALTIME -> R.string.live_resource
                VoiceEngineMode.OPENAI_COMPATIBLE -> R.string.voice_asr_model
                else -> R.string.dictation_model
            }
            VoiceConfigField(config.asrModel, modelLabel, enabled) { change(config.copy(asrModel = it)) }
            if (config.asrEngine == VoiceEngineMode.DOUBAO_REALTIME) return@Column
            if (config.asrEngine != VoiceEngineMode.MIMO) {
                VoiceConfigField(config.asrLanguage, R.string.voice_asr_language, enabled) { change(config.copy(asrLanguage = it)) }
            } else Text(strings.get(R.string.dictation_language), style = MaterialTheme.typography.bodyMedium)
            FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                for ((code, label) in recognitionLanguages) {
                    ThetaFilterChip(config.asrLanguage == code, { change(config.copy(asrLanguage = code)) },
                        strings.get(label), enabled = enabled)
                }
            }
            if (config.asrEngine != VoiceEngineMode.MIMO && !config.asrEngine.realtime) {
                ThetaTextField(value = config.recognitionContext, onValueChange = { change(config.copy(recognitionContext = it.take(1000))) },
                    modifier = Modifier.fillMaxWidth(), enabled = enabled, maxLines = 3,
                    label = { Text(strings.get(R.string.dictation_context)) })
            }
        }
        SettingsCardDivider()
        SettingsSwitchRow(title = strings.get(R.string.file_voice_review), subtitle = strings.get(R.string.file_voice_review_hint),
            checked = config.reviewTranscript, enabled = enabled, onCheckedChange = { change(config.copy(
                reviewTranscript = it, assistantSilenceMs = if (it) 0 else config.assistantSilenceMs)) })
        SettingsCardDivider()
        SettingsSwitchRow(title = strings.get(R.string.dictation_proofread),
            subtitle = strings.get(R.string.dictation_proofread_hint), checked = config.autoProofread,
            enabled = enabled, onCheckedChange = { change(config.copy(autoProofread = it)) })
        SettingsCardDivider()
        SettingsSwitchRow(title = strings.get(R.string.live_silence), subtitle = strings.get(R.string.live_silence_hint),
            checked = config.stopOnSilence, enabled = enabled, onCheckedChange = { change(config.copy(stopOnSilence = it)) })
        if (config.asrEngine.realtime) {
            SettingsCardDivider()
            Column(Modifier.fillMaxWidth().padding(horizontal = inset, vertical = 12.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(strings.get(R.string.live_assistant_send), style = MaterialTheme.typography.titleSmall)
                SettingsHintText(strings.get(R.string.live_assistant_send_hint))
                FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    for (ms in assistantPauseOptions) {
                        val label = if (ms == 0) strings.get(R.string.live_assistant_off) else
                            strings.get(R.string.live_assistant_duration, java.text.NumberFormat.getNumberInstance().format(ms / 1000.0))
                        ThetaFilterChip(config.pauseSendMs == ms, { change(config.copy(assistantSilenceMs = ms)) },
                            label, enabled = enabled && !config.reviewTranscript)
                    }
                }
            }
        }
        if (config.asrEngine == VoiceEngineMode.QWEN_FLASH) {
            SettingsCardDivider()
            SettingsSwitchRow(title = strings.get(R.string.dictation_numbers), subtitle = strings.get(R.string.dictation_numbers_hint),
                checked = config.normalizeNumbers, enabled = enabled, onCheckedChange = { change(config.copy(normalizeNumbers = it)) })
        }
    }
}

@Composable
internal fun ColumnScope.DictationTrial(config: OpenAiVoiceConfig, create: () -> DictationBackend) {
    val strings = uiStrings()
    val context = LocalContext.current
    var result by remember { mutableStateOf("") }
    val trial = remember { Dictation(create) { result = it } }
    ReleaseVoiceOnExit(trial, trial::close, onPause = true)
    val permission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        trial.start(granted)
    }
    Column(Modifier.fillMaxWidth().weight(1f, fill = false).verticalScroll(rememberScrollState()),
        verticalArrangement = Arrangement.spacedBy(8.dp)) {
        SettingsHintText(strings.get(R.string.dictation_trial_info))
        if (config.asrEngine != VoiceEngineMode.SYSTEM) SettingsHintText(strings.get(R.string.dictation_online))
        if (trial.listening || trial.error != null) DictationFeedback(trial)
        if (result.isNotEmpty()) {
            SettingsSectionTitle(strings.get(R.string.dictation_result))
            SelectionContainer { Text(result, Modifier.fillMaxWidth().padding(horizontal = 14.dp)) }
            ThetaTextButton(onClick = { result = "" }) { Text(strings.get(R.string.dictation_trial_clear)) }
        }
    }
    ThetaPrimaryButton(modifier = Modifier.fillMaxWidth().padding(bottom = 12.dp), onClick = {
        when {
            trial.processing -> trial.close()
            trial.listening -> trial.stop()
            else -> {
                result = ""
                if (context.checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED) {
                    trial.start(true)
                } else permission.launch(Manifest.permission.RECORD_AUDIO)
            }
        }
    }) {
        Text(strings.get(when {
            trial.processing -> R.string.dictation_trial_cancel
            trial.listening -> R.string.dictation_finish
            result.isNotBlank() || trial.error != null -> R.string.dictation_trial_again
            else -> R.string.dictation_begin
        }))
    }
}
