package io.github.bytejuno.thetacore.provider

import io.github.bytejuno.thetacore.R

internal enum class ModelPurpose(val title: Int) {
    CHAT(R.string.providers_chat_binding), IMAGE(R.string.providers_image_binding);

    fun active(catalog: ProviderCatalog) = when (this) {
        CHAT -> catalog.bindings.activeChatModelRef
        IMAGE -> catalog.bindings.activeImageModelRef
    }

    fun accepts(model: EnabledModel) = when (this) {
        CHAT -> model.chat
        IMAGE -> model.image
    }
}

internal data class ModelChoice(
    val ref: ModelRef, val label: String, val provider: String,
    val protocol: String, val baseUrl: String, val noAuth: Boolean = false,
    val contextWindow: Int? = null, val hasReasoning: Boolean = false,
)

internal fun ProviderCatalog.choices(purpose: ModelPurpose, query: String, providerIdFilter: String? = null): List<ModelChoice> {
    val terms = query.trim().split(Regex("\\s+")).filter(String::isNotEmpty)
    return providers.filter { it.connection.enabled && (providerIdFilter == null || it.connection.providerId == providerIdFilter) }.flatMap { (connection, models) ->
        models.filter(purpose::accepts)
            .filter { model ->
                terms.all { term ->
                    connection.displayName.contains(term, true) || model.label.contains(term, true) ||
                        model.modelId.contains(term, true)
                }
            }
            .map { ModelChoice(ModelRef(connection.providerId, it.modelId), it.label, connection.displayName,
                connection.protocol, connection.baseUrl, connection.noAuth, it.contextWindow,
                it.parameters.reasoningLevel != null || !it.reasoningLevels.isNullOrEmpty()) }
    }.sortedByDescending { it.ref == purpose.active(this) }
}

internal fun ModelChoice.listKey() = buildString {
    append(ref.providerId.length)
    append(':')
    append(ref.providerId)
    append(ref.modelId)
}

internal enum class ChatModelAccess { CONNECT, CHOOSE, READY }

internal fun ProviderCatalog.availableChatModel(ref: ModelRef? = bindings.activeChatModelRef): EnabledModel? {
    if (ref == null) return null
    return providers.firstOrNull { it.connection.enabled && it.connection.providerId == ref.providerId }
        ?.models?.firstOrNull { it.chat && it.modelId == ref.modelId }
}

internal fun ProviderCatalog.chatModelAccess(): ChatModelAccess {
    if (availableChatModel() != null) return ChatModelAccess.READY
    return if (providers.any { it.connection.enabled && it.models.any(EnabledModel::chat) })
        ChatModelAccess.CHOOSE else ChatModelAccess.CONNECT
}
