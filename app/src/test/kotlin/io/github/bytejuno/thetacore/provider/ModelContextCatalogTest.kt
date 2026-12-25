package io.github.bytejuno.thetacore.provider

import io.github.bytejuno.thetacore.agent.provider.openai.DiscoveredModel
import io.github.bytejuno.thetacore.agent.provider.openai.OpenAiParameters
import io.github.bytejuno.thetacore.storage.SecretCipher
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class ModelContextCatalogTest {
    @get:Rule val temp = TemporaryFolder()

    private fun testCipher() = object : SecretCipher {
        override fun encrypt(plaintext: ByteArray) = plaintext.copyOf()
        override fun decrypt(ciphertext: ByteArray) = ciphertext.copyOf()
    }

    @Test fun inferKnownContextWindowMatchesSuffixesPresetsFamiliesAndRelays() {
        // Explicit K/M suffixes
        assertEquals(32_000, inferKnownContextWindow("moonshot-v1-32k"))
        assertEquals(16_000, inferKnownContextWindow("step-2-16k"))
        assertEquals(1_000_000, inferKnownContextWindow("qwen-long-1m"))
        assertEquals(256_000, inferKnownContextWindow("doubao-pro-256k"))

        // OpenRouter namespaces and tags
        assertEquals(400_000, inferKnownContextWindow("openai/gpt-5.4"))
        assertEquals(200_000, inferKnownContextWindow("anthropic/claude-sonnet-4.6:thinking"))
        assertEquals(1_000_000, inferKnownContextWindow("google/gemini-2.5-pro:free"))

        // Relay & Chinese names
        assertEquals(128_000, inferKnownContextWindow("国内deepseek4.1flash"))
        assertEquals(128_000, inferKnownContextWindow("[vip]gpt-4o"))
        assertEquals(128_000, inferKnownContextWindow("Pro/deepseek-ai/DeepSeek-R1"))

        // Major families
        assertEquals(1_000_000, inferKnownContextWindow("gpt-6.1-sol"))
        assertEquals(400_000, inferKnownContextWindow("gpt-5-mini"))
        assertEquals(1_000_000, inferKnownContextWindow("gpt-4.1-mini"))
        assertEquals(200_000, inferKnownContextWindow("o3-mini"))
        assertEquals(200_000, inferKnownContextWindow("claude-3-7-sonnet-20250219"))
        assertEquals(2_000_000, inferKnownContextWindow("gemini-1.5-pro-latest"))
        assertEquals(1_000_000, inferKnownContextWindow("gemini-4-neon"))
        assertEquals(1_000_000, inferKnownContextWindow("qwen-plus-latest"))
        assertEquals(128_000, inferKnownContextWindow("Qwen3-235B-A22B"))
        assertEquals(256_000, inferKnownContextWindow("kimi-k2-0905-preview"))
        assertEquals(128_000, inferKnownContextWindow("glm-4.5-air"))
        assertEquals(256_000, inferKnownContextWindow("grok-4"))
        assertEquals(131_072, inferKnownContextWindow("grok-3-mini"))
        assertEquals(256_000, inferKnownContextWindow("doubao-seed-1-6-250615"))
        assertEquals(1_000_000, inferKnownContextWindow("MiniMax-M1"))
        assertEquals(200_000, inferKnownContextWindow("MiniMax-M2"))
        assertEquals(256_000, inferKnownContextWindow("mimo-v2-flash"))
        assertEquals(1_000_000, inferKnownContextWindow("llama-4-maverick"))
        assertEquals(128_000, inferKnownContextWindow("llama-3.3-70b-instruct"))
        assertEquals(128_000, inferKnownContextWindow("mistral-large-latest"))
        assertEquals(128_000, inferKnownContextWindow("gemma-3-27b-it"))

        // Generic / unrecognized IDs return null (no false positives on "o1"/"o3"/"o4" substrings)
        assertNull(inferKnownContextWindow("m"))
        assertNull(inferKnownContextWindow("chat"))
        assertNull(inferKnownContextWindow("custom-foo"))
        assertNull(inferKnownContextWindow("pro1-turbo"))
        assertNull(inferKnownContextWindow("local-model"))
        assertNull(inferKnownContextWindow("gemini-model"))
    }

    @Test fun resolveAndBackfillRespectPriorityWithoutOverwritingExplicitValues() {
        val remote = DiscoveredModel("gpt-5.4", displayName = "GPT 5.4", contextWindow = 272_000, maxOutputTokens = 32_000)
        assertEquals(272_000, resolveAutoContextWindow("gpt-5.4", remote, templateWindow = 128_000))
        assertEquals(128_000, resolveAutoContextWindow("custom-id", DiscoveredModel("custom-id"), templateWindow = 128_000))
        assertEquals(128_000, resolveAutoContextWindow("deepseek-chat", DiscoveredModel("deepseek-chat")))
        assertNull(resolveAutoContextWindow("unknown-id", DiscoveredModel("unknown-id", contextWindow = 256)))

        val existing = listOf(
            EnabledModel("gpt-5.4", contextWindow = 500_000, parameters = OpenAiParameters(maxOutputTokens = 4_096)),
            EnabledModel("deepseek-chat", contextWindow = null),
            EnabledModel("unknown-id", contextWindow = null),
        )
        val backfilled = backfillDiscoveredModelMetadata(
            existing,
            mapOf(
                "gpt-5.4" to remote,
                "unknown-id" to DiscoveredModel("unknown-id", contextWindow = 65_536, maxOutputTokens = 8_192),
            ),
        )
        assertEquals(500_000, backfilled[0].contextWindow)
        assertEquals(4_096, backfilled[0].parameters.maxOutputTokens)
        assertEquals(32_000, backfilled[0].catalogMaxOutputTokens)
        assertEquals(4_096, backfilled[0].effectiveMaxOutputTokens)
        assertEquals(128_000, backfilled[1].contextWindow)
        assertEquals(65_536, backfilled[2].contextWindow)
        assertNull(backfilled[2].parameters.maxOutputTokens)
        assertEquals(8_192, backfilled[2].catalogMaxOutputTokens)
        assertEquals(8_192, backfilled[2].effectiveMaxOutputTokens)
    }

    @Test fun parseContextWindowFromErrorCoversMajorProviderFormats() {
        assertEquals(131_072, parseContextWindowFromError("This model's maximum context length is 131072 tokens."))
        assertEquals(200_000, parseContextWindowFromError("prompt is too long: 210500 tokens > 200000 maximum"))
        assertEquals(1_048_576, parseContextWindowFromError("The input token count (1200000) exceeds the maximum number of tokens allowed (1048576)."))
        assertEquals(129_024, parseContextWindowFromError("Range of input length should be [1, 129024]"))
        assertEquals(128_000, parseContextWindowFromError("Input exceeds the model's maximum context length of 128,000 tokens"))
        assertEquals(65_536, parseContextWindowFromError("context window limit: 65,536"))
        assertNull(parseContextWindowFromError("Invalid API key provided"))
        assertNull(parseContextWindowFromError("maximum context length is 500 tokens"))
        assertNull(parseContextWindowFromError(null))
    }

    @Test fun storeBackfillsBlankContextWindowOnlyAndSupportsExplicitUpdate() {
        val store = OpenAiSettingsStore(temp.newFolder(), testCipher())
        val connection = ProviderConnection("p1", "Relay", "https://example.invalid/v1")
        val ref = ModelRef("p1", "custom-blank")
        store.saveProvider(connection, listOf(EnabledModel("custom-blank", contextWindow = null)), "sk-test", activateChat = true)

        // Blank slot gets silently backfilled by Layer 3 recorder
        store.snapshotForNewRun().recordDetectedContextWindow(131_072)
        assertEquals(131_072, store.readProviderCatalog().model(ref)?.contextWindow)

        // Subsequent runtime detection never overwrites an existing saved value
        store.snapshotForNewRun().recordDetectedContextWindow(65_536)
        assertEquals(131_072, store.readProviderCatalog().model(ref)?.contextWindow)

        // Explicit user update (1-tap button) DOES update it
        store.updateChatModelContextWindow(ref, 200_000)
        assertEquals(200_000, store.readProviderCatalog().model(ref)?.contextWindow)

        // Out-of-bounds update is rejected
        assertThrows(IllegalArgumentException::class.java) { store.updateChatModelContextWindow(ref, 512) }
    }
}
