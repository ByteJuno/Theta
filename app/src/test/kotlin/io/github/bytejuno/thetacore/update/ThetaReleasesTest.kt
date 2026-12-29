package io.github.bytejuno.thetacore.update

import io.github.bytejuno.thetacore.hostLanguageTag
import java.util.Locale
import kotlinx.coroutines.runBlocking
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class ThetaReleasesTest {
    private fun release(tag: String) = JSONObject().put("tag_name", tag).put("prerelease", false)
        .put("draft", false).put("html_url", "https://bad.invalid/")

    @Test fun comparesNumericReleaseComponentsAndBuildsTheLinkLocally() {
        val status = publishedRelease(release("v0.10.0"), "0.9.12")
        assertTrue(status.newer)
        assertEquals("https://github.com/ByteJuno/Theta/releases/tag/v0.10.0", status.page)
        assertFalse(publishedRelease(release("v1.0.0"), "1.0.0").newer)
        assertFalse(publishedRelease(release("v0.9.99"), "1.0.0").newer)
        assertTrue(publishedRelease(release("v1.0.0.2"), "1.0.0").newer)
    }

    @Test fun rejectsDraftPrereleaseAndAmbiguousTags() {
        for (item in listOf(release("v1.0.0").put("draft", true), release("v1.0.0").put("prerelease", true),
            release("v3.0.0-test"), release("v1.0.0/other"), release("v1.0.0?x"), release("v1.0"))) {
            assertThrows(IllegalArgumentException::class.java) { publishedRelease(item, "0.1.0") }
        }
    }

    @Test fun missingReleaseAndMissingRepoAreDifferent() = runBlocking {
        MockWebServer().use { server ->
            server.start()
            val checker = ThetaReleases(server.url("/releases"))
            for (code in listOf(200, 404)) {
                server.enqueue(MockResponse.Builder().code(404).build())
                server.enqueue(MockResponse.Builder().code(code).body("[]").build())
                assertEquals(if (code == 200) ReleaseStatus.Empty else ReleaseStatus.Unavailable, checker.check("0.1.0"))
                assertEquals("/releases/latest", server.takeRequest().url.encodedPath)
                assertEquals("per_page=1", server.takeRequest().url.query)
            }
        }
    }

    @Test fun makesAnAnonymousRequestAndHandlesRateLimitsAndRedirects() = runBlocking {
        MockWebServer().use { server ->
            server.start()
            val checker = ThetaReleases(server.url("/releases"))
            server.enqueue(MockResponse.Builder().body(release("v1.0.0").toString()).build())
            assertEquals(ReleaseStatus.Published("v1.0.0", true), checker.check("0.1.0"))
            assertNull(server.takeRequest().headers["Authorization"])
            server.enqueue(MockResponse.Builder().code(429).build())
            assertEquals(ReleaseStatus.Limited, checker.check("0.1.0"))
            server.enqueue(MockResponse.Builder().code(302).addHeader("Location", "/other").build())
            assertEquals(ReleaseStatus.Unavailable, checker.check("0.1.0"))
            assertEquals(3, server.requestCount)
        }
    }

    @Test fun explicitScriptWinsOverTheRegion() {
        for (tag in listOf("zh-TW", "zh-MO", "zh-HK", "zh-Hant", "zh-Hant-CN")) {
            assertEquals("zh-Hant", hostLanguageTag(Locale.forLanguageTag(tag)))
        }
        for (tag in listOf("zh-Hans-TW", "zh-CN", "zh", "zh-SG")) {
            assertEquals("zh", hostLanguageTag(Locale.forLanguageTag(tag)))
        }
        assertEquals("en", hostLanguageTag(Locale.UK))
    }
}
