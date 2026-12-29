package io.github.bytejuno.thetacore.provider

import android.content.Context
import io.github.bytejuno.thetacore.agent.run.ChatModelRoute
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow

internal class ScheduledModelSnapshot(val providerName: String,
    val snapshot: io.github.bytejuno.thetacore.agent.provider.openai.OpenAiRunSnapshot)

/** A null model follows the current session. Null effort explicitly uses the protocol default. */
internal data class QuickModelChoice(val model: ModelRef? = null, val effort: String? = CONFIGURED) {
    companion object { const val CONFIGURED = "@configured" }
    fun select(ref: ModelRef?, base: ProviderCatalog): QuickModelChoice {
        require(ref == null || base.availableChatModel(ref) != null)
        return copy(model = ref, effort = if (effort == null || effort in base.reasoningChoices(ref)) effort else CONFIGURED)
    }

    fun catalog(base: ProviderCatalog): ProviderCatalog {
        val ref = model ?: base.bindings.activeChatModelRef ?: return base
        val bound = base.copy(bindings = base.bindings.copy(activeChatModelRef = ref))
        if (effort == CONFIGURED || bound.availableChatModel() == null ||
            (effort != null && effort !in bound.reasoningChoices(ref))) return bound
        return bound.copy(providers = bound.providers.map { provider ->
            if (provider.connection.providerId != ref.providerId || provider.connection.protocol == "plugin") provider
            else provider.copy(models = provider.models.map { item ->
                if (item.modelId != ref.modelId) item else item.withSelectedReasoningLevel(effort)
            })
        })
    }
}

internal fun ProviderCatalog.quickRoute(): ChatModelRoute? {
    val ref = bindings.activeChatModelRef ?: return null
    val model = availableChatModel(ref) ?: return null
    return ChatModelRoute(ref.providerId, ref.modelId, model.parameters.reasoningLevel)
}

/** Only identifiers are persisted. Both settings and quick windows observe this same instance. */
internal class QuickChatModels(context: Context, storeName: String = "quick_chat_model") {
    private val store = context.getSharedPreferences(storeName, Context.MODE_PRIVATE)
    private val mutable = MutableStateFlow(read())
    val choice = mutable.asStateFlow()
    private fun read(): QuickModelChoice {
        val provider = store.getString("provider", null)
        val model = store.getString("model", null)
        return QuickModelChoice(if (provider == null || model == null) null else ModelRef(provider, model),
            store.getString("effort", QuickModelChoice.CONFIGURED)?.ifEmpty { null })
    }

    @Suppress("UseKtx")
    @Synchronized fun update(change: (QuickModelChoice) -> QuickModelChoice): QuickModelChoice {
        val next = change(mutable.value)
        if (next == mutable.value) return next
        check(store.edit().putString("provider", next.model?.providerId).putString("model", next.model?.modelId)
            .putString("effort", next.effort.orEmpty()).commit())
        mutable.value = next
        return next
    }
}

/** The main composer opts into this per-run route only with an explicit command. */
internal fun QuickModelChoice.forScreenTask(text: String, quickWindow: Boolean): QuickModelChoice? {
    if (quickWindow || model == null && effort == QuickModelChoice.CONFIGURED) return null
    val input = text.trimStart()
    return takeIf { input.startsWith("/screen") && input.getOrNull(7)?.isWhitespace() == true &&
        input.drop(8).isNotBlank() }
}
