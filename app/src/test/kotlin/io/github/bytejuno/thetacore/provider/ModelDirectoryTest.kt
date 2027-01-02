package io.github.bytejuno.thetacore.provider

import android.app.Application
import android.graphics.Bitmap
import androidx.activity.ComponentActivity
import androidx.compose.runtime.*
import androidx.compose.foundation.layout.Column
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.unit.Density
import io.github.bytejuno.thetacore.modalCaptureTarget
import io.github.bytejuno.thetacore.ui.theme.*
import java.io.File
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [33], qualifiers = "zh-w360dp-h760dp-mdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class ModelDirectoryTest {
    @get:Rule val rule = createEmptyComposeRule()

    private fun screen(style: UiStyle = UiStyle.HYPER, scale: Float = 1f, content: @Composable () -> Unit, test: () -> Unit) {
        val controller = Robolectric.buildActivity(ComponentActivity::class.java).setup().visible()
        try {
            val activity = controller.get()
            runBlocking { themePreferenceStore(activity).setUiStyle(style) }
            activity.setContentView(ComposeView(activity).apply { setContent {
                CompositionLocalProvider(LocalDensity provides Density(1f, scale)) {
                    ThetaTheme(systemDark = style == UiStyle.HYPER) { content() }
                }
            } })
            test()
        } finally { controller.pause().stop().destroy() }
    }

    private fun capture(name: String) {
        val root = System.getenv("THETA_UI_EVIDENCE") ?: return
        File(root, name).outputStream().use {
            check(rule.modalCaptureTarget().captureToImage().asAndroidBitmap().compress(Bitmap.CompressFormat.PNG, 100, it))
        }
    }
    private fun text(value: String) = rule.onNodeWithText(value)
    private fun input(value: String) = rule.onNode(hasSetTextAction() and hasAnyAncestor(isDialog())).performTextReplacement(value)

    @Test fun rankedSearchPreservesIdentityAndMatchesAcrossAliasAndProvider() {
        val ids = listOf("deepseek-v4.1-flash", "v4-flash", "V4Flash", "v4flash-extra", "flash-v5")
        assertEquals(listOf("V4Flash", "v4flash-extra", "v4-flash", "deepseek-v4.1-flash"),
            ids.modelResults("v4flash") { rank(it) })
        assertNotNull(ModelLookup("云端 v4flash 写作").rank(ids.first(), "写作助手", "云端服务"))
        assertNull(ModelLookup("124").rank("v12-3.4"))
        assertNull(ModelLookup("flash beginner").rank(ids.first()))
        assertEquals(listOf("deepseek-v4.1-flash"), ids.modelResults("DEEP seek/flash") { rank(it) })
    }

    @Test fun candidatesKeepProviderOrderAndIgnoreDuplicatesAndUnavailableIds() {
        val c = RemoteCandidates(listOf("b", "b", "embedding", "a", "existing", " ", "X".repeat(257)), setOf("existing"))
        assertEquals(listOf("b", "a"), c.results("", true, true))
        assertEquals(listOf("embedding"), c.results("embedding", true, false))
        assertEquals(listOf("b", "a"), c.chosen(setOf("a", "existing", "b", "removed")))
        assertEquals(255, c.capacity)
    }

    @Test fun largeProviderFilterSearchesVerticallyAndKeepsTheModelQuery() {
        val providers = List(30) { i ->
            ConfiguredProvider(ProviderConnection("lab-$i", "实验室 $i", "https://example.invalid"),
                listOf(EnabledModel("aurora-$i", alias = "轻量版 $i")))
        }
        assertEquals(listOf(providers.last()), providers.providerResults("实验室 轻量 29"))
        assertTrue(providers.providerResults("unknown").isEmpty())
        var picked: ModelRef? = null
        screen(content = {
            ProviderModelSheet(ProviderCatalog(providers), ModelPurpose.CHAT, true, false, null, {}, { picked = it })
        }) {
            input("aurora")
            text("全部服务商").performClick()
            rule.onAllNodes(hasSetTextAction()).onLast().performTextReplacement("实验室 29")
            rule.onAllNodesWithText("实验室 29").onLast().performClick()
            text("轻量版 29").assertIsDisplayed().performClick()
            text("轻量版 0").assertDoesNotExist()
            text("aurora").assertExists()
            assertEquals(ModelRef("lab-29", "aurora-29"), picked)
        }
    }

    @Test fun offlineCommunityDirectoryCreatesAReviewedSelection() {
        var imported = emptyList<EnabledModel>()
        screen(content = {
            CommunityModelPicker(null, {}) { _, models -> imported = models }
        }) {
            input("api.openai.com")
            rule.waitUntil(15_000) { rule.onAllNodesWithText("OpenAI").fetchSemanticsNodes().isNotEmpty() }
            text("OpenAI").assertIsDisplayed().performClick()
            input("gpt5")
            capture("community-results.png")
            val result = rule.onAllNodes(isToggleable() and hasText("gpt-5", substring = true)).onFirst()
            result.assertIsDisplayed().performClick()
            text("已选 1").performClick()
            rule.onNode(isToggleable() and hasText("gpt-5", substring = true)).assertIsDisplayed()
            capture("community-review.png")
            text("添加 1 个模型").performClick()
            assertTrue(imported.single().modelId.startsWith("gpt-5"))
            assertNotNull(imported.single().contextWindow)
        }
    }

    @Test fun reviewShowsTheDirectorySourceAndKeepsTargetProtocolAndEditedModels() {
        val provider = communityProviders("""{"beta":{"name":"Beta","npm":"@ai-sdk/openai-compatible",
            "api":"https://beta.example/v1","models":{"previous":{},"chat-v2":{"name":"写作助手",
            "limit":{"output":8192},"reasoning":true,"release_date":"2026-07-01",
            "cost":{"input":0.00001,"output":0.5},"modalities":{"input":["text","image"]}}}}}""").single()
        val original = EnabledModel("previous", alias = "我的模型")
        var chosen = emptyList<EnabledModel>()
        screen(content = {
            RemoteModelImportSheet(ids = provider.models.keys.toList(), added = setOf(original.modelId),
                protocol = "gemini", providerName = provider.name, endpoint = provider.endpoint,
                enabled = true, close = {}, discovered = provider.models, community = provider, appending = true,
                add = { chosen = provider.addTo(listOf(original), it, null) })
        }) {
            text("https://beta.example/v1").assertIsDisplayed()
            text("OpenAI Chat Completions").assertIsDisplayed()
            rule.onNodeWithText("保留当前连接（Google Gemini），跳过已添加的 1 个模型", substring = true).assertIsDisplayed()
            input("写作")
            val row = rule.onNode(isToggleable() and hasText("写作助手") and hasText("chat-v2"))
            row.performScrollTo().assertIsDisplayed()
            row.assert(hasText("输入 0.00001 / 输出 0.5", substring = true))
            row.assert(hasText("图片输入", substring = true) and hasText("2026-07-01", substring = true))
            row.performClick()
            text("已选 1").performScrollTo().performClick()
            text("https://beta.example/v1").assertIsDisplayed()
            capture("community-target-review.png")
            text("添加 1 个模型").performClick()
            assertSame(original, chosen.first())
            assertEquals("chat-v2", chosen.last().modelId)
        }
    }

    @Test fun editModelRejectsForeignAddressAndResetsToConnectionDefaults() {
        val routed = EnabledModel("test", protocolOverride = "openai-responses",
            baseUrlOverride = "https://hub.example/alternate")
        var updated: EnabledModel? = null
        screen(content = {
            ModelEditSheet(routed, "openai-chat", "Hub", "https://hub.example/v1",
                io.github.bytejuno.thetacore.agent.provider.openai.OpenAiChatConfig.Compat(),
                enabled = true, canProbe = true, probe = { error("no requests") }, close = {},
                save = { updated = it }, remove = {}, saved = routed, reuseKey = true)
        }) {
            val address = rule.onNode(hasSetTextAction() and hasText("https://hub.example/alternate"))
            address.performScrollTo().performTextReplacement("https://other.example/v1")
            text("保存").assertIsNotEnabled()
            rule.onNode(hasSetTextAction() and hasText("https://other.example/v1")).performTextReplacement("https://hub.example/v2")
            capture("model-route-edited.png")
            text("保存").assertIsEnabled()
            text("测试模型").performScrollTo().assertIsNotEnabled()
            text("单独设置此模型的协议和地址").performScrollTo().performClick()
            text("保存").performClick()
            assertNotNull(updated)
            assertNull(updated?.baseUrlOverride)
            assertNull(updated?.protocolOverride)
        }
    }

    private fun mixedCatalog() = communityProviders("""{"hub":{"name":"Hub","npm":"@ai-sdk/openai-compatible",
        "api":"https://hub.example/v1","models":{"base-a":{},"native-a":{"provider":{"npm":"@ai-sdk/openai"}},
        "native-b":{"provider":{"shape":"responses"}},"base-plus":{}}}}""").single()

    @Test fun protocolCountsFollowSearchAndReviewKeepsSelectionsAcrossProtocols() {
        val provider = mixedCatalog()
        var imported = emptyList<String>()
        screen(content = {
            RemoteModelImportSheet(ids = provider.models.keys.toList(), added = emptySet(), protocol = provider.protocol,
                providerName = provider.name, endpoint = provider.endpoint, enabled = true, close = {},
                discovered = provider.models, community = provider, add = { imported = it })
        }) {
            text("全部协议（4）").performScrollTo().assertIsDisplayed()
            text("OpenAI Responses · 2").performScrollTo().performClick()
            text("全选").performScrollTo().performClick()
            input("base-plus")
            text("OpenAI Responses · 0").performScrollTo().assertIsDisplayed()
            text("全选").performScrollTo().assertIsNotEnabled()
            text("OpenAI Chat Completions · 1").performScrollTo().performClick()
            text("全选").performScrollTo().performClick()
            input("")
            text("已选 3").performScrollTo().assertIsDisplayed()
            capture("community-protocols.png")
            text("已选 3").performClick()
            text("全部协议（4）").assertDoesNotExist()
            val list = rule.onNode(hasScrollToIndexAction() and hasAnyAncestor(isDialog()))
            for (id in listOf("native-a", "native-b", "base-plus")) {
                list.performScrollToNode(hasText(id))
                rule.onNode(isToggleable() and hasText(id)).assertIsOn()
            }
            text("添加 3 个模型").performClick()
            assertEquals(listOf("native-a", "native-b", "base-plus"), imported)
        }
    }

    @Test fun existingConnectionDoesNotOfferInapplicableCatalogProtocols() {
        val provider = mixedCatalog()
        screen(content = {
            RemoteModelImportSheet(ids = provider.models.keys.toList(), added = emptySet(), protocol = "gemini",
                providerName = provider.name, endpoint = provider.endpoint, enabled = true, close = {},
                discovered = provider.models, community = provider, appending = true, add = {})
        }) {
            text("全部协议（4）").assertDoesNotExist()
            text("OpenAI Responses · 2").assertDoesNotExist()
            text("全选").performScrollTo().performClick()
            text("添加 4 个模型").assertIsEnabled()
        }
    }

    @Test fun modelSpecificAddressRemainsVisibleWhenReviewingTheBatch() {
        val provider = communityProviders("""{"hub":{"name":"Hub","npm":"@ai-sdk/openai-compatible",
            "api":"https://hub.example/v1","models":{"review":{"provider":{"npm":"@ai-sdk/openai",
            "api":"https://hub.example/direct/v1"}}}}}""").single()
        screen(content = {
            RemoteModelImportSheet(ids = listOf("review"), added = emptySet(), protocol = provider.protocol,
                providerName = provider.name, endpoint = provider.endpoint, enabled = true, close = {},
                discovered = provider.models, community = provider, add = {})
        }) {
            val row = rule.onNode(isToggleable() and hasText("review"))
            row.performScrollTo().assert(hasText("https://hub.example/direct/v1", substring = true)).performClick()
            text("已选 1").performScrollTo().performClick()
            row.performScrollTo().assert(hasText("https://hub.example/direct/v1", substring = true))
            capture("community-model-route.png")
        }
    }

    @Test fun crossQuerySelectionReviewAndCapacityWith2048Models() {
        val ids = listOf("existing", "deepseek-v4.1-flash", "aurora-pro", "aurora-lite") + List(2044) { "model-$it" }
        var models = emptyList<String>()
        val added = setOf("existing") + List(253) { "local-$it" }
        screen(content = { RemoteModelImportSheet(ids, added, "openai", "Cloud", "", true, {}) { models = it } }) {
            text("全选").assertIsNotEnabled()
            text("model-2043").assertDoesNotExist()
            capture("directory-import.png")
            input("v4flash")
            text("全选").assertIsEnabled().performClick()
            input("aurora")
            text("全选").assertIsNotEnabled()
            text("aurora-pro").performClick()
            text("aurora-lite").assertIsNotEnabled()
            text("已选 2").performClick()
            text("deepseek-v4.1-flash").assertExists()
            text("aurora-lite").assertDoesNotExist()
            capture("directory-selection.png")
            text("aurora-pro").performClick()
            text("已选 1").performClick()
            text("aurora-lite").assertIsEnabled().performClick()
            text("添加 2 个模型").performClick()
            assertEquals(listOf("deepseek-v4.1-flash", "aurora-lite"), models)
        }
    }

    @Test fun configuredDirectoryCanFindAnAliasAndCancelDefaultRemoval() {
        val models = List(120) { EnabledModel("model-$it", alias = if (it == 112) "中文写作" else null) }
        val catalog = ProviderCatalog(bindings = ModelBindings(activeChatModelRef = ModelRef("cloud", "model-112")))
        var next = models
        screen(content = { Column { ConfiguredModelRows(models, catalog, "cloud", "openai", "Cloud", "", false, true,
            edit = { fail() }, change = { next = it }) } }) {
            text("model-119").assertDoesNotExist()
            text("模型管理 · 120").performClick()
            input("写作 112")
            text("批量选择").performClick()
            text("全选").performClick()
            capture("directory-configured.png")
            text("移除 1 个模型").performClick()
            rule.onNodeWithText("已选模型中包含默认模型", substring = true).assertExists()
            text("取消").performClick()
            assertEquals(models, next)
            input("model-119")
            text("移除 1 个模型").performClick()
            rule.onNodeWithText("有 1 个已选模型不在当前搜索结果中。", substring = true).assertExists()
            text("取消").performClick()
            text("移除 1 个模型").performClick()
            text("删除所选").performClick()
            assertEquals(models.filterNot { it.modelId == "model-112" }, next)
        }
    }

    @Test @Config(qualifiers = "zh-w320dp-h550dp-mdpi")
    fun compactMaterialSheetCanIncludeNonChatAndClearSelections() {
        screen(UiStyle.MATERIAL3, scale = 1.45f, content = {
            RemoteModelImportSheet(listOf("embedding", "existing", "chat"), setOf("existing"), "openai", "Cloud", "", true, {}, {})
        }) {
            text("隐藏非聊天模型").performScrollTo().performClick()
            text("隐藏已添加的模型").performScrollTo().performClick()
            text("全选").performScrollTo().performClick()
            text("添加 2 个模型").assertIsDisplayed()
            text("已选 2").performScrollTo().performClick()
            text("清空已选").performScrollTo().performClick()
            text("添加 0 个模型").assertIsNotEnabled()
        }
    }
}
