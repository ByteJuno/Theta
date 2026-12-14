package io.github.bytejuno.thetacore.plugin.market

import io.github.bytejuno.thetacore.plugin.*
import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.util.Properties

internal data class MarketInstalled(val id: String, val versionCode: Long, val type: MarketPluginType)
internal data class MarketRevocationNotice(
    val id: String, val versionCode: Long, val type: MarketPluginType,
    val keyFingerprint: String, val reason: String?, val token: String, val applied: Boolean,
)

/** Manager operation gate owns this journal and normal disable callbacks. Write intent first,
 * then disable, then acknowledge. Failed disable is retried; an acknowledged notice is NOT
 * reapplied at refresh/restart, so explicit manual re-enable remains the user's final decision. */
internal class MarketRevocations(filesDir: File) {
    private val files = filesDir.canonicalFile
    private val root get() = pluginPath(files, "market-revocations")

    fun notice(id: String): MarketRevocationNotice? {
        checkId(id)
        return read(pluginPath(root, "$id.properties"), id)
    }

    private fun read(file: File, id: String): MarketRevocationNotice? {
        if (Files.notExists(file.toPath(), NOFOLLOW_LINKS)) return null
        dataRequire(Files.isRegularFile(file.toPath(), NOFOLLOW_LINKS) && file.length() <= 32 * 1024, "Invalid market notice")
        val p = Properties().apply { file.inputStream().use(::load) }
        dataRequire(p.getProperty("id") == id, "Invalid market notice identity")
        val version = p.getProperty("version")?.toLongOrNull()
        dataRequire(version != null && version > 0, "Invalid market notice version")
        val type = MarketPluginType.entries.singleOrNull { it.name == p.getProperty("type") }
            ?: throw PluginPackageException("Invalid market notice type")
        val applied = p.getProperty("applied")
        dataRequire(applied in listOf("true", "false"), "Invalid market notice acknowledgement")
        val key = p.getProperty("key").orEmpty()
        val token = p.getProperty("token").orEmpty()
        dataRequire(listOf(key, token).all { Regex("[0-9a-f]{64}").matches(it) }, "Invalid market notice digest")
        return MarketRevocationNotice(id, version!!, type, key, p.getProperty("reason"), token, applied == "true")
    }

    /** Replay durable decisions without an index/network. Startup calls this before admission;
     * explicit enable calls it before writing the user's newer choice. A failed disable or
     * acknowledgement remains pending and cannot be hidden by a different refresh decision. */
    suspend fun recover(id: String? = null, disable: suspend (MarketInstalled) -> Unit) {
        val ids = if (id != null) listOf(id) else {
            val directory = root
            if (Files.notExists(directory.toPath(), NOFOLLOW_LINKS)) return
            dataRequire(Files.isDirectory(directory.toPath(), NOFOLLOW_LINKS), "Invalid market journal")
            (directory.listFiles() ?: throw IOException("Cannot list market journal"))
                .filter { it.name.endsWith(".properties") }
                .map { it.name.removeSuffix(".properties") }.sorted()
        }
        for (pluginId in ids) {
            val pending = notice(pluginId) ?: continue
            if (pending.applied) continue
            complete(pending, disable)
        }
    }

    private suspend fun complete(pending: MarketRevocationNotice, disable: suspend (MarketInstalled) -> Unit) {
        val applied = pending.copy(applied = true)
        val receipt = readReceipt(receiptFile(pending.id, pending.token), pending.id)
        if (receipt != null) {
            dataRequire(receipt == applied, "Invalid market receipt identity")
        } else {
            disable(MarketInstalled(pending.id, pending.versionCode, pending.type))
            acknowledge(applied)
        }
        write(applied)
    }

    suspend fun apply(index: VerifiedMarketIndex, installed: List<MarketInstalled>, disable: suspend (MarketInstalled) -> Unit) {
        // No network or plugin code is involved in matching. Disable still uses the manager's
        // ordinary close/drain path; a terminal request is not an assertion of worker exit.
        recover(disable = disable)
        for (plugin in installed) {
            val entry = index.index.entries.singleOrNull { it.id == plugin.id && it.type == plugin.type } ?: continue
            val version = entry.versions.singleOrNull { it.versionCode == plugin.versionCode }
            val revoked = if (entry.revocation.revoked) entry.revocation else version?.revocation
            if (revoked?.revoked != true) continue
            val token = marketDigest(listOf(index.keyFingerprint, plugin.id, plugin.type.name,
                plugin.versionCode.toString(), if (entry.revocation.revoked) "plugin" else "version",
                revoked.reason.orEmpty()).joinToString("\u0000").toByteArray())
            val old = notice(plugin.id)
            // Preserve legacy acknowledgements before another version replaces the latest
            // display notice. One file per token prevents running/pending versions from
            // alternating the last token and repeatedly overriding manual re-enable.
            if (old?.applied == true) acknowledge(old)
            val receipt = readReceipt(receiptFile(plugin.id, token), plugin.id)
            if (receipt != null) {
                dataRequire(receipt.applied && receipt.token == token && receipt.type == plugin.type &&
                    receipt.versionCode == plugin.versionCode && receipt.keyFingerprint == index.keyFingerprint,
                    "Invalid market receipt identity")
                if (old?.token == token && !old.applied) write(receipt)
                continue
            }
            val pending = MarketRevocationNotice(plugin.id, plugin.versionCode, plugin.type,
                index.keyFingerprint, revoked.reason, token, false)
            write(pending)
            complete(pending, disable)
        }
    }

    private fun receiptFile(id: String, token: String) =
        pluginPath(pluginPath(pluginPath(root, "receipts"), id), "$token.properties")

    private fun readReceipt(file: File, id: String): MarketRevocationNotice? {
        // On Android/Linux, ENOTDIR makes Files.notExists inconclusive. A regular file
        // in either directory slot rules out a receipt. Disable first, then let the
        // acknowledgement write fail so the durable notice remains pending for retry.
        val directory = checkNotNull(file.parentFile).toPath()
        if (Files.isRegularFile(directory, NOFOLLOW_LINKS) ||
            Files.isRegularFile(directory.parent, NOFOLLOW_LINKS)) return null
        return read(file, id)
    }

    private fun acknowledge(notice: MarketRevocationNotice) {
        val file = receiptFile(notice.id, notice.token)
        if (readReceipt(file, notice.id) == notice) return
        writePluginProperties(checkNotNull(file.parentFile), file.name, properties(notice))
    }

    private fun write(notice: MarketRevocationNotice) =
        writePluginProperties(root, "${notice.id}.properties", properties(notice))

    private fun properties(notice: MarketRevocationNotice): Properties {
        checkId(notice.id)
        return Properties().apply {
            setProperty("id", notice.id); setProperty("version", notice.versionCode.toString())
            setProperty("type", notice.type.name); setProperty("key", notice.keyFingerprint)
            setProperty("token", notice.token); setProperty("applied", notice.applied.toString())
            notice.reason?.let { setProperty("reason", it) }
        }
    }
}
