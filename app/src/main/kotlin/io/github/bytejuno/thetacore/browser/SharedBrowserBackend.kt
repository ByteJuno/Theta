package io.github.bytejuno.thetacore.browser

import android.annotation.SuppressLint
import android.content.Context
import android.content.Intent
import android.content.MutableContextWrapper
import android.graphics.Bitmap
import android.graphics.Canvas
import android.net.Uri
import android.os.Looper
import android.os.Message
import android.view.Surface
import android.view.View
import android.view.ViewGroup
import android.webkit.CookieManager
import android.webkit.RenderProcessGoneDetail
import android.webkit.ValueCallback
import android.webkit.JsResult
import android.webkit.JsPromptResult
import android.webkit.WebChromeClient
import android.webkit.WebResourceRequest
import android.webkit.WebSettings
import android.webkit.WebStorage
import android.webkit.WebView
import android.webkit.WebViewClient
import io.github.bytejuno.thetacore.sdk.BrowserActionRequest
import io.github.bytejuno.thetacore.sdk.BrowserElementInfo
import io.github.bytejuno.thetacore.sdk.BrowserPageInfo
import io.github.bytejuno.thetacore.sdk.BrowserSnapshot
import io.github.bytejuno.thetacore.sdk.browserElementInfo
import io.github.bytejuno.thetacore.sdk.browserPageInfo
import io.github.bytejuno.thetacore.sdk.browserSnapshot
import java.io.ByteArrayOutputStream
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

internal typealias BrowserFileChooserHandler = (
    intent: Intent,
    onResult: (Array<Uri>?) -> Unit,
) -> Boolean

/** Injectable backend seam so browser logic and tools can be verified in deterministic JVM tests. */
internal interface SharedBrowserBackend {
    fun observePage(listener: (BrowserPageInfo) -> Unit) {}
    fun observeDialog(listener: (BrowserDialog?) -> Unit) {}
    fun respondToDialog(id: Long, accept: Boolean, input: String) {}
    fun observeProgress(listener: (Int) -> Unit) {}
    fun observeVisualCue(listener: (BrowserVisualCue) -> Unit) {}
    fun attachPreviewSurface(surface: Surface, width: Int, height: Int): Boolean = false
    fun detachPreviewSurface() {}
    suspend fun capturePreviewFrame(): BrowserLiveFrame? = null
    suspend fun setViewportPreset(preset: BrowserViewportPreset) {}
    suspend fun setViewportPreset(preset: BrowserViewportPreset, reload: Boolean) { setViewportPreset(preset) }
    fun setFileChooserHandler(handler: BrowserFileChooserHandler?) {}
    suspend fun stopLoading(): BrowserPageInfo = currentPage()
    suspend fun closePage(): BrowserPageInfo = open(BLANK_PAGE, "none", 0)
    suspend fun clearBrowsingData(): BrowserPageInfo
    suspend fun open(url: String, waitUntil: String, timeoutMs: Long): BrowserPageInfo
    suspend fun currentPage(): BrowserPageInfo
    suspend fun snapshot(
        includeText: Boolean,
        includeElements: Boolean,
        includeScreenshot: Boolean,
        maxTextChars: Int,
        maxElements: Int,
    ): BrowserSnapshot

    suspend fun act(request: BrowserActionRequest): BrowserPageInfo
    suspend fun evalJs(script: String): String
    suspend fun cookies(url: String): String
    suspend fun setCookie(url: String, cookie: String)
    fun webViewOrNull(): WebView?
    suspend fun <T> withWebView(block: (WebView) -> T): T
    fun attachToContainer(container: ViewGroup) {}
    fun detachFromContainer(container: ViewGroup) {}
}

/**
 * Shared process-wide Android WebView backend.
 *
 * Follows docs/DESIGN.md §2 open host contract:
 * - Native persistent Cookies, DOM Storage, and Web Storage shared across background agent actions
 *   and foreground manual takeover.
 * - No artificial cookie isolation or prompt-injection scrubbing.
 * - Direct main-thread access to the live [WebView] via [webViewOrNull] and [withWebView].
 */
