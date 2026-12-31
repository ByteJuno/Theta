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
    val external: QueuedSessionSubmission? = null, val entry: ComposerFollowUp? = null,
    val blockedReason: Int? = null) {
    val attachmentCount get() = entry?.attachments ?: (images.size + documents.size)
}

internal interface QueuedSessionSubmission {
    suspend fun send(disk: SqliteRunHistory? = null)
    fun held()
    fun cancelled()
}

/** Owner operations are serialized by the session gate. Only the head can interrupt a run.
 * User-managed queues persist metadata here. Only dispatch loads attachment contents. */
internal class ChatControls(
    private val state: MutableStateFlow<ChatState>,
    private val operation: (suspend () -> Unit) -> Job,
    private val history: () -> SqliteRunHistory,
    private val host: () -> HostToolExecutionService,
    private val sendOnSession: suspend (SqliteRunHistory, String, List<PendingUserImage>, ChatDraftReceipt?, List<ComposerDocument>, ChatModelRoute?) -> Boolean,
    private val stopSession: (String) -> Unit,
    private val select: suspend (String) -> Unit,
    private val start: (SqliteRunHistory, OpenAiRunSnapshot, RunIdentity, ChatDraftReceipt?) -> Unit,
    private val configuration: () -> OpenAiRunSnapshot,
    private val executionOf: (String) -> String?,
) {
    private val queued = java.util.concurrent.ConcurrentHashMap<String, QueuedChatMessage>()
    private val tails = mutableMapOf<String, List<ComposerFollowUp>>()
    private val store get() = requireNotNull(host().sessionStore).composerDrafts
    fun hasQueued(session: String): Boolean = queued.containsKey(session)
    fun selected() {
        state.update { current -> current.copy(queued = current.sessionId?.let(queued::get),
            followUps = current.sessionId?.let(tails::get).orEmpty()) }
    }

    fun restore(session: String) {
        if (!hasQueued(session)) promote(session, store.followUps(session), null, held = true)
    }

    private fun promote(session: String, pending: List<ComposerFollowUp>, execution: String?, held: Boolean) {
        val first = pending.firstOrNull()
        if (first == null) {
            queued.remove(session)
            tails.remove(session)
            return
        }
        queued[session] = QueuedChatMessage(first.id, session, first.text, emptyList(), emptyList(),
            ChatDraftReceipt(session, first.id, emptySet()), execution, false, held = held || execution == null, entry = first)
        tails[session] = pending.drop(1)
    }

    /** Under the owner gate, compare the exact list the user saw before moving any draft parts. */
    fun transfer(expected: ChatState, draft: DraftIdentitySnapshot, text: String, recall: ComposerFollowUp?,
        interrupt: Boolean, modelRoute: ChatModelRoute? = null): Boolean {
        val session = draft.sessionId
        val current = state.value
        val head = queued[session]
        if (current.loading || current.sessionId != session || expected.sessionId != session ||
            (current.active && current.executionId != expected.executionId) ||
            head != expected.queued || current.followUps != expected.followUps || head?.interrupt == true ||
            head != null && head.entry == null) return false
        val pending = current.pendingMessages()
        val execution = executionOf(session)
        if (interrupt && (execution == null || execution != expected.executionId)) return false
        val next = if (recall == null) {
            store.queue.moveDraft(session, pending, draft.textVersion, text, draft.imageIds, draft.documentIds, interrupt, modelRoute)
                ?: return false
        } else {
            if (!store.queue.recall(session, pending, recall, draft.textVersion, text, draft.imageIds, draft.documentIds)) return false
            pending - recall
        }
        promote(session, next, execution, held = head?.held == true && !interrupt)
        selected()
        if (interrupt) interruptHead(session, requireNotNull(execution)) else observed()
        return true
    }

    /** A stale sheet cannot overwrite edits made by another window or send after a run change. */
    fun revise(request: QueueRevision, done: (Boolean) -> Unit = {}) = operation {
        var success = false
        try {
            val session = request.session
            val head = queued[session] ?: return@operation
            if (head.id != request.headId || state.value.sessionId != session || head.external != null || head.interrupt) return@operation
            val tail = tails[session].orEmpty()
            val pending = listOfNotNull(head.entry) + tail
            if (request.before != pending || request.after.size + (if (head.entry != null) 0 else 1) > MAX_COMPOSER_FOLLOW_UPS) return@operation
            val execution = executionOf(session)
            if (request.interrupt && (execution == null || request.execution != execution || head.entry == null ||
                    request.after.isEmpty() || request.after.toSet() != pending.toSet())) return@operation
            if (!store.replaceFollowUps(session, pending, request.after)) return@operation
            if (head.entry != null) promote(session, request.after, head.executionId, head.held)
            else tails[session] = request.after
            if (request.interrupt && execution != null) interruptHead(session, execution) else selected()
            success = true
        } finally { done(success) }
    }

    fun deleted(session: String) {
        tails.remove(session)
        queued.remove(session)?.external?.cancelled()
        selected()
    }

    fun enqueue(session: String, text: String, images: List<PendingUserImage>, documents: List<ComposerDocument>,
        receipt: ChatDraftReceipt?, interrupt: Boolean, expectedExecution: String? = null) = operation {
        val current = state.value
        if (expectedExecution != null && (!current.acceptsTaskSupplement(expectedExecution) ||
                current.sessionId != session || queued.containsKey(session))) return@operation
        check(current.sessionId == session && !current.loading && !queued.containsKey(session))
        require(text.length <= 32_000 && (text.isNotBlank() || images.isNotEmpty() || documents.isNotEmpty()))
        require(images.size <= MAX_USER_IMAGES_PER_MESSAGE && documents.size <= DocumentLimits.PER_MESSAGE)
        require(receipt == null || receipt.sessionId == session)
        val runningExecution = executionOf(session)
        if (expectedExecution != null && runningExecution != expectedExecution) return@operation
        val item = QueuedChatMessage(UUID.randomUUID().toString(), session, text,
            images.map { PendingUserImage(it.localId, it.mimeType, it.bytes) }, documents.toList(), receipt,
            runningExecution, interrupt)
        queued[session] = item
        selected()
        if (runningExecution != null) { if (interrupt) stopSession(session) else observed() }
        else if (current.result?.state == RunState.COMPLETED && !chatControlsBlocked(history(), host())) dispatch(history(), item)
        else hold(item)
    }

    /** SDK requests keep their own completion and cancellation semantics. */
    fun enqueueExternal(session: String, text: String, submission: QueuedSessionSubmission): String {
        val runningExecution = requireNotNull(executionOf(session)) { "Session is not active" }
        check(!state.value.loading && !queued.containsKey(session))
        val item = QueuedChatMessage(UUID.randomUUID().toString(), session, text, emptyList(), emptyList(),
            null, runningExecution, false, external = submission)
        queued[session] = item
        selected()
        if (state.value.sessionId == session) observed()
        return item.id
    }

    fun cancelExternal(session: String, id: String) {
        val head = queued[session]?.takeIf { it.id == id } ?: return
        if (head.entry != null) {
            val rest = tails[session].orEmpty()
            if (!store.replaceFollowUps(session, listOf(head.entry) + rest, rest)) return
        }
        head.external?.cancelled()
        promote(session, tails[session].orEmpty(), null, held = true)
        selected()
    }

    fun awaitingDecision(session: String) { queued[session]?.takeUnless { it.interrupt }?.let(::hold) }

    fun userStopped(session: String) {
        queued[session]?.takeIf { it.entry != null && !it.held }?.let(::hold)
    }

    fun observed() {
        val current = state.value
        val sid = current.sessionId ?: return
        observed(sid, current.records.values, current.toolInputs)
    }

    fun observed(session: String, records: Collection<InvocationRecord>, activeInputs: Map<String, *>) {
        val item = queued[session] ?: return
        if (!item.interrupt && (records.any { it.pending != null } || activeInputs.isNotEmpty())) hold(item)
    }

    fun cancel(session: String, id: String) = operation {
        cancelExternal(session, id)
    }

    fun pause(session: String, id: String) = operation {
        val item = queued[session]?.takeIf { it.id == id && it.entry != null && !it.interrupt } ?: return@operation
        if (state.value.sessionId == session) hold(item)
    }

    fun sendHeld(session: String, id: String, resume: List<ComposerFollowUp>? = null) = operation {
        val item = queued[session]?.takeIf { it.id == id && it.held } ?: return@operation
        val current = state.value
        if (current.sessionId != session || executionOf(session) != null || current.loading) return@operation
        if (resume != null && (item.entry == null || current.pendingMessages() != resume)) return@operation
        // A stale fork flag is not an admission decision. Re-read the durable guards under the owner gate.
        val disk = history()
        if (disk.sessionId != session) return@operation
        val reason = chatBlockReason(disk, host(), allowInterrupted = true)
        if (reason != null) {
            hold(item, reason)
            return@operation
        }
        dispatch(disk, item.copy(held = resume == null, blockedReason = null))
    }

    private fun interruptHead(session: String, execution: String) {
        val item = requireNotNull(queued[session])
        queued[session] = item.copy(interrupt = true, held = false, executionId = execution)
        selected()
        stopSession(session)
    }

    /** Promote a queued message to interrupt the running turn and send immediately (or dispatch now if idle). */
    fun steer(session: String, id: String, expectedExecution: String? = null) = operation {
        val item = queued[session]?.takeIf { it.id == id } ?: return@operation
        if (state.value.sessionId != session) return@operation
        val runningExecution = executionOf(session)
        if (expectedExecution != null && expectedExecution != runningExecution) return@operation
        if (runningExecution != null) {
            interruptHead(session, runningExecution)
        } else {
            if (chatControlsBlocked(history(), host(), allowInterrupted = true)) hold(item) else dispatch(history(), item)
        }
    }

    suspend fun finished(session: String, execution: String, notice: Int, result: RunResult?, disk: SqliteRunHistory) {
        val item = queued[session] ?: return
        if (item.held || item.executionId != execution) { hold(item); return }
        val completed = notice == R.string.chat_complete && result?.state == RunState.COMPLETED
        val interrupted = item.interrupt && notice == R.string.chat_stopped
        val reason = chatBlockReason(disk, host(), allowInterrupted = interrupted)
        if ((completed || interrupted) && reason == null) {
            try { dispatch(disk, item) }
            catch (error: Exception) { hold(item); throw error }
        } else hold(item, reason)
    }

    private fun hold(item: QueuedChatMessage, reason: Int? = null) {
        queued[item.sessionId] = item.copy(held = true, interrupt = false, blockedReason = reason)
        item.external?.held()
        selected()
    }

    private suspend fun dispatch(disk: SqliteRunHistory, item: QueuedChatMessage) {
        check(disk.sessionId == item.sessionId && executionOf(item.sessionId) == null)
        // Normal admission consumes the original identities atomically with the user message.
        val reservation = item.receipt?.let { requireNotNull(host().sessionStore).composerDrafts.reserveSubmission(
            item.sessionId, it.consumption(item.text.isNotBlank())) }
        val admitted = try {
            if (item.external != null) {
                item.external.send(disk)
                executionOf(item.sessionId) != null
            } else if (item.entry != null) {
                val payload = store.queue.readHead(item.sessionId, item.entry)
                if (payload == null) {
                    promote(item.sessionId, store.followUps(item.sessionId), null, held = true)
                    selected()
                    return
                }
                val images = payload.images.map { PendingUserImage(it.id, it.mime, it.bytes) }
                sendOnSession(disk, item.text, images, item.receipt, payload.documents, item.entry.modelRoute)
            } else {
                sendOnSession(disk, item.text, item.images, item.receipt, item.documents, null)
            }
        } finally { reservation?.close() }
        if (admitted) promote(item.sessionId, tails[item.sessionId].orEmpty(), executionOf(item.sessionId), held = item.held)
        else queued[item.sessionId] = item.copy(held = true, interrupt = false)
        selected()
    }

    private fun forkSource(point: ChatForkPoint): SqliteRunHistory? {
        val disk = history()
        val current = state.value
        if (current.loading || current.pending || current.active || executionOf(point.sessionId) != null ||
            current.sessionId != point.sessionId || disk.sessionId != point.sessionId ||
            disk.revision() != point.revision || chatControlsBlocked(disk, host())) {
            state.update { it.copy(error = R.string.chat_controls_recovery_required) }
            return null
        }
        // Project changes run under this same gate but do not advance the history revision.
        // A delayed action must not create a chat or start a model in a different workspace.
        if (current.currentGroup != point.project ||
            requireNotNull(host().sessionStore).sessionMetadata.groupForSession(point.sessionId) != point.project) {
            state.update { it.copy(error = R.string.reply_project_changed) }
            return null
        }
        return disk
    }

    fun branchReply(point: ChatForkPoint) = operation {
        val disk = forkSource(point) ?: return@operation
        select(createReplyBranch(disk, host(), point))
    }

    fun fork(point: ChatForkPoint, edited: String? = null) = operation {
        val disk = forkSource(point) ?: return@operation
        val config = configuration() // Fail before creating a new session if not configured.
        val fork = createChatFork(disk, host(), point, edited)
        select(fork.sessionId)
        start(history(), config, fork, null)
    }
}

