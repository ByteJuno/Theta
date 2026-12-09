package io.github.bytejuno.thetacore.provider

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.graphics.luminance
import org.junit.Assert.*
import org.junit.Test
import java.util.Locale

class LlmBrandIconsTest {
    @Test fun modelFamiliesAndAliasesResolveWithoutProviderMetadata() {
        val families = mapOf(
            LlmBrand.OPENAI to listOf("gpt-4.1", "gpt4o", "o1-preview", "o3-mini", "o4-mini", "chatgpt-latest", "dall-e-3", "codex-mini", "openai/custom"),
            LlmBrand.CLAUDE to listOf("claude-sonnet-4", "anthropic/claude-3.7"),
            LlmBrand.GEMINI to listOf("gemini-2.5-pro", "imagen-4"),
            LlmBrand.GEMMA to listOf("gemma3:4b", "google/gemma-3-27b"),
            LlmBrand.DEEPSEEK to listOf("deepseek-chat", "DeepSeek-R1", "deepseek-ai/DeepSeek-V3"),
            LlmBrand.QWEN to listOf("qwen3:8b", "qwen2.5-coder", "qwq-32b", "qvq-72b", "tongyi-plus"),
            LlmBrand.ZAI to listOf("glm-4.5", "glm_5", "glm4", "glm5", "z.ai/custom", "zai-latest"),
            LlmBrand.CHATGLM to listOf("glm-3", "chatglm3-6b", "zhipu-custom"),
            LlmBrand.MOONSHOT to listOf("kimi-k2", "moonshot-v1-8k"),
            LlmBrand.MINIMAX to listOf("MiniMax-M2", "abab6.5s-chat"),
            LlmBrand.DOUBAO to listOf("doubao-pro", "seed-1.6", "ep-20261209"),
            LlmBrand.STEPFUN to listOf("stepfun", "step-3", "step_2", "step3.5-flash"),
            LlmBrand.MIMO to listOf("mimo-v2-flash", "xiaomi/mimo-v2"),
            LlmBrand.HUNYUAN to listOf("hunyuan-t1", "tencent/hunyuan-a13b"),
            LlmBrand.YI to listOf("yi-34b", "01-ai/yi-large"),
            LlmBrand.XAI to listOf("grok-4"),
            LlmBrand.META to listOf("llama-3.3-70b", "meta-llama/Llama-4"),
            LlmBrand.MISTRAL to listOf("mistral-large", "mixtral-8x7b", "codestral-latest", "pixtral-12b"),
        )
        families.forEach { (expected, ids) ->
            ids.forEach { id ->
                assertEquals(id, expected, resolveModelBrand(id))
                assertEquals("alias: $id", expected, resolveModelBrand("deployment-42", label = id))
            }
        }
    }

