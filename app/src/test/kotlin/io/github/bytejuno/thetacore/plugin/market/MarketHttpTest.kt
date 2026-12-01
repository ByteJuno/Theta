package io.github.bytejuno.thetacore.plugin.market

import io.github.bytejuno.thetacore.web.WebDns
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
    private class Https : AutoCloseable {
        val server = MockWebServer()
        private val cert = HeldCertificate.Builder().commonName("market.test").addSubjectAlternativeName("market.test")
            .addSubjectAlternativeName("other.test").build()
        private val tls = HandshakeCertificates.Builder().heldCertificate(cert).build()
        private val trust = HandshakeCertificates.Builder().addTrustedCertificate(cert.certificate).build()
        val client: OkHttpClient
        init {
            server.useHttps(tls.sslSocketFactory()); server.start()
            client = OkHttpClient.Builder().sslSocketFactory(trust.sslSocketFactory(), trust.trustManager)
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
}
