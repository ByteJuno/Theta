package io.github.bytejuno.thetacore.plugin

import io.github.bytejuno.thetacore.sdk.protocol.BlobRef
import io.github.bytejuno.thetacore.sdk.protocol.BlobStore
import io.github.bytejuno.thetacore.sdk.protocol.blobRef
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileNotFoundException
import java.io.InputStream
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.security.MessageDigest
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * Shared host [BlobStore] persisted under the app's private directory so plugins, tools,
 * model providers, parent runs, and concurrent subagents can exchange [BlobRef]s seamlessly.
 */
internal class HostBlobStore(
    private val directory: File,
    private val maxBlobBytes: Long = MAX_SHARED_BLOB_BYTES,
) : BlobStore {

    private val lock = Any()
    private val mimeById = mutableMapOf<String, String>()

    override suspend fun put(mimeType: String, data: InputStream): BlobRef = withContext(Dispatchers.IO) {
        val cleanMime = mimeType.trim()
        require(cleanMime.isNotBlank() && cleanMime.length <= 128 && cleanMime.none { it < ' ' || it.isISOControl() }) {
            "Invalid blob mimeType"
        }
        val bytes = readBounded(data)
        require(bytes.isNotEmpty()) { "Blob content must not be empty" }
        val hash = sha256(bytes)
        val id = "blob-$hash"
        synchronized(lock) {
            if (!directory.isDirectory) Files.createDirectories(directory.toPath())
            val target = blobFile(id)
            if (!target.isFile) {
                val tmp = File(directory, "$id.tmp")
                tmp.writeBytes(bytes)
                try {
                    Files.move(tmp.toPath(), target.toPath(), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
                } catch (_: Exception) {
                    Files.move(tmp.toPath(), target.toPath(), StandardCopyOption.REPLACE_EXISTING)
                }
            }
            mimeById[id] = cleanMime
            metaFile(id).writeText(cleanMime, Charsets.UTF_8)
        }
        blobRef(id, cleanMime, bytes.size.toLong())
    }

    override suspend fun open(ref: BlobRef): InputStream = withContext(Dispatchers.IO) {
        val file = blobFile(ref.id)
        if (!file.isFile) throw FileNotFoundException("Blob not found: ${ref.id}")
        ByteArrayInputStream(file.readBytes())
    }

    fun readBytesSync(id: String): ByteArray? {
        if (!VALID_BLOB_ID.matches(id)) return null
        val file = blobFile(id)
        return if (file.isFile) file.readBytes() else null
    }

    fun resolveRefSync(id: String): BlobRef? {
        if (!VALID_BLOB_ID.matches(id)) return null
        val file = blobFile(id)
        if (!file.isFile) return null
        val size = file.length()
        if (size <= 0L) return null
        val mime = synchronized(lock) {
            mimeById[id] ?: metaFile(id).takeIf { it.isFile }?.readText(Charsets.UTF_8)?.trim()
                ?.takeIf { it.isNotBlank() }
        } ?: "application/octet-stream"
        return blobRef(id, mime, size)
    }

    private fun blobFile(id: String): File {
        require(VALID_BLOB_ID.matches(id)) { "Invalid blob id" }
        return File(directory, "$id.bin")
    }

    private fun metaFile(id: String): File = File(directory, "$id.mime")

    private fun readBounded(stream: InputStream): ByteArray {
        val out = ByteArrayOutputStream()
        val buf = ByteArray(8192)
        var total = 0L
        while (true) {
            val n = stream.read(buf)
            if (n < 0) break
            total += n
            require(total <= maxBlobBytes) { "Blob exceeds maximum size ($maxBlobBytes bytes)" }
            out.write(buf, 0, n)
        }
        return out.toByteArray()
    }

    companion object {
        const val MAX_SHARED_BLOB_BYTES = 16L * 1024 * 1024
        private val VALID_BLOB_ID = Regex("[A-Za-z0-9._-]{1,128}")
        private fun sha256(bytes: ByteArray): String =
            MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }.take(32)
    }
}
