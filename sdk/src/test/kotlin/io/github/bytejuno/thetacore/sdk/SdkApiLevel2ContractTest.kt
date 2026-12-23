package io.github.bytejuno.thetacore.sdk

import android.content.Context
import io.github.bytejuno.thetacore.sdk.protocol.*
import io.github.bytejuno.thetacore.sdk.ui.*
import java.io.File
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

class SdkApiLevel2ContractTest {

    @Test
    fun apiLevelRangeSupportsApi1AndApi2() {
        assertEquals(1, THETA_MIN_API_LEVEL)
        assertEquals(2, THETA_API_LEVEL)
    }

    @Test
    fun api1PluginContextRemainsSourceAndBinaryCompatible() = runBlocking {
        val legacyCtx = object : PluginContext {
            override val pluginId: String = "test.legacy"
            override val hostApiLevel: Int = THETA_API_LEVEL
            override val appContext: Context get() = throw UnsupportedOperationException()
            override val scope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
            override val dataDir: File = File(".")
            override val prefs: PluginPrefs get() = throw UnsupportedOperationException()
            override val secrets: PluginSecrets get() = throw UnsupportedOperationException()
            override fun register(extension: Extension): Registration = Registration {}
            override fun onCleanup(action: () -> Unit): Registration = Registration {}
        }

        assertEquals(2, legacyCtx.hostApiLevel)
        try {
            legacyCtx.blobs.putBytes("text/plain", "hi".toByteArray())
            fail("Expected default BlobStore stub to throw UnsupportedOperationException")
        } catch (_: UnsupportedOperationException) {
            // expected
        }
        try {
            legacyCtx.sessions.listSessions()
            fail("Expected default SessionBridge stub to throw UnsupportedOperationException")
        } catch (_: UnsupportedOperationException) {
            // expected
        }
        try {
            legacyCtx.models.listModels()
            fail("Expected default ModelBridge stub to throw UnsupportedOperationException")
        } catch (_: UnsupportedOperationException) {
            // expected
        }
        try {
            legacyCtx.terminal.listSessions()
            fail("Expected default TerminalBridge stub to throw UnsupportedOperationException")
        } catch (_: UnsupportedOperationException) {
            // expected
        }
        try {
            legacyCtx.workspace.listDir()
            fail("Expected default WorkspaceBridge stub to throw UnsupportedOperationException")
        } catch (_: UnsupportedOperationException) {
            // expected
        }
        try {
            legacyCtx.screen.status()
            fail("Expected default ScreenBridge stub to throw UnsupportedOperationException")
        } catch (_: UnsupportedOperationException) {
            // expected
        }
        try {
            legacyCtx.browser.currentPage()
            fail("Expected default BrowserBridge stub to throw UnsupportedOperationException")
        } catch (_: UnsupportedOperationException) {
            // expected
        }
        assertEquals(null, legacyCtx.browser.webViewOrNull())
        assertSame(UnsupportedKeepAliveBridge, legacyCtx.keepAlive)
        assertFalse(legacyCtx.keepAlive.supported)
        val lease = legacyCtx.keepAlive.acquire("connection", "Connecting")
        assertEquals("connection", lease.id)
        lease.updateStatus("Connected")
        lease.release()
        lease.release()
        assertTrue(legacyCtx.keepAlive.activeLeaseIds().isEmpty())
        assertTrue("Legacy JVM implementations must inherit getKeepAlive",
            PluginContext::class.java.getMethod("getKeepAlive").isDefault)
        assertSame(UnsupportedHookStatusBridge, legacyCtx.hooks)
        assertTrue(legacyCtx.hooks.listStatuses().isEmpty())
        assertTrue("Legacy JVM implementations must inherit getHooks",
            PluginContext::class.java.getMethod("getHooks").isDefault)
        val page = object : SettingsPage {
            override val id = "settings"
            override val title = "Sample"
            @androidx.compose.runtime.Composable override fun Content() = Unit
        }
        assertEquals(null, page.summary)
        assertTrue(page.showInHostSettings)
        assertTrue(SettingsPage::class.java.getMethod("getSummary").isDefault)
        assertTrue(SettingsPage::class.java.getMethod("getShowInHostSettings").isDefault)
    }

