package io.github.bytejuno.thetacore.browser

import android.view.ViewGroup
import android.webkit.WebView
import io.github.bytejuno.thetacore.sdk.BrowserActionRequest
import io.github.bytejuno.thetacore.sdk.BrowserBridge
import io.github.bytejuno.thetacore.sdk.BrowserPageInfo
import io.github.bytejuno.thetacore.sdk.BrowserSnapshot
import io.github.bytejuno.thetacore.sdk.browserPageInfo
import io.github.bytejuno.thetacore.sdk.browserSnapshot
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

internal data class BrowserControllerState(
    val url: String = "",
    val title: String = "",
    val loading: Boolean = false,
    val canGoBack: Boolean = false,
    val canGoForward: Boolean = false,
    val takeoverActive: Boolean = false,
    val takeoverReason: String? = null,
    val recoverySuspended: Boolean = false,
) {
    fun toPageInfo(): BrowserPageInfo = browserPageInfo(
        url = url,
        title = title,
        loading = loading,
        canGoBack = canGoBack,
        canGoForward = canGoForward,
        takeoverActive = takeoverActive,
        recoverySuspended = recoverySuspended,
    )
}

/**
 * Host controller and [BrowserBridge] owner for the shared built-in browser.
 * Coordinates offscreen automation, foreground manual takeover, and crash-recovery suspension.
 */
internal class SharedBrowserController(
    private val backend: SharedBrowserBackend,
) : BrowserBridge {

    private val mutableState = MutableStateFlow(BrowserControllerState())
    val state: StateFlow<BrowserControllerState> = mutableState.asStateFlow()

    fun setRecoverySuspended(suspended: Boolean) {
        mutableState.value = mutableState.value.copy(
            recoverySuspended = suspended,
            takeoverActive = if (suspended) false else mutableState.value.takeoverActive,
            takeoverReason = if (suspended) null else mutableState.value.takeoverReason,
        )
    }

    private fun checkNotRecoverySuspended() {
        if (mutableState.value.recoverySuspended) {
            throw IllegalStateException("Offscreen browser is suspended in crash recovery mode")
        }
    }

    private fun publishPage(page: BrowserPageInfo): BrowserPageInfo {
        val cur = mutableState.value
        val next = cur.copy(
            url = page.url,
            title = page.title,
            loading = page.loading,
            canGoBack = page.canGoBack,
            canGoForward = page.canGoForward,
        )
        mutableState.value = next
        return next.toPageInfo()
    }

    override suspend fun open(url: String, waitUntil: String, timeoutMs: Long): BrowserPageInfo {
        checkNotRecoverySuspended()
        return publishPage(backend.open(url, waitUntil, timeoutMs))
    }

    override suspend fun currentPage(): BrowserPageInfo {
        val page = runCatching { backend.currentPage() }.getOrElse { mutableState.value.toPageInfo() }
        return publishPage(page)
    }

    override suspend fun snapshot(
        includeText: Boolean,
        includeElements: Boolean,
        includeScreenshot: Boolean,
        maxTextChars: Int,
        maxElements: Int,
    ): BrowserSnapshot {
        checkNotRecoverySuspended()
        val snap = backend.snapshot(includeText, includeElements, includeScreenshot, maxTextChars, maxElements)
        val mergedPage = publishPage(snap.page)
        return browserSnapshot(mergedPage, snap.text, snap.elements, snap.screenshotPng)
    }

    override suspend fun act(request: BrowserActionRequest): BrowserPageInfo {
        checkNotRecoverySuspended()
        if (request.action == "takeover") {
            requestManualTakeover(request.reason)
            return mutableState.value.toPageInfo()
        }
        return publishPage(backend.act(request))
    }

    override suspend fun evalJs(script: String): String {
        checkNotRecoverySuspended()
        return backend.evalJs(script)
    }

    override suspend fun cookies(url: String): String {
        checkNotRecoverySuspended()
        return backend.cookies(url)
    }

    override suspend fun setCookie(url: String, cookie: String) {
        checkNotRecoverySuspended()
        backend.setCookie(url, cookie)
    }

    override suspend fun requestManualTakeover(reason: String?) {
        checkNotRecoverySuspended()
        mutableState.value = mutableState.value.copy(
            takeoverActive = true,
            takeoverReason = reason?.trim()?.takeIf { it.isNotEmpty() },
        )
    }

    override suspend fun finishManualTakeover() {
        mutableState.value = mutableState.value.copy(
            takeoverActive = false,
            takeoverReason = null,
        )
        runCatching { publishPage(backend.currentPage()) }
    }

    override fun webViewOrNull(): WebView? = backend.webViewOrNull()

    override suspend fun <T> withWebView(block: (WebView) -> T): T {
        checkNotRecoverySuspended()
        return backend.withWebView(block)
    }

    fun attachToContainer(container: ViewGroup) {
        backend.attachToContainer(container)
    }

    fun detachFromContainer(container: ViewGroup) {
        backend.detachFromContainer(container)
    }

    suspend fun navigateBack(): BrowserPageInfo = act(io.github.bytejuno.thetacore.sdk.browserAction("back"))
    suspend fun navigateForward(): BrowserPageInfo = act(io.github.bytejuno.thetacore.sdk.browserAction("forward"))
    suspend fun reloadPage(): BrowserPageInfo = act(io.github.bytejuno.thetacore.sdk.browserAction("reload"))
}
