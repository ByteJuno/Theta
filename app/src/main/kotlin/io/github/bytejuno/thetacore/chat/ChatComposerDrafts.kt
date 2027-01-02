package io.github.bytejuno.thetacore.chat

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.Saver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import io.github.bytejuno.thetacore.R
import io.github.bytejuno.thetacore.agent.ledger.ComposerConsumption
import io.github.bytejuno.thetacore.agent.ledger.ComposerDocument
import io.github.bytejuno.thetacore.agent.ledger.ComposerImage
import io.github.bytejuno.thetacore.agent.ledger.ComposerSnapshot
import io.github.bytejuno.thetacore.agent.ledger.SessionComposerStore
import java.util.UUID
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.withContext

internal data class DraftIdentitySnapshot(val sessionId: String, val textVersion: String, val imageIds: List<String>, val documentIds: List<String> = emptyList())

internal class ChatComposerDraft(
    text: String = "",
    version: String = UUID.randomUUID().toString(),
    private val onAcknowledge: ((ChatDraftReceipt) -> Unit)? = null,
) {
    var input by mutableStateOf(text)
    var textVersion by mutableStateOf(version)
    var images by mutableStateOf(emptyList<PendingUserImage>())
    var documents by mutableStateOf(emptyList<ComposerDocument>())
    private var pickerImporting by mutableStateOf(false)
    var entryImporting by mutableStateOf(false)
    var transferring by mutableStateOf(false)
    private var clearedDuringTransfer: Pair<String, String>? = null

    // Another window can reconcile the consumed source between SQLite commit and UI
    // publication. Only that exact version change is part of the transfer, never an edit.
    fun rotateConsumedVersion(): String {
        val fresh = UUID.randomUUID().toString()
        clearedDuringTransfer = if (transferring) textVersion to fresh else null
        textVersion = fresh
        return fresh
    }

    fun acceptsQueueResult(source: String): Boolean = textVersion == source ||
        transferring && clearedDuringTransfer?.let { (old, fresh) -> source == old && textVersion == fresh } == true

    var importing: Boolean
        get() = pickerImporting || entryImporting || transferring
        set(value) { pickerImporting = value }
    var error by mutableStateOf<Int?>(null)
    // This is a proposal, not an accepted edit. Neither checkpoints nor send receipts own it.
    var review by mutableStateOf<ComposerTextReview?>(null)
        private set

    fun edit(text: String) {
        if (text.length > COMPOSER_TEXT_LIMIT) {
            if (review == null) review = ComposerTextReview(textVersion, input, text)
        } else if (input != text) {
            input = text
            textVersion = UUID.randomUUID().toString()
        }
    }

    fun dismissReview(expected: ComposerTextReview) {
        if (review === expected) review = null
    }

    fun applyReview(expected: ComposerTextReview, asDocument: Boolean): Boolean {
        if (!expected.canApplyTo(this, asDocument)) return false
        if (asDocument) documents = documents + expected.document()
        edit(if (asDocument) "" else expected.text)
        review = null
        return true
    }

    fun acknowledge(receipt: ChatDraftReceipt) {
        val handler = onAcknowledge
        if (handler != null) handler(receipt)
        else {
            if (receipt.clearsText(textVersion)) input = ""
            images = receipt.remaining(images)
            documents = documents.filterNot { receipt.clearsDocument(it.id) }
        }
    }
}

internal fun ChatComposerDraft.snapshot() = ComposerSnapshot(textVersion, input,
    images.map { ComposerImage(it.localId, it.mimeType, it.bytes) }, documents)

internal class ChatComposerDrafts(private val store: () -> SessionComposerStore?) {
    private val sessions = mutableMapOf<String?, ChatComposerDraft>()
    private val users = mutableMapOf<ChatComposerDraft, Int>()
    private data class SavedParts(val version: String, val emptyText: Boolean, val imageIds: List<String>, val documentIds: List<String> = emptyList())
    private val saved = mutableMapOf<String?, SavedParts>()

    // Only the immutable write and its result cross threads. Main and quick entry
    // share these maps on the UI thread. A receipt or import can finish a pending write
    // synchronously, even if its IO coroutine has not yet resumed on the UI thread.
    private class PendingSave(val identity: SavedParts, write: () -> Unit) {
        private val result = lazy { runCatching(write) }
        fun commit() = result.value.getOrThrow()
        val committed get() = result.isInitialized() && result.value.isSuccess
    }
    private val pending = mutableMapOf<String, PendingSave>()