private val QUEUE_WHITESPACE = Regex("\\s+")

internal fun singleLineQueuePreview(text: String): String =
    text.replace(QUEUE_WHITESPACE, " ").trim()

internal fun mergeRecalledQueueText(queuedText: String, currentDraft: String): String = when {
    queuedText.isBlank() -> currentDraft
    currentDraft.isBlank() || currentDraft == queuedText -> queuedText
    else -> "$queuedText\n$currentDraft"
}

internal const val USER_INTERRUPTION = "Interrupted by user"
internal fun ChatState.queueNeedsRecovery() = !active && forkBlocked && result?.reason != USER_INTERRUPTION

internal fun ChatState.queueHoldLabel(): Int = queued?.blockedReason ?: when {
    pending -> R.string.queue_block_step
    reconciliation != null || result?.serverExecutionUnknown == true -> R.string.queue_block_unknown
    recovery != null || result?.state == RunState.PAUSED || result?.state == RunState.FAILED -> R.string.queue_block_run
    else -> R.string.queue_resolve
}

internal fun chatControlsBlocked(disk: SqliteRunHistory, host: HostToolExecutionService,
    allowInterrupted: Boolean = false): Boolean = chatBlockReason(disk, host, allowInterrupted) != null

internal fun chatBlockReason(
    disk: SqliteRunHistory,
    host: HostToolExecutionService,
    allowInterrupted: Boolean = false,
    ignoreSupersededUnknown: Boolean = false,
    wakeupOriginCallId: String? = null,
): Int? {
    if (host.submissionsClosed) return R.string.queue_block_restart
    if (disk.hasPendingIntent() || disk.pendingStep(host.ledger) != null) return R.string.queue_block_step
    if (disk.retryReconciliation() != null) return R.string.queue_block_unknown
    val records = requireNotNull(host.sessionStore).records().filter { it.input.sessionId == disk.sessionId }
    if (records.any { it.restartRequired }) return R.string.queue_block_restart
    val result = disk.chatResult()
    val relevantChains = if (ignoreSupersededUnknown) disk.wakeupEffectChains() else null
    val unknownScope = if (relevantChains != null) {
        records.filter { it.input.taskChainId in relevantChains }
    } else records
    val supersededOrigin = if (
        ignoreSupersededUnknown &&
        !wakeupOriginCallId.isNullOrBlank() &&
        result?.state == RunState.COMPLETED
    ) {
        val originRecord = records.firstOrNull { it.input.binding.callId == wakeupOriginCallId }
        val originRevision = disk.callRevision(wakeupOriginCallId)
        if (originRecord != null &&
            originRevision != null &&
            originRecord.state == Status.SUCCEEDED &&
            (relevantChains == null || originRecord.input.taskChainId in relevantChains)
        ) {
            originRecord to originRevision
        } else null
    } else null
    if (unknownScope.any { record ->
            val hasUnknown = (record.result?.effect == Effect.UNKNOWN || record.evidence.any { it.outcome?.effect == Effect.UNKNOWN }) &&
                record.isolation?.resolution != RecoveryResolution.VERIFIED_CLEAR
            if (!hasUnknown) {
                false
            } else if (supersededOrigin != null) {
                val (originRecord, originRevision) = supersededOrigin
                val sameRun = record.input.taskChainId == originRecord.input.taskChainId &&
                    record.input.runId == originRecord.input.runId
                val unknownRevision = disk.callRevision(record.input.binding.callId)
                // Only exempt an earlier-step UNKNOWN in the exact same completed run that the
                // model already observed before registering this wakeup in a strictly later step.
                !(sameRun && unknownRevision != null && unknownRevision < originRevision)
            } else {
                true
            }
        }) return R.string.queue_block_unknown
    if (host.ledger.sessionDeletionBlocked(disk.sessionId)) return R.string.queue_block_tool
    if (result?.serverExecutionUnknown == true) return R.string.queue_block_unknown
    if (disk.chatRecoveryIdentity()?.unattended == true) return R.string.queue_block_run
    if (disk.checkpointInfo()?.kind?.let { it !in setOf("VIEW", "COMPLETE") } == true) return R.string.queue_block_run
    val interrupted = allowInterrupted && result?.reason == USER_INTERRUPTION
    return if (result != null && result.state != RunState.COMPLETED && !interrupted) R.string.queue_block_run else null
}
