package io.github.bytejuno.thetacore.automation

import io.github.bytejuno.thetacore.provider.ModelRef
import io.github.bytejuno.thetacore.sdk.*
import kotlinx.serialization.json.*
import java.time.Instant
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId
import java.util.Locale

internal const val SCHEDULED_TASKS_KEY = "host/scheduled_tasks"

private val GUI_TASK_GROUPS = setOf(
    TaskToolGroup.DEVICE_READ,
    TaskToolGroup.DEVICE_ACTION,
    TaskToolGroup.SCREEN_READ,
    TaskToolGroup.SCREEN_INPUT,
    TaskToolGroup.CLOCK,
    TaskToolGroup.MEMORY_READ,
)

private val DEFAULT_TASK_GROUPS = setOf(
    TaskToolGroup.WEB,
    TaskToolGroup.BROWSER,
    TaskToolGroup.MEMORY_READ,
    TaskToolGroup.CLOCK,
)

/**
 * Interactive host tool for listing, creating, updating, deleting, and trial-running scheduled tasks.
 * Always unavailable during unattended scheduled runs to prevent recursive task creation.
 */
internal class ScheduledTaskManageTool(
    private val tasks: ScheduledTasks,
    private val defaultModel: suspend () -> ModelRef?,
    private val defaultZone: () -> ZoneId = { ZoneId.systemDefault() },
    private val now: () -> Long = System::currentTimeMillis,
    private val validateGroup: suspend (String) -> Boolean = { true },
    private val onTaskSaved: suspend (ScheduledTask) -> Unit = {},
) : Tool {
    override val id = "scheduled_tasks"
    override val spec = ToolSpec(
        name = id,
        description = "Manage scheduled and event-driven automation tasks in Theta. Supports action='list', 'create', 'update', 'delete', and 'run_now'. Time triggers use trigger_kind in ['once','daily','weekdays','weekly','interval','cron']; event triggers use trigger_kind in ['charging','battery','network','bluetooth','notification','foreground_app','shared_content']. Use this tool instead of trying to operate Theta's own UI or editing files directly. Unavailable inside unattended scheduled runs.",
        inputSchema = buildJsonObject {
            put("type", "object")
            put("additionalProperties", false)
            putJsonObject("properties") {
                putJsonObject("action") {
                    put("type", "string")
                    putJsonArray("enum") { listOf("list", "create", "update", "delete", "run_now").forEach { add(it) } }
                }
                putJsonObject("task_id") { put("type", "string"); put("maxLength", 128) }
                putJsonObject("name") { put("type", "string"); put("minLength", 1); put("maxLength", 120) }
                putJsonObject("prompt") { put("type", "string"); put("minLength", 1); put("maxLength", 32_000) }
                putJsonObject("trigger_kind") {
                    put("type", "string")
                    putJsonArray("enum") {
                        listOf("once", "daily", "weekdays", "weekly", "interval", "cron",
                            "charging", "battery", "network", "bluetooth", "notification", "foreground_app", "shared_content").forEach { add(it) }
                    }
                }
                putJsonObject("trigger_edge") {
                    put("type", "string")
                    putJsonArray("enum") { listOf("connected", "disconnected", "at_or_below", "at_or_above").forEach { add(it) } }
                }
                putJsonObject("battery_percent") { put("type", "integer"); put("minimum", 1); put("maximum", 100) }
                putJsonObject("network_transport") {
                    put("type", "string")
                    putJsonArray("enum") { listOf("any", "wifi", "cellular").forEach { add(it) } }
                }
                putJsonObject("package_filter") { put("type", "string"); put("maxLength", 512) }
                putJsonObject("text_contains") { put("type", "string"); put("maxLength", 200) }
                putJsonObject("cooldown_minutes") { put("type", "integer"); put("minimum", 0); put("maximum", MAX_TRIGGER_COOLDOWN_MINUTES) }
                putJsonObject("max_triggers") { put("type", "integer"); put("minimum", 1); put("maximum", MAX_EVENT_TRIGGERS_CAP) }
                putJsonObject("hour") { put("type", "integer"); put("minimum", 0); put("maximum", 23) }
                putJsonObject("minute") { put("type", "integer"); put("minimum", 0); put("maximum", 59) }
                putJsonObject("date") { put("type", "string"); put("maxLength", 16) }
                putJsonObject("delay_minutes") { put("type", "integer"); put("minimum", 1); put("maximum", 43_200) }
                putJsonObject("days_of_week") {
                    put("type", "array")
                    putJsonObject("items") { put("type", "integer"); put("minimum", 1); put("maximum", 7) }
                }
                putJsonObject("interval_minutes") {
                    put("type", "integer")
                    put("minimum", MIN_INTERVAL_MINUTES)
                    put("maximum", MAX_INTERVAL_MINUTES)
                }
                putJsonObject("cron") { put("type", "string"); put("maxLength", MAX_CRON_LENGTH) }
                putJsonObject("zone") { put("type", "string"); put("maxLength", 64) }
                putJsonObject("delivery") {
                    put("type", "string")
                    putJsonArray("enum") { listOf("always", "changed", "important", "review", "silent").forEach { add(it) } }
                }
                putJsonObject("enabled") { put("type", "boolean") }
                putJsonObject("exact_wakeup") { put("type", "boolean") }
                putJsonObject("allow_gui") { put("type", "boolean") }
                putJsonObject("tool_groups") {
                    put("type", "array")
                    putJsonObject("items") {
                        put("type", "string")
                        putJsonArray("enum") { TaskToolGroup.entries.forEach { add(it.name) } }
                    }
                }
                putJsonObject("group_id") { put("type", "string"); put("maxLength", 64) }
                putJsonObject("show_in_sidebar") { put("type", "boolean") }
                putJsonObject("reuse_session") { put("type", "boolean") }
                putJsonObject("retention_limit") { put("type", "integer"); put("minimum", 0); put("maximum", MAX_TASK_RETENTION) }
                putJsonObject("skip_unchanged_archive") { put("type", "boolean") }
            }
            putJsonArray("required") { add("action") }
        },
        risk = ToolRisk.WRITE,
        idempotent = false,
        parallelSafe = false,
        exclusiveResource = "scheduled-tasks",
        timeoutMs = 30_000,
    )

    override suspend fun call(args: JsonObject, env: ToolEnv): ToolResult {
        if (env.unattended) {
            return errorResult("UNATTENDED_FORBIDDEN", "Scheduled task management is unavailable during unattended scheduled runs.")
        }
        val action = args["action"]?.jsonPrimitive?.contentOrNull?.trim()?.lowercase(Locale.ROOT)
            ?: return errorResult("INVALID_ACTION", "Missing action.")
        tasks.initialize()
        return try {
            when (action) {
                "list" -> listTasks()
                "create" -> createTask(args)
                "update" -> updateTask(args)
                "delete" -> deleteTask(args)
                "run_now" -> runNow(args)
                else -> errorResult("INVALID_ACTION", "Unsupported action '$action'.")
            }
        } catch (error: IllegalArgumentException) {
            errorResult("INVALID_ARGUMENT", error.message ?: "Invalid scheduled task arguments.")
        } catch (error: IllegalStateException) {
            errorResult("TASK_CONFLICT", error.message ?: "Task cannot be modified in its current state.")
        }
    }

    private suspend fun listTasks(): ToolResult {
        val list = tasks.store.read().tasks
        val structured = buildJsonObject {
            put("count", list.size)
            putJsonArray("tasks") { list.forEach { add(it.toSummaryJson()) } }
        }
        val text = if (list.isEmpty()) "No scheduled tasks configured."
        else "Found ${list.size} scheduled task(s)."
        return ToolResult(text = text, structured = structured, effect = ToolEffect.NONE)
    }

    private suspend fun createTask(args: JsonObject): ToolResult {
        val name = args.string("name")?.trim()?.takeIf { it.isNotEmpty() }
            ?: return errorResult("INVALID_ARGUMENT", "name is required for create.")
        val prompt = args.string("prompt")?.trim()?.takeIf { it.isNotEmpty() }
            ?: return errorResult("INVALID_ARGUMENT", "prompt is required for create.")
        val model = defaultModel()
            ?: return errorResult("NO_MODEL", "No chat model is configured yet.")
        val rawTriggerKind = args.string("trigger_kind")?.trim()?.lowercase(Locale.ROOT)
        val eventTrigger = parseEventTrigger(args, existing = null, rawKind = rawTriggerKind)
        val schedule = if (eventTrigger != null) defaultEventSchedule(args, existing = null)
        else buildSchedule(args, existing = null)
        val delivery = parseDelivery(args.string("delivery")) ?: TaskDelivery.ALWAYS
        val enabled = args.bool("enabled") ?: true
        val toolScope = parseToolScope(args, existing = null)
        val groupId = args.string("group_id")?.trim()?.takeIf { it.isNotEmpty() }
        if (groupId != null && !validateGroup(groupId)) {
            return errorResult("INVALID_GROUP", "Session group '$groupId' does not exist.")
        }
        val showInSidebar = args.bool("show_in_sidebar") ?: true
        val reuseSession = args.bool("reuse_session") ?: false
        val retentionLimit = args.int("retention_limit") ?: DEFAULT_TASK_RETENTION
        val skipUnchanged = args.bool("skip_unchanged_archive") ?: true
        val task = ScheduledTask(
            name = name,
            prompt = prompt,
            schedule = schedule,
            model = model,
            followDefault = true,
            enabled = enabled,
            delivery = delivery,
            toolScope = toolScope,
            channel = showInSidebar,
            groupId = groupId,
            reuseSession = reuseSession,
            retentionLimit = retentionLimit,
            skipUnchangedArchive = skipUnchanged,
            trigger = eventTrigger,
        )
        tasks.save(task)
        val saved = tasks.store.read().tasks.firstOrNull { it.id == task.id } ?: task
        runCatching { onTaskSaved(saved) }
        return ToolResult(
            text = "Created scheduled task '${saved.name}' (${saved.id}).",
            structured = buildJsonObject {
                put("task", saved.toSummaryJson())
            },
            effect = ToolEffect.APPLIED,
        )
    }

    private suspend fun updateTask(args: JsonObject): ToolResult {
        val taskId = args.string("task_id")?.trim()?.takeIf { it.isNotEmpty() }
            ?: return errorResult("INVALID_ARGUMENT", "task_id is required for update.")
        val existing = tasks.store.read().tasks.firstOrNull { it.id == taskId }
            ?: return errorResult("TASK_NOT_FOUND", "No scheduled task with id '$taskId'.")
        val enabledArg = args.bool("enabled")
        val definitionKeys = args.keys - setOf("action", "task_id", "enabled")
        if (definitionKeys.isEmpty() && enabledArg != null) {
            val changed = tasks.enable(existing, enabledArg)
            if (!changed) return errorResult("TASK_CONFLICT", "Task state changed concurrently; retry after listing.")
            val saved = tasks.store.read().tasks.firstOrNull { it.id == taskId } ?: existing
            return ToolResult(
                text = "Updated scheduled task '${saved.name}' enabled=${saved.enabled}.",
                structured = buildJsonObject { put("task", saved.toSummaryJson()) },
                effect = ToolEffect.APPLIED,
            )
        }
        check(existing.activeToken == null) { "Task is currently running; stop it before editing." }
        val scheduleKeys = setOf("trigger_kind", "hour", "minute", "date", "delay_minutes", "days_of_week", "interval_minutes", "cron", "zone", "exact_wakeup")
        val eventKeys = setOf("trigger_edge", "battery_percent", "network_transport", "package_filter", "text_contains", "cooldown_minutes", "max_triggers")
        val rawTriggerKind = args.string("trigger_kind")?.trim()?.lowercase(Locale.ROOT)
        val switchToTime = rawTriggerKind in setOf("once", "daily", "weekdays", "weekly", "interval", "cron")
        val nextEventTrigger = when {
            switchToTime -> null
            rawTriggerKind != null -> parseEventTrigger(args, existing.trigger, rawTriggerKind)
            existing.trigger != null && args.keys.any { it in eventKeys } -> parseEventTrigger(args, existing.trigger, null)
            else -> existing.trigger
        }
        val nextSchedule = when {
            nextEventTrigger != null -> if ("zone" in args) defaultEventSchedule(args, existing.schedule) else existing.schedule
            args.keys.any { it in scheduleKeys } -> buildSchedule(args, existing.schedule)
            else -> existing.schedule
        }
        val nextDelivery = args.string("delivery")?.let { parseDelivery(it) ?: error("Invalid delivery '$it'.") } ?: existing.delivery
        val nextScope = if ("tool_groups" in args || "allow_gui" in args) parseToolScope(args, existing.toolScope) else existing.toolScope
        val nextGroupId = if ("group_id" in args) {
            val rawGroup = args.string("group_id")?.trim()?.takeIf { it.isNotEmpty() }
            if (rawGroup != null && !validateGroup(rawGroup)) {
                return errorResult("INVALID_GROUP", "Session group '$rawGroup' does not exist.")
            }
            rawGroup
        } else existing.groupId
        val nextChannel = args.bool("show_in_sidebar") ?: existing.channel
        val nextReuse = args.bool("reuse_session") ?: existing.reuseSession
        val nextRetention = args.int("retention_limit") ?: existing.retentionLimit
        val nextSkipUnchanged = args.bool("skip_unchanged_archive") ?: existing.skipUnchangedArchive
        val updated = existing.copy(
            name = args.string("name")?.trim()?.takeIf { it.isNotEmpty() } ?: existing.name,
            prompt = args.string("prompt")?.trim()?.takeIf { it.isNotEmpty() } ?: existing.prompt,
            schedule = nextSchedule,
            delivery = nextDelivery,
            toolScope = nextScope,
            enabled = enabledArg ?: existing.enabled,
            channel = nextChannel,
            groupId = nextGroupId,
            reuseSession = nextReuse,
            retentionLimit = nextRetention,
            skipUnchangedArchive = nextSkipUnchanged,
            trigger = nextEventTrigger,
        )
        tasks.save(updated)
        val saved = tasks.store.read().tasks.firstOrNull { it.id == taskId } ?: updated
        runCatching { onTaskSaved(saved) }
        return ToolResult(
            text = "Updated scheduled task '${saved.name}' (${saved.id}).",
            structured = buildJsonObject { put("task", saved.toSummaryJson()) },
            effect = ToolEffect.APPLIED,
        )
    }

    private suspend fun deleteTask(args: JsonObject): ToolResult {
        val taskId = args.string("task_id")?.trim()?.takeIf { it.isNotEmpty() }
            ?: return errorResult("INVALID_ARGUMENT", "task_id is required for delete.")
        val existing = tasks.store.read().tasks.firstOrNull { it.id == taskId }
            ?: return errorResult("TASK_NOT_FOUND", "No scheduled task with id '$taskId'.")
        tasks.delete(taskId)
        return ToolResult(
            text = "Deleted scheduled task '${existing.name}' ($taskId).",
            structured = buildJsonObject { put("deletedId", taskId) },
            effect = ToolEffect.APPLIED,
        )
    }

    private suspend fun runNow(args: JsonObject): ToolResult {
        val taskId = args.string("task_id")?.trim()?.takeIf { it.isNotEmpty() }
            ?: return errorResult("INVALID_ARGUMENT", "task_id is required for run_now.")
        val existing = tasks.store.read().tasks.firstOrNull { it.id == taskId }
            ?: return errorResult("TASK_NOT_FOUND", "No scheduled task with id '$taskId'.")
        tasks.trial(taskId)
        return ToolResult(
            text = "Queued immediate trial run for '${existing.name}' ($taskId).",
            structured = buildJsonObject { put("taskId", taskId); put("queued", true) },
            effect = ToolEffect.APPLIED,
        )
    }

    private fun defaultEventSchedule(args: JsonObject, existing: TaskSchedule?): TaskSchedule {
        val zoneId = args.string("zone")?.trim()?.takeIf { it.isNotEmpty() }?.let(ZoneId::of)
            ?: existing?.zone?.let(ZoneId::of)
            ?: defaultZone()
        return TaskSchedule(
            kind = ScheduleKind.DAILY,
            zone = zoneId.id,
            time = existing?.time ?: DEFAULT_EVENT_PLACEHOLDER_TIME,
            quiet = existing?.quiet,
        )
    }

    private fun parseEventTrigger(args: JsonObject, existing: TaskEventTrigger?, rawKind: String?): TaskEventTrigger? {
        val kind = when (rawKind) {
            "charging" -> EventTriggerKind.CHARGING
            "battery" -> EventTriggerKind.BATTERY_LEVEL
            "network" -> EventTriggerKind.NETWORK
            "bluetooth" -> EventTriggerKind.BLUETOOTH
            "notification" -> EventTriggerKind.NOTIFICATION
            "foreground_app" -> EventTriggerKind.FOREGROUND_APP
            "shared_content" -> EventTriggerKind.SHARED_CONTENT
            null -> existing?.kind ?: return null
            else -> return null
        }
        val sameKind = existing?.takeIf { it.kind == kind }
        val edge = args.string("trigger_edge")?.trim()?.lowercase(Locale.ROOT)?.let { raw ->
            when (raw) {
                "connected" -> TriggerEdge.CONNECTED
                "disconnected" -> TriggerEdge.DISCONNECTED
                "at_or_below" -> TriggerEdge.AT_OR_BELOW
                "at_or_above" -> TriggerEdge.AT_OR_ABOVE
                else -> throw IllegalArgumentException("Unsupported trigger_edge '$raw'.")
            }
        } ?: sameKind?.edge?.takeIf { it in kind.allowedEdges() } ?: kind.defaultEdge()
        val battery = args.int("battery_percent") ?: sameKind?.batteryPercent ?: DEFAULT_BATTERY_PERCENT
        val transport = args.string("network_transport")?.trim()?.lowercase(Locale.ROOT)?.let { raw ->
            when (raw) {
                "any" -> NetworkTransportFilter.ANY
                "wifi" -> NetworkTransportFilter.WIFI
                "cellular" -> NetworkTransportFilter.CELLULAR
                else -> throw IllegalArgumentException("Unsupported network_transport '$raw'.")
            }
        } ?: sameKind?.networkTransport ?: NetworkTransportFilter.WIFI
        val pkg = args.string("package_filter")?.trim() ?: sameKind?.packageFilter.orEmpty()
        val text = args.string("text_contains")?.trim() ?: sameKind?.textContains.orEmpty()
        val cooldown = args.int("cooldown_minutes") ?: existing?.cooldownMinutes ?: DEFAULT_TRIGGER_COOLDOWN_MINUTES
        val maxTriggers = if ("max_triggers" in args) args.int("max_triggers") else existing?.maxTriggers
        val trigger = TaskEventTrigger(kind, edge, battery, transport, pkg, text, cooldown, maxTriggers)
        require(trigger.isConfigurationComplete()) { "foreground_app trigger requires package_filter." }
        return trigger
    }

    private fun buildSchedule(args: JsonObject, existing: TaskSchedule?): TaskSchedule {
        val zoneId = args.string("zone")?.trim()?.takeIf { it.isNotEmpty() }?.let(ZoneId::of)
            ?: existing?.zone?.let(ZoneId::of)
            ?: defaultZone()
        val rawKind = args.string("trigger_kind")?.trim()?.lowercase(Locale.ROOT)
            ?: when {
                args["cron"] != null -> "cron"
                args["interval_minutes"] != null -> "interval"
                args["delay_minutes"] != null || args["date"] != null -> "once"
                args["days_of_week"] != null -> "weekly"
                existing != null -> when (existing.kind) {
                    ScheduleKind.WEEKLY -> if (existing.weekdays == setOf(1, 2, 3, 4, 5)) "weekdays" else "weekly"
                    else -> existing.kind.name.lowercase(Locale.ROOT)
                }
                args["hour"] != null -> "daily"
                else -> throw IllegalArgumentException("trigger_kind is required.")
            }
        val existingTime = existing?.time?.let(LocalTime::parse)
        val hour = args.int("hour") ?: existingTime?.hour ?: 9
        val minute = args.int("minute") ?: existingTime?.minute ?: 0
        val exactWakeup = args.bool("exact_wakeup") ?: existing?.exactWakeup ?: false
        val formattedTime = LocalTime.of(hour, minute).toString().let { if (it.length == 5) "$it:00" else it }
        return when (rawKind) {
            "once" -> {
                val delay = args.int("delay_minutes")
                val target = if (delay != null) {
                    Instant.ofEpochMilli(now()).plusSeconds(60L * delay).atZone(zoneId)
                } else {
                    val date = args.string("date")?.trim()?.takeIf { it.isNotEmpty() }?.let(LocalDate::parse)
                        ?: existing?.date?.let(LocalDate::parse)
                        ?: throw IllegalArgumentException("once requires delay_minutes or date.")
                    date.atTime(hour, minute).atZone(zoneId)
                }
                val timeStr = target.toLocalTime().withSecond(0).withNano(0).toString().let { if (it.length == 5) "$it:00" else it }
                TaskSchedule(
                    kind = ScheduleKind.ONCE,
                    zone = zoneId.id,
                    time = timeStr,
                    date = target.toLocalDate().toString(),
                    exactWakeup = exactWakeup,
                )
            }
            "daily" -> TaskSchedule(
                kind = ScheduleKind.DAILY,
                zone = zoneId.id,
                time = formattedTime,
                quiet = existing?.quiet,
                catchUpMinutes = existing?.catchUpMinutes,
                exactWakeup = exactWakeup,
            )
            "weekdays" -> {
                val days = setOf(1, 2, 3, 4, 5)
                TaskSchedule(
                    kind = ScheduleKind.WEEKLY,
                    zone = zoneId.id,
                    time = formattedTime,
                    weekday = 1,
                    weekdays = days,
                    quiet = existing?.quiet,
                    catchUpMinutes = existing?.catchUpMinutes,
                    exactWakeup = exactWakeup,
                )
            }
            "weekly" -> {
                val parsed = (args["days_of_week"] as? JsonArray)
                    ?.mapNotNull { it.jsonPrimitive.intOrNull }
                    ?.toSet()
                    ?.takeIf { it.isNotEmpty() }
                    ?: existing?.weekdays?.takeIf { it.isNotEmpty() }
                    ?: throw IllegalArgumentException("days_of_week is required for weekly.")
                TaskSchedule(
                    kind = ScheduleKind.WEEKLY,
                    zone = zoneId.id,
                    time = formattedTime,
                    weekday = parsed.min(),
                    weekdays = parsed,
                    quiet = existing?.quiet,
                    catchUpMinutes = existing?.catchUpMinutes,
                    exactWakeup = exactWakeup,
                )
            }
            "interval" -> {
                val interval = args.int("interval_minutes") ?: existing?.intervalMinutes
                    ?: throw IllegalArgumentException("interval_minutes is required for interval.")
                TaskSchedule(
                    kind = ScheduleKind.INTERVAL,
                    zone = zoneId.id,
                    time = formattedTime,
                    intervalMinutes = interval,
                    quiet = existing?.quiet,
                    catchUpMinutes = existing?.catchUpMinutes,
                    exactWakeup = exactWakeup,
                )
            }
            "cron" -> {
                val cron = args.string("cron")?.trim()?.takeIf { it.isNotEmpty() } ?: existing?.cron
                    ?: throw IllegalArgumentException("cron is required for cron.")
                TaskSchedule(
                    kind = ScheduleKind.CRON,
                    zone = zoneId.id,
                    time = formattedTime,
                    cron = cron,
                    quiet = existing?.quiet,
                    catchUpMinutes = existing?.catchUpMinutes,
                    exactWakeup = exactWakeup,
                )
            }
            else -> throw IllegalArgumentException("Unsupported trigger_kind '$rawKind'.")
        }
    }

    private fun parseDelivery(raw: String?): TaskDelivery? = when (raw?.trim()?.lowercase(Locale.ROOT)) {
        null, "" -> null
        "always" -> TaskDelivery.ALWAYS
        "changed" -> TaskDelivery.CHANGED
        "important" -> TaskDelivery.IMPORTANT
        "review" -> TaskDelivery.REVIEW
        "silent" -> TaskDelivery.SILENT
        else -> throw IllegalArgumentException("Unsupported delivery '$raw'.")
    }

    private fun parseToolScope(args: JsonObject, existing: TaskToolScope?): TaskToolScope {
        val explicitGroups = (args["tool_groups"] as? JsonArray)
            ?.mapNotNull { it.jsonPrimitive.contentOrNull?.trim()?.uppercase(Locale.ROOT) }
        if (explicitGroups != null) {
            val resolved = explicitGroups.mapNotNull { name ->
                TaskToolGroup.entries.firstOrNull { it.name == name }
            }.toSet()
            return TaskToolScope(resolved)
        }
        val allowGui = args.bool("allow_gui")
        return when {
            allowGui == true -> TaskToolScope(GUI_TASK_GROUPS)
            allowGui == false -> TaskToolScope(DEFAULT_TASK_GROUPS)
            existing != null -> existing
            else -> TaskToolScope(DEFAULT_TASK_GROUPS)
        }
    }

    private fun ScheduledTask.toSummaryJson(): JsonObject = buildJsonObject {
        put("id", id)
        put("name", name)
        put("enabled", enabled)
        put("status", status.name)
        put("delivery", delivery.name)
        put("showInSidebar", channel)
        groupId?.let { put("groupId", it) }
        put("reuseSession", reuseSession)
        put("retentionLimit", retentionLimit)
        put("skipUnchangedArchive", skipUnchangedArchive)
        put("triggerCount", triggerCount)
        trigger?.let { tr ->
            putJsonObject("eventTrigger") {
                put("kind", tr.kind.name)
                put("edge", tr.edge.name)
                if (tr.kind == EventTriggerKind.BATTERY_LEVEL) put("batteryPercent", tr.batteryPercent)
                if (tr.kind == EventTriggerKind.NETWORK) put("networkTransport", tr.networkTransport.name)
                if (tr.packageFilter.isNotEmpty()) put("packageFilter", tr.packageFilter)
                if (tr.textContains.isNotEmpty()) put("textContains", tr.textContains)
                put("cooldownMinutes", tr.cooldownMinutes)
                tr.maxTriggers?.let { put("maxTriggers", it) }
            }
        }
        put("nextAt", nextAt)
        put("lastAt", lastAt)
        put("summary", summary)
        putJsonObject("schedule") {
            put("kind", schedule.kind.name)
            put("zone", schedule.zone)
            put("time", schedule.time)
            schedule.date?.let { put("date", it) }
            if (schedule.kind == ScheduleKind.WEEKLY) {
                putJsonArray("weekdays") { schedule.weekdays.sorted().forEach { add(it) } }
            }
            if (schedule.kind == ScheduleKind.INTERVAL) put("intervalMinutes", schedule.intervalMinutes)
            if (schedule.kind == ScheduleKind.CRON) put("cron", schedule.cron)
            put("exactWakeup", schedule.exactWakeup)
        }
        putJsonArray("toolGroups") {
            (toolScope.groups ?: emptySet()).map { it.name }.sorted().forEach { add(it) }
        }
    }

    private fun JsonObject.string(key: String): String? =
        (this[key] as? JsonPrimitive)?.takeIf { it.isString }?.contentOrNull

    private fun JsonObject.int(key: String): Int? =
        (this[key] as? JsonPrimitive)?.takeUnless { it.isString }?.intOrNull

    private fun JsonObject.bool(key: String): Boolean? =
        (this[key] as? JsonPrimitive)?.takeUnless { it.isString }?.booleanOrNull

    private fun errorResult(code: String, message: String) = ToolResult(
        text = message,
        structured = buildJsonObject { put("code", code) },
        isError = true,
        effect = ToolEffect.NONE,
    )
}