    private fun flush(id: String) {
        val task = pending.remove(id) ?: return
        task.commit()
        saved[id] = task.identity
    }

    private fun createDraft(id: String?, text: String, version: String) = ChatComposerDraft(
        text,
        version,
        id?.let { sessionId -> { receipt -> reconcile(sessionId, receipt) } },
    )

    operator fun get(id: String?): ChatComposerDraft {
        sessions[id]?.let { return it }
        val activeStore = id?.let { requireNotNull(store()) }
        if (id != null && activeStore != null && activeStore.isSessionDeleted(id)) {
            return ChatComposerDraft()
        }
        val row = id?.let { requireNotNull(activeStore).read(it) }
        return createDraft(id, row?.text.orEmpty(), row?.version ?: UUID.randomUUID().toString()).apply {
            images = row?.images.orEmpty().map { PendingUserImage(it.id, it.mime, it.bytes) }
            documents = row?.documents.orEmpty()
            sessions[id] = this
            saved[id] = identity()
        }
    }

    fun isLiveDraft(id: String?, draft: ChatComposerDraft): Boolean = sessions[id] === draft

    // The main page and an assistant can display the same editor. A photo decode may
    // also outlive the page that launched it. Drop only an unused, untouched editor.
    fun retain(id: String?, draft: ChatComposerDraft): java.io.Closeable {
        users[draft] = (users[draft] ?: 0) + 1
        var closed = false
        return java.io.Closeable {
            if (closed) return@Closeable
            closed = true
            val remaining = users.getValue(draft) - 1
            if (remaining > 0) {
                users[draft] = remaining
            } else {
                users.remove(draft)
                if (id != null && isLiveDraft(id, draft) && !draft.importing && draft.error == null && draft.review == null &&
                    draft.input.isEmpty() && draft.images.isEmpty() && draft.documents.isEmpty() &&
                    id !in pending && saved[id] == draft.identity() && store()?.isTransientComposer(id) == true) {
                    sessions.remove(id)
                    saved.remove(id)
                }
            }
        }
    }

    fun sharedImportSession(requestId: String): String? = requireNotNull(store()).sharedImportSession(requestId)

    fun commitSharedImport(id: String, requestId: String, draft: ChatComposerDraft,
        text: String, images: List<PendingUserImage>, documents: List<ComposerDocument>) {
        check(isLiveDraft(id, draft))
        flush(id)
        val version = UUID.randomUUID().toString()
        val snapshot = ComposerSnapshot(version, text, images.map { ComposerImage(it.localId, it.mimeType, it.bytes) }, documents)
        val baseline = saved[id]
        val activeStore = requireNotNull(store())
        check(activeStore.saveSharedImport(id, requestId, snapshot,
            baseline?.imageIds.orEmpty(), baseline?.documentIds.orEmpty(), draft.textVersion))
        // No suspension or observable draft mutation before the durable import commits.
        val committed = activeStore.read(id)
        draft.input = committed.text
        draft.textVersion = requireNotNull(committed.version)
        draft.images = committed.images.map { PendingUserImage(it.id, it.mime, it.bytes) }
        draft.documents = committed.documents
        saved[id] = draft.identity()
    }

    // A restored Activity can receive its picker result before chat initialization completes.
    suspend fun pickerTarget(id: String?, openStore: suspend () -> Unit): ChatComposerDraft? {
        if (id == null) return null
        if (store() == null) openStore()
        if (store() == null) return null
        return this[id].takeIf { isLiveDraft(id, it) }
    }

    fun refreshDocuments(id: String) {
        val draft = sessions[id] ?: return
        checkpoint()
        draft.documents = store()?.read(id)?.documents.orEmpty()
        saved[id] = draft.identity()
    }

