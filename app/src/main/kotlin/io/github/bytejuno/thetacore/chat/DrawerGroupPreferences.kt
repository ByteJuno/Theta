package io.github.bytejuno.thetacore.chat

import android.content.Context

internal class DrawerGroupPreferences(context: Context) {
    private val prefs = context.getSharedPreferences("chat_drawer", Context.MODE_PRIVATE)

    fun collapsed(): Set<String> = prefs.getStringSet(COLLAPSED, null).orEmpty().toSet()

    fun toggle(id: String): Set<String> {
        val current = collapsed()
        val updated = if (id in current) current - id else current + id
        prefs.edit().putStringSet(COLLAPSED, updated).apply()
        return updated
    }

    private companion object {
        const val COLLAPSED = "collapsed_groups"
    }
}
