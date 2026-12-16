package io.github.bytejuno.thetacore.entry

import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.util.SizeF
import android.view.View
import android.widget.RemoteViews
import io.github.bytejuno.thetacore.R

class ThetaQuickWidgetProvider : AppWidgetProvider() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != Intent.ACTION_LOCALE_CHANGED) return super.onReceive(context, intent)
        val manager = AppWidgetManager.getInstance(context)
        val ids = manager.getAppWidgetIds(ComponentName(context, javaClass))
        if (ids.isNotEmpty()) onUpdate(context, manager, ids)
    }

    override fun onUpdate(context: Context, manager: AppWidgetManager, ids: IntArray) {
        val store = QuickWorkflowPresets(context)
        val (first, extra) = store.widgetActions()
        val base = buildViews(context, first)
        val views = if (first == null || extra == null) base else RemoteViews(mapOf(
            SizeF(180f, 120f) to base,
            SizeF(180f, 195f) to buildViews(context, first, extra),
        ))
        ids.forEach { manager.updateAppWidget(it, views) }
    }

    internal fun buildViews(context: Context,
        preset: QuickWorkflowPreset? = QuickWorkflowPresets(context).read().firstOrNull(),
        extra: QuickWorkflowPreset? = null,
    ): RemoteViews {
        return RemoteViews(context.packageName, R.layout.theta_quick_widget).apply {
            setTextViewText(R.id.quick_widget_ask_label, context.getString(R.string.quick_label))
            setTextViewText(R.id.quick_widget_capture_label, context.getString(R.string.quick_widget_screen))
            setContentDescription(R.id.quick_widget_ask, context.getString(R.string.quick_label))
            setContentDescription(R.id.quick_widget_capture, context.getString(R.string.quick_widget_capture))
            setOnClickPendingIntent(R.id.quick_widget_ask, pending(context, 0))
            setOnClickPendingIntent(R.id.quick_widget_capture, pending(context, 1))
            fun workflow(id: Int, code: Int, item: QuickWorkflowPreset?) {
                setViewVisibility(id, if (item == null) View.GONE else View.VISIBLE)
                setTextViewText(id, item?.title.orEmpty())
                setOnClickPendingIntent(id, item?.let { pending(context, code, it) })
            }
            workflow(R.id.quick_widget_workflow, 2, preset)
            workflow(R.id.quick_widget_secondary, 3, extra)
        }
    }

    internal fun pending(context: Context, action: Int, preset: QuickWorkflowPreset? = null): PendingIntent {
        require(action in 0..3)
        val intent = QuickEntryContract.shortcutIntent(context,
            prompt = if (action >= 2) preset?.prompt else null,
            attachScreenshot = action == 1 || (action >= 2 && preset?.attachScreenshot == true))
        return PendingIntent.getActivity(context, action, intent,
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
    }
}
