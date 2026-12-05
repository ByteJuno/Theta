package io.github.bytejuno.thetacore.agent.run

import io.github.bytejuno.thetacore.agent.protocol.*
import io.github.bytejuno.thetacore.agent.provider.anthropic.*
import io.github.bytejuno.thetacore.agent.provider.gemini.*
import io.github.bytejuno.thetacore.agent.provider.openai.*
import kotlinx.serialization.json.*
import kotlin.test.*

class ToolResultReplayTest {
    @Test fun `Chat rejects result replay it cannot encode but accepts assistant reasoning`() {
        val config = OpenAiChatConfig("p", "https://example.invalid/v1",
            compat = OpenAiChatConfig.Compat(reasoningField = "reasoning_content", replayReasoning = true))
        val replay = OpenAiChatCodec(config).replay("m", "reason")
        checkPlacements(OpenAiChatProvider(config), replay, reasoningPart("reason", replay))
    }

    @Test fun `Responses rejects result replay it cannot encode but accepts assistant reasoning`() {
        val config = OpenAiResponsesConfig("p", "https://example.invalid/v1")
        val replay = OpenAiResponsesCodec(config).replay("m", buildJsonObject {
            put("type", "reasoning"); put("id", "reason-id"); put("summary", JsonArray(emptyList()))
        })
        checkPlacements(OpenAiResponsesProvider(config), replay, reasoningPart(null, replay))
    }

    @Test fun `Anthropic rejects result replay it cannot encode but accepts assistant thinking`() {
        val config = AnthropicConfig("p", "https://example.invalid/v1")
        val replay = AnthropicCodec(config).replay("m", buildJsonObject {
            put("type", "thinking"); put("thinking", "reason"); put("signature", "signature")
        })
        checkPlacements(AnthropicProvider(config), replay, reasoningPart("reason", replay))
    }

    @Test fun `Gemini rejects result replay it cannot encode but accepts signed assistant text`() {
        val config = GeminiConfig("p", "https://example.invalid/v1beta")
        val replay = GeminiCodec(config).replay("m", buildJsonObject {
            put("text", "reason"); put("thoughtSignature", "signature")
        })
        checkPlacements(GeminiProvider(config), replay, textPart("reason", replay))
    }

    private fun checkPlacements(provider: ModelProvider, replay: ReplayData, supported: ContentPart) {
        assertTrue(provider.canReplay(replay, "m"))
        assertTrue(provider.canReplayMessages(listOf(message(Role.ASSISTANT, supported)), "m"))
        val binding = callBinding("p", "request", "response", 0, "wire")
        val call = message(Role.ASSISTANT, toolCallPart(binding, "tool", "{}"))
        fun admits(part: ContentPart.ToolResult) = provider.canReplayMessages(listOf(
            message(Role.USER, textPart("go")), call, message(Role.TOOL, part)), "m")
        assertTrue(admits(toolResultPart(binding.callId, "ordinary result")))
        for (child in listOf(textPart("result", replay),
            mediaPart(MediaKind.IMAGE, blobRef("img", "image/png", 10), replay))) {
            // The envelope is valid for this adapter, but its native format has no result replay slot.
            assertFalse(admits(toolResultPart(binding.callId, listOf(textPart("prefix"), child))))
        }
        val outerData = replay
        val outerReplay = object : ContentPart.ToolResult by toolResultPart(binding.callId, "result") {
            override val replay = outerData
        }
        assertFalse(admits(outerReplay))
    }
}