    @Test fun providerHostsAndNamesCoverEveryBrand() {
        val hosts = mapOf(
            LlmBrand.OPENAI to "https://api.openai.com/v1",
            LlmBrand.ANTHROPIC to "https://api.anthropic.com",
            LlmBrand.GEMINI to "https://generativelanguage.googleapis.com/v1beta",
            LlmBrand.DEEPSEEK to "https://api.deepseek.com/v1",
            LlmBrand.BAILIAN to "https://dashscope.aliyuncs.com/compatible-mode/v1",
            LlmBrand.ZAI to "https://open.bigmodel.cn/api/paas/v4",
            LlmBrand.MOONSHOT to "https://api.moonshot.ai/v1",
            LlmBrand.MINIMAX to "https://api.minimaxi.com/v1",
            LlmBrand.DOUBAO to "https://ark.cn-beijing.volces.com/api/v3",
            LlmBrand.XAI to "https://api.x.ai/v1",
            LlmBrand.META to "https://api.llama.com/v1",
            LlmBrand.MISTRAL to "https://api.mistral.ai/v1",
            LlmBrand.OPENROUTER to "https://openrouter.ai/api/v1",
            LlmBrand.SILICONFLOW to "https://api.siliconflow.cn/v1",
            LlmBrand.STEPFUN to "https://api.stepfun.com/v1",
            LlmBrand.MIMO to "https://api.xiaomimimo.com/v1",
            LlmBrand.HUNYUAN to "https://api.hunyuan.cloud.tencent.com/v1",
            LlmBrand.YI to "https://api.lingyiwanwu.com/v1",
            LlmBrand.OLLAMA to "http://localhost:11434/v1",
            LlmBrand.GENERIC to "https://example.invalid/v1",
        )
        hosts.forEach { (expected, url) ->
            assertEquals(url, expected, resolveProviderBrand("openai-chat", url))
            assertEquals(url, expected, resolveModelBrand("deployment-42", baseUrl = url))
            val connection = ProviderConnection("test", "Gateway", url)
            assertEquals(url, expected, resolveProviderBrand(connection))
        }
        val names = mapOf(
            LlmBrand.OPENAI to "OpenAI", LlmBrand.ANTHROPIC to "Anthropic",
            LlmBrand.CLAUDE to "Claude", LlmBrand.GEMMA to "Gemma", LlmBrand.CHATGLM to "ChatGLM",
            LlmBrand.GEMINI to "Gemini", LlmBrand.DEEPSEEK to "DeepSeek",
            LlmBrand.QWEN to "Qwen", LlmBrand.BAILIAN to "DashScope", LlmBrand.ZAI to "Zhipu",
            LlmBrand.MOONSHOT to "Moonshot", LlmBrand.MINIMAX to "MiniMaxi",
            LlmBrand.DOUBAO to "Volcengine", LlmBrand.XAI to "xAI",
            LlmBrand.META to "Meta", LlmBrand.MISTRAL to "Mistral",
            LlmBrand.OPENROUTER to "OpenRouter", LlmBrand.OLLAMA to "LM Studio",
            LlmBrand.SILICONFLOW to "SiliconFlow", LlmBrand.STEPFUN to "StepFun",
            LlmBrand.MIMO to "MiMo", LlmBrand.HUNYUAN to "Hunyuan", LlmBrand.YI to "Yi",
            LlmBrand.GENERIC to "Private gateway",
        )
        names.forEach { (expected, name) ->
            assertEquals(name, expected, resolveProviderBrand(null, displayName = name))
            assertEquals(name, expected, resolveModelBrand(null, providerName = name))
        }
    }

    @Test fun modelFamilyWinsOverGatewayHostProtocolAndAlias() {
        assertEquals(LlmBrand.CLAUDE, resolveModelBrand("claude-sonnet-4", "GPT alias", "OpenRouter",
            "https://openrouter.ai/api/v1", "openai-responses", true))
        assertEquals(LlmBrand.CLAUDE, resolveModelBrand("openai/claude-sonnet-4", baseUrl = "https://api.openai.com"))
        assertEquals(LlmBrand.META, resolveModelBrand("llama3.3", baseUrl = "http://localhost:11434", noAuth = true))
        assertEquals(LlmBrand.QWEN, resolveModelBrand("private-id", label = "Qwen3", baseUrl = "https://openrouter.ai"))
        assertEquals(LlmBrand.OPENROUTER, resolveProviderBrand("anthropic", "https://openrouter.ai", "Claude"))
        assertEquals(LlmBrand.GENERIC, resolveProviderBrand("openai-chat", "https://proxy.invalid"))
    }

    @Test fun providerAndModelMarksStayDistinctAcrossGateways() {
        assertEquals(LlmBrand.ANTHROPIC, resolveProviderBrand("anthropic"))
        assertEquals(LlmBrand.CLAUDE, resolveModelBrand("claude-sonnet", protocol = "anthropic"))
        assertEquals(LlmBrand.BAILIAN, resolveProviderBrand(null, "https://dashscope.aliyuncs.com"))
        assertEquals(LlmBrand.QWEN, resolveModelBrand("qwen3", baseUrl = "https://dashscope.aliyuncs.com"))
        assertEquals(LlmBrand.ZAI, resolveProviderBrand(null, "https://open.bigmodel.cn"))
        assertEquals(LlmBrand.CHATGLM, resolveModelBrand("chatglm3", baseUrl = "https://open.bigmodel.cn"))
        assertEquals(LlmBrand.ZAI, resolveModelBrand("glm-4.5", baseUrl = "https://api.siliconflow.cn"))
        assertEquals(LlmBrand.GEMMA, resolveModelBrand("gemma3", protocol = "gemini"))
        listOf("https://openrouter.ai/api/v1", "https://api.siliconflow.cn/v1", "https://proxy.invalid/v1").forEach { host ->
            assertEquals(LlmBrand.CLAUDE, resolveModelBrand("openai/claude-sonnet-4", baseUrl = host))
            assertEquals(LlmBrand.QWEN, resolveModelBrand("qwen3", baseUrl = host))
            assertEquals(LlmBrand.MIMO, resolveModelBrand("mimo-v2", baseUrl = host))
        }
    }