    @Test
    fun newSdkV2PublicTypesNeverUseDataClass() {
        val publicApi2Types = listOf(
            BlobRef::class.java,
            BlobStore::class.java,
            ModelProvider::class.java,
            ModelInfo::class.java,
            ModelInfoBuilder::class.java,
            ToolSupport::class.java,
            ToolSupportBuilder::class.java,
            OAuthConfig::class.java,
            OAuthConfigBuilder::class.java,
            ReplayData::class.java,
            TokenUsage::class.java,
            ModelError::class.java,
            ContentPart::class.java,
            Message::class.java,
            ModelTool::class.java,
            ToolChoice::class.java,
            ChatRequest::class.java,
            ChatRequestBuilder::class.java,
            ModelEvent::class.java,
            AgentHook::class.java,
            ModelRequestHookContext::class.java,
            ModelRequestPatch::class.java,
            ModelRequestPatchBuilder::class.java,
            ToolCallHookContext::class.java,
            ToolCallDecision::class.java,
            ToolResultHookContext::class.java,
            ContextCompactionHookContext::class.java,
            SubagentTemplate::class.java,
            SessionSummary::class.java,
            SubagentTaskRequest::class.java,
            SubagentTaskBuilder::class.java,
            SubagentRunResult::class.java,
            SessionBridge::class.java,
            KeepAliveBridge::class.java,
            KeepAliveLease::class.java,
            UnsupportedKeepAliveBridge::class.java,
            SlashCommand::class.java,
            SlashCommandContext::class.java,
            SlashCommandResult::class.java,
            MessagePartRenderer::class.java,
            ChatMessagePartView::class.java,
            ComposerAction::class.java,
            ComposerActionContext::class.java,
            ChatSurface::class.java,
            ChatSurfaceModelOption::class.java,
            ChatSurfaceState::class.java,
            ChatSurfaceCallbacks::class.java,
            ModelBridge::class.java,
            ConfiguredModelSummary::class.java,
            ModelBridgeToolCall::class.java,
            ModelCompletionResult::class.java,
            TerminalBridge::class.java,
            TerminalMode::class.java,
            TerminalExecRequest::class.java,
            TerminalExecBuilder::class.java,
            TerminalExecResult::class.java,
            TerminalSessionInfo::class.java,
            TerminalOutputChunk::class.java,
            LinuxEnvironmentInfo::class.java,
            WorkspaceBridge::class.java,
            WorkspaceReadResult::class.java,
            WorkspaceWriteResult::class.java,
            WorkspaceEditResult::class.java,
            WorkspaceEntry::class.java,
            WorkspaceListResult::class.java,
            WorkspaceGlobResult::class.java,
            WorkspaceGrepMatch::class.java,
            WorkspaceGrepResult::class.java,
            ScreenBridge::class.java,
            ScreenCapabilityStatus::class.java,
            ScreenVirtualDisplayInfo::class.java,
            BrowserBridge::class.java,
            BrowserPageInfo::class.java,
            BrowserElementInfo::class.java,
            BrowserSnapshot::class.java,
            BrowserActionRequest::class.java,
            BrowserActionBuilder::class.java,
            ThetaUiTokens::class.java,
            ThetaUiTokensBuilder::class.java,
            ThetaUiKit::class.java,
            ThetaUiStyle::class.java,
            ThetaTextRole::class.java,
            ThetaUi::class.java,
            HookRuntimeState::class.java,
            HookSlotStatus::class.java,
            HookStatusBridge::class.java,
            UnsupportedHookStatusBridge::class.java,
        )
        publicApi2Types.forEach { clazz ->
            val hasComponent1 = clazz.declaredMethods.any { it.name == "component1" }
            assertFalse("${clazz.name} must not be a Kotlin data class", hasComponent1)
        }
    }

