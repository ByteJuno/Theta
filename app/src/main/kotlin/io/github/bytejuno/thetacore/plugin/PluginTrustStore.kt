package io.github.bytejuno.thetacore.plugin

import java.io.File
import java.io.FileOutputStream
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.StandardCopyOption.ATOMIC_MOVE
import java.nio.file.StandardCopyOption.REPLACE_EXISTING
import java.util.UUID

/**
 * Per-ID recorded signer metadata and code-publication ownership marker.
 * Open model (docs/DESIGN.md §3, §4): does not pin signers across updates or block unsigned APKs;
 * records the active version's signer set (empty when unsigned) and refreshes it on update/rollback.
 */
internal class PluginTrustStore(private val filesDir: File) {
    private val root get() = pluginPath(filesDir.canonicalFile, "plugin-trust")

    fun ids(): List<String> {
        val dir = root
        if (!dir.exists()) return emptyList()
        return (dir.listFiles() ?: throw java.io.IOException("Cannot list plugin trust"))
            .mapNotNull { file -> file.name.takeIf { it.endsWith(".signers") }?.removeSuffix(".signers") }
            .filter(::validPluginId)
    }

    fun read(id: String): PluginSigners? {
        checkId(id)
        val file = pluginPath(root, "$id.signers")
        if (Files.notExists(file.toPath(), NOFOLLOW_LINKS)) return null
        if (!file.isFile || file.length() !in 1..64 * 1024L) {
            throw PluginPackageException("Corrupt signer binding for $id")
        }
        val lines = file.readLines(Charsets.US_ASCII)
        if (lines.isEmpty() || lines.first() != "theta-signers-v1") {
            throw PluginPackageException("Corrupt signer binding for $id")
        }
        val fingerprints = lines.drop(1)
        val signers = PluginSigners(fingerprints)
        if (fingerprints != signers.sha256) throw PluginPackageException("Corrupt signer binding for $id")
        return signers
    }

    /** Records or refreshes the signer set for a confirmed installation, update, or rollback. */
    fun bindConfirmed(id: String, signers: PluginSigners) {
        checkId(id)
        Files.createDirectories(root.toPath())
        val target = pluginPath(root, "$id.signers")
        val temp = pluginPath(root, "${UUID.randomUUID()}.tmp")
        val payload = if (signers.sha256.isEmpty()) {
            "theta-signers-v1\n"
        } else {
            "theta-signers-v1\n" + signers.sha256.joinToString("\n") + "\n"
        }
        withPluginCleanup(cleanup = { Files.deleteIfExists(temp.toPath()); Unit }) {
            FileOutputStream(temp).use { out ->
                out.write(payload.toByteArray(Charsets.US_ASCII))
                out.fd.sync()
            }
            Files.move(temp.toPath(), target.toPath(), ATOMIC_MOVE, REPLACE_EXISTING)
        }
    }

    /** Only AFTER successful package AND data deletion, also during tombstone recovery. */
    fun removeAfterClearData(id: String) {
        checkId(id)
        Files.deleteIfExists(pluginPath(root, "$id.signers").toPath())
    }
}
