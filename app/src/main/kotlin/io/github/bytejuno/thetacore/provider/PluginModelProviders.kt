package io.github.bytejuno.thetacore.provider

import android.content.Context
import io.github.bytejuno.thetacore.agent.provider.openai.NoAuthCredentials
import io.github.bytejuno.thetacore.agent.provider.openai.OpenAiChatConfig
import io.github.bytejuno.thetacore.agent.provider.openai.OpenAiParameters
import io.github.bytejuno.thetacore.agent.provider.openai.OpenAiProviderSettings
import io.github.bytejuno.thetacore.agent.provider.openai.OpenAiRunSnapshot
import io.github.bytejuno.thetacore.plugin.SdkModelProviderBridge
import io.github.bytejuno.thetacore.sdk.protocol.MediaKind as SdkMediaKind
import io.github.bytejuno.thetacore.sdk.protocol.ModelInfo
import io.github.bytejuno.thetacore.sdk.protocol.ModelProvider as SdkModelProvider
import io.github.bytejuno.thetacore.sdk.protocol.credentials as sdkCredentials
import java.security.MessageDigest
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

internal data class BoundModelProvider(
    val pluginId: String,
    val provider: SdkModelProvider,
) {
    val providerId: String = pluginModelProviderId(pluginId, provider.id)
}

internal data class ResolvedPluginProvider(
    val bound: BoundModelProvider,
    val models: List<ModelInfo>,
) {
    fun configuredProvider(): ConfiguredProvider {
        val display = bound.provider.displayName.trim().take(MAX_PROFILE_NAME_CHARS).ifEmpty { bound.provider.id }
        val connection = ProviderConnection(
            providerId = bound.providerId,
            displayName = display,
            baseUrl = "https://plugin.local",
            protocol = "plugin",
            noAuth = true,
        )
        val enabledModels = models.map { info ->
            EnabledModel(
                modelId = info.id,
                alias = info.displayName.takeIf { it.isNotBlank() && it != info.id }?.take(MAX_PROFILE_NAME_CHARS),
                chat = true,
                image = false,
                reasoningLevels = info.reasoningLevels,
            )
        }
        return ConfiguredProvider(connection, enabledModels)
    }

    fun snapshot(modelId: String): OpenAiRunSnapshot {
        val info = models.firstOrNull { it.id == modelId }
            ?: throw ProviderSettingsException(ProviderSettingsException.Failure.NOT_CONFIGURED)
        val modelsById = models.associateBy { it.id }
        val settings = OpenAiProviderSettings(
            providerId = bound.providerId,
            baseUrl = "https://plugin.local",
            model = info.id,
            parameters = OpenAiParameters(
                maxOutputTokens = info.maxOutputTokens,
                reasoningLevel = info.defaultReasoningLevel,
            ),
            compat = OpenAiChatConfig.Compat(
                supportsImageInput = info.inputKinds == null || SdkMediaKind.IMAGE in info.inputKinds!!,
            ),
            reasoningLevels = info.reasoningLevels,
        )
        return OpenAiRunSnapshot(
            settings = settings,
            credentials = NoAuthCredentials,
            protocol = "plugin",
            customProvider = { mediaReader ->
                SdkModelProviderBridge(bound.pluginId, bound.provider, modelsById, mediaReader)
            },
        )
    }
}

/** Deterministic valid profile ID (`[A-Za-z0-9._-]{1,64}`) for a plugin-registered [SdkModelProvider]. */
internal fun pluginModelProviderId(pluginId: String, extensionId: String): String {
    val raw = "$pluginId/$extensionId"
    val sanitized = raw.replace(Regex("[^A-Za-z0-9._-]"), "_")
    val candidate = "plugin.$sanitized"
    if (candidate.length <= 64 && validProfileId(candidate)) return candidate
    val hash = MessageDigest.getInstance("SHA-256")
        .digest(raw.toByteArray(Charsets.UTF_8))
        .take(8)
        .joinToString("") { "%02x".format(it) }
    val prefix = sanitized.take(40).trimEnd('_', '.', '-').ifEmpty { "provider" }
    return "plugin.$prefix.$hash"
}

internal interface PluginModelSelectionStore {
    fun read(): ModelRef?
    fun write(ref: ModelRef?)
}

internal class MemoryPluginModelSelectionStore : PluginModelSelectionStore {
    @Volatile private var selected: ModelRef? = null
    override fun read(): ModelRef? = selected
    override fun write(ref: ModelRef?) { selected = ref }
}

