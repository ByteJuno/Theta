package io.github.bytejuno.thetacore.sdk

import android.webkit.WebView
import io.github.bytejuno.thetacore.sdk.protocol.immutableCopy

/** Current page and takeover status of the host shared browser (API Level 2). */
interface BrowserPageInfo {
    val url: String
    val title: String
    val loading: Boolean
    val canGoBack: Boolean
    val canGoForward: Boolean
    val takeoverActive: Boolean
    val recoverySuspended: Boolean
}

fun browserPageInfo(
    url: String = "",
    title: String = "",
    loading: Boolean = false,
    canGoBack: Boolean = false,
    canGoForward: Boolean = false,
    takeoverActive: Boolean = false,
    recoverySuspended: Boolean = false,
): BrowserPageInfo = BrowserPageInfoImpl(
    url = url,
    title = title,
    loading = loading,
    canGoBack = canGoBack,
    canGoForward = canGoForward,
    takeoverActive = takeoverActive,
    recoverySuspended = recoverySuspended,
)

/** Interactive element extracted from the active browser page. */
interface BrowserElementInfo {
    val index: Int
    val tag: String
    val role: String
    val text: String
    val selector: String
    val href: String?
    val placeholder: String?
}

fun browserElementInfo(
    index: Int,
    tag: String,
    role: String = "",
    text: String = "",
    selector: String = "",
    href: String? = null,
    placeholder: String? = null,
): BrowserElementInfo = BrowserElementInfoImpl(
    index = index,
    tag = tag,
    role = role,
    text = text,
    selector = selector,
    href = href,
    placeholder = placeholder,
)

/** Compact snapshot of the active browser page: readable text, interactive elements, and optional PNG screenshot. */
interface BrowserSnapshot {
    val page: BrowserPageInfo
    val text: String
    val elements: List<BrowserElementInfo>
    val screenshotPng: ByteArray?
}

fun browserSnapshot(
    page: BrowserPageInfo,
    text: String = "",
    elements: List<BrowserElementInfo> = emptyList(),
    screenshotPng: ByteArray? = null,
): BrowserSnapshot = BrowserSnapshotImpl(
    page = page,
    text = text,
    elements = immutableCopy(elements),
    rawScreenshotPng = screenshotPng?.copyOf(),
)

/** Browser interaction request built via [browserAction]. */
interface BrowserActionRequest {
    val action: String
    val selector: String?
    val elementIndex: Int?
    val text: String?
    val x: Int?
    val y: Int?
    val direction: String?
    val amount: Int?
    val reason: String?
}

class BrowserActionBuilder(val action: String) {
    var selector: String? = null
    var elementIndex: Int? = null
    var text: String? = null
    var x: Int? = null
    var y: Int? = null
    var direction: String? = null
    var amount: Int? = null
    var reason: String? = null

    fun build(): BrowserActionRequest {
        val clean = action.trim().lowercase()
        require(clean.isNotEmpty()) { "Browser action must not be blank" }
        return BrowserActionRequestImpl(
            action = clean,
            selector = selector?.trim()?.takeIf { it.isNotEmpty() },
            elementIndex = elementIndex,
            text = text,
            x = x,
            y = y,
            direction = direction?.trim()?.lowercase()?.takeIf { it.isNotEmpty() },
            amount = amount,
            reason = reason?.trim()?.takeIf { it.isNotEmpty() },
        )
    }
}

fun browserAction(
    action: String,
    configure: BrowserActionBuilder.() -> Unit = {},
): BrowserActionRequest = BrowserActionBuilder(action).apply(configure).build()

/**
 * Host direct bridge on [PluginContext] for controlling the shared built-in browser,
 * triggering manual foreground takeover, reading/writing cookies, and directly accessing
 * the underlying [WebView] instance on the Android main thread (API Level 2).
 */
interface BrowserBridge {
    suspend fun open(
        url: String,
        waitUntil: String = "load",
        timeoutMs: Long = 30_000L,
    ): BrowserPageInfo

    suspend fun currentPage(): BrowserPageInfo

    suspend fun snapshot(
        includeText: Boolean = true,
        includeElements: Boolean = true,
        includeScreenshot: Boolean = false,
        maxTextChars: Int = 16_000,
        maxElements: Int = 80,
    ): BrowserSnapshot

    suspend fun act(request: BrowserActionRequest): BrowserPageInfo

    suspend fun evalJs(script: String): String

    suspend fun cookies(url: String): String

    suspend fun setCookie(url: String, cookie: String)

    suspend fun requestManualTakeover(reason: String? = null)

    suspend fun finishManualTakeover()

    /** Returns the underlying host [WebView] instance if initialized, or `null` if unavailable. */
    fun webViewOrNull(): WebView?

    /**
     * Runs [block] on the Android main thread with direct access to the shared host [WebView].
     * Initializes the WebView lazily if needed; throws [IllegalStateException] when no Android WebView backend exists.
     */
    suspend fun <T> withWebView(block: (WebView) -> T): T
}

internal object UnsupportedBrowserBridge : BrowserBridge {
    private fun unsupported(): Nothing =
        throw UnsupportedOperationException("BrowserBridge is not available in this PluginContext")

    override suspend fun open(url: String, waitUntil: String, timeoutMs: Long): BrowserPageInfo = unsupported()
    override suspend fun currentPage(): BrowserPageInfo = unsupported()
    override suspend fun snapshot(
        includeText: Boolean,
        includeElements: Boolean,
        includeScreenshot: Boolean,
        maxTextChars: Int,
        maxElements: Int,
    ): BrowserSnapshot = unsupported()

    override suspend fun act(request: BrowserActionRequest): BrowserPageInfo = unsupported()
    override suspend fun evalJs(script: String): String = unsupported()
    override suspend fun cookies(url: String): String = unsupported()
    override suspend fun setCookie(url: String, cookie: String) = unsupported()
    override suspend fun requestManualTakeover(reason: String?) = unsupported()
    override suspend fun finishManualTakeover() = unsupported()
    override fun webViewOrNull(): WebView? = null
    override suspend fun <T> withWebView(block: (WebView) -> T): T = unsupported()
}

private class BrowserPageInfoImpl(
    override val url: String,
    override val title: String,
    override val loading: Boolean,
    override val canGoBack: Boolean,
    override val canGoForward: Boolean,
    override val takeoverActive: Boolean,
    override val recoverySuspended: Boolean,
) : BrowserPageInfo

private class BrowserElementInfoImpl(
    override val index: Int,
    override val tag: String,
    override val role: String,
    override val text: String,
    override val selector: String,
    override val href: String?,
    override val placeholder: String?,
) : BrowserElementInfo

private class BrowserSnapshotImpl(
    override val page: BrowserPageInfo,
    override val text: String,
    override val elements: List<BrowserElementInfo>,
    private val rawScreenshotPng: ByteArray?,
) : BrowserSnapshot {
    override val screenshotPng: ByteArray? get() = rawScreenshotPng?.copyOf()
}

private class BrowserActionRequestImpl(
    override val action: String,
    override val selector: String?,
    override val elementIndex: Int?,
    override val text: String?,
    override val x: Int?,
    override val y: Int?,
    override val direction: String?,
    override val amount: Int?,
    override val reason: String?,
) : BrowserActionRequest
