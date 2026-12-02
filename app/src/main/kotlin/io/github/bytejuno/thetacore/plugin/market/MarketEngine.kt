package io.github.bytejuno.thetacore.plugin.market

import io.github.bytejuno.thetacore.plugin.*
import io.github.bytejuno.thetacore.sdk.THETA_API_LEVEL
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.io.File

/** Backend entry point for a host-selected index. Trust is explicitly supplied by the host
 * (pinned production keys or user-approved third-party keys), never learned from signed JSON.
 * This engine neither fetches keys nor installs packages. A UI must display the normal stage
 * confirmation AND disclose the index maintainer's revocation authority before calling install. */
internal class MarketEngine(
    private val manager: PluginManager, private val downloader: MarketDownloader,
    trustedKeys: List<ByteArray>, private val now: () -> Long = System::currentTimeMillis,
    private val sourceAvailable: () -> Boolean = { true },
) {
    private val keys = trustedKeys.map { it.copyOf() }
    private val refresh = Mutex()
    @Volatile private var current: VerifiedMarketIndex? = null

    suspend fun accept(raw: ByteArray, signature: ByteArray): MarketIndex = refresh.withLock {
        val verified = VerifiedMarketIndex.verify(raw, signature, keys, now())
        dataRequire(current == null || verified.index.generatedAtEpochMs >= current!!.index.generatedAtEpochMs,
            "Market index rollback rejected")
        current = verified // Invalidates old confirmations even if a disable subsequently fails.
        manager.applyMarketRevocations(verified)
        verified.index
    }

    suspend fun stage(id: String, versionCode: Long, session: PluginImportSession): MarketStage {
        dataRequire(sourceAvailable(), "Market source unavailable")
        val snapshot = current ?: throw PluginPackageException("No verified market index")
        val (entry, version) = snapshot.selection(id, versionCode, now())
        dataRequire(entry.type != MarketPluginType.HOOK, "Hook package staging is not supported by this host")
        dataRequire(version.apiLevel <= THETA_API_LEVEL, "Unsupported market API level", PluginFailureReason.UNSUPPORTED_API)
        val confirmation = MarketConfirmation(entry, version) {
            dataRequire(sourceAvailable(), "Market source unavailable")
            val latest = current ?: throw PluginPackageException("No verified market index")
            val (newEntry, newVersion) = latest.selection(id, versionCode, now())
            dataRequire(newEntry.type == entry.type && newVersion == version, "Market selection changed; confirm again")
        }
        return downloader.useVerified(snapshot, id, versionCode) { file, _, _ -> manager.stageMarket(file, session, confirmation) }
    }
}

internal sealed interface MarketStage {
    class Code(val staged: StagedPlugin) : MarketStage
    class Data(val staged: StagedPluginData) : MarketStage
}

internal class MarketConfirmation(
    val entry: MarketPluginEntry, val version: MarketVersionEntry, private val recheck: () -> Unit,
) {
    fun validate() = recheck()
    fun confirm(remoteDisableAuthorityAcknowledged: Boolean) {
        dataRequire(remoteDisableAuthorityAcknowledged, "Market maintainer revocation authority must be acknowledged")
        validate()
    }
    fun match(id: String, code: Long, label: String, api: Int, sha256: String) {
        validate()
        dataRequire(id == entry.id && code == version.versionCode && label == version.version &&
            api == version.apiLevel && sha256 == version.sha256, "Market package metadata mismatch")
    }
}

/** Runs under the existing manager gate. Rechecks the store's own immutable stage metadata,
 * including its independently verified signer set, before exposing any confirmation. */
internal fun stageMarketPackage(file: File, confirmation: MarketConfirmation,
    code: PluginStore, data: PluginDataCatalog): MarketStage {
    confirmation.validate()
    return when (confirmation.entry.type) {
        MarketPluginType.DATA -> {
            val stage = file.inputStream().use(data::stage)
            try {
                with(stage.manifest) { confirmation.match(id, versionCode, version, apiLevel, stage.sha256) }
                MarketStage.Data(stage)
            } catch (error: Throwable) {
                withPluginCleanup(cleanup = { data.discard(stage) }) { throw error }
            }
        }
        MarketPluginType.CODE -> {
            val stage = file.inputStream().use(code::stage)
            try {
                with(stage.manifest) { confirmation.match(id, versionCode, version, apiLevel, stage.sha256) }
                dataRequire(stage.signers.sha256 == listOf(confirmation.version.signerFingerprint),
                    "Market signer mismatch", PluginFailureReason.SIGNER_MISMATCH)
                MarketStage.Code(stage)
            } catch (error: Throwable) {
                withPluginCleanup(cleanup = { code.discard(stage) }) { throw error }
            }
        }
        MarketPluginType.HOOK -> throw PluginPackageException("Hook package staging is not supported by this host")
    }
}
