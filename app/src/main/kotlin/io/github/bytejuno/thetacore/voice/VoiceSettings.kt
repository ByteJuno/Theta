package io.github.bytejuno.thetacore.voice

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.datastore.core.DataStore
import io.github.bytejuno.thetacore.R
import io.github.bytejuno.thetacore.settings.SettingsPage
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
    SettingsPage(strings.get(R.string.voice_title), back) {
        if (preference == null || failed) Text(strings.get(R.string.voice_preferences_unavailable))
        if (preference != null) {
            Row(Modifier.fillMaxWidth().toggleable(preference.enabled, role = Role.Switch,
                onValueChange = { on -> update { it.copy(enabled = on) } }), verticalAlignment = Alignment.CenterVertically) {
                Text(strings.get(R.string.voice_enable), Modifier.weight(1f))
                Switch(preference.enabled, onCheckedChange = null)
            }
            var rate by remember(preference.ratePercent) { mutableFloatStateOf(preference.ratePercent.toFloat()) }
            Text(strings.get(R.string.voice_rate, rate.roundToInt()))
            Slider(value = rate, onValueChange = { rate = it }, valueRange = 50f..200f, steps = 5,
                enabled = preference.enabled, onValueChangeFinished = {
                    val selected = rate.roundToInt()
                    update { it.copy(ratePercent = selected) }
                })
        }
    }
}
