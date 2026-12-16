package io.github.bytejuno.thetacore.entry

import android.appwidget.AppWidgetManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import io.github.bytejuno.thetacore.R
import org.json.JSONArray
import org.json.JSONObject
import java.util.UUID

internal data class QuickWorkflowPreset(
    val id: String,
    val title: String,
    val prompt: String,
    val attachScreenshot: Boolean,
)

/** Ordered preferences shared by every quick surface; the first item is pinned. */
internal class QuickWorkflowPresets(context: Context) {
    private val context = context.applicationContext
    private val preferences = this.context.getSharedPreferences(FILE, Context.MODE_PRIVATE)

    fun defaults() = listOf(
        QuickWorkflowPreset("summary", context.getString(R.string.quick_workflow_summary),
            context.getString(R.string.quick_workflow_summary_prompt), true),
        QuickWorkflowPreset("translate", context.getString(R.string.quick_workflow_translate),
            context.getString(R.string.quick_workflow_translate_prompt), true),
        QuickWorkflowPreset("ask", context.getString(R.string.quick_widget_ask), "", false),
    )

    fun read(): List<QuickWorkflowPreset> = synchronized(lock) {
        val raw = preferences.getString(KEY, null) ?: return@synchronized defaults()
        runCatching {
            require(raw.length <= MAX_STORED_LENGTH)
            val array = JSONArray(raw)
            require(array.length() <= MAX_ITEMS)
            List(array.length()) { index ->
                val item = array.getJSONObject(index)
                QuickWorkflowPreset(item.getString("id"), item.getString("title"),
                    item.getString("prompt"), item.getBoolean("attachScreenshot"))
            }.also(::validate)
        }.getOrElse { defaults() }
    }

    fun add(title: String, prompt: String, attachScreenshot: Boolean) = update { items ->
        items + QuickWorkflowPreset(UUID.randomUUID().toString(), title, prompt, attachScreenshot)
    }

    fun edit(item: QuickWorkflowPreset) = update { items ->
        require(items.any { it.id == item.id })
        items.map { if (it.id == item.id) item else it }
    }

    fun remove(id: String) = update { items ->
        require(items.any { it.id == id })
        items.filterNot { it.id == id }
    }

    fun pin(id: String) = update { items ->
        val item = items.first { it.id == id }
        listOf(item) + items.filterNot { it.id == id }
    }

    // Only titles explicitly selected for the desktop may appear on a larger widget.
    fun widgetActions(): Pair<QuickWorkflowPreset?, QuickWorkflowPreset?> = synchronized(lock) {
        val items = read()
        val id = preferences.getString(WIDGET_EXTRA, null)
        items.firstOrNull() to items.drop(1).firstOrNull { it.id == id }
    }

    fun widgetExtra(): QuickWorkflowPreset? = widgetActions().second

    fun setWidgetExtra(id: String?): List<QuickWorkflowPreset> = synchronized(lock) {
        val items = read()
        require(id == null || items.drop(1).any { it.id == id })
        check(preferences.edit().putString(WIDGET_EXTRA, id).commit())
        refreshWidgets()
        items
    }

    private fun update(transform: (List<QuickWorkflowPreset>) -> List<QuickWorkflowPreset>): List<QuickWorkflowPreset> =
        synchronized(lock) {
            val items = transform(read())
            validate(items)
            val array = JSONArray()
            items.forEach { item ->
                array.put(JSONObject().put("id", item.id).put("title", item.title)
                    .put("prompt", item.prompt).put("attachScreenshot", item.attachScreenshot))
            }
            val editor = preferences.edit().putString(KEY, array.toString())
            val extra = preferences.getString(WIDGET_EXTRA, null)
            if (extra != null && items.drop(1).none { it.id == extra }) editor.remove(WIDGET_EXTRA)
            check(editor.commit())
            refreshWidgets()
            items
        }

    private fun refreshWidgets() {
        val component = ComponentName(context, ThetaQuickWidgetProvider::class.java)
        val ids = AppWidgetManager.getInstance(context).getAppWidgetIds(component)
        context.sendBroadcast(Intent(AppWidgetManager.ACTION_APPWIDGET_UPDATE).setComponent(component)
            .putExtra(AppWidgetManager.EXTRA_APPWIDGET_IDS, ids))
    }

    companion object {
        const val MAX_ITEMS = 8
        const val MAX_TITLE = 48
        const val MAX_PROMPT = 4000
        internal const val FILE = "quick_workflow_presets"
        internal const val KEY = "items"
        private const val WIDGET_EXTRA = "widget_extra_id"
        private const val MAX_STORED_LENGTH = MAX_ITEMS * (MAX_TITLE + MAX_PROMPT + 256) * 6
        private val lock = Any()

        fun validate(items: List<QuickWorkflowPreset>) {
            require(items.size <= MAX_ITEMS)
            require(items.map { it.id }.distinct().size == items.size)
            items.forEach {
                require(it.id.isNotBlank() && it.id.length <= 64)
                require(it.title.isNotBlank() && it.title.length <= MAX_TITLE)
                require(it.prompt.length <= MAX_PROMPT)
            }
        }
    }
}
