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
import java.io.IOException
import java.nio.file.Files
import java.util.concurrent.TimeUnit

/** Real manager mutation gate, stores and data activation on an API 33 Robolectric runtime.
 * Fixtures sign with desktop JCA and the catalog verifies with its production verifier. */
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

    @Test fun officialKeyAndDefaultSurviveCustomSourceRoundTripWithoutEagerDownloads() = exercise { context, f ->
        val official = OFFICIAL_MARKET_SOURCE
        assertEquals(MarketSource.parse(OFFICIAL_MARKET_INDEX_URL, OFFICIAL_MARKET_PUBLIC_KEY_BASE64), official)
        val key = official.publicKey()
        assertEquals(44, key.size)
        val digest = java.security.MessageDigest.getInstance("SHA-256").digest(key)
        assertEquals("e2b88589c53c0197961fa913782ef65bd2317f1feb5717b9213d1dba0fe16284", digest.joinToString("") { "%02x".format(it) })
        val manager = PluginManager(context)
        val requests = mutableListOf<String>()
        val raw = f.json(expires = f.now + 100_000).toByteArray()
        val transfer = MarketTransfer { address, file, _ ->
            requests += address
            file.writeBytes(if (address.endsWith(".sig")) f.sign(raw) else raw)
        }
        val catalog = MarketCatalog(context, manager, transfer)
        assertEquals(official, catalog.source)
        assertFalse(catalog.isCustomSource)
        val custom = checkNotNull(MarketSource.parse("https://example.org/index.json",
            java.util.Base64.getEncoder().encodeToString(f.key.public.encoded)))
        catalog.configure(custom)
        val restored = MarketCatalog(context, manager, transfer)
        assertTrue(restored.isCustomSource)
        assertEquals(custom, restored.source)
        assertTrue(requests.isEmpty())
        restored.refresh(custom)
        assertNotNull(restored.index)
        restored.configure(null)
        assertNull(restored.index)
        assertEquals(official, restored.source)
        assertFalse(restored.isCustomSource)
        assertEquals(official, MarketCatalog(context, manager, transfer).source)
        restored.refresh(official)
        assertEquals(listOf(custom.url, custom.url + ".sig", official.url, official.url + ".sig"), requests)
        assertNull(restored.index) // The previous maintainer's signature no longer verifies.
        assertEquals(io.github.bytejuno.thetacore.R.string.market_signature_failed, restored.failure)
    }

    @Test fun invalidPreferenceTypeBlocksDiscoveryUntilExplicitReset() = exercise { context, _ ->
        val prefs = context.getSharedPreferences("market-source", Context.MODE_PRIVATE)
        val manager = PluginManager(context)
        for (field in listOf("url", "key")) {
            prefs.edit().putString("url", OFFICIAL_MARKET_INDEX_URL)
                .putString("key", OFFICIAL_MARKET_PUBLIC_KEY_BASE64).putInt(field, 1).apply()
            val catalog = MarketCatalog(context, manager, MarketTransfer { _, _, _ -> fail("unexpected download") })
            assertTrue(catalog.isCustomSource)
            assertNull(catalog.source)
            catalog.refresh(OFFICIAL_MARKET_SOURCE)
            catalog.configure(null)
            assertFalse(catalog.isCustomSource)
            assertEquals(OFFICIAL_MARKET_SOURCE, catalog.source)
            assertFalse(prefs.contains("url"))
            assertFalse(prefs.contains("key"))
            assertEquals(OFFICIAL_MARKET_SOURCE, MarketCatalog(context, manager).source)
        }
    }

    @Test fun customSourceRefreshRequiresExactSignatureAndCannotReuseFailedOrExpiredIndex() = exercise { context, f ->
        val url = "https://example.org/releases/index.json?channel=stable"
        val source = checkNotNull(MarketSource.parse(url, java.util.Base64.getEncoder().encodeToString(f.key.public.encoded)))
        var bytes = f.json(expires = f.now + 100_000).toByteArray()
        var signature = f.sign(bytes)
        val requests = mutableListOf<String>()
        val manager = PluginManager(context)
        val catalog = MarketCatalog(context, manager, MarketTransfer { address, file, limit ->
            requests += address
            val expected = if (address == url) MARKET_INDEX_MAX_BYTES.toLong() else 64L
            assertEquals(expected, limit)
            file.writeBytes(if (address == url) bytes else signature)
        }, defaultSource = null)
        assertNull(catalog.source)
        catalog.refresh(source)
        assertTrue(requests.isEmpty())
        catalog.configure(source)
        assertEquals(source, MarketCatalog(context, manager).source)
        catalog.refresh(source)
        assertEquals(listOf(url, "https://example.org/releases/index.json.sig?channel=stable"), requests)
        assertEquals("test.market", catalog.index!!.entries.single().id)
        signature[0] = signature[0].inc()
        catalog.refresh(source)
        assertNull(catalog.index)
        assertEquals(io.github.bytejuno.thetacore.R.string.market_signature_failed, catalog.failure)
        try { catalog.stage("test.market", 1, PluginImportSession()); fail("invalid source staged") }
        catch (_: PluginPackageException) { }
        var offline = true
        val statefulCatalog = MarketCatalog(context, manager, MarketTransfer { address, file, _ ->
            if (offline) throw IOException("proxy unreachable")
            file.writeBytes(if (address == url) bytes else signature)
        }, defaultSource = null)
        statefulCatalog.configure(source)
        statefulCatalog.refresh(source)
        assertNull(statefulCatalog.index)
        assertEquals(io.github.bytejuno.thetacore.R.string.market_network_failed, statefulCatalog.failure)
        offline = false
        bytes = "{not-valid-json".toByteArray()
        signature = f.sign(bytes)
        statefulCatalog.refresh(source)
        assertNull(statefulCatalog.index)
        assertEquals(io.github.bytejuno.thetacore.R.string.market_load_failed, statefulCatalog.failure)
        bytes = f.json(expires = f.now - 1).toByteArray()
        signature = f.sign(bytes)
        catalog.refresh(source)
        assertNull(catalog.index)
        assertEquals(io.github.bytejuno.thetacore.R.string.market_expired, catalog.failure)
        catalog.configure(null)
        assertNull(MarketCatalog(context, manager, defaultSource = null).source)
        assertTrue(context.cacheDir.listFiles().orEmpty().none { it.name.startsWith("market-index-") })
    }

    @Test fun customSourceLengthIncludesEncodedPathAndSignatureSuffix() = exercise { _, f ->
        val key = java.util.Base64.getEncoder().encodeToString(f.key.public.encoded)
        val prefix = "https://example.org/"
        val limit = prefix + "a".repeat(2048 - prefix.length - ".sig".length)
        assertNotNull(MarketSource.parse(limit, key))
        assertNull(MarketSource.parse(limit + "a", key))
        assertNull(MarketSource.parse(prefix + "\u6587/".repeat(210) + "index.json", key))
    }

    @Test fun realHttpSizeLimitsDistinguishSignatureAndIndexContentErrors() = exercise { context, f ->
        MarketHttpTest.Https().use { h ->
            val source = checkNotNull(MarketSource.parse("https://market.test/index.json",
                java.util.Base64.getEncoder().encodeToString(f.key.public.encoded)))
            val catalog = MarketCatalog(context, PluginManager(context), h.http(), defaultSource = null)
            catalog.configure(source)
            for (chunked in listOf(false, true)) {
                for (size in listOf(63, 65, 128)) {
                    h.server.enqueue(mockwebserver3.MockResponse.Builder().body(f.json(expires = f.now + 100_000)).build())
                    h.server.enqueue(mockwebserver3.MockResponse.Builder().apply {
                        if (chunked) chunkedBody("x".repeat(size), 16) else body("x".repeat(size))
                    }.build())
                    catalog.refresh(source)
                    assertNull(catalog.index)
                    assertEquals(io.github.bytejuno.thetacore.R.string.market_signature_failed, catalog.failure)
                }
                h.server.enqueue(mockwebserver3.MockResponse.Builder().apply {
                    val content = "x".repeat(MARKET_INDEX_MAX_BYTES + 1)
                    if (chunked) chunkedBody(content, 8192) else body(content)
                }.build())
                catalog.refresh(source)
                assertNull(catalog.index)
                assertEquals(io.github.bytejuno.thetacore.R.string.market_load_failed, catalog.failure)
            }
            assertTrue(context.cacheDir.listFiles().orEmpty().none { it.name.startsWith("market-index-") })
        }
    }

    @Test fun removingSourceDuringDownloadPersistsAndDiscardsTheLateIndex() = exercise { context, f ->
        val url = "https://example.org/index.json"
        val source = checkNotNull(MarketSource.parse(url, java.util.Base64.getEncoder().encodeToString(f.key.public.encoded)))
        val raw = f.json(expires = f.now + 100_000).toByteArray()
        val started = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        val manager = PluginManager(context)
        val catalog = MarketCatalog(context, manager, MarketTransfer { address, file, _ ->
            started.complete(Unit)
            release.await()
            file.writeBytes(if (address == url) raw else f.sign(raw))
        })
        catalog.configure(source)
        coroutineScope {
            val refresh = launch { catalog.refresh(source) }
            started.await()
            try {
                val edit = launch(start = CoroutineStart.UNDISPATCHED) { catalog.configure(null) }
                assertTrue("source edit waited for download", edit.isCompleted)
                assertEquals(OFFICIAL_MARKET_SOURCE, MarketCatalog(context, manager).source)
                assertFalse(catalog.loading)
            } finally {
                release.complete(Unit)
            }
            refresh.join()
        }
        assertNull(catalog.index)
        assertNull(catalog.failure)
    }

    @Test fun stageRequiresBothConfirmationsAndRevocationUsesNormalDisableWithManualReenable() = exercise { context, f ->
        val manager = PluginManager(context)
        val bytes = f.bundle()
        val download = MarketDownloader(context.cacheDir, PluginSignatureVerifier { error("data only") },
            MarketTransfer { _, file, _ -> file.writeBytes(bytes) }, { f.now })
        val engine = MarketEngine(manager, download, listOf(f.key.public.encoded), { f.now }, officialSource = true)
        suspend fun accept(revoked: Boolean = false) {
            val raw = f.json(digest = marketDigest(bytes), revoked = revoked, expires = f.now + 100_000).toByteArray()
            engine.accept(raw, f.sign(raw))
        }
        accept()
        val session = PluginImportSession()
        val stage = (engine.stage("test.market", 1, session) as MarketStage.Data).staged
        assertTrue(checkNotNull(session.marketConfirmation).officialSource)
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
        assertFalse(checkNotNull(session.marketConfirmation).officialSource)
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

    @Test fun pendingDataRevocationRecoversBeforeColdActivationWithoutIndex() = checkPendingColdRestore(false)
    @Test fun pendingCodeRevocationRecoversBeforeColdLoadingWithoutIndex() = checkPendingColdRestore(true)
    @Test fun dataManualEnableWaitsForReceiptAndSurvivesRefreshAndRestart() = checkReceiptFailure(true)
    @Test fun codeManualEnableWaitsForReceiptAndSurvivesRefreshAndRestart() = checkReceiptFailure(false)
    @Test fun failedDataColdRecoveryBlocksAdmissionAndCanRetry() = checkColdReceiptFailure(false)
    @Test fun failedCodeColdRecoveryBlocksAdmissionAndCanRetry() = checkColdReceiptFailure(true)
    @Test fun dataReplacementSettlesPendingRevocationBeforePublication() = checkReplacementRecovery(false)
    @Test fun codeReplacementSettlesPendingRevocationBeforePublication() = checkReplacementRecovery(true)

    private fun checkReplacementRecovery(code: Boolean) = exercise { context, f ->
        val manager = installFixture(context, f, code)
        val index = f.verified(f.json(type = if (code) "code" else "data", versionRevoked = true,
            expires = f.now + 100_000))
        // Leave a real manager decision pending before desired disable can commit.
        val blocker = context.filesDir.resolve(if (code) "plugin-state/test.market.properties" else "plugin-theme-revocations")
        val stateBytes = if (code) blocker.readBytes() else null
        if (code) { assertTrue(blocker.delete()); assertTrue(blocker.mkdir()) }
        else { assertFalse(blocker.exists()); blocker.writeText("preference journal unavailable") }
        try { manager.applyMarketRevocations(index); fail("disable failure swallowed") }
        catch (_: IOException) { }
        assertFalse(manager.marketNotice("test.market")!!.applied)
        assertTrue(blocker.delete())
        stateBytes?.let(blocker::writeBytes)
        assertTrue(durableEnabled(context, code))

        val session = PluginImportSession()
        if (code) {
            val store = PluginManager::class.java.getDeclaredField("store").apply { isAccessible = true }.get(manager) as PluginStore
            session.code = store.stage(f.bundle(code = true, versionCode = 2).inputStream())
        } else {
            val catalog = PluginManager::class.java.getDeclaredField("dataCatalog").apply { isAccessible = true }
                .get(manager) as PluginDataCatalog
            session.data = catalog.stage(f.bundle(versionCode = 2).inputStream())
        }
        val stagedCode = session.code
        val stagedData = session.data
        suspend fun installReplacement() {
            if (code) manager.install(checkNotNull(stagedCode), session, allowCodeOnlyRollback = true)
            else manager.installData(session, checkNotNull(stagedData), stagedData.sha256, true)
        }
        // Recovery must finish its receipt too. Failure must leave the confirmation retryable.
        val receiptBlocker = context.filesDir.resolve("market-revocations/receipts").apply { writeText("unavailable") }
        try { installReplacement(); fail("published before pending revocation completed") }
        catch (_: IOException) { }
        assertSame(stagedCode, session.code); assertSame(stagedData, session.data)
        assertFalse(durableEnabled(context, code))
        assertFalse(manager.marketNotice("test.market")!!.applied)
        if (code) assertEquals(1L, manager.plugins.single().manifest.versionCode)
        else assertEquals(1L, manager.dataPlugins.single().selection.state.version)
        assertTrue(receiptBlocker.delete())
        installReplacement()
        assertFalse(durableEnabled(context, code))
        assertTrue(manager.marketNotice("test.market")!!.applied)
        if (code) assertEquals(2L, manager.plugins.single().manifest.versionCode)
        else { assertEquals(2L, manager.dataPlugins.single().selection.state.version); assertFalse(manager.dataPlugins.single().active) }
        // The old decision cannot later undo an explicit enable of the replacement.
        if (code) manager.setEnabled("test.market", true) else manager.setDataEnabled("test.market", true)
        val restored = fixtureManager(context)
        restored.restore(skipPlugins = code)
        restored.applyMarketRevocations(index)
        assertTrue(durableEnabled(context, code))
        if (!code) assertTrue(restored.dataPlugins.single().active)
    }

    private fun fixtureManager(context: Context): PluginManager = PluginManager(context).also { manager ->
        val store = PluginManager::class.java.getDeclaredField("store").apply { isAccessible = true }.get(manager) as PluginStore
        PluginStore::class.java.getDeclaredField("verifier").apply { isAccessible = true }
            .set(store, PluginSignatureVerifier { PluginSigners(listOf("b".repeat(64))) })
    }

    private suspend fun installFixture(context: Context, f: MarketFixture, code: Boolean): PluginManager {
        val manager = fixtureManager(context)
        // APK fixture has no executable dex. Safe mode isolates persistence from platform loading.
        manager.restore(skipPlugins = code)
        if (code) {
            val store = PluginManager::class.java.getDeclaredField("store").apply { isAccessible = true }.get(manager) as PluginStore
            val staged = store.stage(f.bundle(code = true).inputStream())
            manager.install(staged, PluginImportSession().apply { this.code = staged })
        } else {
            val catalog = PluginManager::class.java.getDeclaredField("dataCatalog").apply { isAccessible = true }
                .get(manager) as PluginDataCatalog
            val staged = catalog.stage(f.bundle().inputStream())
            manager.installData(PluginImportSession().apply { data = staged }, staged, staged.sha256, true)
        }
        return manager
    }

    private fun revocation(f: MarketFixture, code: Boolean) =
        f.verified(f.json(type = if (code) "code" else "data", revoked = true, expires = f.now + 100_000))

    private suspend fun leavePending(context: Context, f: MarketFixture, code: Boolean) {
        try {
            MarketRevocations(context.filesDir).apply(revocation(f, code),
                listOf(MarketInstalled("test.market", 1, if (code) MarketPluginType.CODE else MarketPluginType.DATA))) {
                throw IOException("interrupted before durable disable")
            }
            fail("disable failure swallowed")
        } catch (_: IOException) { }
        assertFalse(MarketRevocations(context.filesDir).notice("test.market")!!.applied)
    }

    private fun durableEnabled(context: Context, code: Boolean) = if (code)
        PluginStateStore(context.filesDir).read("test.market").enabled
    else PluginDataStateStore(context.filesDir).read("test.market")!!.enabled

    private fun assertNotAdmitted(manager: PluginManager, code: Boolean) {
        if (code) {
            assertFalse(manager.plugins.single().enabled)
            assertNull(manager.plugins.single().runtime)
            val gate = PluginManager::class.java.getDeclaredField("gate").apply { isAccessible = true }.get(manager) as PluginLoadGate
            assertFalse("revoked code reached loading", gate.wasAttempted("test.market"))
        } else assertFalse(manager.dataPlugins.single().active)
    }

    private fun checkPendingColdRestore(code: Boolean) = exercise { context, f ->
        installFixture(context, f, code)
        leavePending(context, f, code)
        assertTrue(durableEnabled(context, code))
        if (code) {
            val states = PluginStateStore(context.filesDir)
            states.write("test.market", states.read("test.market").copy(resumeAfterRollback = true))
        }
        val restored = fixtureManager(context)
        restored.restore() // No safe mode and no index refresh: recovery must precede admission.
        assertFalse(durableEnabled(context, code))
        assertNotAdmitted(restored, code)
        assertTrue(restored.marketNotice("test.market")!!.applied)
        if (code) assertFalse(PluginStateStore(context.filesDir).read("test.market").resumeAfterRollback)
    }

    private fun checkReceiptFailure(data: Boolean) = exercise { context, f ->
        val code = !data
        val manager = installFixture(context, f, code)
        val blocker = context.filesDir.resolve("market-revocations/receipts").apply { checkNotNull(parentFile).mkdirs(); writeText("not a directory") }
        try { manager.applyMarketRevocations(revocation(f, code)); fail("receipt failure swallowed") }
        catch (_: IOException) { }
        assertFalse(durableEnabled(context, code)) // Disable committed; receipt did not.
        assertFalse(manager.marketNotice("test.market")!!.applied)
        suspend fun enable() {
            if (code) manager.setEnabled("test.market", true) else manager.setDataEnabled("test.market", true)
        }
        try { enable(); fail("enable reported success before older intent completed") }
        catch (_: IOException) { }
        assertFalse(durableEnabled(context, code))
        assertTrue(blocker.delete())
        enable()
        assertTrue(durableEnabled(context, code))
        assertTrue(manager.marketNotice("test.market")!!.applied)
        manager.applyMarketRevocations(revocation(f, code))
        assertTrue(durableEnabled(context, code))
        val restored = fixtureManager(context)
        restored.restore(skipPlugins = code) // Code fixture checks desired state, not dex execution.
        assertTrue(durableEnabled(context, code))
        restored.applyMarketRevocations(revocation(f, code))
        assertTrue(durableEnabled(context, code))
        if (data) assertTrue(restored.dataPlugins.single().active)
    }

    private fun checkColdReceiptFailure(code: Boolean) = exercise { context, f ->
        installFixture(context, f, code)
        leavePending(context, f, code)
        val blocker = context.filesDir.resolve("market-revocations/receipts").apply { writeText("not a directory") }
        val restored = fixtureManager(context)
        try { restored.restore(); fail("failed recovery admitted plugins") }
        catch (_: IOException) { }
        assertFalse(restored.dataThemesReady)
        assertTrue(restored.plugins.isEmpty()); assertTrue(restored.dataPlugins.isEmpty())
        assertFalse(MarketRevocations(context.filesDir).notice("test.market")!!.applied)
        assertTrue(blocker.delete())
        restored.restore()
        assertNotAdmitted(restored, code)
        assertTrue(restored.marketNotice("test.market")!!.applied)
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
