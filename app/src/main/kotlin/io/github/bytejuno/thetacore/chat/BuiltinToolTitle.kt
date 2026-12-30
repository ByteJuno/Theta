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

internal fun localizedToolTitle(context: Context, name: String?, builtinToolKey: String?): String =
    builtinToolKey?.let(::builtinTitleForKey)?.let { context.getString(it) } ?: name.orEmpty().trim().take(80)

internal fun builtinTitleForKey(key: String): Int? = when (key) {
    io.github.bytejuno.thetacore.automation.TASK_PROGRESS_KEY -> R.string.task_notebook_record
    io.github.bytejuno.thetacore.automation.TASK_REPORT_KEY -> R.string.task_notebook_report
    io.github.bytejuno.thetacore.automation.SCHEDULED_TASKS_KEY -> R.string.chat_builtin_scheduled_tasks
    SESSION_WAKEUP_TOOL_KEY -> R.string.chat_builtin_session_schedule
    SESSION_WATCH_TOOL_KEY -> R.string.chat_builtin_session_watch
    "host/screen_observe" -> R.string.chat_builtin_screen_observe
    "host/screen_capture" -> R.string.chat_builtin_screen_capture
    "host/screen_ui_tree" -> R.string.chat_builtin_screen_ui_tree
    "host/screen_zoom" -> R.string.chat_builtin_screen_zoom
    "host/screen_wait" -> R.string.chat_builtin_screen_wait
    "host/screen_tap" -> R.string.chat_builtin_screen_tap
    "host/screen_tap_element" -> R.string.chat_builtin_screen_tap_element
    "host/screen_long_press" -> R.string.chat_builtin_screen_long_press
    "host/screen_long_press_element" -> R.string.chat_builtin_screen_long_press_element
    "host/screen_swipe" -> R.string.chat_builtin_screen_swipe
    "host/screen_scroll" -> R.string.chat_builtin_screen_scroll
    "host/screen_input_text" -> R.string.chat_builtin_screen_input_text
    "host/screen_key" -> R.string.chat_builtin_screen_key
    "host/screen_actions" -> R.string.chat_builtin_screen_actions
    "host/app_list" -> R.string.chat_builtin_app_list
    "host/app_search" -> R.string.chat_builtin_app_search
    "host/app_launch" -> R.string.chat_builtin_app_launch
    "host/present_to_user" -> R.string.chat_builtin_present_to_user
    "host/web_search" -> R.string.chat_builtin_web_search
    "host/web_fetch" -> R.string.chat_builtin_web_fetch
    "host/root_shell" -> R.string.chat_builtin_root_shell
    io.github.bytejuno.thetacore.memory.FOCUS_READ -> R.string.focus_read
    io.github.bytejuno.thetacore.memory.FOCUS_UPDATE -> R.string.focus_update
    io.github.bytejuno.thetacore.memory.RESEARCH_READ -> R.string.research_read
    io.github.bytejuno.thetacore.memory.RESEARCH_WRITE -> R.string.research_write
    io.github.bytejuno.thetacore.memory.MEMORY_FORGET_KEY -> R.string.focus_forget_related
    STORY_GET -> R.string.story_memory_get
    STORY_WRITE -> R.string.story_memory_write
    "host/memory_search" -> R.string.chat_builtin_memory_search
    "host/memory_save" -> R.string.chat_builtin_memory_save
    "host/memory_delete" -> R.string.chat_builtin_memory_delete
    "host/memory_update" -> R.string.chat_builtin_memory_update
    "host/memory_block_update" -> R.string.chat_builtin_memory_block_update
    io.github.bytejuno.thetacore.memory.LEARNING_PROPOSE_TOOL_KEY -> R.string.chat_builtin_learning_propose
    CONVERSATION_SEARCH_TOOL_KEY -> R.string.chat_builtin_conversation_search
    CONVERSATION_READ_TOOL_KEY -> R.string.chat_builtin_conversation_read
    AGENT_PLAN_KEY -> R.string.agent_plan_title
    PLAN_RECALL_KEY -> R.string.plan_recall_title
    "host/clipboard_read" -> R.string.chat_builtin_clipboard_read
    "host/notifications_recent" -> R.string.chat_builtin_notifications_recent
    "host/clipboard_write" -> R.string.chat_builtin_clipboard_write
    "host/device_open_url" -> R.string.chat_builtin_device_open_url
    io.github.bytejuno.thetacore.utility.DEVICE_SETTINGS_STATUS_KEY -> R.string.device_settings_status
    io.github.bytejuno.thetacore.utility.NEXT_ALARM_KEY -> R.string.device_settings_next_alarm
    io.github.bytejuno.thetacore.utility.DEVICE_SETTINGS_KEY -> R.string.device_settings_control
    io.github.bytejuno.thetacore.utility.DEVICE_STATUS_TOOL_KEY -> R.string.chat_builtin_device_status
    io.github.bytejuno.thetacore.utility.DEVICE_FLASHLIGHT_TOOL_KEY -> R.string.chat_builtin_device_flashlight
    io.github.bytejuno.thetacore.utility.DEVICE_ALARM_TOOL_KEY -> R.string.chat_builtin_device_alarm
    io.github.bytejuno.thetacore.utility.DEVICE_VOLUME_TOOL_KEY -> R.string.chat_builtin_device_volume
    io.github.bytejuno.thetacore.utility.APP_INFO_TOOL_KEY -> R.string.chat_builtin_app_info
    "host/generate_image" -> R.string.chat_builtin_generate_image
    "host/app_functions" -> R.string.app_functions_query
    io.github.bytejuno.thetacore.appfunctions.APP_FUNCTION_EXECUTE -> R.string.app_functions_execute
    io.github.bytejuno.thetacore.personal.PERSONAL_SEARCH_KEY -> R.string.personal_title
    io.github.bytejuno.thetacore.personal.ACTIVITY_SUMMARY_KEY -> R.string.activity_title
    "host/calendar_query" -> R.string.calendar_query_title
    io.github.bytejuno.thetacore.calendar.CALENDAR_APPLY -> R.string.calendar_apply_title
    "host/clock" -> R.string.chat_builtin_clock
    "host/screen_info" -> R.string.chat_builtin_screen_info
    "host/blob_read" -> R.string.chat_builtin_blob_read
    io.github.bytejuno.thetacore.agent.execution.CATALOG_SEARCH_TOOL_KEY -> R.string.chat_builtin_tool_search
    io.github.bytejuno.thetacore.agent.execution.CATALOG_CALL_TOOL_KEY -> R.string.chat_builtin_tool_call
    io.github.bytejuno.thetacore.plugin.INSTALLED_SKILLS -> R.string.skill_discovery_installed
    io.github.bytejuno.thetacore.plugin.SKILL_CATALOG -> R.string.skill_discovery_catalog
    io.github.bytejuno.thetacore.plugin.SKILL_INSPECT -> R.string.skill_discovery_inspect
    "host/skill_read" -> R.string.chat_builtin_skill_read
    "host/subagent_run" -> R.string.sdk_v2_subagent_tool_title
    "host/fs_read" -> R.string.chat_builtin_fs_read
    "host/fs_write" -> R.string.chat_builtin_fs_write
    "host/fs_edit" -> R.string.chat_builtin_fs_edit
    "host/fs_list" -> R.string.chat_builtin_fs_list
    "host/fs_glob" -> R.string.chat_builtin_fs_glob
    "host/fs_grep" -> R.string.chat_builtin_fs_grep
    "host/terminal_exec" -> R.string.chat_builtin_terminal_exec
    "host/terminal_bg_manage" -> R.string.chat_builtin_terminal_bg_manage
    "host/browser_open" -> R.string.chat_builtin_browser_open
    "host/browser_act" -> R.string.chat_builtin_browser_act
    "host/browser_eval_js" -> R.string.chat_builtin_browser_eval_js
    "host/browser_snapshot" -> R.string.chat_builtin_browser_snapshot
    "host/script_write" -> R.string.chat_builtin_script_write
    "host/script_list" -> R.string.chat_builtin_script_list
    "host/script_delete" -> R.string.chat_builtin_script_delete
    io.github.bytejuno.thetacore.hook.HOOK_STATUS_TOOL_KEY -> R.string.chat_builtin_hook_status
    else -> null
}
