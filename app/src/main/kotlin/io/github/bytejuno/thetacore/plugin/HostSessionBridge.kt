package io.github.bytejuno.thetacore.plugin

import io.github.bytejuno.thetacore.agent.ledger.ApprovalPolicy
import io.github.bytejuno.thetacore.agent.ledger.Decision
import io.github.bytejuno.thetacore.agent.protocol.ContentPart as ProtoContentPart
import io.github.bytejuno.thetacore.agent.protocol.MediaContentReader
import io.github.bytejuno.thetacore.agent.protocol.Message
import io.github.bytejuno.thetacore.agent.protocol.MediaKind as ProtoMediaKind
import io.github.bytejuno.thetacore.agent.protocol.Role as ProtoRole
import io.github.bytejuno.thetacore.agent.protocol.mediaPart as protoMediaPart
import io.github.bytejuno.thetacore.agent.protocol.message as protoMessage
import io.github.bytejuno.thetacore.agent.protocol.textPart as protoTextPart
import io.github.bytejuno.thetacore.agent.provider.openai.OpenAiRunSnapshot
import io.github.bytejuno.thetacore.agent.run.AgentRunHooks
import io.github.bytejuno.thetacore.agent.run.AgentRunLoop
import io.github.bytejuno.thetacore.agent.run.LedgerToolExecutor
import io.github.bytejuno.thetacore.agent.run.ModelTarget
import io.github.bytejuno.thetacore.agent.run.RunApprovals
import io.github.bytejuno.thetacore.agent.run.RunIdentity
import io.github.bytejuno.thetacore.agent.run.RunLimits
import io.github.bytejuno.thetacore.agent.run.RunState
import io.github.bytejuno.thetacore.agent.run.SubagentOrchestrator
import io.github.bytejuno.thetacore.agent.run.SubagentRequestSpec
import io.github.bytejuno.thetacore.agent.run.SubagentRunContext
import io.github.bytejuno.thetacore.agent.run.StoredRunJournal
import io.github.bytejuno.thetacore.agent.run.ToolCallAncestry
import io.github.bytejuno.thetacore.agent.run.validateHistory
import io.github.bytejuno.thetacore.provider.ModelRef
import io.github.bytejuno.thetacore.provider.ProviderSettingsException
import io.github.bytejuno.thetacore.sdk.protocol.BlobRef
import io.github.bytejuno.thetacore.sdk.SessionBridge
import io.github.bytejuno.thetacore.sdk.SessionSummary
import io.github.bytejuno.thetacore.sdk.SubagentRunResult
import io.github.bytejuno.thetacore.sdk.SubagentStatus
import io.github.bytejuno.thetacore.sdk.SubagentTaskRequest
import io.github.bytejuno.thetacore.sdk.SubagentTemplate
import io.github.bytejuno.thetacore.sdk.sessionSummary
import io.github.bytejuno.thetacore.sdk.subagentRunResult
import io.github.bytejuno.thetacore.sdk.subagentTask
import io.github.bytejuno.thetacore.subagent.BUILTIN_SUBAGENT_KEY
import io.github.bytejuno.thetacore.subagent.TaskProgress
import io.github.bytejuno.thetacore.usage.UsageLedger
import io.github.bytejuno.thetacore.usage.UsageSource
import io.github.bytejuno.thetacore.usage.recordingUsage
import java.util.UUID
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext

/**
 * Host implementation of SDK API Level 2 [SessionBridge].
 *
 * Bridges plugin/tool requests into real SQLite-backed sessions, shared [HostBlobStore],
 * active [AgentRunHooks], and concurrent [SubagentOrchestrator] execution.
 */
