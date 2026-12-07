package io.github.bytejuno.thetacore.plugin

import io.github.bytejuno.thetacore.sdk.protocol.BlobRef
import io.github.bytejuno.thetacore.sdk.protocol.BlobStore
import io.github.bytejuno.thetacore.sdk.protocol.blobRef
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.InputStream
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** SDK view of the host's existing AndroidX SQLite chunk store and verified shared read path. */
internal class HostBlobStore(
    private val serviceProvider: suspend () -> HostToolExecutionService,
    private val maxBlobBytes: Long = MAX_SHARED_BLOB_BYTES,
) : BlobStore {
    override suspend fun put(mimeType: String, data: InputStream): BlobRef = withContext(Dispatchers.IO) {
        val cleanMime = mimeType.trim()
        require(cleanMime.isNotBlank() && cleanMime.length <= 128 && cleanMime.none { it < ' ' || it.isISOControl() })
        val out = ByteArrayOutputStream()
        val buffer = ByteArray(8192)
        while (true) {
            val count = data.read(buffer)
            if (count < 0) break
            require(out.size().toLong() + count <= maxBlobBytes) { "Blob exceeds maximum size" }
            out.write(buffer, 0, count)
        }
        val service = serviceProvider()
        service.catalog.gate.withGate {
            val store = requireNotNull(service.sessionStore)
            store.checkAdmission()
            val ref = store.documentBlobs.putShared(out.toByteArray(), cleanMime)
            blobRef(ref.id, ref.mimeType, ref.sizeBytes)
        }
    }

    override suspend fun open(ref: BlobRef): InputStream = withContext(Dispatchers.IO) {
        val service = serviceProvider()
        service.ledger.readSharedUserImage(ref.id)?.let { (stored, bytes) ->
            require(stored.mimeType == ref.mimeType && stored.sizeBytes == ref.sizeBytes && stored.sizeBytes <= maxBlobBytes) {
                "Blob reference metadata mismatch"
            }
            return@withContext ByteArrayInputStream(bytes)
        }
        val out = ByteArrayOutputStream()
        var offset = 0L
        do {
            val (stored, bytes) = service.ledger.readSharedContent(ref.id, offset)
            require(stored.mimeType == ref.mimeType && stored.sizeBytes == ref.sizeBytes && stored.sizeBytes <= maxBlobBytes) {
                "Blob reference metadata mismatch"
            }
            check(bytes.isNotEmpty() || offset == stored.sizeBytes)
            out.write(bytes)
            offset += bytes.size
        } while (offset < ref.sizeBytes)
        ByteArrayInputStream(out.toByteArray())
    }

    companion object { const val MAX_SHARED_BLOB_BYTES = 16L * 1024 * 1024 }
}

internal fun sharedBlobBytes(service: HostToolExecutionService, id: String): ByteArray? = try {
    service.ledger.readSharedUserImage(id)?.second ?: sharedChunkedBlobBytes(service, id)
} catch (_: io.github.bytejuno.thetacore.agent.ledger.BlobReadException) { null }

private fun sharedChunkedBlobBytes(service: HostToolExecutionService, id: String): ByteArray {
    val out = ByteArrayOutputStream()
    var offset = 0L
    do {
        val (ref, bytes) = service.ledger.readSharedContent(id, offset)
        require(ref.sizeBytes <= HostBlobStore.MAX_SHARED_BLOB_BYTES)
        check(bytes.isNotEmpty() || offset == ref.sizeBytes)
        out.write(bytes)
        offset += bytes.size
        val size = ref.sizeBytes
    } while (offset < size)
    return out.toByteArray()
}
