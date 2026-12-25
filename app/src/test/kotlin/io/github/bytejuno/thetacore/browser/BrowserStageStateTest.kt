package io.github.bytejuno.thetacore.browser

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class BrowserStageStateTest {
    @Test fun computeLiveViewportSpecAndDesktopUserAgent() {
        val desktop = computeLiveViewportSpec(BrowserViewportPreset.DESKTOP, 640, 400)
        assertEquals(1280, desktop.widthPx)
        assertEquals(800, desktop.heightPx)
        assertEquals(160, desktop.densityDpi)
        assertEquals(640, desktop.surfaceWidthPx)
        assertEquals(400, desktop.surfaceHeightPx)

        val mobile = computeLiveViewportSpec(BrowserViewportPreset.MOBILE, 0, -5)
        assertEquals(390, mobile.widthPx)
        assertEquals(844, mobile.heightPx)
        assertEquals(1, mobile.surfaceWidthPx)
        assertEquals(1, mobile.surfaceHeightPx)

        val ua = buildDesktopUserAgent("Mozilla/5.0 (Linux; Android 16; PLK110; wv) AppleWebKit/537.36 (KHTML, like Gecko) Version/4.0 Chrome/131.0.6778.100 Mobile Safari/537.36")
        assertFalse(ua.contains("; wv"))
        assertFalse(ua.contains("Mobile"))
        assertTrue(ua.contains("X11; Linux x86_64"))
        assertTrue(ua.contains("Chrome/131.0.6778.100"))
    }

    @Test fun resolveBrowserStageModeCoversGuardYieldSettleRetentionAndTakeover() {
        val base = BrowserControllerState(
            url = "https://example.com",
            title = "Example",
            agentActive = true,
            activeSessionId = "s1",
            lastAgentActivityMs = 10_000L,
        )
        // Active turn shows compact dock by default
        assertEquals(
            BrowserStageMode.COMPACT_DOCK,
            resolveBrowserStageMode(base, "s1", isTurnActive = true, isAssistantStreamingText = false, streamingTextStartedAtMs = 0L, nowMs = 10_100L, userPreference = null, dismissedAtActivityMs = 0L),
        )
        // Different session hides stage
        assertEquals(
            BrowserStageMode.HIDDEN,
            resolveBrowserStageMode(base, "s2", isTurnActive = true, isAssistantStreamingText = false, streamingTextStartedAtMs = 0L, nowMs = 10_100L, userPreference = null, dismissedAtActivityMs = 0L),
        )
        // Takeover hides stage
        assertEquals(
            BrowserStageMode.HIDDEN,
            resolveBrowserStageMode(base.copy(takeoverActive = true), "s1", isTurnActive = true, isAssistantStreamingText = false, streamingTextStartedAtMs = 0L, nowMs = 10_100L, userPreference = null, dismissedAtActivityMs = 0L),
        )
        // Post-tool settle (<900ms) keeps compact dock
        val settled = base.copy(agentActive = false)
        assertEquals(
            BrowserStageMode.COMPACT_DOCK,
            resolveBrowserStageMode(settled, "s1", isTurnActive = true, isAssistantStreamingText = false, streamingTextStartedAtMs = 0L, nowMs = 10_500L, userPreference = null, dismissedAtActivityMs = 0L),
        )
        // Reply yield (>=1200ms streaming text) collapses to chip
        assertEquals(
            BrowserStageMode.COLLAPSED_CHIP,
            resolveBrowserStageMode(settled, "s1", isTurnActive = true, isAssistantStreamingText = true, streamingTextStartedAtMs = 10_000L, nowMs = 11_300L, userPreference = null, dismissedAtActivityMs = 0L),
        )
        // Pinned expanded preview stays expanded even during reply yield
        assertEquals(
            BrowserStageMode.EXPANDED_PREVIEW,
            resolveBrowserStageMode(settled, "s1", isTurnActive = true, isAssistantStreamingText = true, streamingTextStartedAtMs = 10_000L, nowMs = 11_300L, userPreference = BrowserStageMode.EXPANDED_PREVIEW, dismissedAtActivityMs = 0L),
        )
        // Hot retention expires after 90s
        assertEquals(
            BrowserStageMode.HIDDEN,
            resolveBrowserStageMode(settled, "s1", isTurnActive = false, isAssistantStreamingText = false, streamingTextStartedAtMs = 0L, nowMs = 100_001L, userPreference = null, dismissedAtActivityMs = 0L),
        )
        // Dismissed at current activity hides until newer agent action
        assertEquals(
            BrowserStageMode.HIDDEN,
            resolveBrowserStageMode(settled, "s1", isTurnActive = false, isAssistantStreamingText = false, streamingTextStartedAtMs = 0L, nowMs = 12_000L, userPreference = null, dismissedAtActivityMs = 10_000L),
        )
    }
}
