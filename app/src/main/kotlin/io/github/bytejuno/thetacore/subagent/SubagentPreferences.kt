package io.github.bytejuno.thetacore.subagent

import android.content.Context
import io.github.bytejuno.thetacore.R
import io.github.bytejuno.thetacore.ThetaApplication
import io.github.bytejuno.thetacore.provider.ModelRef
import io.github.bytejuno.thetacore.provider.ProviderCatalog
import io.github.bytejuno.thetacore.provider.reasoningChoices
import java.util.Locale
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

internal data class SubagentPreferences(
    val enabled: Boolean = true,
    val model: ModelRef? = null,
    val reasoning: String? = null,
    val parallel: Int = 4,
    val steps: Int = 24,
    val idleMinutes: Int = 5,
    val totalMinutes: Int = 30,
    val reviewFork: Boolean = false,
) {
    init {
        require(idleMinutes in 1..10 && totalMinutes in 10..120)
        require(parallel in 1..8 && steps in 1..64)
        require(model == null || model.providerId.isNotBlank() && model.modelId.isNotBlank())
    }

    fun select(ref: ModelRef?, catalog: ProviderCatalog) = copy(model = ref,
        reasoning = reasoning?.takeIf { it in catalog.reasoningChoices(ref) })
}

/** Only a catalog identity and run limits are persisted. */
internal class SubagentPreferenceStore(context: Context) {
    private val prefs = context.getSharedPreferences("builtin_subagent", Context.MODE_PRIVATE)

    @Synchronized fun read(): SubagentPreferences {
        val provider = prefs.getString("provider", null)
        val model = prefs.getString("model", null)
        val defaults = SubagentPreferences()
        return SubagentPreferences(
            reviewFork = prefs.getBoolean("reviewFork", defaults.reviewFork),
            enabled = prefs.getBoolean("enabled", defaults.enabled),
            model = if (provider == null && model == null) null else ModelRef(requireNotNull(provider), requireNotNull(model)),
            reasoning = prefs.getString("reasoning", null),
            parallel = prefs.getInt("parallel", defaults.parallel).coerceIn(1, 8),
            idleMinutes = prefs.getInt("idleMinutes", 5).coerceIn(1, 10),
            totalMinutes = prefs.getInt("totalMinutes", 30).coerceIn(10, 120),
            steps = prefs.getInt("steps", defaults.steps).coerceIn(1, 64),
        )
    }

    // The KTX edit helper discards the success flag needed to keep the previous setting on failure.
    @Suppress("UseKtx")
    @Synchronized fun write(value: SubagentPreferences) {
        check(prefs.edit().putBoolean("enabled", value.enabled)
            .putBoolean("reviewFork", value.reviewFork)
            .putString("provider", value.model?.providerId).putString("model", value.model?.modelId)
            .putString("reasoning", value.reasoning).putInt("parallel", value.parallel)
            .putInt("idleMinutes", value.idleMinutes).putInt("totalMinutes", value.totalMinutes)
            .putInt("steps", value.steps).commit())
    }
}

internal fun ThetaApplication.subagentCatalog(session: String? = null): ProviderCatalog {
    val base = plugins.modelProviders.mergeCatalog(providerSettings.readProviderCatalog())
    return sessionChatModels.catalog(session, base)
}

internal fun createSubagents(host: ThetaApplication): BuiltinSubagents {
    val store = SubagentPreferenceStore(host)
    return BuiltinSubagents(store.read(), store::write, ForkReviews { host.getString(R.string.fork_review) }) { session ->
        withContext(Dispatchers.IO) { host.subagentCatalog(session) }
    }
}

internal fun reasoningResource(level: String?): Int? = when (level?.lowercase(Locale.ROOT)) {
    null -> R.string.subagents_default
    "none", "off" -> R.string.subagents_none
    "minimal" -> R.string.subagents_minimal
    "low" -> R.string.subagents_low
    "medium" -> R.string.subagents_medium
    "high" -> R.string.subagents_high
    "xhigh" -> R.string.subagents_xhigh
    "max" -> R.string.subagents_max
    else -> null
}
