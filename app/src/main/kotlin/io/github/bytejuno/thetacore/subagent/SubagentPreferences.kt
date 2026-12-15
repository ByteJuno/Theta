package io.github.bytejuno.thetacore.subagent

import android.content.Context
import io.github.bytejuno.thetacore.R
import io.github.bytejuno.thetacore.ThetaApplication
import io.github.bytejuno.thetacore.chat.availableReasoningChoices
import io.github.bytejuno.thetacore.provider.ModelRef
import io.github.bytejuno.thetacore.provider.ProviderCatalog
import io.github.bytejuno.thetacore.provider.availableChatModel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

internal data class SubagentPreferences(
    val enabled: Boolean = true,
    val model: ModelRef? = null,
    val reasoning: String? = null,
    val parallel: Int = 4,
    val steps: Int = 24,
) {
    init {
        require(parallel in 1..8 && steps in 1..64)
        require(model == null || model.providerId.isNotBlank() && model.modelId.isNotBlank())
    }

    fun select(ref: ModelRef?, catalog: ProviderCatalog) = copy(model = ref,
        reasoning = reasoning?.takeIf { it in catalog.subagentLevels(ref) })
}

internal fun ProviderCatalog.subagentLevels(model: ModelRef?): List<String> {
    val ref = model ?: bindings.activeChatModelRef ?: return emptyList()
    val target = availableChatModel(ref) ?: return emptyList()
    val connection = providers.first { it.connection.providerId == ref.providerId }.connection
    return availableReasoningChoices(connection.protocol, ref.modelId, target.reasoningLevels,
        target.parameters.reasoningLevel).filterNotNull()
}

/** Only a catalog identity and run limits are persisted. */
internal class SubagentPreferenceStore(context: Context) {
    private val prefs = context.getSharedPreferences("builtin_subagent", Context.MODE_PRIVATE)

    @Synchronized fun read(): SubagentPreferences {
        val provider = prefs.getString("provider", null)
        val model = prefs.getString("model", null)
        val defaults = SubagentPreferences()
        return SubagentPreferences(
            enabled = prefs.getBoolean("enabled", defaults.enabled),
            model = if (provider == null && model == null) null else ModelRef(requireNotNull(provider), requireNotNull(model)),
            reasoning = prefs.getString("reasoning", null),
            parallel = prefs.getInt("parallel", defaults.parallel).coerceIn(1, 8),
            steps = prefs.getInt("steps", defaults.steps).coerceIn(1, 64),
        )
    }

    // The KTX edit helper discards the success flag needed to keep the previous setting on failure.
    @Suppress("UseKtx")
    @Synchronized fun write(value: SubagentPreferences) {
        check(prefs.edit().putBoolean("enabled", value.enabled)
            .putString("provider", value.model?.providerId).putString("model", value.model?.modelId)
            .putString("reasoning", value.reasoning).putInt("parallel", value.parallel)
            .putInt("steps", value.steps).commit())
    }
}

internal fun ThetaApplication.subagentCatalog(session: String? = null): ProviderCatalog {
    val base = plugins.modelProviders.mergeCatalog(providerSettings.readProviderCatalog())
    return sessionChatModels.catalog(session, base)
}

internal fun createSubagents(host: ThetaApplication): BuiltinSubagents {
    val store = SubagentPreferenceStore(host)
    return BuiltinSubagents(store.read(), store::write) { session ->
        withContext(Dispatchers.IO) { host.subagentCatalog(session) }
    }
}

internal fun reasoningResource(level: String?): Int? = when (level) {
    null -> R.string.subagents_default
    "none" -> R.string.subagents_none
    "minimal" -> R.string.subagents_minimal
    "low" -> R.string.subagents_low
    "medium" -> R.string.subagents_medium
    "high" -> R.string.subagents_high
    "xhigh" -> R.string.subagents_xhigh
    "max" -> R.string.subagents_max
    else -> null
}
