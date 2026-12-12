package io.github.bytejuno.thetacore.chat

import io.github.bytejuno.thetacore.R
import io.github.bytejuno.thetacore.agent.ledger.*
import io.github.bytejuno.thetacore.agent.provider.openai.OpenAiRunSnapshot
import io.github.bytejuno.thetacore.agent.run.*
import io.github.bytejuno.thetacore.plugin.HostToolExecutionService
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update
import java.util.UUID

internal data class QueuedChatMessage(val id: String, val sessionId: String, val text: String,
    val images: List<PendingUserImage>, val documents: List<ComposerDocument>, val receipt: ChatDraftReceipt?,
    val executionId: String?, val interrupt: Boolean, val held: Boolean = false,
    val external: QueuedSessionSubmission? = null)

internal interface QueuedSessionSubmission {
    suspend fun send()
    fun held()
    fun cancelled()
}

/** One immutable pending submission per session. All entry points run under the owner's gate.
 * The composer keeps the durable draft until actual admission; process death never auto-sends it. */
internal class ChatControls(
    private val state: MutableStateFlow<ChatState>,
    private val operation: (suspend () -> Unit) -> Job,
    private val history: () -> SqliteRunHistory,
    private val host: () -> HostToolExecutionService,
    private val send: suspend (String, List<PendingUserImage>, ChatDraftReceipt?, List<ComposerDocument>) -> Unit,
    private val stop: () -> Unit,
    private val select: suspend (String) -> Unit,
    private val start: (OpenAiRunSnapshot, RunIdentity, ChatDraftReceipt?) -> Unit,
    private val configuration: () -> OpenAiRunSnapshot,
) {
    private val queued = mutableMapOf<String, QueuedChatMessage>()
    fun selected() { state.update { it.copy(queued = queued[it.sessionId]) } }
    fun deleted(session: String) {
        queued.remove(session)?.external?.cancelled()
        selected()
    }

    fun enqueue(session: String, text: String, images: List<PendingUserImage>, documents: List<ComposerDocument>,
        receipt: ChatDraftReceipt?, interrupt: Boolean, expectedExecution: String? = null) = operation {
        val current = state.value
        if (expectedExecution != null && (!current.active || current.executionId != expectedExecution ||
                current.sessionId != session || current.loading || current.pending || session in queued)) return@operation
        check(current.sessionId == session && !current.loading && session !in queued)
        require(text.length <= 32_000 && (text.isNotBlank() || images.isNotEmpty() || documents.isNotEmpty()))
        require(images.size <= MAX_USER_IMAGES_PER_MESSAGE && documents.size <= DocumentLimits.PER_MESSAGE)
        require(receipt == null || receipt.sessionId == session)
        val item = QueuedChatMessage(UUID.randomUUID().toString(), session, text,
            images.map { PendingUserImage(it.localId, it.mimeType, it.bytes) }, documents.toList(), receipt,
            current.executionId, interrupt)
        queued[session] = item
        selected()
        if (current.active) { if (interrupt) stop() else observed() }
        else if (current.result?.state == RunState.COMPLETED && !chatControlsBlocked(history(), host())) dispatch(item)
        else hold(item)
    }

    /** SDK admission shares the same single-slot queue and recovery/approval hold semantics. */
    fun enqueueExternal(session: String, text: String, submission: QueuedSessionSubmission): String {
        val current = state.value
        check(current.sessionId == session && current.active && !current.loading && session !in queued)
        val item = QueuedChatMessage(UUID.randomUUID().toString(), session, text, emptyList(), emptyList(),
            null, current.executionId, false, external = submission)
        queued[session] = item
        selected()
        observed()
        return item.id
    }

    fun cancelExternal(session: String, id: String) {
        if (queued[session]?.id == id) queued.remove(session)?.external?.cancelled()
        selected()
    }

    fun awaitingDecision(session: String) { queued[session]?.takeUnless { it.interrupt }?.let(::hold) }

    fun observed() {
        val current = state.value
        val item = queued[current.sessionId] ?: return
        if (!item.interrupt && (current.records.values.any { it.pending != null } || current.toolInputs.isNotEmpty())) hold(item)
    }

    fun cancel(session: String, id: String) = operation {
        cancelExternal(session, id)
    }

    fun sendHeld(session: String, id: String) = operation {
        val item = queued[session]?.takeIf { it.id == id } ?: return@operation
        check(state.value.sessionId == session && !state.value.active)
        if (chatControlsBlocked(history(), host(), allowInterrupted = true)) hold(item) else dispatch(item)
    }

    suspend fun finished(session: String, execution: String, notice: Int) {
        val item = queued[session] ?: return
        if (item.held || item.executionId != execution) { hold(item); return }
        val completed = notice == R.string.chat_complete && state.value.result?.state == RunState.COMPLETED
        val interrupted = item.interrupt && notice == R.string.chat_stopped
        if ((completed || interrupted) && !chatControlsBlocked(history(), host(), allowInterrupted = interrupted)) {
            try { dispatch(item) }
            catch (error: Exception) { hold(item); throw error }
        } else hold(item)
    }

    private fun hold(item: QueuedChatMessage) {
        queued[item.sessionId] = item.copy(held = true)
        item.external?.held()
        selected()
    }

    private suspend fun dispatch(item: QueuedChatMessage) {
        check(state.value.sessionId == item.sessionId && !state.value.active)
        val accepted = state.value.acceptedMessages
        // Normal admission consumes the original identities atomically with the user message.
        val reservation = item.receipt?.let { requireNotNull(host().sessionStore).composerDrafts.reserveSubmission(
            item.sessionId, it.consumption(item.text.isNotBlank())) }
        try { if (item.external != null) item.external.send() else send(item.text, item.images, item.receipt, item.documents) } finally { reservation?.close() }
        if (state.value.acceptedMessages > accepted) queued.remove(item.sessionId)
        else queued[item.sessionId] = item.copy(held = true)
        selected()
    }

    fun fork(point: ChatForkPoint, edited: String? = null) = operation {
        val disk = history()
        if (state.value.active || state.value.sessionId != point.sessionId || disk.revision() != point.revision ||
            chatControlsBlocked(disk, host())) {
            state.update { it.copy(error = R.string.chat_controls_recovery_required) }
            return@operation
        }
        val config = configuration() // Fail before creating a new session if not configured.
        val fork = createChatFork(disk, host(), point, edited)
        select(fork.sessionId)
        start(config, fork, null)
    }
}

internal fun chatControlsBlocked(disk: SqliteRunHistory, host: HostToolExecutionService,
    allowInterrupted: Boolean = false): Boolean {
    if (host.submissionsClosed || disk.hasPendingIntent() || disk.pendingStep(host.ledger) != null ||
        disk.retryReconciliation() != null || host.ledger.sessionDeletionBlocked(disk.sessionId)) return true
    if (requireNotNull(host.sessionStore).records().any { record ->
        record.input.sessionId == disk.sessionId && (record.restartRequired ||
            ((record.result?.effect == Effect.UNKNOWN || record.evidence.any { it.outcome?.effect == Effect.UNKNOWN }) &&
                record.isolation?.resolution != RecoveryResolution.VERIFIED_CLEAR))
    }) return true
    val result = disk.chatResult()
    if (result?.serverExecutionUnknown == true || disk.chatRecoveryIdentity()?.unattended == true) return true
    val interrupted = allowInterrupted && result?.reason == "Interrupted by user"
    if (disk.checkpointInfo()?.kind?.let { it !in setOf("VIEW", "COMPLETE") } == true) return true
    return result != null && result.state != RunState.COMPLETED && !interrupted
}
