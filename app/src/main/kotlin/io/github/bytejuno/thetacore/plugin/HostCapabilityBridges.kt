package io.github.bytejuno.thetacore.plugin

import android.content.Context
import io.github.bytejuno.thetacore.ThetaApplication
import io.github.bytejuno.thetacore.agent.protocol.MediaContentReader
import io.github.bytejuno.thetacore.agent.protocol.ModelEvent as ProtoModelEvent
import io.github.bytejuno.thetacore.agent.protocol.chatRequest as protoChatRequest
import io.github.bytejuno.thetacore.agent.protocol.modelTool as protoModelTool
import io.github.bytejuno.thetacore.agent.protocol.namedTool as protoNamedTool
import io.github.bytejuno.thetacore.agent.protocol.ToolChoice as ProtoToolChoice
import io.github.bytejuno.thetacore.agent.provider.openai.OpenAiRunSnapshot
import io.github.bytejuno.thetacore.agent.run.ModelTarget
import io.github.bytejuno.thetacore.browser.BrowserRuntime
import io.github.bytejuno.thetacore.provider.OpenAiSettingsStore
import io.github.bytejuno.thetacore.provider.PluginModelProviderRegistry
import io.github.bytejuno.thetacore.root.RootRuntime
import io.github.bytejuno.thetacore.screen.ScreenRuntime
import io.github.bytejuno.thetacore.screen.ThetaAccessibilityService
import io.github.bytejuno.thetacore.screen.virtualdisplay.ShizukuAccess
import io.github.bytejuno.thetacore.screen.virtualdisplay.VirtualDisplayRuntime
import io.github.bytejuno.thetacore.sdk.BrowserBridge
import io.github.bytejuno.thetacore.sdk.ConfiguredModelSummary
import io.github.bytejuno.thetacore.sdk.ModelBridge
import io.github.bytejuno.thetacore.sdk.ModelBridgeToolCall
import io.github.bytejuno.thetacore.sdk.ModelCompletionResult
import io.github.bytejuno.thetacore.sdk.ScreenBridge
import io.github.bytejuno.thetacore.sdk.ScreenCapabilityStatus
import io.github.bytejuno.thetacore.sdk.ScreenVirtualDisplayInfo
import io.github.bytejuno.thetacore.sdk.TerminalBridge
import io.github.bytejuno.thetacore.sdk.Tool
import io.github.bytejuno.thetacore.sdk.ToolEnv
import io.github.bytejuno.thetacore.sdk.ToolResult
import io.github.bytejuno.thetacore.sdk.ToolRisk
import io.github.bytejuno.thetacore.sdk.WorkspaceBridge
import io.github.bytejuno.thetacore.sdk.WorkspaceEditResult
import io.github.bytejuno.thetacore.sdk.WorkspaceGlobResult
import io.github.bytejuno.thetacore.sdk.WorkspaceGrepResult
import io.github.bytejuno.thetacore.sdk.WorkspaceListResult
import io.github.bytejuno.thetacore.sdk.WorkspaceReadResult
import io.github.bytejuno.thetacore.sdk.WorkspaceWriteResult
import io.github.bytejuno.thetacore.sdk.configuredModelSummary
import io.github.bytejuno.thetacore.sdk.modelBridgeToolCall
import io.github.bytejuno.thetacore.sdk.modelCompletionResult
import io.github.bytejuno.thetacore.sdk.protocol.ChatRequest as SdkChatRequest
import io.github.bytejuno.thetacore.sdk.protocol.FinishReason as SdkFinishReason
import io.github.bytejuno.thetacore.sdk.protocol.MediaKind as SdkMediaKind
import io.github.bytejuno.thetacore.sdk.protocol.ModelError as SdkModelError
import io.github.bytejuno.thetacore.sdk.protocol.ModelErrorCode as SdkModelErrorCode
import io.github.bytejuno.thetacore.sdk.protocol.ModelEvent as SdkModelEvent
import io.github.bytejuno.thetacore.sdk.protocol.ModelEvents as SdkModelEvents
import io.github.bytejuno.thetacore.sdk.protocol.TokenUsage as SdkTokenUsage
import io.github.bytejuno.thetacore.sdk.protocol.ToolChoice as SdkToolChoice
import io.github.bytejuno.thetacore.sdk.protocol.modelError as sdkModelError
import io.github.bytejuno.thetacore.sdk.protocol.tokenUsage as sdkTokenUsage
import io.github.bytejuno.thetacore.sdk.screenCapabilityStatus
import io.github.bytejuno.thetacore.sdk.screenVirtualDisplayInfo
import io.github.bytejuno.thetacore.terminal.TerminalRuntime
import io.github.bytejuno.thetacore.workspace.WorkspaceManager
import java.io.File
import java.util.UUID
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/**
 * Host implementation of SDK API Level 2 [ModelBridge].
 * Allows any plugin or host subsystem to list configured/plugin models and invoke
 * streaming or non-streaming inference through the host's unified provider stack.
 */
