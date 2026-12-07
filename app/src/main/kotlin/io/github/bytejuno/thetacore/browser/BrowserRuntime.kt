package io.github.bytejuno.thetacore.browser

import android.content.Context
import io.github.bytejuno.thetacore.sdk.Tool

/** Process-wide owner for the shared offscreen WebView browser and its manual takeover UI. */
internal class BrowserRuntime(context: Context) {
    private val backend = AndroidWebViewBrowserBackend(context.applicationContext)
    val controller: SharedBrowserController = SharedBrowserController(backend)

    fun tools(): List<Tool> = browserBuiltInTools(controller)

    fun setRecoverySuspended(suspended: Boolean) {
        controller.setRecoverySuspended(suspended)
    }

    companion object {
        @Volatile private var instance: BrowserRuntime? = null

        fun get(context: Context): BrowserRuntime = instance ?: synchronized(this) {
            instance ?: BrowserRuntime(context).also { instance = it }
        }
    }
}
