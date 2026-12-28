package io.github.bytejuno.thetacore.plugin.market

import io.github.bytejuno.thetacore.web.WebDns
import io.github.bytejuno.thetacore.web.WebHttp
import kotlinx.coroutines.runBlocking
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import okhttp3.*
import okhttp3.tls.HandshakeCertificates
import okhttp3.tls.HeldCertificate
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.net.*
import java.util.concurrent.TimeUnit
import javax.net.SocketFactory

class MarketHttpTest {
    @get:Rule val temp = TemporaryFolder()
    internal class Https : AutoCloseable {
        val server = MockWebServer()
        private val cert = HeldCertificate.Builder().commonName("market.test").addSubjectAlternativeName("market.test")
            .addSubjectAlternativeName("other.test").build()
        private val tls = HandshakeCertificates.Builder().heldCertificate(cert).build()
        private val trust = HandshakeCertificates.Builder().addTrustedCertificate(cert.certificate).build()
        val client: OkHttpClient
        init {
            server.useHttps(tls.sslSocketFactory()); server.start()
            client = OkHttpClient.Builder().proxy(Proxy.NO_PROXY)
                .sslSocketFactory(trust.sslSocketFactory(), trust.trustManager)
                .addInterceptor { it.proceed(it.request().newBuilder().header("Authorization", "must-not-leak").build()) }
                .socketFactory(object : SocketFactory() {
                    override fun createSocket(): Socket = object : Socket() {
                        override fun connect(endpoint: SocketAddress, timeout: Int) {
                            super.connect(InetSocketAddress("127.0.0.1", server.port), timeout)
                        }
                    }
                    override fun createSocket(h: String, p: Int): Socket = error("unused")
                    override fun createSocket(h: String, p: Int, l: InetAddress, lp: Int): Socket = error("unused")
                    override fun createSocket(h: InetAddress, p: Int): Socket = error("unused")
                    override fun createSocket(h: InetAddress, p: Int, l: InetAddress, lp: Int): Socket = error("unused")
                }).build()
        }
        fun proxiedClient(proxy: Proxy? = null, selector: ProxySelector? = null): OkHttpClient =
            OkHttpClient.Builder().sslSocketFactory(trust.sslSocketFactory(), trust.trustManager)
                .addInterceptor { it.proceed(it.request().newBuilder().header("Authorization", "must-not-leak").build()) }
                .apply {
                    if (proxy != null) proxy(proxy)
                    if (selector != null) proxySelector(selector)
                }.build()
        fun http(address: (String) -> List<String> = { listOf("8.8.8.8") }) = MarketHttp(client,
            WebDns { host, done -> done(Result.success(address(host).map(InetAddress::getByName))); {} })
        override fun close() { server.close(); client.connectionPool.evictAll(); client.dispatcher.executorService.shutdown() }
    }

    @Test fun realHttpsStreamsRedirectAndStripsInheritedCredentials() = runBlocking {
        Https().use { h ->
            h.server.enqueue(MockResponse.Builder().code(302).addHeader("Location", "https://other.test/file").build())
            h.server.enqueue(MockResponse.Builder().chunkedBody("verified bytes", 3).build())
            val file = temp.newFile()
            h.http().download("https://market.test/start", file, 1024)
            assertEquals("verified bytes", file.readText())
            repeat(2) { assertNull(h.server.takeRequest(2, TimeUnit.SECONDS)!!.headers["Authorization"]) }
        }
    }

    @Test fun rejectsPrivateMixedDnsAndRedirectDowngradeBeforeSending() = runBlocking {
        Https().use { h ->
            for (ips in listOf(listOf("127.0.0.1"), listOf("8.8.8.8", "10.0.0.1"))) {
                try { h.http { ips }.download("https://market.test", temp.newFile(), 100); fail("private address") }
                catch (_: java.io.IOException) { }
            }
            assertEquals(0, h.server.requestCount)
            for (destination in listOf("http://other.test/file", "https://private.test/file")) {
                h.server.enqueue(MockResponse.Builder().code(302).addHeader("Location", destination).build())
                try {
                    h.http { if (it == "private.test") listOf("127.0.0.1") else listOf("8.8.8.8") }
                        .download("https://market.test", temp.newFile(), 100)
                    fail("redirect accepted")
                } catch (_: Exception) { }
            }
            assertEquals(2, h.server.requestCount)
        }
    }