internal class HostModelBridge(
    private val catalogProvider: () -> List<ConfiguredModelSummary>,
    private val resolveSnapshot: (providerId: String?, modelId: String?) -> OpenAiRunSnapshot,
    private val targetForSnapshot: (OpenAiRunSnapshot, MediaContentReader) -> ModelTarget,
    private val mediaReaderProvider: suspend () -> MediaContentReader = { MediaContentReader { null } },
) : ModelBridge {

    override suspend fun listModels(): List<ConfiguredModelSummary> = withContext(Dispatchers.IO) {
        catalogProvider()
    }

    override suspend fun activeModel(): ConfiguredModelSummary? = withContext(Dispatchers.IO) {
        catalogProvider().firstOrNull { it.isActive }
    }

    override fun stream(
        request: SdkChatRequest,
        providerId: String?,
        modelId: String?,
    ): Flow<SdkModelEvent> = flow {
        val snapshot = withContext(Dispatchers.IO) { resolveSnapshot(providerId, modelId) }
        val reader = mediaReaderProvider()
        val target = targetForSnapshot(snapshot, reader)
        val effectiveModel = modelId?.takeIf { it.isNotBlank() }
            ?: request.model.takeIf { it.isNotBlank() && it != "active" }
            ?: snapshot.settings.model
        val protoRequest = toProtoChatRequest(request, effectiveModel)
        target.provider.chat(protoRequest, target.credentials).collect { protoEvent ->
            toSdkModelEvent(protoEvent)?.let { emit(it) }
        }
    }

    override suspend fun complete(
        request: SdkChatRequest,
        providerId: String?,
        modelId: String?,
    ): ModelCompletionResult {
        val snapshot = withContext(Dispatchers.IO) { resolveSnapshot(providerId, modelId) }
        val effectiveProviderId = providerId?.takeIf { it.isNotBlank() }
            ?: activeModel()?.providerId
            ?: snapshot.protocol
        val effectiveModelId = modelId?.takeIf { it.isNotBlank() }
            ?: request.model.takeIf { it.isNotBlank() && it != "active" }
            ?: snapshot.settings.model

        val textBuf = StringBuilder()
        val reasoningBuf = StringBuilder()
        val pendingCalls = linkedMapOf<Int, MutableToolCallBuilder>()
        var usage: SdkTokenUsage? = null
        var finishReason: SdkFinishReason? = null
        var error: SdkModelError? = null

        stream(request, providerId = providerId, modelId = modelId).collect { event ->
            when (event) {
                is SdkModelEvent.TextDelta -> textBuf.append(event.text)
                is SdkModelEvent.ReasoningDelta -> reasoningBuf.append(event.text)
                is SdkModelEvent.ToolCallStart -> {
                    pendingCalls[event.index] = MutableToolCallBuilder(
                        callId = event.wireId?.takeIf { it.isNotBlank() } ?: UUID.randomUUID().toString(),
                        name = event.name,
                    )
                }
                is SdkModelEvent.ToolCallDelta -> {
                    pendingCalls[event.index]?.args?.append(event.argsFragment)
                }
                is SdkModelEvent.Usage -> usage = event.usage
                is SdkModelEvent.Finished -> finishReason = event.reason
                is SdkModelEvent.Failed -> error = event.error
                else -> Unit
            }
        }

        val toolCalls: List<ModelBridgeToolCall> = pendingCalls.values.map { call ->
            modelBridgeToolCall(call.callId, call.name, call.args.toString())
        }
        return modelCompletionResult(
            providerId = effectiveProviderId,
            modelId = effectiveModelId,
            text = textBuf.toString(),
            reasoning = reasoningBuf.toString(),
            toolCalls = toolCalls,
            usage = usage,
            finishReason = finishReason,
            error = error,
        )
    }

    private class MutableToolCallBuilder(
        val callId: String,
        val name: String,
        val args: StringBuilder = StringBuilder(),
    )

    companion object {
        internal fun toProtoChatRequest(
            request: SdkChatRequest,
            effectiveModel: String,
        ): io.github.bytejuno.thetacore.agent.protocol.ChatRequest = protoChatRequest(effectiveModel) {
            requestId = request.requestId
            system = request.system
            messages = request.messages.map { SdkProtocolBridge.toProtoMessage(it) }
            tools = request.tools.map { protoModelTool(it.name, it.description, it.inputSchema) }
            toolChoice = when (val c = request.toolChoice) {
                SdkToolChoice.Auto -> ProtoToolChoice.Auto
                SdkToolChoice.None -> ProtoToolChoice.None
                SdkToolChoice.Required -> ProtoToolChoice.Required
                is SdkToolChoice.Named -> protoNamedTool(c.name)
            }
            parallelToolCalls = request.parallelToolCalls
            reasoningLevel = request.reasoningLevel
            maxOutputTokens = request.maxOutputTokens
            temperature = request.temperature
            topP = request.topP
            stopSequences = request.stopSequences
            responseSchema = request.responseSchema
            extraBody = request.extraBody
        }

        internal fun toSdkModelEvent(event: ProtoModelEvent): SdkModelEvent? = when (event) {
            is ProtoModelEvent.Started -> SdkModelEvents.started(event.responseId, event.model)
            is ProtoModelEvent.TextDelta -> SdkModelEvents.textDelta(event.index, event.text)
            is ProtoModelEvent.ReasoningDelta -> SdkModelEvents.reasoningDelta(event.index, event.text)
            is ProtoModelEvent.ToolCallStart -> SdkModelEvents.toolCallStart(event.index, event.wireId, event.name)
            is ProtoModelEvent.ToolCallDelta -> SdkModelEvents.toolCallDelta(event.index, event.argsFragment)
            is ProtoModelEvent.MediaPart -> SdkModelEvents.mediaPart(
                event.index,
                SdkMediaKind.valueOf(event.kind.name),
                SdkProtocolBridge.toSdkBlob(event.blob),
            )
            is ProtoModelEvent.OpaquePart -> SdkModelEvents.opaquePart(event.index)
            is ProtoModelEvent.PartEnd -> SdkModelEvents.partEnd(
                event.index,
                SdkProtocolBridge.toSdkReplay(event.replay),
                event.complete,
            )
            is ProtoModelEvent.Usage -> SdkModelEvents.usage(
                sdkTokenUsage(
                    inputTokens = event.usage.inputTokens,
                    cacheReadTokens = event.usage.cacheReadTokens,
                    cacheWriteTokens = event.usage.cacheWriteTokens,
                    outputTokens = event.usage.outputTokens,
                    reasoningTokens = event.usage.reasoningTokens,
                ),
            )
            is ProtoModelEvent.KeepAlive -> SdkModelEvents.keepAlive()
            is ProtoModelEvent.Finished -> SdkModelEvents.finished(
                SdkFinishReason.valueOf(event.reason.name),
                event.rawReason,
            )
            is ProtoModelEvent.Failed -> SdkModelEvents.failed(
                sdkModelError(
                    code = SdkModelErrorCode.valueOf(event.error.code.name),
                    message = event.error.message,
                    httpStatus = event.error.httpStatus,
                    retryAfterMs = event.error.retryAfterMs,
                    param = event.error.param,
                ),
            )
        }

        fun create(app: ThetaApplication): HostModelBridge {
            val providerSettings: OpenAiSettingsStore = app.providerSettings
            val pluginProviders: PluginModelProviderRegistry = app.plugins.modelProviders
            return HostModelBridge(
                catalogProvider = {
                    val catalog = pluginProviders.mergeCatalog(providerSettings.readProviderCatalog())
                    val activeRef = catalog.bindings.activeChatModelRef
                    catalog.providers.flatMap { provider ->
                        provider.models.map { model ->
                            configuredModelSummary(
                                providerId = provider.connection.providerId,
                                providerName = provider.connection.displayName,
                                modelId = model.modelId,
                                displayName = model.label,
                                isActive = activeRef?.providerId == provider.connection.providerId &&
                                    activeRef.modelId == model.modelId,
                            )
                        }
                    }
                },
                resolveSnapshot = { pId, mId ->
                    resolveModelSnapshot(pId, mId, pluginProviders, providerSettings)
                },
                targetForSnapshot = { snapshot, reader ->
                    io.github.bytejuno.thetacore.chat.sharedTargetWithMediaFactory(app.modelTransport)(snapshot, reader)
                },
                mediaReaderProvider = {
                    val service = app.hostTools()
                    MediaContentReader { blob ->
                        sharedBlobBytes(service, blob.id)
                    }
                },
            )
        }
    }
}

