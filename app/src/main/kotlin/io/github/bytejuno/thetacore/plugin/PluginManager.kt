package io.github.bytejuno.thetacore.plugin

import io.github.bytejuno.thetacore.R
import io.github.bytejuno.thetacore.LocalePackPreference
import io.github.bytejuno.thetacore.UiText
import io.github.bytejuno.thetacore.uiText
import io.github.bytejuno.thetacore.plugin.market.*

import android.content.Context
import android.net.Uri
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import io.github.bytejuno.thetacore.sdk.AgentHook
import io.github.bytejuno.thetacore.sdk.ChatSurface
import io.github.bytejuno.thetacore.sdk.ComposerAction
import io.github.bytejuno.thetacore.sdk.Extension
import io.github.bytejuno.thetacore.sdk.EntryAdapter
import io.github.bytejuno.thetacore.sdk.DeviceInfo
import io.github.bytejuno.thetacore.sdk.MessagePartRenderer
import io.github.bytejuno.thetacore.sdk.SessionBridge
import io.github.bytejuno.thetacore.sdk.SlashCommand
import io.github.bytejuno.thetacore.sdk.SubagentTemplate
import io.github.bytejuno.thetacore.sdk.Tool
import io.github.bytejuno.thetacore.sdk.PluginPrefs
import io.github.bytejuno.thetacore.sdk.PluginSecrets
import io.github.bytejuno.thetacore.sdk.protocol.BlobRef
import io.github.bytejuno.thetacore.sdk.protocol.BlobStore
import io.github.bytejuno.thetacore.sdk.protocol.ModelProvider as SdkModelProvider
import java.util.IdentityHashMap
import kotlinx.serialization.json.JsonObject
import io.github.bytejuno.thetacore.sdk.ExternalSessionGroup
import io.github.bytejuno.thetacore.sdk.PluginContext
import io.github.bytejuno.thetacore.sdk.Registration
import io.github.bytejuno.thetacore.sdk.SettingsPage
import io.github.bytejuno.thetacore.sdk.THETA_API_LEVEL
import io.github.bytejuno.thetacore.sdk.ThetaPlugin
import java.io.File
import java.io.IOException
import java.nio.file.Files
import android.util.Log
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.cancel
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

private const val ENABLE_TIMEOUT_MS = 10_000L
private const val CLOSE_TIMEOUT_MS = 5_000L

internal class ManagedPlugin(val manifest: PluginManifest, state: PluginState) {
    var enabled by mutableStateOf(state.enabled)
        private set
    var status by mutableStateOf(if (state.enabled) uiText(R.string.status_not_running) else uiText(R.string.status_disabled))
        private set
    var busy by mutableStateOf(false)
        private set
    var pendingDelete by mutableStateOf(state.pendingDelete)
        private set
    var canRollback by mutableStateOf(false)
        internal set
    var updateObservation by mutableStateOf<PluginUpdate?>(null)
        internal set
    var embeddedHook by mutableStateOf<io.github.bytejuno.thetacore.hook.HookDescriptor?>(null)
        internal set
    internal var runtime by mutableStateOf<PluginRuntime?>(null)
    val pages: List<SettingsPage>
        get() = runtime?.takeIf { it.active && !it.context.faults.hasFault() }
            ?.context?.extensions?.filterIsInstance<SettingsPage>().orEmpty()

    val externalSessionGroups: List<ExternalSessionGroup>
        get() = runtime?.takeIf { it.active && !it.context.faults.hasFault() }
            ?.context?.extensions?.filterIsInstance<ExternalSessionGroup>().orEmpty()

    val entryCapacityExceeded: Boolean
        get() = runtime?.takeIf { it.active }?.context?.entryCapacityExceeded == true
    val entries: List<PluginEntryRuntime>
        get() = runtime?.takeIf { it.active && !it.context.faults.hasFault() }?.context?.entryRuntimes.orEmpty()
    val tools: List<Tool>
        get() = runtime?.takeIf { it.active && !it.context.faults.hasFault() }
            ?.context?.extensions?.filterIsInstance<Tool>().orEmpty()
    val modelProviders: List<SdkModelProvider>
        get() = runtime?.takeIf { it.active && !it.context.faults.hasFault() }
            ?.context?.extensions?.filterIsInstance<SdkModelProvider>().orEmpty()
    val agentHooks: List<AgentHook>
        get() = runtime?.takeIf { it.active && !it.context.faults.hasFault() }
            ?.context?.extensions?.filterIsInstance<AgentHook>().orEmpty()
    val subagentTemplates: List<SubagentTemplate>
        get() = runtime?.takeIf { it.active && !it.context.faults.hasFault() }
            ?.context?.extensions?.filterIsInstance<SubagentTemplate>().orEmpty()
    val slashCommands: List<SlashCommand>
        get() = runtime?.takeIf { it.active && !it.context.faults.hasFault() }
            ?.context?.extensions?.filterIsInstance<SlashCommand>().orEmpty()
    val messagePartRenderers: List<MessagePartRenderer>
        get() = runtime?.takeIf { it.active && !it.context.faults.hasFault() }
            ?.context?.extensions?.filterIsInstance<MessagePartRenderer>().orEmpty()
    val composerActions: List<ComposerAction>
        get() = runtime?.takeIf { it.active && !it.context.faults.hasFault() }
            ?.context?.extensions?.filterIsInstance<ComposerAction>().orEmpty()
    val chatSurfaces: List<ChatSurface>
        get() = runtime?.takeIf { it.active && !it.context.faults.hasFault() }
            ?.context?.extensions?.filterIsInstance<ChatSurface>().orEmpty()
    val registeredTools: List<Pair<String, Tool>>
        get() = runtime?.takeIf { it.active && !it.context.faults.hasFault() }
            ?.context?.registeredTools.orEmpty()
    val registeredAgentHooks: List<Pair<String, AgentHook>>
        get() = runtime?.takeIf { it.active && !it.context.faults.hasFault() }
            ?.context?.registeredAgentHookPairs.orEmpty()
    val registeredSlashCommands: List<Pair<String, SlashCommand>>
        get() = runtime?.takeIf { it.active && !it.context.faults.hasFault() }
            ?.context?.registeredSlashCommandPairs.orEmpty()
    val registeredChatSurfaces: List<Pair<String, ChatSurface>>
        get() = runtime?.takeIf { it.active && !it.context.faults.hasFault() }
            ?.context?.registeredChatSurfacePairs.orEmpty()

    internal fun state(state: PluginState) {
        enabled = state.enabled
        pendingDelete = state.pendingDelete
    }
    internal fun status(value: UiText) { status = value }
    internal fun busy(value: Boolean) { busy = value }
}

/** Retained even after failure/disable: dex cannot be unloaded safely in this process. */
internal class PluginRuntime(val context: HostPluginContext, val version: Long) {
    @Volatile var loader: ClassLoader? = null
    @Volatile var entry: ThetaPlugin? = null
    var active by mutableStateOf(false)
    var initialization: PluginWorker<Unit>? = null
    var closing: PluginWorker<List<Throwable>>? = null
    var closeFailed = false
}

