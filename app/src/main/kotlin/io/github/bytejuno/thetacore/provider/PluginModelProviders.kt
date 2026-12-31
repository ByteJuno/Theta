package io.github.bytejuno.thetacore.provider

import android.content.Context
import io.github.bytejuno.thetacore.agent.provider.openai.NoAuthCredentials
import io.github.bytejuno.thetacore.agent.provider.openai.OpenAiChatConfig
import io.github.bytejuno.thetacore.agent.provider.openai.OpenAiParameters
import io.github.bytejuno.thetacore.agent.provider.openai.OpenAiProviderSettings
import io.github.bytejuno.thetacore.agent.provider.openai.OpenAiRunSnapshot
import io.github.bytejuno.thetacore.plugin.SdkModelProviderBridge
import io.github.bytejuno.thetacore.plugin.PluginWorker
import io.github.bytejuno.thetacore.plugin.PluginWorkerPool
import io.github.bytejuno.thetacore.plugin.PluginWorkerPools
import io.github.bytejuno.thetacore.sdk.protocol.MediaKind as SdkMediaKind
import io.github.bytejuno.thetacore.sdk.protocol.ModelInfo
import io.github.bytejuno.thetacore.sdk.protocol.ModelProvider as SdkModelProvider
import io.github.bytejuno.thetacore.sdk.protocol.credentials as sdkCredentials
import java.security.MessageDigest
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

internal data class BoundModelProvider(
    val pluginId: String,
    val provider: SdkModelProvider,
    val registrationOwner: Any = provider,
    val registrationId: Long = 0L,
    val extensionId: String = provider.id,
) {
    val providerId: String = pluginModelProviderId(pluginId, extensionId)
    fun sameRegistration(other: BoundModelProvider): Boolean =
        pluginId == other.pluginId && extensionId == other.extensionId && provider === other.provider &&
            registrationOwner === other.registrationOwner && registrationId == other.registrationId
}

internal data class ResolvedPluginProvider(
    val bound: BoundModelProvider,
    val models: List<ModelInfo>,
    val displayName: String,
    val reasoningOverrides: Map<String, String?> = emptyMap(),
) {
    private fun effectiveReasoning(info: ModelInfo): String? =
        if (info.id in reasoningOverrides) reasoningOverrides[info.id] else info.defaultReasoningLevel

    // Built from host-owned metadata before entering the publication lock.
    val configured: ConfiguredProvider = run {
        val connection = ProviderConnection(
            providerId = bound.providerId,
            displayName = displayName,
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
                parameters = OpenAiParameters(
                    maxOutputTokens = info.maxOutputTokens,
                    reasoningLevel = effectiveReasoning(info),
                ),
                reasoningLevels = info.reasoningLevels,
            )
        }
        ConfiguredProvider(connection, enabledModels)
    }

    private val modelsById = models.associateBy { it.id }
    private val snapshots = models.associate { it.id to buildSnapshot(it) }

    fun withReasoningOverride(modelId: String, level: String?): ResolvedPluginProvider =
        copy(reasoningOverrides = reasoningOverrides + (modelId to level?.takeIf { it.isNotBlank() }))

    fun snapshot(modelId: String): OpenAiRunSnapshot = snapshots[modelId]
        ?: throw ProviderSettingsException(ProviderSettingsException.Failure.NOT_CONFIGURED)

    fun routedSnapshot(modelId: String, effort: String?): OpenAiRunSnapshot? =
        modelsById[modelId]?.let { buildSnapshot(it, effort) }

    private fun buildSnapshot(info: ModelInfo, effort: String? = effectiveReasoning(info)): OpenAiRunSnapshot {
        val settings = OpenAiProviderSettings(
            providerId = bound.providerId,
            baseUrl = "https://plugin.local",
            model = info.id,
            parameters = OpenAiParameters(
                maxOutputTokens = info.maxOutputTokens,
                reasoningLevel = effort,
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
                SdkModelProviderBridge(bound.pluginId, bound.provider, modelsById, mediaReader, bound.extensionId)
            },
            modelDisplayName = info.displayName.takeIf { it.isNotBlank() } ?: info.id,
        )
    }
}

/** Deterministic valid profile ID (`[A-Za-z0-9._-]{1,64}`) for a plugin-registered [SdkModelProvider]. */
internal fun pluginModelProviderId(pluginId: String, extensionId: String): String {
    // Hash a length-prefixed tuple, before any lossy display sanitization. The profile
    // key remains stable across ordering/restarts and fits the existing 64-char contract.
    val raw = "${pluginId.length}:$pluginId${extensionId.length}:$extensionId"
    val digest = MessageDigest.getInstance("SHA-256").digest(raw.toByteArray(Charsets.UTF_8))
    return "plugin." + java.util.Base64.getUrlEncoder().withoutPadding().encodeToString(digest)
}

