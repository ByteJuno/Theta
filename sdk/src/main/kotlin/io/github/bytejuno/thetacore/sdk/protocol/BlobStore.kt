package io.github.bytejuno.thetacore.sdk.protocol

import java.io.InputStream

/** Reference to an immutable binary/text payload stored in the shared host [BlobStore]. */
interface BlobRef {
    val id: String
    val mimeType: String
    val sizeBytes: Long
}

private val SDK_BLOB_ID_REGEX = Regex("[A-Za-z0-9._-]{1,128}")

/** Factory function for [BlobRef] without exposing a binary-incompatible concrete constructor. */
fun blobRef(id: String, mimeType: String, sizeBytes: Long): BlobRef {
    require(SDK_BLOB_ID_REGEX.matches(id)) { "Invalid blob id" }
    require(mimeType.isNotBlank() && mimeType.length <= 128 && mimeType.none { it < ' ' || it.isISOControl() }) {
        "Invalid blob mimeType"
    }
    require(sizeBytes > 0L) { "Blob sizeBytes must be positive" }
    return BlobRefImpl(id, mimeType, sizeBytes)
}

/** Shared host blob store for passing large media/text outputs across tools, providers and subagents. */
interface BlobStore {
    suspend fun put(mimeType: String, data: InputStream): BlobRef
    suspend fun open(ref: BlobRef): InputStream

    suspend fun putBytes(mimeType: String, bytes: ByteArray): BlobRef =
        put(mimeType, bytes.inputStream())

    suspend fun readBytes(ref: BlobRef): ByteArray =
        open(ref).use { it.readBytes() }
}

internal object UnsupportedBlobStore : BlobStore {
    override suspend fun put(mimeType: String, data: InputStream): BlobRef =
        throw UnsupportedOperationException("BlobStore is not available in this PluginContext")

    override suspend fun open(ref: BlobRef): InputStream =
        throw UnsupportedOperationException("BlobStore is not available in this PluginContext")
}

private class BlobRefImpl(
    override val id: String,
    override val mimeType: String,
    override val sizeBytes: Long,
) : BlobRef {
    override fun equals(other: Any?): Boolean =
        other is BlobRef && id == other.id && mimeType == other.mimeType && sizeBytes == other.sizeBytes

    override fun hashCode(): Int =
        31 * (31 * id.hashCode() + mimeType.hashCode()) + sizeBytes.hashCode()

    override fun toString(): String = "BlobRef(id=$id, mimeType=$mimeType, sizeBytes=$sizeBytes)"
}
