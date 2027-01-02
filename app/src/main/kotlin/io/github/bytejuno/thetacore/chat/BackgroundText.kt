package io.github.bytejuno.thetacore.chat

import io.github.bytejuno.thetacore.ThetaApplication
import io.github.bytejuno.thetacore.agent.protocol.*
import io.github.bytejuno.thetacore.agent.provider.openai.OpenAiRunSnapshot
import io.github.bytejuno.thetacore.usage.UsageSource
import kotlinx.coroutines.flow.collect

internal suspend fun ThetaApplication.generateBackgroundText(model: OpenAiRunSnapshot, request: ChatRequest): String {
    require(request.tools.isEmpty() && request.toolChoice == ToolChoice.None)
    val target = model.target(modelTransport)
    val result = StringBuilder()
    var finished = false
    var latestUsage: TokenUsage? = null
    try {
        target.provider.chat(request, target.credentials).collect { event ->
            when (event) {
                is ModelEvent.Usage -> latestUsage = event.usage
                is ModelEvent.TextDelta -> {
                    check(!finished && result.length + event.text.length <= 512)
                    result.append(event.text)
                }
                is ModelEvent.Finished -> { check(event.reason == FinishReason.STOP); finished = true }
                is ModelEvent.Failed, is ModelEvent.ToolCallStart -> error("Background text unavailable")
                else -> Unit
            }
        }
    } finally {
        latestUsage?.let { usage ->
            runCatching {
                usageLedger.record(model.settings.providerId, model.settings.model, model.protocol,
                    UsageSource.BACKGROUND, sessionId = null, usage = usage)
            }
        }
    }
    check(finished)
    return result.toString()
}