internal interface PluginModelSelectionStore {
    fun read(): ModelRef?
    fun write(ref: ModelRef?)
    fun readReasoningOverrides(providerId: String): Map<String, String?> = emptyMap()
    fun writeReasoningOverride(ref: ModelRef, level: String?) {}
}

internal class MemoryPluginModelSelectionStore : PluginModelSelectionStore {
    @Volatile private var selected: ModelRef? = null
    private val reasoning = java.util.concurrent.ConcurrentHashMap<ModelRef, String>()
    override fun read(): ModelRef? = selected
    override fun write(ref: ModelRef?) { selected = ref }
    override fun readReasoningOverrides(providerId: String): Map<String, String?> =
        reasoning.entries
            .filter { it.key.providerId == providerId }
            .associate { it.key.modelId to it.value.takeUnless { v -> v == NULL_SENTINEL } }
    override fun writeReasoningOverride(ref: ModelRef, level: String?) {
        reasoning[ref] = level?.takeIf { it.isNotBlank() } ?: NULL_SENTINEL
    }
    private companion object {
        const val NULL_SENTINEL = "\u0000"
    }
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

    override fun readReasoningOverrides(providerId: String): Map<String, String?> {
        val prefix = "$REASONING_PREFIX$providerId|"
        return buildMap {
            prefs.all.forEach { (k, v) ->
                if (k.startsWith(prefix) && v is String) {
                    val modelId = k.removePrefix(prefix)
                    if (modelId.isNotEmpty()) put(modelId, v.takeUnless { it == NULL_SENTINEL })
                }
            }
        }
    }

    override fun writeReasoningOverride(ref: ModelRef, level: String?) {
        val key = "$REASONING_PREFIX${ref.providerId}|${ref.modelId}"
        prefs.edit().putString(key, level?.takeIf { it.isNotBlank() } ?: NULL_SENTINEL).apply()
    }

