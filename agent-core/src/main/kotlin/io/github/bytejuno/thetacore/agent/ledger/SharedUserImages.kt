package io.github.bytejuno.thetacore.agent.ledger

import io.github.bytejuno.thetacore.agent.protocol.BlobRef
import io.github.bytejuno.thetacore.agent.protocol.blobRef

/** Read-only compatibility for chat's existing user-image roots. History IDs and ownership stay intact. */
internal class SharedUserImages(private val database: AgentDatabase) {
    fun read(id: String): Pair<BlobRef, ByteArray>? = database.access {
        if (!id.matches(Regex("[A-Za-z0-9._-]{1,128}"))) return@access null
        val owners = database.connection.prepare(
            "SELECT session_id,size,hash FROM private_image_attempts WHERE call_id=? AND size IS NOT NULL",
        ).use { statement ->
            statement.bindText(1, "user-image:$id")
            buildList {
                while (statement.step()) {
                    val session = statement.getText(0)
                    if (!database.isSessionDeleted(session)) add(Triple(session, statement.getLong(1), statement.getText(2)))
                }
            }
        }
        if (owners.isEmpty()) return@access null
        // Forks may own the same immutable image. Distinct bytes under one old ID are ambiguous.
        if (owners.map { it.second to it.third }.distinct().size != 1)
            throw BlobReadException("Result content has an ambiguous legacy reference.")
        val owner = owners.first()
        try {
            // The existing reader bounds size, validates chunk order/length and verifies the full SHA-256.
            val bytes = requireNotNull(PrivateImageStore(database).readUserImage(owner.first, id))
            val mime = when {
                bytes.startsWith(0x89, 0x50, 0x4e, 0x47, 0x0d, 0x0a, 0x1a, 0x0a) -> "image/png"
                bytes.startsWith(0xff, 0xd8, 0xff) -> "image/jpeg"
                bytes.size >= 12 && bytes.startsWith(0x52, 0x49, 0x46, 0x46) &&
                    bytes.copyOfRange(8, 12).contentEquals("WEBP".toByteArray(Charsets.US_ASCII)) -> "image/webp"
                else -> throw BlobReadException("Result content is unavailable: missing or corrupt.")
            }
            blobRef(id, mime, bytes.size.toLong()) to bytes
        } catch (error: BlobReadException) { throw error }
        catch (error: Exception) { throw StoreException("User image content is unavailable", cause = error) }
    }

    private fun ByteArray.startsWith(vararg prefix: Int) = size >= prefix.size &&
        prefix.indices.all { this[it] == prefix[it].toByte() }
}