internal class HostSessionBridge(
    private val serviceProvider: suspend () -> HostToolExecutionService,
    private val blobStore: HostBlobStore,
    private val resolveSnapshot: (providerId: String?, modelId: String?) -> OpenAiRunSnapshot,
    private val targetForSnapshot: (OpenAiRunSnapshot, MediaContentReader) -> ModelTarget,
    private val hooksProvider: () -> AgentRunHooks = { AgentRunHooks.NONE },
    private val sendToSession: suspend (String, String, List<BlobRef>) -> SubagentRunResult = { _, _, _ -> error("Chat session owner unavailable") },
    private val templateLookup: (String) -> SubagentTemplate? = { null },
    private val usageLedger: io.github.bytejuno.thetacore.usage.UsageLedger? = null,
) : SessionBridge {

    private val orchestrator = SubagentOrchestrator { prepareSubagentRun(it) }

    override suspend fun createSession(title: String?): String = withContext(Dispatchers.IO) {
        val service = serviceProvider()
        val store = requireNotNull(service.sessionStore) { "Session store unavailable" }
        val sessionId = "sub-${System.currentTimeMillis()}-${UUID.randomUUID()}"
        val history = store.createHistory(sessionId)
        history.close()
        val cleanTitle = title?.trim()?.takeIf { it.isNotEmpty() }
        if (cleanTitle != null) {
            runCatching { store.sessionMetadata.rename(sessionId, cleanTitle) }
        }
        sessionId
    }

    override suspend fun listSessions(limit: Int): List<SessionSummary> = withContext(Dispatchers.IO) {
        val service = serviceProvider()
        val store = requireNotNull(service.sessionStore) { "Session store unavailable" }
        store.sessionPreviews()
            .take(limit.coerceIn(1, 200))
            .map { preview ->
                sessionSummary(
                    sessionId = preview.sessionId,
                    title = preview.title,
                    updatedAtMillis = 0L,
                )
            }
    }

    override suspend fun sendMessage(
        sessionId: String,
        text: String,
        blobs: List<BlobRef>,
    ): SubagentRunResult = sendToSession(sessionId, text, blobs)

    internal class RemoteMessage(val sessionId: String, val send: suspend () -> SubagentRunResult)

    /** Reserve an ID before starting the asynchronous job. Only a locally allocated draft
     * can be used for the first overridden turn. Explicit targets retain SDK semantics. */
    internal suspend fun prepareRemoteMessage(targetId: String?, text: String, systemPrompt: String?,
        providerId: String?, modelId: String?): RemoteMessage {
        val id = targetId ?: requireNotNull(serviceProvider().sessionStore).sessionMetadata.newComposer(quick = true)
        return RemoteMessage(id) {
            if (systemPrompt.isNullOrBlank() && providerId.isNullOrBlank() && modelId.isNullOrBlank()) {
                sendMessage(id, text)
            } else {
                val task = subagentTask(text) {
                    this.systemPrompt = systemPrompt
                    this.providerId = providerId
                    this.modelId = modelId
                    this.parentSessionId = targetId
                }
                if (targetId != null) runSubagent(task)
                else withSubagentCapacity {
                    SubagentOrchestrator { prepareSubagentRun(it, newDraft = id) }.runOne(task.toSpec()).toSdkResult()
                }
            }
        }
    }

    override suspend fun runSubagent(request: SubagentTaskRequest): SubagentRunResult = withSubagentCapacity {
        orchestrator.runOne(request.toSpec()).toSdkResult()
    }

    override suspend fun runSubagents(requests: List<SubagentTaskRequest>): List<SubagentRunResult> = withSubagentCapacity {
        orchestrator.runAll(requests.map { it.toSpec() }).map { it.toSdkResult() }
    }

    /** Only the built-in delegation tool uses this path. Keep the parent run's restrictions,
     * including the absence of personal memory tools in a character chat. Resolve template
     * restrictions before narrowing the tool set so delegation cannot broaden them. */
    internal suspend fun delegationKeys(parentRun: String): Set<String> {
        val parent = requireNotNull(serviceProvider().catalog.frozen(parentRun)) { "Parent run unavailable" }
        require(parent.values.any { it.builtinToolKey == BUILTIN_SUBAGENT_KEY }) { "Delegation unavailable in parent run" }
        return parent.values.mapTo(linkedSetOf()) { it.toolKey } - BUILTIN_SUBAGENT_KEY - INSTALLED_SKILLS
    }

    internal suspend fun completedParentTurns(parentId: String): List<Message> = withContext(Dispatchers.IO) {
        val metadata = requireNotNull(serviceProvider().sessionStore).sessionMetadata
        val context = currentCoroutineContext()
        val transcript = requireNotNull(metadata.readTranscript(parentId, maxRawMessages = 80,
            checkCancelled = { context.ensureActive() })) { "Parent history unavailable" }
        completedChildPrefix(transcript.messages)
    }

    internal suspend fun runBuiltinSubagent(parentRun: String, request: SubagentTaskRequest,
        progress: TaskProgress, resumeSessionId: String?, options: ChildContextOptions,
        prefix: List<Message>, frozenKeys: Set<String>? = null): SubagentRunResult {
        val template = request.resolveTemplate()
        val spec = request.toSpec(template)
        val allowed = (frozenKeys ?: delegationKeys(parentRun)).filterTo(linkedSetOf()) { key ->
            key != BUILTIN_SUBAGENT_KEY && (!options.readonly || isReadOnlyChildKey(key)) &&
                spec.allowedToolKeys?.contains(key) != false &&
                template?.allowedTools?.contains(key) != false
        }
        require(resumeSessionId == null || resumeSessionId.matches(Regex("[A-Za-z0-9._-]{1,96}")))
        require(resumeSessionId == null || spec.parentSessionId?.isNotBlank() == true)
        val child = SubagentOrchestrator {
            prepareSubagentRun(it, progress, resumeSessionId, options.readonly, if (options.fork) prefix else emptyList())
        }
        return child.runOne(spec.copy(allowedToolKeys = allowed)).toSdkResult()
    }

    private fun SubagentTaskRequest.resolveTemplate() = templateId?.let {
        requireNotNull(templateLookup(it)) { "Subagent template unavailable: $it" }
    }

    private fun SubagentTaskRequest.toSpec(template: SubagentTemplate? = resolveTemplate()): SubagentRequestSpec {
        return SubagentRequestSpec(
            prompt = prompt,
            systemPrompt = systemPrompt ?: template?.systemPrompt,
            providerId = providerId ?: template?.preferredProviderId,
            modelId = modelId ?: template?.preferredModelId,
            allowedToolKeys = allowedTools ?: template?.allowedTools,
            reasoningLevel = reasoningLevel ?: template?.reasoningLevel,
            maxSteps = maxSteps ?: template?.maxSteps,
            parentSessionId = parentSessionId,
            inputBlobs = inputBlobs.map(SdkProtocolBridge::toProtoBlob),
        )
    }

    private suspend fun prepareSubagentRun(spec: SubagentRequestSpec, progress: TaskProgress? = null,
        resumeSessionId: String? = null, readonly: Boolean = false, prefix: List<Message> = emptyList(),
        newDraft: String? = null): SubagentRunContext {
        // withContext can discard a successfully prepared return value on prompt cancellation.
        // Keep cleanup owned outside that boundary until the caller has received the context.
        var closePrepared: (() -> Unit)? = null
        try {
            return withContext(Dispatchers.IO) {
                val service = serviceProvider()
                val store = requireNotNull(service.sessionStore) { "Session store unavailable" }
                val snapshot = resolveSnapshot(spec.providerId, spec.modelId)
                val runId = UUID.randomUUID().toString()
                val history = when {
                    newDraft != null -> {
                        check(store.sessionMetadata.isQuickDraft(newDraft) && !store.sessionMetadata.hasSession(newDraft))
                        store.openHistory(newDraft)
                    }
                    resumeSessionId != null -> store.openDelegatedHistory(requireNotNull(spec.parentSessionId), resumeSessionId)
                    progress == null -> store.createHistory("sub-${System.currentTimeMillis()}-${UUID.randomUUID()}")
                    else -> store.createDelegatedHistory(requireNotNull(spec.parentSessionId))
                }
                val sessionId = history.sessionId
                closePrepared = {
                    try { service.finishChatRun(runId) } finally { history.close() }
                }
                progress?.bind(sessionId, runId)
                service.bindModels(runId, snapshot)
                val mediaParts = spec.inputBlobs.map { blob ->
                    protoMediaPart(mediaKindForMime(blob.mimeType), blob)
                }
                val promptWithBlobNotes = buildString {
                    append(spec.prompt)
                    if (spec.inputBlobs.isNotEmpty()) {
                        append("\n\nShared input blobs: ")
                        append(spec.inputBlobs.joinToString(", ") { "${it.id} (${it.mimeType}, ${it.sizeBytes}B)" })
                    }
                }
                val userParts = buildList<ProtoContentPart> {
                    add(protoTextPart(promptWithBlobNotes))
                    mediaParts.forEach { add(it) }
                }
                if (resumeSessionId != null) {
                    val prior = history.runSnapshot().messages
                    require(prior.isNotEmpty()) { "Delegated session has no resumable history" }
                    validateHistory(prior)
                    // Appending the next user turn goes through the same structural validator as every run.
                    // It rejects a history that ended with an unresolved tool call.
                }
                val keys = spec.allowedToolKeys ?: service.catalog.registeredDefinitions().mapTo(linkedSetOf()) { it.toolKey }
                val definitions = service.catalog.freezeSubset(runId,
                    keys - INSTALLED_SKILLS - io.github.bytejuno.thetacore.memory.interactiveMemoryKeys).values.toList()
                if (readonly) check(definitions.all {
                    it.source == io.github.bytejuno.thetacore.agent.ledger.Source.FIRST_PARTY &&
                        it.builtinToolKey == it.toolKey && isReadOnlyChildKey(it.toolKey)
                }) { "Unexpected tool in read-only delegation" }
                check(resumeSessionId == null || prefix.isEmpty())
                history.append(history.revision(), prefix + protoMessage(ProtoRole.USER, *userParts.toTypedArray()))
                progress?.contextApplied(readonly, prefix.size / 2)
                val system = listOfNotNull(snapshot.settings.systemPrompt, spec.systemPrompt)
                    .map { it.trim() }
                    .filter { it.isNotEmpty() }
                    .joinToString("\n\n")
                    .ifEmpty { null }
                val request = SubagentOrchestrator.buildChildRequest(
                    model = snapshot.settings.model,
                    systemPrompt = system,
                    definitions = definitions,
                    reasoningLevel = spec.reasoningLevel,
                    baseRequest = snapshot.request(),
                )
                val reader = combinedMediaReader(service, store, sessionId)
                val baseTarget = targetForSnapshot(snapshot, reader)
                val target = usageLedger?.let {
                    baseTarget.recordingUsage(it, snapshot.settings.providerId, snapshot.settings.model, snapshot.protocol, UsageSource.SUBAGENT, sessionId)
                } ?: baseTarget
                val baseHooks = hooksProvider()
                val hooks = progress?.hooks(baseHooks) ?: baseHooks
                val journal = StoredRunJournal(history)
                val executor = LedgerToolExecutor(
                    ledger = service.ledger,
                    gate = service.catalog.gate,
                    definitions = definitions,
                    bridge = service.runBridge(ancestry = currentCoroutineContext()[ToolCallAncestry] ?: ToolCallAncestry()),
                    approvals = RunApprovals { Decision.ALLOW_ONCE },
                    hooks = hooks,
                    waitForResources = true,
                )
                SubagentRunContext(
                    sessionId = sessionId,
                    runId = runId,
                    target = target,
                    request = request,
                    history = history,
                    executor = executor,
                    hooks = hooks,
                    limits = RunLimits(maxSteps = spec.maxSteps),
                    collectBlobs = { sid, rid, msgs ->
                        collectBlobsFromRun(service, sid, rid, msgs).map(SdkProtocolBridge::toProtoBlob)
                    },
                    onClose = checkNotNull(closePrepared),
                    journal = progress?.journal(journal) ?: journal,
                    onResult = history::saveChatResult,
                    onInterrupted = history::saveChatInterruption,
                    onActivity = { progress?.pulse() },
                )
            }
        } catch (error: Throwable) {
            try { closePrepared?.invoke() } catch (cleanup: Throwable) { error.addSuppressed(cleanup) }
            throw error
        }
    }

    private suspend fun collectBlobsFromRun(
        service: HostToolExecutionService,
        sessionId: String,
        runId: String,
        messages: List<io.github.bytejuno.thetacore.agent.protocol.Message>,
    ): List<BlobRef> {
        val collected = linkedMapOf<String, BlobRef>()
        messages
            .filter { it.role != ProtoRole.USER }
            .forEach { msg ->
                msg.parts.forEach { part ->
                    when (part) {
                        is io.github.bytejuno.thetacore.agent.protocol.ContentPart.Media -> {
                            val ref = SdkProtocolBridge.toSdkBlob(part.blob)
                            collected[ref.id] = ref
                        }
                        is io.github.bytejuno.thetacore.agent.protocol.ContentPart.ToolResult -> {
                            part.content.filterIsInstance<io.github.bytejuno.thetacore.agent.protocol.ContentPart.Media>()
                                .forEach { media ->
                                    val ref = SdkProtocolBridge.toSdkBlob(media.blob)
                                    collected[ref.id] = ref
                                }
                        }
                        else -> Unit
                    }
                }
            }
        // Return the original SQLite references; copying would change identity and ownership.
        service.sessionStore?.records()
            ?.filter { it.input.sessionId == sessionId && it.input.runId == runId }
            ?.flatMap { it.result?.output?.references().orEmpty() }
            ?.forEach { ref -> collected[ref.id] = io.github.bytejuno.thetacore.sdk.protocol.blobRef(ref.id, ref.mimeType, ref.sizeBytes) }
        return collected.values.toList()
    }

    private fun combinedMediaReader(service: HostToolExecutionService, store: AndroidAgentStore, sessionId: String): MediaContentReader =
        MediaContentReader { blob ->
            sharedBlobBytes(service, blob.id)
                ?: store.privateImages.readUserImage(sessionId, blob.id)
        }

    private fun mediaKindForMime(mimeType: String): ProtoMediaKind = when {
        mimeType.startsWith("image/", ignoreCase = true) -> ProtoMediaKind.IMAGE
        mimeType.startsWith("audio/", ignoreCase = true) -> ProtoMediaKind.AUDIO
        mimeType.startsWith("video/", ignoreCase = true) -> ProtoMediaKind.VIDEO
        else -> ProtoMediaKind.DOCUMENT
    }

    private fun RunState.toSubagentStatus(): SubagentStatus = when (this) {
        RunState.COMPLETED -> SubagentStatus.COMPLETED
        RunState.PAUSED -> SubagentStatus.PAUSED
        RunState.FAILED -> SubagentStatus.FAILED
    }

    private fun io.github.bytejuno.thetacore.agent.run.SubagentOutcome.toSdkResult(): SubagentRunResult =
        subagentRunResult(
            sessionId = sessionId,
            runId = runId,
            status = state.toSubagentStatus(),
            outputText = outputText,
            reason = reason,
            steps = steps,
            blobs = blobs.map(SdkProtocolBridge::toSdkBlob),
        )
}