    /** After an atomic transfer, refresh the same shared draft object in both windows. */
    fun applyQueueTransfer(id: String, draft: ChatComposerDraft, source: DraftIdentitySnapshot, committed: ComposerSnapshot) {
        if (!isLiveDraft(id, draft)) return
        val version = committed.version ?: UUID.randomUUID().toString()
        if (draft.acceptsQueueResult(source.textVersion)) {
            draft.input = committed.text
            draft.textVersion = version
        }
        val existing = draft.images.associateBy { it.localId }
        draft.images = committed.images.map { existing[it.id] ?: PendingUserImage(it.id, it.mime, it.bytes) }
        draft.documents = committed.documents
        saved[id] = SavedParts(version, committed.text.isEmpty(), committed.images.map { it.id }, committed.documents.map { it.id })
        draft.error = null
    }

    fun hasCachedDraft(id: String): Boolean = id in sessions || id in saved

    fun cachedSessionIds(): Set<String> = (sessions.keys + saved.keys).filterNotNull().toSet()

    fun evict(id: String) {
        pending.remove(id)
        sessions.remove(id)?.let { draft ->
            draft.review?.let(draft::dismissReview)
            draft.input = ""
            draft.images = emptyList()
            draft.documents = emptyList()
            draft.error = null
        }
        saved.remove(id)
    }

    fun evictDeleted(deletedIds: Set<String>) {
        deletedIds.forEach(::evict)
    }

    fun readDeleted(ids: Collection<String>): Set<String> {
        if (ids.isEmpty()) return emptySet()
        return store()?.deletedSessions(ids).orEmpty()
    }

    fun pruneDeleted() {
        val ids = cachedSessionIds()
        if (ids.isNotEmpty()) evictDeleted(readDeleted(ids))
    }

    // Empty text after acknowledgment can have the same receipt version as the submitted text.
    private fun ChatComposerDraft.identity() =
        SavedParts(textVersion, input.isEmpty(), images.map { it.localId }, documents.map { it.id })

    internal data class PendingSendReceipt(
        val receipt: ChatDraftReceipt,
        val pendingFlush: (() -> Unit)?,
    )

    internal class PendingFlushes(
        val commitAll: () -> Unit,
        internal val markCommitted: () -> Unit,
    )

    internal fun collectPendingFlushes(ids: Collection<String>): PendingFlushes {
        val tasks = ids.mapNotNull { id -> pending[id]?.let { id to it } }
        return PendingFlushes(
            commitAll = { tasks.forEach { (_, task) -> task.commit() } },
            markCommitted = {
                tasks.forEach { (id, task) ->
                    if (pending[id] === task && task.committed) {
                        pending.remove(id)
                        saved[id] = task.identity
                    }
                }
            },
        )
    }

    internal fun markFlushed(flushes: PendingFlushes) {
        flushes.markCommitted()
    }

    fun receipt(id: String): ChatDraftReceipt {
        val draft = this[id]
        flush(id)
        val baseline = saved[id]
        return ChatDraftReceipt(id, draft.textVersion, draft.images.map { it.localId }.toSet(),
            baseline?.version, baseline?.imageIds.orEmpty(), draft.documents.map { it.id }.toSet(), baseline?.documentIds.orEmpty())
    }

    /** Builds a send receipt without performing a synchronous SQLite flush on the UI thread. */
    fun receiptForSend(id: String): PendingSendReceipt {
        val draft = this[id]
        val task = pending[id]
        val baseline: SavedParts?
        val pendingFlush: (() -> Unit)?
        when {
            task != null && task.committed -> {
                pending.remove(id)
                saved[id] = task.identity
                baseline = task.identity
                pendingFlush = null
            }
            task != null -> {
                baseline = task.identity
                pendingFlush = { task.commit() }
            }
            else -> {
                baseline = saved[id]
                pendingFlush = null
            }
        }
        val receipt = ChatDraftReceipt(
            id,
            draft.textVersion,
            draft.images.map { it.localId }.toSet(),
            baseline?.version,
            baseline?.imageIds.orEmpty(),
            draft.documents.map { it.id }.toSet(),
            baseline?.documentIds.orEmpty(),
        )
        return PendingSendReceipt(receipt, pendingFlush)
    }

    fun identities(ids: Collection<String>): List<DraftIdentitySnapshot> = ids.mapNotNull { id ->
        val draft = sessions[id] ?: return@mapNotNull null
        DraftIdentitySnapshot(id, draft.textVersion, draft.images.map { it.localId }, draft.documents.map { it.id })
    }

