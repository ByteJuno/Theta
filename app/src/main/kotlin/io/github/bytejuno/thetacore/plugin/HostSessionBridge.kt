package io.github.bytejuno.thetacore.plugin

import io.github.bytejuno.thetacore.agent.ledger.ApprovalPolicy
import io.github.bytejuno.thetacore.agent.ledger.Decision
import io.github.bytejuno.thetacore.agent.protocol.ContentPart as ProtoContentPart
import io.github.bytejuno.thetacore.agent.protocol.MediaContentReader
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
import io.github.bytejuno.thetacore.provider.ModelRef
import io.github.bytejuno.thetacore.sdk.protocol.BlobRef
import io.github.bytejuno.thetacore.sdk.SessionBridge
import io.github.bytejuno.thetacore.sdk.SessionSummary
import io.github.bytejuno.thetacore.sdk.SubagentRunResult
import io.github.bytejuno.thetacore.sdk.SubagentStatus
import io.github.bytejuno.thetacore.sdk.SubagentTaskRequest
import io.github.bytejuno.thetacore.sdk.SubagentTemplate
import io.github.bytejuno.thetacore.sdk.sessionSummary
import io.github.bytejuno.thetacore.sdk.subagentRunResult
import java.util.UUID
import kotlinx.coroutines.Dispatchers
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
    private val templateLookup: (String) -> SubagentTemplate? = { null },
) : SessionBridge {

    private val orchestrator = SubagentOrchestrator(::prepareSubagentRun)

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
    ): SubagentRunResult = withContext(Dispatchers.IO) {
        val service = serviceProvider()
        val store = requireNotNull(service.sessionStore) { "Session store unavailable" }
        val snapshot = resolveSnapshot(null, null)
        val history = store.openHistory(sessionId)
        val runId = UUID.randomUUID().toString()
        try {
            val parts = buildList<ProtoContentPart> {
                add(protoTextPart(text))
                blobs.forEach { blob ->
                    add(protoMediaPart(mediaKindForMime(blob.mimeType), SdkProtocolBridge.toProtoBlob(blob)))
                }
            }
            history.append(history.revision(), listOf(protoMessage(ProtoRole.USER, *parts.toTypedArray())))
            val identity = RunIdentity(
                taskChainId = "bridge:$runId",
                sessionId = sessionId,
                runId = runId,
                unattended = true,
            )
            val definitions = service.catalog.freeze(runId).values.toList()
            val request = SubagentOrchestrator.buildChildRequest(
                model = snapshot.settings.model,
                systemPrompt = snapshot.settings.systemPrompt,
                definitions = definitions,
                reasoningLevel = snapshot.settings.parameters.reasoningLevel,
            )
            val reader = combinedMediaReader(store, sessionId)
            val target = targetForSnapshot(snapshot, reader)
            val hooks = hooksProvider()
            val executor = LedgerToolExecutor(
                ledger = service.ledger,
                gate = service.catalog.gate,
                definitions = definitions,
                bridge = service.runBridge(),
                approvals = RunApprovals { Decision.ALLOW_ONCE },
                hooks = hooks,
            )
            val result = AgentRunLoop(
                identity = identity,
                target = target,
                request = request,
                history = history,
                tools = executor,
                limits = RunLimits(),
                hooks = hooks,
            ).run()
            val messages = history.runSnapshot().messages
            val output = SubagentOrchestrator.extractSubagentOutput(messages)
            val resultBlobs = collectBlobsFromRun(service, sessionId, runId, messages)
            subagentRunResult(
                sessionId = sessionId,
                runId = runId,
                status = result.state.toSubagentStatus(),
                outputText = output,
                reason = result.reason,
                steps = result.steps,
                blobs = resultBlobs,
            )
        } finally {
            service.finishChatRun(runId)
            history.close()
        }
    }

    override suspend fun runSubagent(request: SubagentTaskRequest): SubagentRunResult {
        val outcome = orchestrator.runOne(request.toSpec())
        return outcome.toSdkResult()
    }

    override suspend fun runSubagents(requests: List<SubagentTaskRequest>): List<SubagentRunResult> {
        if (requests.isEmpty()) return emptyList()
        return orchestrator.runAll(requests.map { it.toSpec() }).map { it.toSdkResult() }
    }

    private fun SubagentTaskRequest.toSpec(): SubagentRequestSpec {
        val template = templateId?.let(templateLookup)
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

    private suspend fun prepareSubagentRun(spec: SubagentRequestSpec): SubagentRunContext = withContext(Dispatchers.IO) {
        val service = serviceProvider()
        val store = requireNotNull(service.sessionStore) { "Session store unavailable" }
        val snapshot = resolveSnapshot(spec.providerId, spec.modelId)
        val sessionId = "sub-${System.currentTimeMillis()}-${UUID.randomUUID()}"
        val runId = UUID.randomUUID().toString()
        val history = store.createHistory(sessionId)
        try {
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
            history.append(history.revision(), listOf(protoMessage(ProtoRole.USER, *userParts.toTypedArray())))
            val definitions = service.catalog.freezeSubset(runId, spec.allowedToolKeys).values.toList()
            val system = listOfNotNull(snapshot.settings.systemPrompt, spec.systemPrompt)
                .map { it.trim() }
                .filter { it.isNotEmpty() }
                .joinToString("\n\n")
                .ifEmpty { null }
            val request = SubagentOrchestrator.buildChildRequest(
                model = snapshot.settings.model,
                systemPrompt = system,
                definitions = definitions,
                reasoningLevel = spec.reasoningLevel ?: snapshot.settings.parameters.reasoningLevel,
            )
            val reader = combinedMediaReader(store, sessionId)
            val target = targetForSnapshot(snapshot, reader)
            val hooks = hooksProvider()
            val executor = LedgerToolExecutor(
                ledger = service.ledger,
                gate = service.catalog.gate,
                definitions = definitions,
                bridge = service.runBridge(),
                approvals = RunApprovals { Decision.ALLOW_ONCE },
                hooks = hooks,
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
                onClose = {
                    service.finishChatRun(runId)
                    history.close()
                },
            )
        } catch (error: Throwable) {
            service.finishChatRun(runId)
            runCatching { history.close() }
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
        // Also collect any ledger-stored tool output blobs from this subagent run and mirror them
        // into the shared HostBlobStore so the parent run can read them directly via BlobRef.
        val store = service.sessionStore
        if (store != null) {
            val matching = store.records()
                .filter { it.input.sessionId == sessionId && it.input.runId == runId }
            for (record in matching) {
                val refs = record.result?.output?.references().orEmpty()
                for (ref in refs) {
                    val rawBytes = runCatching {
                        val out = java.io.ByteArrayOutputStream()
                        var offset = 0L
                        while (offset < ref.sizeBytes) {
                            val chunk = service.ledger.readBlob(sessionId, ref.id, offset, 8192).second
                            if (chunk.isEmpty()) break
                            out.write(chunk)
                            offset += chunk.size
                        }
                        out.toByteArray()
                    }.getOrNull()
                    if (rawBytes != null && rawBytes.isNotEmpty()) {
                        val shared = blobStore.putBytes(ref.mimeType, rawBytes)
                        collected[shared.id] = shared
                    }
                }
            }
        }
        return collected.values.toList()
    }

    private fun combinedMediaReader(store: AndroidAgentStore, sessionId: String): MediaContentReader =
        MediaContentReader { blob ->
            blobStore.readBytesSync(blob.id)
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
    if (providerId != null && modelId != null) {
        val ref = ModelRef(providerId, modelId)
        pluginProviders.snapshotForModel(ref)?.let { return it }
        return settingsStore.snapshotForScheduledRun(ref)
    }
    return pluginProviders.snapshotForActiveChat { settingsStore.snapshotForNewRun() }
}
