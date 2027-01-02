package io.github.bytejuno.thetacore.settings

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import io.github.bytejuno.thetacore.R
import io.github.bytejuno.thetacore.ThetaApplication
import io.github.bytejuno.thetacore.chat.InputPredictions
import io.github.bytejuno.thetacore.chat.PredictionPreferences
import io.github.bytejuno.thetacore.provider.ProviderCatalog
import io.github.bytejuno.thetacore.uiStrings
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

@Composable
internal fun InputPredictionSettingsScreen(host: ThetaApplication, back: () -> Unit, manage: () -> Unit) {
    val session by host.chat.state.collectAsState()
    WithChatCatalog(host, session.sessionId) { models, failed, retry ->
        InputPredictionSettings(host.inputPredictions, models, back, manage, failed, retry)
    }
}

@Composable
internal fun InputPredictionSettings(runtime: InputPredictions, models: ProviderCatalog?, back: () -> Unit,
    manage: () -> Unit, failed: Boolean = false, retry: () -> Unit = {}) {
    val strings = uiStrings()
    val config by runtime.preferences.collectAsState()
    val scope = rememberCoroutineScope()
    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf(false) }
    fun change(next: PredictionPreferences) {
        if (busy || next == config) return
        busy = true
        error = false
        scope.launch {
            try { runtime.save(next) }
            catch (cancelled: CancellationException) { throw cancelled }
            catch (_: Exception) { error = true }
            finally { busy = false }
        }
    }
    SettingsPage(strings.get(R.string.prediction_title), back, canGoBack = !busy) {
        if (error) Text(strings.get(R.string.subagents_failed), color = MaterialTheme.colorScheme.error)
        SettingsCard {
            SettingsSwitchRow(strings.get(R.string.prediction_enable), config.enabled, { change(config.copy(enabled = it)) },
                subtitle = strings.get(R.string.prediction_cost), enabled = !busy)
        }
        if (config.enabled) {
            val level = if (config.effort == PredictionPreferences.FOLLOW) config.effort else models?.let { config.route(it)?.reasoning }
            TaskModelCard(strings.get(R.string.prediction_model), models, failed, busy, config.model, level,
                manage, retry, automatic = PredictionPreferences.FOLLOW, automaticLabel = R.string.prediction_follow,
                onModel = { ref, _ -> change(config.copy(model = ref)) },
                onReasoning = { change(config.copy(effort = it)) })
            SettingsHintText(strings.get(R.string.prediction_help))
        }
    }
}