    private companion object {
        const val REASONING_PREFIX = "reasoning|"
        const val NULL_SENTINEL = "__default__"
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
    private val metadataPool: PluginWorkerPool = PluginWorkerPools.enable,
    private val metadataTimeoutMillis: Long = 5_000,
) {
    init { require(metadataTimeoutMillis in 1..5_000) }
    private val lock = Any()
    private var refreshGeneration = 0L
    private val resolved = linkedMapOf<String, ResolvedPluginProvider>()
    private var plans = emptyMap<String, PlanProvider>()

    // Account-backed models use the existing read-only picker and never enter SDK registration.
    fun setPlans(next: List<PlanProvider>) = synchronized(lock) {
        plans = next.associate { plan ->
            plan.id to plan.withEfforts(selectionStore.readReasoningOverrides(plan.id))
        }
        publishLocked()
    }

    private fun publishLocked() {
        mutableProviders.value = resolved.values.map { it.configured } + plans.values.map { it.configured }
        mutableRevision.value++
    }
    private val mutableProviders = MutableStateFlow<List<ConfiguredProvider>>(emptyList())
    val providers: StateFlow<List<ConfiguredProvider>> = mutableProviders.asStateFlow()

    private val mutableSelection = MutableStateFlow(selectionStore.read())
    val selectedPluginModel: StateFlow<ModelRef?> = mutableSelection.asStateFlow()

    private val mutableRevision = MutableStateFlow(0L)
    val revision: StateFlow<Long> = mutableRevision.asStateFlow()

    fun refreshAsync() {
        val (generation, active) = beginRefresh()
        scope.launch { refresh(generation, active) }
    }

    suspend fun refresh() {
        val (generation, active) = beginRefresh()
        refresh(generation, active)
    }

    private fun beginRefresh(): Pair<Long, List<BoundModelProvider>> = synchronized(lock) {
        val active = source()
        // Revocation is synchronous. Loading another provider's metadata must not keep
        // a disabled/replaced registration available to the picker or a new run.
        pruneLocked(active)
        ++refreshGeneration to active
    }

    private fun pruneLocked(active: List<BoundModelProvider> = source()) {
        val removed = resolved.entries.removeAll { (_, value) -> active.none { it.sameRegistration(value.bound) } }
        if (removed) publishLocked()
    }

    private suspend fun refresh(generation: Long, active: List<BoundModelProvider>) {
        val loaded = linkedMapOf<String, ResolvedPluginProvider>()
        for (bound in active) {
            val captured = try {
                capture(bound)
            } catch (error: Throwable) {
                currentCoroutineContext().ensureActive()
                onProviderError(bound.pluginId, bound.extensionId, error)
                null
            }
            if (captured != null && captured.models.isNotEmpty()) {
                loaded[bound.providerId] = captured
            }
        }
        synchronized(lock) {
            if (generation != refreshGeneration) return
            val current = source()
            val admitted = loaded.filterValues { value ->
                current.any { it.sameRegistration(value.bound) }
            }
            resolved.clear()
            resolved.putAll(admitted)
            publishLocked()
        }
    }

    private suspend fun capture(bound: BoundModelProvider): ResolvedPluginProvider {
        currentCoroutineContext().ensureActive()
        // PluginWorker retains its bounded pool slot until actual return, including after
        // timeout. Neither plugin getters nor cancellation handlers run on Main/the lock.
        val worker = PluginWorker("theta-provider-metadata", metadataPool) {
            val display = bound.provider.displayName.trim().take(MAX_PROFILE_NAME_CHARS).ifEmpty { bound.extensionId }
            val models = bound.provider.listModels(sdkCredentials("${bound.pluginId}/${bound.extensionId}") { "" })
            val frozen = freezePluginModels(models)
            val overrides = selectionStore.readReasoningOverrides(bound.providerId)
            ResolvedPluginProvider(bound, frozen, display, overrides)
        }
        var finished = false
        try {
            val result = worker.await(metadataTimeoutMillis) ?: error("Provider metadata capture timed out")
            finished = true
            return result.getOrThrow()
        } finally {
            if (!finished) PluginWorker("theta-cancel-provider-metadata", PluginWorkerPools.cleanup) { worker.cancel() }
        }
    }

    fun isPluginProvider(providerId: String): Boolean = synchronized(lock) {
        pruneLocked()
        providerId in resolved || providerId in plans
    }

    fun updateReasoningLevel(ref: ModelRef, level: String?) {
        val normalized = level?.takeIf { it.isNotBlank() }
        synchronized(lock) {
            pruneLocked()
            val plan = plans[ref.providerId]
            if (plan != null) {
                require(plan.configured.models.any { it.modelId == ref.modelId })
                val updated = plan.withEfforts(mapOf(ref.modelId to normalized))
                selectionStore.writeReasoningOverride(ref, normalized)
                plans = plans + (ref.providerId to updated)
                publishLocked()
                return
            }
            val current = resolved[ref.providerId] ?: return
            if (current.models.none { it.id == ref.modelId }) return
            selectionStore.writeReasoningOverride(ref, normalized)
            resolved[ref.providerId] = current.withReasoningOverride(ref.modelId, normalized)
            publishLocked()
        }
    }

    fun selectPluginModel(ref: ModelRef?) {
        if (ref != null) {
            val exists = synchronized(lock) {
                pruneLocked()
                resolved[ref.providerId]?.models?.any { it.id == ref.modelId } == true ||
                    plans[ref.providerId]?.configured?.models?.any { it.modelId == ref.modelId } == true
            }
            if (!exists) throw ProviderSettingsException(ProviderSettingsException.Failure.NOT_CONFIGURED)
        }
        selectionStore.write(ref)
        mutableSelection.value = ref
        mutableRevision.value++
    }

    fun mergeCatalog(base: ProviderCatalog): ProviderCatalog {
        val pluginConfigured = synchronized(lock) { pruneLocked(); mutableProviders.value }
        val mergedProviders = base.providers + pluginConfigured
        // Preserve an unavailable selection through disable and metadata refresh. Showing a
        // previous static binding here would conceal which model the user actually selected.
        val activeChat = mutableSelection.value ?: base.bindings.activeChatModelRef
        return ProviderCatalog(
            providers = mergedProviders,
            bindings = base.bindings.copy(activeChatModelRef = activeChat),
        )
    }

    /** A queued quick request carries its own effort, including an explicit protocol default. */
    fun snapshotForQuickRun(route: io.github.bytejuno.thetacore.agent.run.ChatModelRoute): OpenAiRunSnapshot? = synchronized(lock) {
        pruneLocked()
        plans[route.providerId]?.snapshot(route.modelId, route.reasoning)
            ?: resolved[route.providerId]?.routedSnapshot(route.modelId, route.reasoning)
    }

    fun snapshotForModel(ref: ModelRef): OpenAiRunSnapshot? = synchronized(lock) {
        pruneLocked()
        plans[ref.providerId]?.snapshot(ref.modelId) ?: resolved[ref.providerId]?.takeIf { p -> p.models.any { it.id == ref.modelId } }?.snapshot(ref.modelId)
    }

    fun snapshotForActiveChat(fallback: () -> OpenAiRunSnapshot): OpenAiRunSnapshot {
        val selected = mutableSelection.value
        if (selected != null) {
            return snapshotForModel(selected)
                ?: throw ProviderSettingsException(ProviderSettingsException.Failure.NOT_CONFIGURED)
        }
        return fallback()
    }
}
