package io.github.bytejuno.thetacore.plugin.market

import android.app.Application
import android.os.Looper
import io.github.bytejuno.thetacore.hook.PublishedHook
import io.github.bytejuno.thetacore.plugin.ManagedPlugin
import io.github.bytejuno.thetacore.plugin.PluginManager
import io.github.bytejuno.thetacore.plugin.PluginManifest
import io.github.bytejuno.thetacore.plugin.PluginState
import io.github.bytejuno.thetacore.ui.plugins.marketInventory
import java.io.IOException
import java.util.Base64
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [33])
class MarketOverhaulTest {
    private val app get() = RuntimeEnvironment.getApplication()

    private fun runOnMainLooper(block: suspend () -> Unit) {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
        val work = scope.async { block() }
        try {
            val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(20)
            while (!work.isCompleted && System.nanoTime() < deadline) {
                shadowOf(Looper.getMainLooper()).idle()
                Thread.yield()
            }
            assertTrue("MarketOverhaulTest timed out", work.isCompleted)
            runBlocking { work.await() }
        } finally {
            scope.cancel()
        }
    }

    @Test fun marketInventoryDeduplicatesMultiTargetHooksAndPrefersCodeOverHook() {
        val codePlugin = ManagedPlugin(
            PluginManifest("io.example.unified", "Unified", "1.0.0", 3, 2, "io.example.Plugin"),
            PluginState(enabled = true),
        )
        val hooks = listOf(
            PublishedHook("io.example.unified", 3, "system", "a.apk", "a".repeat(64), "", true),
            PublishedHook("io.example.unified", 3, "com.heytap.speechassist", "a.apk", "a".repeat(64), "", true),
            PublishedHook("io.example.hookonly", 1, "system", "b.apk", "b".repeat(64), "", false),
            PublishedHook("io.example.hookonly", 2, "com.vendor.app", "c.apk", "c".repeat(64), "", true),
        )
        val inventory = marketInventory(listOf(codePlugin), emptyList(), false, hooks = hooks)
        assertEquals(2, inventory.size)
        val unified = inventory.single { it.id == "io.example.unified" }
        assertEquals(MarketPluginType.CODE, unified.type)
        assertEquals(3L, unified.version)

        val hookOnly = inventory.single { it.id == "io.example.hookonly" }
        assertEquals(MarketPluginType.HOOK, hookOnly.type)
        assertEquals(2L, hookOnly.version)
        assertTrue(hookOnly.enabled)
    }

    @Test fun catalogUsesVerifiedDiskCacheOfflineAndOverlaysExtraSources() = runOnMainLooper {
        val primaryFix = MarketFixture()
        val extraFix = MarketFixture()
        val primaryUrl = "https://primary.example/index.json"
        val extraUrl = "https://extra.example/index.json"
        val primarySource = MarketSource.parse(primaryUrl, Base64.getEncoder().encodeToString(primaryFix.key.public.encoded))!!
        val extraSource = MarketSource.parse(extraUrl, Base64.getEncoder().encodeToString(extraFix.key.public.encoded))!!

        val now = System.currentTimeMillis()
        val primaryRaw = primaryFix.json(expires = now + 100_000)
            .replace("\"test.market\"", "\"test.primary\"")
            .replace("\"Test\"", "\"Primary\"")
            .toByteArray()
        val primarySig = primaryFix.sign(primaryRaw)
        val extraRaw = extraFix.json(expires = now + 100_000)
            .replace("\"test.market\"", "\"test.extra\"")
            .replace("\"Test\"", "\"Extra\"")
            .toByteArray()
        val extraSig = extraFix.sign(extraRaw)

        var offline = false
        val transport = MarketTransfer { url, dest, _ ->
            if (offline) throw IOException("offline")
            when (url) {
                primaryUrl -> dest.writeBytes(primaryRaw)
                "$primaryUrl.sig" -> dest.writeBytes(primarySig)
                extraUrl -> dest.writeBytes(extraRaw)
                "$extraUrl.sig" -> dest.writeBytes(extraSig)
                else -> throw IOException("unexpected url: $url")
            }
        }

        val manager = PluginManager(app)
        val catalog = MarketCatalog(app, manager, transport, defaultSource = primarySource)
        catalog.refresh(primarySource)
        assertNotNull(catalog.index)
        assertEquals(listOf("test.primary"), catalog.index!!.entries.map { it.id })
        assertNull(catalog.failure)

        // Add extra source: overlays test.extra without replacing test.primary.
        catalog.addExtraSource(extraSource)
        assertEquals(listOf("test.extra", "test.primary"), catalog.index!!.entries.map { it.id })

        // Go offline with a brand new MarketCatalog instance:
        // hydrateCachedIndex() restores read-only cachedIndex without network;
        // refresh() stays strictly fail-closed (index == null, failure == market_network_failed) while preserving cachedIndex.
        offline = true
        val offlineCatalog = MarketCatalog(app, manager, transport, defaultSource = primarySource)
        offlineCatalog.hydrateCachedIndex()
        assertNotNull(offlineCatalog.cachedIndex)
        assertEquals(listOf("test.extra", "test.primary"), offlineCatalog.cachedIndex!!.entries.map { it.id })
        offlineCatalog.refresh(primarySource)
        assertNull(offlineCatalog.index)
        assertEquals(io.github.bytejuno.thetacore.R.string.market_network_failed, offlineCatalog.failure)
        assertNotNull(offlineCatalog.cachedIndex)
        assertEquals(listOf("test.extra", "test.primary"), offlineCatalog.cachedIndex!!.entries.map { it.id })

        // Remove extra source cleans it up.
        offline = false
        offlineCatalog.removeExtraSource(extraUrl)
        assertEquals(listOf("test.primary"), offlineCatalog.index!!.entries.map { it.id })
    }
}
