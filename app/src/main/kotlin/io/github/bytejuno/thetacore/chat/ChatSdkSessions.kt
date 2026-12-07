package io.github.bytejuno.thetacore.chat

import io.github.bytejuno.thetacore.agent.protocol.ContentPart
import io.github.bytejuno.thetacore.agent.protocol.MediaKind
import io.github.bytejuno.thetacore.agent.protocol.mediaPart
import io.github.bytejuno.thetacore.agent.run.RunIdentity
import io.github.bytejuno.thetacore.agent.run.SqliteRunHistory
import io.github.bytejuno.thetacore.agent.run.SubagentOrchestrator
import io.github.bytejuno.thetacore.agent.run.ToolCallAncestry
import io.github.bytejuno.thetacore.agent.ledger.InstanceState
import io.github.bytejuno.thetacore.plugin.HostToolExecutionService
import io.github.bytejuno.thetacore.plugin.SdkProtocolBridge
import io.github.bytejuno.thetacore.sdk.SubagentRunResult
import io.github.bytejuno.thetacore.sdk.SubagentStatus
import io.github.bytejuno.thetacore.sdk.protocol.BlobRef
import io.github.bytejuno.thetacore.sdk.subagentRunResult
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/** Borrows the chat owner and its queue. Never opens a competing history handle. */
internal class ChatSdkSessions(
    private val gate: Mutex,
    private val state: StateFlow<ChatState>,
    private val controls: ChatControls,
    private val bind: suspend (String, String, List<ContentPart.Media>) -> Unit,
    private val history: () -> SqliteRunHistory,
    private val service: suspend () -> HostToolExecutionService,
) {
    private class Pending(val session: String, val reply: CompletableDeferred<SubagentRunResult>, var execution: String? = null)
    private val pending = mutableListOf<Pending>()

    suspend fun send(session: String, text: String, blobs: List<BlobRef>): SubagentRunResult {
        require((text.isNotBlank() || blobs.isNotEmpty()) && text.length <= 32_000)
        val host = service()
        val media = blobs.map { ref ->
            val stored = host.ledger.readSharedContent(ref.id, 0).first
            require(stored.mimeType == ref.mimeType && stored.sizeBytes == ref.sizeBytes)
            val kind = when {
                ref.mimeType.startsWith("image/") -> MediaKind.IMAGE
                ref.mimeType.startsWith("audio/") -> MediaKind.AUDIO
                ref.mimeType.startsWith("video/") -> MediaKind.VIDEO
                else -> MediaKind.DOCUMENT
            }
            mediaPart(kind, SdkProtocolBridge.toProtoBlob(ref))
        }
        val waiter = Pending(session, CompletableDeferred())
        val ancestry = currentCoroutineContext()[ToolCallAncestry]
        var queueId: String? = null
        try {
            gate.withLock {
                // An ancestor tool cannot finish while this caller awaits its queued reply.
                // Use the live ledger rather than the asynchronously refreshed UI records.
                if (state.value.active) check(ancestry?.anyCall { callId ->
                    host.ledger.get(callId)?.let { record ->
                        record.input.sessionId == session && record.instance?.state == InstanceState.UNCONFIRMED
                    } == true
                } != true) { "Cannot await a message to a session running an ancestor tool call" }
                val submission = object : QueuedSessionSubmission {
                    override suspend fun send() {
                        bind(session, text, media)
                        waiter.execution = requireNotNull(state.value.executionId)
                    }
                    override fun held() {
                        waiter.reply.complete(subagentRunResult(session, "", SubagentStatus.PAUSED, "",
                            "Message held in Theta's send queue; approval or recovery requires attention"))
                    }
                    override fun cancelled() {
                        waiter.reply.complete(subagentRunResult(session, "", SubagentStatus.CANCELLED, "", "Queued message cancelled"))
                    }
                }
                pending += waiter
                if (state.value.active) queueId = controls.enqueueExternal(session, text, submission)
                else {
                    check(state.value.queued == null) { "A message is already queued" }
                    submission.send()
                }
            }
            return waiter.reply.await()
        } finally {
            withContext(NonCancellable) {
                gate.withLock {
                    pending.remove(waiter)
                    // Caller cancellation cancels only its unsubmitted message, never another run.
                    if (!waiter.reply.isCompleted) queueId?.let { controls.cancelExternal(session, it) }
                }
            }
        }
    }

    suspend fun finished(identity: RunIdentity, current: ChatState) {
        val listeners = pending.filter { it.session == identity.sessionId && it.execution == current.executionId }
        if (listeners.isEmpty()) return
        try {
            val result = current.result
            val messages = history().runSnapshot().messages
            val blobs = messages.filter { it.role != io.github.bytejuno.thetacore.agent.protocol.Role.USER }
                .flatMap { it.parts }.flatMap { part -> when (part) {
                    is ContentPart.Media -> listOf(part.blob)
                    is ContentPart.ToolResult -> part.content.filterIsInstance<ContentPart.Media>().map { it.blob }
                    else -> emptyList()
                } }.distinctBy { it.id }.map(SdkProtocolBridge::toSdkBlob)
            val outputBlobs = service().sessionStore?.records().orEmpty()
                .filter { it.input.sessionId == identity.sessionId && it.input.runId == identity.runId }
                .flatMap { it.result?.output?.references().orEmpty() }
                .map { io.github.bytejuno.thetacore.sdk.protocol.blobRef(it.id, it.mimeType, it.sizeBytes) }
            listeners.forEach { it.reply.complete(subagentRunResult(identity.sessionId, identity.runId,
                if (current.error != null || result == null) SubagentStatus.PAUSED else SubagentStatus.valueOf(result.state.name),
                SubagentOrchestrator.extractSubagentOutput(messages), result?.reason.orEmpty(), result?.steps ?: 0, (blobs + outputBlobs).distinctBy { it.id })) }
        } catch (error: Exception) {
            listeners.forEach { it.reply.completeExceptionally(error) }
        }
    }
}
