package io.github.bytejuno.thetacore.plugin.market

import io.github.bytejuno.thetacore.plugin.*
import kotlinx.coroutines.*
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.IOException
import io.github.bytejuno.thetacore.web.WebDns
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.coroutines.CoroutineContext

class MarketDownloadTest {
    @get:Rule val temp = TemporaryFolder()
    private val f = MarketFixture()
    private val signer = PluginSignatureVerifier { PluginSigners(listOf("b".repeat(64))) }
    private fun clean() = assertTrue(temp.root.resolve("market-downloads").listFiles().orEmpty().isEmpty())

    @Test fun networkFailureAndDigestMismatchFallBackWithoutExposingUnverifiedBytes() = runBlocking {
        for (badHash in listOf(false, true)) {
            val bytes = f.bundle(); var attempts = 0; var consumed = 0
            val index = f.verified(f.json(digest = marketDigest(bytes)))
            val download = MarketDownloader(temp.root, signer, MarketTransfer { _, file, limit ->
                assertEquals(16L * 1024 * 1024, limit)
                attempts++
                if (attempts == 1) {
                    file.writeText("partial")
                    if (!badHash) throw IOException("offline")
                } else file.writeBytes(bytes)
            }, { f.now })
            download.useVerified(index, "test.market", 1) { file, _, _ -> consumed++; assertArrayEquals(bytes, file.readBytes()) }
            assertEquals(2, attempts); assertEquals(1, consumed); clean()
        }
    }

    @Test fun allMismatchesAndSignerMismatchNeverStage() = runBlocking {
        val bytes = f.bundle(code = true)
        val index = f.verified(f.json(type = "code", digest = marketDigest(bytes), signer = "c".repeat(64)))
        val download = MarketDownloader(temp.root, signer, MarketTransfer { _, file, limit ->
            assertEquals(PACKAGE_MAX_BYTES, limit); file.writeBytes(bytes)
        }, { f.now })
        try { download.useVerified(index, "test.market", 1) { _, _, _ -> fail("staged bad signer") }; fail("accepted") }
        catch (error: PluginPackageException) {
            assertEquals(PluginFailureReason.SIGNER_MISMATCH, error.reason)
            assertEquals(PluginFailureReason.SIGNER_MISMATCH, (error.cause as PluginPackageException).reason)
        }
        val offlineDownload = MarketDownloader(temp.root, signer, MarketTransfer { _, _, _ -> throw IOException("proxy connection failed") }, { f.now })
        try { offlineDownload.useVerified(index, "test.market", 1) { _, _, _ -> fail("staged offline") }; fail("accepted") }
        catch (error: PluginPackageException) {
            assertTrue(error.cause is MarketNetworkException)
            assertEquals(io.github.bytejuno.thetacore.R.string.market_package_network_failed, io.github.bytejuno.thetacore.uiFailure(error).key)
        }
        clean()
    }

    @Test fun expirationDuringDownloadAndConsumerErrorsCleanAndDoNotRetry() = runBlocking {
        val bytes = f.bundle(); var attempts = 0
        val index = f.verified(f.json(digest = marketDigest(bytes)))
        val download = MarketDownloader(temp.root, signer, MarketTransfer { _, file, _ ->
            attempts++; file.writeBytes(bytes); f.now = 2001
        }, { f.now })
        try { download.useVerified(index, "test.market", 1) { _, _, _ -> fail("expired stage") }; fail("accepted") }
        catch (_: PluginPackageException) { }
        assertEquals(1, attempts); clean()
        f.now = 1000; attempts = 0
        val next = MarketDownloader(temp.root, signer, MarketTransfer { _, file, _ -> attempts++; file.writeBytes(bytes) }, { f.now })
        try { next.useVerified(index, "test.market", 1) { _, _, _ -> throw IOException("stage failure") }; fail("accepted") }
        catch (_: IOException) { }
        assertEquals(1, attempts); clean()
    }

    @Test fun mixedMirrorFailuresKeepIntegrityReasonRegardlessOfOrder() = runBlocking {
        for (signerMismatch in listOf(false, true)) {
            val bytes = f.bundle(code = signerMismatch)
            val index = f.verified(f.json(type = if (signerMismatch) "code" else "data",
                digest = marketDigest(bytes), signer = "c".repeat(64)))
            for (networkLast in listOf(false, true)) {
                var attempts = 0
                val download = MarketDownloader(temp.root, signer, MarketTransfer { _, file, _ ->
                    attempts++
                    if ((attempts == 2) == networkLast) throw IOException("offline mirror")
                    if (signerMismatch) file.writeBytes(bytes) else file.writeText("corrupt package")
                }, { f.now })
                try { download.useVerified(index, "test.market", 1) { _, _, _ -> fail("staged invalid package") }; fail("accepted") }
                catch (error: PluginPackageException) {
                    val expected = if (signerMismatch) PluginFailureReason.SIGNER_MISMATCH else PluginFailureReason.PACKAGE_DIGEST_MISMATCH
                    assertEquals(expected, error.reason)
                    assertEquals(io.github.bytejuno.thetacore.failureText(expected).key, io.github.bytejuno.thetacore.uiFailure(error).key)
                }
                assertEquals(2, attempts)
                clean()
            }
        }
    }

