package io.github.bytejuno.thetacore.terminal

import android.annotation.SuppressLint
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.MutableContextWrapper
import android.graphics.Color
import android.text.InputType
import android.os.Handler
import android.os.Looper
import android.util.Base64
import android.view.KeyEvent
import android.view.View
import android.view.ViewGroup
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputConnection
import android.view.inputmethod.InputMethodManager
import android.webkit.RenderProcessGoneDetail
import android.webkit.WebMessage
import android.webkit.WebMessagePort
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.FrameLayout
import androidx.core.net.toUri
import java.io.ByteArrayInputStream
import io.github.bytejuno.thetacore.R

internal val ptyKeys = listOf(
    R.string.console_esc to "kesc", R.string.console_tab to "ktab", R.string.pty_ctrl to "ctrl",
    R.string.pty_alt to "alt", R.string.pty_interrupt to "kinterrupt", R.string.console_left to "kleft",
    R.string.console_up to "kup", R.string.console_down to "kdown", R.string.console_right to "kright",
    R.string.pty_enter to "kenter", R.string.pty_home to "khome", R.string.pty_end to "kend",
    R.string.pty_pgup to "kpgup", R.string.pty_pgdn to "kpgdn", R.string.pty_delete to "kdel",
    R.string.pty_smaller to "z-1", R.string.pty_larger to "z1",
)

internal enum class PtyEvent { READY, CLEAR, OVERFLOW, LOST }

private const val ORIGIN = "https://terminal.theta.invalid"
private const val PAGE = "$ORIGIN/index.html"
private val files = mapOf(
    "index.html" to "text/html", "console.js" to "text/javascript",
    "vendor/xterm.css" to "text/css", "vendor/xterm.js" to "text/javascript",
    "vendor/addon-fit.js" to "text/javascript",
)

/** One retained xterm buffer per live shell, including alternate screen and terminal modes.
 * All WebView and port calls are confined to the main thread. */
internal class PtyScreen(context: Context, private val session: PtySession) {
    private val app = context.applicationContext
    private val wrapper = MutableContextWrapper(app)
    private val main = Handler(Looper.getMainLooper())
    private val output = session.output
    private var port: WebMessagePort? = null
    private var ready = false
    private var inFlight = false
    private var cursor = 0L
    private var disposed = false
    private var container: FrameLayout? = null
    private var onEvent: ((PtyEvent) -> Unit)? = null
    private var copying = false
    private var view: WebView? = null

    fun attach(parent: FrameLayout, event: (PtyEvent) -> Unit) {
        container = parent
        onEvent = event
        val web = view ?: create().also { view = it }
        wrapper.baseContext = parent.context
        (web.parent as? ViewGroup)?.removeView(web)
        parent.addView(web, -1, -1)
        output.foreground(ready)
        if (ready) { send("r"); send("m00"); event(PtyEvent.READY); focusInput() }
    }

    fun detach(parent: FrameLayout) {
        if (parent !== container) return
        output.foreground(false)
        view?.clearFocus()
        parent.removeAllViews()
        wrapper.baseContext = app
        copying = false
        container = null
        onEvent = null
        if (output.finished) dispose()
    }

    private fun dispose() {
        disposed = true
        output.foreground(false)
        output.connect(null)
        port?.close()
        port = null
        view?.destroy()
        view = null
        if (session.screen === this) session.screen = null
    }

    // Chromium's Android IME can reorder keypress and composition events during
    // fast hardware input. Keep physical key-downs on the same port as the key
    // strip. Composing text, dead keys and shortcuts still belong to the IME/xterm.
    private inner class TerminalView : WebView(wrapper) {
        override fun onCreateInputConnection(outAttrs: EditorInfo): InputConnection? {
            val connection = super.onCreateInputConnection(outAttrs)
            outAttrs.inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS or
                InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD or InputType.TYPE_TEXT_FLAG_MULTI_LINE
            outAttrs.imeOptions = outAttrs.imeOptions or EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING or
                EditorInfo.IME_FLAG_NO_EXTRACT_UI
            return connection
        }

        override fun dispatchKeyEvent(event: KeyEvent): Boolean {
            if (!ready || event.isCtrlPressed || event.isAltPressed || event.isMetaPressed ||
                event.action == KeyEvent.ACTION_MULTIPLE) return super.dispatchKeyEvent(event)
            val message = when (event.keyCode) {
                KeyEvent.KEYCODE_ENTER, KeyEvent.KEYCODE_NUMPAD_ENTER -> "kenter"
                KeyEvent.KEYCODE_DEL -> "kbackspace"
                KeyEvent.KEYCODE_ESCAPE -> "kesc"
                KeyEvent.KEYCODE_TAB -> if (!event.isShiftPressed) "ktab" else null
                KeyEvent.KEYCODE_DPAD_UP -> "kup"
                KeyEvent.KEYCODE_DPAD_DOWN -> "kdown"
                KeyEvent.KEYCODE_DPAD_LEFT -> "kleft"
                KeyEvent.KEYCODE_DPAD_RIGHT -> "kright"
                else -> event.unicodeChar.takeIf { it in 32..0x10ffff }?.let { "t" + String(Character.toChars(it)) }
            } ?: return super.dispatchKeyEvent(event)
            if (event.action == KeyEvent.ACTION_DOWN) send(message)
            return true
        }
    }

