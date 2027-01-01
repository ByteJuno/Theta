package io.github.bytejuno.thetacore.chat

import io.github.bytejuno.thetacore.R
import io.github.bytejuno.thetacore.agent.ledger.Effect
import io.github.bytejuno.thetacore.agent.ledger.InvocationRecord
import io.github.bytejuno.thetacore.agent.ledger.Status
import kotlinx.serialization.json.*

private fun String.previewPrefix(limit: Int): String = take(limit).trimEnd { it.isHighSurrogate() }

// Match the platform's Regex("\\s+") behavior without replacing an entire long command.
private val unicodeSpaces = Regex("\\s").matches("\u00a0")
private fun String.firstPreviewLine(): String? {
    val start = indexOfFirst { !it.isWhitespace() }
    if (start < 0) return null
    val out = StringBuilder(56)
    var end = 0
    for (index in start until length) {
        val c = this[index]
        if (c == '\r' || c == '\n') break
        val space = c == ' ' || c in '\t'..'\r' ||
            (unicodeSpaces && (c == '\u0085' || Character.isSpaceChar(c)))
        if (out.length < 56 && (!space || out.lastOrNull() != ' ')) out.append(if (space) ' ' else c)
        // A whitespace run beyond the limit may still be trailing; look for its next nonblank.
        if (!c.isWhitespace()) end = out.length
        if (end == 56) break
    }
    return out.substring(0, end).trimEnd { it.isHighSurrogate() }.takeIf(String::isNotBlank)
}