internal fun resolveModelSnapshot(
    providerId: String?,
    modelId: String?,
    pluginProviders: io.github.bytejuno.thetacore.provider.PluginModelProviderRegistry,
    settingsStore: io.github.bytejuno.thetacore.provider.OpenAiSettingsStore,
): OpenAiRunSnapshot {
    if (providerId == null && modelId == null) {
        return pluginProviders.snapshotForActiveChat {
            settingsStore.snapshotForNewRun()
        }.let { snapshot ->
            if (snapshot.protocol == "plugin") snapshot.withImageSnapshot(settingsStore.optionalImageSnapshot()) else snapshot
        }
    }
    // Resolve missing fields against the active *catalog identity*, not a migrated adapter ID.
    val catalog = pluginProviders.mergeCatalog(settingsStore.readProviderCatalog())
    val ref = if (providerId != null && modelId != null) ModelRef(providerId, modelId) else {
        val active = catalog.bindings.activeChatModelRef
            ?: throw ProviderSettingsException(ProviderSettingsException.Failure.NOT_CONFIGURED)
        ModelRef(providerId ?: active.providerId, modelId ?: active.modelId)
    }
    if (catalog.model(ref)?.chat != true) throw ProviderSettingsException(ProviderSettingsException.Failure.NOT_CONFIGURED)
    pluginProviders.snapshotForModel(ref)?.let { return it.withImageSnapshot(settingsStore.optionalImageSnapshot()) }
    return settingsStore.snapshotForScheduledRun(ref)
}