internal class PluginManager(context: Context,
    private val themeLifecycle: PluginThemeLifecycle = PluginThemeLifecycle(context.applicationContext),
    private val scriptManagerProvider: () -> io.github.bytejuno.thetacore.plugin.script.ScriptPluginManager = {
        io.github.bytejuno.thetacore.plugin.script.ScriptRuntime.get(context.applicationContext).manager
    }) {
    private val app = context.applicationContext
    internal val keepAliveRegistry by lazy {
        (app as? io.github.bytejuno.thetacore.ThetaApplication)?.pluginKeepAlive ?: PluginKeepAliveRegistry(app)
    }
    private val scriptManager by lazy(scriptManagerProvider)
    private val localePreference by lazy { LocalePackPreference(app) }
    val selectedLocalePackKey get() = localePreference.selected
    val outputSurfaces = PluginOutputSurfaces.android(executionBudget)
    val blobStore = HostBlobStore({ (app as io.github.bytejuno.thetacore.ThetaApplication).hostTools() })
    internal var sessionBridgeProvider: (() -> SessionBridge)? = null
    internal var capabilityBridgesProvider: (() -> HostCapabilityBridges)? = null
    internal fun activeSessionBridge(): SessionBridge =
        sessionBridgeProvider?.invoke()
            ?: throw IllegalStateException("SessionBridge is not initialized")
    internal fun activeCapabilityBridges(): HostCapabilityBridges =
        capabilityBridgesProvider?.invoke()
            ?: throw IllegalStateException("HostCapabilityBridges are not initialized")

    internal val capabilities by lazy { PluginCapabilityPreferences(app) }
    var pendingComposerPrompt by mutableStateOf<String?>(null)

    internal val isSafeMode: Boolean
        get() = skipLoading || crashRecovery?.policy?.skipCode == true

    internal fun needsRestart(plugin: ManagedPlugin): Boolean =
        plugin.pendingDelete ||
            plugin.manifest.id in deferred ||
            plugin.runtime?.closeFailed == true ||
            plugin.status == uiText(R.string.status_update_installed) ||
            plugin.status == uiText(R.string.status_enabled_next_start) ||
            plugin.status == uiText(R.string.status_disabled_restart) ||
            plugin.status == uiText(R.string.status_rollback_scheduled)

    val hasPendingRestart: Boolean
        get() = plugins.any(::needsRestart)

    fun setPluginToolEnabled(pluginId: String, toolId: String, enabled: Boolean) {
        capabilities.setToolEnabled(pluginId, toolId, enabled)
        pluginToolBridge.refreshToolFilter(pluginId)
    }

    internal fun activeAgentHooks(): List<BoundAgentHook> {
        capabilities.revision
        return if (isSafeMode) emptyList()
        else plugins.flatMap { plugin ->
            plugin.runtime?.takeIf { it.active && !it.context.faults.hasFault() }?.context?.activeAgentHooks.orEmpty()
        }.filter { bound ->
            capabilities.isAgentHookEnabled(bound.pluginId, bound.registeredId ?: bound.hook.id)
        }
    }

    internal fun activeModelProviders(): List<io.github.bytejuno.thetacore.provider.BoundModelProvider> =
        if (isSafeMode) emptyList()
        else plugins.flatMap { plugin ->
            plugin.runtime?.takeIf { it.active && !it.context.faults.hasFault() }?.context?.activeModelProviders.orEmpty()
        }

    internal fun activeSubagentTemplates(): List<BoundSubagentTemplate> =
        if (isSafeMode) emptyList() else subagentBridge.activeTemplates()

    internal fun activeSlashCommands(): List<SlashCommand> {
        capabilities.revision
        if (isSafeMode) return emptyList()
        val pairs = plugins.flatMap { plugin ->
            plugin.registeredSlashCommands.filter { (cmdId, _) ->
                capabilities.isSlashCommandEnabled(plugin.manifest.id, cmdId)
            }.map { (cmdId, cmd) -> Triple(plugin.manifest.id, cmdId, cmd) }
        }
        return pairs.sortedWith(
            compareByDescending<Triple<String, String, SlashCommand>> { (pluginId, cmdId, cmd) ->
                val preferred = capabilities.preferredSlashCommandOwner(cmd.name)
                preferred != null && preferred == "$pluginId/$cmdId"
            }.thenBy { it.first }.thenBy { it.second },
        ).map { it.third }
    }

    internal fun activeMessagePartRenderers(): List<MessagePartRenderer> =
        if (isSafeMode) emptyList()
        else plugins.flatMap { it.messagePartRenderers }.sortedByDescending { it.priority }

    internal fun activeComposerActions(): List<BoundComposerAction> =
        if (isSafeMode) emptyList()
        else plugins.flatMap { plugin -> plugin.composerActions.map { BoundComposerAction(plugin.manifest.id, it) } }
            .sortedByDescending { it.action.priority }

    internal fun activeChatSurfaces(): List<Pair<String, ChatSurface>> {
        capabilities.revision
        if (isSafeMode) return emptyList()
        val preferred = capabilities.preferredChatSurfaceKey()
        return plugins.flatMap { plugin ->
            plugin.registeredChatSurfaces.map { (surfaceId, surface) ->
                Triple(plugin.manifest.id, surfaceId, surface)
            }
        }.sortedWith(
            compareByDescending<Triple<String, String, ChatSurface>> { (pluginId, surfaceId, _) ->
                preferred != null && preferred == "$pluginId/$surfaceId"
            }.thenByDescending { it.third.priority }.thenBy { it.first }.thenBy { it.second },
        ).map { it.first to it.third }
    }

    internal val agentHooks by lazy {
        HostAgentHookRegistry(::activeAgentHooks, ::isSafeMode) { _, _, error -> logHostFailure(error) }
    }

    internal val modelProviders by lazy {
        io.github.bytejuno.thetacore.provider.PluginModelProviderRegistry(
            source = ::activeModelProviders,
            selectionStore = io.github.bytejuno.thetacore.provider.AndroidPluginModelSelectionStore(app),
            scope = host,
            onProviderError = { _, _, error -> logHostFailure(error) },
        )
    }

    private val subagentBridge by lazy {
        PluginSubagentBridge(
            bridgeProvider = ::activeSessionBridge,
            onRegistrationError = { _, _, error -> logHostFailure(error) },
        )
    }

    private val delegatingSessionBridge = object : SessionBridge {
        override suspend fun createSession(title: String?): String = activeSessionBridge().createSession(title)
        override suspend fun listSessions(limit: Int) = activeSessionBridge().listSessions(limit)
        override suspend fun sendMessage(sessionId: String, text: String, blobs: List<BlobRef>) =
            activeSessionBridge().sendMessage(sessionId, text, blobs)
        override suspend fun runSubagent(request: io.github.bytejuno.thetacore.sdk.SubagentTaskRequest) =
            activeSessionBridge().runSubagent(request)
        override suspend fun runSubagents(requests: List<io.github.bytejuno.thetacore.sdk.SubagentTaskRequest>) =
            activeSessionBridge().runSubagents(requests)
    }

    private val delegatingModelBridge = object : io.github.bytejuno.thetacore.sdk.ModelBridge {
        override suspend fun listModels() = activeCapabilityBridges().models.listModels()
        override suspend fun activeModel() = activeCapabilityBridges().models.activeModel()
        override fun stream(request: io.github.bytejuno.thetacore.sdk.protocol.ChatRequest, providerId: String?, modelId: String?) =
            activeCapabilityBridges().models.stream(request, providerId, modelId)
        override suspend fun complete(request: io.github.bytejuno.thetacore.sdk.protocol.ChatRequest, providerId: String?, modelId: String?) =
            activeCapabilityBridges().models.complete(request, providerId, modelId)
    }

    private val delegatingTerminalBridge = object : io.github.bytejuno.thetacore.sdk.TerminalBridge {
        override suspend fun exec(request: io.github.bytejuno.thetacore.sdk.TerminalExecRequest) =
            activeCapabilityBridges().terminal.exec(request)
        override suspend fun startSession(request: io.github.bytejuno.thetacore.sdk.TerminalExecRequest, label: String?) =
            activeCapabilityBridges().terminal.startSession(request, label)
        override suspend fun listSessions() = activeCapabilityBridges().terminal.listSessions()
        override suspend fun readSessionOutput(sessionId: String, offset: Long, maxChars: Int) =
            activeCapabilityBridges().terminal.readSessionOutput(sessionId, offset, maxChars)
        override suspend fun writeSessionInput(sessionId: String, input: String, appendNewline: Boolean) =
            activeCapabilityBridges().terminal.writeSessionInput(sessionId, input, appendNewline)
        override suspend fun stopSession(sessionId: String) = activeCapabilityBridges().terminal.stopSession(sessionId)
        override suspend fun stopAllSessions() = activeCapabilityBridges().terminal.stopAllSessions()
        override suspend fun linuxEnvironment() = activeCapabilityBridges().terminal.linuxEnvironment()
    }

    private val delegatingWorkspaceBridge = object : io.github.bytejuno.thetacore.sdk.WorkspaceBridge {
        override val rootDir: File get() = activeCapabilityBridges().workspace.rootDir
        override fun resolve(path: String): File = activeCapabilityBridges().workspace.resolve(path)
        override suspend fun readFile(path: String, offsetLine: Int, limitLines: Int) =
            activeCapabilityBridges().workspace.readFile(path, offsetLine, limitLines)
        override suspend fun writeFile(path: String, content: String, append: Boolean, createDirs: Boolean) =
            activeCapabilityBridges().workspace.writeFile(path, content, append, createDirs)
        override suspend fun editFile(path: String, oldText: String, newText: String, replaceAll: Boolean) =
            activeCapabilityBridges().workspace.editFile(path, oldText, newText, replaceAll)
        override suspend fun listDir(path: String?, recursive: Boolean, maxEntries: Int) =
            activeCapabilityBridges().workspace.listDir(path, recursive, maxEntries)
        override suspend fun glob(pattern: String, rootPath: String?, maxResults: Int) =
            activeCapabilityBridges().workspace.glob(pattern, rootPath, maxResults)
        override suspend fun grep(pattern: String, path: String?, isRegex: Boolean, ignoreCase: Boolean, glob: String?, maxMatches: Int) =
            activeCapabilityBridges().workspace.grep(pattern, path, isRegex, ignoreCase, glob, maxMatches)
    }

    private val delegatingScreenBridge = object : io.github.bytejuno.thetacore.sdk.ScreenBridge {
        override suspend fun status() = activeCapabilityBridges().screen.status()
        override suspend fun observe(includeTree: Boolean, includeScreenshot: Boolean, annotate: Boolean, maxNodes: Int) =
            activeCapabilityBridges().screen.observe(includeTree, includeScreenshot, annotate, maxNodes)
        override suspend fun capture() = activeCapabilityBridges().screen.capture()
        override suspend fun uiTree(maxNodes: Int) = activeCapabilityBridges().screen.uiTree(maxNodes)
        override suspend fun executeAction(actionName: String, args: kotlinx.serialization.json.JsonObject) =
            activeCapabilityBridges().screen.executeAction(actionName, args)
        override suspend fun virtualDisplayStatus() = activeCapabilityBridges().screen.virtualDisplayStatus()
        override suspend fun setVirtualDisplayPreferred(enabled: Boolean) =
            activeCapabilityBridges().screen.setVirtualDisplayPreferred(enabled)
        override suspend fun stopVirtualDisplay() = activeCapabilityBridges().screen.stopVirtualDisplay()
    }

    private val delegatingBrowserBridge = object : io.github.bytejuno.thetacore.sdk.BrowserBridge {
        override suspend fun open(url: String, waitUntil: String, timeoutMs: Long) =
            activeCapabilityBridges().browser.open(url, waitUntil, timeoutMs)
        override suspend fun currentPage() = activeCapabilityBridges().browser.currentPage()
        override suspend fun snapshot(includeText: Boolean, includeElements: Boolean, includeScreenshot: Boolean, maxTextChars: Int, maxElements: Int) =
            activeCapabilityBridges().browser.snapshot(includeText, includeElements, includeScreenshot, maxTextChars, maxElements)
        override suspend fun act(request: io.github.bytejuno.thetacore.sdk.BrowserActionRequest) =
            activeCapabilityBridges().browser.act(request)
        override suspend fun evalJs(script: String) = activeCapabilityBridges().browser.evalJs(script)
        override suspend fun cookies(url: String) = activeCapabilityBridges().browser.cookies(url)
        override suspend fun setCookie(url: String, cookie: String) = activeCapabilityBridges().browser.setCookie(url, cookie)
        override suspend fun requestManualTakeover(reason: String?) = activeCapabilityBridges().browser.requestManualTakeover(reason)
        override suspend fun finishManualTakeover() = activeCapabilityBridges().browser.finishManualTakeover()
        override fun webViewOrNull() = activeCapabilityBridges().browser.webViewOrNull()
        override suspend fun <T> withWebView(block: (android.webkit.WebView) -> T): T =
            activeCapabilityBridges().browser.withWebView(block)
    }

    private companion object {
        // Multiple manager instances must never multiply the process execution allowance.
        val executionBudget = PluginExecutionBudget()
        val hostToolBridge = HostToolBridgeRoot(executionBudget)
        val runModelSnapshots = io.github.bytejuno.thetacore.provider.RunModelSnapshots()
        val pluginToolBridge = PluginToolBridge(onRegistrationError = { _, _, error -> logHostFailure(error) })
    }

    /** Application startup owns the store and the single recovery attempt, never an Activity. */
    suspend fun initializeHostTools(
        policy: io.github.bytejuno.thetacore.agent.ledger.ApprovalPolicy = io.github.bytejuno.thetacore.agent.ledger.ApprovalPolicy(),
    ): HostToolExecutionService =
        hostToolBridge.initialize(io.github.bytejuno.thetacore.plugin.tools.AndroidScreenBackend(app),
            AndroidInvocationClock(app, executionBudget),
            imageTool = { store ->
                val attachments = io.github.bytejuno.thetacore.chat.ImageAttachments((store as AndroidAgentStore).privateImages)
                val imageClient = io.github.bytejuno.thetacore.agent.provider.openai.OpenAiImageClient()
                val workspace = io.github.bytejuno.thetacore.workspace.WorkspaceManager.get(app)
                io.github.bytejuno.thetacore.plugin.tools.HostImageGenerationTool(
                    attachments = attachments,
                    configurations = runModelSnapshots,
                    generateWithOptions = imageClient::generate,
                    normalizeGenerated = { io.github.bytejuno.thetacore.chat.normalizeGeneratedImage(it) },
                    defaultOptions = { io.github.bytejuno.thetacore.provider.ImageGenerationPreferenceStore(app).read().toOptions() },
                    readReference = { env, ref ->
                        if (ref.startsWith("private:")) {
                            attachments.read(env.sessionId, ref.removePrefix("private:"))
                        } else {
                            val file = workspace.operations.forRun(env).resolve(ref)
                            val limit = io.github.bytejuno.thetacore.agent.provider.openai.ImageLimits.BYTES.toLong()
                            file.takeIf { it.isFile && it.length() in 1L..limit }?.readBytes()
                        }
                    },
                )
            },
            policy = policy, skillReader = ::readSkill, activeSkillPackages = ::activeSkillPackages,
            rootTool = io.github.bytejuno.thetacore.root.RootRuntime.tool(app),
            webTools = io.github.bytejuno.thetacore.web.WebRuntime.tools(app),
            screenTools = io.github.bytejuno.thetacore.screen.ScreenRuntime.tools(
                app, runModelSnapshots::supportsScreenImages, chatFeatures = true,
            ),
            utilityTools = io.github.bytejuno.thetacore.utility.androidUtilityTools(app),
            workspaceTools = io.github.bytejuno.thetacore.workspace.workspaceBuiltInTools(
                io.github.bytejuno.thetacore.workspace.WorkspaceManager.get(app).operations,
            ),
            terminalTools = io.github.bytejuno.thetacore.terminal.TerminalRuntime.get(app).tools(
                registerWatch = (app as? io.github.bytejuno.thetacore.ThetaApplication)?.let { host ->
                    { sessionId, terminalSessionId, label, notifyOnExit, notifyAfterSeconds, wakeupPrompt, originCallId ->
                        host.sessionWakeups.registerProcessWatch(
                            sessionId = sessionId,
                            terminalSessionId = terminalSessionId,
                            label = label,
                            notifyOnExit = notifyOnExit,
                            notifyAfterSeconds = notifyAfterSeconds,
                            wakeupPrompt = wakeupPrompt,
                            originCallId = originCallId,
                        )
                    }
                },
                cancelWatch = (app as? io.github.bytejuno.thetacore.ThetaApplication)?.let { host ->
                    { sessionId, terminalSessionId ->
                        host.sessionWakeups.cancelTerminalWatches(sessionId, terminalSessionId)
                    }
                },
            ),
            browserTools = io.github.bytejuno.thetacore.browser.BrowserRuntime.get(app).tools(),
            scriptTools = io.github.bytejuno.thetacore.plugin.script.ScriptRuntime.get(app).tools(),
            notificationTool = io.github.bytejuno.thetacore.notification.recentNotificationsTool(app),
            subagentTool = HostSubagentRunTool((app as? io.github.bytejuno.thetacore.ThetaApplication)?.builtinSubagents,
                ::activeSessionBridge),
            agentHooks = agentHooks,
            memoryTools = { io.github.bytejuno.thetacore.memory.memoryTools(app, it) },
            conversationTools = { io.github.bytejuno.thetacore.chat.conversationHistoryTools(it) },
            learningTool = (app as? io.github.bytejuno.thetacore.ThetaApplication)?.let {
                io.github.bytejuno.thetacore.memory.LearningProposalTool(it.learningProposalStore)
            }) {
            AndroidAgentStore.open(app)
        }.also { service ->
            pluginToolBridge.toolEnabledFilter = capabilities::isToolEnabled
            pluginToolBridge.attachCatalog(service.catalog)
            subagentBridge.attachCatalog(service.catalog)
            io.github.bytejuno.thetacore.plugin.script.ScriptRuntime.get(app).setRecoverySuspended(!restored || skipLoading || skipDataLoading)
            io.github.bytejuno.thetacore.plugin.script.ScriptRuntime.get(app).attachCatalog(service.catalog)
        }
    private val stageCleanup = PluginStageCleanup()
    private val store = PluginStore(app.filesDir, app.cacheDir, PlatformPluginSignatureVerifier(app.packageManager), stageCleanup)
    private val states = PluginStateStore(app.filesDir)
    private val dataCatalog = PluginDataCatalog(app.filesDir, THETA_API_LEVEL, cleanup = stageCleanup)
    private val marketRevocations = MarketRevocations(app.filesDir)
    val dataPlugins = mutableStateListOf<ManagedPluginData>()
    val dataInventory = mutableStateListOf<ManagedDataRecord>()
    private val updates = PluginUpdates(app.filesDir, store)
    // Last-resort handling for application-owned launch jobs; never recursively launch
    // from this handler and never touch Compose state from an arbitrary thread.
    private val host = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate +
        CoroutineExceptionHandler { _, error -> logHostFailure(error) })
    private val operations = Mutex()
    private val gate = PluginLoadGate()
    private val recoveryBlocked = mutableSetOf<String>()
    // 已安排更新或回滚的 ID：这个进程里不能再加载，等冷启动切换。
    private val deferred = mutableSetOf<String>()
    private var restored by mutableStateOf(false)
    val dataThemesReady get() = restored
    private var skipLoading = false
    private var skipDataLoading = false
    var dataRecoveryBlocked by mutableStateOf(false)
        private set
    private val crashRecovery get() = (app as? io.github.bytejuno.thetacore.ThetaApplication)?.crashRecovery
    private val crashSuspects = mutableSetOf<String>()

    val plugins = mutableStateListOf<ManagedPlugin>()
    val failures = mutableStateListOf<String>()
    // Rejected packages remain removable without executing or trusting their manifest.
    val rejectedIds = mutableStateListOf<String>()

    // Replaces the UI Job only for serialized durable transitions. External URI acquisition,
    // copy and provider close NEVER enter here; their bounded wait preserves the caller Job.
    private suspend fun <T> operation(block: suspend () -> T): T = withContext(host.coroutineContext) {
        operations.withLock {
            try { block() } catch (error: SecurityException) {
                throw IOException("Plugin storage access failed", error)
            }
        }
    }

    suspend fun restore(skipPlugins: Boolean = false) = operation {
        restoreInternal(skipPlugins)
        // Application may attach MCP before or after restore. Both paths use the same latched policy.
        (app as? io.github.bytejuno.thetacore.ThetaApplication)?.mcp?.reload()
    }

    private suspend fun restoreInternal(skipPlugins: Boolean = false) {
        if (restored) return
        val policy = crashRecovery?.restorePolicy(skipPlugins)
        skipLoading = policy?.skipCode ?: skipPlugins
        dataRecoveryBlocked = policy?.skipData == true
        skipDataLoading = skipPlugins || dataRecoveryBlocked
        val recoveryActive = skipLoading || skipDataLoading
        if (recoveryActive) keepAliveRegistry.suspendForCrashRecovery()
        io.github.bytejuno.thetacore.terminal.TerminalRuntime.get(app).setRecoverySuspended(recoveryActive)
        io.github.bytejuno.thetacore.browser.BrowserRuntime.get(app).setRecoverySuspended(recoveryActive)
        // Keep scripts out of the runtime catalog until pending withdrawals have been replayed.
        io.github.bytejuno.thetacore.plugin.script.ScriptRuntime.get(app).setRecoverySuspended(true)
        scriptManager.setRecoverySuspended(true)
        if (app is io.github.bytejuno.thetacore.ThetaApplication) {
            io.github.bytejuno.thetacore.remote.RemoteControlRuntime.get(app).setRecoverySuspended(recoveryActive)
        }
        crashSuspects.addAll(policy?.suspects.orEmpty())
        val blocked = recoveryBlocked.toMutableSet()
        val interrupted = mutableSetOf<String>()
        val messages = mutableListOf<String>()
        val rejected = mutableSetOf<String>()
        recoverMarketBeforeAdmission(
            marketRevocations,
            app.filesDir,
            states,
            dataCatalog,
            revokeDataPreferences = {
                localePreference.revoke(it)
                themeLifecycle.revoke(it)
            },
            disableHook = { id ->
                io.github.bytejuno.thetacore.hook.HookHost.disableById(app, id)
            },
            scripts = scriptManager,
        )
        val restoredData = themeLifecycle.restore(dataCatalog, messages::add, crashSuspects, skipDataLoading, dataRecoveryBlocked)
        restoredData.forEach { replaceDataInventory(dataInventory, dataPlugins, it, skipDataLoading) }
        val installed = withContext(Dispatchers.IO) {
            try { store.cleanupColdStages() }
            catch (e: Exception) { messages += "Code stage cleanup failed: ${e.message}" }
            // Tombstones precede package parsing, including corrupt APKs.
            states.ids().forEach { id ->
                isolatePluginRecovery(id, blocked, messages::add) {
                    requireNoDataOwnership(app.filesDir, id)
                    var state = states.read(id)
                    if (id in crashSuspects && !state.pendingDelete) {
                        state = state.copy(enabled = false, resumeAfterRollback = false)
                        states.write(id, state)
                    }
                    if (state.pendingDelete) {
                        blocked += id
                        deletePluginRecovery(id, blocked) { deleteStored(id, state.clearData) }
                    } else if (recoverPluginUpdate(states, updates, id, state, skipLoading, messages::add)) {
                        // Recovery restores state before acknowledging its durable completion.
                    } else if (state.initializing) {
                        states.write(id, state.copy(enabled = false, initializing = false, resumeAfterRollback = false))
                        interrupted += id
                    }
                }
            }
            store.installed(messages::add) { rejected += it }.also { accepted ->
                rejected += store.retainedIds() - accepted.map { it.manifest.id }.toSet()
            }
        }
        // IO used local sets; publish quarantine changes only on serialized Main.
        recoveryBlocked.clear()
        recoveryBlocked.addAll(blocked)
        rejectedIds.addAll(rejected)
        failures.addAll(messages)
        installed.forEach { installedPlugin ->
            val id = installedPlugin.manifest.id
            val state = try {
                withContext(Dispatchers.IO) { states.read(id) }
            } catch (error: Exception) {
                blocked += id
                failures += "$id: ${pluginFailureIdentity(error)}"
                PluginState(enabled = false)
            }
            val plugin = ManagedPlugin(installedPlugin.manifest, state)
            plugin.embeddedHook = runCatching { withContext(Dispatchers.IO) { readEmbeddedHook(installedPlugin.apk) } }.getOrNull()
            plugin.canRollback = isolatePluginRecovery(id, blocked, failures::add) { canRollback(id) } ?: false
            plugin.updateObservation = isolatePluginRecovery(id, blocked, failures::add) {
                withContext(Dispatchers.IO) { updates.observation(id) }
            }
            plugins += plugin
            when {
                id in blocked -> plugin.status(if (state.pendingDelete) uiText(R.string.status_uninstall_pending) else uiText(R.string.status_state_unavailable))
                id in interrupted -> {
                    plugin.status(uiText(R.string.status_initialization_interrupted))
                    failures += "$id: previous initialization interrupted; disabled conservatively (cause unknown)"
                }
                id in crashSuspects -> plugin.status(uiText(R.string.status_crash_suspect))
                skipLoading -> plugin.status(uiText(R.string.status_safe_mode))
                !state.enabled -> plugin.status(uiText(R.string.status_disabled))
                else -> busy(plugin) { load(plugin, installedPlugin) }
            }
        }
        recoveryBlocked.addAll(blocked)
        restored = true
        scriptManager.setRecoverySuspended(recoveryActive)
        io.github.bytejuno.thetacore.plugin.script.ScriptRuntime.get(app).setRecoverySuspended(recoveryActive)
    }

    /** Main/UI lifetime: signal the bounded source worker before waiting for mutation cleanup. */
    fun closeImport(session: PluginImportSession) {
        if (session.closed) return
        session.closed = true
        session.source?.cancel()
        // An in-flight stage has not transferred ownership yet and will discard itself.
        if (session.code == null && session.data == null && session.hook == null && session.script == null) return
        host.launch { operation { discardImportInternal(session) } }
    }

    suspend fun discardImport(session: PluginImportSession) = withContext(Dispatchers.Main.immediate) {
        session.source?.cancel()
        operation { discardImportInternal(session) }
    }

    private suspend fun discardImportInternal(session: PluginImportSession) {
        val code = session.code
        val data = session.data
        // Store tickets already own every path. Even if a session is disposed or replaced,
        // failed deletion remains in the bounded shared registry and blocks new stages.
        try {
            withContext(Dispatchers.IO) {
                withPluginCleanup(cleanup = { code?.let(store::discard) }) {
                    data?.let(dataCatalog::discard)
                }
            }
        } finally {
            session.code = null
            session.data = null
            session.hook = null
            session.script = null
            session.marketConfirmation = null
        }
    }

    private val marketLazy = lazy { MarketCatalog(app, this) }
    val market: MarketCatalog get() = marketLazy.value
    internal fun peekMarket(): MarketCatalog? = if (marketLazy.isInitialized()) marketLazy.value else null

    fun marketEngine(trustedKeys: List<ByteArray>, officialSource: Boolean, available: () -> Boolean): MarketEngine = MarketEngine(this,
        MarketDownloader(app.cacheDir, PlatformPluginSignatureVerifier(app.packageManager)), trustedKeys, sourceAvailable = available, officialSource = officialSource)

    suspend fun marketNotice(id: String): MarketRevocationNotice? = operation {
        withContext(Dispatchers.IO) { marketRevocations.notice(id) }
    }

    suspend fun applyMarketRevocations(index: VerifiedMarketIndex) = operation {
        restoreInternal()
        index.requireFresh(System.currentTimeMillis())
        val installedHooks = withContext(Dispatchers.IO) {
            io.github.bytejuno.thetacore.hook.HookHost.installedHooks(app).map {
                MarketInstalled(it.id, it.version, MarketPluginType.HOOK)
            }
        }
        val installed = plugins.filter { !it.pendingDelete }.flatMap { plugin ->
            // An update publishes the next-start manifest while retaining the old runtime.
            // Both versions remain subject to revocation, even after ordinary disable.
            listOfNotNull(plugin.manifest.versionCode, plugin.runtime?.version).distinct().map {
                MarketInstalled(plugin.manifest.id, it, MarketPluginType.CODE)
            }
        } + dataInventory.filter { !it.state.pendingDelete && it.state.version > 0 }.map {
            MarketInstalled(it.id, it.state.version, MarketPluginType.DATA)
        } + installedHooks + scriptManager.installedPackages().map {
            MarketInstalled(it.id, it.versionCode, MarketPluginType.SCRIPT)
        }
        marketRevocations.apply(index, installed, ::disableMarketPlugin)
    }

    private suspend fun disableMarketPlugin(plugin: MarketInstalled) {
        when (plugin.type) {
            MarketPluginType.DATA -> if (dataInventory.any { it.id == plugin.id && !it.state.pendingDelete }) {
                setDataEnabledInternal(plugin.id, false)
            }
            MarketPluginType.CODE -> if (plugins.any { it.manifest.id == plugin.id && !it.pendingDelete }) {
                setEnabledInternal(plugin.id, false)
            }
            MarketPluginType.HOOK -> withContext(Dispatchers.IO) {
                io.github.bytejuno.thetacore.hook.HookHost.disableById(app, plugin.id)
            }
            MarketPluginType.SCRIPT -> withContext(Dispatchers.IO) {
                scriptManager.setPackageEnabled(plugin.id, false)
            }
        }
    }

    suspend fun installMarketScript(
        staged: StagedScriptPlugin,
        session: PluginImportSession,
        marketAuthorityAcknowledged: Boolean = false,
    ) = operation {
        dataRequire(!session.closed && session.script === staged, "Script import confirmation expired", PluginFailureReason.CONFIRMATION_EXPIRED)
        dataRequire(!dataRecoveryBlocked && !isSafeMode, "Plugin recovery blocks script installation", PluginFailureReason.DATA_RECOVERY)
        val confirmation = session.marketConfirmation ?: throw PluginPackageException("Missing market confirmation")
        marketRevocations.recover(staged.manifest.id, ::disableMarketPlugin)
        confirmation.confirm(marketAuthorityAcknowledged)
        withContext(Dispatchers.IO) {
            requireNoCodeOwnership(app.filesDir, staged.manifest.id)
            dataRequire(!File(app.filesDir, "plugin-data-catalog/${staged.manifest.id}").exists(), "Data-owned script ID")
            if (scriptManager.installedPackages().none { it.id == staged.manifest.id }) {
                requireNoDataOwnership(app.filesDir, staged.manifest.id)
            }
            dataRequire(store.versions(staged.manifest.id).isEmpty(), "Code-owned script ID")
            staged.install(scriptManager, app.cacheDir, confirmation)
        }
        session.script = null
        session.marketConfirmation = null
    }

    suspend fun reenableMarketScript(id: String) = operation {
        dataRequire(!dataRecoveryBlocked && !isSafeMode, "Plugin recovery blocks script activation", PluginFailureReason.DATA_RECOVERY)
        withContext(Dispatchers.IO) {
            marketRevocations.recover(id, ::disableMarketPlugin)
            scriptManager.setPackageEnabled(id, true)
        }
    }

    suspend fun installMarketHook(
        staged: StagedHookPlugin,
        session: PluginImportSession,
        marketAuthorityAcknowledged: Boolean = false,
    ) = operation {
        dataRequire(!session.closed && session.hook === staged, "Hook import confirmation expired", PluginFailureReason.CONFIRMATION_EXPIRED)
        session.marketConfirmation?.confirm(marketAuthorityAcknowledged)
        val hookHost = io.github.bytejuno.thetacore.hook.HookHost
        val action = hookHost.beginAction()
        try {
            withContext(Dispatchers.IO) {
                val grant = hookHost.requestScopes(staged.hook.descriptor.targets, action)
                hookHost.publish(app, staged.hook, grant)
            }
            session.hook = null
            session.marketConfirmation = null
        } catch (error: CancellationException) {
            throw error
        } catch (error: PluginPackageException) {
            throw error
        } catch (error: Exception) {
            throw PluginPackageException(error.message ?: "Hook installation failed", cause = error)
        }
    }

    suspend fun reenableMarketHook(id: String) = operation {
        withContext(Dispatchers.IO) {
            marketRevocations.recover(id, ::disableMarketPlugin)
            val action = io.github.bytejuno.thetacore.hook.HookHost.beginAction()
            io.github.bytejuno.thetacore.hook.HookHost.enableById(app, id, action)
        }
    }

    suspend fun stageMarket(file: File, session: PluginImportSession, confirmation: MarketConfirmation): MarketStage {
        var owned: MarketStage? = null
        try { return serializedPluginImport(operations, host.coroutineContext) {
            restoreInternal()
            dataRequire(!session.closed && session.source == null, "Market import session unavailable")
            dataRequire(!dataRecoveryBlocked, "Plugin recovery blocks market staging", PluginFailureReason.DATA_RECOVERY)
            discardImportInternal(session)
            val staged = withContext(Dispatchers.IO) {
                stageMarketPackage(
                    file = file,
                    confirmation = confirmation,
                    code = store,
                    data = dataCatalog,
                    hookSignatureVerifier = PlatformPluginSignatureVerifier(app.packageManager),
                    hookTargetCheck = { target -> io.github.bytejuno.thetacore.hook.HookTargetPolicy.check(app, target) },
                )
            }
            if (session.closed) {
                withContext(Dispatchers.IO) {
                    when (staged) {
                        is MarketStage.Code -> store.discard(staged.staged)
                        is MarketStage.Data -> dataCatalog.discard(staged.staged)
                        is MarketStage.Hook -> Unit
                        is MarketStage.Script -> Unit
                    }
                }
                throw CancellationException("Market import closed")
            }
            when (staged) {
                is MarketStage.Code -> session.code = staged.staged
                is MarketStage.Data -> session.data = staged.staged
                is MarketStage.Hook -> session.hook = staged.staged
                is MarketStage.Script -> session.script = staged.staged
            }
            session.marketConfirmation = confirmation
            owned = staged
            staged
        } } catch (error: Throwable) {
            // A cancelled gate waiter owns nothing and must not queue non-cancellable cleanup.
            val stage = owned ?: throw error
            // Cancellation can win at the host-to-caller return boundary. Retire only this
            // exact confirmation, never a replacement import that acquired the gate later.
            withContext(NonCancellable) { operation {
                if ((stage is MarketStage.Code && session.code === stage.staged) ||
                    (stage is MarketStage.Data && session.data === stage.staged) ||
                    (stage is MarketStage.Hook && session.hook === stage.staged) ||
                    (stage is MarketStage.Script && session.script === stage.staged)) discardImportInternal(session)
            } }
            throw error
        }
    }

    private fun openImport(uri: Uri): java.io.InputStream {
        if (uri.scheme == "file") {
            val path = uri.path ?: throw PluginPackageException("Invalid file URI", PluginFailureReason.FILE_UNAVAILABLE)
            if (File(path).canonicalFile.toPath().startsWith(app.dataDir.canonicalFile.toPath())) {
                throw PluginPackageException("Refusing to read app data", PluginFailureReason.FILE_UNAVAILABLE)
            }
        }
        return openPluginImportStream { app.contentResolver.openInputStream(uri) }
    }

    private suspend fun <T : Any> importSource(
        uri: Uri, session: PluginImportSession, maxBytes: Long,
        stageLocal: (File) -> T, discard: (T) -> Unit, assign: (T) -> Unit,
    ): T? = withContext(Dispatchers.Main.immediate) {
        if (session.closed) return@withContext null
        dataRequire(!stageCleanup.hasPending, "Import cleanup pending; use Retry import cleanup", PluginFailureReason.IMPORT_CLEANUP_PENDING)
        session.source?.cancel()
        // Fail-fast process-wide admission BEFORE any host job/queue or provider acquisition.
        val copy = pluginImportSources.start(File(app.cacheDir, "plugin-import-sources"), maxBytes,
            { openImport(uri) }, ::logHostFailure)
        session.source = copy
        try {
            stagePluginCopy(copy,
                serialized = { action -> serializedPluginImport(operations, host.coroutineContext) {
                    restoreInternal()
                    if (session.closed || session.source !== copy) null
                    else { discardImportInternal(session); action() }
                } },
                stage = { file -> withContext(Dispatchers.IO) { stageLocal(file) } },
                discard = { value -> withContext(Dispatchers.IO) { discard(value) } },
                publish = { value ->
                    if (session.closed || session.source !== copy) false
                    else { assign(value); true }
                },
            )
        } catch (error: Throwable) {
            // Covers cancellation at the host-to-caller return boundary after publication.
            // A replacement import owns its own token; never discard its stage here.
            copy.cancel()
            transferImportFailure(session, copy, error,
                enqueue = { action -> host.launch { operation { action() } }; Unit },
                discard = { owned -> discardImportInternal(owned) }, report = ::logHostFailure)
            throw error
        } finally {
            if (session.source === copy) session.source = null
        }
    }

    suspend fun retryImportCleanup() = operation { withContext(Dispatchers.IO) { stageCleanup.retry() } }

    suspend fun stageSmart(uri: Uri, session: PluginImportSession, displayName: String? = null): SmartStage? =
        importSource(
            uri, session, PACKAGE_MAX_BYTES,
            stageLocal = { file ->
                when (detectPluginKind(file, displayName)) {
                    DetectedPluginKind.CODE -> SmartStage.Code(
                        stagePluginInput(
                            open = { file.inputStream() },
                            stage = store::stage,
                            discard = store::discard,
                            validate = {
                                dataRequire(
                                    isSupportedPluginApiLevel(it.manifest.apiLevel),
                                    "Unsupported API level",
                                    PluginFailureReason.UNSUPPORTED_API,
                                )
                            },
                        ),
                    )
                    DetectedPluginKind.DATA -> {
                        dataRequire(
                            !dataRecoveryBlocked,
                            "Data recovery mode; resume on next cold start before importing",
                            PluginFailureReason.DATA_RECOVERY,
                        )
                        SmartStage.Data(
                            stagePluginInput(
                                open = { file.inputStream() },
                                stage = dataCatalog::stage,
                                discard = dataCatalog::discard,
                            ),
                        )
                    }
                    DetectedPluginKind.HOOK_ONLY -> {
                        val copy = File.createTempFile("smart-hook-", ".apk", app.cacheDir)
                        file.copyTo(copy, overwrite = true)
                        try {
                            val imported = io.github.bytejuno.thetacore.hook.HookHost.inspectBytes(app, copy.readBytes())
                            SmartStage.Hook(StagedLocalHook(copy, imported))
                        } catch (error: Throwable) {
                            copy.delete()
                            throw error
                        }
                    }
                    DetectedPluginKind.SCRIPT_ZIP -> {
                        dataRequire(!dataRecoveryBlocked, "Plugin recovery blocks script import", PluginFailureReason.DATA_RECOVERY)
                        val copy = File.createTempFile("smart-script-", ".zip", app.cacheDir)
                        file.copyTo(copy, overwrite = true)
                        try {
                            val manifest = io.github.bytejuno.thetacore.plugin.script.ScriptPluginManager.readManifestFromZip(copy)
                            SmartStage.ScriptZip(StagedLocalScriptZip(copy, manifest))
                        } catch (error: Throwable) {
                            copy.delete()
                            throw error
                        }
                    }
                    DetectedPluginKind.SCRIPT_FILE -> {
                        dataRequire(!dataRecoveryBlocked, "Plugin recovery blocks script import", PluginFailureReason.DATA_RECOVERY)
                        val ext = (displayName ?: file.name).lowercase().substringAfterLast('.', "sh")
                        val content = decodeUtf8Strict(file.readBytes())
                        val toolName = sanitizeScriptToolName(displayName)
                        SmartStage.ScriptFile(StagedLocalScriptFile(file, toolName, ext, content))
                    }
                }
            },
            discard = { staged ->
                when (staged) {
                    is SmartStage.Code -> store.discard(staged.staged)
                    is SmartStage.Data -> dataCatalog.discard(staged.staged)
                    is SmartStage.Hook -> staged.staged.file.delete()
                    is SmartStage.ScriptZip -> staged.staged.file.delete()
                    is SmartStage.ScriptFile -> Unit
                }
            },
            assign = { staged ->
                when (staged) {
                    is SmartStage.Code -> session.code = staged.staged
                    is SmartStage.Data -> session.data = staged.staged
                    is SmartStage.Hook, is SmartStage.ScriptZip, is SmartStage.ScriptFile -> Unit
                }
            },
        )

    suspend fun installLocalHook(staged: StagedLocalHook) = operation {
        val hookHost = io.github.bytejuno.thetacore.hook.HookHost
        val action = hookHost.beginAction()
        try {
            withContext(Dispatchers.IO) {
                val grant = hookHost.requestScopes(staged.hook.descriptor.targets, action)
                hookHost.publish(app, staged.hook, grant)
            }
        } finally {
            withContext(Dispatchers.IO) { staged.file.delete() }
        }
    }

    suspend fun installLocalScriptZip(staged: StagedLocalScriptZip) = operation {
        dataRequire(!dataRecoveryBlocked && !isSafeMode, "Plugin recovery blocks script activation", PluginFailureReason.DATA_RECOVERY)
        try {
            withContext(Dispatchers.IO) { scriptManager.installZip(staged.file) }
        } finally {
            withContext(Dispatchers.IO) { staged.file.delete() }
        }
    }

    suspend fun installLocalScriptFile(staged: StagedLocalScriptFile) = operation {
        dataRequire(!dataRecoveryBlocked && !isSafeMode, "Plugin recovery blocks script activation", PluginFailureReason.DATA_RECOVERY)
        withContext(Dispatchers.IO) {
            scriptManager.writeLocalScript(
                name = staged.toolName,
                extension = staged.extension,
                content = staged.content,
            )
        }
    }

    suspend fun stage(uri: Uri, session: PluginImportSession): StagedPlugin? = importSource(
        uri, session, PACKAGE_MAX_BYTES,
        stageLocal = { file -> stagePluginInput(
            open = { file.inputStream() }, stage = store::stage,
            discard = store::discard,
            validate = { dataRequire(isSupportedPluginApiLevel(it.manifest.apiLevel), "Unsupported API level", PluginFailureReason.UNSUPPORTED_API) },
        ) },
        discard = store::discard,
        assign = { session.code = it },
    )

    suspend fun stageData(uri: Uri, session: PluginImportSession): StagedPluginData? {
        operation {
            restoreInternal()
            dataRequire(!dataRecoveryBlocked, "Data recovery mode; resume on next cold start before importing", PluginFailureReason.DATA_RECOVERY)
        }
        return importSource(
            uri, session, PluginDataLimits().compressedBytes.toLong(),
            stageLocal = { file -> stagePluginInput(
                open = { file.inputStream() }, stage = dataCatalog::stage, discard = dataCatalog::discard,
            ) },
            discard = dataCatalog::discard,
            assign = { session.data = it },
        )
    }

    suspend fun installData(session: PluginImportSession, staged: StagedPluginData, digest: String, acknowledged: Boolean,
        marketAuthorityAcknowledged: Boolean = false) = operation {
        restoreInternal()
        dataRequire(!dataRecoveryBlocked, "Data recovery mode; importing unavailable", PluginFailureReason.DATA_RECOVERY)
        dataRequire(!session.closed && session.source == null && session.data === staged, "Unknown data confirmation", PluginFailureReason.CONFIRMATION_EXPIRED)
        // Settle older disable decisions against the current version before replacing it.
        // Failure keeps this confirmation owned by the session for a later retry.
        marketRevocations.recover(staged.manifest.id, ::disableMarketPlugin)
        session.marketConfirmation?.confirm(marketAuthorityAcknowledged)
        // Repair a failed revocation against the OLD inventory before replacement can make
        // its theme available again. A failed commit leaves the confirmation owned by session.
        themeLifecycle.reconcile(dataCatalog, dataInventory, dataPlugins, staged.manifest.id)
        session.data = null // ownership transfers to install, disposal cannot delete it.
        installStagedDataInternal(staged, digest, acknowledged)
    }

    /** Direct no-prompt data ZIP install entry for local development and Agent self-extension. */
    suspend fun installDataDirect(zipFile: File): ManagedDataRecord = installDataFile(zipFile, null)

    suspend fun previousSkill(choice: GitHubSkillChoice): PreviousSkill? = operation {
        restoreInternal()
        if (skipDataLoading || choice.pluginId in crashSuspects) throw SkillUpdateConflict()
        dataInventory.selectedSkill(choice)?.let { withContext(Dispatchers.IO) { dataCatalog.previousSkill(it) } }
    }

    suspend fun installReviewedSkill(zipFile: File, review: GitHubSkillReview): ManagedDataRecord =
        installDataFile(zipFile, review)

    private suspend fun installDataFile(zipFile: File, review: GitHubSkillReview?): ManagedDataRecord = operation {
        restoreInternal()
        dataRequire(!dataRecoveryBlocked, "Data recovery mode; importing unavailable", PluginFailureReason.DATA_RECOVERY)
        dataRequire(!stageCleanup.hasPending, "Import cleanup pending; use Retry import cleanup", PluginFailureReason.IMPORT_CLEANUP_PENDING)
        dataRequire(zipFile.isFile, "Cannot open selected file", PluginFailureReason.FILE_UNAVAILABLE)
        val staged = withContext(Dispatchers.IO) {
            stagePluginInput(
                open = { openPluginImportStream { zipFile.inputStream() } },
                stage = dataCatalog::stage,
                discard = dataCatalog::discard,
            )
        }
        try {
            if (review != null && staged.sha256 != review.digest) throw SkillUpdateConflict()
            marketRevocations.recover(staged.manifest.id, ::disableMarketPlugin)
            themeLifecycle.reconcile(dataCatalog, dataInventory, dataPlugins, staged.manifest.id)
            if (review != null && (skipDataLoading || staged.manifest.id in crashSuspects ||
                dataInventory.selectedSkill(review.choice) != review.previous?.selection)
            ) throw SkillUpdateConflict()
        } catch (error: Throwable) {
            withPluginCleanup(cleanup = { withContext(Dispatchers.IO) { dataCatalog.discard(staged) } }) { throw error }
        }
        installStagedDataInternal(staged, review?.digest ?: staged.sha256, acknowledged = true, review = review)
    }

    private suspend fun installStagedDataInternal(
        staged: StagedPluginData,
        digest: String,
        acknowledged: Boolean,
        review: GitHubSkillReview? = null,
    ): ManagedDataRecord {
        val selected = withContext(Dispatchers.IO) { dataCatalog.install(staged, digest, acknowledged, review) }
        if (stageCleanup.hasPending) failures += "Data installed; import cleanup pending; use Retry import cleanup"
        val record = if (selected.manifest.id in crashSuspects) withContext(Dispatchers.IO) {
            dataCatalog.managementRecord(selected.manifest.id, crashQuarantined = true)
        } else PluginDataRecord(selected.manifest.id, selected.state, selected)
        replaceDataInventory(dataInventory, dataPlugins, record, skipDataLoading)
        // Installation is already durable: publish its actual inventory even if preferences
        // cannot commit. Cold restore and the next install retry this exact-theme check.
        themeLifecycle.reconcile(dataCatalog, dataInventory, dataPlugins, selected.manifest.id)
        return dataInventory.first { it.id == selected.manifest.id }
    }

    suspend fun setDataEnabled(id: String, enabled: Boolean) = operation {
        restoreInternal()
        if (enabled) marketRevocations.recover(id, ::disableMarketPlugin)
        setDataEnabledInternal(id, enabled)
    }

    private suspend fun setDataEnabledInternal(id: String, enabled: Boolean) {
        dataRequire(!dataRecoveryBlocked, "Data recovery mode; data selection unavailable", PluginFailureReason.DATA_RECOVERY)
        val previous = dataPlugins.firstOrNull { it.selection.manifest.id == id }?.selection
        // Finish preference revocation before any later enable can enter this operation mutex.
        // Retrying enable after quarantine/persistence failure also has to finish the commit.
        if (!enabled || dataPlugins.none { it.active && it.selection.manifest.id == id }) {
            localePreference.revoke(id)
            themeLifecycle.revoke(id)
        }
        withContext(Dispatchers.IO) { dataCatalog.setEnabled(id, enabled, previous) }
        // Durable disable precedes revocation; management survives invalid or missing bytes.
        dataPlugins.removeAll { it.selection.manifest.id == id }
        var acknowledgementFailed = false
        if (enabled && id in crashSuspects) {
            val acknowledged = withContext(Dispatchers.IO) { crashRecovery?.acknowledgeSuspect(id) == true }
            if (acknowledged) crashSuspects.remove(id) else acknowledgementFailed = true
        }
        val record = withContext(Dispatchers.IO) { dataCatalog.managementRecord(id, id in crashSuspects) }
        replaceDataInventory(dataInventory, dataPlugins, record, skipDataLoading)
        if (acknowledgementFailed) throw IOException("Cannot acknowledge data crash quarantine; page remains blocked")
    }

    suspend fun uninstallData(id: String) = operation {
        localePreference.revoke(id)
        themeLifecycle.revoke(id)
        withContext(Dispatchers.IO) { dataCatalog.beginDelete(id) }
        dataPlugins.removeAll { it.selection.manifest.id == id }
        val pending = withContext(Dispatchers.IO) { dataCatalog.managementRecord(id) }
        replaceDataInventory(dataInventory, dataPlugins, pending, skipDataLoading)
        try {
            withContext(Dispatchers.IO) { dataCatalog.finishDelete(id) }
            dataInventory.removeAll { it.id == id }
        } catch (e: Exception) {
            failures += "$id: data uninstall pending; retry uninstall: ${e.message}"
            throw e
        }
    }

    fun isDataPageActive(page: ManagedPluginData): Boolean = isManagedDataPageActive(dataPlugins, page)

    suspend fun readDataPage(page: ManagedPluginData, path: String?): PluginDataContent = operation {
        dataRequire(isDataPageActive(page), "Data page revoked", PluginFailureReason.DATA_PAGE_REVOKED)
        try { withContext(Dispatchers.IO) { dataCatalog.content(page.selection, path) } }
        catch (e: Exception) {
            themeLifecycle.quarantine(dataInventory, dataPlugins, page, e.message ?: "Invalid data content")
            failures += "${page.selection.manifest.id}: data page isolated: ${e.message}"
            throw e
        }
    }

    suspend fun activePromptData(): PluginPromptData = operation {
        restoreInternal()
        val collected = mutableListOf<PluginPromptData>()
        for (page in dataPlugins.filter { it.active }) {
            if (!isDataPageActive(page)) continue
            try {
                collected += withContext(Dispatchers.IO) { dataCatalog.promptData(page.selection) }
            } catch (error: Exception) {
                if (error is CancellationException) throw error
                themeLifecycle.quarantine(dataInventory, dataPlugins, page, "Invalid prompt archive")
                failures += "${page.selection.manifest.id}: prompt archive isolated"
            }
        }
        collected.flatMap { it.errors }.forEach { if (it !in failures) failures += it }
        PluginPromptData(collected.flatMap { it.skills }.sortedBy { it.id },
            collected.flatMap { it.personas }.sortedBy { it.id },
            selections = collected.flatMap { it.selections.entries }.associate { it.toPair() })
    }

    private suspend fun activeSkillPackages(): Set<SelectedPluginData> = operation {
        restoreInternal()
        dataPlugins.filter { it.active }.mapTo(mutableSetOf()) { it.selection }
    }

    suspend fun readSkill(selection: SelectedPluginData, id: String, path: String): String = operation {
        restoreInternal()
        val pluginId = skillLocation(id, path).first
        val page = dataPlugins.singleOrNull { it.active && it.selection.manifest.id == pluginId }
            ?: throw PluginPackageException("Skill package unavailable")
        dataRequire(isDataPageActive(page), "Skill package revoked")
        withContext(Dispatchers.IO) { dataCatalog.readSkill(selection, id, path) }
    }

    /** Loads validated provider preset JSON templates from all currently enabled data plugins. */
    suspend fun activeMcpPresets(): List<McpPreset> = operation {
        restoreInternal()
        val result = mutableListOf<McpPreset>()
        for (page in dataPlugins.filter { it.active }) {
            if (isDataPageActive(page)) result += withContext(Dispatchers.IO) { dataCatalog.readMcpPresets(page.selection) }
        }
        result.sortedBy { it.key }
    }

    suspend fun selectTheme(key: String) = operation {
        // Never initialize inventory here: startup owns the safe-mode restore policy.
        dataRequire(restored, "Theme recovery has not finished", PluginFailureReason.DATA_RECOVERY)
        themeLifecycle.select(dataCatalog, dataInventory, dataPlugins, key)
    }

    suspend fun selectThemePalette(dynamic: Boolean) = operation {
        dataRequire(restored, "Theme recovery has not finished", PluginFailureReason.DATA_RECOVERY)
        themeLifecycle.selectPalette(dynamic)
    }

    suspend fun activeThemes(): List<io.github.bytejuno.thetacore.ui.theme.PluginTheme> = operation {
        // Theme observers must not race the Activity's skip_plugins restore decision.
        if (!restored) return@operation emptyList()
        val collected = mutableListOf<io.github.bytejuno.thetacore.ui.theme.PluginTheme>()
        for (page in dataPlugins.filter { it.active }) {
            try {
                val result = withContext(Dispatchers.IO) { dataCatalog.readThemes(page.selection) }
                collected += result.themes
                result.errors.forEach { if (it !in failures) failures += it }
            } catch (error: Exception) {
                if (error is CancellationException) throw error
                themeLifecycle.quarantine(dataInventory, dataPlugins, page, "Invalid theme archive")
                failures += "${page.selection.manifest.id}: theme archive isolated"
            }
        }
        collected.sortedBy { it.key }
    }

    fun chooseLocalePack(pack: PluginLocalePack?) {
        host.launch {
            operation {
                if (pack == null || dataPlugins.any { it.providesLocales && it.selection == pack.selection }) {
                    localePreference.select(pack?.key)
                }
            }
        }
    }

    suspend fun activeLocalePacks(): List<PluginLocalePack> = operation {
        if (!restored) return@operation emptyList()
        val collected = mutableListOf<PluginLocalePack>()
        for (page in dataPlugins.filter { it.providesLocales }) {
            val errors = mutableListOf<String>()
            try {
                collected += withContext(Dispatchers.IO) { dataCatalog.readLocalePacks(page.selection, errors::add) }
                errors.forEach { if (it !in failures) failures += it }
            } catch (cancelled: CancellationException) { throw cancelled }
            catch (error: Exception) {
                themeLifecycle.quarantine(dataInventory, dataPlugins, page, error.message ?: "Invalid language archive")
            }
        }
        val selected = selectedLocalePackKey
        if (selected != null && collected.none { it.key == selected }) localePreference.select(null)
        collected.sortedBy { it.key }
    }

    suspend fun activeProviderTemplates(): List<ProviderTemplate> = operation {
        restoreInternal()
        val activePages = dataPlugins.filter { it.active }
        val collected = mutableListOf<ProviderTemplate>()
        for (page in activePages) {
            if (!isDataPageActive(page)) continue
            try {
                val result = withContext(Dispatchers.IO) { dataCatalog.readProviderTemplates(page.selection) }
                collected += result.templates
                result.errors.forEach { failures += it }
            } catch (error: Exception) {
                themeLifecycle.quarantine(dataInventory, dataPlugins, page, error.message ?: "Invalid data content")
                failures += "${page.selection.manifest.id}: provider templates isolated: ${error.message}"
            }
        }
        collected.sortedWith(compareBy({ it.pluginId }, { it.entryPath }))
    }

    suspend fun install(staged: StagedPlugin, session: PluginImportSession, allowCodeOnlyRollback: Boolean = false,
        marketAuthorityAcknowledged: Boolean = false, publishEmbeddedHook: Boolean = false) = operation {
        restoreInternal()
        dataRequire(!session.closed && session.source == null && session.code === staged, "Unknown code confirmation", PluginFailureReason.CONFIRMATION_EXPIRED)
        marketRevocations.recover(staged.manifest.id, ::disableMarketPlugin)
        session.marketConfirmation?.confirm(marketAuthorityAcknowledged)
        session.code = null
        val plugin = installStagedCodeInternal(staged, allowCodeOnlyRollback)
        if (publishEmbeddedHook && staged.embeddedHook != null) {
            publishEmbeddedHookBestEffort(plugin.manifest.id, plugin.manifest.versionCode)
        }
        Unit
    }

    /** Direct no-prompt code APK install entry for local development and Agent self-extension. */
    suspend fun installDirect(
        apkFile: File,
        allowCodeOnlyRollback: Boolean = false,
        publishEmbeddedHook: Boolean = false,
    ): ManagedPlugin = operation {
        restoreInternal()
        dataRequire(!stageCleanup.hasPending, "Import cleanup pending; use Retry import cleanup", PluginFailureReason.IMPORT_CLEANUP_PENDING)
        dataRequire(apkFile.isFile, "Cannot open selected file", PluginFailureReason.FILE_UNAVAILABLE)
        val staged = withContext(Dispatchers.IO) {
            stagePluginInput(
                open = { openPluginImportStream { apkFile.inputStream() } },
                stage = store::stage,
                discard = store::discard,
                validate = { dataRequire(isSupportedPluginApiLevel(it.manifest.apiLevel), "Unsupported API level", PluginFailureReason.UNSUPPORTED_API) },
            )
        }
        try {
            marketRevocations.recover(staged.manifest.id, ::disableMarketPlugin)
        } catch (error: Throwable) {
            withPluginCleanup(cleanup = { withContext(Dispatchers.IO) { store.discard(staged) } }) { throw error }
        }
        val plugin = installStagedCodeInternal(staged, allowCodeOnlyRollback)
        if (publishEmbeddedHook && staged.embeddedHook != null) {
            publishEmbeddedHookBestEffort(plugin.manifest.id, plugin.manifest.versionCode)
        }
        plugin
    }

    suspend fun publishEmbeddedHookForPlugin(id: String) = operation {
        restoreInternal()
        val plugin = managed(id)
        val descriptor = plugin.embeddedHook ?: withContext(Dispatchers.IO) {
            store.inspectEmbeddedHook(id, plugin.manifest.versionCode)
        } ?: throw PluginPackageException("Plugin does not contain an embedded Hook manifest")
        plugin.embeddedHook = descriptor
        val apk = withContext(Dispatchers.IO) {
            pluginPath(pluginPath(app.filesDir.canonicalFile, "plugins"), "$id/${plugin.manifest.versionCode}/plugin.apk")
        }
        val imported = withContext(Dispatchers.IO) {
            io.github.bytejuno.thetacore.hook.HookHost.inspectBytes(app, apk.readBytes())
        }
        val action = io.github.bytejuno.thetacore.hook.HookHost.beginAction()
        io.github.bytejuno.thetacore.hook.HookHost.runAction(action) {
            val grant = io.github.bytejuno.thetacore.hook.HookHost.requestScopes(imported.descriptor.targets, action)
            io.github.bytejuno.thetacore.hook.HookHost.publish(app, imported, grant)
        }
    }

    private suspend fun publishEmbeddedHookBestEffort(id: String, versionCode: Long) {
        try {
            val apk = withContext(Dispatchers.IO) {
                pluginPath(pluginPath(app.filesDir.canonicalFile, "plugins"), "$id/$versionCode/plugin.apk")
            }
            val imported = withContext(Dispatchers.IO) {
                io.github.bytejuno.thetacore.hook.HookHost.inspectBytes(app, apk.readBytes())
            }
            val action = io.github.bytejuno.thetacore.hook.HookHost.beginAction()
            io.github.bytejuno.thetacore.hook.HookHost.runAction(action) {
                val grant = io.github.bytejuno.thetacore.hook.HookHost.requestScopes(imported.descriptor.targets, action)
                io.github.bytejuno.thetacore.hook.HookHost.publish(app, imported, grant)
            }
        } catch (cancelled: kotlinx.coroutines.CancellationException) {
            throw cancelled
        } catch (error: Throwable) {
            failures += "$id: embedded Hook publish failed: ${pluginFailureIdentity(error)}"
        }
    }

    private suspend fun installStagedCodeInternal(staged: StagedPlugin, allowCodeOnlyRollback: Boolean): ManagedPlugin {
        val id = staged.manifest.id
        val old = plugins.firstOrNull { it.manifest.id == id }
        old?.busy(true)
        var published = false
        var updateRecoveryUncertain = false
        return withPluginInstallRecovery(
            id = id,
            isManaged = { plugins.any { it.manifest.id == id } },
            retainedIds = { withContext(Dispatchers.IO) { store.retainedIds() } },
            rejectedIds = rejectedIds,
            cleanup = {
                withPluginCleanup(cleanup = { if (!published) withContext(Dispatchers.IO) { store.discard(staged) } }) {
                    old?.busy(false)
                    if (updateRecoveryUncertain) {
                        recoveryBlocked += id
                        deferred += id
                        old?.status(uiText(R.string.status_publication_uncertain))
                        failures += "$id: update publication requires cold-start recovery"
                    }
                }
            },
        ) {
            val (installed, state) = withContext(Dispatchers.IO) {
                requireNoDataOwnership(app.filesDir, id)
                val state = states.read(id)
                if (state.pendingDelete) throw PluginPackageException("Uninstall pending; restart required", PluginFailureReason.UNINSTALL_PENDING)
                if (id in deferred) throw PluginPackageException("Update or rollback pending; restart required", PluginFailureReason.RESTART_PENDING)
                if (updates.read(id)?.phase in setOf(UpdatePhase.ROLLBACK, UpdatePhase.RECOVERED)) {
                    throw PluginPackageException("Update or rollback pending; restart required", PluginFailureReason.RESTART_PENDING)
                }
                if (!isSupportedPluginApiLevel(staged.manifest.apiLevel)) throw PluginPackageException("Unsupported API level", PluginFailureReason.UNSUPPORTED_API)
                // Upgrades preserve desired state; first install defaults to enabled.
                states.write(id, state)
                val from = store.versions(id).lastOrNull()
                val intent = from?.let {
                    updates.prepareInstall(id, it, staged.manifest.versionCode, allowCodeOnlyRollback)
                }
                val installed = try {
                    store.install(staged).also {
                        published = true
                        intent?.let(updates::commitInstall)
                    }
                } catch (error: Exception) {
                    // A failed publication may already own a package or journal. Do not
                    // accept a second upgrade or reload this ID before cold recovery.
                    updateRecoveryUncertain = intent != null
                    try { intent?.let(updates::cancelInstall) }
                    catch (cleanup: Exception) { error.addSuppressed(cleanup) }
                    throw error
                }
                installed to state
            }
            if (stageCleanup.hasPending) failures += "$id installed; import cleanup pending; use Retry import cleanup"
            rejectedIds.remove(id)
            val update = withContext(Dispatchers.IO) { store.versions(id).size > 1 }
            if (update) deferred += id
            val plugin = ManagedPlugin(installed.manifest, state)
            plugin.embeddedHook = staged.embeddedHook
            plugin.canRollback = canRollback(id)
            plugin.updateObservation = withContext(Dispatchers.IO) { updates.observation(id) }
            // State/update records and the replacement package have all validated durably.
            // This does not reset gate.wasAttempted or an accepted deferred transition.
            recoveryBlocked.remove(id)
            plugin.runtime = old?.runtime
            if (old == null) plugins += plugin else plugins[plugins.indexOf(old)] = plugin
            busy(plugin) {
                when {
                    update || gate.wasAttempted(id) -> plugin.status(uiText(R.string.status_update_installed))
                    skipLoading -> plugin.status(uiText(R.string.status_safe_mode))
                    !state.enabled -> plugin.status(uiText(R.string.status_disabled))
                    else -> load(plugin, installed)
                }
            }
            plugin
        }
    }

    suspend fun setEnabled(id: String, enabled: Boolean) = operation {
        restoreInternal()
        if (enabled) marketRevocations.recover(id, ::disableMarketPlugin)
        setEnabledInternal(id, enabled)
    }

    private suspend fun setEnabledInternal(id: String, enabled: Boolean) {
        val plugin = managed(id)
        busy(plugin) {
            val state = withContext(Dispatchers.IO) {
                requireNoDataOwnership(app.filesDir, id)
                val previous = states.read(id)
                if (previous.pendingDelete) throw PluginPackageException("Uninstall pending; restart required", PluginFailureReason.UNINSTALL_PENDING)
                if (enabled && id in recoveryBlocked) throw PluginPackageException("State unavailable; restart required", PluginFailureReason.STATE_UNAVAILABLE)
                previous.copy(enabled = enabled, resumeAfterRollback = false).also { states.write(id, it) }
            }
            plugin.state(state) // Durable BEFORE callbacks/cancellation, including acknowledgement failure.
            if (enabled && id in crashSuspects) {
                val acknowledged = withContext(Dispatchers.IO) { crashRecovery?.acknowledgeSuspect(id) == true }
                if (!acknowledged) {
                    plugin.status(uiText(R.string.status_quarantine_ack_failed))
                    throw IOException("Cannot acknowledge crash quarantine; restart required")
                }
                crashSuspects.remove(id)
            }
            if (!enabled) {
                runCatching {
                    withContext(Dispatchers.IO) {
                        io.github.bytejuno.thetacore.hook.HookHost.disableById(app, id)
                    }
                }
                close(plugin)
                plugin.status(when {
                    plugin.runtime?.closeFailed == true -> uiText(R.string.status_cleanup_failed)
                    gate.wasAttempted(id) -> uiText(R.string.status_disabled_restart)
                    else -> uiText(R.string.status_disabled)
                })
            } else when {
                skipLoading -> plugin.status(uiText(R.string.status_safe_mode))
                plugin.runtime?.active == true -> Unit
                id in deferred || gate.wasAttempted(id) -> plugin.status(uiText(R.string.status_enabled_next_start))
                else -> {
                    runCatching {
                        val action = io.github.bytejuno.thetacore.hook.HookHost.beginAction()
                        withContext(Dispatchers.IO) {
                            io.github.bytejuno.thetacore.hook.HookHost.enableById(app, id, action)
                        }
                    }
                    val apk = withContext(Dispatchers.IO) {
                        pluginPath(pluginPath(app.filesDir.canonicalFile, "plugins"), "$id/${plugin.manifest.versionCode}/plugin.apk")
                    }
                    load(plugin, InstalledPlugin(apk, plugin.manifest))
                }
            }
        }
    }

    suspend fun uninstall(id: String, clearData: Boolean) = operation {
        restoreInternal()
        val plugin = managed(id)
        busy(plugin) {
            val state = withContext(Dispatchers.IO) {
                requireNoDataOwnership(app.filesDir, id)
                persistPluginUninstall(states, id, clearData)
            }
            plugin.state(state)
            plugin.status(uiText(R.string.status_uninstall_pending))
            runCatching {
                withContext(Dispatchers.IO) {
                    io.github.bytejuno.thetacore.hook.HookHost.removeById(app, id)
                }
            }
            if (clearData) capabilities.clearPlugin(id)
            close(plugin)
            if (!gate.wasAttempted(id)) {
                deletePluginRecovery(id, recoveryBlocked) {
                    withContext(Dispatchers.IO) { deleteStored(id, state.clearData) }
                }
                deferred -= id // Nothing is left to switch to, so a reinstall need not wait.
                plugins.remove(plugin)
            }
        }
    }

    /** Explicit clear-data recovery for packages excluded by signature/trust checks. */
    suspend fun uninstallRejected(id: String) = operation {
        restoreInternal()
        checkId(id)
        if (id !in rejectedIds || plugins.any { it.manifest.id == id } || gate.wasAttempted(id)) {
            throw PluginPackageException("Rejected package cannot be removed in this process")
        }
        deletePluginRecovery(id, recoveryBlocked) {
            withContext(Dispatchers.IO) {
                requireNoDataOwnership(app.filesDir, id)
                // Do not need to parse possibly corrupt old state to authorize deletion.
                states.write(id, PluginState(enabled = false, pendingDelete = true, clearData = true))
                deleteStored(id, clearData = true)
            }
        }
        deferred -= id
        rejectedIds.remove(id)
    }

    /** 观察期内手动回滚。数据要等冷启动才恢复，这里只保存决定并撤销当前实例。 */
    suspend fun rollback(id: String) = operation {
        restoreInternal()
        val plugin = managed(id)
        busy(plugin) {
            requestPluginRollback(
                request = {
                    withContext(Dispatchers.IO) {
                        if (states.read(id).pendingDelete) throw PluginPackageException("Uninstall pending; restart required", PluginFailureReason.UNINSTALL_PENDING)
                        updates.requestRollback(id)
                    }
                },
                refreshRejected = {
                    plugin.canRollback = false
                    plugin.canRollback = canRollback(id)
                },
                accepted = {
                    deferred += id
                    plugin.canRollback = false
                    plugin.updateObservation = null
                    plugin.status(uiText(R.string.status_rollback_scheduled))
                },
                close = { close(plugin) },
            )
        }
    }

    /** Admission is serialized, execution and waiting never hold the manager mutation gate. */
    suspend fun invokeTool(
        id: String, tool: Tool, args: JsonObject,
        unattendedCheck: (suspend () -> Boolean)? = null,
    ): PluginInvocation = operation {
        val plugin = managed(id)
        val runtime = plugin.runtime ?: throw PluginPackageException("Plugin is not running", PluginFailureReason.TOOL_INACTIVE)
        if (!runtime.active || runtime.context.faults.hasFault() || plugin.tools.none { it === tool }) {
            throw PluginPackageException("Tool registration is no longer active", PluginFailureReason.TOOL_INACTIVE)
        }
        if (unattendedCheck != null) check(plugin.enabled && !needsRestart(plugin) && !isSafeMode)
        runtime.context.startTool(tool, args, unattendedCheck)
    }

    private fun deleteStored(id: String, clearData: Boolean) {
        store.delete(id, clearData)
        updates.forget(id)
        states.remove(id)
    }

    private suspend fun canRollback(id: String): Boolean =
        withContext(Dispatchers.IO) { updates.canRollback(id) }

    private fun managed(id: String): ManagedPlugin {
        checkId(id)
        return plugins.firstOrNull { it.manifest.id == id } ?: throw PluginPackageException("Plugin is not installed")
    }

    private suspend fun busy(plugin: ManagedPlugin, action: suspend () -> Unit) {
        plugin.busy(true)
        try { action() } finally { plugin.busy(false) }
    }

    private suspend fun load(plugin: ManagedPlugin, installed: InstalledPlugin) {
        val manifest = installed.manifest
        if (skipLoading || manifest.id in crashSuspects || gate.wasAttempted(manifest.id)) return
        var phase = "prepare storage"
        try {
            withContext(Dispatchers.IO) {
                requireNoDataOwnership(app.filesDir, manifest.id)
                if (!isSupportedPluginApiLevel(manifest.apiLevel)) throw PluginPackageException("Unsupported API level", PluginFailureReason.UNSUPPORTED_API)
                val data = pluginPath(pluginPath(app.filesDir.canonicalFile, "plugin-data"), manifest.id)
                Files.createDirectories(data.toPath())
                states.write(manifest.id, states.read(manifest.id).copy(initializing = true))
            }
            gate.begin(manifest.id)
            phase = "create settings owner"
            val dataDir = withContext(Dispatchers.IO) {
                // Android's trusted filesDir may start at /data/user/0 -> /data/data.
                // Resolve only that platform root; still reject links in plugin-owned descendants.
                pluginPath(pluginPath(app.filesDir.canonicalFile, "plugin-data"), manifest.id)
            }
            val settings = withContext(Dispatchers.IO) { PluginSettingsStorage.android(manifest.id, dataDir) }
            val context = HostPluginContext(
                manifest.id, app, dataDir, host, executionBudget, settings,
                version = manifest.versionCode.toString(),
                toolBridge = pluginToolBridge,
                subagentBridge = subagentBridge,
                blobs = blobStore,
                modelsBridge = delegatingModelBridge,
                terminalBridge = delegatingTerminalBridge,
                workspaceBridge = delegatingWorkspaceBridge,
                screenBridge = delegatingScreenBridge,
                browserBridge = delegatingBrowserBridge,
                sessions = delegatingSessionBridge,
                onExtensionsUpdated = { modelProviders.refreshAsync() },
                openEntrySession = chatEntrySessionFactory(app),
                outputRouter = outputSurfaces,
                keepAlive = keepAliveRegistry.bridgeFor(manifest.id),
                hooksBridge = io.github.bytejuno.thetacore.hook.HookHost.hookStatusBridge(app),
            ) { faultContext ->
                // Enqueue only: load/restore already holds operations. Never wait here.
                postPluginOperation(host, Dispatchers.Main, operations, ::logHostFailure) {
                    val current = plugins.firstOrNull { it.manifest.id == manifest.id }
                    val runtime = current?.runtime
                    if (current != null && runtime != null && runtime.context === faultContext) handleFault(current, runtime)
                }
            }
            val runtime = PluginRuntime(context, manifest.versionCode)
            plugin.runtime = runtime
            plugin.status(uiText(R.string.status_initializing))
            phase = "verify and enable callback"
            val worker = PluginWorker("theta-enable-${manifest.id}") {
                // Covers first install, restore and re-enable, immediately before dex loading.
                store.verifyForLoad(installed)
                val loader = createPluginClassLoader(installed.apk, app.classLoader)
                runtime.loader = loader
                val entry = loader.loadClass(manifest.entry).getDeclaredConstructor().newInstance() as ThetaPlugin
                runtime.entry = entry
                entry.onEnable(runtime.context)
            }
            runtime.initialization = worker
            val result = worker.await(ENABLE_TIMEOUT_MS, context.faults)
            if (result == null) throw PluginPackageException("Initialization timed out; restart required")
            result.getOrThrow()
            phase = "persist successful start"
            val published = context.faults.completeStart(
                persist = {
                    withContext(Dispatchers.IO) {
                        updates.started(manifest.id, manifest.versionCode)
                        states.write(manifest.id, states.read(manifest.id).copy(initializing = false))
                    }
                },
                publish = {
                    runtime.active = true
                    context.activateExtensions()
                    plugin.status(uiText(R.string.status_running))
                },
            )
            if (!published) handleFault(plugin, runtime)
            else {
                pluginToolBridge.awaitInitialPass(manifest.id)
                try {
                    plugin.updateObservation = withContext(Dispatchers.IO) { updates.observation(manifest.id) }
                } catch (error: Exception) {
                    reportPluginFailure(failures::add, "${manifest.id}: observation notice unavailable", error)
                }
            }
        } catch (error: Throwable) {
            val runtime = plugin.runtime
            if (runtime?.context?.faults?.hasFault() == true) {
                handleFault(plugin, runtime)
                return
            }
            reportPluginFailure(failures::add, "${manifest.name}: initialization failed ($phase)", error)
            close(plugin)
            // 写不进去也没关系：initializing 标记还在，下次启动同样会回滚。
            val rollback = try {
                withContext(Dispatchers.IO) { updates.failed(manifest.id, manifest.versionCode) }
            } catch (_: IOException) {
                false
            }
            if (rollback) plugin.canRollback = false
            plugin.status(if (rollback) uiText(R.string.status_update_failed) else uiText(R.string.status_initialization_failed))
            // Keep the marker after timeout/failure: next start disables conservatively.
        }
    }

    private suspend fun handleFault(plugin: ManagedPlugin, runtime: PluginRuntime) {
        val fault = runtime.context.faults.takeFault(plugin.runtime?.context?.faults) ?: return
        // A user operation closed this instance first. Its durable decision and status stand.
        if (runtime.closing != null) {
            reportPluginFailure(failures::add, "${plugin.manifest.name}: managed scope failed", fault.error)
            return
        }
        runtime.active = false
        // Durable intent BEFORE scope cancellation and plugin callbacks. Persistence
        // failure still closes the runtime; it must never fall through to Running.
        val persisted = finishPluginFault(
            persist = {
                try {
                    withContext(Dispatchers.IO) {
                        persistPluginFault(states, updates, plugin.manifest.id, runtime.version, fault.duringInitialization)
                    }
                } catch (error: Throwable) {
                    PluginFaultPersistence(PluginState(enabled = false), false, listOf(error))
                }
            },
            report = { result ->
                plugin.state(result.state)
                reportPluginFailure(failures::add, "${plugin.manifest.name}: managed scope failed", fault.error)
                result.errors.forEach {
                    reportPluginFailure(failures::add, "${plugin.manifest.name}: fault persistence failed", it)
                }
            },
            close = { close(plugin) },
        )
        plugin.canRollback = try { canRollback(plugin.manifest.id) } catch (error: Throwable) {
            reportPluginFailure(failures::add, "${plugin.manifest.name}: update state unavailable", error)
            false
        }
        plugin.status(when {
            persisted.errors.isNotEmpty() -> uiText(R.string.status_scope_persistence_failed)
            persisted.rollback -> uiText(R.string.status_update_failed)
            runtime.closeFailed -> uiText(R.string.status_scope_cleanup_failed)
            else -> uiText(R.string.status_scope_failed)
        })
    }

    private suspend fun close(plugin: ManagedPlugin) {
        keepAliveRegistry.revokeAllForPlugin(plugin.manifest.id)
        val runtime = plugin.runtime ?: return
        runtime.active = false
        if (runtime.closing != null) return
        val actions = runtime.context.beginClose() // Admission closes BEFORE cancellation.
        val worker = pluginCleanupWorker(
            "theta-close-${plugin.manifest.id}",
            cancel = {
                try { runtime.context.scope.cancel() } finally { runtime.initialization?.cancel() }
            },
            onDisable = {
                // Do not race onDisable with onEnable; a late enable sees a closed registry.
                runtime.initialization?.join()
                runtime.context.outputBinding.disableAfterCleanup {
                    runtime.context.drainSettings()
                    runtime.entry?.onDisable()
                }
            },
            actions = actions,
        )
        runtime.closing = worker
        val result = worker.awaitPluginClose(CLOSE_TIMEOUT_MS, runtime.context.outputBinding)
        val errors = result?.getOrNull()
        runtime.closeFailed = result == null || result.isFailure || !errors.isNullOrEmpty()
        if (runtime.closeFailed) {
            failures += "${plugin.manifest.name}: cleanup failed or timed out; restart required"
            errors.orEmpty().forEach { reportPluginFailure(failures::add, "${plugin.manifest.name}: cleanup", it) }
        }
    }
}

