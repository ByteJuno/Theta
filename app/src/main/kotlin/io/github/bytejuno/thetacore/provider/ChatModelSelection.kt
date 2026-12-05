package io.github.bytejuno.thetacore.provider

import io.github.bytejuno.thetacore.ui.theme.ThetaDialog
import io.github.bytejuno.thetacore.ui.theme.ThetaLinearProgress
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import io.github.bytejuno.thetacore.R
import io.github.bytejuno.thetacore.uiStrings
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow

internal data class ModelSelectionState(val catalog: ProviderCatalog = ProviderCatalog(), val saving: Boolean = false, val error: Int? = null)

/** Set saving synchronously on the UI thread, before dispatching persistence to IO. */
internal class ChatModelSelection(private val scope: CoroutineScope, private val save: suspend (ModelRef) -> ProviderCatalog) {
    private val mutable = MutableStateFlow(ModelSelectionState())
    val state = mutable.asStateFlow()
    fun loaded(catalog: ProviderCatalog) { if (!mutable.value.saving) mutable.value = mutable.value.copy(catalog = catalog) }
    fun select(ref: ModelRef): Job? {
        if (mutable.value.saving) return null
        mutable.value = mutable.value.copy(saving = true, error = null)
        return scope.launch {
            try { mutable.value = ModelSelectionState(save(ref)) }
            catch (cancelled: CancellationException) { throw cancelled }
            catch (_: Exception) { mutable.value = mutable.value.copy(error = R.string.providers_switch_failed) }
            finally { mutable.value = mutable.value.copy(saving = false) }
        }
    }
}

@Composable
internal fun rememberChatModelSelection(
    store: OpenAiSettingsStore,
    pluginProviders: PluginModelProviderRegistry? = null,
): ChatModelSelection {
    val scope = rememberCoroutineScope()
    val selection = remember(store, pluginProviders, scope) {
        ChatModelSelection(scope) { ref ->
            withContext(Dispatchers.IO) {
                if (pluginProviders != null && pluginProviders.isPluginProvider(ref.providerId)) {
                    pluginProviders.selectPluginModel(ref)
                    pluginProviders.mergeCatalog(store.readProviderCatalog())
                } else {
                    pluginProviders?.selectPluginModel(null)
                    val base = store.selectChatModel(ref)
                    pluginProviders?.mergeCatalog(base) ?: base
                }
            }
        }
    }
    val revision by store.revision.collectAsState()
    val pluginRevision = pluginProviders?.revision?.collectAsState()?.value ?: 0L
    LaunchedEffect(store, pluginProviders, revision, pluginRevision) {
        try {
            val base = withContext(Dispatchers.IO) { store.readProviderCatalog() }
            selection.loaded(pluginProviders?.mergeCatalog(base) ?: base)
        }
        catch (cancelled: CancellationException) { throw cancelled }
        catch (_: Exception) {
            pluginProviders?.let { selection.loaded(it.mergeCatalog(ProviderCatalog())) }
        }
    }
    return selection
}

@Composable
internal fun ChatModelPicker(selection: ChatModelSelection, enabled: Boolean, close: () -> Unit, manage: () -> Unit) {
    val state by selection.state.collectAsState()
    val strings = uiStrings()
    ThetaDialog(
        title = strings.get(R.string.chat_profile_switch_title),
        onDismissRequest = { if (!state.saving) close() },
        confirmLabel = strings.get(R.string.chat_profile_manage),
        onConfirm = manage,
        confirmEnabled = !state.saving,
        dismissLabel = strings.get(R.string.chat_close),
        onDismiss = close,
        dismissEnabled = !state.saving,
    ) {
        Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            if (state.saving) { ThetaLinearProgress(Modifier.fillMaxWidth()); Text(strings.get(R.string.providers_switching)) }
            state.error?.let { Text(strings.get(it), color = MaterialTheme.colorScheme.error) }
            ProviderBindingChoices(state.catalog, enabled && !state.saving, false) { selection.select(requireNotNull(it)) }
        }
    }
}
