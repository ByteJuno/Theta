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
    val blockedReason: Int? = null,
    // A priority item retains its place across turns, but may only steer its original run.
    val priorityRuns: Map<String, String> = emptyMap(), val pauseRest: Boolean = false) {
    val priority get() = id in priorityRuns
    val steering get() = executionId != null && priorityRuns[id] == executionId && attachmentCount == 0
    val attachmentCount get() = entry?.attachments ?: (images.size + documents.size)
}

internal interface QueuedSessionSubmission {
    suspend fun send(disk: SqliteRunHistory? = null)
    fun held()
    fun cancelled()
}

/** Owner operations are serialized by the session gate. Only the head may steer a run.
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
        val prior = queued[session]
        // Explicitly pausing, restoring, or moving an ordinary message in front clears
        // priority. Successors can drain the prefix but may not inject it into their run.
        val priority = if (execution != null && !held && prior != null) {
            pending.takeWhile { it.id in prior.priorityRuns }.associate { it.id to prior.priorityRuns.getValue(it.id) }
        } else emptyMap()
        queued[session] = QueuedChatMessage(first.id, session, first.text, emptyList(), emptyList(),
            ChatDraftReceipt(session, first.id, emptySet()), execution, false, entry = first,
            held = held || execution == null || prior?.pauseRest == true && priority.isEmpty(),
            priorityRuns = priority, pauseRest = priority.isNotEmpty() && prior?.pauseRest == true)
        tails[session] = pending.drop(1)
    }

    /** Under the owner gate, compare the exact list the user saw before moving any draft parts. */
    fun transfer(expected: ChatState, draft: DraftIdentitySnapshot, text: String, recall: ComposerFollowUp?,
        interrupt: Boolean, modelRoute: ChatModelRoute? = null): Boolean {
        val session = draft.sessionId
        val current = state.value
        val head = queued[session]
        if (current.loading || current.sessionId != session || expected.sessionId != session ||
            head?.interrupt == true || head != null && head.entry == null) return false
        val pending = current.pendingMessages()
        // A previous queued send can win the gate during autosave. Only append behind
        // that exact receipt, never reinterpret an edit, removal or a different run.
        val advanced = recall == null && expected.queued?.entry != null &&
            (!interrupt || current.executionId != null && current.executionId == expected.executionId) &&
            current.active && current.acceptedMessages == expected.acceptedMessages + 1 &&
            current.acceptedDraft?.textVersion == expected.queued.id && pending == expected.followUps
        // Pause can win the gate while the draft is being saved. A plain append to
        // the identical list is safe, but must keep the pause and its reason intact.
        val appendToHeld = recall == null && !interrupt && head?.held == true && head.entry != null &&
            expected.queued?.entry == head.entry && current.followUps == expected.followUps
        if (!advanced && !appendToHeld && (head != expected.queued || current.followUps != expected.followUps)) return false
        val execution = executionOf(session)
        // The preceding turn may have settled while the draft checkpoint was on IO.
        // This token is cleared on admission and only published on clean foreground completion.
        // An unchanged, paused queue can also outlive this exact turn. Appending to
        // it never dispatches the head, and a late steer cannot take this path.
        val justCompleted = recall == null && (head == null || appendToHeld) && execution == null && expected.active &&
            expected.executionId != null && current.completedSpeechExecution == expected.executionId &&
            !current.active && !current.pending && current.error == null && current.result?.state == RunState.COMPLETED
        if (!advanced && !justCompleted && (execution != expected.executionId || interrupt && execution == null)) return false
        val priority = head?.priorityRuns.orEmpty()
        val next = if (recall == null) {
            store.queue.moveDraft(session, pending, draft.textVersion, text, draft.imageIds, draft.documentIds, interrupt, modelRoute, priority.size)
                ?: return false
        } else {
            if (!store.queue.recall(session, pending, recall, draft.textVersion, text, draft.imageIds, draft.documentIds)) return false
            pending - recall
        }
        if (appendToHeld) tails[session] = next.drop(1)
        else promote(session, next, execution, held = head?.held == true && !interrupt)
        if (interrupt && !justCompleted) {
            steerHead(session, requireNotNull(execution), head?.held == true || head?.pauseRest == true,
                next[priority.size].id)
        } else {
            selected()
            observed()
        }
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
            if (request.interrupt && execution != null) {
                val promoted = request.after.first().id
                val prefix = request.after.drop(1).takeWhile { it.id in head.priorityRuns }
                steerHead(session, execution, head.held || head.pauseRest, promoted,
                    prefix.associate { it.id to head.priorityRuns.getValue(it.id) })
            } else selected()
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
                current.sessionId != session || current.queued != queued[session])) return@operation
        check(current.sessionId == session && !current.loading && (expectedExecution != null || !queued.containsKey(session)))
        require(text.length <= 32_000 && (text.isNotBlank() || images.isNotEmpty() || documents.isNotEmpty()))
        require(images.size <= MAX_USER_IMAGES_PER_MESSAGE && documents.size <= DocumentLimits.PER_MESSAGE)
        require(receipt == null || receipt.sessionId == session)
        val runningExecution = executionOf(session)
        if (expectedExecution != null && runningExecution != expectedExecution) return@operation
        // Notification and overlay supplements are bound to the displayed execution.
        // Persist them without taking ownership of the editor's unrelated draft.
        if (expectedExecution != null) {
            if (!interrupt || images.isNotEmpty() || documents.isNotEmpty() || receipt != null || text.isBlank()) return@operation
            val prior = current.pendingMessages()
            val priority = current.queued?.priorityRuns.orEmpty()
            val added = ComposerFollowUp(UUID.randomUUID().toString(), text)
            val pending = prior.toMutableList().apply { add(priority.size, added) }
            if (!store.replaceFollowUps(session, prior, pending)) return@operation
            promote(session, pending, expectedExecution, held = false)
            steerHead(session, expectedExecution, current.queued?.pauseRest == true, added.id)
            return@operation
        }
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

    private fun steerHead(session: String, execution: String, pauseRest: Boolean, id: String,
        retained: Map<String, String> = queued[session]?.priorityRuns.orEmpty()) {
        val head = requireNotNull(queued[session])
        queued[session] = head.copy(priorityRuns = retained + (id to execution), held = false,
            pauseRest = pauseRest, executionId = execution, blockedReason = null)
        selected()
        observed()
    }

    suspend fun dispatchCompleted(session: String, expectedExecution: String?) {
        if (expectedExecution == null || state.value.completedSpeechExecution != expectedExecution) return
        val item = queued[session] ?: return
        if (!item.held || item.pauseRest || item.executionId != null) return
        val disk = history()
        if (session != disk.sessionId || executionOf(session) != null) return
        val reason = chatBlockReason(disk, host())
        if (reason != null) hold(item, reason) else dispatch(disk, item.copy(held = false))
    }

    fun steer(session: String, id: String, expectedExecution: String? = null) = operation {
        val item = queued[session]?.takeIf { it.id == id && it.entry != null && !it.interrupt } ?: return@operation
        if (state.value.sessionId != session) return@operation
        val running = executionOf(session)
        if (running != null && expectedExecution == running && !item.priority)
            steerHead(session, running, item.held || item.pauseRest, item.id)
    }

    /** Invoked only by the run loop, with the owner gate held, after all tool results commit. */
    fun deliverSteering(run: ChatSessionRun, append: (ComposerFollowUp) -> Boolean): Boolean {
        val session = run.sessionId
        val head = queued[session] ?: return false
        val entry = head.entry ?: return false
        if (!head.steering || head.held || head.executionId != run.executionId || run.stoppedByUser ||
            entry.attachments != 0 || run.scheduled != null || run.fromWakeup || run.character != null ||
            run.goalLoop != null || run.history.chatContext()?.modelRoute != entry.modelRoute) return false
        val host = host()
        if (host.submissionsClosed || host.ledger.sessionDeletionBlocked(session) ||
            requireNotNull(host.sessionStore).records().any { it.input.sessionId == session &&
                (it.restartRequired || it.hasUnverifiedEffect()) }) return false
        if (!append(entry)) return false
        promote(session, tails[session].orEmpty(), run.executionId, held = false)
        selected()
        state.update { current ->
            if (current.sessionId != session) current
            else current.copy(acceptedMessages = current.acceptedMessages + 1, acceptedDraft = head.receipt)
        }
        return true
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
        queued[item.sessionId] = item.copy(held = true, interrupt = false, priorityRuns = emptyMap(), pauseRest = false, blockedReason = reason)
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
        else hold(item)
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

internal fun InvocationRecord.hasUnverifiedEffect() =
    (result?.effect == Effect.UNKNOWN || evidence.any { it.outcome?.effect == Effect.UNKNOWN }) &&
        isolation?.resolution != RecoveryResolution.VERIFIED_CLEAR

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
            if (!record.hasUnverifiedEffect()) {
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
