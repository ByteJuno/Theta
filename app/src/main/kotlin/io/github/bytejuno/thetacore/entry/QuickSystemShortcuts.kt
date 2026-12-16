package io.github.bytejuno.thetacore.entry

import android.app.StatusBarManager
import android.appwidget.AppWidgetManager
import android.content.ComponentName
import android.content.Context
import android.graphics.drawable.Icon
import io.github.bytejuno.thetacore.R

/** Both requests use the system confirmation UI. Launchers may decline or omit pinning. */
internal class QuickSystemShortcuts(context: Context) {
    private val app = context.applicationContext
    private val widget = ComponentName(app, ThetaQuickWidgetProvider::class.java)

    fun widgetCount(): Int = runCatching { AppWidgetManager.getInstance(app).getAppWidgetIds(widget).size }.getOrDefault(0)

    fun requestWidget(): Boolean = runCatching {
        val manager = AppWidgetManager.getInstance(app)
        manager.isRequestPinAppWidgetSupported && manager.requestPinAppWidget(widget, null, null)
    }.getOrDefault(false)

    fun requestTile(done: (Int) -> Unit) {
        try {
            app.getSystemService(StatusBarManager::class.java).requestAddTileService(
                ComponentName(app, QuickAskTileService::class.java), app.getString(R.string.quick_label),
                Icon.createWithResource(app, R.drawable.ic_chat_task), app.mainExecutor,
            ) { done(tileResult(it)) }
        } catch (_: RuntimeException) { done(R.string.quick_tile_manual) }
    }
}

internal fun tileResult(code: Int): Int = when (code) {
    StatusBarManager.TILE_ADD_REQUEST_RESULT_TILE_ADDED -> R.string.quick_tile_added
    StatusBarManager.TILE_ADD_REQUEST_RESULT_TILE_ALREADY_ADDED -> R.string.quick_tile_existing
    StatusBarManager.TILE_ADD_REQUEST_RESULT_TILE_NOT_ADDED -> R.string.quick_tile_cancelled
    else -> R.string.quick_tile_manual
}
