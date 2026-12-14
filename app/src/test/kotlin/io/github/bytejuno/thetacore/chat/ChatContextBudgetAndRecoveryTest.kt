package io.github.bytejuno.thetacore.chat

import io.github.bytejuno.thetacore.R
import io.github.bytejuno.thetacore.agent.protocol.*
import io.github.bytejuno.thetacore.agent.provider.openai.*
import kotlinx.serialization.json.*
import org.junit.Assert.*
import org.junit.Test

class ChatContextBudgetAndRecoveryTest {
    @Test fun savedWindowCannotExpandSmallerTargetAfterSwitch() {
        assertEquals(8_192L, effectiveChatWindow(128_000L, 8_192L))
        assertEquals(8_192L, effectiveChatWindow(8_192L, 128_000L))
        assertEquals(8_192L, effectiveChatWindow(8_192L, null))
        assertEquals(8_192L, effectiveChatWindow(null, 8_192L))
        assertNull(effectiveChatWindow(null, null))
    }

    @Test fun tokenEstimatorScalesUtf8BytesAndDiscountsOpaqueReasoningReplay() {
        val config = OpenAiResponsesConfig("p", "https://example.invalid/v1", setOf("gpt-6.2-sol"))
        val codec = OpenAiResponsesCodec(config)
        val plain = chatRequest("gpt-6.2-sol") {
            messages = listOf(message(Role.USER, textPart("a".repeat(30_000))))
        }
        val plainBytes = codec.estimateRequestBytes(plain)
        val plainTokens = requireNotNull(estimateChatRequestTokens(plain, codec::estimateRequestBytes))
        assertTrue("Expected ~3 bytes/token estimate ($plainTokens) to be well below raw bytes ($plainBytes)", plainTokens < plainBytes / 2)
        assertTrue("Expected conservative estimate above 9k tokens, got $plainTokens", plainTokens > 9_000L)

        // Simulate 10 reasoning turns each carrying a 40 KB opaque encrypted_content payload (~400 KB raw ciphertext).
        val replayMessages = buildList {
            add(message(Role.USER, textPart("continue")))
            repeat(10) { i ->
                val payload = buildJsonObject {
                    put("v", 1)
                    put("provider", config.providerId)
                    put("endpoint", config.endpoint.toString())
                    putJsonObject("item") {
                        put("type", "reasoning")
                        put("id", "rs_$i")
                        putJsonArray("summary") {
                            addJsonObject {
                                put("type", "summary_text")
                                put("text", "step $i reasoning")
                            }
                        }
                        put("encrypted_content", "E".repeat(40_000))
                        put("status", "completed")
                    }
                }.toString()
                add(
                    message(
                        Role.ASSISTANT,
                        reasoningPart("step $i reasoning", replayData("openai-responses", "gpt-6.2-sol", payload)),
                        textPart("step $i done"),
                    ),
                )
            }
        }
        val withHugeEncryptedReplay = chatRequest("gpt-6.2-sol") {
            messages = replayMessages
        }
        val rawReplayBytes = codec.estimateRequestBytes(withHugeEncryptedReplay)
        assertTrue("Expected raw bytes over 400 KB, got $rawReplayBytes", rawReplayBytes > 400_000L)
        val replayTokens = requireNotNull(estimateChatRequestTokens(withHugeEncryptedReplay, codec::estimateRequestBytes))
        assertTrue(
            "Opaque reasoning ciphertext (~400 KB) must not exhaust a 400k window; got $replayTokens tokens",
            replayTokens < 30_000L,
        )
    }

    @Test fun validRecoveryWindowBlocksUnchangedSummaryWindowOnBudgetPause() {
        // First time enabling summary on a BUDGET pause (currentSummaryWindow == null): same window is allowed.
        assertTrue(
            validRecoveryWindow(
                action = ChatRecoveryAction.SUMMARIZE,
                window = 400_000L,
                current = 400_000L,
                currentSummaryWindow = null,
                budgetPause = true,
            ),
        )
        // Already paused on BUDGET with summary active at 400,000: same window must be blocked in UI.
        assertFalse(
            validRecoveryWindow(
                action = ChatRecoveryAction.SUMMARIZE,
                window = 400_000L,
                current = 400_000L,
                currentSummaryWindow = 400_000L,
                budgetPause = true,
            ),
        )
        // Increasing window above 400,000 unlocks SUMMARIZE again.
        assertTrue(
            validRecoveryWindow(
                action = ChatRecoveryAction.SUMMARIZE,
                window = 500_000L,
                current = 400_000L,
                currentSummaryWindow = 400_000L,
                budgetPause = true,
            ),
        )
        // READMIT still requires strictly larger window regardless of summary state.
        assertFalse(
            validRecoveryWindow(
                action = ChatRecoveryAction.READMIT,
                window = 400_000L,
                current = 400_000L,
                currentSummaryWindow = null,
                budgetPause = true,
            ),
        )
    }

    @Test fun unchangedBudgetReadmissionStringExists() {
        assertNotEquals(0, R.string.checkpoint_window_unchanged)
    }
}