    @Test fun providerAliasesAndRegionalNamesResolve() {
        val names = mapOf(
            LlmBrand.SILICONFLOW to listOf("siliconflow", "\u7845\u57fa", "\u7845\u57fa\u6d41\u52a8"),
            LlmBrand.BAILIAN to listOf("dashscope", "bailian", "\u767e\u70bc", "aliyun"),
            LlmBrand.ZAI to listOf("z.ai", "zhipu", "\u667a\u8c31"),
            LlmBrand.MOONSHOT to listOf("moonshot", "kimi", "\u6708\u4e4b\u6697\u9762"),
            LlmBrand.DOUBAO to listOf("volces", "volcengine", "doubao", "\u8c46\u5305", "\u706b\u5c71"),
            LlmBrand.STEPFUN to listOf("stepfun", "\u9636\u8dc3"),
            LlmBrand.MIMO to listOf("mimo", "xiaomimimo"),
            LlmBrand.HUNYUAN to listOf("hunyuan", "\u6df7\u5143"),
            LlmBrand.YI to listOf("lingyiwanwu", "01.ai"),
            LlmBrand.XAI to listOf("x.ai", "xai", "grok"),
            LlmBrand.OLLAMA to listOf("[::1]", "vllm", "LM Studio"),
        )
        names.forEach { (brand, aliases) -> aliases.forEach { alias ->
            assertEquals(alias, brand, resolveProviderBrand(null, displayName = alias))
        } }
    }

    @Test fun protocolAndNoAuthFallbacksRespectPriority() {
        mapOf("anthropic" to LlmBrand.ANTHROPIC, "gemini" to LlmBrand.GEMINI,
            "openai-responses" to LlmBrand.OPENAI, "plugin" to LlmBrand.GENERIC).forEach { (protocol, expected) ->
            assertEquals(expected, resolveProviderBrand(protocol, noAuth = true))
            assertEquals(expected, resolveModelBrand(null, protocol = protocol, noAuth = true))
        }
        assertEquals(LlmBrand.OLLAMA, resolveProviderBrand("openai-chat", noAuth = true))
        assertEquals(LlmBrand.OLLAMA, resolveModelBrand("custom", noAuth = true))
        assertEquals(LlmBrand.GENERIC, resolveModelBrand(null))
        assertEquals(LlmBrand.GENERIC, resolveModelBrand("unknown-family"))
        assertEquals(LlmBrand.GENERIC, resolveProviderBrand(null))
        assertEquals(LlmBrand.GENERIC, resolveProviderBrand("unknown"))
    }

    @Test fun localHostsBareHostsAndAlternateProviderDomainsResolve() {
        listOf("localhost:11434/v1", "http://127.0.0.1:1234/v1", "http://[::1]:11434/v1", "ollama:11434", "lmstudio:1234", "vllm:8000")
            .forEach { assertEquals(it, LlmBrand.OLLAMA, resolveProviderBrand(null, it)) }
        listOf("ollama", "localhost", "127.0.0.1", "lmstudio", "vllm")
            .forEach { assertEquals(it, LlmBrand.OLLAMA, resolveProviderBrand(null, displayName = it)) }
        assertEquals(LlmBrand.OPENROUTER, resolveProviderBrand(null, " OPENROUTER.AI.:443/api "))
        assertEquals(LlmBrand.BAILIAN, resolveProviderBrand(null, "dashscope-intl.aliyuncs.com"))
        assertEquals(LlmBrand.DOUBAO, resolveProviderBrand(null, "api.volcengine.com"))
        assertEquals(LlmBrand.ZAI, resolveProviderBrand(null, "api.z.ai"))
        assertEquals(LlmBrand.MOONSHOT, resolveProviderBrand(null, "api.moonshot.cn"))
        assertEquals(LlmBrand.MINIMAX, resolveProviderBrand(null, "api.minimax.io"))
    }

