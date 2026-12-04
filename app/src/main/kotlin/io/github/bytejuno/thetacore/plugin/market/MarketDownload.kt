package io.github.bytejuno.thetacore.plugin.market

import io.github.bytejuno.thetacore.agent.transport.SharedHttpClient
import io.github.bytejuno.thetacore.hook.HOOK_LIMIT
import io.github.bytejuno.thetacore.plugin.*
import io.github.bytejuno.thetacore.web.*
import kotlinx.coroutines.*
import okhttp3.*
import java.io.File
import java.io.IOException
import java.net.Proxy
import java.nio.file.Files
import java.security.MessageDigest
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

internal fun interface MarketTransfer {
    suspend fun download(url: String, target: File, maxBytes: Long)
}

/** One bounded attempt, including DNS and redirects. Public addresses are validated on every
 * hop and pinned to socket DNS; pooled peers are rechecked, credentials/proxies are not inherited.
 * Blocking file/socket IO completes before cancellation returns, so cleanup cannot race a writer. */
internal class MarketHttp(
    private val client: OkHttpClient = SharedHttpClient.instance,
    private val dns: WebDns = AndroidWebDns,
) : MarketTransfer {
    override suspend fun download(url: String, target: File, maxBytes: Long) {
        withTimeout(60_000) {
            var current = marketUrl(url)
            repeat(6) { hop ->
                val addresses = dns.resolve(current.host)
                if (addresses.isEmpty() || addresses.any { !publicWebAddress(it) }) throw IOException("Market address rejected")
                val destination = current
                val attempted = AtomicBoolean()
                val safe = client.newBuilder().proxy(Proxy.NO_PROXY).cache(null)
                    .dns { host -> if (host == destination.host) addresses else throw IOException("Unexpected market DNS") }
                    .cookieJar(CookieJar.NO_COOKIES).authenticator(Authenticator.NONE).proxyAuthenticator(Authenticator.NONE)
                    .followRedirects(false).followSslRedirects(false).retryOnConnectionFailure(false)
                    .protocols(listOf(Protocol.HTTP_1_1))
                    .connectTimeout(10, TimeUnit.SECONDS).readTimeout(10, TimeUnit.SECONDS).callTimeout(15, TimeUnit.SECONDS)
                    .apply { interceptors().clear(); networkInterceptors().clear() }
                    .addNetworkInterceptor { chain ->
                        val peer = chain.connection()?.route()?.socketAddress?.address
                        if (!attempted.compareAndSet(false, true) || peer !in addresses || peer == null || !publicWebAddress(peer))
                            throw IOException("Market socket address rejected")
                        chain.proceed(chain.request())
                    }.build()
                val redirect = runInterruptible(Dispatchers.IO) {
                    safe.newCall(Request.Builder().url(destination).get().build()).execute().use { response ->
                        if (response.code in 300..399) {
                            if (hop == 5) throw IOException("Too many market redirects")
                            response.header("Location")?.let(destination::resolve)?.toString()
                                ?: throw IOException("Invalid market redirect")
                        } else {
                            if (!response.isSuccessful) throw IOException("Market HTTP ${response.code}")
                            if (response.body.contentLength() > maxBytes) throw IOException("Market download too large")
                            response.body.byteStream().use { input -> target.outputStream().use { output ->
                                val buffer = ByteArray(8192)
                                var count = 0L
                                while (true) {
                                    if (Thread.currentThread().isInterrupted) throw InterruptedException()
                                    val read = input.read(buffer)
                                    if (read < 0) break
                                    count += read
                                    if (count > maxBytes) throw IOException("Market download too large")
                                    output.write(buffer, 0, read)
                                }
                            } }
                            null
                        }
                    }
                }
                if (redirect == null) return@withTimeout
                current = marketUrl(redirect)
            }
        }
    }
}

/** Only invokes the consumer with verified bytes. The private file never escapes its lifetime;
 * failed HTTP, truncated bodies, digest/signature failures and consumer failures all clean up. */
internal class MarketDownloader(
    cacheDir: File, private val verifier: PluginSignatureVerifier,
    private val transfer: MarketTransfer = MarketHttp(), private val now: () -> Long = System::currentTimeMillis,
    private val fileDispatcher: CoroutineDispatcher = Dispatchers.IO,
) {
    private val cache = cacheDir.canonicalFile
    suspend fun <T> useVerified(index: VerifiedMarketIndex, id: String, versionCode: Long,
        consume: suspend (File, MarketPluginEntry, MarketVersionEntry) -> T): T {
        val (entry, version) = index.selection(id, versionCode, now())
        val limit = when (entry.type) {
            MarketPluginType.DATA -> PluginDataLimits().compressedBytes.toLong()
            MarketPluginType.HOOK -> HOOK_LIMIT.toLong()
            MarketPluginType.CODE -> PACKAGE_MAX_BYTES
        }
        var last: Exception? = null
        for (url in version.mirrors) {
            currentCoroutineContext().ensureActive()
            index.requireFresh(now())
            var owned: File? = null
            try {
                val file = withContext(NonCancellable + fileDispatcher) {
                    val directory = pluginPath(cache, "market-downloads")
                    Files.createDirectories(directory.toPath())
                    // Publish ownership before returning to the caller's cancellable dispatcher.
                    Files.createTempFile(directory.toPath(), "package-", ".tmp").toFile().also { owned = it }
                }
                currentCoroutineContext().ensureActive()
                try {
                    transfer.download(url, file, limit)
                    withContext(fileDispatcher) {
                        dataRequire(file.length() <= limit, "Market download too large")
                        val digest = MessageDigest.getInstance("SHA-256")
                        file.inputStream().use { input ->
                            val buffer = ByteArray(8192)
                            while (true) { val n = input.read(buffer); if (n < 0) break; digest.update(buffer, 0, n) }
                        }
                        val actual = digest.digest().joinToString("") { "%02x".format(it) }
                        dataRequire(actual == version.sha256, "Market digest mismatch", PluginFailureReason.PACKAGE_DIGEST_MISMATCH)
                        if (entry.type == MarketPluginType.CODE || (entry.type == MarketPluginType.HOOK && !version.signerFingerprint.isNullOrBlank())) {
                            dataRequire(
                                verifier.verify(file).sha256 == listOf(version.signerFingerprint),
                                "Market signer mismatch",
                                PluginFailureReason.SIGNER_MISMATCH,
                            )
                        }
                    }
                } catch (timeout: TimeoutCancellationException) {
                    // A transfer's own deadline does not cancel this caller. A caller deadline
                    // does: propagate it instead of starting another mirror after cancellation.
                    currentCoroutineContext().ensureActive()
                    last = timeout
                    continue
                } catch (cancelled: CancellationException) { throw cancelled }
                catch (failure: Exception) { last = failure; continue }
                index.requireFresh(now())
                return consume(file, entry, version) // Consumer errors must not trigger another download/stage.
            } finally {
                withContext(NonCancellable + fileDispatcher) { owned?.let { Files.deleteIfExists(it.toPath()) } }
            }
        }
        throw PluginPackageException("All market mirrors failed", cause = last)
    }
}
