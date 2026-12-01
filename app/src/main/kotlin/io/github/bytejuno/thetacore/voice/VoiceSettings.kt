package io.github.bytejuno.thetacore.voice

import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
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
    val strings = uiStrings()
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
                    Text(
                        strings.get(R.string.voice_rate, rate.roundToInt()),
                        style = MaterialTheme.typography.bodyLarge,
                        fontWeight = FontWeight.Medium,
                        color = if (preference.enabled) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Slider(
                        value = rate,
                        onValueChange = { rate = it },
                        valueRange = 50f..200f,
                        steps = 5,
                        enabled = preference.enabled,
                        onValueChangeFinished = {
                            val selected = rate.roundToInt()
                            update { it.copy(ratePercent = selected) }
                        },
                    )
                }
            }
        }
    }
}