internal class AndroidWebViewBrowserBackend(
    private val context: Context,
) : SharedBrowserBackend {

    @Volatile private var webView: WebView? = null
    @Volatile private var loading: Boolean = false
    @Volatile private var pageFinishedSignal: CompletableDeferred<Unit>? = null
    @Volatile private var lastUrl: String = ""
    @Volatile private var lastTitle: String = ""
    @Volatile private var viewportPreset: BrowserViewportPreset = BrowserViewportPreset.DESKTOP
    @Volatile private var takeoverContainer: ViewGroup? = null
    @Volatile private var fileChooserHandler: BrowserFileChooserHandler? = null
    private var pendingFileCallback: ValueCallback<Array<Uri>>? = null
    private var defaultUserAgent: String = ""
    private var cueSequence = 0L
    private var frameSequence = 0L
    private val surfaceHost = BrowserSurfaceHost(context.applicationContext)
    private var pageListener: ((BrowserPageInfo) -> Unit)? = null
    private var progressListener: ((Int) -> Unit)? = null
    private var cueListener: ((BrowserVisualCue) -> Unit)? = null
    private var closingPage = false
    private var blankReady: CompletableDeferred<Unit>? = null

    override fun observePage(listener: (BrowserPageInfo) -> Unit) { pageListener = listener }
    override fun observeProgress(listener: (Int) -> Unit) { progressListener = listener }
    override fun observeVisualCue(listener: (BrowserVisualCue) -> Unit) { cueListener = listener }

    private val dialogs = BrowserDialogs()
    private val pendingScripts = mutableSetOf<CompletableDeferred<String>>()
    override fun observeDialog(listener: (BrowserDialog?) -> Unit) { dialogs.observer = listener }
    override fun respondToDialog(id: Long, accept: Boolean, input: String) {
        dialogs.respond(id, accept, input, user = true)
    }

    private fun showDialog(kind: BrowserDialogKind, url: String?, message: String?, initial: String?, result: JsResult): Boolean {
        if (closingPage) {
            result.cancel()
            return true
        }
        val handler = android.os.Handler(android.os.Looper.getMainLooper())
        var expiry: Runnable? = null
        val id = dialogs.open(kind, url.orEmpty(), message.orEmpty(), initial.orEmpty()) { accept, text ->
            expiry?.let { handler.removeCallbacks(it) }
            if (!accept) result.cancel() else if (result is JsPromptResult) result.confirm(text) else result.confirm()
        }
        expiry = Runnable { dialogs.respond(id, false) }
        handler.postDelayed(requireNotNull(expiry), 60_000)
        // JavaScript blocks until a modal is answered. Return the dialog to the caller immediately.
        pageFinishedSignal?.complete(Unit)
        pendingScripts.toList().forEach { it.complete("null") }
        return true
    }

    private fun cancelPendingFileChooser() {
        pendingFileCallback?.onReceiveValue(null)
        pendingFileCallback = null
    }

    override fun setFileChooserHandler(handler: BrowserFileChooserHandler?) {
        fileChooserHandler = handler
        if (handler == null) {
            if (Looper.myLooper() == Looper.getMainLooper()) {
                cancelPendingFileChooser()
            } else {
                webView?.post { cancelPendingFileChooser() }
            }
        }
    }

    private fun emitCue(kind: BrowserCueKind, x: Float? = null, y: Float? = null, endX: Float? = null, endY: Float? = null) {
        val next = BrowserVisualCue(++cueSequence, kind, x, y, endX, endY, System.currentTimeMillis())
        cueListener?.invoke(next)
    }

    private fun notifyPage(view: WebView?) {
        pageListener?.invoke(browserPageInfo(lastUrl, lastTitle, loading,
            view?.canGoBack() == true, view?.canGoForward() == true))
    }

    @SuppressLint("SetJavaScriptEnabled")
    private fun ensureWebViewOnMain(): WebView {
        webView?.let { return it }
        val wrapper = MutableContextWrapper(context.applicationContext)
        val view = WebView(wrapper).apply {
            settings.javaScriptEnabled = true
            settings.domStorageEnabled = true
            settings.databaseEnabled = true
            settings.loadWithOverviewMode = true
            settings.useWideViewPort = true
            settings.builtInZoomControls = true
            settings.displayZoomControls = false
            settings.setSupportMultipleWindows(true)
            settings.javaScriptCanOpenWindowsAutomatically = true
            settings.mixedContentMode = WebSettings.MIXED_CONTENT_COMPATIBILITY_MODE
            defaultUserAgent = settings.userAgentString.orEmpty()
            applyViewportSettings(this, viewportPreset)
            CookieManager.getInstance().setAcceptCookie(true)
            CookieManager.getInstance().setAcceptThirdPartyCookies(this, true)
            webChromeClient = object : WebChromeClient() {
                override fun onJsAlert(view: WebView?, url: String?, message: String?, result: JsResult) =
                    showDialog(BrowserDialogKind.ALERT, url, message, null, result)
                override fun onJsConfirm(view: WebView?, url: String?, message: String?, result: JsResult) =
                    showDialog(BrowserDialogKind.CONFIRM, url, message, null, result)
                override fun onJsPrompt(view: WebView?, url: String?, message: String?, defaultValue: String?, result: JsPromptResult) =
                    showDialog(BrowserDialogKind.PROMPT, url, message, defaultValue, result)

                override fun onProgressChanged(view: WebView?, newProgress: Int) {
                    progressListener?.invoke(newProgress.coerceIn(0, 100))
                    // Chromium reports progress before onPageStarted when a link is waiting for headers.
                    if (!loading && newProgress in 1..99 && !closingPage) {
                        loading = true
                        notifyPage(view)
                    }
                }

                override fun onReceivedTitle(view: WebView?, title: String?) {
                    lastTitle = title.orEmpty()
                    notifyPage(view)
                }

                override fun onCreateWindow(
                    view: WebView?,
                    isDialog: Boolean,
                    isUserGesture: Boolean,
                    resultMsg: Message?,
                ): Boolean {
                    val hostView = view ?: return false
                    val transport = resultMsg?.obj as? WebView.WebViewTransport ?: return false
                    val redirected = AtomicBoolean(false)
                    val popup = WebView(context.applicationContext)
                    fun routeToHost(target: String?): Boolean {
                        val url = target?.trim().orEmpty()
                        val isHttp = url.startsWith("http://", ignoreCase = true) ||
                            url.startsWith("https://", ignoreCase = true)
                        if (!isHttp) return false
                        if (redirected.compareAndSet(false, true)) {
                            hostView.loadUrl(url)
                            popup.stopLoading()
                            popup.webViewClient = WebViewClient()
                            popup.post { runCatching { popup.destroy() } }
                        }
                        return true
                    }
                    popup.webViewClient = object : WebViewClient() {
                        override fun shouldOverrideUrlLoading(
                            v: WebView?,
                            request: WebResourceRequest?,
                        ): Boolean = routeToHost(request?.url?.toString())

                        override fun onPageStarted(v: WebView?, url: String?, favicon: Bitmap?) {
                            routeToHost(url)
                        }
                    }
                    transport.webView = popup
                    resultMsg.sendToTarget()
                    hostView.postDelayed({
                        if (redirected.compareAndSet(false, true)) {
                            runCatching {
                                popup.stopLoading()
                                popup.webViewClient = WebViewClient()
                                popup.destroy()
                            }
                        }
                    }, 10_000L)
                    return true
                }

                override fun onShowFileChooser(
                    webView: WebView?,
                    filePathCallback: ValueCallback<Array<Uri>>?,
                    fileChooserParams: FileChooserParams?,
                ): Boolean {
                    if (filePathCallback == null) return false
                    cancelPendingFileChooser()
                    val handler = fileChooserHandler ?: return false
                    val intent = runCatching { fileChooserParams?.createIntent() }.getOrNull()
                        ?: Intent(Intent.ACTION_GET_CONTENT).apply {
                            addCategory(Intent.CATEGORY_OPENABLE)
                            type = "*/*"
                        }
                    if (fileChooserParams?.mode == FileChooserParams.MODE_OPEN_MULTIPLE) {
                        intent.putExtra(Intent.EXTRA_ALLOW_MULTIPLE, true)
                    }
                    pendingFileCallback = filePathCallback
                    val launched = runCatching {
                        handler(intent) { uris ->
                            if (pendingFileCallback === filePathCallback) {
                                pendingFileCallback = null
                                filePathCallback.onReceiveValue(uris)
                            }
                        }
                    }.getOrDefault(false)
                    if (!launched) {
                        if (pendingFileCallback === filePathCallback) pendingFileCallback = null
                        return false
                    }
                    return true
                }
            }
            webViewClient = object : WebViewClient() {
                override fun onPageStarted(view: WebView?, url: String?, favicon: Bitmap?) {
                    dialogs.cancel()
                    if (url != BLANK_PAGE) closingPage = false
                    loading = true
                    lastTitle = ""
                    if (!url.isNullOrBlank()) lastUrl = url
                    notifyPage(view)
                }

                override fun doUpdateVisitedHistory(view: WebView?, url: String?, isReload: Boolean) {
                    if (!url.isNullOrBlank()) lastUrl = url
                    notifyPage(view)
                }

                override fun onPageFinished(view: WebView?, url: String?) {
                    if (!url.isNullOrBlank() && view?.url != null && view.url != url) return
                    if (closingPage && url == BLANK_PAGE) {
                        view?.clearHistory()
                        closingPage = false
                        blankReady?.complete(Unit)
                    }
                    loading = false
                    progressListener?.invoke(100)
                    if (!url.isNullOrBlank()) lastUrl = url
                    view?.title?.let { lastTitle = it }
                    if (viewportPreset == BrowserViewportPreset.DESKTOP && url != BLANK_PAGE) {
                        view?.evaluateJavascript(DESKTOP_VIEWPORT_META_JS, null)
                    }
                    pageFinishedSignal?.complete(Unit)
                    notifyPage(view)
                }

                override fun onRenderProcessGone(view: WebView?, detail: RenderProcessGoneDetail?): Boolean {
                    dialogs.cancel()
                    cancelPendingFileChooser()
                    surfaceHost.detach(view)
                    (view?.parent as? ViewGroup)?.removeView(view)
                    runCatching { view?.destroy() }
                    if (webView === view) webView = null
                    loading = false
                    progressListener?.invoke(0)
                    pageFinishedSignal?.complete(Unit)
                    notifyPage(null)
                    return true
                }
            }
            measure(
                View.MeasureSpec.makeMeasureSpec(viewportPreset.widthPx, View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(viewportPreset.heightPx, View.MeasureSpec.EXACTLY),
            )
            layout(0, 0, viewportPreset.widthPx, viewportPreset.heightPx)
        }
        webView = view
        return view
    }

    private fun applyViewportSettings(view: WebView, preset: BrowserViewportPreset) {
        view.settings.userAgentString = if (preset == BrowserViewportPreset.DESKTOP) {
            buildDesktopUserAgent(defaultUserAgent)
        } else {
            defaultUserAgent
        }
    }

    override suspend fun setViewportPreset(preset: BrowserViewportPreset) =
        setViewportPreset(preset, reload = true)

    override suspend fun setViewportPreset(preset: BrowserViewportPreset, reload: Boolean) {
        viewportPreset = preset
        withContext(Dispatchers.Main.immediate) {
            val view = webView ?: return@withContext
            applyViewportSettings(view, preset)
            if (takeoverContainer == null && !surfaceHost.isAttached) {
                view.measure(
                    View.MeasureSpec.makeMeasureSpec(preset.widthPx, View.MeasureSpec.EXACTLY),
                    View.MeasureSpec.makeMeasureSpec(preset.heightPx, View.MeasureSpec.EXACTLY),
                )
                view.layout(0, 0, preset.widthPx, preset.heightPx)
            }
            if (reload && !lastUrl.isBlank() && lastUrl != BLANK_PAGE) {
                view.reload()
            }
        }
    }

    override fun attachPreviewSurface(surface: Surface, width: Int, height: Int): Boolean {
        // Exclusive parent arbitration: never steal WebView from full-screen takeover.
        if (takeoverContainer != null) return false
        val view = runCatching { ensureWebViewOnMain() }.getOrNull() ?: return false
        return surfaceHost.attach(surface, width, height, view, viewportPreset)
    }

    override fun detachPreviewSurface() {
        val view = webView
        surfaceHost.detach(view)
        if (view != null && takeoverContainer == null) {
            view.measure(
                View.MeasureSpec.makeMeasureSpec(viewportPreset.widthPx, View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(viewportPreset.heightPx, View.MeasureSpec.EXACTLY),
            )
            view.layout(0, 0, viewportPreset.widthPx, viewportPreset.heightPx)
        }
    }

    override suspend fun capturePreviewFrame(): BrowserLiveFrame? {
        if (takeoverContainer != null) return null
        val png = runCatching { capturePng() }.getOrNull() ?: return null
        return BrowserLiveFrame(++frameSequence, png, viewportPreset.widthPx, viewportPreset.heightPx)
    }

    override suspend fun open(url: String, waitUntil: String, timeoutMs: Long): BrowserPageInfo {
        val cleanUrl = normalizeBrowserUrl(url)
        val signal = CompletableDeferred<Unit>()
        withContext(Dispatchers.Main.immediate) {
            val view = ensureWebViewOnMain()
            dialogs.cancel()
            pageFinishedSignal = signal
            loading = true
            lastUrl = cleanUrl
            emitCue(BrowserCueKind.NAVIGATE)
            view.loadUrl(cleanUrl)
        }
        val waitMode = waitUntil.trim().lowercase()
        if (waitMode != "commit" && waitMode != "none") {
            withTimeoutOrNull(timeoutMs.coerceIn(500L, 120_000L)) {
                signal.await()
            }
            if (waitMode == "networkidle") {
                delay(400)
            }
        }
        return currentPage()
    }

    override suspend fun closePage(): BrowserPageInfo = withContext(Dispatchers.Main.immediate) {
        stopLoading()
        closingPage = true
        dialogs.cancel()
        lastTitle = ""
        lastUrl = BLANK_PAGE
        ensureWebViewOnMain().loadUrl(BLANK_PAGE)
        browserPageInfo(url = BLANK_PAGE)
    }

    /** Only the explicit user confirmation clears site data. Let the old document unload first. */
    override suspend fun clearBrowsingData(): BrowserPageInfo = withContext(NonCancellable + Dispatchers.Main.immediate) {
        val view = ensureWebViewOnMain()
        val ready = CompletableDeferred<Unit>()
        blankReady = ready
        try {
            closePage()
            check(withTimeoutOrNull(8_000) { ready.await() } != null && view.url == BLANK_PAGE)
        } finally { blankReady = null }
        view.clearCache(true)
        WebStorage.getInstance().deleteAllData()
        val manager = CookieManager.getInstance()
        val removed = CompletableDeferred<Unit>()
        manager.removeAllCookies { removed.complete(Unit) }
        check(withTimeoutOrNull(8_000) { removed.await() } != null)
        withContext(Dispatchers.IO) { manager.flush() }
        currentPage()
    }

    override suspend fun stopLoading(): BrowserPageInfo = withContext(Dispatchers.Main.immediate) {
        webView?.stopLoading()
        loading = false
        lastUrl = webView?.url.orEmpty()
        lastTitle = webView?.title.orEmpty()
        pageFinishedSignal?.complete(Unit)
        currentPage()
    }

    override suspend fun currentPage(): BrowserPageInfo = withContext(Dispatchers.Main.immediate) {
        val view = webView
        browserPageInfo(
            url = view?.url?.takeIf { it.isNotBlank() } ?: lastUrl,
            title = view?.title?.takeIf { it.isNotBlank() } ?: lastTitle,
            loading = loading,
            canGoBack = view?.canGoBack() ?: false,
            canGoForward = view?.canGoForward() ?: false,
        )
    }

    override suspend fun snapshot(
        includeText: Boolean,
        includeElements: Boolean,
        includeScreenshot: Boolean,
        maxTextChars: Int,
        maxElements: Int,
    ): BrowserSnapshot {
        val page = currentPage()
        if (withContext(Dispatchers.Main.immediate) { dialogs.current != null }) {
            return browserSnapshot(page, "", emptyList(), null)
        }
        val text = if (includeText) {
            val raw = evalJsRaw(
                "(function(){var t=(document.body&&document.body.innerText)?document.body.innerText:'';return t.slice(0,${maxTextChars.coerceIn(256, 200_000)});})()",
            )
            decodeJsJsonString(raw)
        } else {
            ""
        }
        val elements = if (includeElements) {
            val script = buildElementExtractScript(maxElements.coerceIn(1, 300))
            parseExtractedElements(evalJsRaw(script))
        } else {
            emptyList()
        }
        val screenshot = if (includeScreenshot) capturePng() else null
        return browserSnapshot(
            page = page,
            text = text,
            elements = elements,
            screenshotPng = screenshot,
        )
    }

    override suspend fun act(request: BrowserActionRequest): BrowserPageInfo {
        withContext(Dispatchers.Main.immediate) {
            if (request.action in setOf("back", "forward", "reload")) dialogs.cancel()
            else if (request.action != "handle_dialog") check(dialogs.current == null) { "Resolve the pending web dialog first" }
        }
        when (request.action) {
            "handle_dialog" -> withContext(Dispatchers.Main.immediate) {
                require(request is ControlAction)
                check(dialogs.respond(requireNotNull(request.dialogId), request.desired?.booleanOrNull == true)) {
                    "Dialog changed or user confirmation is required"
                }
            }
            "select_option", "set_checked", "wait_for_selector", "wait_for" -> {
                require(request is ControlAction)
                if (request.action == "select_option" || request.action == "set_checked") emitElementCue(BrowserCueKind.FILL, request)
                applyControl(request) { script -> decodeJsJsonString(evalJsRaw(script)) }
            }
            "back" -> withContext(Dispatchers.Main.immediate) {
                val v = ensureWebViewOnMain()
                if (v.canGoBack()) v.goBack()
            }
            "forward" -> withContext(Dispatchers.Main.immediate) {
                val v = ensureWebViewOnMain()
                if (v.canGoForward()) v.goForward()
            }
            "reload" -> withContext(Dispatchers.Main.immediate) {
                ensureWebViewOnMain().reload()
            }
            "wait" -> {
                delay((request.amount ?: 1000).coerceIn(50, 15_000).toLong())
            }
            "scroll" -> {
                val dir = request.direction ?: "down"
                val amount = (request.amount ?: 600).coerceIn(50, 10_000)
                val (dx, dy) = when (dir) {
                    "up" -> 0 to -amount
                    "left" -> -amount to 0
                    "right" -> amount to 0
                    else -> 0 to amount
                }
                when (dir) {
                    "up" -> emitCue(BrowserCueKind.SCROLL, 0.5f, 0.72f, 0.5f, 0.28f)
                    "left" -> emitCue(BrowserCueKind.SCROLL, 0.75f, 0.5f, 0.25f, 0.5f)
                    "right" -> emitCue(BrowserCueKind.SCROLL, 0.25f, 0.5f, 0.75f, 0.5f)
                    else -> emitCue(BrowserCueKind.SCROLL, 0.5f, 0.28f, 0.5f, 0.72f)
                }
                evalJsRaw("window.scrollBy($dx, $dy); 'ok';")
            }
            "click" -> {
                emitElementCue(BrowserCueKind.CLICK, request)
                val script = buildClickScript(request)
                evalJsRaw(script)
            }
            "fill", "type" -> {
                emitElementCue(BrowserCueKind.FILL, request)
                val script = buildFillScript(request)
                evalJsRaw(script)
            }
            else -> throw IllegalArgumentException("Unsupported browser action: ${request.action}")
        }
        delay(120)
        return currentPage()
    }

    override suspend fun evalJs(script: String): String {
        require(script.isNotBlank()) { "JavaScript snippet must not be blank" }
        return decodeJsJsonString(evalJsRaw(script))
    }

    override suspend fun cookies(url: String): String = withContext(Dispatchers.Main.immediate) {
        CookieManager.getInstance().getCookie(normalizeBrowserUrl(url)).orEmpty()
    }

    override suspend fun setCookie(url: String, cookie: String) = withContext(Dispatchers.Main.immediate) {
        val manager = CookieManager.getInstance()
        manager.setCookie(normalizeBrowserUrl(url), cookie)
        manager.flush()
    }

    override fun webViewOrNull(): WebView? = webView

    override suspend fun <T> withWebView(block: (WebView) -> T): T = withContext(Dispatchers.Main.immediate) {
        block(ensureWebViewOnMain())
    }

    override fun attachToContainer(container: ViewGroup) {
        val view = ensureWebViewOnMain()
        (view.context as? MutableContextWrapper)?.baseContext = container.context
        surfaceHost.detach(view)
        takeoverContainer = container
        val currentParent = view.parent as? ViewGroup
        if (currentParent === container) return
        currentParent?.removeView(view)
        container.removeAllViews()
        container.addView(
            view,
            ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT,
            ),
        )
    }

    override fun detachFromContainer(container: ViewGroup) {
        val view = webView ?: return
        if (takeoverContainer === container) {
            takeoverContainer = null
            (view.context as? MutableContextWrapper)?.baseContext = context.applicationContext
        }
        if (view.parent === container) {
            container.removeView(view)
            view.measure(
                View.MeasureSpec.makeMeasureSpec(viewportPreset.widthPx, View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(viewportPreset.heightPx, View.MeasureSpec.EXACTLY),
            )
            view.layout(0, 0, viewportPreset.widthPx, viewportPreset.heightPx)
        }
    }

    private suspend fun emitElementCue(kind: BrowserCueKind, request: BrowserActionRequest) {
        val targetExpr = resolveTargetJs(request)
        if (targetExpr != null) {
            val raw = runCatching { decodeJsJsonString(evalJsRaw(buildCueGeometryJs(targetExpr))) }.getOrNull().orEmpty()
            val obj = runCatching { Json.parseToJsonElement(raw).jsonObject }.getOrNull()
            val nx = obj?.get("x")?.jsonPrimitive?.contentOrNull?.toFloatOrNull()
            val ny = obj?.get("y")?.jsonPrimitive?.contentOrNull?.toFloatOrNull()
            if (nx != null && ny != null) {
                emitCue(kind, nx.coerceIn(0f, 1f), ny.coerceIn(0f, 1f))
                return
            }
        }
        if (request.x != null && request.y != null) {
            val w = viewportPreset.widthPx.toFloat().coerceAtLeast(1f)
            val h = viewportPreset.heightPx.toFloat().coerceAtLeast(1f)
            emitCue(kind, (request.x!! / w).coerceIn(0f, 1f), (request.y!! / h).coerceIn(0f, 1f))
        }
    }

    private suspend fun evalJsRaw(script: String): String = withContext(Dispatchers.Main.immediate) {
        val view = ensureWebViewOnMain()
        check(dialogs.current == null) { "Resolve the pending web dialog first" }
        val result = CompletableDeferred<String>()
        pendingScripts.add(result)
        try {
            view.evaluateJavascript(script) { value -> result.complete(value ?: "null") }
            result.await()
        } finally { pendingScripts.remove(result) }
    }

    private suspend fun capturePng(): ByteArray? = withContext(Dispatchers.Main.immediate) {
        val view = ensureWebViewOnMain()
        val width = view.width.takeIf { it > 0 } ?: viewportPreset.widthPx
        val height = view.height.takeIf { it > 0 } ?: viewportPreset.heightPx
        val bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
        try {
            val canvas = Canvas(bitmap)
            view.draw(canvas)
            ByteArrayOutputStream().use { out ->
                bitmap.compress(Bitmap.CompressFormat.PNG, 90, out)
                out.toByteArray()
            }
        } finally {
            bitmap.recycle()
        }
    }

    companion object {
        private const val OFFSCREEN_WIDTH_PX = 1080
        private const val OFFSCREEN_HEIGHT_PX = 1920

        internal fun normalizeBrowserUrl(url: String): String {
            val clean = url.trim()
            require(clean.isNotEmpty()) { "Browser URL must not be blank" }
            return if ("://" in clean || clean.startsWith("about:") || clean.startsWith("data:") || clean.startsWith("javascript:")) {
                clean
            } else {
                "https://$clean"
            }
        }

        internal fun decodeJsJsonString(raw: String): String {
            val trimmed = raw.trim()
            if (trimmed == "null" || trimmed == "undefined") return ""
            return runCatching {
                val elem = Json.parseToJsonElement(trimmed)
                (elem as? JsonPrimitive)?.contentOrNull ?: elem.toString()
            }.getOrDefault(trimmed)
        }

        internal fun parseExtractedElements(raw: String): List<BrowserElementInfo> {
            val decoded = decodeJsJsonString(raw)
            if (decoded.isBlank()) return emptyList()
            return runCatching {
                val arr = Json.parseToJsonElement(decoded).jsonArray
                arr.mapIndexedNotNull { idx, elem ->
                    val obj = elem as? JsonObject ?: return@mapIndexedNotNull null
                    val attrPlaceholder = "placeholder"
                    browserElementInfo(
                        index = obj["index"]?.jsonPrimitive?.intOrNull ?: idx,
                        tag = obj["tag"]?.jsonPrimitive?.contentOrNull.orEmpty(),
                        role = obj["role"]?.jsonPrimitive?.contentOrNull.orEmpty(),
                        text = obj["text"]?.jsonPrimitive?.contentOrNull.orEmpty(),
                        selector = obj["selector"]?.jsonPrimitive?.contentOrNull.orEmpty(),
                        href = obj["href"]?.jsonPrimitive?.contentOrNull?.takeIf { it.isNotBlank() },
                        placeholder = obj[attrPlaceholder]?.jsonPrimitive?.contentOrNull?.takeIf { it.isNotBlank() },
                    )
                }
            }.getOrDefault(emptyList())
        }

        private fun buildElementExtractScript(maxElements: Int): String = """
            (function() {
              var nodes = document.querySelectorAll('a,button,input,textarea,select,[role="button"],[role="link"],[onclick]');
              var out = [];
              for (var i = 0; i < nodes.length && out.length < $maxElements; i++) {
                var el = nodes[i];
                el.setAttribute('data-theta-idx', String(out.length));
                var text = (el.innerText || el.value || el.getAttribute('aria-label') || '').trim().slice(0, 120);
                if (el.tagName === 'INPUT' && ['checkbox', 'radio'].includes(el.type)) {
                  text = (el.checked ? '[x] ' : '[ ] ') + text;
                }
                if (el.tagName === 'SELECT') {
                  text = Array.from(el.options).slice(0, 12).map(function(opt) {
                    return (opt.selected ? '* ' : '') + opt.label;
                  }).join(' | ').slice(0, 240);
                }
                var sel = el.id ? ('#' + el.id) : ('[data-theta-idx="' + out.length + '"]');
                out.push({
                  index: out.length,
                  tag: (el.tagName || '').toLowerCase(),
                  role: el.getAttribute('role') || '',
                  text: text,
                  selector: sel,
                  href: el.getAttribute('href') || '',
                  placeholder: el.getAttribute('placeholder') || ''
                });
              }
              return JSON.stringify(out);
            })()
        """.trimIndent()

        private fun buildClickScript(req: BrowserActionRequest): String {
            val targetExpr = resolveTargetJs(req)
            return if (targetExpr != null) {
                "(function(){var el=$targetExpr;if(!el)return 'not_found';el.click();return 'clicked';})()"
            } else if (req.x != null && req.y != null) {
                "(function(){var el=document.elementFromPoint(${req.x},${req.y});if(!el)return 'not_found';el.click();return 'clicked';})()"
            } else {
                throw IllegalArgumentException("click requires selector, elementIndex, or (x, y)")
            }
        }

        private fun buildFillScript(req: BrowserActionRequest): String {
            val targetExpr = resolveTargetJs(req)
                ?: throw IllegalArgumentException("fill requires selector or elementIndex")
            val textLiteral = JsonPrimitive(req.text.orEmpty()).toString()
            return """
                (function(){
                  var el=$targetExpr;
                  if(!el) return 'not_found';
                  el.focus();
                  el.value=$textLiteral;
                  el.dispatchEvent(new Event('input',{bubbles:true}));
                  el.dispatchEvent(new Event('change',{bubbles:true}));
                  return 'filled';
                })()
            """.trimIndent()
        }

        private fun resolveTargetJs(req: BrowserActionRequest): String? = when {
            req.selector != null -> "document.querySelector(${JsonPrimitive(req.selector!!)})"
            req.elementIndex != null -> "document.querySelector('[data-theta-idx=\"${req.elementIndex}\"]')"
            else -> null
        }
    }
}
