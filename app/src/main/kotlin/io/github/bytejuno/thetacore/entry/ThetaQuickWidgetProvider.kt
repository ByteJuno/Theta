package io.github.bytejuno.thetacore.entry

import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.Context
import android.view.View
import android.widget.RemoteViews
import io.github.bytejuno.thetacore.R

class ThetaQuickWidgetProvider : AppWidgetProvider() {
    override fun onUpdate(context: Context, manager: AppWidgetManager, ids: IntArray) {
        val views = buildViews(context)
        ids.forEach { manager.updateAppWidget(it, views) }
    }

    internal fun buildViews(context: Context): RemoteViews {
        val preset = QuickWorkflowPresets(context).read().firstOrNull()
        return RemoteViews(context.packageName, R.layout.theta_quick_widget).apply {
            setOnClickPendingIntent(R.id.quick_widget_ask, pending(context, 0))
            setOnClickPendingIntent(R.id.quick_widget_capture, pending(context, 1))
            setViewVisibility(R.id.quick_widget_workflow, if (preset == null) View.GONE else View.VISIBLE)
            if (preset != null) {
                setTextViewText(R.id.quick_widget_workflow, preset.title)
                setOnClickPendingIntent(R.id.quick_widget_workflow, pending(context, 2, preset))
            }
        }
    }

    internal fun pending(context: Context, action: Int, preset: QuickWorkflowPreset? = null): PendingIntent {
        require(action in 0..2)
        val intent = QuickEntryContract.shortcutIntent(context,
            prompt = if (action == 2) preset?.prompt else null,
            attachScreenshot = action == 1 || (action == 2 && preset?.attachScreenshot == true))
        return PendingIntent.getActivity(context, action, intent,
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
    }
}
