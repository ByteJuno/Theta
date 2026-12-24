package io.github.bytejuno.thetacore.plugin

import android.content.Context
import android.content.SharedPreferences
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.setValue

private const val CAPABILITIES_PREFS = "theta-plugin-capabilities"
private const val KEY_PREFERRED_CHAT_SURFACE = "preferred.chat_surface"
private const val PREFIX_TOOL_DISABLED = "disabled.tool."
private const val PREFIX_HOOK_DISABLED = "disabled.hook."
private const val PREFIX_CMD_DISABLED = "disabled.cmd."
private const val PREFIX_CMD_PREFERRED = "preferred.cmd."

/**
 * Host-owned per-extension fine-grained enable/disable toggles and conflict-resolution preferences.
 * Read on background or Main threads without touching plugin getters; exposes [revision] so Compose
 * screens and host registries react immediately.
 */
internal class PluginCapabilityPreferences(private val prefs: SharedPreferences) {
    constructor(context: Context) : this(
        context.applicationContext.getSharedPreferences(CAPABILITIES_PREFS, Context.MODE_PRIVATE),
    )

    var revision by mutableIntStateOf(0)
        private set

    fun isToolEnabled(pluginId: String, toolId: String): Boolean =
        !prefs.getBoolean("$PREFIX_TOOL_DISABLED$pluginId/$toolId", false)

    fun setToolEnabled(pluginId: String, toolId: String, enabled: Boolean) {
        val key = "$PREFIX_TOOL_DISABLED$pluginId/$toolId"
        val editor = prefs.edit()
        if (enabled) editor.remove(key) else editor.putBoolean(key, true)
        editor.apply()
        revision++
    }

    fun isAgentHookEnabled(pluginId: String, hookId: String): Boolean =
        !prefs.getBoolean("$PREFIX_HOOK_DISABLED$pluginId/$hookId", false)

    fun setAgentHookEnabled(pluginId: String, hookId: String, enabled: Boolean) {
        val key = "$PREFIX_HOOK_DISABLED$pluginId/$hookId"
        val editor = prefs.edit()
        if (enabled) editor.remove(key) else editor.putBoolean(key, true)
        editor.apply()
        revision++
    }

    fun isSlashCommandEnabled(pluginId: String, commandId: String): Boolean =
        !prefs.getBoolean("$PREFIX_CMD_DISABLED$pluginId/$commandId", false)

    fun setSlashCommandEnabled(pluginId: String, commandId: String, enabled: Boolean) {
        val key = "$PREFIX_CMD_DISABLED$pluginId/$commandId"
        val editor = prefs.edit()
        if (enabled) editor.remove(key) else editor.putBoolean(key, true)
        editor.apply()
        revision++
    }

    fun preferredChatSurfaceKey(): String? = prefs.getString(KEY_PREFERRED_CHAT_SURFACE, null)

    fun setPreferredChatSurfaceKey(key: String?) {
        val editor = prefs.edit()
        if (key.isNullOrBlank()) editor.remove(KEY_PREFERRED_CHAT_SURFACE) else editor.putString(KEY_PREFERRED_CHAT_SURFACE, key)
        editor.apply()
        revision++
    }

    fun preferredSlashCommandOwner(name: String): String? =
        prefs.getString("$PREFIX_CMD_PREFERRED${name.lowercase()}", null)

    fun setPreferredSlashCommandOwner(name: String, ownerKey: String?) {
        val key = "$PREFIX_CMD_PREFERRED${name.lowercase()}"
        val editor = prefs.edit()
        if (ownerKey.isNullOrBlank()) editor.remove(key) else editor.putString(key, ownerKey)
        editor.apply()
        revision++
    }

    fun clearPlugin(pluginId: String) {
        val editor = prefs.edit()
        val toolPrefix = "$PREFIX_TOOL_DISABLED$pluginId/"
        val hookPrefix = "$PREFIX_HOOK_DISABLED$pluginId/"
        val cmdPrefix = "$PREFIX_CMD_DISABLED$pluginId/"
        for ((k, v) in prefs.all) {
            when {
                k.startsWith(toolPrefix) || k.startsWith(hookPrefix) || k.startsWith(cmdPrefix) -> editor.remove(k)
                k == KEY_PREFERRED_CHAT_SURFACE && (v as? String)?.startsWith("$pluginId/") == true -> editor.remove(k)
                k.startsWith(PREFIX_CMD_PREFERRED) && (v as? String)?.startsWith("$pluginId/") == true -> editor.remove(k)
            }
        }
        editor.apply()
        revision++
    }
}
