package io.github.bytejuno.thetacore.chat

import io.github.bytejuno.thetacore.R
import io.github.bytejuno.thetacore.agent.execution.CATALOG_CALL_TOOL_KEY
import io.github.bytejuno.thetacore.agent.execution.CATALOG_SEARCH_TOOL_KEY
import io.github.bytejuno.thetacore.agent.execution.CatalogProjection
import io.github.bytejuno.thetacore.agent.ledger.FrozenDefinition
import io.github.bytejuno.thetacore.agent.ledger.Risk
import io.github.bytejuno.thetacore.agent.ledger.Source
import io.github.bytejuno.thetacore.agent.protocol.*
import io.github.bytejuno.thetacore.agent.provider.openai.*
import io.github.bytejuno.thetacore.agent.run.ModelTarget
import io.github.bytejuno.thetacore.plugin.HostToolBridgeRoot
import io.github.bytejuno.thetacore.plugin.PluginExecutionBudget
import io.github.bytejuno.thetacore.plugin.openTestStore
import io.github.bytejuno.thetacore.sdk.Tool
import io.github.bytejuno.thetacore.sdk.ToolEnv
import io.github.bytejuno.thetacore.sdk.ToolResult
import io.github.bytejuno.thetacore.sdk.ToolRisk
import io.github.bytejuno.thetacore.sdk.ToolSpec
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.flow
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.Assert.*
import org.junit.Test
import java.nio.file.Files
import java.util.concurrent.CopyOnWriteArrayList

class SmartAssistantPromptTest {

    private fun def(
        toolKey: String,
        modelName: String,
        owner: String,
        source: Source,
        description: String = "Tool description for $modelName",
    ) = FrozenDefinition(
        toolKey = toolKey,
        modelName = modelName,
        name = toolKey.substringAfterLast('/'),
        description = description,
        inputSchema = """{"type":"object","properties":{}}""",
        declaredRisk = Risk.READ,
        source = source,
        owner = owner,
        version = "1",
        generation = 1L,
        parallelSafe = true,
        exclusiveResource = null,
        idempotent = true,
        outputSchema = null,
    )

