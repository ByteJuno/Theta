package io.github.bytejuno.thetacore.provider

import android.content.Context

/** Only catalog identifiers are saved. Credentials and endpoints remain in the provider store. */
internal class SessionChatModels(context: Context) {
    private val preferences = context.getSharedPreferences("session_chat_models", Context.MODE_PRIVATE)

    @Synchronized fun get(session: String): ModelRef? {
        val provider = preferences.getString("provider:$session", null) ?: return null
        return ModelRef(provider, requireNotNull(preferences.getString("model:$session", null)))
    }

    @Synchronized fun set(session: String, ref: ModelRef?) {
        require(session.isNotBlank())
        preferences.edit().putString("provider:$session", ref?.providerId)
            .putString("model:$session", ref?.modelId).apply()
    }

    fun catalog(session: String?, base: ProviderCatalog): ProviderCatalog {
        val ref = session?.let(::get) ?: return base
        // Never silently substitute a different provider for an unavailable pinned model.
        return base.copy(bindings = base.bindings.copy(activeChatModelRef = ref))
    }
}