/** Host implementation of SDK API Level 2 [WorkspaceBridge]. */
internal class HostWorkspaceBridge(
    private val manager: WorkspaceManager,
) : WorkspaceBridge {
    override val rootDir: File get() = manager.rootDir
    override fun resolve(path: String): File = manager.operations.resolve(path)
    override suspend fun readFile(path: String, offsetLine: Int, limitLines: Int): WorkspaceReadResult =
        withContext(Dispatchers.IO) { manager.operations.readFile(path, offsetLine, limitLines) }

    override suspend fun writeFile(path: String, content: String, append: Boolean, createDirs: Boolean): WorkspaceWriteResult =
        withContext(Dispatchers.IO) { manager.operations.writeFile(path, content, append, createDirs) }

    override suspend fun editFile(path: String, oldText: String, newText: String, replaceAll: Boolean): WorkspaceEditResult =
        withContext(Dispatchers.IO) { manager.operations.editFile(path, oldText, newText, replaceAll) }

    override suspend fun listDir(path: String?, recursive: Boolean, maxEntries: Int): WorkspaceListResult =
        withContext(Dispatchers.IO) { manager.operations.listDir(path, recursive, maxEntries) }

    override suspend fun glob(pattern: String, rootPath: String?, maxResults: Int): WorkspaceGlobResult =
        withContext(Dispatchers.IO) { manager.operations.glob(pattern, rootPath, maxResults) }

    override suspend fun grep(
        pattern: String,
        path: String?,
        isRegex: Boolean,
        ignoreCase: Boolean,
        glob: String?,
        maxMatches: Int,
    ): WorkspaceGrepResult = withContext(Dispatchers.IO) {
        manager.operations.grep(pattern, path, isRegex, ignoreCase, glob, maxMatches)
    }
}

