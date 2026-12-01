package io.github.bytejuno.thetacore.plugin.market

import android.app.Application
import android.content.Context
import android.content.ContextWrapper
import android.os.Looper
import io.github.bytejuno.thetacore.plugin.*
import kotlinx.coroutines.*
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
}
