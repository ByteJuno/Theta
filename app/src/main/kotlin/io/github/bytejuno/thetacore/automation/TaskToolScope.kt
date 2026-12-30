package io.github.bytejuno.thetacore.automation

import io.github.bytejuno.thetacore.R
import io.github.bytejuno.thetacore.agent.ledger.FrozenDefinition
import io.github.bytejuno.thetacore.agent.ledger.Source
import io.github.bytejuno.thetacore.subagent.BUILTIN_SUBAGENT_KEY

/** Stable names in the task book. Classify registered identities, never a model alias or display name. */
internal enum class TaskToolGroup(val title: Int, val detail: Int, vararg val tools: String) {
    WEB(R.string.task_tools_web, R.string.task_tools_web_desc, "web_search", "web_fetch"),
    BROWSER(R.string.task_tools_browser, R.string.task_tools_browser_desc,
        "browser_open", "browser_snapshot", "browser_act", "browser_eval_js"),
    FILE_READ(R.string.task_tools_read, R.string.task_tools_read_desc,
        "fs_list", "fs_glob", "fs_grep", "fs_read", "blob_read"),
    FILE_WRITE(R.string.task_tools_write, R.string.task_tools_write_desc, "fs_write", "fs_edit"),
    MEMORY_READ(R.string.task_tools_recall, R.string.task_tools_recall_desc,
        "memory_search", "conversation_search", "conversation_read"),
    MEMORY_WRITE(R.string.task_tools_remember, R.string.task_tools_remember_desc,
        "memory_save", "memory_delete", "memory_update", "memory_block_update", "learning_propose"),
    IMAGE(R.string.task_tools_image, R.string.task_tools_image_desc, "generate_image"),
    SKILLS(R.string.task_tools_skills, R.string.task_tools_skills_desc, "skill_read"),
    DELEGATE(R.string.task_tools_delegate, R.string.task_tools_delegate_desc, BUILTIN_SUBAGENT_KEY.removePrefix("host/")),
    MCP(R.string.task_tools_mcp, R.string.task_tools_mcp_desc),
    DEVICE_READ(R.string.task_tools_device_read, R.string.task_tools_device_read_desc,
        "app_list", "app_search", "app_info", "clipboard_read", "notifications_recent", "screen_info", "device_status", "calendar_query"),
    DEVICE_ACTION(R.string.task_tools_device_action, R.string.task_tools_device_action_desc,
        "calendar_apply", "app_launch", "present_to_user", "clipboard_write", "device_open_url", "device_flashlight", "device_alarm", "device_volume"),
    SCREEN_READ(R.string.task_tools_screen_read, R.string.task_tools_screen_read_desc,
        "screen_observe", "screen_capture", "screen_ui_tree", "screen_wait", "screen_zoom"),
    SCREEN_INPUT(R.string.task_tools_input, R.string.task_tools_input_desc,
        "screen_tap", "screen_tap_element", "screen_long_press", "screen_long_press_element",
        "screen_swipe", "screen_scroll", "screen_input_text", "screen_key", "screen_actions"),
    TERMINAL(R.string.task_tools_terminal, R.string.task_tools_terminal_desc,
        "terminal_exec", "terminal_bg_manage", "script_list", "script_write", "script_delete"),
    ROOT(R.string.task_tools_root, R.string.task_tools_root_desc, "root_shell"),
    CLOCK(R.string.task_tools_clock, R.string.task_tools_clock_desc, "clock");

    companion object {
        private val byKey = entries.flatMap { group -> group.tools.map { "host/" + it to group } }.toMap()
        fun forTool(definition: FrozenDefinition): TaskToolGroup? = when (definition.source) {
            Source.MCP -> MCP
            Source.FIRST_PARTY -> byKey[definition.builtinToolKey]
            Source.THIRD_PARTY -> null
        }
    }
}

/** An absent selection inherits the usual catalog. An explicit empty selection offers no general tools. */
internal data class TaskToolScope(val groups: Set<TaskToolGroup>? = null) {
    val includeMemory get() = groups == null || TaskToolGroup.MEMORY_READ in groups
    fun allows(definition: FrozenDefinition): Boolean = when (definition.builtinToolKey) {
        in io.github.bytejuno.thetacore.memory.interactiveMemoryKeys,
        SCHEDULED_TASKS_KEY,
        io.github.bytejuno.thetacore.chat.SESSION_WAKEUP_TOOL_KEY,
        io.github.bytejuno.thetacore.chat.SESSION_WATCH_TOOL_KEY,
        -> false // Never expose task/wakeup/watch creation inside unattended runs.
        // A batch can read a window and launch an app as well as inject input.
        "host/screen_actions" -> groups == null || groups.containsAll(
            setOf(TaskToolGroup.SCREEN_INPUT, TaskToolGroup.SCREEN_READ, TaskToolGroup.DEVICE_ACTION),
        )
        TASK_REPORT_KEY, TASK_PROGRESS_KEY -> true // Also gated by this occurrence's scheduledTools.
        else -> groups == null || TaskToolGroup.forTool(definition) in groups
    }
    fun encoded() = groups?.map { it.name }?.sorted()

    companion object {
        val WEB_ONLY = TaskToolScope(setOf(TaskToolGroup.WEB))
        val NO_TOOLS = TaskToolScope(emptySet())
        fun decode(names: List<String>?) = TaskToolScope(names?.mapNotNull { name ->
            TaskToolGroup.entries.firstOrNull { it.name == name }
        }?.toSet())
    }
}