internal class AndroidPluginModelSelectionStore(context: Context) : PluginModelSelectionStore {
    private val prefs = context.applicationContext.getSharedPreferences("theta_plugin_model_selection", Context.MODE_PRIVATE)
    override fun read(): ModelRef? {
        val providerId = prefs.getString("provider_id", null)?.takeIf { it.isNotBlank() } ?: return null
        val modelId = prefs.getString("model_id", null)?.takeIf { it.isNotBlank() } ?: return null
        return ModelRef(providerId, modelId)
    }

    override fun write(ref: ModelRef?) {
        prefs.edit().apply {
            if (ref == null) {
                remove("provider_id")
                remove("model_id")
            } else {
                putString("provider_id", ref.providerId)
                putString("model_id", ref.modelId)
            }
        }.apply()
    }
}

/**
 * Aggregates enabled plugins' [SdkModelProvider] extensions into the host model picker and
 * resolves run snapshots for selected plugin models.
 */
internal class PluginModelProviderRegistry(
    private val source: () -> List<BoundModelProvider>,
    private val selectionStore: PluginModelSelectionStore = MemoryPluginModelSelectionStore(),
    private val scope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.IO),
    private val onProviderError: (pluginId: String, extensionId: String, error: Throwable) -> Unit = { _, _, _ -> },
) {
    private val lock = Any()
    private var refreshGeneration = 0L
    private val resolved = linkedMapOf<String, ResolvedPluginProvider>()
    private val mutableProviders = MutableStateFlow<List<ConfiguredProvider>>(emptyList())
    val providers: StateFlow<List<ConfiguredProvider>> = mutableProviders.asStateFlow()

    private val mutableSelection = MutableStateFlow(selectionStore.read())
    val selectedPluginModel: StateFlow<ModelRef?> = mutableSelection.asStateFlow()

    private val mutableRevision = MutableStateFlow(0L)
    val revision: StateFlow<Long> = mutableRevision.asStateFlow()

    fun refreshAsync() {
        val generation = synchronized(lock) { ++refreshGeneration }
        scope.launch { refresh(generation) }
    }

    suspend fun refresh() = refresh(synchronized(lock) { ++refreshGeneration })

    private suspend fun refresh(generation: Long) {
        val active = source()
        val loaded = linkedMapOf<String, ResolvedPluginProvider>()
        for (bound in active) {
            val models = try {
                withContext(Dispatchers.IO) {
                    bound.provider.listModels(sdkCredentials("${bound.pluginId}/${bound.provider.id}") { "" })
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Throwable) {
                onProviderError(bound.pluginId, bound.provider.id, error)
                emptyList()
            }
            if (models.isNotEmpty()) {
                loaded[bound.providerId] = ResolvedPluginProvider(bound, models.distinctBy { it.id })
            }
        }
        synchronized(lock) {
            if (generation != refreshGeneration) return
            val current = source()
            val admitted = loaded.filterValues { value ->
                current.any { it.pluginId == value.bound.pluginId && it.provider === value.bound.provider }
            }
            resolved.clear()
            resolved.putAll(admitted)
            mutableProviders.value = admitted.values.map { it.configuredProvider() }
            mutableRevision.value++
        }
    }

    fun isPluginProvider(providerId: String): Boolean = synchronized(lock) {
        providerId in resolved
    }

    fun selectPluginModel(ref: ModelRef?) {
        if (ref != null) {
            val exists = synchronized(lock) {
                resolved[ref.providerId]?.models?.any { it.id == ref.modelId } == true
            }
            if (!exists) throw ProviderSettingsException(ProviderSettingsException.Failure.NOT_CONFIGURED)
        }
        selectionStore.write(ref)
        mutableSelection.value = ref
        mutableRevision.value++
    }

    fun mergeCatalog(base: ProviderCatalog): ProviderCatalog {
        val pluginConfigured = mutableProviders.value
        if (pluginConfigured.isEmpty()) return base
        val mergedProviders = base.providers + pluginConfigured
        val activePlugin = mutableSelection.value?.takeIf { ref ->
            pluginConfigured.any { p ->
                p.connection.providerId == ref.providerId && p.models.any { it.modelId == ref.modelId }
            }
        }
        val activeChat = activePlugin ?: base.bindings.activeChatModelRef
        return ProviderCatalog(
            providers = mergedProviders,
            bindings = base.bindings.copy(activeChatModelRef = activeChat),
        )
    }

    fun snapshotForModel(ref: ModelRef): OpenAiRunSnapshot? = synchronized(lock) {
        resolved[ref.providerId]?.takeIf { p -> p.models.any { it.id == ref.modelId } }?.snapshot(ref.modelId)
    }

    fun snapshotForActiveChat(fallback: () -> OpenAiRunSnapshot): OpenAiRunSnapshot {
        val selected = mutableSelection.value
        if (selected != null) {
            snapshotForModel(selected)?.let { return it }
        }
        return fallback()
    }
}