/** Prefer the actionable error message over a structured transport envelope. */
internal fun toolFailureSummary(text: String): String? {
    fun message(value: JsonElement): String? = when (value) {
        is JsonObject -> sequenceOf("message", "error", "detail", "reason", "text")
            .mapNotNull { value[it]?.let(::message) }.firstOrNull()
        is JsonPrimitive -> value.contentOrNull?.takeIf { value.isString && it.isNotBlank() }
        else -> null
    }
    val raw = text.trim().removePrefix("[structured JSON]").trim()
    val structured = runCatching { message(Json.parseToJsonElement(raw)) }.getOrNull()
        ?: raw.lineSequence().map(String::trim).filter { it.startsWith("{") }
            .mapNotNull { line -> runCatching { message(Json.parseToJsonElement(line)) }.getOrNull() }
            .firstOrNull()
    val summary = structured
        ?: raw.lineSequence().map(String::trim).mapNotNull { line ->
            listOf("error:", "message:", "reason:", "detail:")
                .firstOrNull { line.startsWith(it, ignoreCase = true) }
                ?.let { line.substringAfter(':').trim().takeIf(String::isNotBlank) }
        }.firstOrNull()
        ?: Regex(""""(?:message|error|detail|reason)"\s*:\s*"((?:[^"\\]|\\.)+)"""")
            .findAll(raw).map { it.groupValues[1].replace("\\\"", "\"").replace("\\\\", "\\") }
            .firstOrNull(String::isNotBlank)
    return (summary ?: raw).lineSequence().map(String::trim)
        .firstOrNull { it.isNotBlank() && it !in setOf("{", "}", "[", "]", "[structured JSON]") }
        ?.previewPrefix(240)
}

/** Map transport diagnostics to localized messages without changing the raw details. */
internal fun toolFailureMessageRes(summary: String): Int? = when {
    summary.contains("FRAME_UNAVAILABLE") || summary.startsWith("Background display is ready") ->
        R.string.chat_no_display_frame
    summary.startsWith("{") || summary.startsWith("[") -> R.string.chat_check_tool_details
    else -> null
}

private val TERMINAL_TOOL_KEYS = setOf("host/terminal_exec", "host/root_shell", "host/terminal_bg_manage")
private val FILE_TOOL_KEYS = setOf(
    "host/fs_read", "host/fs_write", "host/fs_edit", "host/fs_list", "host/fs_glob", "host/fs_grep",
    "host/script_write", "host/script_delete",
)
private val WEB_MEMORY_TOOL_KEYS = setOf(
    "host/web_search", "host/web_fetch", "host/browser_open", "host/browser_act",
    "host/memory_search", "host/memory_save", "host/memory_update", "host/device_open_url",
    CONVERSATION_SEARCH_TOOL_KEY, CONVERSATION_READ_TOOL_KEY,
)
private val TRIVIAL_SUCCESS_LABELS = setOf("ok", "done", "completed", "success", "true", "完成", "执行完成")

internal fun isTerminalToolKey(toolKey: String?): Boolean = toolKey in TERMINAL_TOOL_KEYS

internal fun formatTimelineToolTitle(baseTitle: String, argPreview: String?): String =
    if (argPreview.isNullOrBlank()) baseTitle else "$baseTitle · $argPreview"

internal fun isScreenFrameTool(builtinKey: String?): Boolean = when (builtinKey) {
    "host/screen_observe", "host/screen_capture", "host/screen_zoom" -> true
    else -> false
}

/** Use the same compact row for built-in observations even outside grouped steps. */
internal fun isCompactObservationTool(toolKey: String?): Boolean = isScreenFrameTool(toolKey) ||
    toolKey == io.github.bytejuno.thetacore.utility.DEVICE_STATUS_TOOL_KEY

/** Extract a concise single-line argument preview for known tool keys inside the timeline. */
internal fun toolTimelineArgPreview(toolKey: String?, argsJson: String): String? {
    if (toolKey == io.github.bytejuno.thetacore.personal.PERSONAL_SEARCH_KEY) return null
    val obj = runCatching { Json.parseToJsonElement(argsJson).jsonObject }.getOrNull() ?: return null
    if (toolKey == "host/app_functions" || toolKey == io.github.bytejuno.thetacore.appfunctions.APP_FUNCTION_EXECUTE) {
        return listOf("package", "function_id").mapNotNull { key ->
            (obj[key] as? JsonPrimitive)?.takeIf { it.isString }?.content?.take(80)?.lineSequence()?.firstOrNull()
        }.joinToString(" · ").previewPrefix(80).takeIf(String::isNotBlank)
    }
    if (toolKey == "host/calendar_query" || toolKey == "host/scheduled_tasks" || toolKey == SESSION_WAKEUP_TOOL_KEY || toolKey == SESSION_WATCH_TOOL_KEY ||
        toolKey == io.github.bytejuno.thetacore.utility.DEVICE_SETTINGS_KEY ||
        toolKey == io.github.bytejuno.thetacore.utility.DEVICE_ALARM_TOOL_KEY ||
        toolKey == io.github.bytejuno.thetacore.utility.DEVICE_FLASHLIGHT_TOOL_KEY ||
        toolKey == io.github.bytejuno.thetacore.utility.DEVICE_VOLUME_TOOL_KEY ||
        toolKey == io.github.bytejuno.thetacore.memory.LEARNING_PROPOSE_TOOL_KEY
    ) {
        val action = (obj["action"] as? JsonPrimitive)?.takeIf { it.isString }?.contentOrNull?.trim().orEmpty()
        val name = (obj["name"] ?: obj["label"] ?: obj["tool"] ?: obj["url"] ?: obj["stream"] ?: obj["ringer_mode"])?.let {
            (it as? JsonPrimitive)?.takeIf(JsonPrimitive::isString)?.contentOrNull?.trim()
        }.orEmpty()
        return listOf(action, name).filter { it.isNotEmpty() }.joinToString(" · ") { it.take(56) }
            .previewPrefix(56).takeIf(String::isNotBlank)
    }
    if (toolKey == "host/present_to_user") {
        return (obj["reason"] as? JsonPrimitive)?.takeIf { it.isString }?.contentOrNull
            ?.firstPreviewLine()
    }
    val keys = when (toolKey) {
        io.github.bytejuno.thetacore.automation.TASK_PROGRESS_KEY -> listOf("progress")
        io.github.bytejuno.thetacore.automation.TASK_REPORT_KEY -> listOf("summary")
        io.github.bytejuno.thetacore.agent.execution.CATALOG_SEARCH_TOOL_KEY -> listOf("query", "namespace", "server")
        "host/terminal_exec", "host/root_shell" -> listOf("command", "cmd")
        "host/app_launch" -> listOf("packageName")
        "host/app_search" -> listOf("query")
        io.github.bytejuno.thetacore.utility.APP_INFO_TOOL_KEY -> listOf("package_name", "query")
        "host/screen_input_text" -> listOf("text")
        "host/screen_scroll" -> listOf("direction")
        "host/screen_key" -> listOf("key")
        "host/screen_wait" -> listOf("waitForText", "waitForPackage")
        in FILE_TOOL_KEYS -> listOf("path", "file_path", "dir_path", "pattern", "name")
        in WEB_MEMORY_TOOL_KEYS -> listOf("query", "url", "q", "content")
        else -> listOf("command", "path", "query", "url")
    }
    val raw = keys.firstNotNullOfOrNull { key ->
        (obj[key] as? JsonPrimitive)?.takeIf { it.isString }?.contentOrNull?.takeIf { it.isNotBlank() }
    } ?: return null
    return raw.firstPreviewLine()
}

/** Extract a single compact outcome line for a completed tool call in the timeline. */
internal fun toolTimelineOutcomeLine(record: InvocationRecord?): String? {
    if (record == null || !record.state.terminal) return null
    val text = record.result?.text?.trim().orEmpty()
    if (text.isEmpty() || text == IMAGE_COMPLETE) return null
    if (record.state != Status.SUCCEEDED || record.result?.effect == Effect.UNKNOWN) {
        return toolFailureSummary(text)?.previewPrefix(120)
    }
    // The ledger may append human-readable diagnostics after a single JSON line. Never
    // surface arbitrary envelope fields (paths, ids, payloads) as the success summary.
    val output = if (text.startsWith("{") || text.startsWith("[")) {
        val raw = text.removePrefix("[structured JSON]").trimStart()
        val firstLine = raw.lineSequence().first()
        val obj = runCatching { Json.parseToJsonElement(if (firstLine.endsWith('}')) firstLine else raw) as? JsonObject }.getOrNull()
            ?: return null
        val fields = if (isTerminalToolKey(record.input.definition?.toolKey)) listOf("summary", "message", "stdout")
            else listOf("summary", "message", "detail", "text")
        fields.firstNotNullOfOrNull { key ->
            (obj[key] as? JsonPrimitive)?.takeIf { it.isString && it.content.isNotBlank() }?.content
        } ?: return null
    } else text
    val lastLine = output.lineSequence().map(String::trim)
        .filter { it.isNotBlank() && it != "}" && it != "]" && it != "…" }
        .lastOrNull() ?: return null
    if (lastLine.startsWith("{") || lastLine.startsWith("[") ||
        (lastLine.length <= 90 && lastLine.lowercase() in TRIVIAL_SUCCESS_LABELS)) return null
    return lastLine.previewPrefix(90)
}

internal fun timelineToolIconRes(toolKey: String?): Int = when (toolKey) {
    in TERMINAL_TOOL_KEYS -> R.drawable.ic_theta_terminal
    "host/fs_read", "host/blob_read" -> R.drawable.ic_step_read
    "host/fs_write", "host/fs_edit", "host/script_write" -> R.drawable.ic_step_write
    "host/fs_list" -> R.drawable.ic_settings_workspace
    "host/script_list" -> R.drawable.ic_theta_script
    "host/script_delete" -> R.drawable.ic_chat_delete
    io.github.bytejuno.thetacore.plugin.INSTALLED_SKILLS,
    io.github.bytejuno.thetacore.plugin.SKILL_CATALOG, io.github.bytejuno.thetacore.plugin.SKILL_INSPECT,
    "host/skill_read" -> R.drawable.ic_settings_skills
    "host/web_fetch", "host/browser_open", "host/browser_act",
    "host/browser_eval_js", "host/browser_snapshot", "host/device_open_url",
    -> R.drawable.ic_settings_web
    "host/memory_search", "host/memory_save", "host/memory_delete", "host/memory_update",
    in io.github.bytejuno.thetacore.memory.interactiveMemoryKeys,
    STORY_GET, STORY_WRITE, "host/memory_block_update", CONVERSATION_READ_TOOL_KEY,
    io.github.bytejuno.thetacore.memory.LEARNING_PROPOSE_TOOL_KEY,
    -> R.drawable.ic_settings_memory
    "host/generate_image" -> R.drawable.ic_theta_image_create
    "host/subagent_run" -> R.drawable.ic_theta_agent
    io.github.bytejuno.thetacore.hook.HOOK_STATUS_TOOL_KEY -> R.drawable.ic_theta_hook
    "host/fs_glob", "host/fs_grep", "host/web_search", "host/app_search",
    io.github.bytejuno.thetacore.personal.PERSONAL_SEARCH_KEY,
    io.github.bytejuno.thetacore.agent.execution.CATALOG_SEARCH_TOOL_KEY,
    CONVERSATION_SEARCH_TOOL_KEY,
    -> R.drawable.ic_chat_search
    "host/scheduled_tasks", SESSION_WAKEUP_TOOL_KEY, SESSION_WATCH_TOOL_KEY -> R.drawable.ic_settings_automation
    "host/screen_observe", "host/screen_ui_tree", "host/screen_zoom" -> R.drawable.ic_step_observe
    "host/screen_capture" -> R.drawable.ic_chat_camera
    "host/screen_wait", "host/clock" -> R.drawable.ic_step_clock
    "host/screen_tap", "host/screen_tap_element", "host/screen_long_press",
    "host/screen_long_press_element", "host/screen_actions" -> R.drawable.ic_step_tap
    "host/screen_swipe", "host/screen_scroll" -> R.drawable.ic_step_swipe
    "host/screen_input_text", "host/screen_key" -> R.drawable.ic_step_keyboard
    "host/app_launch" -> R.drawable.ic_settings_open_external
    "host/app_list", "host/app_functions", io.github.bytejuno.thetacore.appfunctions.APP_FUNCTION_EXECUTE,
    -> R.drawable.ic_step_apps
    "host/clipboard_read", "host/clipboard_write" -> R.drawable.ic_chat_copy
    "host/present_to_user", "host/notifications_recent",
    io.github.bytejuno.thetacore.personal.ACTIVITY_SUMMARY_KEY,
    "host/calendar_query", io.github.bytejuno.thetacore.calendar.CALENDAR_APPLY,
    "host/screen_info", io.github.bytejuno.thetacore.utility.DEVICE_STATUS_TOOL_KEY,
    io.github.bytejuno.thetacore.utility.DEVICE_FLASHLIGHT_TOOL_KEY,
    io.github.bytejuno.thetacore.utility.DEVICE_ALARM_TOOL_KEY,
    io.github.bytejuno.thetacore.utility.DEVICE_SETTINGS_KEY,
    io.github.bytejuno.thetacore.utility.NEXT_ALARM_KEY,
    io.github.bytejuno.thetacore.utility.DEVICE_SETTINGS_STATUS_KEY,
    io.github.bytejuno.thetacore.utility.DEVICE_VOLUME_TOOL_KEY,
    io.github.bytejuno.thetacore.utility.APP_INFO_TOOL_KEY,
    -> R.drawable.ic_settings_device
    else -> R.drawable.ic_chat_task
}