    @Test fun httpFailuresAndDeclaredChunkedCompressedOverflowFailClosed() = runBlocking {
        Https().use { h ->
            val gzip = okio.Buffer()
            okio.GzipSink(gzip).use { it.write(okio.Buffer().writeUtf8("x".repeat(1025)), 1025) }
            val responses = listOf(MockResponse.Builder().code(503).build(),
                MockResponse.Builder().body("x".repeat(1025)).build(),
                MockResponse.Builder().chunkedBody("x".repeat(1025), 100).build(),
                MockResponse.Builder().body(gzip).addHeader("Content-Encoding", "gzip").build())
            for (response in responses) {
                h.server.enqueue(response)
                val file = temp.newFile()
                try { h.http().download("https://market.test/file", file, 1024); fail("overflow accepted") }
                catch (_: java.io.IOException) { }
                assertTrue(file.length() <= 1024)
            }
        }
    }

    @Test fun allowsTunFakeIpAddressesAndConfiguredHttpProxyWithoutLocalDns() = runBlocking {
        Https().use { h ->
            for (fakeIp in listOf("198.18.0.1", "198.19.255.255", "fc00::1", "fdfe:dcba:9876::6ef", "4000::246", "f000::1")) {
                h.server.enqueue(MockResponse.Builder().body("fakeip-$fakeIp").build())
                val file = temp.newFile()
                h.http { listOf(fakeIp) }.download("https://market.test/file", file, 1024)
                assertEquals("fakeip-$fakeIp", file.readText())
            }
            ConnectTunnel(h.server.port).use { tunnel ->
                val proxy = Proxy(Proxy.Type.HTTP, InetSocketAddress("127.0.0.1", tunnel.port))
                val poisonedDns = WebDns { _, done -> done(Result.failure(java.io.IOException("local DNS poisoned"))); {} }
                h.server.enqueue(MockResponse.Builder().code(302).addHeader("Location", "https://other.test/pkg").build())
                h.server.enqueue(MockResponse.Builder().body("via-explicit-proxy").build())
                val explicitOut = temp.newFile()
                val explicitClient = h.proxiedClient(proxy = proxy)
                try {
                    MarketHttp(explicitClient, poisonedDns).download("https://market.test/index.json", explicitOut, 1024)
                    assertEquals("via-explicit-proxy", explicitOut.readText())
                    try {
                        MarketHttp(explicitClient, poisonedDns).download("https://127.0.0.1/index.json", temp.newFile(), 1024)
                        fail("literal loopback accepted via proxy")
                    } catch (_: java.io.IOException) { }
                } finally {
                    explicitClient.connectionPool.evictAll()
                    explicitClient.dispatcher.executorService.shutdown()
                }

                h.server.enqueue(MockResponse.Builder().body("via-proxy-selector").build())
                val selectorOut = temp.newFile()
                val selectorClient = h.proxiedClient(selector = object : ProxySelector() {
                    override fun select(uri: URI?): List<Proxy> = listOf(proxy, Proxy.NO_PROXY)
                    override fun connectFailed(uri: URI?, sa: SocketAddress?, ioe: java.io.IOException?) = Unit
                })
                try {
                    MarketHttp(selectorClient, poisonedDns).download("https://market.test/index.json", selectorOut, 1024)
                    assertEquals("via-proxy-selector", selectorOut.readText())
                } finally {
                    selectorClient.connectionPool.evictAll()
                    selectorClient.dispatcher.executorService.shutdown()
                }
                assertEquals(listOf("market.test:443", "other.test:443", "market.test:443"), tunnel.targets)
            }
        }
    }

