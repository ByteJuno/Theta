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
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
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
        catch (error: PluginPackageException) { assertEquals(PluginFailureReason.SIGNER_MISMATCH, (error.cause as PluginPackageException).reason) }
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

    @Test fun cancellationWaitsForTransferAndDeletesPartialFile() = runBlocking {
        val started = CompletableDeferred<Unit>()
        val download = MarketDownloader(temp.root, signer, MarketTransfer { _, file, _ ->
            file.writeText("partial"); started.complete(Unit); awaitCancellation()
        }, { f.now })
        val job = launch { download.useVerified(f.verified(), "test.market", 1) { _, _, _ -> fail("cancelled stage") } }
        started.await(); job.cancelAndJoin(); clean()
    }

    @Test fun cancellationAtFileCreationReturnDeletesOwnedFileBeforeCompleting() {
        val dispatcher = PausedDispatcher()
        val scope = CoroutineScope(SupervisorJob() + dispatcher)
        val index = f.verified()
        var transfers = 0
        val download = MarketDownloader(temp.root, signer, MarketTransfer { _, _, _ -> transfers++ }, { f.now })
        val work = scope.async {
            download.useVerified(index, "test.market", 1) { _, _, _ -> fail("cancelled stage") }
        }
        try {
            dispatcher.next().run()
            // The IO block has created the real file; hold its return to the caller.
            val returnFromCreation = dispatcher.next()
            assertEquals(1, temp.root.resolve("market-downloads").listFiles().orEmpty().size)
            work.cancel()
            returnFromCreation.run()
            val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5)
            while (!work.isCompleted && System.nanoTime() < deadline) {
                dispatcher.tasks.poll(100, TimeUnit.MILLISECONDS)?.run()
            }
            assertTrue("cancelled download did not complete cleanup", work.isCompleted)
            assertTrue(work.isCancelled)
            assertEquals(0, transfers)
            clean()
        } finally { scope.cancel() }
    }

    private class PausedDispatcher : CoroutineDispatcher() {
        val tasks = LinkedBlockingQueue<Runnable>()
        override fun dispatch(context: CoroutineContext, block: Runnable) { tasks.add(block) }
        fun next(): Runnable = checkNotNull(tasks.poll(5, TimeUnit.SECONDS)) { "No continuation dispatched" }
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
