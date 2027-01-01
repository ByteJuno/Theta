package io.github.bytejuno.thetacore.memory

import io.github.bytejuno.thetacore.ThetaApplication
import io.github.bytejuno.thetacore.agent.protocol.*
import io.github.bytejuno.thetacore.plugin.resolveModelSnapshot
import kotlinx.coroutines.withTimeout

/** Reuses configured model credentials and transport. No tools or passthrough server actions. */
internal suspend fun completeMemory(
    host: ThetaApplication, input: String, outputLimit: Int = 4096, onInputTokens: (Long) -> Unit = {},
): String = withTimeout(60_000) {
    val config = resolveModelSnapshot(null, null, host.plugins.modelProviders, host.providerSettings)
    val target = config.target(host.modelTransport)
    val request = chatRequest(config.settings.model) {
        messages = listOf(message(Role.USER, textPart(input)))
        toolChoice = ToolChoice.None; maxOutputTokens = outputLimit
    }
    val text = StringBuilder(); var completed = false
    var latestUsage: TokenUsage? = null
    try {
        target.provider.chat(request, target.credentials).collect { event ->
            when (event) {
                is ModelEvent.Usage -> {
                    latestUsage = event.usage
                    event.usage.inputTokens?.let(onInputTokens)
                }
                is ModelEvent.TextDelta -> { require(text.length + event.text.length <= 32_000); text.append(event.text) }
                is ModelEvent.Finished -> { check(event.reason == FinishReason.STOP); completed = true }
                is ModelEvent.Failed -> error("Memory completion failed")
                is ModelEvent.ToolCallStart -> error("Unexpected memory tool call")
                else -> Unit
            }
        }
    } finally {
        latestUsage?.let { usage ->
            runCatching {
                host.usageLedger.record(
                    providerId = config.settings.providerId,
                    modelId = config.settings.model,
                    protocol = config.protocol,
                    source = io.github.bytejuno.thetacore.usage.UsageSource.BACKGROUND,
                    sessionId = null,
                    usage = usage,
                )
            }
        }
    }
    check(completed); text.toString()
}