    @Test fun settingsPersistSanitizeAndRecoverFromCorruption() = runBlocking {
        val dir = Files.createTempDirectory("theta-assistant-settings").toFile()
        try {
            val settings = AssistantPromptSettings(dir)
            assertTrue(settings.current().smartRoutingEnabled)
            assertEquals("", settings.current().defaultSystemPrompt)
            assertTrue(settings.current().routingHints.isEmpty())

            settings.setDefaultSystemPrompt("  你是一位精干的个人助理。\r\n优先用中文回答。😀  ")
            settings.setRoutingHint("com.example.express", "  查快递\n与物流进度时\t优先使用  ")
            settings.setRoutingHint(mcpRoutingOwnerKey("gh-1"), "管理 GitHub PR 与 Issue")
            settings.setSmartRoutingEnabled(false)

            val saved = AssistantPromptSettings(dir).current()
            assertFalse(saved.smartRoutingEnabled)
            assertEquals("你是一位精干的个人助理。\n优先用中文回答。😀", saved.defaultSystemPrompt)
            assertEquals("查快递 与物流进度时 优先使用", saved.routingHint("com.example.express"))
            assertEquals("管理 GitHub PR 与 Issue", saved.routingHint("mcp/gh-1"))

            settings.removeRoutingHint("com.example.express")
            assertEquals("", settings.current().routingHint("com.example.express"))

            assertThrows(IllegalArgumentException::class.java) {
                AssistantPromptCodec.sanitizeDefaultPrompt("bad\uD800surrogate")
            }

            // Corrupted file recovers cleanly on fresh directory.
            val brokenDir = Files.createTempDirectory("theta-assistant-broken").toFile()
            try {
                brokenDir.resolve(AssistantPromptSettings.FILE_NAME).writeText("{broken json")
                val recovered = AssistantPromptSettings(brokenDir).current()
                assertTrue(recovered.smartRoutingEnabled)
                assertEquals("", recovered.defaultSystemPrompt)
                assertTrue(recovered.routingHints.isEmpty())
            } finally {
                brokenDir.deleteRecursively()
            }
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test fun capabilityMapListsPluginsMcpScriptsHintsAndRespectsBudgetAndCatalogMode() {
        val defs = listOf(
            def("host/memory_search", "host_memory_search", "host", Source.FIRST_PARTY),
            def("host/screen_observe", "host_screen_observe", "host", Source.FIRST_PARTY),
            def("host/terminal_exec", "host_terminal_exec", "host", Source.FIRST_PARTY),
            def("com.example.home/toggle_light", "plugin_toggle_light", "com.example.home", Source.THIRD_PARTY, "Toggle smart lights"),
            def("mcp/gh/list_prs", "mcp_gh_list_prs", "mcp/gh", Source.MCP, "List GitHub pull requests"),
            def("script/local/backup_now", "script_backup_now", "script/local", Source.THIRD_PARTY, "Run local backup"),
        )
        val owners = mapOf(
            "com.example.home" to "米家智能家居",
            "mcp/gh" to "GitHub MCP",
        )
        val config = AssistantPromptConfig(
            smartRoutingEnabled = true,
            routingHints = mapOf(
                "com.example.home" to "控制家里灯光与空调时优先调用",
                "com.disabled.unused" to "未启用插件不应泄露进提示词",
            ),
        )
        val projection = CatalogProjection.project(defs, owners)
        val built = AssistantCapabilityPrompt.build(config, defs, projection, owners)!!

        assertTrue(built.contains("<theta_assistant>"))
        assertTrue(built.contains("<enabled_extensions_map>"))
        assertTrue(built.contains("[Plugin] \"米家智能家居\" — user routing note: \"控制家里灯光与空调时优先调用\" | tools: plugin_toggle_light"))
        assertTrue(built.contains("[MCP] \"GitHub MCP\" | tools: mcp_gh_list_prs"))
        assertTrue(built.contains("[Script] \"Local Scripts\" | tools: script_backup_now"))
        assertTrue(built.contains("Active built-in capabilities: Memory, Terminal & Shell, Screen Control (GUI)"))
        assertFalse(built.contains("未启用插件不应泄露进提示词"))

        // Disabled smart routing returns null.
        assertNull(AssistantCapabilityPrompt.build(config.copy(smartRoutingEnabled = false), defs, projection, owners))

        // Catalog mode (>64 external tools) stays bounded and mentions tool_search / tool_call.
        val manyDefs = mutableListOf(
            def(CATALOG_SEARCH_TOOL_KEY, "tool_search", "host", Source.FIRST_PARTY),
            def(CATALOG_CALL_TOOL_KEY, "tool_call", "host", Source.FIRST_PARTY),
        )
        for (i in 1..70) {
            manyDefs += def("com.ext.p$i/action_$i", "ext_${i}_action", "com.ext.p$i", Source.THIRD_PARTY, "Long description for plugin $i")
        }
        val bigProjection = CatalogProjection.project(manyDefs, emptyMap())
        assertTrue(bigProjection.active)
        val bigMap = AssistantCapabilityPrompt.buildCapabilityMap(config, manyDefs, bigProjection, emptyMap())!!
        assertTrue(bigMap.length <= AssistantCapabilityPrompt.MAX_CAPABILITY_MAP_CHARS + 260)
        assertTrue(bigMap.contains("tool_search"))
        assertTrue(bigMap.contains("tool_call"))
    }

    @Test fun chatSessionOwnerInjectsAssistantGuidanceGlobalPromptAndPluginHints() = runBlocking {
        val root = Files.createTempDirectory("theta-assistant-chat").toFile()
        val budget = PluginExecutionBudget()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val store = openTestStore(root.resolve("agent").apply { mkdirs() })
        try {
            val host = HostToolBridgeRoot(budget).initialize { store }
            val samplePluginTool = object : Tool {
                override val id = "track_parcel"
                override val spec = ToolSpec(
                    name = "track_parcel",
                    description = "Look up parcel delivery status",
                    inputSchema = buildJsonObject {
                        put("type", "object")
                        put("properties", buildJsonObject {})
                    },
                    risk = ToolRisk.READ,
                )
                override suspend fun call(args: JsonObject, env: ToolEnv) = ToolResult("delivered")
            }
            host.catalog.registerPlugin("com.example.parcel", "1.0", samplePluginTool)

            val assistantSettings = AssistantPromptSettings(root.resolve("assistant"))
            assistantSettings.setDefaultSystemPrompt("全局要求：回答简明扼要，能用插件直接办就不要只给步骤。")
            assistantSettings.setRoutingHint("com.example.parcel", "用户问快递单号或物流时优先调用")

            val capturedSystems = CopyOnWriteArrayList<String?>()
            val failures = CopyOnWriteArrayList<Throwable>()
            val provider = object : ModelProvider {
                override fun executionMode(request: ChatRequest) = ModelExecutionMode.GENERATION_ONLY
                override fun chat(request: ChatRequest, auth: Credentials) = flow {
                    capturedSystems += request.system
                    emit(Events.started("reply-${capturedSystems.size}", "model"))
                    emit(Events.text(0, "OK"))
                    emit(Events.end(0))
                    emit(Events.finished(FinishReason.STOP))
                }
            }

            val owner = ChatSessionOwner(
                scope = scope,
                service = { host },
                configuration = {
                    OpenAiRunSnapshot(
                        OpenAiProviderSettings("chat", "https://example.invalid/v1", "model", systemPrompt = "模型级补充指令"),
                        NoAuthCredentials,
                    )
                },
                diagnostic = { failures += it },
                targetForRun = { ModelTarget("chat", provider, NoAuthCredentials) },
                ownerDisplayNamesProvider = { mapOf("com.example.parcel" to "快递助手") },
                assistantGuidanceEnabled = true,
                assistantSettingsProvider = { assistantSettings.current() },
            )
            owner.open().join()

            suspend fun sendAndWait(text: String) {
                owner.send(text).join()
                withTimeout(10_000) { while (owner.state.value.active) delay(10) }
                assertTrue(failures.toString(), failures.isEmpty())
                assertEquals(R.string.chat_complete, owner.state.value.notice)
            }

            sendAndWait("帮我查一下快递")
            val firstSystem = capturedSystems.last()!!
            assertTrue(firstSystem.contains("<theta_assistant>"))
            assertTrue(firstSystem.contains("[Plugin] \"快递助手\" — user routing note: \"用户问快递单号或物流时优先调用\""))
            assertTrue(firstSystem.contains("全局要求：回答简明扼要，能用插件直接办就不要只给步骤。"))
            assertTrue(firstSystem.contains("模型级补充指令"))

            // Turning smart routing off drops <theta_assistant>/<enabled_extensions_map> while keeping global default prompt.
            assistantSettings.setSmartRoutingEnabled(false)
            sendAndWait("第二轮")
            val secondSystem = capturedSystems.last()!!
            assertFalse(secondSystem.contains("<theta_assistant>"))
            assertFalse(secondSystem.contains("<enabled_extensions_map>"))
            assertTrue(secondSystem.contains("全局要求：回答简明扼要"))
            assertTrue(secondSystem.contains("模型级补充指令"))
        } finally {
            scope.coroutineContext[Job]!!.cancelAndJoin()
            budget.close()
            store.close()
            root.deleteRecursively()
        }
    }
}