    fun readConsumed(snapshots: List<DraftIdentitySnapshot>): Map<String, ComposerConsumption> {
        val activeStore = store() ?: return emptyMap()
        return snapshots.associate { it.sessionId to activeStore.consumed(it.sessionId, it.textVersion, it.imageIds, it.documentIds) }
    }

    fun applyConsumed(
        consumed: Map<String, ComposerConsumption>,
        receipt: ChatDraftReceipt? = null,
        flushPending: Boolean = true,
    ) {
        val ids = buildSet {
            addAll(consumed.keys)
            if (receipt != null && receipt.sessionId in sessions) add(receipt.sessionId)
        }
        for (id in ids) {
            val draft = sessions[id] ?: continue
            val dbConsumed = consumed[id]
            val matchingReceipt = receipt?.takeIf { it.sessionId == id }
            if (flushPending && (matchingReceipt != null || !dbConsumed?.versions.isNullOrEmpty() ||
                !dbConsumed?.imageIds.isNullOrEmpty() || !dbConsumed?.documentIds.isNullOrEmpty())) flush(id)
            val textConsumedInDb = dbConsumed != null && draft.textVersion in dbConsumed.versions
            val textClearedByReceipt = matchingReceipt != null && matchingReceipt.clearsText(draft.textVersion)
            if (textConsumedInDb || textClearedByReceipt) {
                draft.input = ""
                if (textConsumedInDb) {
                    val fresh = draft.rotateConsumedVersion()
                    val baseline = saved[id]
                    saved[id] = baseline?.copy(version = fresh, emptyText = true) ?: SavedParts(fresh, true, emptyList())
                }
            }
            val dbDocuments = dbConsumed?.documentIds.orEmpty()
            draft.documents = draft.documents.filterNot { it.id in dbDocuments || matchingReceipt?.clearsDocument(it.id) == true }
            if (dbDocuments.isNotEmpty()) saved[id]?.let { baseline ->
                saved[id] = baseline.copy(documentIds = baseline.documentIds.filterNot { it in dbDocuments })
            }
            val dbImages = dbConsumed?.imageIds.orEmpty()
            if (dbImages.isNotEmpty() || matchingReceipt != null) {
                draft.images = draft.images.filterNot { img ->
                    img.localId in dbImages || (matchingReceipt != null && matchingReceipt.clearsImage(img.localId))
                }
                if (dbImages.isNotEmpty()) {
                    saved[id]?.let { baseline ->
                        saved[id] = baseline.copy(imageIds = baseline.imageIds.filterNot { it in dbImages })
                    }
                }
            }
        }
    }

    fun reconcile(id: String?, receipt: ChatDraftReceipt? = null) {
        pruneDeleted()
        val targets = buildSet {
            if (id != null && id in sessions) add(id)
            if (receipt != null && receipt.sessionId in sessions) add(receipt.sessionId)
        }
        if (targets.isEmpty()) return
        val snapshots = identities(targets)
        applyConsumed(readConsumed(snapshots), receipt)
    }

    private fun prepareSave(id: String, draft: ChatComposerDraft): PendingSave? {
        if (!isLiveDraft(id, draft)) return null
        flush(id)
        val identity = draft.identity()
        val baseline = saved[id]
        if (identity == baseline) return null
        val textChanged = baseline?.version != identity.version || baseline.emptyText != identity.emptyText
        val activeStore = requireNotNull(store())
        val snapshot = draft.snapshot()
        return PendingSave(identity) {
            activeStore.save(id, snapshot, baseline?.imageIds.orEmpty(), textChanged, baseline?.documentIds.orEmpty())
        }
    }

    suspend fun autosave(id: String, draft: ChatComposerDraft) {
        if (draft.importing) return
        saveInBackground(id, draft)
    }

    suspend fun saveInBackground(id: String, draft: ChatComposerDraft) {
        val task = prepareSave(id, draft) ?: return
        pending[id] = task
        try {
            withContext(Dispatchers.IO) { task.commit() }
        } finally {
            // The effect can be cancelled after SQLite commits. Publish that baseline
            // before comparing a later edit, including removal of the last attachment.
            if (pending[id] === task) {
                pending.remove(id)
                if (task.committed) saved[id] = task.identity
            }
        }
    }

