package io.github.bytejuno.thetacore.plugin.market

import io.github.bytejuno.thetacore.hook.HOOK_LIMIT
import io.github.bytejuno.thetacore.hook.HookDescriptor
import io.github.bytejuno.thetacore.hook.HookImport
import io.github.bytejuno.thetacore.hook.HookTargetPolicy
import io.github.bytejuno.thetacore.hook.bounded
import io.github.bytejuno.thetacore.plugin.*
import io.github.bytejuno.thetacore.plugin.script.ScriptMetadataParser
import io.github.bytejuno.thetacore.plugin.script.ScriptPackageManifest
import io.github.bytejuno.thetacore.plugin.script.ScriptPluginManager
import io.github.bytejuno.thetacore.sdk.THETA_API_LEVEL
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.io.File
import java.nio.file.Files
import java.util.zip.ZipFile

/** Backend entry point for a host-selected index. Trust is explicitly supplied by the host
 * (pinned production keys or user-approved third-party keys), never learned from signed JSON.
 * This engine neither fetches keys nor installs packages. A UI must display the normal stage
 * confirmation AND disclose the index maintainer's revocation authority before calling install. */
internal class MarketEngine(
    private val manager: PluginManager, private val downloader: MarketDownloader,
    trustedKeys: List<ByteArray>, private val now: () -> Long = System::currentTimeMillis,
    private val officialSource: Boolean = false,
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
        dataRequire(version.apiLevel <= THETA_API_LEVEL, "Unsupported market API level", PluginFailureReason.UNSUPPORTED_API)
        val confirmation = MarketConfirmation(entry, version, officialSource) {
            dataRequire(sourceAvailable(), "Market source unavailable")
            val latest = current ?: throw PluginPackageException("No verified market index")
            val (newEntry, newVersion) = latest.selection(id, versionCode, now())
            dataRequire(newEntry.type == entry.type && newVersion == version, "Market selection changed; confirm again")
        }
        return downloader.useVerified(snapshot, id, versionCode) { file, _, _ -> manager.stageMarket(file, session, confirmation) }
    }
}

internal data class StagedHookPlugin(
    val hook: HookImport,
    val sha256: String,
    val entry: MarketPluginEntry,
    val version: MarketVersionEntry,
)

// Own immutable bytes through confirmation; the downloader deletes its private file after staging.
internal class StagedScriptPlugin private constructor(
    private val bytes: ByteArray,
    val manifest: ScriptPackageManifest,
) {
    fun install(manager: ScriptPluginManager, cache: File, confirmation: MarketConfirmation) {
        val file = Files.createTempFile(cache.toPath(), "market-script-", ".zip").toFile()
        try {
            file.writeBytes(bytes)
            verifyManifest(file, bytes, confirmation)
            manager.installZip(file)
        } finally {
            Files.deleteIfExists(file.toPath())
        }
    }

    companion object {
        fun stage(file: File, confirmation: MarketConfirmation): StagedScriptPlugin {
            try {
                val bytes = file.inputStream().use { it.bounded(MARKET_SCRIPT_MAX_BYTES) }
                return StagedScriptPlugin(bytes, verifyManifest(file, bytes, confirmation))
            } catch (error: IllegalArgumentException) {
                throw PluginPackageException("Invalid market script package", cause = error)
            }
        }

        private fun verifyManifest(file: File, bytes: ByteArray, confirmation: MarketConfirmation): ScriptPackageManifest {
            val json = ZipFile(file).use { zip ->
                val entry = zip.getEntry("theta-plugin.json") ?: throw PluginPackageException("Missing script manifest")
                dataJson(zip.getInputStream(entry).use { it.bounded(64 * 1024) })
            }
            dataRequire(dataString(json, "type") == "script", "Expected script package")
            confirmation.match(dataString(json, "id"), dataInteger(json, "versionCode"), dataString(json, "version"),
                dataInteger(json, "apiLevel").also {
                    dataRequire(it in 1..Int.MAX_VALUE.toLong(), "Invalid script API level")
                }.toInt(), marketDigest(bytes))
            return ScriptMetadataParser.parsePackageManifest(json.toString())
        }
    }
}

internal sealed interface MarketStage {
    class Code(val staged: StagedPlugin) : MarketStage
    class Data(val staged: StagedPluginData) : MarketStage
    class Hook(val staged: StagedHookPlugin) : MarketStage
    class Script(val staged: StagedScriptPlugin) : MarketStage
}

internal class MarketConfirmation(
    val entry: MarketPluginEntry, val version: MarketVersionEntry,
    // The merged catalog can include third-party entries under an official primary index.
    val officialSource: Boolean = false,
    private val recheck: () -> Unit,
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
internal fun stageMarketPackage(
    file: File,
    confirmation: MarketConfirmation,
    code: PluginStore,
    data: PluginDataCatalog,
    hookSignatureVerifier: PluginSignatureVerifier? = null,
    hookTargetCheck: (String) -> Unit = HookTargetPolicy::checkTarget,
): MarketStage {
    confirmation.validate()
    return when (confirmation.entry.type) {
        MarketPluginType.SCRIPT -> MarketStage.Script(StagedScriptPlugin.stage(file, confirmation))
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
        MarketPluginType.HOOK -> {
            val bytes = try {
                file.inputStream().use { it.bounded(HOOK_LIMIT) }
            } catch (error: IllegalArgumentException) {
                throw PluginPackageException(error.message ?: "Invalid Hook payload", cause = error)
            }
            val actualSha = marketDigest(bytes)
            dataRequire(actualSha == confirmation.version.sha256, "Market digest mismatch", PluginFailureReason.PACKAGE_DIGEST_MISMATCH)
            val descriptor = try {
                HookDescriptor.read(bytes).also { descriptor ->
                    descriptor.targets.forEach(hookTargetCheck)
                }
            } catch (error: IllegalArgumentException) {
                throw PluginPackageException(error.message ?: "Invalid Hook descriptor", cause = error)
            } catch (error: IllegalStateException) {
                throw PluginPackageException(error.message ?: "Invalid Hook descriptor", cause = error)
            } catch (error: org.json.JSONException) {
                throw PluginPackageException(error.message ?: "Invalid Hook manifest JSON", cause = error)
            }
            confirmation.validate()
            dataRequire(
                descriptor.id == confirmation.entry.id && descriptor.version == confirmation.version.versionCode,
                "Market Hook metadata mismatch",
            )
            val expectedSigner = confirmation.version.signerFingerprint?.takeIf { it.isNotBlank() }
            val signersText = if (expectedSigner != null) {
                val verifier = hookSignatureVerifier
                    ?: throw PluginPackageException("Hook signature verifier unavailable", PluginFailureReason.SIGNATURE_INVALID)
                val verified = verifier.verify(file)
                dataRequire(
                    verified.sha256 == listOf(expectedSigner),
                    "Market signer mismatch",
                    PluginFailureReason.SIGNER_MISMATCH,
                )
                verified.sha256.joinToString(",")
            } else {
                // An absent signerFingerprint skips APK signer verification.
                ""
            }
            MarketStage.Hook(
                StagedHookPlugin(
                    hook = HookImport(bytes = bytes, descriptor = descriptor, signers = signersText),
                    sha256 = actualSha,
                    entry = confirmation.entry,
                    version = confirmation.version,
                ),
            )
        }
    }
}
