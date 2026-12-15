package io.github.bytejuno.thetacore.agent.ledger

import java.io.Closeable

/** Only the bound coordinator receives this capability. A batch must never fall back to a loop. */
internal fun interface SessionDeletion : (String) -> Unit {
    fun deleteTogether(ids: Set<String>)
    override fun invoke(id: String) = deleteTogether(setOf(id))
}

/** Single writer for the entire host. Reads return detached values; save is revision CAS.
 * Any ambiguous acknowledgement MUST suspend all writes/claims until reopen and cold recovery.
 */
interface InvocationStore : Closeable {
    /** Exactly one coordinator may attach. Only it receives the session deletion operation, if supported. */
    fun bindCoordinator(): ((String) -> Unit)?
    /** Admission health, independent of cached projections and SQL writes. Throw StoreException
     * when the shared owner is closed/uncertain. This does not revoke already executing effects. */
    fun checkAdmission() {}
    fun isSessionDeleted(sessionId: String): Boolean = false
    /** Host-owned child histories removed in the same transaction as their parent. */
    fun delegatedSessions(parentId: String): Set<String> = emptySet()
    fun records(): List<InvocationRecord>
    fun save(record: InvocationRecord, expectedRevision: Long?)
    /** Atomically commit full contents and their record references under the same writer ownership. */
    fun saveWithBlobs(record: InvocationRecord, expectedRevision: Long?, blobs: List<BlobWrite>) {
        check(blobs.isEmpty()) { "Store does not support blobs" }
        save(record, expectedRevision)
    }
    fun readBlob(ref: BlobRef, offset: Long, limit: Int): ByteArray = error("Store does not support blobs")
    fun readDocumentBlob(sessionId: String, id: String, offset: Long, limit: Int): Pair<BlobRef, ByteArray>? = null
    fun readAnyDocumentBlob(id: String, offset: Long, limit: Int): Pair<BlobRef, ByteArray>? = null
    /** Legacy chat attachments retain their original non-ledger reference IDs. */
    fun readUserImageBlob(id: String): Pair<io.github.bytejuno.thetacore.agent.protocol.BlobRef, ByteArray>? = null
    /** Durable per-run frozen tool catalog store, when supported by the backing database. */
    fun runCatalogStore(): RunCatalogStore? = null
}
class StoreException(message: String, val uncertain: Boolean = false, cause: Throwable? = null) :
    RuntimeException(message, cause)
