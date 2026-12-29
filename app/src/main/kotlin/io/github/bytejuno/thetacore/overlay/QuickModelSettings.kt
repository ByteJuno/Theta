package io.github.bytejuno.thetacore.overlay

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import io.github.bytejuno.thetacore.R
import io.github.bytejuno.thetacore.provider.*
import io.github.bytejuno.thetacore.settings.SettingsHintText
import io.github.bytejuno.thetacore.settings.TaskModelCard
import io.github.bytejuno.thetacore.uiStrings
import kotlinx.coroutines.*

@Composable
internal fun QuickModelSettings(store: QuickChatModels, catalog: ProviderCatalog?, failed: Boolean,
    retry: () -> Unit, manage: () -> Unit, screenTask: Boolean = false) {
    val strings = uiStrings()
    val choice = store.choice.collectAsState().value
    val scope = rememberCoroutineScope()
    var saving by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf(false) }
    fun save(change: (QuickModelChoice) -> QuickModelChoice) {
        if (saving) return
        saving = true
        error = false
        scope.launch {
            try { withContext(Dispatchers.IO) { store.update(change) } }
            catch (cancelled: CancellationException) { throw cancelled }
            catch (_: Exception) { error = true }
            finally { saving = false }
        }
    }
    TaskModelCard(strings.get(if (screenTask) R.string.screen_fast_model else R.string.quick_model_title), catalog, failed, saving, choice.model, choice.effort,
        manage, retry, automatic = QuickModelChoice.CONFIGURED, automaticLabel = R.string.quick_model_configured,
        onModel = { ref, base -> save { it.select(ref, base) } },
        onReasoning = { level -> save { current ->
            check(current.model == choice.model)
            current.copy(effort = level)
        } })
    if (error) Text(strings.get(R.string.subagents_failed), color = MaterialTheme.colorScheme.error)
    SettingsHintText(strings.get(if (screenTask) R.string.screen_fast_model_hint else R.string.quick_model_hint))
}
