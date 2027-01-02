package io.github.bytejuno.thetacore.agent.run

import io.github.bytejuno.thetacore.agent.ledger.*
import io.github.bytejuno.thetacore.agent.protocol.*
import kotlinx.serialization.encodeToString
import kotlinx.serialization.decodeFromString
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.json.decodeFromStream
import java.io.OutputStream
import java.io.InputStream
import java.io.ByteArrayInputStream
import java.security.MessageDigest
import java.util.UUID
import java.nio.file.Path

/** A cursor is a snapshot boundary, not an offset into a changing message list. */
data class HistoryCursor internal constructor(val sessionId: String, val revision: Long,
    internal val hash: String, internal val messageCount: Long)
data class HistoryPage(val revision: Long, val totalMessages: Long, val messages: List<Message>,
    val older: HistoryCursor?, val replyModels: Map<Long, String> = emptyMap(),
    val messageTimes: Map<Long, Long> = emptyMap())
data class TranscriptSlice(val revision: Long, val totalMessages: Long, val startIndex: Long,
    val messages: List<Message>, val matchedIndex: Long? = null)
/** Logical serialized-value I/O counters (not SQLite page or physical disk traffic). */
data class HistoryIo(val bytesRead: Long, val bytesWritten: Long, val filesRead: Long, val filesWritten: Long,
    val messagesDecoded: Long)
enum class HistoryWriteStage { AFTER_BEGIN, AFTER_CHUNK, AFTER_VALUE, BEFORE_COMMIT, AFTER_COMMIT }
data class HistoryWritePoint(val file: String, val stage: HistoryWriteStage)
class HistoryStorageException(message: String, cause: Throwable? = null) : IllegalStateException(message, cause)
data class PendingHistoryStep(val identity: RunIdentity, val stepId: String, val assistant: Message,
    val records: List<InvocationRecord>, val resultReader: FrozenDefinition? = null)
data class HistoryRecovery(val recovered: Boolean, val requiresDecision: Boolean, val callIds: List<String>)

/** Session handle borrowing the host's single AgentDatabase. Close releases only this session.
 * Indexed immutable batches and chunked values keep append/open/page work independent of total
 * history length. A page retains whole protocol transactions. snapshot intentionally materializes
 * full model history. SQL chunks share the database monitor; decoding holds only the session
 * lock, so other sessions and ledger writes can progress. All share the uncertainty barrier.
 */