    @Test
    fun buildersAndEventEmitterConstructImmutableValues() = runBlocking {
        val blob = blobRef("blob-abc", "image/png", 128L)
        val info = modelInfo("local-llama") {
            displayName = "Local Llama"
            contextWindow = 32768
            maxOutputTokens = 4096
            reasoningLevels = listOf("low", "high")
            inputKinds = setOf(MediaKind.IMAGE)
            tools = toolSupport(true) {
                parallel = true
                schemaProfile = SchemaProfile.FULL
            }
        }
        assertEquals("Local Llama", info.displayName)
        assertEquals(32768, info.contextWindow)
        assertTrue(info.tools?.supported == true)

        val request = chatRequest(info.id) {
            system = "Be helpful"
            messages = listOf(message(Role.USER, textPart("hello"), mediaPart(MediaKind.IMAGE, blob)))
            tools = listOf(modelTool("echo", "Echoes text", JsonObject(mapOf("type" to JsonPrimitive("object")))))
            temperature = 0.2
            topP = 0.9
            reasoningLevel = "high"
        }
        assertEquals("Be helpful", request.system)
        assertEquals(1, request.messages.size)
        assertEquals(2, request.messages.single().parts.size)

        val events = modelEventFlow {
            started("resp-1", info.id)
            reasoningDelta(0, "thinking")
            partEnd(0)
            textDelta(1, "hello")
            partEnd(1, replayData("custom", info.id, "sig-1"))
            mediaPart(2, MediaKind.IMAGE, blob)
            partEnd(2)
            usage(tokenUsage(inputTokens = 10, outputTokens = 20))
            finished(FinishReason.STOP)
        }.toList()

        assertEquals(9, events.size)
        assertTrue(events[0] is ModelEvent.Started)
        assertTrue(events[5] is ModelEvent.MediaPart)
        assertTrue(events.last() is ModelEvent.Finished)

        val patch = modelRequestPatch {
            system = "Overridden"
            temperature = 0.5
        }
        assertTrue(patch.hasSystem)
        assertEquals("Overridden", patch.system)
        assertTrue(patch.hasTemperature)
        assertFalse(patch.hasTopP)

        val task = subagentTask("Summarize logs") {
            templateId = "analyst"
            allowedTools = setOf("host/clock")
            inputBlobs = listOf(blob)
            maxSteps = 4
        }
        assertEquals("analyst", task.templateId)
        assertEquals(listOf(blob), task.inputBlobs)
        assertNotNull(SlashCommandResult.expandPrompt("expanded", autoSend = true))
        assertNotNull(SlashCommandResult.message("done"))

        val termReq = terminalExecRequest("echo hi") {
            mode = TerminalMode.LINUX
            workingDirectory = "/tmp"
            environment = mapOf("FOO" to "bar")
            timeoutMs = 5_000L
        }
        assertEquals(TerminalMode.LINUX, termReq.mode)
        assertEquals("/tmp", termReq.workingDirectory)
        assertEquals("bar", termReq.environment["FOO"])

        val actReq = browserAction("FILL") {
            selector = "#email"
            text = "user@example.com"
        }
        assertEquals("fill", actReq.action)
        assertEquals("#email", actReq.selector)

        val png = byteArrayOf(1, 2, 3, 4)
        val snap = browserSnapshot(browserPageInfo(url = "https://example.com", title = "Example"), "body", emptyList(), png)
        png[0] = 99
        assertEquals(1.toByte(), snap.screenshotPng!![0])
    }

    @Test
    fun uiTokensBuilderAndKitDefaultsPreserveBinaryContract() {
        val tokens = thetaUiTokens {
            style = ThetaUiStyle.MATERIAL3
            isDark = true
            cornerScale = 1.2f
        }
        assertEquals(ThetaUiStyle.MATERIAL3, tokens.style)
        assertFalse(tokens.isHyper)
        assertTrue(tokens.isDark)
        assertEquals(1.2f, tokens.cornerScale, 0.0001f)
        assertNotNull(tokens.cardShape)
        assertNotNull(tokens.statusShape)
        assertNotNull(tokens.sheetShape)

        val defaultKit = object : ThetaUiKit {}
        val methodNames = listOf(
            "Text", "SettingsPage", "SectionTitle", "Card", "ItemGroup", "HintText",
            "Divider", "StatusBadge", "EmptyStateCard", "SwitchRow", "RadioRow", "LinkRow",
            "Switch", "Checkbox", "Slider", "PrimaryButton", "SecondaryButton", "TonalButton",
            "FilterChip", "SegmentedTabs", "TextField", "CircularProgress", "LinearProgress",
            "Dialog", "ConfirmDialog", "BottomSheet", "DropdownMenu",
        )
        methodNames.forEach { name ->
            assertTrue(
                "ThetaUiKit.$name must be declared with a default implementation",
                ThetaUiKit::class.java.methods.any {
                    (it.name == name || it.name.startsWith("$name-")) && it.isDefault
                },
            )
        }
        assertNotNull(defaultKit)
    }
}