/** Logging must itself be nonthrowing, including JVM tests with Android stubs. */
private fun logHostFailure(error: Throwable) {
    try { Log.e("ThetaPlugins", "Host plugin task failed: ${pluginFailureIdentity(error)}") } catch (_: Throwable) { }
}

internal class HostPluginContext(
    override val pluginId: String,
    override val appContext: Context,
    override val dataDir: File,
    private val host: CoroutineScope,
    private val executionBudget: PluginExecutionBudget,
    private val settings: PluginSettingsStorage,
    private val version: String = "1",
    private val toolBridge: PluginToolBridge? = null,
    private val subagentBridge: PluginSubagentBridge? = null,
    override val blobs: BlobStore = HostBlobStore({ error("Shared host storage unavailable") }),
    private val modelsBridge: io.github.bytejuno.thetacore.sdk.ModelBridge? = null,
    private val terminalBridge: io.github.bytejuno.thetacore.sdk.TerminalBridge? = null,
    private val workspaceBridge: io.github.bytejuno.thetacore.sdk.WorkspaceBridge? = null,
    private val screenBridge: io.github.bytejuno.thetacore.sdk.ScreenBridge? = null,
    private val browserBridge: io.github.bytejuno.thetacore.sdk.BrowserBridge? = null,
    override val sessions: SessionBridge = object : SessionBridge {
        override suspend fun createSession(title: String?): String = throw UnsupportedOperationException("SessionBridge unavailable")
        override suspend fun listSessions(limit: Int) = throw UnsupportedOperationException("SessionBridge unavailable")
        override suspend fun sendMessage(sessionId: String, text: String, blobs: List<BlobRef>) = throw UnsupportedOperationException("SessionBridge unavailable")
        override suspend fun runSubagent(request: io.github.bytejuno.thetacore.sdk.SubagentTaskRequest) = throw UnsupportedOperationException("SessionBridge unavailable")
        override suspend fun runSubagents(requests: List<io.github.bytejuno.thetacore.sdk.SubagentTaskRequest>) = throw UnsupportedOperationException("SessionBridge unavailable")
    },
    private val onExtensionsUpdated: () -> Unit = {},
    private val openEntrySession: suspend (io.github.bytejuno.thetacore.sdk.EntryRequest, () -> Boolean) -> io.github.bytejuno.thetacore.sdk.EntrySession = { _, _ -> throw io.github.bytejuno.thetacore.sdk.EntryUnavailableException() },
    outputRouter: PluginOutputSurfaces? = null,
    override val keepAlive: io.github.bytejuno.thetacore.sdk.KeepAliveBridge =
        io.github.bytejuno.thetacore.sdk.UnsupportedKeepAliveBridge,
    private val hooksBridge: io.github.bytejuno.thetacore.sdk.HookStatusBridge =
        io.github.bytejuno.thetacore.sdk.UnsupportedHookStatusBridge,
    onFault: (HostPluginContext) -> Unit,
) : PluginContext {
    private val toolFailures = PluginToolFailureWindow()
    init {
        toolBridge?.attachPlugin(pluginId, version, this, toolFailures)
        subagentBridge?.attachPlugin(pluginId, version, this)
    }
    override val hostApiLevel = THETA_API_LEVEL
    override val models: io.github.bytejuno.thetacore.sdk.ModelBridge get() = modelsBridge ?: super.models
    override val terminal: io.github.bytejuno.thetacore.sdk.TerminalBridge get() = terminalBridge ?: super.terminal
    override val workspace: io.github.bytejuno.thetacore.sdk.WorkspaceBridge get() = workspaceBridge ?: super.workspace
    override val screen: io.github.bytejuno.thetacore.sdk.ScreenBridge get() = screenBridge ?: super.screen
    override val browser: io.github.bytejuno.thetacore.sdk.BrowserBridge get() = browserBridge ?: super.browser
    override val hooks: io.github.bytejuno.thetacore.sdk.HookStatusBridge get() = hooksBridge
    override val prefs: PluginPrefs get() = settings.prefs
    override val secrets: PluginSecrets get() = settings.secrets
    @Volatile private var extensionsActive = false
    @Volatile private var registeredModelProviders = emptyList<io.github.bytejuno.thetacore.provider.BoundModelProvider>()
    @Volatile private var registeredAgentHooks = emptyList<BoundAgentHook>()
    internal val activeAgentHooks get() = if (extensionsActive) registeredAgentHooks else emptyList()
    internal val activeModelProviders get() = if (extensionsActive) registeredModelProviders else emptyList()
    private val entryAttempts = IdentityHashMap<EntryAdapter, PluginEntryRuntime>()
    private val calls = IdentityHashMap<PluginInvocation, Tool>()
    private val countedCalls = java.util.Collections.newSetFromMap(IdentityHashMap<PluginInvocation, Boolean>())
    var entryCapacityExceeded by mutableStateOf(false)
        private set
    var entryRuntimes by mutableStateOf<List<PluginEntryRuntime>>(emptyList())
        private set
    // Extension identity, not plugin-defined equals(), determines registration ownership.
    var extensions by pluginExtensionState()
        private set
    var registeredTools by mutableStateOf<List<Pair<String, Tool>>>(emptyList())
        private set
    var registeredAgentHookPairs by mutableStateOf<List<Pair<String, AgentHook>>>(emptyList())
        private set
    var registeredSlashCommandPairs by mutableStateOf<List<Pair<String, SlashCommand>>>(emptyList())
        private set
    var registeredChatSurfacePairs by mutableStateOf<List<Pair<String, ChatSurface>>>(emptyList())
        private set
    @Volatile private var latestRegisteredTools: List<Pair<String, Tool>> = emptyList()
    @Volatile private var latestRegisteredAgentHookPairs: List<Pair<String, AgentHook>> = emptyList()
    @Volatile private var latestRegisteredSlashCommandPairs: List<Pair<String, SlashCommand>> = emptyList()
    @Volatile private var latestRegisteredChatSurfacePairs: List<Pair<String, ChatSurface>> = emptyList()

    private val publication: PluginPublication<Extension> = PluginPublication<Extension> {
        // Always enqueue, even on Main: never acquire the registry lock in reverse
        // order from the fault boundary. Read latest when dispatched, not captured data.
        try {
            host.launch(Dispatchers.Main) {
                extensions = publicationSnapshot()
                registeredTools = latestRegisteredTools
                registeredAgentHookPairs = latestRegisteredAgentHookPairs
                registeredSlashCommandPairs = latestRegisteredSlashCommandPairs
                registeredChatSurfacePairs = latestRegisteredChatSurfacePairs
                synchronizeExtensions()
            }
        } catch (error: Throwable) { logHostFailure(error) }
    }
    private fun publicationSnapshot(): List<Extension> = publication.current()
    val outputBinding = outputRouter?.binding(pluginId) { error -> faults.report(error) }
    private val registrations = PluginRegistrations.tracked<Extension>(publication::update) { entries, closed ->
        registeredAgentHooks = if (closed) emptyList() else entries.mapNotNull { entry ->
            (entry.value as? AgentHook)?.let { BoundAgentHook(pluginId, it, entry.id) }
        }
        registeredModelProviders = if (closed) emptyList() else entries.mapNotNull { entry ->
            (entry.value as? SdkModelProvider)?.let {
                io.github.bytejuno.thetacore.provider.BoundModelProvider(pluginId, it, this, entry.registrationId, entry.id)
            }
        }
        if (extensionsActive) onExtensionsUpdated()
        latestRegisteredTools = if (closed) emptyList() else entries.mapNotNull { entry ->
            (entry.value as? Tool)?.let { tool -> entry.id to tool }
        }
        latestRegisteredAgentHookPairs = if (closed) emptyList() else entries.mapNotNull { entry ->
            (entry.value as? AgentHook)?.let { hook -> entry.id to hook }
        }
        latestRegisteredSlashCommandPairs = if (closed) emptyList() else entries.mapNotNull { entry ->
            (entry.value as? SlashCommand)?.let { cmd -> entry.id to cmd }
        }
        latestRegisteredChatSurfacePairs = if (closed) emptyList() else entries.mapNotNull { entry ->
            (entry.value as? ChatSurface)?.let { surface -> entry.id to surface }
        }
        outputBinding?.update(entries, closed)
        toolBridge?.onRegistrationsChanged(pluginId, this, entries, closed)
        subagentBridge?.onRegistrationsChanged(pluginId, this, entries, closed)
    }
    private val closeLock = Any()
    private var pendingCleanup: List<() -> Unit>? = null
    val faults: PluginFaultBoundary = PluginFaultBoundary(::closeAdmission, { onFault(this) }, ::logHostFailure)
    override val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default + faults.handler)

    fun activateExtensions() {
        extensionsActive = true
        outputBinding?.activate()
        extensions = publicationSnapshot()
        registeredTools = latestRegisteredTools
        registeredAgentHookPairs = latestRegisteredAgentHookPairs
        registeredSlashCommandPairs = latestRegisteredSlashCommandPairs
        registeredChatSurfacePairs = latestRegisteredChatSurfacePairs
        synchronizeExtensions()
        toolBridge?.activatePlugin(pluginId, this)
        subagentBridge?.activatePlugin(pluginId, this)
        onExtensionsUpdated()
    }

    private fun synchronizeExtensions() {
        val current = publicationSnapshot()
        if (extensionsActive) onExtensionsUpdated()
        entryAttempts.forEach { (adapter, controller) ->
            if (!extensionsActive || current.none { it === adapter }) controller.close()
        }
        calls.forEach { (call, tool) ->
            if (!extensionsActive || current.none { it === tool }) call.cancel()
        }
        if (extensionsActive && !faults.hasFault()) {
            current.filterIsInstance<EntryAdapter>().forEach { adapter ->
                if (!entryAttempts.containsKey(adapter) && entryAttempts.size < 32) {
                    val runtime = PluginEntryRuntime(executionBudget, pluginId, scope, adapter,
                        DeviceInfo(android.os.Build.VERSION.SDK_INT, android.os.Build.MANUFACTURER, android.os.Build.MODEL),
                        openSession = openEntrySession, isRegistered = { !faults.hasFault() && publicationSnapshot().any { it === adapter } })
                    entryAttempts[adapter] = runtime
                    runtime.start()
                }
            }
        }
        entryCapacityExceeded = extensionsActive && current.filterIsInstance<EntryAdapter>().any {
            !entryAttempts.containsKey(it)
        }
        entryRuntimes = entryAttempts.entries.filter { (adapter, _) ->
            extensionsActive && current.any { it === adapter }
        }.map { it.value }
    }

    suspend fun startTool(
        tool: Tool, args: JsonObject, unattendedCheck: (suspend () -> Boolean)? = null,
    ): PluginInvocation {
        if (!extensionsActive || faults.hasFault() || publicationSnapshot().none { it === tool }) {
            throw PluginPackageException("Tool registration is no longer active", PluginFailureReason.TOOL_INACTIVE)
        }
        // Await only already-completed host terminal signals; no plugin work or waiting
        // occurs under the manager operation mutex. Count before the next admission.
        calls.forEach { (call, ownerTool) ->
            if (call.terminal.isCompleted && countedCalls.add(call)) {
                toolFailures.record(ownerTool, call.terminal.await().status)
            }
        }
        val retired = calls.keys.filter { it.actualExited.isCompleted && it in countedCalls }
        retired.forEach { calls.remove(it); countedCalls.remove(it) }
        if (toolFailures.isQuarantined(tool)) {
            throw PluginPackageException("Tool quarantined after repeated failures or failure-tracking capacity exhaustion; restart required", PluginFailureReason.TOOL_QUARANTINED)
        }
        if (calls.size >= 8) throw PluginPackageException("Tool execution capacity unavailable", PluginFailureReason.TOOL_CAPACITY)
        val invocation = PluginInvocation(executionBudget, pluginId, scope, tool, args,
            ToolInvocationRequest(runId = "s1-direct", sessionId = "s1-direct", unattended = unattendedCheck != null),
            totalTimeoutMillis = if (unattendedCheck != null) 15_000L else DEFAULT_TOOL_TOTAL_TIMEOUT_MILLIS,
            beforeExecution = unattendedCheck ?: { true })
        calls[invocation] = tool
        invocation.start()
        host.launch(Dispatchers.Main.immediate) {
            val outcome = invocation.terminal.await()
            if (calls.containsKey(invocation) && countedCalls.add(invocation)) {
                toolFailures.record(tool, outcome.status)
            }
        }
        return invocation
    }

    fun drainSettings() { settings.close() }

    override fun register(extension: Extension): Registration {
        val revoke = registrations.register(extension.id, extension)
        return Registration { revoke() }
    }

    override fun onCleanup(action: () -> Unit): Registration {
        val revoke = registrations.onCleanup(action)
        return Registration { revoke() }
    }

    // Memory only. The exception handler never cancels jobs or invokes cleanup.
    private fun closeAdmission() {
        settings.closeAdmission()
        synchronized(closeLock) {
            registrations.beginClose()?.let { pendingCleanup = it }
        }
    }

    fun beginClose(): List<() -> Unit> {
        faults.close()
        closeAdmission()
        toolBridge?.deactivatePlugin(pluginId, this)
        subagentBridge?.deactivatePlugin(pluginId, this)
        extensionsActive = false
        synchronizeExtensions()
        extensions = emptyList() // Caller is the serialized Main host operation.
        onExtensionsUpdated()
        return synchronized(closeLock) {
            pendingCleanup.orEmpty().also { pendingCleanup = null }
        }
    }
}
