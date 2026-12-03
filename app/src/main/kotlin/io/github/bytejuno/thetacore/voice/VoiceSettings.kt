package io.github.bytejuno.thetacore.voice

import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.Alignment
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.datastore.core.DataStore
import io.github.bytejuno.thetacore.R
import io.github.bytejuno.thetacore.settings.SettingsCard
import io.github.bytejuno.thetacore.settings.SettingsCardDivider
import io.github.bytejuno.thetacore.settings.SettingsPage
import io.github.bytejuno.thetacore.settings.SettingsSwitchRow
import io.github.bytejuno.thetacore.ui.theme.LocalThetaThemeTokens
import io.github.bytejuno.thetacore.uiStrings
import java.io.IOException
import kotlin.math.roundToInt
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch

@Composable
internal fun voiceStore(): DataStore<VoicePreference> {
    val context = LocalContext.current.applicationContext
    return remember(context) { VoicePreferences.inDirectory(context.noBackupFilesDir) }
}

@Composable
internal fun voicePreference(store: DataStore<VoicePreference>): VoicePreference? {
    val data = remember(store) { store.data.map<VoicePreference, VoicePreference?> { it }.catch { error ->
        if (error is IOException) emit(null) else throw error
    } }
    return data.collectAsState(initial = null).value
}

@Composable
internal fun VoiceSettings(back: () -> Unit) {
    val store = voiceStore()
    val preference = voicePreference(store)
    val scope = rememberCoroutineScope()
    var failed by remember { mutableStateOf(false) }
    fun update(change: (VoicePreference) -> VoicePreference) {
        scope.launch {
            try { store.updateData { change(it) }; failed = false }
            catch (_: IOException) { failed = true }
        }
    }
    VoiceSettingsContent(preference, failed, ::update, back)
}

@Composable
internal fun VoiceSettingsContent(preference: VoicePreference?, failed: Boolean,
    update: ((VoicePreference) -> VoicePreference) -> Unit, back: () -> Unit,
    createOutput: (() -> SpeechOutput)? = null,
) {
    val strings = uiStrings()
    val context = LocalContext.current.applicationContext
    val outputFactory by rememberUpdatedState(createOutput)
    val reader = remember(context) { ReplyReader { outputFactory?.invoke() ?: AndroidSpeechOutput(context) } }
    val previewKey = remember { Any() }
    ReleaseVoiceOnExit(reader::close)
    LaunchedEffect(preference?.enabled, preference?.ratePercent) { reader.close() }
    val tokens = LocalThetaThemeTokens.current
    SettingsPage(strings.get(R.string.voice_title), back) {
        if (preference == null || failed) {
            SettingsCard {
                Text(
                    strings.get(R.string.voice_preferences_unavailable),
                    Modifier.fillMaxWidth().padding(tokens.pageInset),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
        if (preference != null) {
            SettingsCard {
                SettingsSwitchRow(
                    title = strings.get(R.string.voice_enable),
                    checked = preference.enabled,
                    onCheckedChange = { on -> update { it.copy(enabled = on) } },
                )
                SettingsCardDivider()
                var rate by remember(preference.ratePercent) { mutableFloatStateOf(preference.ratePercent.toFloat()) }
                Column(
                    Modifier.fillMaxWidth().padding(horizontal = tokens.pageInset, vertical = 14.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    val locale = LocalConfiguration.current.locales[0]
                    val multiplier = remember(rate, locale) {
                        java.text.NumberFormat.getNumberInstance(locale).apply {
                            minimumFractionDigits = 1; maximumFractionDigits = 2
                        }.format(rate.roundToInt() / 100.0)
                    }
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp),
                        verticalAlignment = Alignment.CenterVertically) {
                        Text(strings.get(R.string.system_settings_voice_rate), Modifier.weight(1f),
                            style = MaterialTheme.typography.bodyLarge, fontWeight = FontWeight.Medium)
                        Text(strings.get(R.string.system_settings_voice_multiplier, multiplier),
                            style = MaterialTheme.typography.labelLarge)
                    }
                    Slider(
                        value = rate,
                        onValueChange = { reader.close(); rate = it },
                        valueRange = 50f..200f,
                        steps = 5,
                        enabled = preference.enabled,
                        onValueChangeFinished = {
                            val selected = rate.roundToInt()
                            update { it.copy(ratePercent = selected) }
                        },
                    )
                    // Separate wrapping areas keep 100% centered one third along the 50–200% range.
                    Row(Modifier.fillMaxWidth()) {
                        Text(strings.get(R.string.system_settings_voice_slow), Modifier.weight(1f),
                            style = MaterialTheme.typography.labelSmall)
                        Text(strings.get(R.string.system_settings_voice_standard), Modifier.weight(2f),
                            textAlign = TextAlign.Center, style = MaterialTheme.typography.labelSmall)
                        Text(strings.get(R.string.system_settings_voice_fast), Modifier.weight(3f),
                            textAlign = TextAlign.End, style = MaterialTheme.typography.labelSmall)
                    }
                    val sample = strings.get(R.string.system_settings_voice_sample)
                    OutlinedButton(enabled = preference.enabled, onClick = {
                        reader.toggle(previewKey, sample, rate.roundToInt() / 100f)
                    }) {
                        Text(strings.get(if (reader.current != null) R.string.voice_stop_read else R.string.system_settings_voice_preview))
                    }
                    if (reader.failed) Text(strings.get(R.string.system_settings_voice_unavailable),
                        style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
                }
            }
        }
    }
}
