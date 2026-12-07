package io.github.bytejuno.thetacore.plugin.market

import io.github.bytejuno.thetacore.agent.execution.Schema202012Validator
import io.github.bytejuno.thetacore.agent.ledger.ApprovalPolicy
import io.github.bytejuno.thetacore.agent.ledger.DefinitionGate
import io.github.bytejuno.thetacore.plugin.*
import io.github.bytejuno.thetacore.plugin.script.*
import io.github.bytejuno.thetacore.terminal.HostTerminalExecutor
import io.github.bytejuno.thetacore.terminal.LinuxEnvironmentManager
import io.github.bytejuno.thetacore.terminal.LocalShellBackend
import kotlinx.coroutines.*
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.io.IOException
import java.io.RandomAccessFile

class MarketScriptLifecycleTest {
    @get:Rule val temporary = TemporaryFolder()

    private fun exercise(block: suspend (File, File, ScriptPluginManager, FrozenToolCatalog) -> Unit) = runBlocking {
        val files = temporary.newFolder("files")
        val cache = temporary.newFolder("cache")
        val linux = LinuxEnvironmentManager(temporary.newFolder("linux"))
        val runner = ScriptSubprocessRunner(HostTerminalExecutor({ files },
            LocalShellBackend { error("Installing a script must not execute it") }, linux), linux, { files }, { false })
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val catalog = FrozenToolCatalog(DefinitionGate(), PluginExecutionBudget(), scope,
            Schema202012Validator(), approvalPolicy = ApprovalPolicy())
        val scripts = ScriptPluginManager(files, { cache }, runner)
        scripts.attachCatalog(catalog)
        try { block(files, cache, scripts, catalog) } finally { scope.cancel() }
    }

    @Test fun verifiedScriptZipInstallsAndReplacesLiveToolDefinitions() = exercise { files, cache, scripts, catalog ->
        val f = MarketFixture()
        for (versionCode in 1L..2L) {
            val bytes = f.scriptBundle(versionCode = versionCode, tool = "tool$versionCode")
            val index = f.verified(f.json(type = "script", digest = marketDigest(bytes))
                .replace("\"versionCode\":1", "\"versionCode\":$versionCode")
                .replace("\"version\":\"1.0\"", "\"version\":\"$versionCode.0\""))
            val (entry, version) = index.selection("test.market", versionCode, f.now)
            val confirmation = MarketConfirmation(entry, version) {}
            val download = MarketDownloader(cache, PluginSignatureVerifier { error("Unexpected APK signer check") },
                MarketTransfer { _, target, limit ->
                    assertEquals(16L * 1024 * 1024, limit)
                    target.writeBytes(bytes)
                }, { f.now })
            val stage = download.useVerified(index, "test.market", versionCode) { file, _, _ ->
                StagedScriptPlugin.stage(file, confirmation)
            }
            assertTrue(File(cache, "market-downloads").listFiles().orEmpty().isEmpty())
            confirmation.confirm(true)
            stage.install(scripts, cache, confirmation)
            assertArrayEquals(bytes, File(files, "plugins/test.market/$versionCode/plugin.zip").readBytes())
            assertEquals(listOf("script/test.market/tool$versionCode"), catalog.registeredDefinitions().map { it.toolKey })
        }
    }

    @Test fun mismatchedMetadataAndDigestLeaveScriptManagerEmpty() = exercise { _, cache, scripts, catalog ->
        val f = MarketFixture()
        for (bytes in listOf(f.scriptBundle(id = "wrong.plugin"), f.scriptBundle(versionCode = 2))) {
            val index = f.verified(f.json(type = "script", digest = marketDigest(bytes)))
            val (entry, version) = index.selection("test.market", 1, f.now)
            val file = File(cache, "mismatch.zip").apply { writeBytes(bytes) }
            assertThrows(PluginPackageException::class.java) {
                StagedScriptPlugin.stage(file, MarketConfirmation(entry, version) {})
            }
        }
        val index = f.verified(f.json(type = "script"))
        val download = MarketDownloader(cache, PluginSignatureVerifier { error("Unexpected APK signer check") },
            MarketTransfer { _, target, _ -> target.writeBytes(f.scriptBundle()) }, { f.now })
        try {
            download.useVerified(index, "test.market", 1) { _, _, _ -> fail("Bad digest reached installer") }
            fail("Bad digest accepted")
        } catch (error: PluginPackageException) {
            assertEquals(PluginFailureReason.PACKAGE_DIGEST_MISMATCH, error.reason)
        }
        assertTrue(scripts.installedPackages().isEmpty())
        assertTrue(catalog.registeredDefinitions().isEmpty())
    }

    @Test fun pendingScriptWithdrawalIsRecoveredAndRemovesRegisteredTools() = exercise { files, cache, scripts, catalog ->
        val f = MarketFixture()
        scripts.installZip(File(cache, "script.zip").apply { writeBytes(f.scriptBundle()) })
        assertEquals(1, catalog.registeredDefinitions().size)
        val journal = MarketRevocations(files)
        try {
            journal.apply(f.verified(f.json(type = "script", revoked = true)),
                listOf(MarketInstalled("test.market", 1, MarketPluginType.SCRIPT))) { throw IOException("Interrupted") }
            fail("Expected interrupted withdrawal")
        } catch (_: IOException) { }
        assertFalse(journal.notice("test.market")!!.applied)
        recoverMarketBeforeAdmission(journal, files, PluginStateStore(files), PluginDataCatalog(files, 1), {}, scripts = scripts)
        assertTrue(journal.notice("test.market")!!.applied)
        assertFalse(scripts.installedPackages().single().enabled)
        assertTrue(catalog.registeredDefinitions().isEmpty())
        scripts.setPackageEnabled("test.market", true)
        recoverMarketBeforeAdmission(journal, files, PluginStateStore(files), PluginDataCatalog(files, 1), {}, scripts = scripts)
        assertEquals(1, catalog.registeredDefinitions().size)
    }

    @Test fun sixteenMiBIsAcceptedAndOneExtraByteIsRejected() = exercise { _, cache, _, _ ->
        val f = MarketFixture()
        for (size in listOf(MARKET_SCRIPT_MAX_BYTES, MARKET_SCRIPT_MAX_BYTES + 1)) {
            val index = f.verified(f.json(type = "script", digest = marketDigest(ByteArray(size))))
            val download = MarketDownloader(cache, PluginSignatureVerifier { error("Unexpected APK signer check") },
                MarketTransfer { _, target, limit ->
                    assertEquals(16L * 1024 * 1024, limit)
                    RandomAccessFile(target, "rw").use { it.setLength(size.toLong()) }
                }, { f.now })
            var consumed = false
            try {
                download.useVerified(index, "test.market", 1) { _, _, _ -> consumed = true }
                assertEquals(MARKET_SCRIPT_MAX_BYTES, size)
            } catch (_: PluginPackageException) {
                assertEquals(MARKET_SCRIPT_MAX_BYTES + 1, size)
            }
            assertEquals(size == MARKET_SCRIPT_MAX_BYTES, consumed)
            assertTrue(File(cache, "market-downloads").listFiles().orEmpty().isEmpty())
        }
    }
}