@OptIn(ExperimentalSerializationApi::class)
open class SqliteRunHistory private constructor(
    private val database: AgentDatabase,
    val sessionId: String,
    private val fault: (HistoryWritePoint) -> Unit,
    private val searchOnly: Boolean,
) : RunHistory, AutoCloseable {
    internal constructor(database: AgentDatabase, sessionId: String, fault: (HistoryWritePoint) -> Unit) :
        this(database, sessionId, fault, false)
    private val db = database.connection
    private var closed = false
    private var poisoned = false
    private var bytesRead = 0L
    private var bytesWritten = 0L
    private var filesRead = 0L
    private var filesWritten = 0L
    private var messagesDecoded = 0L
    /** Test scheduling seam after releasing the SQL monitor, before frame/JSON decoding. */
    internal var afterReadChunk: () -> Unit = {}
    private val initiallyEmpty = database.access { sessionId in database.emptyComposers }
    private var head = if (initiallyEmpty) HistoryHead(sessionId = sessionId, revision = 0, messageCount = 0, hash = EMPTY_HASH)
        else read<HistoryHead>("head")
    private var lastAppendTime: Long? = null
    private var verifiedChainHead: HistoryHead? = null
    private val verifiedDigests = mutableMapOf<Int, String>()
    init {
        require(head.version == 1 && head.sessionId == sessionId && head.revision >= 0 && head.messageCount >= 0)
        if (!initiallyEmpty) require(head.revision == databaseRevision())
        if (head.revision == 0L) require(head.messageCount == 0L && head.hash == EMPTY_HASH)
        else if (!searchOnly) {
            if (runtimeBatchBytes(head.revision) <= MAX_RUNTIME_BATCH_BYTES) batch(cursor())
            else verifyEncodedHead()
        }
    }
    private fun databaseRevision(): Long = database.access { db.prepare("SELECT ${integerColumn("revision")} FROM sessions WHERE session_id=?").use {
        it.bindText(1, sessionId); require(it.step()); it.getLong(0)
    } }
    internal fun hasValue(name: String): Boolean = database.access {
        db.prepare("SELECT 1 FROM history_values WHERE session_id=? AND name=?").use {
            it.bindText(1, sessionId); it.bindText(2, name); it.step()
        }
    }
    // Both the session binding and the database writer lock are held before cleanup.
    private val summaryWorkspace by lazy { if (searchOnly) null else database.access { SummaryWorkspace(database.summaryDirectory(sessionId)) } }
    init { if (!initiallyEmpty && !searchOnly) summaryWorkspace }
    private var summarySpools = 0

    @Synchronized internal fun createSummarySpool(): SummarySpool {
        ready()
        database.retainOwner(sessionId)
        try {
            val path = checkNotNull(summaryWorkspace).create()
            summarySpools++
            return SummarySpool(path) { releaseSummarySpool(path) }
        } catch (error: Throwable) { database.releaseOwner(sessionId); throw error }
    }

    @Synchronized private fun releaseSummarySpool(path: Path) {
        try { checkNotNull(summaryWorkspace).delete(path) }
        finally { summarySpools--; database.releaseOwner(sessionId) }
    }

    @Synchronized fun io() = HistoryIo(bytesRead, bytesWritten, filesRead, filesWritten, messagesDecoded)
    private fun ready() {
        check(!closed && !poisoned) { "History closed or write uncertain; reopen and recover" }
        try { database.ready() }
        catch (error: StoreException) { throw HistoryStorageException("Database requires reopen and recovery", error) }
    }
    @Synchronized override fun revision(): Long { ready(); return head.revision }
    private fun cursor() = HistoryCursor(head.sessionId, head.revision, head.hash, head.messageCount)
    private fun batchPath(revision: Long) = "batches/$revision"
    private fun callPath(callId: String) = "calls/${digest(callId.toByteArray(Charsets.UTF_8))}"
    private fun pendingPath() = "pending"
    private fun checkpointPath() = "context"

    /** Absolute positions keep repeated text, paging, and partial turns unambiguous. */
    @Synchronized fun replyModels(offset: Long, size: Int): Map<Long, String> {
        ready()
        require(offset >= 0 && size >= 0)
        if (size == 0) return emptyMap()
        val end = Math.addExact(offset, size.toLong())
        return database.access {
            db.prepare("""SELECT message_index, model FROM chat_reply_models
                WHERE session_id=? AND message_index>=? AND message_index<? ORDER BY message_index""").use { q ->
                q.bindText(1, sessionId); q.bindLong(2, offset); q.bindLong(3, end)
                buildMap { while (q.step()) put(q.getLong(0), q.getText(1)) }
            }
        }
    }

    // Presentation metadata only. Missing rows in older histories have no known send time.
    private fun messageTimes(start: Long, end: Long): Map<Long, Long> {
        if (searchOnly || start >= end) return emptyMap()
        return database.access {
            db.prepare("""SELECT message_index, sent_at FROM chat_message_times
                WHERE session_id=? AND message_index>=? AND message_index<?""").use { q ->
                q.bindText(1, sessionId); q.bindLong(2, start); q.bindLong(3, end)
                buildMap { while (q.step()) put(q.getLong(0), q.getLong(1)) }
            }
        }
    }

    /** Publish the accepted input immediately, before the next page refresh. */
    @Synchronized fun latestAppendedTime(): Map<Long, Long> =
        lastAppendTime?.let { mapOf(head.messageCount - 1 to it) }.orEmpty()

    private fun Message.hasChatTime() = role == Role.ASSISTANT || (role == Role.USER && taskEventId == null)

    private fun recordMessageTime(index: Long, sentAt: Long) {
        db.prepare("INSERT INTO chat_message_times(session_id,message_index,sent_at) VALUES(?,?,?)").use { q ->
            q.bindText(1, sessionId); q.bindLong(2, index); q.bindLong(3, sentAt); q.step()
        }
    }

    private fun recordReplyModel(model: String?) {
        if (model.isNullOrBlank() || model.length > 256 || model.any(Char::isISOControl)) return
        db.prepare("INSERT INTO chat_reply_models(session_id,message_index,model) VALUES(?,?,?)").use { q ->
            q.bindText(1, sessionId); q.bindLong(2, head.messageCount); q.bindText(3, model); q.step()
        }
    }

    @Synchronized fun chatGoal(): ChatGoal? {
        ready()
        return if (hasValue("chat-goal-v1")) HistoryCodec.json.decodeFromString<ChatGoal>(read<String>("chat-goal-v1")) else null
    }

    @Synchronized fun replaceChatGoal(expected: ChatGoal?, next: ChatGoal?) {
        ready()
        check(!searchOnly && expected == chatGoal()) { "Goal changed; reload before editing" }
        transaction("chat-goal-v1") {
            if (next == null) deleteValue("chat-goal-v1")
            else writeValue("chat-goal-v1", HistoryCodec.json.encodeToString(next))
            deleteValue("goal-round-v1")
        }
    }

    @Synchronized fun goalCheckpoint(): GoalCheckpoint? {
        ready()
        return if (hasValue("goal-round-v1")) HistoryCodec.json.decodeFromString<GoalCheckpoint>(read<String>("goal-round-v1")) else null
    }

    @Synchronized fun dismissGoalCheckpoint(expected: GoalCheckpoint) {
        ready()
        check(!searchOnly && goalCheckpoint() == expected)
        remove("goal-round-v1")
    }

    @Synchronized fun chatContext(): ChatTaskContext? {
        ready()
        return if (hasValue("chat-context")) HistoryCodec.json.decodeFromString<ChatTaskContext>(read<String>("chat-context"))
            .takeIf { it.taskChainId == chatTaskChainId() } else null
    }
    @Synchronized fun saveChatContext(value: ChatTaskContext) {
        ready(); require(value.taskChainId == chatTaskChainId() && value.goal.isNotBlank() && value.priorMessageCount >= 0)
        require(value.priorMessageCount <= head.messageCount)
        write("chat-context", HistoryCodec.json.encodeToString(value))
    }
    @Synchronized fun chatSummaryWindow(): Long? {
        ready()
        return if (hasValue("chat-context")) HistoryCodec.json.decodeFromString<ChatTaskContext>(read<String>("chat-context")).summaryWindowTokens else null
    }
    @Synchronized fun chatContextWindow(): Long? {
        ready()
        return if (hasValue("chat-context")) HistoryCodec.json.decodeFromString<ChatTaskContext>(read<String>("chat-context")).contextWindowTokens else null
    }
    @Synchronized fun chatRecoveryIdentity(): RunIdentity? {
        ready()
        if (hasValue(pendingPath())) return read<StoredPending>(pendingPath()).let {
            RunIdentity(it.taskChainId, it.sessionId, it.runId, it.unattended)
        }
        val chain = chatTaskChainId()
        val checkpoint = loadCheckpoint()?.takeIf { it.taskChainId == chain && it.kind !in setOf("VIEW", "COMPLETE") }
        val accounting = loadAccounting(chain)
        val barrier = loadBarrier()
        if (barrier != null) {
            if (accounting?.runId != barrier.runId || accounting.unattended == null) return null
            return RunIdentity(chain, sessionId, barrier.runId, accounting.unattended)
        }
        if (checkpoint != null) return RunIdentity(chain, sessionId, checkpoint.runId, checkpoint.unattended)
        return accounting?.unattended?.let { RunIdentity(chain, sessionId, accounting.runId, it) }
    }
    @Synchronized fun chatResult(): RunResult? {
        ready()
        return if (hasValue("chat-result")) HistoryCodec.json.decodeFromString<RunResult>(read<String>("chat-result")) else null
    }
    @Synchronized fun saveChatResult(value: RunResult) {
        ready(); write("chat-result", HistoryCodec.json.encodeToString(value))
    }
    /** Clears an in-flight admission status and rotates the retired chain after cold-start recovery so the session is immediately ready. */
    @Synchronized fun clearColdRecoveredResult() {
        ready()
        if (loadBarrier() != null) return
        val checkpoint = loadCheckpoint()?.takeIf { it.taskChainId == chatTaskChainId() && it.kind !in setOf("VIEW", "COMPLETE") }
        if (checkpoint != null) return
        transaction("clear-cold-recovered") {
            if (hasValue("chat-result")) {
                val current = chatResult()
                if (current?.state == RunState.PAUSED &&
                    current.reason in setOf("Run admitted; awaiting durable completion", "Input accepted; awaiting foreground admission")) {
                    deleteValue("chat-result")
                }
            }
            writeValue("chat-chain", UUID.randomUUID().toString())
        }
    }
    /** Clears a non-server-unresolved PAUSED status after manual context compaction commits a clean VIEW checkpoint. */
    @Synchronized fun clearCompactedPauseResult() {
        ready()
        if (loadBarrier() != null || retryReconciliation() != null) return
        val checkpoint = loadCheckpoint()
        if (checkpoint == null || checkpoint.kind != "VIEW" || checkpoint.serverUnresolved) return
        transaction("clear-compacted-pause") {
            if (hasValue("chat-result")) {
                val current = chatResult()
                if (current != null && current.state == RunState.PAUSED && !current.serverExecutionUnknown) {
                    deleteValue("chat-result")
                }
            }
        }
    }
    /** Diagnoses why the active request view exceeds [limit], returning null when admitted. */
    @Synchronized fun diagnoseRequestMemory(limit: RequestViewLimit): RequestMemoryRejection? {
        ready()
        val source = snapshot()
        val view = loadView()?.takeIf {
            it.version == 1 && it.sourceRevision <= source.revision && it.sourceCount in 0..source.messages.size &&
                it.sourceDigest == verifiedSourceDigest(source, it.sourceCount)
        }
        val active = view?.messages(source.messages) ?: source.messages
        return limit.diagnose(active)
    }
    @Synchronized fun saveChatInterruption() {
        ready()
        val accounting = loadAccounting(chatTaskChainId())
        saveChatResult(RunResult(RunState.PAUSED, "Interrupted by user", accounting?.steps ?: 0,
            accounting?.retries ?: 0, loadBarrier() != null))
    }
    private fun journalPath(sequence: Long) = "journal/" + sequence.toString().padStart(20, '0')
    private fun journalIndex(requestId: String) = "journal-request/" + digest(requestId.toByteArray(Charsets.UTF_8))
    @Synchronized internal fun journalSubmitted(requestId: String, targetId: String, mode: ModelExecutionMode) {
        ready(); require(!hasValue(journalIndex(requestId)))
        val sequence = Math.addExact(if (hasValue("journal-count")) read<Long>("journal-count") else 0L, 1L)
        val value = StoredAttempt(sequence, requestId, targetId, mode, head.revision)
        transaction("journal") {
            writeValue(journalPath(sequence), HistoryCodec.json.encodeToString(value))
            writeValue(journalIndex(requestId), sequence)
            writeValue("journal-count", sequence)
        }
    }
    @Synchronized internal fun journalFinished(attempt: ModelAttempt) {
        ready()
        val sequence = read<Long>(journalIndex(attempt.requestId))
        val value = HistoryCodec.json.decodeFromString<StoredAttempt>(read<String>(journalPath(sequence)))
        require(!value.complete && value.requestId == attempt.requestId && value.targetId == attempt.targetId && value.mode == attempt.mode)
        write(journalPath(sequence), HistoryCodec.json.encodeToString(value.copy(
            partial = HistoryCodec.encodeMessage(attempt.partial), finish = (attempt.terminal as? ModelEvent.Finished)?.reason,
            error = (attempt.terminal as? ModelEvent.Failed)?.error?.code, cancelled = attempt.cancelled, complete = true,
            disposition = attempt.disposition?.name,
            usage = attempt.usage?.let { listOf(it.inputTokens, it.cacheReadTokens, it.cacheWriteTokens, it.outputTokens, it.reasoningTokens) } ?: emptyList())))
    }
    // Remove only archived content. Request indices, usage and committed messages are independent.
    @Synchronized fun deleteJournalReplies(id: Long?) {
        ready()
        val count = if (hasValue("journal-count")) read<Long>("journal-count") else 0L
        require(id == null || id in 1L..count)
        transaction("journal") {
            for (sequence in (id ?: 1L)..(id ?: count)) {
                val path = journalPath(sequence)
                val attempt = HistoryCodec.json.decodeFromString<StoredAttempt>(read<String>(path))
                if (attempt.reply() != null) {
                    writeValue(path, HistoryCodec.json.encodeToString(attempt.copy(partial = null, archiveDeleted = true)))
                }
            }
            if (id == null) writeValue("journal-cleared-through", count)
        }
    }

    @Synchronized fun journalPage(before: Long? = null, limit: Int = 20, includeUnfinished: Boolean = true): JournalPage {
        ready(); require(limit in 1..100)
        val count = if (hasValue("journal-count")) read<Long>("journal-count") else 0L
        var sequence = minOf(before?.minus(1) ?: count, count)
        require(sequence >= 0)
        var lastInput: Long? = null
        val replies = mutableListOf<JournalReply>()
        val requests = mutableListOf<RequestUsage>()
        repeat(limit) {
            if (sequence > 0) {
                val attempt = HistoryCodec.json.decodeFromString<StoredAttempt>(read<String>(journalPath(sequence)))
                // Summary attempts have no disposition. Never label their usage as main input.
                val kept = attempt.complete && !attempt.cancelled && attempt.finish != null &&
                    attempt.disposition == HistoryDisposition.KEEP.name
                if (attempt.complete) requests += RequestUsage(sequence, kept, attempt.tokenCounts())
                if (lastInput == null && kept) {
                    lastInput = attempt.usage.firstOrNull()?.takeIf { it > 0 }
                }
                if (attempt.complete || includeUnfinished) attempt.reply()?.let(replies::add)
                sequence--
            }
        }
        val older = if (sequence > 0) sequence + 1 else null
        val cleared = if (hasValue("journal-cleared-through")) read<Long>("journal-cleared-through") else 0L
        return JournalPage(replies.reversed(), older?.takeIf { sequence > cleared }, lastInput, RequestUsagePage(requests, older))
    }

    // Only a durably completed chat task rotates this pointer. Before this key existed,
    // chat used the session ID for every turn, so incomplete legacy work keeps its budget.
    @Synchronized fun chatTaskChainId(): String {
        ready()
        val recorded = if (hasValue("chat-chain")) read<String>("chat-chain") else sessionId
        val pending = if (hasValue(pendingPath())) read<StoredPending>(pendingPath()) else null
        val chain = pending?.taskChainId ?: loadBarrier()?.taskChainId ?: loadCheckpoint()?.takeIf {
            it.kind !in setOf("VIEW", "COMPLETE")
        }?.taskChainId ?: recorded
        if (chain != recorded) write("chat-chain", chain)
        return chain
    }

    private fun accountingPath(taskChainId: String): String {
        require(taskChainId.isNotBlank())
        HistoryCodec.requireUtf8(taskChainId)
        return "accounting/${digest(taskChainId.toByteArray(Charsets.UTF_8))}"
    }

    /** One bounded atomic counter per chain, independent of history and context-view provenance. */
    /** Completing a turn rotates chat-chain, so chatContext() intentionally no longer
     * returns that turn. Only trust a receipt from the same durable head and rotation.
     * Older databases and interrupted rotations retain the session-wide safety check. */
    @Synchronized fun wakeupEffectChains(): Set<String>? {
        ready()
        val current = chatTaskChainId()
        if (chatResult()?.state != RunState.COMPLETED) return chatContext()?.let { setOf(it.taskChainId) }
        if (!hasValue("wake-completion") || !hasValue("chat-context")) return null
        val last = HistoryCodec.json.decodeFromString<ChatTaskContext>(read<String>("chat-context")).taskChainId
        if (read<String>("wake-completion") != "${head.revision}:$current:$last") return null
        return setOf(current, last)
    }

    /** Returns the committed history revision for [callId], or null when absent/uncommitted. */
    @Synchronized fun callRevision(callId: String): Long? {
        ready()
        if (callId.isBlank()) return null
        val path = callPath(callId)
        return if (hasValue(path)) read<CallLocation>(path).revision else null
    }

    @Synchronized fun accountingSteps(taskChainId: String): Int = loadAccounting(taskChainId)?.steps ?: 0
    @Synchronized fun accountingRetries(taskChainId: String): Int = loadAccounting(taskChainId)?.retries ?: 0

    /** A new history starts on the session ID. Successful completion rotates the active chain,
     * so its recovery identity cannot tell us whether this history started unattended. */
    @Synchronized fun startedUnattended(): Boolean = loadAccounting(sessionId)?.unattended == true

    @Synchronized internal fun loadAccounting(taskChainId: String): RunAccounting? {
        ready()
        val path = accountingPath(taskChainId)
        return if (hasValue(path)) read<RunAccounting>(path).also {
            require(it.sessionId == sessionId && it.taskChainId == taskChainId && it.steps >= 0 && it.retries >= 0) {
                "Accounting identity or counters disagree"
            }
        } else null
    }
    @Synchronized internal fun saveAccounting(value: RunAccounting) {
        ready(); require(value.sessionId == sessionId && value.steps >= 0 && value.retries >= 0)
        val prior = loadAccounting(value.taskChainId)
        write(accountingPath(value.taskChainId), value.copy(
            steps = maxOf(value.steps, prior?.steps ?: 0), retries = maxOf(value.retries, prior?.retries ?: 0)))
    }

    private var runActive = false
    @Synchronized internal fun beginRun() {
        ready(); check(!runActive) { "Session already has an active run" }
        database.retainOwner(sessionId); runActive = true
    }
    @Synchronized internal fun endRun() {
        if (runActive) { runActive = false; database.releaseOwner(sessionId) }
    }

    private fun receiptKey(value: Any): String {
        val digest = MessageDigest.getInstance("SHA-256")
        val sink = object : OutputStream() {
            override fun write(b: Int) { digest.update(b.toByte()) }
            override fun write(b: ByteArray, off: Int, len: Int) { digest.update(b, off, len) }
        }
        HistoryCodec.writeValue(value, sink)
        return "ack/" + digest.digest().joinToString("") { "%02x".format(it) }
    }
    private fun reconciled(value: Any): Boolean {
        val key = receiptKey(value)
        if (!hasValue(key)) return false
        val receipt = read<RetryReceipt>(key)
        require(receipt.sessionId == sessionId && (receipt.barrier == value || receipt.checkpoint == value))
        return true
    }
    private fun rawBarrier(): ExecutionBarrier? {
        val path = "execution"
        return if (hasValue(path)) read<ExecutionBarrier>(path).also { require(it.sessionId == sessionId) } else null
    }
    @Synchronized internal fun checkpointReconciled(value: ContextCheckpoint): Boolean {
        ready(); return reconciled(value)
    }
    private fun retryEvidence(): Pair<ExecutionBarrier?, ContextCheckpoint?> {
        val barrier = loadBarrier()
        val checkpoint = loadCheckpoint()?.takeIf {
            !checkpointReconciled(it) && (it.serverUnresolved ||
                it.kind == "PAUSED" && it.pauseClass in setOf("ADMITTED", "SUMMARY_RESERVED", "REVIEW"))
        }
        return barrier to checkpoint
    }
    private fun retryIdentifier(barrier: ExecutionBarrier?, checkpoint: ContextCheckpoint?): String =
        digest(HistoryCodec.json.encodeToString(RetryReceipt("", sessionId, "", "", barrier, checkpoint))
            .toByteArray(Charsets.UTF_8))

    /** Inspect after the run stops. The identifier binds the current durable session evidence,
     * independently of appended user messages or changed model configuration. */
    @Synchronized fun retryReconciliation(): RetryReconciliation? {
        ready()
        val (barrier, checkpoint) = retryEvidence()
        if (barrier == null && checkpoint == null) return null
        return RetryReconciliation(retryIdentifier(barrier, checkpoint), sessionId,
            barrier?.reason ?: requireNotNull(checkpoint).reason)
    }

    /** Trusted host call only, after user/host reconciliation. No caller-supplied evidence is
     * authoritative. Rejected/stale/duplicate/unattended decisions make no writes. A single atomic
     * receipt acknowledges both reservations without deleting their forensic records or views.
     * Local execution leases and ledger isolation are deliberately NOT changed by this API. */
    @Synchronized fun confirmRetryAfterReconciliation(id: String, caller: RunIdentity, note: String): Boolean {
        ready()
        if (runActive || caller.unattended || caller.sessionId != sessionId || note.isBlank() ||
            hasValue(pendingPath())) return false
        val (barrier, checkpoint) = retryEvidence()
        if (barrier == null && checkpoint == null || id != retryIdentifier(barrier, checkpoint)) return false
        val receipt = RetryReceipt(id, sessionId, caller.runId, note, barrier, checkpoint)
        transaction("reconciliations") {
            writeValue("reconciliations/$id", receipt)
            barrier?.let { writeValue(receiptKey(it), receipt) }
            checkpoint?.let { writeValue(receiptKey(it), receipt) }
        }
        return true
    }

    @Synchronized internal fun saveBarrier(value: ExecutionBarrier) {
        ready(); require(value.sessionId == sessionId)
        val previous = loadBarrier()
        require(previous == null || previous.taskChainId == value.taskChainId)
        write("execution", value)
    }
    @Synchronized internal fun loadBarrier(): ExecutionBarrier? {
        ready()
        val value = rawBarrier() ?: return null
        return value.takeUnless { barrier -> reconciled(barrier) }
    }
    @Synchronized internal fun completeServerExecution(identity: RunIdentity) {
        ready()
        val barrier = loadBarrier() ?: return
        require(barrier.taskChainId == identity.taskChainId && barrier.runId == identity.runId)
        try { remove("execution") }
        catch (e: Exception) { poisoned = true; throw HistoryStorageException("Execution barrier cleanup uncertain", e) }
    }
    @Synchronized internal fun loadView(): ContextCheckpoint? {
        ready()
        return if (hasValue("view")) read<ContextCheckpoint>("view") else null
    }

    /** Only project the verified prefix on demand. Never expose goals, ledger entries or model instructions. */
    @Synchronized fun contextSummary(): ContextSummary? {
        val view = loadView() ?: return null
        val text = view.summary?.takeIf { it.isNotBlank() } ?: return null
        val source = runSnapshot()
        if (view.version != 1 || view.sessionId != sessionId || view.sourceRevision > source.revision ||
            view.sourceCount !in 1..source.messages.size ||
            view.sourceDigest != verifiedSourceDigest(source, view.sourceCount)) return null
        val estimates = if (!hasValue("view-estimates")) null else {
            HistoryCodec.json.decodeFromString<CompactionEstimates>(read<String>("view-estimates"))
                .takeIf { it.viewId == view.id }
        }
        return ContextSummary(text, view.sourceCount, source.messages.size - view.sourceCount,
            estimates?.before, estimates?.after)
    }

    /** Persists the latest compaction lifecycle status under `history_values` with no schema migration. */
    @Synchronized fun saveCompactionStatus(record: CompactionStatusRecord) {
        ready()
        val safe = record.copy(reason = record.reason?.trim()?.take(240)?.takeIf { it.isNotEmpty() })
        write("compaction-status", HistoryCodec.json.encodeToString(safe))
    }

    @Synchronized fun compactionStatus(): CompactionStatusRecord? {
        ready()
        if (!hasValue("compaction-status")) return null
        return runCatching {
            HistoryCodec.json.decodeFromString<CompactionStatusRecord>(read<String>("compaction-status"))
        }.getOrNull()
    }

    @Synchronized internal fun verifiedSourceDigest(source: HistorySnapshot, count: Int): String {
        ready()
        require(count in 0..source.messages.size)
        if (source.revision == head.revision && verifiedChainHead == head) {
            verifiedDigests[count]?.let { return it }
        }
        val digest = sourceDigest(source.messages.subList(0, count))
        if (source.revision == head.revision && verifiedChainHead == head) {
            verifiedDigests[count] = digest
        }
        return digest
    }

    /** Independent atomic derived-view commit under the SAME session lock. Never advances HEAD.
     * A stale checkpoint is not replayed; corrupt committed data fails closed and is retained. */
    @Synchronized internal fun saveManualView(value: ContextCheckpoint, estimates: CompactionEstimates,
        checkpoint: ContextCheckpoint?, previousView: ContextCheckpoint?): Boolean {
        if (runActive || hasPendingIntent() || loadBarrier() != null || retryReconciliation() != null ||
            revision() != value.sourceRevision || loadCheckpoint() != checkpoint || loadView() != previousView) return false
        val preservePause = checkpoint != null && checkpoint.kind !in setOf("VIEW", "COMPLETE")
        if (preservePause && !value.isManualViewFor(requireNotNull(checkpoint))) return false
        persistCheckpoint(value, estimates, viewOnly = preservePause)
        return true
    }

    @Synchronized internal fun saveCheckpoint(value: ContextCheckpoint, estimates: CompactionEstimates? = null) =
        persistCheckpoint(value, estimates, viewOnly = false)

    private fun persistCheckpoint(value: ContextCheckpoint, estimates: CompactionEstimates?, viewOnly: Boolean) {
        ready()
        val source = runSnapshot() // validates the chain once per immutable head without retaining complete history
        require(value.sessionId == sessionId && value.sourceRevision == source.revision)
        require(value.version == 1 && value.sourceCount in 0..source.messages.size)
        require(value.kind == "VIEW" || value.sourceCount == source.messages.size)
        require(value.sourceDigest == verifiedSourceDigest(source, value.sourceCount))
        require(value.steps >= 0 && value.retries >= 0 && value.goal.isNotBlank())
        require(value.kind in setOf("VIEW", "CONTINUATION", "PAUSED", "COMPLETE"))
        require((value.kind == "CONTINUATION") == (value.nextRunId != null))
        require(value.kind in setOf("PAUSED", "COMPLETE") || value.summary != null)
        value.ledger.forEach { it.validate() }
        // View first: a crash may retain an unused view, never lose admission protection.
        if (value.summary != null) transaction("view") {
            // Keep the strict checkpoint wire format compatible with earlier readers.
            writeValue("view", value.copy(kind = "VIEW", nextRunId = null))
            if (estimates == null) deleteValue("view-estimates")
            else writeValue("view-estimates", HistoryCodec.json.encodeToString(estimates))
        }
        if (!viewOnly) write(checkpointPath(), value)
    }

    @Synchronized internal fun loadCheckpoint(): ContextCheckpoint? {
        ready()
        if (!hasValue(checkpointPath())) return null
        return read<ContextCheckpoint>(checkpointPath()).also {
            require(it.version == 1 && it.sessionId == sessionId && it.steps >= 0 && it.retries >= 0)
            require(it.kind in setOf("VIEW", "CONTINUATION", "PAUSED", "COMPLETE"))
            require((it.kind == "CONTINUATION") == (it.nextRunId != null))
            require(it.kind in setOf("PAUSED", "COMPLETE") || it.summary != null)
            it.ledger.forEach { record -> record.validate() }
        }
    }

    /** Null means absent/stale, not that an uncertain checkpoint can be safely resumed. */
    @Synchronized fun checkpointInfo(): CheckpointInfo? {
        ready()
        if (hasPendingIntent()) return null
        val saved = loadCheckpoint() ?: return null
        val source = runSnapshot()
        val valid = saved.version == 1 && saved.sourceRevision <= source.revision &&
            saved.sourceCount in 0..source.messages.size &&
            (saved.kind == "VIEW" || saved.sourceRevision == source.revision && saved.sourceCount == source.messages.size) &&
            saved.sourceDigest == verifiedSourceDigest(source, saved.sourceCount)
        if (!valid) return null
        val manual = if (saved.pauseClass == "BUDGET") loadView()?.takeIf {
            it.isManualViewFor(saved) && it.sourceDigest == verifiedSourceDigest(source, it.sourceCount)
        } else null
        return saved.info().copy(manualViewId = manual?.id)
    }

    /** UI hint only; continuation still validates source, catalog, ledger and effects in the loop. */
    @Synchronized fun checkpointSettingsMatch(checkpointId: String, targetId: String,
        request: ChatRequest, providerConfiguration: String): Boolean {
        val saved = loadCheckpoint() ?: return false
        return saved.id == checkpointId && saved.settingsKey == settingsKey(targetId, request, providerConfiguration)
    }

    private inline fun <reified T> read(name: String): T {
        try {
            val input = valueInput(name)
            input.use {
                val framed = HistoryFrameInput(it)
                val result = HistoryCodec.json.decodeFromStream<T>(framed)
                require(framed.read() == -1)
                return result
            }
        } catch (error: Exception) { throw HistoryStorageException("Invalid history value $name", error) }
    }
    private fun valueInput(name: String): InputStream {
        require(hasValue(name)) { "Missing history value $name" }
        filesRead++
        return object : InputStream() {
            var ordinal = 0L
            var chunk = ByteArrayInputStream(byteArrayOf())
            var ended = false
            private fun next(): Boolean {
                if (chunk.available() > 0) return true
                if (ended) return false
                // Immutable values cannot change under this session's lock. Seek the next row
                // by the composite primary key; no cursor/transaction survives decoding or yield.
                val bytes = database.access {
                    val seek = if (ordinal == 0L) "" else " AND ordinal>=?"
                    db.prepare("SELECT ${integerColumn("ordinal")}, ${blobColumn("bytes", HISTORY_FRAME_BYTES)} FROM history_chunks WHERE session_id=? AND name=?$seek ORDER BY ordinal LIMIT 1").use { statement ->
                        statement.bindText(1, sessionId); statement.bindText(2, name)
                        if (ordinal != 0L) statement.bindLong(3, ordinal)
                        if (!statement.step()) null else {
                            require(statement.getLong(0) == ordinal++ && !statement.isNull(1)) { "Invalid history chunk" }
                            statement.getBlob(1).also { require(it.size in 1..HISTORY_FRAME_BYTES) { "Invalid history chunk size" } }
                        }
                    }
                }
                if (bytes == null) { ended = true; return false }
                bytesRead += bytes.size
                chunk = ByteArrayInputStream(bytes)
                afterReadChunk()
                return true
            }
            override fun read(): Int = if (next()) chunk.read() else -1
            override fun read(b: ByteArray, off: Int, len: Int): Int = if (len == 0) 0 else if (next()) chunk.read(b, off, len) else -1
        }
    }
    private fun batch(c: HistoryCursor, supplied: HistoryBatch? = null, hashVerified: Boolean = false): Pair<HistoryBatch, List<Message>> {
        require(c.sessionId == sessionId && c.revision in 1..head.revision && c.messageCount > 0)
        val value = supplied ?: read<HistoryBatch>(batchPath(c.revision))
        require(value.version == 1 && value.sessionId == sessionId && value.revision == c.revision)
        if (!hashVerified) require(hash(value) == c.hash) { "History chain mismatch" }
        val messages = freezeMessages(value.messages.map(HistoryCodec::decodeMessage))
        messagesDecoded += messages.size
        validateHistory(messages)
        messages.flatMap { it.parts.filterIsInstance<ContentPart.ToolCall>() }.forEach { call ->
            val location = read<CallLocation>(callPath(call.binding.callId))
            require(location == CallLocation(call.binding.callId, c.revision, c.hash)) { "Call index disagrees with history" }
        }
        require(messages.isNotEmpty() && value.previousCount >= 0 && value.previousCount + messages.size == c.messageCount)
        if (c.revision == 1L) require(value.previousCount == 0L && value.previousHash == EMPTY_HASH)
        else require(value.previousCount > 0 && value.previousHash.length == 64)
        return value to messages
    }
    @Synchronized fun recent(limit: Int = 50): HistoryPage = page(null, limit)

    /** Release the handle between transactions so reads cannot block an entire run. */
    @Synchronized internal fun searchBoundary(): HistoryCursor {
        ready()
        return cursor()
    }

    @Synchronized internal fun searchBatch(end: HistoryCursor): HistoryPage {
        ready()
        checkRuntimeBatchSize(end.revision)
        return page(end, 1)
    }

    /** Chronological export with one bounded transaction resident; no full-history list or reversal.
     * Refuse oversized legacy batches before decoding, and verify the captured chain boundary.
     */
    @Synchronized fun exportBatches(consume: (List<Message>) -> Unit) {
        scanExportBatches { consume(it); true }
    }
    /** Title derivation reads the original bounded message, never an already truncated preview. */
    @Synchronized fun firstExportUserMessage(): Message? {
        var first: Message? = null
        scanExportBatches { messages ->
            first = messages.firstOrNull { it.role == Role.USER && it.parts.any { part -> part is ContentPart.Text } }
            first == null
        }
        return first
    }
    private fun scanExportBatches(consume: (List<Message>) -> Boolean) {
        ready()
        val boundary = cursor()
        var hash = EMPTY_HASH
        var count = 0L
        for (revision in 1..boundary.revision) {
            checkRuntimeBatchSize(revision)
            val value = read<HistoryBatch>(batchPath(revision))
            require(value.previousHash == hash && value.previousCount == count) { "History chain mismatch" }
            hash = hash(value)
            count = Math.addExact(count, value.messages.size.toLong())
            if (!consume(batch(HistoryCursor(sessionId, revision, hash, count), value, hashVerified = true).second)) return
        }
        require(hash == boundary.hash && count == boundary.messageCount) { "History boundary mismatch" }
    }
    /** limit is a soft message limit: retain a whole append transaction, even at a page boundary. */
    @Synchronized fun page(before: HistoryCursor?, limit: Int = 50): HistoryPage {
        ready(); require(limit in 1..10_000)
        var c = before ?: cursor()
        require(c.sessionId == sessionId && c.revision in 0..head.revision)
        val revision = c.revision
        val total = c.messageCount
        val chunks = mutableListOf<List<Message>>()
        var count = 0
        while (c.revision > 0 && count < limit) {
            val (value, messages) = batch(c)
            chunks += messages; count += messages.size
            c = HistoryCursor(sessionId, c.revision - 1, value.previousHash, value.previousCount)
        }
        return HistoryPage(revision, total, frozen(chunks.asReversed().flatten()), c.takeIf { it.revision > 0 },
            if (searchOnly) emptyMap() else replyModels(total - count, count),
            messageTimes(total - count, total))
    }
    /** Validate the immutable chain with one transaction resident, then expose a read-through list.
     * No per-message index or full-history copy is retained. Random backwards reads restart the
     * forward cursor; sequential scans decode each transaction once. Existing UI paging is unchanged.
     */
    @Synchronized override fun runSnapshot(): HistorySnapshot {
        ready()
        check(!hasValue(pendingPath())) { "Pending tool step requires cold reconciliation before model replay" }
        val boundary = cursor()
        if (boundary.messageCount > Int.MAX_VALUE) throw HistoryViewLimitException()
        fun checkedBatch(c: HistoryCursor): Pair<HistoryBatch, List<Message>> {
            checkRuntimeBatchSize(c.revision)
            return batch(c)
        }
        if (verifiedChainHead != head) {
            var c = boundary
            while (c.revision > 0) {
                val (value, _) = checkedBatch(c)
                c = HistoryCursor(sessionId, c.revision - 1, value.previousHash, value.previousCount)
            }
            verifiedChainHead = head
            verifiedDigests.clear()
        }
        val messages = object : AbstractList<Message>() {
            override val size = boundary.messageCount.toInt()
            private var nextRevision = 1L
            private var nextHash = EMPTY_HASH
            private var nextCount = 0L
            private var start = 0
            private var loaded: List<Message> = emptyList()
            override fun get(index: Int): Message = synchronized(this@SqliteRunHistory) {
                ready()
                if (index !in 0 until size) throw IndexOutOfBoundsException(index.toString())
                if (index < start) {
                    nextRevision = 1; nextHash = EMPTY_HASH; nextCount = 0
                    start = 0; loaded = emptyList()
                }
                while (index >= start + loaded.size) {
                    checkRuntimeBatchSize(nextRevision)
                    val value = read<HistoryBatch>(batchPath(nextRevision))
                    require(value.previousHash == nextHash && value.previousCount == nextCount) { "History chain mismatch" }
                    val hash = hash(value)
                    val count = Math.addExact(nextCount, value.messages.size.toLong())
                    val cursor = HistoryCursor(sessionId, nextRevision, hash, count)
                    loaded = batch(cursor, value, hashVerified = true).second
                    start = nextCount.toInt()
                    nextCount = count; nextHash = hash; nextRevision++
                    if (nextRevision > boundary.revision) require(cursor == boundary) { "History boundary changed" }
                }
                loaded[index - start]
            }
        }
        return HistorySnapshot(boundary.revision, messages)
    }

    /** Reject a huge legacy atomic value before JSON decoding, retaining it for ordinary paging
     * and host recovery. This is a runtime memory limit, not a provider token estimate. */
    // Oversized legacy heads can be opened for inspection without allocating their JSON strings.
    // Verify every frame and bind the encoded value to HEAD; semantic/call-index validation still
    // runs on explicit paging, while runtime admission refuses the value before decoding it.
    private fun verifyEncodedHead() {
        try {
            val digest = MessageDigest.getInstance("SHA-256")
            valueInput(batchPath(head.revision)).use { input ->
                val framed = HistoryFrameInput(input)
                val buffer = ByteArray(HISTORY_FRAME_BYTES)
                while (true) {
                    val n = framed.read(buffer)
                    if (n < 0) break
                    digest.update(buffer, 0, n)
                }
            }
            require(digest.digest().joinToString("") { "%02x".format(it) } == head.hash) { "History chain mismatch" }
        } catch (error: Exception) { throw HistoryStorageException("Invalid encoded history head", error) }
    }

    private fun checkRuntimeBatchSize(revision: Long) {
        if (runtimeBatchBytes(revision) > MAX_RUNTIME_BATCH_BYTES) throw HistoryViewLimitException()
    }
    private fun runtimeBatchBytes(revision: Long): Long = database.access {
        db.prepare("SELECT COALESCE(SUM(length(bytes)),0) FROM history_chunks WHERE session_id=? AND name=?").use {
            it.bindText(1, sessionId); it.bindText(2, batchPath(revision)); require(it.step())
            it.getLong(0)
        }
    }

    @Synchronized override fun snapshot(): HistorySnapshot {
        ready()
        check(!hasValue(pendingPath())) { "Pending tool step requires cold reconciliation before model replay" }
        var c: HistoryCursor? = null
        val chunks = mutableListOf<List<Message>>()
        do {
            val p = page(c, 10_000)
            chunks += p.messages; c = p.older
        } while (c != null)
        val messages = frozen(chunks.asReversed().flatten())
        validateHistory(messages)
        return HistorySnapshot(head.revision, messages)
    }

    @Synchronized override fun prepareStep(expectedRevision: Long, identity: RunIdentity, stepId: String, assistant: Message) =
        prepareStep(expectedRevision, identity, stepId, assistant, null)

    @Synchronized fun prepareStep(expectedRevision: Long, identity: RunIdentity, stepId: String, assistant: Message,
        resultReader: FrozenDefinition?, replyModel: String? = null) {
        require(resultReader == null || resultReader.toolKey == "host/blob_read")
        ready(); check(expectedRevision == head.revision)
        require(identity.sessionId == sessionId)
        check(!hasValue(pendingPath())) { "Pending tool step must be recovered first" }
        // Freeze and round-trip the exact value that recovery will read BEFORE persisting intent.
        val stored = HistoryCodec.encodeMessage(assistant)
        require(HistoryCodec.toolInputsAreUtf8(stored)) { "Unpaired surrogate in tool input" }
        listOf(identity.taskChainId, identity.sessionId, identity.runId, stepId).forEach(HistoryCodec::requireUtf8)
        val value = StoredPending(revision = expectedRevision, taskChainId = identity.taskChainId,
            sessionId = sessionId, runId = identity.runId, unattended = identity.unattended, stepId = stepId,
            assistant = stored, resultReader = resultReader)
        val decoded = validatePending(value)
        require(HistoryCodec.encodeMessage(decoded) == stored)
        decoded.parts.filterIsInstance<ContentPart.ToolCall>().forEach { call ->
            require(!hasValue(callPath(call.binding.callId))) { "Duplicate call identity" }
        }
        // The pending assistant occupies the same position after cold tool recovery.
        transaction(pendingPath()) {
            writeValue(pendingPath(), value)
            recordReplyModel(replyModel)
        }
    }

    private fun validatePending(p: StoredPending): Message {
        require(p.version == 1 && p.sessionId == sessionId && p.revision in 0..head.revision)
        val assistant = HistoryCodec.decodeMessage(p.assistant)
        require(assistant.role == Role.ASSISTANT && assistant.parts.none { it is ContentPart.ToolResult })
        val calls = assistant.parts.filterIsInstance<ContentPart.ToolCall>()
        require(calls.isNotEmpty() && calls.map { it.binding.callId }.distinct().size == calls.size)
        calls.forEachIndexed { order, call ->
            // Malformed/blank/null arguments are intentionally accepted by InvocationInput:
            // the ledger records and rejects them (or cancels truncated calls), preserving evidence.
            InvocationInput(BindingValue.copyOf(call.binding), p.taskChainId, p.sessionId, p.runId,
                p.stepId, order, call.argsJson, null, p.unattended, Risk.READ, true, call.name)
        }
        return assistant
    }

    @Synchronized override fun append(expectedRevision: Long, messages: List<Message>) =
        appendBatch(expectedRevision, messages, null, false)

    /** The coordinator admits events FIFO, one in flight per session. Commit the receipt with its batch. */
    @Synchronized fun lastTaskEventId(): String? {
        ready()
        return if (hasValue("last-task-event")) read<String>("last-task-event") else null
    }

    /** Preserve the active run, model, goal and accounting. The queue receipt and input
     * commit together, so recovery sees exactly one of the two even after process death. */
    @Synchronized internal fun appendSteering(expectedRevision: Long, identity: RunIdentity, item: ComposerFollowUp): Boolean {
        ready()
        if (!runActive || identity.unattended || identity.sessionId != sessionId || head.revision != expectedRevision ||
            item.attachments != 0 || item.text.isBlank() || item.text.length > 32_000 ||
            hasPendingIntent() || loadBarrier() != null || chatRecoveryIdentity() != identity ||
            chatContext()?.modelRoute != item.modelRoute) return false
        return database.access {
            if (SessionComposerStore(database).followUps(sessionId).firstOrNull() != item) return@access false
            appendBatch(expectedRevision, listOf(message(Role.USER, textPart(item.text))), null, false,
                draft = ComposerConsumption(setOf(item.id), emptySet()))
            true
        }
    }

    @Synchronized fun appendChatInput(expectedRevision: Long, input: Message, identity: RunIdentity,
        draft: ComposerConsumption? = null, modelRoute: ChatModelRoute? = null, goalRound: GoalCheckpoint? = null) {
        ready()
        require(input.role == Role.USER && identity.sessionId == sessionId && identity.runId.isNotBlank())
        if (goalRound != null) require(goalRound.runId == identity.runId && input.taskEventId == goalRound.eventId &&
            !identity.unattended && goalRound.answerRevision == null && chatGoal()?.phase == GoalPhase.ACTIVE)
        require(identity.taskChainId == chatTaskChainId() && !hasPendingIntent())
        val context = requireNotNull(chatContext())
        val previous = chatRecoveryIdentity()
        val admission = if (previous != null) {
            require(previous.unattended == identity.unattended)
            null
        } else {
            require(loadAccounting(identity.taskChainId) == null && loadBarrier() == null &&
                loadCheckpoint()?.kind !in setOf("PAUSED", "CONTINUATION", "SUMMARY_RESERVED"))
            RunAccounting(sessionId, identity.taskChainId, identity.runId, 0, 0, identity.unattended)
        }
        val reason = "Input accepted; awaiting foreground admission"
        val acceptedResult = if (admission != null) RunResult(RunState.PAUSED, reason, admission.steps, admission.retries)
            else chatResult()?.copy(state = RunState.PAUSED, reason = reason)
        val changed = if (context.modelRoute == modelRoute) null else context.copy(modelRoute = modelRoute)
        appendBatch(expectedRevision, listOf(input), null, false, admission, acceptedResult, draft, changed, goalRound = goalRound)
    }

    /** Import a read-through prefix with one complete protocol transaction resident at a time.
     * All batches, context and recovery identity commit atomically in this fresh session. */
    @Synchronized fun appendChatFork(messages: List<Message>, identity: RunIdentity, context: ChatTaskContext,
        source: SqliteRunHistory? = null, editedInput: Boolean = false) {
        ready()
        require(!editedInput || context.priorMessageCount == messages.lastIndex)
        require(identity.sessionId == sessionId)
        require(identity.taskChainId == sessionId && context.taskChainId == sessionId && context.goal.isNotBlank())
        require(context.priorMessageCount in messages.indices && messages[context.priorMessageCount].role == Role.USER)
        require(!identity.unattended)
        val accounting = RunAccounting(sessionId, identity.taskChainId, identity.runId, 0, 0, false)
        importChatPrefix(messages, source, editedInput) {
            writeValue(accountingPath(identity.taskChainId), accounting)
            writeValue("chat-context", HistoryCodec.json.encodeToString(context))
            writeValue("chat-result", HistoryCodec.json.encodeToString(
                RunResult(RunState.PAUSED, "Fork accepted; awaiting foreground admission", 0, 0)))
        }
    }

    /** A completed reply is history only. The next user message will establish its own task. */
    @Synchronized fun appendReplyBranch(messages: List<Message>, source: SqliteRunHistory) {
        ready()
        val answer = messages.last()
        require(answer.role == Role.ASSISTANT && answer.parts.none { it is ContentPart.ToolCall })
        importChatPrefix(messages, source, editedInput = false) {}
    }

    private fun importChatPrefix(messages: List<Message>, source: SqliteRunHistory?, editedInput: Boolean,
        admit: () -> Unit) {
        require(source == null || source.database === database && source.sessionId != sessionId)
        require(head.revision == 0L && head.messageCount == 0L && !hasPendingIntent())
        var imported = head
        var preview: String? = null
        transaction("fork") {
            for (batch in chatForkBatches(messages)) {
                val value = HistoryBatch(sessionId = sessionId, revision = Math.addExact(imported.revision, 1),
                    previousHash = imported.hash, previousCount = imported.messageCount,
                    messages = batch.map(HistoryCodec::encodeMessage))
                // Count the actual escaped UTF-8 and framing, without allocating an encoded batch.
                var bytes = 0L
                val sink = object : OutputStream() {
                    override fun write(b: Int) {
                        if (++bytes > MAX_RUNTIME_BATCH_BYTES) throw HistoryViewLimitException()
                    }
                    override fun write(b: ByteArray, off: Int, len: Int) {
                        bytes += len
                        if (bytes > MAX_RUNTIME_BATCH_BYTES) throw HistoryViewLimitException()
                    }
                }
                HistoryFrameOutput(sink).apply { HistoryCodec.writeValue(value, this); finish() }
                val hash = hash(value)
                for (call in batch.flatMap { it.parts.filterIsInstance<ContentPart.ToolCall>() }) {
                    val path = callPath(call.binding.callId)
                    require(!hasValue(path)) { "Duplicate call identity" }
                    writeValue(path, CallLocation(call.binding.callId, value.revision, hash))
                }
                writeValue(batchPath(value.revision), value)
                if (preview == null) preview = batch.asSequence().filter { it.role == Role.USER }
                    .mapNotNull(::firstUserText).firstOrNull()
                imported = HistoryHead(sessionId = sessionId, revision = value.revision,
                    messageCount = Math.addExact(imported.messageCount, batch.size.toLong()), hash = hash)
            }
            require(imported.messageCount == messages.size.toLong())
            // Publish membership with the prefix. Never copy a drawer filter, a pending
            // run's directory, or a detached snapshot of the project's instructions.
            if (source != null) db.prepare("""UPDATE sessions SET group_id=(
                SELECT g.group_id FROM sessions s JOIN session_groups g ON g.group_id=s.group_id
                WHERE s.session_id=?) WHERE session_id=? AND revision=0""").use {
                it.bindText(1, source.sessionId); it.bindText(2, sessionId); it.step()
            }
            if (source != null) db.prepare("""INSERT INTO chat_reply_models(session_id,message_index,model)
                SELECT ?, message_index, model FROM chat_reply_models WHERE session_id=? AND message_index<?""").use {
                it.bindText(1, sessionId); it.bindText(2, source.sessionId); it.bindLong(3, imported.messageCount); it.step()
            }
            val now = System.currentTimeMillis()
            val retained = if (editedInput) imported.messageCount - 1 else imported.messageCount
            if (source != null) db.prepare("""INSERT INTO chat_message_times(session_id,message_index,sent_at)
                SELECT ?, message_index, sent_at FROM chat_message_times WHERE session_id=? AND message_index<?""").use {
                it.bindText(1, sessionId); it.bindText(2, source.sessionId); it.bindLong(3, retained); it.step()
            }
            if (editedInput) recordMessageTime(retained, now)
            db.prepare("UPDATE sessions SET revision=?, updated_at=? WHERE session_id=? AND revision=0").use {
                it.bindLong(1, imported.revision); it.bindLong(2, now); it.bindText(3, sessionId); it.step()
            }
            require(db.longValue("SELECT changes()") == 1L) { "Revision conflict" }
            writeValue("head", imported)
            preview?.let { writeValue(SESSION_PREVIEW_KEY, "1$it") }
            admit()
        }
        head = imported
        verifiedChainHead = null
        verifiedDigests.clear()
    }

    /** The loop selects this path only after the final model event has been validated. */
    @Synchronized internal fun appendChatAnswer(expectedRevision: Long, answer: Message, accounting: RunAccounting,
        rotateChain: Boolean, replyModel: String) {
        require(accounting.sessionId == sessionId && chatTaskChainId() == accounting.taskChainId)
        val barrier = loadBarrier()
        require(barrier == null || barrier.taskChainId == accounting.taskChainId && barrier.runId == accounting.runId)
        appendBatch(expectedRevision, listOf(answer), accounting, rotateChain, replyModel = replyModel)
    }

    @Synchronized internal fun appendChatStep(expectedRevision: Long, batch: List<Message>, replyModel: String) {
        appendBatch(expectedRevision, batch, null, false, replyModel = replyModel)
    }

    private fun appendBatch(expectedRevision: Long, messages: List<Message>, completion: RunAccounting?, rotateChain: Boolean,
        admission: RunAccounting? = null, acceptedResult: RunResult? = null, draft: ComposerConsumption? = null,
        updatedContext: ChatTaskContext? = null, replyModel: String? = null, goalRound: GoalCheckpoint? = null) {
        ready(); check(expectedRevision == head.revision) { "History changed during run" }
        val next = freezeMessages(messages)
        require(next.isNotEmpty()); validateHistory(next) // only the new, complete transaction
        if (draft != null) require(!SessionComposerStore(database).isSubmittedConsumed(sessionId, draft)) {
            "Composer draft already consumed"
        }
        val pending = if (hasValue(pendingPath())) read<StoredPending>(pendingPath()) else null
        if (pending != null) {
            require(pending.revision == head.revision && pending.sessionId == sessionId && next.size == 2 &&
                HistoryCodec.encodeMessage(next.first()) == pending.assistant) { "Pending step differs from append" }
        }
        val value = HistoryBatch(sessionId = sessionId, revision = Math.addExact(head.revision, 1),
            previousHash = head.hash, previousCount = head.messageCount, messages = next.map(HistoryCodec::encodeMessage))
        val hash = hash(value)
        val calls = next.flatMap { it.parts.filterIsInstance<ContentPart.ToolCall>() }.map { it.binding.callId }
        for (id in calls) {
            val path = callPath(id)
            if (hasValue(path)) {
                val location = read<CallLocation>(path)
                require(location.callId == id && location.revision > 0)
                throw IllegalArgumentException("Duplicate call identity")
            }
        }
        val newHead = HistoryHead(sessionId = sessionId, revision = value.revision,
            messageCount = Math.addExact(head.messageCount, next.size.toLong()), hash = hash)
        val firstText = if (database.access { sessionId in database.emptyComposers } || database.sessionPreviewValue(sessionId) == SESSION_PREVIEW_EMPTY)
            next.asSequence().filter { it.role == Role.USER }.mapNotNull(::firstUserText).firstOrNull() else null
        val completedGoal = completion?.let { finished -> goalCheckpoint()?.takeIf { it.runId == finished.runId } }
        val now = System.currentTimeMillis()
        transaction("append") {
            db.prepare("UPDATE sessions SET revision=?, updated_at=? WHERE session_id=? AND revision=?").use {
                it.bindLong(1, value.revision); it.bindLong(2, now); it.bindText(3, sessionId); it.bindLong(4, expectedRevision); it.step()
            }
            require(db.longValue("SELECT changes()") == 1L) { "Revision conflict" }
            next.forEachIndexed { index, message ->
                if (message.hasChatTime()) {
                    recordMessageTime(head.messageCount + index, now)
                }
            }
            // Publish even image-only chats in the same transaction as their first input and receipt.
            if (expectedRevision == 0L) {
                db.prepare("DELETE FROM assistant_draft WHERE session_id=?").use { it.bindText(1, sessionId); it.step() }
                db.prepare("DELETE FROM chat_drafts WHERE session_id=?").use { it.bindText(1, sessionId); it.step() }
            }
            writeValue(batchPath(value.revision), value)
            next.singleOrNull()?.taskEventId?.let { writeValue("last-task-event", it) }
            when {
                goalRound != null -> writeValue("goal-round-v1", HistoryCodec.json.encodeToString(goalRound))
                completedGoal != null -> writeValue("goal-round-v1", HistoryCodec.json.encodeToString(completedGoal.copy(answerRevision = value.revision)))
                acceptedResult != null -> deleteValue("goal-round-v1")
            }
            if (next.first().role == Role.ASSISTANT && pending == null) recordReplyModel(replyModel)
            for (id in calls) writeValue(callPath(id), CallLocation(id, value.revision, hash))
            writeValue("head", newHead)
            if (updatedContext != null) writeValue("chat-context", HistoryCodec.json.encodeToString(updatedContext))
            if (draft != null) SessionComposerStore(database).consumeInTransaction(sessionId, draft)
            if (firstText != null) writeValue(SESSION_PREVIEW_KEY, "1$firstText")
            if (admission != null) {
                writeValue(accountingPath(admission.taskChainId), admission)
            }
            if (acceptedResult != null) writeValue("chat-result", HistoryCodec.json.encodeToString(acceptedResult))
            if (completion != null) {
                writeValue(accountingPath(completion.taskChainId), completion)
                if (rotateChain) {
                    val successor = UUID.randomUUID().toString()
                    writeValue("chat-chain", successor)
                    writeValue("wake-completion", "${value.revision}:$successor:${completion.taskChainId}")
                    // A completed admitted chat has consumed its previous checkpoint. Keep the
                    // independently stored context view and reconciliation receipts.
                    deleteValue(checkpointPath())
                }
                if (loadBarrier() != null) deleteValue("execution")
            }
        }
        head = newHead
        lastAppendTime = now.takeIf { next.last().hasChatTime() }
        verifiedChainHead = null
        verifiedDigests.clear()
        if (pending != null) clearPending()
    }

    /** Call only after InvocationLedger.recoverColdStart. Never execute or re-submit a tool here.
     * Missing registrations are known unsubmitted because AgentRunLoop registers the entire frozen
     * step before execution. Existing terminal truth wins, including UNKNOWN and late-exit evidence.
     * A stale pending value after HEAD commit is verified and removed without a second history append.
     */
    /** Read-only host inspection. Missing rows still require ordinary cold reconciliation.
     * Does not grant approval, freeze aliases, submit workers or clear the pending transaction. */
    @Synchronized fun hasPendingIntent(): Boolean { ready(); return hasValue(pendingPath()) }

    @Synchronized fun pendingStep(ledger: InvocationLedger): PendingHistoryStep? {
        ready()
        if (!hasValue(pendingPath())) return null
        val p = read<StoredPending>(pendingPath())
        val assistant = validatePending(p)
        if (p.revision != head.revision) return null // committed stale pending uses recoverPending
        val records = assistant.parts.filterIsInstance<ContentPart.ToolCall>().mapIndexed { order, call ->
            val record = ledger.get(call.binding.callId) ?: return null
            require(record.input.binding == BindingValue.copyOf(call.binding) &&
                record.input.sessionId == sessionId && record.input.taskChainId == p.taskChainId &&
                record.input.runId == p.runId && record.input.stepId == p.stepId &&
                record.input.callOrder == order && record.input.argsJson == call.argsJson &&
                record.input.modelName == call.name && record.input.unattended == p.unattended)
            record
        }
        return PendingHistoryStep(RunIdentity(p.taskChainId, sessionId, p.runId, p.unattended), p.stepId, assistant, records, p.resultReader)
    }

    @Synchronized fun recoverPending(ledger: InvocationLedger): HistoryRecovery {
        ready()
        if (!hasValue(pendingPath())) return HistoryRecovery(false, false, emptyList())
        val p = read<StoredPending>(pendingPath())
        val assistant = validatePending(p)
        val calls = assistant.parts.filterIsInstance<ContentPart.ToolCall>()
        val alreadyCommitted = p.revision < head.revision
        // No new writes may bypass pending, so only one commit may have happened.
        if (alreadyCommitted) require(p.revision + 1 == head.revision)
        calls.forEachIndexed { order, call ->
            var r = ledger.get(call.binding.callId)
            if (r == null) {
                check(!alreadyCommitted) { "Committed step missing ledger record" }
                applyRecovery(ledger.recordUnsubmittedRecovery(InvocationInput(BindingValue.copyOf(call.binding),
                    p.taskChainId, sessionId, p.runId, p.stepId, order, call.argsJson, null, p.unattended,
                    Risk.READ, true, call.name)))
                r = requireNotNull(ledger.get(call.binding.callId))
            }
            require(r.input.binding == BindingValue.copyOf(call.binding) && r.input.sessionId == sessionId &&
                r.input.runId == p.runId && r.input.taskChainId == p.taskChainId && r.input.stepId == p.stepId &&
                r.input.callOrder == order && r.input.argsJson == call.argsJson && r.input.modelName == call.name)
            check(r.state != Status.RUNNING && r.instance?.state != InstanceState.UNCONFIRMED) { "Cold-recover ledger first" }
            if (!r.state.terminal) {
                check(r.instance == null && !alreadyCommitted)
                applyRecovery(ledger.cancel(r.callId))
            }
        }
        val ids = calls.map { it.binding.callId }
        val results = requireNotNull(ledger.resultsForStep(sessionId, p.runId, p.stepId, ids)) { "Incomplete ledger step" }
        if (alreadyCommitted) {
            // After a restart the ledger's text has been through UTF-8, but this batch kept the original.
            val committed = batch(cursor()).second.map { HistoryCodec.atLedgerPrecision(HistoryCodec.encodeMessage(it)) }
            val expected = listOf(p.assistant, HistoryCodec.encodeMessage(results))
            require(committed.size == expected.size && committed.zip(expected).all { (stored, current) ->
                HistoryCodec.agreesWithLedger(stored, current)
            }) {
                "Ledger/history disagreement"
            }
            clearPending()
        } else append(head.revision, listOf(assistant, results))
        val unresolved = ids.any { id ->
            val r = requireNotNull(ledger.get(id))
            r.recoveryPending || r.restartRequired
        }
        return HistoryRecovery(true, unresolved, ids)
     }
    private fun applyRecovery(m: Mutation) {
        check(m is Mutation.Applied || m is Mutation.AlreadyApplied) { "Ledger recovery failed: $m" }
    }
    private fun clearPending() = remove(pendingPath())
    private fun remove(name: String) = transaction(name) { deleteValue(name) }
    private fun deleteValue(name: String) {
        db.prepare("DELETE FROM history_values WHERE session_id=? AND name=?").use {
            it.bindText(1, sessionId); it.bindText(2, name); it.step()
        }
    }
    private fun <T> transaction(name: String, block: () -> T): T {
        try {
            val result = database.transaction {
                database.materializeComposerInTransaction(sessionId)
                point(name, HistoryWriteStage.AFTER_BEGIN)
                val result = block()
                if (name == "reconciliations") {
                    point(name, HistoryWriteStage.AFTER_CHUNK)
                    point(name, HistoryWriteStage.AFTER_VALUE)
                }
                point(name, HistoryWriteStage.BEFORE_COMMIT)
                result
            }
            point(name, HistoryWriteStage.AFTER_COMMIT)
            return result
        } catch (error: Throwable) {
            poisoned = true; database.poison()
            if (error is Exception) throw HistoryStorageException("History transaction failed: $name; reopen and recover", error)
            throw error
        }
    }
    private fun write(name: String, value: Any) = transaction(name) { writeValue(name, value) }
    private fun writeValue(name: String, value: Any) {
        db.prepare("DELETE FROM history_values WHERE session_id=? AND name=?").use {
            it.bindText(1, sessionId); it.bindText(2, name); it.step()
        }
        db.prepare("INSERT INTO history_values(session_id,name) VALUES(?,?)").use {
            it.bindText(1, sessionId); it.bindText(2, name); it.step()
        }
        db.prepare("INSERT INTO history_chunks(session_id,name,ordinal,bytes) VALUES(?,?,?,?)").use { statement ->
            val output = object : OutputStream() {
                val buffer = ByteArray(HISTORY_FRAME_BYTES)
                var used = 0
                var ordinal = 0L
                override fun write(b: Int) { buffer[used++] = b.toByte(); if (used == buffer.size) flush() }
                override fun write(b: ByteArray, off: Int, len: Int) {
                    var offset = off; var remaining = len
                    while (remaining > 0) {
                        val n = minOf(remaining, buffer.size - used)
                        b.copyInto(buffer, used, offset, offset + n); used += n; offset += n; remaining -= n
                        if (used == buffer.size) flush()
                    }
                }
                override fun flush() {
                    if (used == 0) return
                    statement.bindText(1, sessionId); statement.bindText(2, name); statement.bindLong(3, ordinal++)
                    statement.bindBlob(4, buffer.copyOf(used)); statement.step(); statement.reset()
                    bytesWritten += used; used = 0
                    point(name, HistoryWriteStage.AFTER_CHUNK)
                }
            }
            val framed = HistoryFrameOutput(output)
            HistoryCodec.writeValue(value, framed); framed.finish(); output.flush()
        }
        filesWritten++
        point(name, HistoryWriteStage.AFTER_VALUE)
    }
    private fun point(name: String, stage: HistoryWriteStage) = fault(HistoryWritePoint(name, stage))
    @Synchronized override fun close() {
        if (!closed) {
            check(!runActive && summarySpools == 0) { "Cannot close history with an active run or summary spool" }
            verifiedChainHead = null
            verifiedDigests.clear()
            closed = true
            if (!searchOnly) database.releaseSession(sessionId)
        }
    }
    companion object {
        /** Snapshot only the head under the database monitor. This reader never binds a writer,
         * touches scratch or escapes this method. searchBatch verifies each immutable transaction. */
        internal fun latestMatch(database: AgentDatabase, id: String, query: String,
            checkCancelled: () -> Unit): HistoryMatch? {
            val reader = database.access { SqliteRunHistory(database, id, {}, searchOnly = true) }
            return reader.use { it.findMessages(query, 1, false, checkCancelled).items.firstOrNull() }
        }

        /** Read a bounded committed transcript window without binding a session writer. */
        internal fun readTranscript(
            database: AgentDatabase,
            id: String,
            maxRawMessages: Int = 80,
            fromEnd: Boolean = true,
            aroundQuery: String? = null,
            checkCancelled: () -> Unit = {},
        ): TranscriptSlice {
            require(maxRawMessages in 1..400)
            val reader = database.access { SqliteRunHistory(database, id, {}, searchOnly = true) }
            return reader.use { history ->
                checkCancelled()
                val head = history.searchBoundary()
                val needle = aroundQuery?.trim()?.takeIf { it.isNotEmpty() }
                if (needle != null) {
                    val hit = history.findMessages(needle, 1, false, checkCancelled).items.firstOrNull()
                        ?: return@use TranscriptSlice(head.revision, head.messageCount, 0L, emptyList(), null)
                    val page = history.page(hit.contextEnd, maxRawMessages)
                    val startIndex = (page.totalMessages - page.messages.size).coerceAtLeast(0L)
                    return@use TranscriptSlice(head.revision, head.messageCount, startIndex, page.messages, hit.absoluteIndex)
                }
                if (fromEnd) {
                    val page = history.page(null, maxRawMessages)
                    val startIndex = (page.totalMessages - page.messages.size).coerceAtLeast(0L)
                    TranscriptSlice(head.revision, head.messageCount, startIndex, page.messages, null)
                } else {
                    val collected = mutableListOf<Message>()
                    history.scanExportBatches { batch ->
                        checkCancelled()
                        val remaining = maxRawMessages - collected.size
                        if (remaining > 0) collected.addAll(batch.take(remaining))
                        collected.size < maxRawMessages
                    }
                    TranscriptSlice(head.revision, head.messageCount, 0L, collected, null)
                }
            }
        }

        private const val EMPTY_HASH = "ROOT"
        private fun digest(bytes: ByteArray) = MessageDigest.getInstance("SHA-256").digest(bytes)
            .toHexString()
        private fun hash(batch: HistoryBatch): String {
            val digest = MessageDigest.getInstance("SHA-256")
            val sink = object : OutputStream() {
                override fun write(b: Int) { digest.update(b.toByte()) }
                override fun write(b: ByteArray, off: Int, len: Int) { digest.update(b, off, len) }
            }
            HistoryCodec.writeValue(batch, sink)
            return digest.digest().toHexString()
        }
        /** Idempotent creation: a crash before COMMIT leaves no session; after it, retry opens
         * the existing session without resetting its revision, pending work, or checkpoints. */
        fun create(database: AgentDatabase, sessionId: String = UUID.randomUUID().toString(),
                   fault: (HistoryWritePoint) -> Unit = {}): SqliteRunHistory =
            createHistory(database, sessionId, null, fault)

        /** Reuse a single draft across Activity lifetimes without selecting a chat or opening a second handle. */
        fun assistantDraftId(database: AgentDatabase): String = database.access {
            SessionMetadataStore(database).assistantDraft() ?: createHistory(database,
                "${System.currentTimeMillis()}-${UUID.randomUUID()}", null, {}, assistantDraft = true).use { it.sessionId }
        }

        /** Insert the child and the parent link together. Neither can become visible by itself. */
        fun createDelegated(database: AgentDatabase, parentId: String): SqliteRunHistory =
            createHistory(database, UUID.randomUUID().toString(), parentId, {})

        internal fun createArchived(database: AgentDatabase, sessionId: String, archive: TaskArchiveKey) =
            createHistory(database, sessionId, null, {}, archive)

        /** Reopen a child only after checking its immutable parent link while acquiring the handle. */
        fun openDelegated(database: AgentDatabase, parentId: String, sessionId: String): SqliteRunHistory = database.access {
            require(parentId.isNotBlank() && sessionId.isNotBlank())
            val linked = database.connection.prepare(
                "SELECT 1 FROM delegated_sessions WHERE session_id=? AND parent_id=?"
            ).use { query -> query.bindText(1, sessionId); query.bindText(2, parentId); query.step() }
            require(linked) { "Delegated session does not belong to this parent" }
            database.bindSession(sessionId)
            try { SqliteRunHistory(database, sessionId, {}) }
            catch (error: Throwable) { database.releaseSession(sessionId); throw error }
        }

        internal fun insertEmptyHistory(database: AgentDatabase, sessionId: String, fault: (HistoryWritePoint) -> Unit) {
            database.connection.prepare("INSERT INTO sessions(session_id,revision) VALUES(?,0)").use {
                it.bindText(1, sessionId); it.step()
            }
            val head = HistoryHead(sessionId = sessionId, revision = 0, messageCount = 0, hash = EMPTY_HASH)
            for ((name, initial) in listOf("head" to head, SESSION_PREVIEW_KEY to SESSION_PREVIEW_EMPTY)) {
                val out = java.io.ByteArrayOutputStream()
                HistoryFrameOutput(out).apply { HistoryCodec.writeValue(initial, this); finish() }
                database.connection.prepare("INSERT INTO history_values(session_id,name) VALUES(?,?)").use {
                    it.bindText(1, sessionId); it.bindText(2, name); it.step()
                }
                database.connection.prepare("INSERT INTO history_chunks(session_id,name,ordinal,bytes) VALUES(?,?,?,?)").use {
                    val bytes = out.toByteArray()
                    var offset = 0
                    while (offset < bytes.size) {
                        val end = minOf(offset + HISTORY_FRAME_BYTES, bytes.size)
                        it.bindText(1, sessionId); it.bindText(2, name); it.bindLong(3, (offset / HISTORY_FRAME_BYTES).toLong())
                        it.bindBlob(4, bytes.copyOfRange(offset, end)); it.step(); it.reset(); offset = end
                        fault(HistoryWritePoint("create", HistoryWriteStage.AFTER_CHUNK))
                    }
                }
            }
        }

        private fun createHistory(database: AgentDatabase, sessionId: String, parentId: String?,
            fault: (HistoryWritePoint) -> Unit, archive: TaskArchiveKey? = null, assistantDraft: Boolean = false): SqliteRunHistory {
            database.bindSession(sessionId)
            try {
                database.access {
                    database.summaryDirectory(sessionId) // reject unsafe scratch paths before bootstrap writes
                    val exists = database.connection.prepare("SELECT 1 FROM sessions WHERE session_id=?").use {
                        it.bindText(1, sessionId); it.step()
                    }
                    check(sessionId !in database.emptyComposers)
                    if (archive != null || assistantDraft) require(!exists && parentId == null)
                    if (parentId != null) {
                        require(!exists && parentId.isNotBlank())
                        require(database.connection.prepare("""SELECT 1 FROM sessions WHERE session_id=?
                            AND session_id NOT IN (SELECT session_id FROM delegated_sessions)""").use {
                            it.bindText(1, parentId); it.step()
                        }) { "Parent chat unavailable" }
                    }
                    if (!exists) {
                        // Bootstrap uses the same streaming writer as later updates, without reading HEAD.
                        database.transaction {
                            fault(HistoryWritePoint("create", HistoryWriteStage.AFTER_BEGIN))
                            insertEmptyHistory(database, sessionId, fault)
                            if (assistantDraft) database.connection.prepare(
                                "INSERT INTO assistant_draft(slot,session_id) VALUES(1,?)"
                            ).use { it.bindText(1, sessionId); it.step() }
                            if (archive != null) archive.insert(database.connection, sessionId)
                            if (parentId != null) database.connection.prepare(
                                "INSERT INTO delegated_sessions(session_id,parent_id) VALUES(?,?)"
                            ).use {
                                it.bindText(1, sessionId); it.bindText(2, parentId); it.step()
                            }
                            fault(HistoryWritePoint("create", HistoryWriteStage.AFTER_VALUE))
                            fault(HistoryWritePoint("create", HistoryWriteStage.BEFORE_COMMIT))
                        }
                        try { fault(HistoryWritePoint("create", HistoryWriteStage.AFTER_COMMIT)) }
                        catch (error: Throwable) { database.poison(); throw error }
                    }
                }
                return SqliteRunHistory(database, sessionId, fault)
            } catch (error: Throwable) { database.releaseSession(sessionId); throw error }
        }
        fun open(database: AgentDatabase, sessionId: String,
                 fault: (HistoryWritePoint) -> Unit = {}): SqliteRunHistory {
            database.bindSession(sessionId)
            try { return SqliteRunHistory(database, sessionId, fault) }
            catch (error: Throwable) { database.releaseSession(sessionId); throw error }
        }
    }
}
