package io.github.bytejuno.thetacore.plugin.market

import android.app.Application
import android.content.Context
import android.content.ContextWrapper
import android.os.Looper
import io.github.bytejuno.thetacore.plugin.*
import kotlinx.coroutines.*
import kotlinx.coroutines.sync.Mutex
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.io.File
import java.nio.file.Files
import java.util.concurrent.TimeUnit

/** Real manager mutation gate, stores and data activation on an API 33 Robolectric runtime.
 * No APK signature/platform-device claim: Ed25519 runs on the desktop JCA provider. */
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [33])
class MarketManagerTest {
    private fun exercise(block: suspend (Context, MarketFixture) -> Unit) {
        val root = Files.createTempDirectory("market-manager").toFile()
        val context = object : ContextWrapper(RuntimeEnvironment.getApplication()) {
            override fun getFilesDir(): File = root.resolve("files").apply { mkdirs() }
            override fun getCacheDir(): File = root.resolve("cache").apply { mkdirs() }
            override fun getNoBackupFilesDir(): File = root.resolve("preferences").apply { mkdirs() }
            override fun getApplicationContext(): Context = this
        }
        val f = MarketFixture().apply { now = System.currentTimeMillis() }
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
        val work = scope.async { block(context, f) }
        try {
            val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(20)
            while (!work.isCompleted && System.nanoTime() < deadline) {
                shadowOf(Looper.getMainLooper()).idle()
                Thread.yield()
            }
            assertTrue("manager operation did not finish", work.isCompleted)
            runBlocking { work.await() }
        } finally { scope.cancel(); root.deleteRecursively() }
    }

    @Test fun stageRequiresBothConfirmationsAndRevocationUsesNormalDisableWithManualReenable() = exercise { context, f ->
        val manager = PluginManager(context)
        val bytes = f.bundle()
        val download = MarketDownloader(context.cacheDir, PluginSignatureVerifier { error("data only") },
            MarketTransfer { _, file, _ -> file.writeBytes(bytes) }, { f.now })
        val engine = MarketEngine(manager, download, listOf(f.key.public.encoded), { f.now })
        suspend fun accept(revoked: Boolean = false) {
            val raw = f.json(digest = marketDigest(bytes), revoked = revoked, expires = f.now + 100_000).toByteArray()
            engine.accept(raw, f.sign(raw))
        }
        accept()
        val session = PluginImportSession()
        val stage = (engine.stage("test.market", 1, session) as MarketStage.Data).staged
        assertTrue(manager.dataInventory.isEmpty())
        try { manager.installData(session, stage, stage.sha256, true); fail("missing authority disclosure") }
        catch (_: PluginPackageException) { }
        manager.installData(session, stage, stage.sha256, true, marketAuthorityAcknowledged = true)
        assertTrue(manager.dataPlugins.single().active)
        accept(revoked = true)
        assertFalse(manager.dataPlugins.single().active)
        assertTrue(manager.marketNotice("test.market")!!.applied)
        manager.setDataEnabled("test.market", true)
        accept(revoked = true)
        assertTrue(manager.dataPlugins.single().active)
        val restored = PluginManager(context)
        restored.restore()
        assertTrue(restored.dataPlugins.single().active)
        assertEquals("Withdrawn source", restored.marketNotice("test.market")!!.reason)
    }

    @Test fun expiryAndRefreshedRevocationInvalidateAnAlreadyOpenConfirmation() = exercise { context, f ->
        val manager = PluginManager(context); val bytes = f.bundle()
        val downloader = MarketDownloader(context.cacheDir, PluginSignatureVerifier { error("data only") },
            MarketTransfer { _, file, _ -> file.writeBytes(bytes) }, { f.now })
        val engine = MarketEngine(manager, downloader, listOf(f.key.public.encoded), { f.now })
        val expiry = f.now + 100_000
        val raw = f.json(digest = marketDigest(bytes), expires = expiry).toByteArray()
        engine.accept(raw, f.sign(raw))
        val session = PluginImportSession()
        val stage = (engine.stage("test.market", 1, session) as MarketStage.Data).staged
        f.now = expiry + 1
        try { manager.installData(session, stage, stage.sha256, true, true); fail("expired confirmation") }
        catch (_: PluginPackageException) { }
        f.now = System.currentTimeMillis()
        val revoked = f.json(digest = marketDigest(bytes), versionRevoked = true, expires = expiry).toByteArray()
        engine.accept(revoked, f.sign(revoked))
        try { manager.installData(session, stage, stage.sha256, true, true); fail("revoked confirmation") }
        catch (_: PluginPackageException) { }
        assertTrue(manager.dataInventory.isEmpty())
        manager.discardImport(session)
        assertTrue(context.filesDir.resolve("plugin-data-staging").listFiles().orEmpty().isEmpty())
    }

