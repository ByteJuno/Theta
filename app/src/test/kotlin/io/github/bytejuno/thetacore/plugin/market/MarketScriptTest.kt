package io.github.bytejuno.thetacore.plugin.market

import android.app.Application
import android.content.Context
import android.content.ContextWrapper
import android.os.Looper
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
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.io.File
import java.io.IOException
import java.io.RandomAccessFile
import java.nio.file.Files
import java.util.concurrent.TimeUnit

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [33])
class MarketScriptTest {
    private class Fixture(val context: Context, scope: CoroutineScope) {
        val index = MarketFixture().apply { now = System.currentTimeMillis() }
        private val linux = LinuxEnvironmentManager(File(context.filesDir, "linux"))
        private val runner = ScriptSubprocessRunner(HostTerminalExecutor(
            defaultWorkingDirProvider = { context.filesDir },
            localBackend = LocalShellBackend { error("Installation must not execute scripts") }, linuxManager = linux,
        ), linux, { context.filesDir }, { false })
        fun newScripts() = ScriptPluginManager(context.filesDir, { context.cacheDir }, runner)
        val scripts = newScripts()
        val catalog = FrozenToolCatalog(DefinitionGate(), PluginExecutionBudget(), scope,
            Schema202012Validator(), approvalPolicy = ApprovalPolicy())
        val manager = PluginManager(context, scriptManagerProvider = { scripts })
        var bytes = index.scriptBundle()
        val limits = mutableListOf<Long>()
        val engine = MarketEngine(manager, MarketDownloader(context.cacheDir,
            PluginSignatureVerifier { error("Script packages must never invoke the APK verifier") },
            MarketTransfer { _, file, limit -> limits += limit; file.writeBytes(bytes) }, { index.now }),
            listOf(index.key.public.encoded), { index.now })

        init { scripts.attachCatalog(catalog) }

        fun json(version: Long = 1, revoked: Boolean = false) = index.json(type = "script",
            digest = marketDigest(bytes), expires = index.now + 100_000, versionRevoked = revoked)
            .replace("\"versionCode\":1", "\"versionCode\":$version")
            .replace("\"version\":\"1.0\"", "\"version\":\"$version.0\"")

        suspend fun accept(raw: String = json()) {
            val bytes = raw.toByteArray()
            engine.accept(bytes, index.sign(bytes))
        }

        suspend fun install(version: Long = 1) {
            accept(json(version))
            val session = PluginImportSession()
            val stage = (engine.stage("test.market", version, session) as MarketStage.Script).staged
            manager.installMarketScript(stage, session, true)
            assertNull(session.script)
            assertNull(session.marketConfirmation)
        }

        fun keys() = catalog.registeredDefinitions().map { it.toolKey }
    }

    private fun exercise(block: suspend Fixture.() -> Unit) {
        val root = Files.createTempDirectory("market-script").toFile()
        val context = object : ContextWrapper(RuntimeEnvironment.getApplication()) {
            override fun getFilesDir() = File(root, "files").apply { mkdirs() }
            override fun getCacheDir() = File(root, "cache").apply { mkdirs() }
            override fun getNoBackupFilesDir() = File(root, "preferences").apply { mkdirs() }
            override fun getApplicationContext(): Context = this
        }
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
        val work = scope.async { Fixture(context, scope).block() }
        try {
            val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(30)
            while (!work.isCompleted && System.nanoTime() < deadline) {
                shadowOf(Looper.getMainLooper()).idle()
                Thread.yield()
            }
            assertTrue("script market operation did not finish", work.isCompleted)
            runBlocking { work.await() }
        } finally { scope.cancel(); root.deleteRecursively() }
    }

    private suspend fun rejected(block: suspend () -> Unit): PluginPackageException {
        try { block() } catch (error: PluginPackageException) { return error }
        throw AssertionError("Invalid script package accepted")
    }

    @Test fun downloadsVerifiesConfirmsInstallsAndHotUpdatesRegisteredTools() = exercise {
        accept()
        val session = PluginImportSession()
        val staged = (engine.stage("test.market", 1, session) as MarketStage.Script).staged
        assertTrue(scripts.installedPackages().isEmpty())
        assertTrue(keys().isEmpty())
        assertEquals(listOf(16L * 1024 * 1024), limits)
        assertTrue(File(context.cacheDir, "market-downloads").listFiles().orEmpty().isEmpty())
        rejected { manager.installMarketScript(staged, session) }
        manager.installMarketScript(staged, session, true)
        assertEquals(listOf("script/test.market/hello"), keys())
        assertArrayEquals(bytes, File(context.filesDir, "plugins/test.market/1/plugin.zip").readBytes())

        bytes = index.scriptBundle(versionCode = 2, tool = "updated")
        install(2)
        assertEquals(2L, scripts.installedPackages().single().versionCode)
        assertEquals(listOf("script/test.market/updated"), keys())
    }