    @Test fun preferredDirectRouteRemainsUsableWithAnOfflineFallbackProxy() = runBlocking {
        Https().use { h ->
            val client = h.client.newBuilder().proxy(null).proxySelector(object : ProxySelector() {
                override fun select(uri: URI?): List<Proxy> = listOf(Proxy.NO_PROXY,
                    Proxy(Proxy.Type.HTTP, InetSocketAddress.createUnresolved("offline.invalid", 8080)))
                override fun connectFailed(uri: URI?, sa: SocketAddress?, ioe: java.io.IOException?) = Unit
            }).dns { host ->
                if (host != "market.test") throw UnknownHostException("offline proxy fixture")
                listOf(InetAddress.getByName("8.8.8.8"))
            }.build()
            val dns = WebDns { _, done -> done(Result.success(listOf(InetAddress.getByName("8.8.8.8")))); {} }
            h.server.enqueue(MockResponse.Builder().body("market-direct").build())
            val file = temp.newFile()
            MarketHttp(client, dns).download("https://market.test/file", file, 1024)
            assertEquals("market-direct", file.readText())
            h.server.enqueue(MockResponse.Builder().body("web-direct").build())
            assertEquals("web-direct", WebHttp(client, dns).get("https://market.test/page").bytes.decodeToString())
            assertEquals(2, h.server.requestCount)
        }
    }

    @Test fun sendsConnectionCloseAndDoesNotPopulateCallerConnectionPool() = runBlocking {
        Https().use { h ->
            h.server.enqueue(MockResponse.Builder().body("fresh-socket-1").build())
            h.server.enqueue(MockResponse.Builder().body("fresh-socket-2").build())
            val first = temp.newFile()
            val second = temp.newFile()
            h.http().download("https://market.test/index.json", first, 1024)
            h.http().download("https://market.test/index.json.sig", second, 1024)
            assertEquals("fresh-socket-1", first.readText())
            assertEquals("fresh-socket-2", second.readText())
            repeat(2) {
                val req = h.server.takeRequest(2, TimeUnit.SECONDS)!!
                assertEquals("close", req.headers["Connection"]?.lowercase())
            }
            assertEquals(0, h.client.connectionPool.connectionCount())
        }
    }

    private class ConnectTunnel(private val upstreamPort: Int) : AutoCloseable {
        private val listener = ServerSocket(0, 16, InetAddress.getByName("127.0.0.1"))
        val port: Int = listener.localPort
        val targets = java.util.Collections.synchronizedList(mutableListOf<String>())
        private val worker = Thread {
            while (!listener.isClosed) {
                val downstream = try { listener.accept() } catch (_: java.io.IOException) { break }
                Thread { handle(downstream) }.apply { isDaemon = true }.start()
            }
        }.apply { isDaemon = true; start() }

        private fun handle(downstream: Socket) {
            downstream.use { client ->
                val input = client.getInputStream()
                val header = java.io.ByteArrayOutputStream()
                var state = 0
                while (state < 4) {
                    val b = input.read()
                    if (b < 0) return
                    header.write(b)
                    state = when {
                        state == 0 && b == '\r'.code -> 1
                        state == 1 && b == '\n'.code -> 2
                        state == 2 && b == '\r'.code -> 3
                        state == 3 && b == '\n'.code -> 4
                        else -> 0
                    }
                }
                val requestLine = header.toString(Charsets.ISO_8859_1.name()).lineSequence().firstOrNull().orEmpty()
                if (!requestLine.startsWith("CONNECT ")) return
                targets += requestLine.split(' ')[1]
                Socket("127.0.0.1", upstreamPort).use { upstream ->
                    client.getOutputStream().apply {
                        write("HTTP/1.1 200 Connection Established\r\n\r\n".toByteArray(Charsets.ISO_8859_1))
                        flush()
                    }
                    val t1 = Thread { runCatching { input.copyTo(upstream.getOutputStream()); upstream.shutdownOutput() } }
                        .apply { isDaemon = true; start() }
                    runCatching { upstream.getInputStream().copyTo(client.getOutputStream()); client.shutdownOutput() }
                    t1.join(2_000)
                }
            }
        }

        override fun close() {
            runCatching { listener.close() }
            worker.join(1_000)
        }
    }
}
