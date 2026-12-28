package io.github.bytejuno.thetacore.browser

import android.webkit.WebView
import io.github.bytejuno.thetacore.agent.protocol.ChatRequest as ProtoChatRequest
import io.github.bytejuno.thetacore.agent.protocol.Credentials as ProtoCredentials
import io.github.bytejuno.thetacore.agent.protocol.Events as ProtoEvents
import io.github.bytejuno.thetacore.agent.protocol.FinishReason as ProtoFinishReason
import io.github.bytejuno.thetacore.agent.protocol.ModelEvent as ProtoModelEvent
import io.github.bytejuno.thetacore.agent.protocol.ModelProvider as ProtoModelProvider
import io.github.bytejuno.thetacore.agent.protocol.tokenUsage as protoTokenUsage
import io.github.bytejuno.thetacore.agent.provider.openai.OpenAiProviderSettings
import io.github.bytejuno.thetacore.agent.provider.openai.OpenAiRunSnapshot
import io.github.bytejuno.thetacore.agent.run.ModelTarget
import io.github.bytejuno.thetacore.plugin.HostModelBridge
import io.github.bytejuno.thetacore.plugin.HostScreenBridge
import io.github.bytejuno.thetacore.plugin.HostWorkspaceBridge
import io.github.bytejuno.thetacore.sdk.BrowserActionRequest
import io.github.bytejuno.thetacore.sdk.BrowserPageInfo
import io.github.bytejuno.thetacore.sdk.BrowserSnapshot
import io.github.bytejuno.thetacore.sdk.Tool
import io.github.bytejuno.thetacore.sdk.ToolEnv
import io.github.bytejuno.thetacore.sdk.ToolResult
import io.github.bytejuno.thetacore.sdk.ToolRisk
import io.github.bytejuno.thetacore.sdk.ToolSpec
import io.github.bytejuno.thetacore.sdk.browserAction
import io.github.bytejuno.thetacore.sdk.browserElementInfo
import io.github.bytejuno.thetacore.sdk.browserPageInfo
import io.github.bytejuno.thetacore.sdk.browserSnapshot
import io.github.bytejuno.thetacore.sdk.configuredModelSummary
import io.github.bytejuno.thetacore.sdk.screenCapabilityStatus
import io.github.bytejuno.thetacore.sdk.screenVirtualDisplayInfo
import io.github.bytejuno.thetacore.terminal.HostTerminalExecutor
import io.github.bytejuno.thetacore.terminal.LinuxEnvironmentManager
import io.github.bytejuno.thetacore.terminal.LocalShellBackend
import io.github.bytejuno.thetacore.terminal.ManagedTerminalProcess
import io.github.bytejuno.thetacore.workspace.FileWorkspaceConfigStore
import io.github.bytejuno.thetacore.workspace.WorkspaceManager
import java.io.File
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class SharedBrowserAndBridgesTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    private val testEnv = ToolEnv(
        runId = "run-browser",
        sessionId = "session-browser",
        callId = "call-browser",
        unattended = false,
        onProgress = { _, _ -> },
        onApproval = { _, _ -> true },
    )

    internal class FakeBrowserBackend : SharedBrowserBackend {
        var pageListener: ((BrowserPageInfo) -> Unit)? = null
        var beforeOpen: suspend () -> Unit = {}
        var stops = 0
        var clears = 0
        override suspend fun clearBrowsingData(): BrowserPageInfo {
            clears++
            return closePage()
        }
        override fun observePage(listener: (BrowserPageInfo) -> Unit) { pageListener = listener }
        val viewportUpdates = mutableListOf<Pair<BrowserViewportPreset, Boolean>>()
        var boundFileChooserHandler: BrowserFileChooserHandler? = null
        override suspend fun setViewportPreset(preset: BrowserViewportPreset) {
            viewportUpdates += preset to true
        }
        override suspend fun setViewportPreset(preset: BrowserViewportPreset, reload: Boolean) {
            viewportUpdates += preset to reload
        }
        override fun setFileChooserHandler(handler: BrowserFileChooserHandler?) {
            boundFileChooserHandler = handler
        }
        override suspend fun stopLoading(): BrowserPageInfo { stops++; return currentPage() }
        var url: String = ""
        var title: String = ""
        var bodyText: String = ""
        val cookieStore = linkedMapOf<String, String>()
        val actions = mutableListOf<BrowserActionRequest>()

        override suspend fun open(url: String, waitUntil: String, timeoutMs: Long): BrowserPageInfo {
            beforeOpen()
            this.url = AndroidWebViewBrowserBackend.normalizeBrowserUrl(url)
            this.title = "Page: ${this.url}"
            this.bodyText = "Rendered content of ${this.url}"
            return currentPage()
        }

        override suspend fun currentPage(): BrowserPageInfo = browserPageInfo(
            url = url,
            title = title,
            loading = false,
            canGoBack = actions.isNotEmpty(),
            canGoForward = false,
        )

        override suspend fun snapshot(
            includeText: Boolean,
            includeElements: Boolean,
            includeScreenshot: Boolean,
            maxTextChars: Int,
            maxElements: Int,
        ): BrowserSnapshot = browserSnapshot(
            page = currentPage(),
            text = if (includeText) bodyText.take(maxTextChars) else "",
            elements = if (includeElements) {
                listOf(
                    browserElementInfo(0, "input", text = "", selector = "#email", placeholder = "Email"),
                    browserElementInfo(1, "button", role = "button", text = "Sign in", selector = "#submit"),
                ).take(maxElements)
            } else {
                emptyList()
            },
            screenshotPng = if (includeScreenshot) byteArrayOf(0x89.toByte(), 0x50, 0x4E, 0x47) else null,
        )

        override suspend fun act(request: BrowserActionRequest): BrowserPageInfo {
            actions += request
            if (request.action == "fill") {
                bodyText = "Filled ${request.selector ?: request.elementIndex}=${request.text}"
            }
            return currentPage()
        }

        override suspend fun evalJs(script: String): String = "EVAL:$script"

        override suspend fun cookies(url: String): String = cookieStore[url].orEmpty()

        override suspend fun setCookie(url: String, cookie: String) {
            cookieStore[url] = cookie
        }

        override fun webViewOrNull(): WebView? = null

        override suspend fun <T> withWebView(block: (WebView) -> T): T {
            throw IllegalStateException("No Android WebView in JVM unit test")
        }
    }

    @Test
    fun browserControllerToolsTakeoverAndRecoveryWork() = runBlocking {
        val backend = FakeBrowserBackend()
        val controller = SharedBrowserController(backend)
        val tools = browserBuiltInTools(controller).associateBy { it.id }

        // Open page
        val openRes = tools.getValue("browser_open").call(
            buildJsonObject { put("url", "example.com/login") },
            testEnv,
        )
        assertFalse(openRes.isError)
        assertEquals("https://example.com/login", controller.state.value.url)

        // Snapshot with text, elements, and PNG screenshot
        val snapRes = tools.getValue("browser_snapshot").call(
            buildJsonObject {
                put("includeText", true)
                put("includeElements", true)
                put("includeScreenshot", true)
            },
            testEnv,
        )
        assertFalse(snapRes.isError)
        assertEquals(2, snapRes.structured?.jsonObject?.get("elements")?.jsonArray?.size)
        assertTrue(snapRes.structured?.jsonObject?.get("hasScreenshot")?.jsonPrimitive?.boolean == true)

        // Fill action & evalJs
        val actRes = tools.getValue("browser_act").call(
            buildJsonObject {
                put("action", "fill")
                put("selector", "#email")
                put("text", "agent@theta.local")
            },
            testEnv,
        )
        assertFalse(actRes.isError)
        assertEquals("fill", backend.actions.single().action)

        val jsRes = tools.getValue("browser_eval_js").call(
            buildJsonObject { put("script", "document.title") },
            testEnv,
        )
        assertFalse(jsRes.isError)
        assertEquals("EVAL:document.title", jsRes.text)

        // Cookie direct read/write via BrowserBridge
        controller.setCookie("https://example.com", "sid=abc123")
        assertEquals("sid=abc123", controller.cookies("https://example.com"))

        // Manual takeover state flow
        val takeoverRes = tools.getValue("browser_act").call(
            buildJsonObject {
                put("action", "takeover")
                put("reason", "Scan login QR code")
            },
            testEnv,
        )
        assertFalse(takeoverRes.isError)
        assertTrue(controller.state.value.takeoverActive)
        assertEquals("Scan login QR code", controller.state.value.takeoverReason)

        controller.finishManualTakeover()
        assertFalse(controller.state.value.takeoverActive)

        // Crash recovery suspends offscreen browser
        controller.setRecoverySuspended(true)
        val blockedOpen = tools.getValue("browser_open").call(
            buildJsonObject { put("url", "https://example.com") },
            testEnv,
        )
        assertTrue(blockedOpen.isError)
    }

    @Test
    fun allSixSdkHostCapabilityBridgesRoundTrip() = runBlocking {
        // 1. ModelBridge
        val fakeModelProvider = object : ProtoModelProvider {
            override fun chat(request: ProtoChatRequest, auth: ProtoCredentials): Flow<ProtoModelEvent> = flow {
                emit(ProtoEvents.started("resp-1", request.model))
                emit(ProtoEvents.reasoning(0, "thinking"))
                emit(ProtoEvents.text(1, "Hello "))
                emit(ProtoEvents.text(1, "from model bridge"))
                emit(ProtoEvents.toolStart(2, "call-42", "host_clock"))
                emit(ProtoEvents.toolDelta(2, "{}"))
                emit(ProtoEvents.usage(protoTokenUsage(inputTokens = 10, outputTokens = 5)))
                emit(ProtoEvents.finished(ProtoFinishReason.STOP))
            }
        }
        val modelBridge = HostModelBridge(
            catalogProvider = {
                listOf(configuredModelSummary("openai", "OpenAI", "gpt-test", "GPT Test", isActive = true))
            },
            resolveSnapshot = { _, _ ->
                OpenAiRunSnapshot(
                    settings = OpenAiProviderSettings(providerId = "openai", baseUrl = "https://api.example.invalid/v1", model = "gpt-test"),
                    credentials = ProtoCredentials { "sk-test" },
                )
            },
            targetForSnapshot = { _, _ ->
                ModelTarget("openai:gpt-test", fakeModelProvider, ProtoCredentials { "sk-test" })
            },
        )
        assertEquals("gpt-test", modelBridge.activeModel()?.modelId)
        val completion = modelBridge.completeText("Hi", system = "Be brief")
        assertTrue(completion.isSuccess)
        assertEquals("Hello from model bridge", completion.text)
        assertEquals("thinking", completion.reasoning)
        assertEquals(1, completion.toolCalls.size)
        assertEquals("host_clock", completion.toolCalls.single().name)
        assertEquals(10L, completion.usage?.inputTokens)

        // 2. WorkspaceBridge
        val wsDir = tempFolder.newFolder("bridge-ws")
        val wsBridge = HostWorkspaceBridge(
            WorkspaceManager(wsDir, FileWorkspaceConfigStore(File(tempFolder.root, "ws-bridge.json"))),
        )
        wsBridge.writeFile("hello.txt", "bridge-data")
        assertEquals("bridge-data", wsBridge.readFile("hello.txt").content)

        // 3. TerminalBridge
        val termBridge = HostTerminalExecutor(
            defaultWorkingDirProvider = { wsDir },
            localBackend = LocalShellBackend {
                object : ManagedTerminalProcess {
                    override val isAlive = false
                    override val exitCode = 0
                    override val outputTruncated = false
                    override fun readStdout() = "term-bridge-ok"
                    override fun readStderr() = ""
                    override fun readCombinedOutput() = "term-bridge-ok"
                    override fun writeStdin(data: ByteArray) = Unit
                    override fun requestStop() = Unit
                    override fun close() = Unit
                }
            },
            linuxManager = LinuxEnvironmentManager(tempFolder.newFolder("bridge-linux")),
        )
        assertEquals("term-bridge-ok", termBridge.exec("echo ok").stdout)

        // 4. ScreenBridge
        var vdPreferred = false
        var vdActive = true
        val fakeObserveTool = object : Tool {
            override val id = "screen_observe"
            override val spec = ToolSpec("screen_observe", "obs", JsonObject(emptyMap()), risk = ToolRisk.READ)
            override suspend fun call(args: JsonObject, env: ToolEnv): ToolResult = ToolResult("tree-ok")
        }
        val screenBridge = HostScreenBridge(
            statusProvider = {
                screenCapabilityStatus(rootReady = true, virtualDisplayPreferred = vdPreferred, virtualDisplayActive = vdActive, virtualDisplayId = if (vdActive) 7 else null)
            },
            virtualDisplayInfoProvider = {
                screenVirtualDisplayInfo(active = vdActive, displayId = if (vdActive) 7 else null)
            },
            setVirtualPreferred = { vdPreferred = it },
            stopVirtual = { vdActive = false },
            toolsProvider = { mapOf("screen_observe" to fakeObserveTool) },
        )
        assertTrue(screenBridge.status().rootReady)
        assertEquals("tree-ok", screenBridge.observe().text)
        screenBridge.setVirtualDisplayPreferred(true)
        assertTrue(screenBridge.status().virtualDisplayPreferred)
        screenBridge.stopVirtualDisplay()
        assertFalse(screenBridge.virtualDisplayStatus().active)

        // 5. BrowserBridge
        val browserBridge = SharedBrowserController(FakeBrowserBackend())
        val page = browserBridge.open("https://theta.dev")
        assertEquals("https://theta.dev", page.url)
        assertEquals("EVAL:1+1", browserBridge.evalJs("1+1"))
    }

    @Test
    fun takeoverViewportAutoSwitchesRestoresWithoutReloadAndForwardsFileChooser() = runBlocking {
        val backend = FakeBrowserBackend()
        val controller = SharedBrowserController(backend)

        // Default is DESKTOP; entering takeover without active flag is a no-op
        assertEquals(BrowserViewportPreset.DESKTOP, controller.state.value.viewportPreset)
        controller.enterTakeoverViewport(BrowserViewportPreset.MOBILE)
        assertTrue(backend.viewportUpdates.isEmpty())

        // Enter manual takeover -> switch to MOBILE with reload
        controller.requestManualTakeover("configure")
        controller.enterTakeoverViewport(BrowserViewportPreset.MOBILE)
        assertEquals(BrowserViewportPreset.MOBILE, controller.state.value.viewportPreset)
        assertEquals(listOf(BrowserViewportPreset.MOBILE to true), backend.viewportUpdates)

        // Manual toggle inside takeover works (MOBILE -> DESKTOP -> MOBILE)
        controller.toggleViewportPreset()
        assertEquals(BrowserViewportPreset.DESKTOP, controller.state.value.viewportPreset)
        controller.toggleViewportPreset()
        assertEquals(BrowserViewportPreset.MOBILE, controller.state.value.viewportPreset)

        // Finish manual takeover -> restores DESKTOP without reloading live page
        controller.finishManualTakeover()
        assertEquals(BrowserViewportPreset.DESKTOP, controller.state.value.viewportPreset)
        assertEquals(BrowserViewportPreset.DESKTOP to false, backend.viewportUpdates.last())

        // Recovery suspension clears saved pre-takeover preset
        val updatesBeforeSuspend = backend.viewportUpdates.size
        controller.requestManualTakeover("suspended-test")
        controller.enterTakeoverViewport(BrowserViewportPreset.MOBILE)
        controller.setRecoverySuspended(true)
        controller.finishManualTakeover()
        assertEquals(updatesBeforeSuspend + 1, backend.viewportUpdates.size)
        assertEquals(BrowserViewportPreset.MOBILE, controller.state.value.viewportPreset)

        // File chooser handler forwards cleanly and clears on null
        val handler: BrowserFileChooserHandler = { _, _ -> true }
        controller.setFileChooserHandler(handler)
        assertTrue(backend.boundFileChooserHandler === handler)
        controller.setFileChooserHandler(null)
        assertTrue(backend.boundFileChooserHandler == null)
    }
}
