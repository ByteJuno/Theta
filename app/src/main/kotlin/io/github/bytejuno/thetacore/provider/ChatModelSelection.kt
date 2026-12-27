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

internal data class ModelSelectionState(val catalog: ProviderCatalog = ProviderCatalog(), val saving: Boolean = false,
    val error: Int? = null, val loading: Boolean = false)

/** Set saving synchronously on the UI thread, before dispatching persistence to IO. */
internal class ChatModelSelection(
    private val scope: CoroutineScope,
    private val save: suspend (ModelRef?) -> ProviderCatalog,
    private val saveReasoning: (suspend (ModelRef, String?) -> ProviderCatalog)?,
    private val saveContextWindow: (suspend (ModelRef, Int) -> ProviderCatalog)? = null,
) {
    constructor(
        scope: CoroutineScope,
        save: suspend (ModelRef) -> ProviderCatalog,
    ) : this(scope, { save(requireNotNull(it)) }, null)
    private val mutable = MutableStateFlow(ModelSelectionState(loading = true))
    val state = mutable.asStateFlow()
    fun loaded(catalog: ProviderCatalog) { if (!mutable.value.saving) mutable.value = mutable.value.copy(catalog = catalog, loading = false) }
    fun select(ref: ModelRef?): Job? {
        if (mutable.value.saving) return null
        mutable.value = mutable.value.copy(saving = true, error = null)
        return scope.launch {
            try { mutable.value = ModelSelectionState(save(ref)) }
            catch (cancelled: CancellationException) { throw cancelled }
            catch (_: Exception) { mutable.value = mutable.value.copy(error = R.string.providers_switch_failed) }
            finally { mutable.value = mutable.value.copy(saving = false) }
        }
    }
    fun updateReasoningLevel(ref: ModelRef, level: String?): Job? {
        val updater = saveReasoning ?: return null
        if (mutable.value.saving) return null
        mutable.value = mutable.value.copy(saving = true, error = null)
        return scope.launch {
            try { mutable.value = ModelSelectionState(updater(ref, level)) }
            catch (cancelled: CancellationException) { throw cancelled }
            catch (_: Exception) { mutable.value = mutable.value.copy(error = R.string.providers_switch_failed) }
            finally { mutable.value = mutable.value.copy(saving = false) }
        }
    }
    fun updateContextWindow(ref: ModelRef, contextWindow: Int): Job? {
        val updater = saveContextWindow ?: return null
        if (mutable.value.saving) return null
        mutable.value = mutable.value.copy(saving = true, error = null)
        return scope.launch {
            try { mutable.value = ModelSelectionState(updater(ref, contextWindow)) }
            catch (cancelled: CancellationException) { throw cancelled }
            catch (_: Exception) { mutable.value = mutable.value.copy(error = R.string.providers_switch_failed) }
            finally { mutable.value = mutable.value.copy(saving = false) }
        }
    }
}

@Composable
internal fun rememberChatModelSelection(
    store: OpenAiSettingsStore,
    pluginProviders: PluginModelProviderRegistry,
    sessions: SessionChatModels,
    sessionId: String?,
    quick: QuickChatModels? = null,
): ChatModelSelection {
    val scope = rememberCoroutineScope()
    // Each save captures its original destination, even if a notification changes the visible chat.
    val selection = remember(store, pluginProviders, sessions, sessionId, scope, quick) {
        ChatModelSelection(
            scope = scope,
            save = { ref ->
                withContext(Dispatchers.IO) {
                    val id = requireNotNull(sessionId)
                    val base = pluginProviders.mergeCatalog(store.readProviderCatalog())
                    if (quick != null) {
                        val chat = sessions.catalog(id, base)
                        return@withContext quick.update { it.select(ref, chat) }.catalog(chat)
                    }
                    requireNotNull(ref)
                    require(base.availableChatModel(ref) != null)
                    sessions.set(id, ref)
                    sessions.catalog(id, base)
                }
            },
            saveReasoning = { ref, level ->
                withContext(Dispatchers.IO) {
                    if (quick != null) {
                        val chat = sessions.catalog(sessionId, pluginProviders.mergeCatalog(store.readProviderCatalog()))
                        return@withContext quick.update {
                            require(it.catalog(chat).bindings.activeChatModelRef == ref && chat.availableChatModel(ref) != null)
                            it.copy(effort = level)
                        }.catalog(chat)
                    }
                    val base = if (pluginProviders.isPluginProvider(ref.providerId)) {
                        pluginProviders.updateReasoningLevel(ref, level)
                        store.readProviderCatalog()
                    } else {
                        store.updateChatModelReasoningLevel(ref, level)
                    }
                    sessions.catalog(sessionId, pluginProviders.mergeCatalog(base))
                }
            },
            saveContextWindow = { ref, tokens ->
                withContext(Dispatchers.IO) {
                    val base = if (pluginProviders.isPluginProvider(ref.providerId)) {
                        store.readProviderCatalog()
                    } else {
                        store.updateChatModelContextWindow(ref, tokens)
                    }
                    sessions.catalog(sessionId, pluginProviders.mergeCatalog(base))
                }
            },
        )
    }
    val revision by store.revision.collectAsState()
    val pluginRevision by pluginProviders.revision.collectAsState()
    val preference = quick?.choice?.collectAsState()?.value
    LaunchedEffect(selection, revision, pluginRevision, preference) {
        val catalog = withContext(Dispatchers.IO) {
            val base = try { store.readProviderCatalog() }
            catch (cancelled: CancellationException) { throw cancelled }
            catch (_: Exception) { ProviderCatalog() }
            val chat = sessions.catalog(sessionId, pluginProviders.mergeCatalog(base))
            preference?.catalog(chat) ?: chat
        }
        selection.loaded(catalog)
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
