package io.github.bytejuno.thetacore.plugin.market

import io.github.bytejuno.thetacore.plugin.*
import java.io.File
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
        val file = pluginPath(root, "$id.properties")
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

    suspend fun apply(index: VerifiedMarketIndex, installed: List<MarketInstalled>, disable: suspend (MarketInstalled) -> Unit) {
        // No network or plugin code is involved in matching. Disable still uses the manager's
        // ordinary close/drain path; a terminal request is not an assertion of worker exit.
        for (plugin in installed) {
            val entry = index.index.entries.singleOrNull { it.id == plugin.id && it.type == plugin.type } ?: continue
            val version = entry.versions.singleOrNull { it.versionCode == plugin.versionCode }
            val revoked = if (entry.revocation.revoked) entry.revocation else version?.revocation
            if (revoked?.revoked != true) continue
            val token = marketDigest(listOf(index.keyFingerprint, plugin.id, plugin.type.name,
                plugin.versionCode.toString(), if (entry.revocation.revoked) "plugin" else "version",
                revoked.reason.orEmpty()).joinToString("\u0000").toByteArray())
            val old = notice(plugin.id)
            if (old?.token == token && old.applied) continue
            val pending = MarketRevocationNotice(plugin.id, plugin.versionCode, plugin.type,
                index.keyFingerprint, revoked.reason, token, false)
            write(pending)
            disable(plugin)
            write(pending.copy(applied = true))
        }
    }

    private fun write(notice: MarketRevocationNotice) {
        checkId(notice.id)
        writePluginProperties(root, "${notice.id}.properties", Properties().apply {
            setProperty("id", notice.id); setProperty("version", notice.versionCode.toString())
            setProperty("type", notice.type.name); setProperty("key", notice.keyFingerprint)
            setProperty("token", notice.token); setProperty("applied", notice.applied.toString())
            notice.reason?.let { setProperty("reason", it) }
        })
    }
}
