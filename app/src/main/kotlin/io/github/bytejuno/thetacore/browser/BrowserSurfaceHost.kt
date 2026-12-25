package io.github.bytejuno.thetacore.browser

import android.app.Presentation
import android.content.Context
import android.content.MutableContextWrapper
import android.content.res.Configuration
import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
import android.os.Bundle
import android.view.Gravity
import android.view.Surface
import android.view.ViewGroup
import android.view.WindowManager
import android.webkit.WebView
import android.widget.FrameLayout

/**
 * Hosts a zero-permission private [VirtualDisplay] and non-focusable [Presentation] so the shared
 * offscreen [WebView] renders live hardware-accelerated frames into a chat preview surface without
 * interrupting the user's keyboard or focus.
 */
internal class BrowserSurfaceHost(
    private val appContext: Context,
) {
    private var virtualDisplay: VirtualDisplay? = null
    private var presentation: BrowserPreviewPresentation? = null
    private var attachedWebView: WebView? = null
    private var activePreset: BrowserViewportPreset = BrowserViewportPreset.DESKTOP

    val isAttached: Boolean get() = presentation != null && virtualDisplay != null

    fun attach(
        surface: Surface,
        surfaceWidth: Int,
        surfaceHeight: Int,
        webView: WebView,
        preset: BrowserViewportPreset,
    ): Boolean {
        detach(webView)
        val dm = appContext.getSystemService(DisplayManager::class.java) ?: return false
        val spec = computeLiveViewportSpec(preset, surfaceWidth, surfaceHeight)
        val createdDisplay = runCatching {
            dm.createVirtualDisplay(
                "theta-browser-preview",
                spec.widthPx,
                spec.heightPx,
                spec.densityDpi,
                surface,
                DisplayManager.VIRTUAL_DISPLAY_FLAG_OWN_CONTENT_ONLY,
            )
        }.getOrElse {
            runCatching {
                dm.createVirtualDisplay(
                    "theta-browser-preview",
                    spec.widthPx,
                    spec.heightPx,
                    spec.densityDpi,
                    surface,
                    0,
                )
            }.getOrNull()
        } ?: return false

        return try {
            val container = FrameLayout(appContext)
            val createdPresentation = BrowserPreviewPresentation(appContext, createdDisplay.display, container)
            createdPresentation.show()
            syncWebViewContext(webView, preset)
            (webView.parent as? ViewGroup)?.removeView(webView)
            container.addView(
                webView,
                ViewGroup.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.MATCH_PARENT,
                ),
            )
            virtualDisplay = createdDisplay
            presentation = createdPresentation
            attachedWebView = webView
            activePreset = preset
            true
        } catch (error: RuntimeException) {
            android.util.Log.w("ThetaBrowser", "Preview presentation unavailable: ${error.javaClass.simpleName}")
            runCatching { createdDisplay.release() }
            detach(webView)
            false
        }
    }

    fun detach(webView: WebView? = attachedWebView) {
        val target = webView ?: attachedWebView
        val currentPresentation = presentation
        val currentDisplay = virtualDisplay
        presentation = null
        virtualDisplay = null
        attachedWebView = null
        if (target != null && currentPresentation != null && target.parent === currentPresentation.container) {
            runCatching { currentPresentation.container.removeView(target) }
        }
        if (target != null) {
            restoreWebViewContext(target)
        }
        if (currentPresentation != null) {
            runCatching { currentPresentation.dismiss() }
        }
        if (currentDisplay != null) {
            runCatching { currentDisplay.release() }
        }
    }

    private fun syncWebViewContext(webView: WebView, preset: BrowserViewportPreset) {
        val wrapper = webView.context as? MutableContextWrapper ?: return
        val config = Configuration(appContext.resources.configuration).apply {
            densityDpi = preset.densityDpi
        }
        val densityContext = appContext.createConfigurationContext(config)
        wrapper.baseContext = densityContext
    }

    fun restoreWebViewContext(webView: WebView) {
        val wrapper = webView.context as? MutableContextWrapper ?: return
        wrapper.baseContext = appContext
    }

    private class BrowserPreviewPresentation(
        context: Context,
        display: android.view.Display,
        val container: FrameLayout,
    ) : Presentation(context, display) {
        override fun onCreate(savedInstanceState: Bundle?) {
            super.onCreate(savedInstanceState)
            window?.apply {
                addFlags(
                    WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                        WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or
                        WindowManager.LayoutParams.FLAG_HARDWARE_ACCELERATED,
                )
                setGravity(Gravity.TOP or Gravity.START)
                setLayout(WindowManager.LayoutParams.MATCH_PARENT, WindowManager.LayoutParams.MATCH_PARENT)
            }
            setContentView(container)
        }
    }
}
