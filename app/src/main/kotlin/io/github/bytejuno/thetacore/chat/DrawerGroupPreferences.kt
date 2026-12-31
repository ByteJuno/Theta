package io.github.bytejuno.thetacore.chat

import android.content.Context
import io.github.bytejuno.thetacore.R

internal enum class DrawerShortcutItem(
    val id: String,
    val labelRes: Int,
    val iconRes: Int,
) {
    TASKS("tasks", R.string.drawer_tasks, R.drawable.ic_settings_automation),
    PLUGINS("plugins", R.string.chat_plugins, R.drawable.ic_drawer_plugins),
    MODELS("models", R.string.drawer_models, R.drawable.ic_settings_models),
    CHARACTERS("characters", R.string.character_shortcut, R.drawable.ic_settings_identities),
    PERSONAS("personas", R.string.identity_personas, R.drawable.ic_settings_persona),
    WORKSPACE("workspace", R.string.drawer_workspace, R.drawable.ic_settings_workspace),
    MEMORY("memory", R.string.drawer_memory, R.drawable.ic_settings_memory),
    GALLERY("gallery", R.string.gallery_title, R.drawable.ic_chat_gallery),
}

internal class DrawerGroupPreferences(context: Context) {
    private val prefs = context.getSharedPreferences("chat_drawer", Context.MODE_PRIVATE)

    fun collapsed(): Set<String> = prefs.getStringSet(COLLAPSED, null).orEmpty().toSet()

    fun toggle(id: String): Set<String> {
        val current = collapsed()
        val updated = if (id in current) current - id else current + id
        prefs.edit().putStringSet(COLLAPSED, updated).apply()
        return updated
    }

    fun expandedExternalGroups(): Set<String> = prefs.getStringSet(EXPANDED_EXTERNAL, null).orEmpty().toSet()

    fun toggleExternalGroup(id: String): Set<String> {
        val current = expandedExternalGroups()
        val updated = if (id in current) current - id else current + id
        prefs.edit().putStringSet(EXPANDED_EXTERNAL, updated).apply()
        return updated
    }

    fun enabledShortcuts(): Set<String> =
        if (!prefs.contains(ENABLED_SHORTCUTS)) DEFAULT_SHORTCUT_IDS
        else prefs.getStringSet(ENABLED_SHORTCUTS, emptySet()).orEmpty().toSet()

    fun toggleShortcut(id: String): Set<String> {
        val current = enabledShortcuts()
        val updated = if (id in current) current - id else current + id
        prefs.edit().putStringSet(ENABLED_SHORTCUTS, updated).apply()
        return updated
    }

    fun resetShortcuts(): Set<String> {
        prefs.edit().putStringSet(ENABLED_SHORTCUTS, DEFAULT_SHORTCUT_IDS).apply()
        return DEFAULT_SHORTCUT_IDS
    }

    companion object {
        private const val COLLAPSED = "collapsed_groups"
        private const val EXPANDED_EXTERNAL = "expanded_external_groups"
        private const val ENABLED_SHORTCUTS = "enabled_shortcuts"
        val DEFAULT_SHORTCUT_IDS: Set<String> = setOf(DrawerShortcutItem.TASKS.id, DrawerShortcutItem.PLUGINS.id)
    }
}
