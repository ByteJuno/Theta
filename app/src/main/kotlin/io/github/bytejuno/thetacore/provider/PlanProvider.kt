package io.github.bytejuno.thetacore.provider

import io.github.bytejuno.thetacore.agent.protocol.Credentials
import io.github.bytejuno.thetacore.agent.provider.openai.*
import io.github.bytejuno.thetacore.agent.transport.ModelTransport
import io.github.bytejuno.thetacore.agent.transport.OkHttpModelTransport
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.channelFlow
import kotlinx.serialization.json.*

/** Shared across catalog refreshes, replaced on reauthorization. Cancels only this account. */
internal class PlanStreams {
    private val running = mutableSetOf<Job>()
    private var closed = false

    fun <T> guard(source: Flow<T>): Flow<T> = channelFlow {
        val job = coroutineContext[Job]!!
        synchronized(running) {
            check(!closed)
            running.add(job)
        }
        try {
            source.collect { send(it) }
        } finally {
            synchronized(running) { running.remove(job) }
        }
    }

    fun close() {
        val active = synchronized(running) {
            closed = true
            running.toList()
        }
        active.forEach { it.cancel() }
    }
}

private const val PLAN_PREFIX = "plan."
internal fun planProviderId(id: String) = PLAN_PREFIX + id

internal fun ProviderCatalog.usesChatGptPlan(): Boolean {
    val ref = bindings.activeChatModelRef ?: return false
    if (!ref.providerId.startsWith(PLAN_PREFIX)) return false
    val (source, models) = providers.firstOrNull { it.connection.providerId == ref.providerId } ?: return false
    return source.enabled && source.noAuth && source.protocol == "plugin" && source.baseUrl == PLAN_API &&
        models.any { it.chat && it.modelId == ref.modelId }
}

/** Kept outside the editable connection and the SDK. Only the fixed Responses endpoint gets a bearer. */
internal class PlanProvider(
    private val registration: String, label: String, models: List<EnabledModel>,
    private val streams: PlanStreams = PlanStreams(), private val access: suspend () -> String,
) {
    val id = planProviderId(registration)
    val configured = ConfiguredProvider(
        ProviderConnection(providerId = id, displayName = label, baseUrl = PLAN_API, protocol = "plugin", noAuth = true),
        models.toList(),
    )
    fun withEfforts(levels: Map<String, String?>): PlanProvider {
        if (levels.isEmpty()) return this
        val models = configured.models.map { item ->
            val level = levels[item.modelId]
            if (item.modelId !in levels || (level != null && item.reasoningLevels?.contains(level) == false)) item
            else item.withSelectedReasoningLevel(level)
        }
        return PlanProvider(registration, configured.connection.displayName, models, streams, access)
    }

    fun snapshot(model: String): OpenAiRunSnapshot? {
        val info = configured.models.singleOrNull { it.modelId == model } ?: return null
        return snapshot(model, info.parameters.reasoningLevel)
    }

    fun snapshot(model: String, effort: String?): OpenAiRunSnapshot? {
        val info = configured.models.singleOrNull { it.modelId == model } ?: return null
        val config = OpenAiResponsesConfig(id, PLAN_API, setOf(model))
        return OpenAiRunSnapshot(
            settings = OpenAiProviderSettings(providerId = id, baseUrl = PLAN_API, model = model,
                parameters = anthropicParameters(info.parameters, effort = effort), reasoningLevels = info.reasoningLevels),
            credentials = Credentials { access() },
            protocol = "openai-responses",
            customProvider = { reader ->
                OpenAiResponsesProvider(config, planTransport(OkHttpModelTransport(), streams), reader)
            },
            modelDisplayName = info.label,
        )
    }
}

internal fun planTransport(delegate: ModelTransport, streams: PlanStreams = PlanStreams()) = ModelTransport { url, body, token ->
    require(url == "$PLAN_API/responses" && token.isNotBlank())
    streams.guard(delegate.exchange(url, planRequest(body), token))
}

internal fun planRequest(body: String): String {
    val original = Json.parseToJsonElement(body).jsonObject
    require(original["store"] == JsonPrimitive(false) && original["stream"] == JsonPrimitive(true))
    val allowed = setOf("model", "input", "stream", "store", "instructions", "include", "reasoning", "text",
        "tool_choice", "parallel_tool_calls")
    val input = original.getValue("input").jsonArray
    val tools = original["tools"]?.jsonArray
    return buildJsonObject {
        original.forEach { (name, value) -> if (name in allowed) put(name, value) }
        if (!tools.isNullOrEmpty()) {
            require(tools.all { it.jsonObject["type"] == JsonPrimitive("function") })
            putJsonArray("input") {
                addJsonObject { put("type", "additional_tools"); put("tools", tools) }
                input.forEach { add(it) }
            }
        }
    }.toString()
}