    @Test fun sourceRepositoryOrCommitChangeInvalidatesOpenConfirmation() = exercise { context, f ->
        val manager = PluginManager(context); val bytes = f.bundle()
        val downloader = MarketDownloader(context.cacheDir, PluginSignatureVerifier { error("data only") },
            MarketTransfer { _, file, _ -> file.writeBytes(bytes) }, { f.now })
        val engine = MarketEngine(manager, downloader, listOf(f.key.public.encoded), { f.now })
        suspend fun accept(repository: String = "https://source.test/version-repo", commit: String = "c".repeat(40)) {
            val raw = f.json(digest = marketDigest(bytes), expires = f.now + 100_000,
                repositoryUrl = repository, commit = commit).toByteArray()
            engine.accept(raw, f.sign(raw))
        }
        for (changeCommit in listOf(false, true)) {
            accept()
            val session = PluginImportSession()
            val stage = (engine.stage("test.market", 1, session) as MarketStage.Data).staged
            assertEquals("c".repeat(40), session.marketConfirmation!!.version.commit)
            if (changeCommit) accept(commit = "d".repeat(40)) else accept(repository = "https://other.test/repo")
            try { manager.installData(session, stage, stage.sha256, true, true); fail("source identity changed") }
            catch (_: PluginPackageException) { }
            assertTrue(manager.dataInventory.isEmpty())
            manager.discardImport(session)
        }
    }

    @Test fun cancelledWaiterFinishesBeforeOperationGateIsReleased() = exercise { context, f ->
        val manager = PluginManager(context)
        val gate = PluginManager::class.java.getDeclaredField("operations").apply { isAccessible = true }.get(manager) as Mutex
        val (entry, version) = f.verified(f.json(expires = f.now + 100_000)).selection("test.market", 1, f.now)
        val session = PluginImportSession()
        gate.lock()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        val job = scope.launch(start = CoroutineStart.UNDISPATCHED) {
            manager.stageMarket(File(context.cacheDir, "never-opened"), session, MarketConfirmation(entry, version) {})
        }
        try {
            assertFalse(job.isCompleted)
            job.cancel()
            // Leave the Main.immediate/Unconfined event loop so cancellation can resume.
            // The gate stays locked throughout; a requeued cleanup cannot finish this join.
            val completed = withContext(Dispatchers.Default) { withTimeoutOrNull(1_000) { job.join(); true } }
            assertEquals("cancelled waiter requeued cleanup behind operation gate", true, completed)
            assertTrue(gate.isLocked)
            assertNull(session.code); assertNull(session.data); assertNull(session.marketConfirmation)
            assertTrue(context.filesDir.resolve("plugin-data-staging").listFiles().orEmpty().isEmpty())
        } finally { gate.unlock(); job.join(); scope.cancel() }
    }

    @Test fun revokingRunningVersionAfterUpdateUsesNormalDisable() = checkCodeRevocation(1)
    @Test fun revokingPendingVersionAfterUpdateUsesNormalDisable() = checkCodeRevocation(2)

    private fun checkCodeRevocation(revokedVersion: Long) = exercise { context, f ->
        val manager = PluginManager(context)
        val store = PluginManager::class.java.getDeclaredField("store").apply { isAccessible = true }.get(manager) as PluginStore
        // Signature fixture isolates manager lifecycle, not an APK cryptographic acceptance test.
        PluginStore::class.java.getDeclaredField("verifier").apply { isAccessible = true }
            .set(store, PluginSignatureVerifier { PluginSigners(listOf("b".repeat(64))) })
        manager.restore(skipPlugins = true)
        suspend fun install(version: Long) {
            val staged = store.stage(f.bundle(code = true, versionCode = version).inputStream())
            val session = PluginImportSession().apply { code = staged }
            manager.install(staged, session, allowCodeOnlyRollback = true)
        }
        install(1)
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
        val data = File(context.filesDir, "runtime-settings").apply { mkdirs() }
        val host = HostPluginContext("test.market", context, data, scope, PluginExecutionBudget(),
            PluginSettingsStorage(data, androidPluginSettingsCipher("test.market")), onFault = {})
        val runtime = PluginRuntime(host, 1).apply { active = true }
        manager.plugins.single().runtime = runtime
        try {
            install(2)
            assertEquals(2L, manager.plugins.single().manifest.versionCode)
            assertEquals(1L, manager.plugins.single().runtime!!.version)
            assertTrue(runtime.active)
            val raw = f.json(type = "code", versionRevoked = true, expires = f.now + 100_000)
                .replace("\"versionCode\":1", "\"versionCode\":$revokedVersion")
            manager.applyMarketRevocations(f.verified(raw))
            assertFalse(runtime.active); assertFalse(manager.plugins.single().enabled)
            assertFalse(PluginStateStore(context.filesDir).read("test.market").enabled)
            assertEquals(revokedVersion, manager.marketNotice("test.market")!!.versionCode)
            assertTrue(manager.marketNotice("test.market")!!.applied)
            manager.setEnabled("test.market", true)
            manager.applyMarketRevocations(f.verified(raw))
            assertTrue(manager.plugins.single().enabled)
            assertTrue(PluginStateStore(context.filesDir).read("test.market").enabled)
        } finally { host.scope.cancel(); scope.cancel() }
    }
}
