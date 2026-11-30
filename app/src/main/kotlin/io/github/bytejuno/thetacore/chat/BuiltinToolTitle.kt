package io.github.bytejuno.thetacore.chat

import io.github.bytejuno.thetacore.R

internal fun builtinToolTitle(name: String): Int? = when (name) {
    "host_screen_capture" -> R.string.chat_builtin_screen_capture
    "host_screen_ui_tree" -> R.string.chat_builtin_screen_ui_tree
    "host_screen_tap" -> R.string.chat_builtin_screen_tap
    "host_screen_swipe" -> R.string.chat_builtin_screen_swipe
    "host_screen_input_text" -> R.string.chat_builtin_screen_input_text
    "host_screen_key" -> R.string.chat_builtin_screen_key
    "host_app_list" -> R.string.chat_builtin_app_list
    "host_app_launch" -> R.string.chat_builtin_app_launch
    "host_web_search" -> R.string.chat_builtin_web_search
    "host_web_fetch" -> R.string.chat_builtin_web_fetch
    "host_root_shell" -> R.string.chat_builtin_root_shell
    "host_memory_search" -> R.string.chat_builtin_memory_search
    "host_memory_save" -> R.string.chat_builtin_memory_save
    "host_memory_delete" -> R.string.chat_builtin_memory_delete
    "host_clipboard_read" -> R.string.chat_builtin_clipboard_read
    "host_clipboard_write" -> R.string.chat_builtin_clipboard_write
    "host_device_open_url" -> R.string.chat_builtin_device_open_url
    "host_generate_image" -> R.string.chat_builtin_generate_image
    "host_clock" -> R.string.chat_builtin_clock
    "host_screen_info" -> R.string.chat_builtin_screen_info
    "host_blob_read" -> R.string.chat_builtin_blob_read
    "host_skill_read" -> R.string.chat_builtin_skill_read
    else -> null
}