    @SuppressLint("SetJavaScriptEnabled") // Only the APK's allowlisted resources can be loaded.
    private fun create(): WebView = TerminalView().apply {
        setBackgroundColor(Color.rgb(16, 21, 30))
        isSaveEnabled = false
        importantForAutofill = View.IMPORTANT_FOR_AUTOFILL_NO_EXCLUDE_DESCENDANTS
        isLongClickable = false
        setOnLongClickListener { true }
        settings.apply {
            allowFileAccess = false
            allowContentAccess = false
            blockNetworkLoads = true
            javaScriptEnabled = true
            setSupportZoom(false)
            textZoom = 100
        }
        webViewClient = object : WebViewClient() {
            override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest) = true
            override fun shouldInterceptRequest(view: WebView, request: WebResourceRequest): WebResourceResponse {
                val name = request.url.toString().removePrefix("$ORIGIN/")
                val type = files[name]
                return if (type != null && request.url.toString() == "$ORIGIN/$name" && request.method == "GET") {
                    WebResourceResponse(type, "UTF-8", app.assets.open("terminal/$name"))
                } else WebResourceResponse("text/plain", "UTF-8", 403, "Forbidden", emptyMap(), ByteArrayInputStream(byteArrayOf()))
            }

            override fun onPageFinished(web: WebView, url: String) {
                if (disposed || url != PAGE || web.url != PAGE || port != null) return
                val pair = web.createWebMessageChannel()
                port = pair[0]
                pair[0].setWebMessageCallback(object : WebMessagePort.WebMessageCallback() {
                    override fun onMessage(source: WebMessagePort, message: WebMessage) {
                        if (!disposed && port === source) message.data?.let(::receive)
                    }
                })
                web.postWebMessage(WebMessage("terminal", arrayOf(pair[1])), ORIGIN.toUri())
            }

            override fun onRenderProcessGone(web: WebView, detail: RenderProcessGoneDetail): Boolean {
                (web.parent as? ViewGroup)?.removeView(web)
                dispose()
                onEvent?.invoke(PtyEvent.LOST)
                return true
            }
        }
        loadUrl(PAGE)
    }

    private fun receive(data: String) {
        when {
            data == "ready" -> {
                ready = true
                output.connect { main.post { pump() } }
                output.foreground(container != null)
                onEvent?.invoke(PtyEvent.READY)
                focusInput()
            }
            data == "ack" && inFlight -> {
                session.parsed = maxOf(session.parsed, cursor)
                inFlight = false
                output.acknowledge(cursor)
                pump()
            }
            data == "clear" -> onEvent?.invoke(PtyEvent.CLEAR)
            data.startsWith('r') -> {
                val size = data.drop(1).split(',')
                val cols = size.getOrNull(0)?.toIntOrNull() ?: return
                val rows = size.getOrNull(1)?.toIntOrNull() ?: return
                if (container != null) session.resize(cols, rows)
            }
            data.startsWith('c') && copying && container != null -> {
                copying = false
                if (data.length > 1) app.getSystemService(ClipboardManager::class.java)
                    .setPrimaryClip(ClipData.newPlainText("", data.drop(1).take(262144)))
            }
            (data.startsWith('i') || data.startsWith('b')) && !output.finished -> {
                // Ignore device replies generated by replay after a renderer crash.
                if (cursor <= session.parsed && inFlight) return
                val encoding = if (data[0] == 'b') Charsets.ISO_8859_1 else Charsets.UTF_8
                if (!session.send(data.substring(1).toByteArray(encoding))) onEvent?.invoke(PtyEvent.OVERFLOW)
            }
        }
    }

    private fun pump() {
        if (disposed || inFlight || !ready) return
        if (output.finished && container == null) { dispose(); return }
        val replay = (session.parsed - cursor).coerceIn(0L, 32768L).toInt()
        val chunk = output.read(cursor, if (replay > 0) replay else 32768)
        if (chunk.data.isEmpty()) return
        cursor = chunk.next
        inFlight = true
        val code = if (chunk.overrun) "x" else "o"
        send(code + Base64.encodeToString(chunk.data, Base64.NO_WRAP))
    }

    fun send(data: String) {
        if (!ready || disposed) return
        if (data == "c") copying = true
        port?.postMessage(WebMessage(data))
    }

    fun modifiers(ctrl: Boolean, alt: Boolean) = send("m" + (if (ctrl) "1" else "0") + (if (alt) "1" else "0"))
    fun paste(text: String) = send("p$text")
    fun copy() = send("c")
    fun discard() { if (!disposed && container == null) dispose() }

    private fun focusInput() {
        val web = view ?: return
        web.post {
            if (container != null && !disposed && !output.finished && web.isAttachedToWindow) {
                web.requestFocus()
                send("f")
            }
        }
    }

    fun keyboard() {
        val web = view ?: return
        web.requestFocus()
        send("f")
        web.post { web.context.getSystemService(InputMethodManager::class.java).showSoftInput(web, 0) }
    }
}