    fun checkpointSession(id: String, draft: ChatComposerDraft) {
        val task = prepareSave(id, draft) ?: return
        task.commit()
        saved[id] = task.identity
    }

    fun checkpoint(): Int {
        pruneDeleted()
        for ((id, draft) in sessions) {
            if (id != null) checkpointSession(id, draft)
        }
        return 1
    }

    companion object {
        fun saver(store: () -> SessionComposerStore?) = Saver<ChatComposerDrafts, Any>(
            save = { it.checkpoint() },
            restore = { value -> ChatComposerDrafts(store).apply {
                // Earlier versions saved flattened (session, text, version) triples.
                if (value is List<*>) value.filterIsInstance<String>().chunked(3).forEach {
                    if (it.size == 3) sessions[it[0]] = createDraft(it[0], it[1], it[2])
                }
            } },
        )
    }
}

@Composable
internal fun AutoSaveChatDraft(drafts: ChatComposerDrafts, id: String?, draft: ChatComposerDraft) {
    if (id == null) return
    DisposableEffect(drafts, id, draft) {
        val window = drafts.retain(id, draft)
        onDispose {
            try {
                drafts.checkpointSession(id, draft)
            } catch (_: Exception) {
                if (drafts.isLiveDraft(id, draft)) draft.error = R.string.chat_draft_save_failed
            } finally {
                // A replacement composition may already have read this object but not
                // yet attached its effect. Finish the current UI transaction first.
                android.os.Handler(android.os.Looper.getMainLooper()).post { window.close() }
            }
        }
    }
    LaunchedEffect(drafts, id, draft, draft.textVersion, draft.input.isEmpty(), draft.images, draft.documents, draft.importing) {
        delay(500)
        try {
            drafts.autosave(id, draft)
            if (draft.error == R.string.chat_draft_save_failed) draft.error = null
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            if (drafts.isLiveDraft(id, draft)) draft.error = R.string.chat_draft_save_failed
        }
    }
}

private data class DraftSyncKey(
    val sessionId: String?,
    val acceptedMessages: Long,
    val acceptedDraft: ChatDraftReceipt?,
    val draftSync: Long,
)

internal suspend fun reconcileDraftsAsync(
    drafts: ChatComposerDrafts,
    currentId: String?,
    receipt: ChatDraftReceipt?,
) {
    val cached = drafts.cachedSessionIds()
    val targets = buildSet {
        if (currentId != null && currentId in cached) add(currentId)
        if (receipt != null && receipt.sessionId in cached) add(receipt.sessionId)
    }
    if (cached.isEmpty() && targets.isEmpty()) return
    val snapshots = drafts.identities(targets)
    val flushes = drafts.collectPendingFlushes(targets)
    val (deleted, consumed) = withContext(Dispatchers.IO) {
        flushes.commitAll()
        drafts.readDeleted(cached) to drafts.readConsumed(snapshots)
    }
    drafts.markFlushed(flushes)
    drafts.evictDeleted(deleted)
    drafts.applyConsumed(consumed, receipt, flushPending = false)
}

@Composable
internal fun rememberChatComposerDrafts(owner: ChatSessionOwner): ChatComposerDrafts {
    // All host Activities edit the same objects. Separate caches can overwrite one another
    // when a quick entry expands into an already-created main Activity.
    val drafts = rememberSaveable(owner, saver = Saver<ChatComposerDrafts, Int>(
        save = { it.checkpoint() }, restore = { owner.composerDrafts },
    )) { owner.composerDrafts }
    val lifecycle = androidx.lifecycle.compose.LocalLifecycleOwner.current.lifecycle
    DisposableEffect(lifecycle, drafts) {
        val observer = androidx.lifecycle.LifecycleEventObserver { _, event ->
            if (event == androidx.lifecycle.Lifecycle.Event.ON_STOP) drafts.checkpoint()
        }
        lifecycle.addObserver(observer)
        onDispose { lifecycle.removeObserver(observer); drafts.checkpoint() }
    }
    LaunchedEffect(owner, drafts) {
        owner.state
            .map { DraftSyncKey(it.sessionId, it.acceptedMessages, it.acceptedDraft, it.draftSync) }
            .distinctUntilChanged()
            .collect { key ->
                reconcileDraftsAsync(drafts, key.sessionId, key.acceptedDraft)
            }
    }
    return drafts
}
