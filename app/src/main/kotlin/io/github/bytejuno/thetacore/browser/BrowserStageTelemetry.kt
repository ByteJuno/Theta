package io.github.bytejuno.thetacore.browser

internal const val BROWSER_STAGE_REPLY_YIELD_MS = 1_200L
internal const val BROWSER_STAGE_SETTLE_MS = 900L
internal const val BROWSER_STAGE_HOT_RETENTION_MS = 90_000L

internal const val DESKTOP_VIEWPORT_META_JS = """
(function(){
  try {
    var head = document.head || document.getElementsByTagName('head')[0];
    if (!head) return;
    var meta = document.querySelector('meta[name="viewport"]');
    if (!meta) {
      meta = document.createElement('meta');
      meta.setAttribute('name', 'viewport');
      head.appendChild(meta);
    }
    meta.setAttribute('content', 'width=1280, initial-scale=1.0');
  } catch (e) {}
})();
"""

internal enum class BrowserViewportPreset(
    val widthPx: Int,
    val heightPx: Int,
    val densityDpi: Int,
) {
    DESKTOP(1280, 800, 160),
    MOBILE(390, 844, 160),
}

internal data class BrowserLiveViewportSpec(
    val widthPx: Int,
    val heightPx: Int,
    val densityDpi: Int,
    val surfaceWidthPx: Int,
    val surfaceHeightPx: Int,
)

internal fun computeLiveViewportSpec(
    preset: BrowserViewportPreset,
    surfaceWidthPx: Int,
    surfaceHeightPx: Int,
): BrowserLiveViewportSpec = BrowserLiveViewportSpec(
    widthPx = preset.widthPx,
    heightPx = preset.heightPx,
    densityDpi = preset.densityDpi,
    surfaceWidthPx = surfaceWidthPx.coerceAtLeast(1),
    surfaceHeightPx = surfaceHeightPx.coerceAtLeast(1),
)

internal fun buildDesktopUserAgent(defaultUa: String): String {
    val clean = defaultUa.trim()
    val chromeVersion = Regex("""Chrome/([0-9.]+)""").find(clean)?.groupValues?.getOrNull(1) ?: "131.0.0.0"
    if (clean.isEmpty()) {
        return "Mozilla/5.0 (X11; Linux x86_64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/$chromeVersion Safari/537.36"
    }
    val stripped = clean
        .replace(Regex("""\([^)]*Android[^)]*\)"""), "(X11; Linux x86_64)")
        .replace("; wv", "")
        .replace(Regex("""\s+Mobile(?=\s|$)"""), "")
        .replace(Regex("""\s{2,}"""), " ")
        .trim()
    return if (stripped.contains("Chrome/")) stripped
    else "Mozilla/5.0 (X11; Linux x86_64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/$chromeVersion Safari/537.36"
}

internal enum class BrowserCueKind { NAVIGATE, CLICK, FILL, SCROLL, SNAPSHOT, EVAL }

internal data class BrowserVisualCue(
    val id: Long,
    val kind: BrowserCueKind,
    val x: Float? = null,
    val y: Float? = null,
    val endX: Float? = null,
    val endY: Float? = null,
    val timestampMs: Long = 0L,
)

internal data class BrowserLiveFrame(
    val seq: Long,
    val pngBytes: ByteArray,
    val width: Int,
    val height: Int,
) {
    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is BrowserLiveFrame) return false
        return seq == other.seq && width == other.width && height == other.height &&
            pngBytes.contentEquals(other.pngBytes)
    }

    override fun hashCode(): Int {
        var result = seq.hashCode()
        result = 31 * result + pngBytes.contentHashCode()
        result = 31 * result + width
        result = 31 * result + height
        return result
    }
}

internal enum class BrowserStageMode {
    HIDDEN,
    COLLAPSED_CHIP,
    COMPACT_DOCK,
    EXPANDED_PREVIEW,
}

internal fun resolveBrowserStageMode(
    state: BrowserControllerState,
    currentSessionId: String?,
    isTurnActive: Boolean,
    isAssistantStreamingText: Boolean,
    streamingTextStartedAtMs: Long,
    nowMs: Long,
    userPreference: BrowserStageMode?,
    dismissedAtActivityMs: Long,
): BrowserStageMode {
    if (state.takeoverActive || state.recoverySuspended) return BrowserStageMode.HIDDEN
    if (state.url.isBlank() || state.url == BLANK_PAGE) return BrowserStageMode.HIDDEN
    if (state.activeSessionId != null && state.activeSessionId != currentSessionId) return BrowserStageMode.HIDDEN
    if (state.lastAgentActivityMs <= 0L && !state.agentActive) return BrowserStageMode.HIDDEN
    if (!state.agentActive && dismissedAtActivityMs >= state.lastAgentActivityMs) return BrowserStageMode.HIDDEN
    if (!state.agentActive && nowMs - state.lastAgentActivityMs > BROWSER_STAGE_HOT_RETENTION_MS) {
        return BrowserStageMode.HIDDEN
    }
    if (state.agentActive) {
        return userPreference?.takeUnless { it == BrowserStageMode.HIDDEN } ?: BrowserStageMode.COMPACT_DOCK
    }
    if (isTurnActive && isAssistantStreamingText && streamingTextStartedAtMs > 0L &&
        nowMs - streamingTextStartedAtMs >= BROWSER_STAGE_REPLY_YIELD_MS
    ) {
        return if (userPreference == BrowserStageMode.EXPANDED_PREVIEW) {
            BrowserStageMode.EXPANDED_PREVIEW
        } else {
            BrowserStageMode.COLLAPSED_CHIP
        }
    }
    if (nowMs - state.lastAgentActivityMs < BROWSER_STAGE_SETTLE_MS) {
        return userPreference?.takeUnless { it == BrowserStageMode.HIDDEN } ?: BrowserStageMode.COMPACT_DOCK
    }
    return userPreference?.takeUnless { it == BrowserStageMode.HIDDEN } ?: BrowserStageMode.COLLAPSED_CHIP
}

internal fun buildCueGeometryJs(selectorExpr: String): String = """
(function(){
  try {
    var el = $selectorExpr;
    if (!el || !el.getBoundingClientRect) return '';
    var r = el.getBoundingClientRect();
    var w = window.innerWidth || 1280;
    var h = window.innerHeight || 800;
    var cx = Math.max(0, Math.min(1, (r.left + r.width / 2) / w));
    var cy = Math.max(0, Math.min(1, (r.top + r.height / 2) / h));
    return JSON.stringify({x: cx, y: cy});
  } catch (e) { return ''; }
})()
""".trimIndent()