    @Test fun wrongDigestIdVersionLabelAndApiNeverInstallOrPublishTools() = exercise {
        val good = bytes
        accept(json().replace(marketDigest(bytes), "a".repeat(64)))
        assertEquals(PluginFailureReason.PACKAGE_DIGEST_MISMATCH,
            rejected { engine.stage("test.market", 1, PluginImportSession()) }.reason)
        for (badBytes in listOf(index.scriptBundle(id = "wrong.plugin"), index.scriptBundle(versionCode = 2))) {
            bytes = badBytes
            accept()
            rejected { engine.stage("test.market", 1, PluginImportSession()) }
        }
        bytes = good
        for (raw in listOf(json().replace("\"version\":\"1.0\"", "\"version\":\"other\""),
            json().replace("\"apiLevel\":1", "\"apiLevel\":2"))) {
            accept(raw)
            rejected { engine.stage("test.market", 1, PluginImportSession()) }
        }
        assertTrue(scripts.installedPackages().isEmpty())
        assertTrue(keys().isEmpty())
        assertFalse(File(context.filesDir, "plugins/test.market/1/plugin.zip").exists())
    }

    @Test fun revokedOrClosedConfirmationCannotInstallScript() = exercise {
        accept()
        val session = PluginImportSession()
        val stage = (engine.stage("test.market", 1, session) as MarketStage.Script).staged
        accept(json(revoked = true))
        rejected { manager.installMarketScript(stage, session, true) }
        accept()
        manager.closeImport(session)
        rejected { manager.installMarketScript(stage, session, true) }
        assertTrue(scripts.installedPackages().isEmpty())
    }

    @Test fun revokedScriptLeavesNoActiveToolsAndManualReenableSurvivesRefresh() = exercise {
        install()
        accept(json(revoked = true))
        assertFalse(scripts.installedPackages().single().enabled)
        assertTrue(keys().isEmpty())
        assertEquals(MarketPluginType.SCRIPT, manager.marketNotice("test.market")!!.type)
        assertTrue(manager.marketNotice("test.market")!!.applied)
        manager.reenableMarketScript("test.market")
        assertEquals(listOf("script/test.market/hello"), keys())
        accept(json(revoked = true))
        assertTrue(scripts.installedPackages().single().enabled)
    }

    @Test fun coldRecoveryReplaysPendingScriptRevocationBeforeAdmission() = exercise {
        install()
        val journal = MarketRevocations(context.filesDir)
        val verified = index.verified(json(revoked = true))
        try {
            journal.apply(verified, listOf(MarketInstalled("test.market", 1, MarketPluginType.SCRIPT))) {
                throw IOException("interrupted before disable")
            }
            fail("expected interrupted disable")
        } catch (_: IOException) { }
        assertFalse(journal.notice("test.market")!!.applied)
        scripts.setRecoverySuspended(true)
        val restored = newScripts()
        restored.setRecoverySuspended(true)
        restored.attachCatalog(catalog)
        recoverMarketBeforeAdmission(journal, context.filesDir, PluginStateStore(context.filesDir),
            PluginDataCatalog(context.filesDir, 1), {}, scripts = restored)
        restored.setRecoverySuspended(false)
        assertTrue(journal.notice("test.market")!!.applied)
        assertFalse(restored.installedPackages().single().enabled)
        assertTrue(keys().isEmpty())
        assertFalse(newScripts().installedPackages().single().enabled)
    }

    @Test fun scriptDownloadEnforcesExactSixteenMiBBoundaryAndCleansOversize() = exercise {
        for (size in listOf(MARKET_SCRIPT_MAX_BYTES, MARKET_SCRIPT_MAX_BYTES + 1)) {
            val expected = marketDigest(ByteArray(size))
            val verified = index.verified(index.json(type = "script", digest = expected, expires = index.now + 100_000))
            val downloader = MarketDownloader(context.cacheDir, PluginSignatureVerifier { error("APK verifier called") },
                MarketTransfer { _, target, limit ->
                    assertEquals(16L * 1024 * 1024, limit)
                    RandomAccessFile(target, "rw").use { it.setLength(size.toLong()) }
                }, { index.now })
            var consumed = false
            if (size == MARKET_SCRIPT_MAX_BYTES) {
                downloader.useVerified(verified, "test.market", 1) { _, _, _ -> consumed = true }
                assertTrue(consumed)
            } else {
                rejected { downloader.useVerified(verified, "test.market", 1) { _, _, _ -> consumed = true } }
                assertFalse(consumed)
            }
            assertTrue(File(context.cacheDir, "market-downloads").listFiles().orEmpty().isEmpty())
        }
    }
}