/**
 * Host implementation of SDK API Level 2 [ScreenBridge].
 * Exposes screen observation, capture, UI tree, touch/app actions, and background virtual display controls.
 */
internal class HostScreenBridge(
    private val statusProvider: () -> ScreenCapabilityStatus,
    private val virtualDisplayInfoProvider: () -> ScreenVirtualDisplayInfo,
    private val setVirtualPreferred: suspend (Boolean) -> Unit,
    private val stopVirtual: suspend () -> Unit,
    private val toolsProvider: () -> Map<String, Tool>,
) : ScreenBridge {

    private val directToolEnv = ToolEnv(
        runId = "screen-bridge",
        sessionId = "screen-bridge",
        callId = "screen-bridge",
        unattended = false,
        onProgress = { _, _ -> },
        onApproval = { _, _ -> true },
    )

    override suspend fun status(): ScreenCapabilityStatus = statusProvider()

    override suspend fun observe(
        includeTree: Boolean,
        includeScreenshot: Boolean,
        annotate: Boolean,
        maxNodes: Int,
    ): ToolResult = executeAction(
        "screen_observe",
        buildJsonObject {
            put("includeTree", includeTree)
            put("includeScreenshot", includeScreenshot)
            put("annotate", annotate)
            put("maxNodes", maxNodes)
        },
    )

    override suspend fun capture(): ToolResult = executeAction("screen_capture")

    override suspend fun uiTree(maxNodes: Int): ToolResult = executeAction(
        "screen_ui_tree",
        buildJsonObject { put("maxNodes", maxNodes) },
    )

    override suspend fun executeAction(actionName: String, args: JsonObject): ToolResult {
        val clean = actionName.trim().removePrefix("host/")
        val tool = toolsProvider()[clean]
            ?: return ToolResult("Unknown screen action: $actionName", isError = true)
        return tool.call(args, directToolEnv)
    }

    override suspend fun virtualDisplayStatus(): ScreenVirtualDisplayInfo = virtualDisplayInfoProvider()

    override suspend fun setVirtualDisplayPreferred(enabled: Boolean) {
        setVirtualPreferred(enabled)
    }

    override suspend fun stopVirtualDisplay() {
        stopVirtual()
    }

    companion object {
        fun create(context: Context): HostScreenBridge {
            val app = context.applicationContext
            val toolsById by lazy { ScreenRuntime.tools(app).associateBy { it.id } }
            return HostScreenBridge(
                statusProvider = {
                    val vd = VirtualDisplayRuntime.get(app)
                    val vdState = vd.session.state.value
                    screenCapabilityStatus(
                        rootReady = RootRuntime.rootReady,
                        accessibilityReady = ThetaAccessibilityService.readiness.value,
                        shizukuReady = ShizukuAccess.confirmed(),
                        virtualDisplayPreferred = vd.preference.value,
                        virtualDisplayActive = vdState.displayId != null,
                        virtualDisplayId = vdState.displayId,
                    )
                },
                virtualDisplayInfoProvider = {
                    val vdState = VirtualDisplayRuntime.get(app).session.state.value
                    screenVirtualDisplayInfo(
                        active = vdState.displayId != null,
                        displayId = vdState.displayId,
                        activePackageName = vdState.activePackageName,
                        closing = vdState.closing,
                    )
                },
                setVirtualPreferred = { enabled ->
                    VirtualDisplayRuntime.get(app).setPreferred(enabled)
                },
                stopVirtual = {
                    val session = VirtualDisplayRuntime.get(app).session
                    session.requestStop()
                    session.stop()
                },
                toolsProvider = { toolsById },
            )
        }
    }
}

/** Container bundling all 6 SDK host capability bridges wired into [HostPluginContext]. */
internal class HostCapabilityBridges(
    val models: ModelBridge,
    val terminal: TerminalBridge,
    val workspace: WorkspaceBridge,
    val screen: ScreenBridge,
    val browser: BrowserBridge,
) {
    companion object {
        fun create(app: ThetaApplication): HostCapabilityBridges = HostCapabilityBridges(
            models = HostModelBridge.create(app),
            terminal = TerminalRuntime.get(app).executor,
            workspace = HostWorkspaceBridge(WorkspaceManager.get(app)),
            screen = HostScreenBridge.create(app),
            browser = BrowserRuntime.get(app).controller,
        )
    }
}
