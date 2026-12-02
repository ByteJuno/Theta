package io.github.bytejuno.thetacore.chat

import android.content.Context
import io.github.bytejuno.thetacore.R
import io.github.bytejuno.thetacore.agent.ledger.InvocationRecord
import io.github.bytejuno.thetacore.agent.ledger.Source

internal fun builtinToolTitle(name: String, record: InvocationRecord?): Int? {
    if (record == null) {
        // Pending calls have no ledger definition yet. Recognize only the ordinary host alias.
        return if (name.startsWith("host_")) builtinTitleForKey("host/" + name.removePrefix("host_")) else null
    }
    val definition = record.input.definition ?: return null
    return if (definition.source == Source.FIRST_PARTY) builtinTitleForKey(definition.toolKey) else null
}

internal fun localizedToolTitle(context: Context, name: String): String {
    val trimmed = name.trim()
    if (trimmed.isEmpty()) return ""
    val resource = builtinToolTitle(trimmed, null) ?: builtinTitleForKey("host/$trimmed")
    return if (resource != null) context.getString(resource) else trimmed.take(80)
}

private fun builtinTitleForKey(key: String): Int? = when (key) {
    "host/screen_capture" -> R.string.chat_builtin_screen_capture
    "host/screen_ui_tree" -> R.string.chat_builtin_screen_ui_tree
    "host/screen_tap" -> R.string.chat_builtin_screen_tap
    "host/screen_long_press" -> R.string.chat_builtin_screen_long_press
    "host/screen_swipe" -> R.string.chat_builtin_screen_swipe
    "host/screen_input_text" -> R.string.chat_builtin_screen_input_text
    "host/screen_key" -> R.string.chat_builtin_screen_key
    "host/app_list" -> R.string.chat_builtin_app_list
    "host/app_launch" -> R.string.chat_builtin_app_launch
    "host/web_search" -> R.string.chat_builtin_web_search
    "host/web_fetch" -> R.string.chat_builtin_web_fetch
    "host/root_shell" -> R.string.chat_builtin_root_shell
    "host/memory_search" -> R.string.chat_builtin_memory_search
    "host/memory_save" -> R.string.chat_builtin_memory_save
    "host/memory_delete" -> R.string.chat_builtin_memory_delete
    "host/clipboard_read" -> R.string.chat_builtin_clipboard_read
    "host/notifications_recent" -> R.string.chat_builtin_notifications_recent
    "host/clipboard_write" -> R.string.chat_builtin_clipboard_write
    "host/device_open_url" -> R.string.chat_builtin_device_open_url
    "host/generate_image" -> R.string.chat_builtin_generate_image
    "host/clock" -> R.string.chat_builtin_clock
    "host/screen_info" -> R.string.chat_builtin_screen_info
    "host/blob_read" -> R.string.chat_builtin_blob_read
    "host/skill_read" -> R.string.chat_builtin_skill_read
    else -> null
}
