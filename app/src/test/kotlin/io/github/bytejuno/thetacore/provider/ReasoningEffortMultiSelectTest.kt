package io.github.bytejuno.thetacore.provider

import android.app.Application
import androidx.activity.ComponentActivity
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.v2.createEmptyComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import io.github.bytejuno.thetacore.R
import io.github.bytejuno.thetacore.agent.provider.openai.DiscoveredModel
import io.github.bytejuno.thetacore.chat.PLUGIN_PROTOCOL_TAG
import io.github.bytejuno.thetacore.chat.availableReasoningChoices
import io.github.bytejuno.thetacore.sdk.protocol.ChatRequest
import io.github.bytejuno.thetacore.sdk.protocol.Credentials
import io.github.bytejuno.thetacore.sdk.protocol.ModelEvent
import io.github.bytejuno.thetacore.sdk.protocol.ModelInfo
import io.github.bytejuno.thetacore.sdk.protocol.ModelProvider
import io.github.bytejuno.thetacore.sdk.protocol.modelInfo
import io.github.bytejuno.thetacore.ui.theme.ThetaTheme
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [33], qualifiers = "zh-w400dp-h800dp-mdpi")
@GraphicsMode(GraphicsMode.Mode.LEGACY)
class ReasoningEffortMultiSelectTest {
    @get:Rule val rule = createEmptyComposeRule()

    @Test fun availableChoicesCoverOpenAiChatPluginAndExplicitDisable() {
        assertEquals(
            listOf(null, "low", "medium", "high", "xhigh"),
            availableReasoningChoices("openai-chat", "gpt-5.2", null, null),
        )
        assertEquals(
            listOf(null, "low", "medium", "high"),
            availableReasoningChoices(PLUGIN_PROTOCOL_TAG, "claude/claude-sonnet-4-6", null, null),
        )
        assertEquals(
            listOf("none", null, "low", "high"),
            availableReasoningChoices("openai-chat", "custom-model", listOf("high", "none", "low"), null),
        )
        assertTrue(availableReasoningChoices("openai-chat", "gpt-5.2", emptyList(), null).isEmpty())
    }

    @Test fun buildImportedModelAppliesOverrideOrDiscoveredReasoningLevels() {
        val discovered = DiscoveredModel("claude/sonnet-4", reasoningLevels = listOf("low", "high"))
        assertEquals(listOf("low", "high"), buildImportedModel("claude/sonnet-4", discovered).reasoningLevels)
        assertEquals(
            listOf("none", "medium", "xhigh"),
            buildImportedModel("claude/sonnet-4", discovered, overrideReasoningLevels = listOf("none", "medium", "xhigh")).reasoningLevels,
        )
    }

    @Test fun remoteImportSheetAllowsMultiSelectingReasoningEfforts() {
        val controller = Robolectric.buildActivity(ComponentActivity::class.java).setup().visible()
        var importedIds: List<String> = emptyList()
        var importedLevels: List<String>? = null
        try {
            val activity = controller.get()
            val compose = ComposeView(activity)
            activity.setContentView(compose)
            compose.setContent {
                ThetaTheme {
                    RemoteModelImportSheet(
                        ids = listOf("gpt-5.2", "custom-chat"),
                        added = emptySet(),
                        protocol = "openai-chat",
                        providerName = "Gateway",
                        endpoint = "https://example.invalid/v1",
                        enabled = true,
                        close = {},
                        discovered = mapOf("gpt-5.2" to DiscoveredModel("gpt-5.2", reasoningLevels = listOf("low", "high"))),
                        add = {},
                        onAddWithReasoning = { ids, levels ->
                            importedIds = ids
                            importedLevels = levels
                        },
                    )
                }
            }
            rule.waitForIdle()
            rule.onNodeWithText("custom-chat").performClick()
            rule.onNodeWithText(activity.getString(R.string.model_remote_reasoning_auto)).performClick()
            rule.onNodeWithText(activity.getString(R.string.reasoning_level_none)).assertIsDisplayed().performClick()
            rule.onNodeWithText(activity.getString(R.string.reasoning_level_medium)).performClick()
            rule.onNodeWithText(activity.getString(R.string.reasoning_level_xhigh)).performClick()
            rule.onNodeWithText(activity.getString(R.string.model_remote_reasoning_selected, 3)).assertIsDisplayed()
            rule.onNodeWithText(activity.getString(R.string.model_remote_add_count, 1)).performClick()
            assertEquals(listOf("custom-chat"), importedIds)
            assertEquals(listOf("none", "medium", "xhigh"), importedLevels)
        } finally {
            controller.pause().stop().destroy()
        }
    }

    @Test fun pluginProviderRegistryPersistsAndAppliesReasoningLevelOverride() = runBlocking {
        val fakeProvider = object : ModelProvider {
            override val id: String = "magpie_gateway"
            override val displayName: String = "Magpie"
            override suspend fun listModels(auth: Credentials): List<ModelInfo> = listOf(
                modelInfo("claude/sonnet-4") {
                    displayName = "Claude Sonnet 4"
                    reasoningLevels = listOf("low", "medium", "high")
                    defaultReasoningLevel = "medium"
                },
            )
            override fun chat(request: ChatRequest, auth: Credentials): Flow<ModelEvent> = emptyFlow()
        }
        val bound = BoundModelProvider("io.example.magpie", fakeProvider)
        val store = MemoryPluginModelSelectionStore()
        val registry = PluginModelProviderRegistry({ listOf(bound) }, selectionStore = store)
        registry.refresh()
        val ref = ModelRef(bound.providerId, "claude/sonnet-4")
        assertEquals("medium", registry.snapshotForModel(ref)?.settings?.parameters?.reasoningLevel)

        registry.updateReasoningLevel(ref, "high")
        assertEquals("high", registry.snapshotForModel(ref)?.settings?.parameters?.reasoningLevel)
        assertEquals("high", registry.providers.value.single().models.single().parameters.reasoningLevel)

        // Reloading a fresh registry with the same store retains the reasoning level override.
        val reopened = PluginModelProviderRegistry({ listOf(bound) }, selectionStore = store)
        reopened.refresh()
        assertEquals("high", reopened.snapshotForModel(ref)?.settings?.parameters?.reasoningLevel)

        reopened.updateReasoningLevel(ref, null)
        assertEquals(null, reopened.snapshotForModel(ref)?.settings?.parameters?.reasoningLevel)
    }
}
