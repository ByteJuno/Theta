package io.github.bytejuno.thetacore.browser

import io.github.bytejuno.thetacore.sdk.browserPageInfo
import kotlinx.coroutines.runBlocking
import okhttp3.HttpUrl.Companion.toHttpUrl
import org.junit.Assert.*
import org.junit.Test

class BrowserAddressTest {
    @Test fun onlySubmittedAddressTextCanBecomeASearch() {
        assertEquals("https://example.org/guide?q=one%20two", browserAddress("  Example.ORG/guide?q=one two  "))
        assertEquals("https://localhost:8080/a", browserAddress("localhost:8080/a"))
        assertEquals("https://example.org:9000/", browserAddress("example.org:9000"))
        assertEquals("http://10.0.2.2:18492/", browserAddress("http://10.0.2.2:18492"))
        assertEquals("[::1]:9000", browserSite("http://[::1]:9000/path?terms=private"))
        assertEquals("example.org", browserSite("HTTPS://Example.org:443/docs?section=22#top"))
        for (input in listOf("明天的天气", "what is example.org", "blue + green & red", "A #1")) {
            val url = requireNotNull(browserAddress(input)).toHttpUrl()
            assertEquals("duckduckgo.com", url.host)
            assertEquals(input, url.queryParameter("q"))
            assertNull(browserLink(input))
        }
        assertNull(browserLink("example.org"))
    }

    @Test fun rejectConfusingOrUnsupportedInputsWithoutFallingBackToSearch() {
        for (input in listOf("", "   ", "//example.org", "about:blank", "file:///test", "data:text/plain,hello",
            "ftp://example.org/", "https:///path", "https://@example.org/", "https://some name.org/",
            "http://user@example.org/", "example.org:99999/a", "https://a.org\nnext", "https://a.org\\b",
            "https://a.org/\u202e", "https://a.org/" + "z".repeat(8192))) {
            assertNull(input.take(50), browserAddress(input))
            assertNull(input.take(50), browserLink(input))
        }
    }

    @Test fun navigationCallbacksDoNotResetManualStateOrReopenAfterRecovery() = runBlocking {
        val backend = SharedBrowserAndBridgesTest.FakeBrowserBackend()
        val reader = SharedBrowserController(backend)
        assertTrue(runCatching { reader.visitFromSource("weather") }.isFailure)
        assertFalse(reader.state.value.takeoverActive)
        reader.visitFromSource("https://example.org/guide")
        assertEquals("https://example.org/guide", backend.url)
        assertTrue(runCatching { reader.visitFromSource("https://other.example.org") }.isFailure)
        backend.pageListener!!(browserPageInfo("https://example.org/news", "News", true, true, false))
        assertTrue(reader.state.value.takeoverActive && reader.state.value.loading && reader.state.value.canGoBack)
        assertEquals("News", reader.state.value.title)
        reader.stopFromToolbar()
        assertEquals(1, backend.stops)
        reader.closeFromToolbar()
        assertEquals(BLANK_PAGE, reader.state.value.url)
        reader.visitFromAddress("docs.example.org")
        assertEquals("https://docs.example.org/", backend.url)
        reader.setRecoverySuspended(true)
        backend.pageListener!!(browserPageInfo("https://example.org/late"))
        assertTrue(reader.state.value.recoverySuspended)
        assertFalse(reader.state.value.takeoverActive)
        assertTrue(runCatching { reader.visitFromSource("https://example.org") }.isFailure)
        assertTrue(runCatching { reader.visitFromAddress("example.org") }.isFailure)
        assertEquals("https://docs.example.org/", backend.url)
    }

    @Test fun aFailedSourceOpenOnlyDismissesItsOwnOverlay() = runBlocking {
        val backend = SharedBrowserAndBridgesTest.FakeBrowserBackend()
        val reader = SharedBrowserController(backend)
        backend.beforeOpen = { error("no page") }
        assertTrue(runCatching { reader.visitFromSource("https://example.org/") }.isFailure)
        assertFalse(reader.state.value.takeoverActive)
        backend.beforeOpen = { reader.requestManualTakeover("other page"); error("late failure") }
        assertTrue(runCatching { reader.visitFromSource("https://example.org/") }.isFailure)
        assertTrue(reader.state.value.takeoverActive)
        assertEquals("other page", reader.state.value.takeoverReason)
    }
}
