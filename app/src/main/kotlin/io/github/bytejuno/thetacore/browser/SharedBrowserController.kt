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
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.flow.updateAndGet

internal data class BrowserControllerState(
    val url: String = "",
    val title: String = "",
    val loading: Boolean = false,
    val canGoBack: Boolean = false,
    val canGoForward: Boolean = false,
    val takeoverActive: Boolean = false,
    val takeoverReason: String? = null,
    val takeoverId: Long = 0,
    val fromSources: Boolean = false,
    val clearingData: Boolean = false,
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

    init {
        backend.observePage { publishPage(it) }
    }

    fun setRecoverySuspended(suspended: Boolean) {
        mutableState.update { it.copy(
            recoverySuspended = suspended,
            takeoverActive = !suspended && it.takeoverActive,
            fromSources = !suspended && it.fromSources,
            takeoverReason = if (suspended) null else it.takeoverReason,
        ) }
    }

    private fun checkAvailable() {
        check(!mutableState.value.clearingData)
        if (mutableState.value.recoverySuspended) {
            throw IllegalStateException("Offscreen browser is suspended in crash recovery mode")
        }
    }

    private fun publishPage(page: BrowserPageInfo): BrowserPageInfo {
        val next = mutableState.updateAndGet { it.copy(
            url = page.url,
            title = page.title,
            loading = page.loading,
            canGoBack = page.canGoBack,
            canGoForward = page.canGoForward,
        ) }
        return next.toPageInfo()
    }

    override suspend fun open(url: String, waitUntil: String, timeoutMs: Long): BrowserPageInfo {
        checkAvailable()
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
        checkAvailable()
        val snap = backend.snapshot(includeText, includeElements, includeScreenshot, maxTextChars, maxElements)
        val mergedPage = publishPage(snap.page)
        return browserSnapshot(mergedPage, snap.text, snap.elements, snap.screenshotPng)
    }

    override suspend fun act(request: BrowserActionRequest): BrowserPageInfo {
        checkAvailable()
        if (request.action == "takeover") {
            requestManualTakeover(request.reason)
            return mutableState.value.toPageInfo()
        }
        return publishPage(backend.act(request))
    }

    override suspend fun evalJs(script: String): String {
        checkAvailable()
        return backend.evalJs(script)
    }

    override suspend fun cookies(url: String): String {
        checkAvailable()
        return backend.cookies(url)
    }

    override suspend fun setCookie(url: String, cookie: String) {
        checkAvailable()
        backend.setCookie(url, cookie)
    }

    override suspend fun requestManualTakeover(reason: String?) {
        beginReading(reason)
    }

    private fun beginReading(reason: String?, fromSources: Boolean = false) = mutableState.updateAndGet { current ->
        check(!current.recoverySuspended && !current.clearingData && (!fromSources || !current.takeoverActive))
        current.copy(takeoverActive = true, takeoverId = current.takeoverId + 1, fromSources = fromSources,
            takeoverReason = reason?.trim()?.takeIf { it.isNotEmpty() })
    }

    fun showFromSettings() {
        mutableState.update { current ->
            if (current.recoverySuspended || current.clearingData || current.takeoverActive) current
            else current.copy(takeoverActive = true, takeoverId = current.takeoverId + 1)
        }
    }

    suspend fun visitFromAddress(input: String) {
        check(state.value.takeoverActive)
        val target = requireNotNull(browserAddress(input))
        open(target, "none", 0)
    }

    suspend fun visitFromSource(raw: String) {
        val target = requireNotNull(browserLink(raw))
        val owner = beginReading(null, fromSources = true)
        try { open(target, "none", 0) }
        catch (failure: Exception) {
            mutableState.update { if (it.takeoverId != owner.takeoverId) it else it.copy(takeoverActive = false, fromSources = false) }
            throw failure
        }
    }

    suspend fun stopFromToolbar() {
        check(state.value.takeoverActive)
        checkAvailable()
        publishPage(backend.stopLoading())
    }

    suspend fun closeFromToolbar() {
        check(state.value.takeoverActive)
        checkAvailable()
        publishPage(backend.closePage())
    }

    suspend fun clearFromToolbar() {
        mutableState.update {
            check(it.takeoverActive && !it.clearingData && !it.recoverySuspended)
            it.copy(clearingData = true)
        }
        try { publishPage(backend.clearBrowsingData()) }
        finally { mutableState.update { it.copy(clearingData = false) } }
    }

    override suspend fun finishManualTakeover() {
        mutableState.update { it.copy(takeoverActive = false, takeoverReason = null, fromSources = false) }
        runCatching { publishPage(backend.currentPage()) }
    }

    override fun webViewOrNull(): WebView? = backend.webViewOrNull()

    override suspend fun <T> withWebView(block: (WebView) -> T): T {
        checkAvailable()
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