    @Test fun cancellationWaitsForTransferAndDeletesPartialFile() = runBlocking {
        val started = CompletableDeferred<Unit>()
        val download = MarketDownloader(temp.root, signer, MarketTransfer { _, file, _ ->
            file.writeText("partial"); started.complete(Unit); awaitCancellation()
        }, { f.now })
        val job = launch { download.useVerified(f.verified(), "test.market", 1) { _, _, _ -> fail("cancelled stage") } }
        started.await(); job.cancelAndJoin(); clean()
    }

    @Test fun cancellationAtFileCreationReturnDeletesOwnedFileBeforeCompleting() {
        val caller = PausedDispatcher()
        val files = PausedDispatcher()
        val scope = CoroutineScope(SupervisorJob() + caller)
        val index = f.verified()
        var transfers = 0
        var installs = 0
        val download = MarketDownloader(temp.root, signer, MarketTransfer { _, _, _ -> transfers++ }, { f.now }, files)
        val work = scope.launch {
            download.useVerified(index, "test.market", 1) { _, _, _ -> installs++ }
        }
        try {
            caller.runNext()
            files.runNext()
            // Creation has finished, but the caller cannot resume until we run its queue.
            val created = temp.root.resolve("market-downloads").listFiles()!!.single()
            assertTrue(created.isFile)
            work.cancel()
            caller.runNext()
            assertFalse("download completed before cleanup", work.isCompleted)
            files.runNext()
            caller.runNext()
            assertTrue("cancelled download did not complete cleanup", work.isCompleted)
            assertTrue(work.isCancelled)
            assertEquals(0, transfers)
            assertEquals(0, installs)
            clean()
        } finally { scope.cancel() }
    }

    private class PausedDispatcher : CoroutineDispatcher() {
        private val tasks = ArrayDeque<Runnable>()
        override fun dispatch(context: CoroutineContext, block: Runnable) { tasks.addLast(block) }
        fun runNext() = tasks.removeFirst().run()
    }

    @Test fun realHttpDnsDeadlineFallsBackWhileCallerRemainsActive() = runBlocking {
        val bytes = f.bundle(); var attempts = 0; var consumed = 0
        val dnsCancelled = AtomicBoolean()
        val http = MarketHttp(dns = WebDns { _, _ -> { dnsCancelled.set(true) } })
        val download = MarketDownloader(temp.root, signer, MarketTransfer { url, file, limit ->
            attempts++
            if (attempts == 1) http.download(url, file, limit) else file.writeBytes(bytes)
        }, { f.now })
        // Exercise the production 60-second deadline, not a changed timeout or mock success.
        download.useVerified(f.verified(f.json(digest = marketDigest(bytes))), "test.market", 1) { file, _, _ ->
            consumed++; assertArrayEquals(bytes, file.readBytes())
        }
        assertTrue(currentCoroutineContext().isActive)
        assertTrue(dnsCancelled.get()); assertEquals(2, attempts); assertEquals(1, consumed); clean()
    }

    @Test fun callerDeadlineAndExplicitCancellationNeverTryAnotherMirror() = runBlocking {
        for (deadline in listOf(false, true)) {
            var attempts = 0
            val started = CompletableDeferred<Unit>(); val dnsCancelled = AtomicBoolean()
            val http = MarketHttp(dns = WebDns { _, _ -> started.complete(Unit); { dnsCancelled.set(true) } })
            val download = MarketDownloader(temp.root, signer, MarketTransfer { url, file, limit ->
                attempts++; http.download(url, file, limit)
            }, { f.now })
            val job = launch {
                if (deadline) withTimeout(100) {
                    download.useVerified(f.verified(), "test.market", 1) { _, _, _ -> fail("cancelled stage") }
                } else download.useVerified(f.verified(), "test.market", 1) { _, _, _ -> fail("cancelled stage") }
            }
            started.await()
            if (!deadline) job.cancel()
            job.join()
            assertTrue(job.isCancelled); assertTrue(dnsCancelled.get()); assertEquals(1, attempts); clean()
        }
    }
}