    @Test fun unrelatedWordsAndUrlPathsDoNotMasqueradeAsBrands() {
        listOf("seedling", "gptastic", "o10-custom", "myclaude", "epic", "llamazing", "yield", "my-yiwen", "stepwise", "mimosa", "gemmatic").forEach {
            assertEquals(it, LlmBrand.GENERIC, resolveModelBrand(it))
        }
        listOf("https://api.openai.com.evil.invalid/v1", "https://proxy.invalid/openai/claude",
            "https://api.openai.com@proxy.invalid/v1", "https://proxy.invalid/?host=localhost", "not a URL")
            .forEach { assertEquals(it, LlmBrand.GENERIC, resolveProviderBrand(null, it)) }
        val before = Locale.getDefault()
        try {
            Locale.setDefault(Locale.forLanguageTag("tr-TR"))
            assertEquals(LlmBrand.GEMINI, resolveModelBrand("GEMINI-2.5"))
            assertEquals(LlmBrand.MINIMAX, resolveProviderBrand(null, displayName = "MINIMAX"))
        } finally { Locale.setDefault(before) }
    }

    @Test fun catalogAndConnectionOverloadsKeepProviderAndModelIdentitySeparate() {
        val connection = ProviderConnection("router", "OpenRouter", "https://openrouter.ai/api/v1")
        val model = EnabledModel("deployment", alias = "Claude Sonnet")
        val ref = ModelRef(connection.providerId, model.modelId)
        val catalog = ProviderCatalog(listOf(ConfiguredProvider(connection, listOf(model))), ModelBindings(activeChatModelRef = ref))
        assertEquals(LlmBrand.OPENROUTER, resolveProviderBrand(connection))
        assertEquals(LlmBrand.CLAUDE, resolveModelBrand(connection, model))
        assertEquals(LlmBrand.CLAUDE, resolveModelBrand(catalog, ref))
        assertEquals(LlmBrand.GENERIC, resolveModelBrand(catalog, null))
        assertEquals(LlmBrand.QWEN, resolveModelBrand(catalog, ModelRef("missing", "qwen3")))
        val choice = catalog.choices(ModelPurpose.CHAT, "").single()
        assertEquals(connection.protocol, choice.protocol)
        assertEquals(connection.baseUrl, choice.baseUrl)
        assertFalse(choice.noAuth)
        val local = ProviderConnection("local", "Local", "http://localhost:11434", noAuth = true)
        assertTrue(ProviderCatalog(listOf(ConfiguredProvider(local, listOf(model)))).choices(ModelPurpose.CHAT, "").single().noAuth)
    }

    @Test fun everyBrandHasUniqueResourcesAndReadableLightAndDarkAccents() {
        val brands = LlmBrand.entries
        assertEquals(24, brands.size)
        assertEquals(22, brands.count { it.fullColor })
        assertEquals(setOf(LlmBrand.OLLAMA, LlmBrand.GENERIC), brands.filterNot { it.fullColor }.toSet())
        assertEquals(brands.size, brands.map { it.iconRes }.toSet().size)
        brands.forEach { brand ->
            assertTrue(brand.name, brand.iconRes != 0)
        }
        brands.filterNot { it.fullColor }.forEach { brand ->
            assertNotEquals(brand.lightAccent, brand.darkAccent)
            listOf(brand.lightAccent, brand.darkAccent).forEach { assertNotEquals(Color.Black, it) }
            // 4.5:1 for plain surfaces; 3:1 WCAG non-text contrast for the framed marks.
            listOf(Color.White, Color(0xFFF3F3F3)).forEach { bg ->
                assertTrue(brand.name, contrast(brand.lightAccent, bg) >= 4.5f)
                assertTrue(brand.name, contrast(brand.lightAccent, brand.lightAccent.copy(alpha = 0.12f).compositeOver(bg)) >= 3f)
            }
            listOf(Color.Black, Color(0xFF242424), Color(0xFF2A2A2A)).forEach { bg ->
                assertTrue(brand.name, contrast(brand.darkAccent, bg) >= 4.5f)
                assertTrue(brand.name, contrast(brand.darkAccent, brand.darkAccent.copy(alpha = 0.18f).compositeOver(bg)) >= 3f)
            }
        }
    }

    private fun contrast(a: Color, b: Color): Float {
        val x = a.luminance(); val y = b.luminance()
        return (maxOf(x, y) + 0.05f) / (minOf(x, y) + 0.05f)
    }
}
