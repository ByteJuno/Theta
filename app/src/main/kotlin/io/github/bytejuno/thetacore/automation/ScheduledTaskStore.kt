package io.github.bytejuno.thetacore.automation

import androidx.datastore.core.*
import androidx.datastore.core.handlers.ReplaceFileCorruptionHandler
import androidx.datastore.core.okio.OkioSerializer
import androidx.datastore.core.okio.OkioStorage
import java.io.*
import kotlinx.coroutines.flow.first
import kotlinx.serialization.json.*
import io.github.bytejuno.thetacore.provider.ModelRef
import io.github.bytejuno.thetacore.provider.QuickModelChoice
import okio.BufferedSink
import okio.BufferedSource
import okio.FileSystem
import okio.Path.Companion.toOkioPath

/** One DataStore per no-backup file. Corruption fails closed to an empty, visibly recovered book. */
internal class ScheduledTaskStore(directory: File) {
    private val file = File(directory, "scheduled-tasks.json").canonicalFile
    private val store = synchronized(stores) {
        stores.getOrPut(file.path) {
            DataStoreFactory.create(storage = OkioStorage(FileSystem.SYSTEM, TaskBookOkioSerializer,
                producePath = { file.toOkioPath() }),
                corruptionHandler = ReplaceFileCorruptionHandler { TaskBook(recovered = true) })
        }
    }
    val data get() = store.data
    suspend fun read() = data.first()
    suspend fun update(change: (TaskBook) -> TaskBook) = store.updateData {
        TaskBookSerializer.fitHistory(change(it))
    }
    suspend fun complete(completed: ScheduledTask): ScheduledTask = store.updateData { book ->
        TaskBookSerializer.fitCompletion(book, completed)
    }.tasks.single { it.id == completed.id }
    companion object { private val stores = mutableMapOf<String, DataStore<TaskBook>>() }
}

private object TaskBookOkioSerializer : OkioSerializer<TaskBook> {
    override val defaultValue = TaskBook()
    override suspend fun readFrom(source: BufferedSource) = TaskBookSerializer.readFrom(source.inputStream())
    override suspend fun writeTo(t: TaskBook, sink: BufferedSink) = TaskBookSerializer.writeTo(t, sink.outputStream())
}

internal object TaskBookSerializer : Serializer<TaskBook> {
    private const val MAX_BYTES = 2_000_000
    override val defaultValue = TaskBook()
    override suspend fun readFrom(input: InputStream): TaskBook {
        val bytes = input.readNBytes(MAX_BYTES + 1)
        try {
            require(bytes.size <= MAX_BYTES)
            val root = Json.parseToJsonElement(bytes.toString(Charsets.UTF_8)).jsonObject
            require(root.getValue("version").jsonPrimitive.int == 1)
            val tasks = root.getValue("tasks").jsonArray.map { element ->
                val o = element.jsonObject
                fun text(key: String) = o.getValue(key).jsonPrimitive.content
                fun optional(key: String) = o[key]?.takeUnless { it == JsonNull }?.jsonPrimitive?.content
                // A malformed optional notebook must not invalidate unrelated schedules. Pause
                // the affected task until the user has checked what could be recovered.
                var review = o.containsKey("notebookNeedsReview")
                val note = try {
                    o["note"]?.jsonPrimitive?.let { require(it.isString && it.content.length <= TASK_NOTE_LIMIT); it.content }.orEmpty()
                } catch (_: IllegalArgumentException) { review = true; "" }
                val notebook = try {
                    val carry = optional("carryResult")?.toBooleanStrict() ?: false
                    val result = o["previousResult"]?.jsonPrimitive?.let { require(it.isString); it.content }.orEmpty()
                    TaskNotebook(note, carry, result, optional("resultTime")?.toLong())
                } catch (_: IllegalArgumentException) { review = true; TaskNotebook(note) }
                val task = ScheduledTask(text("id"), text("revision"), text("name"), text("prompt"),
                    TaskSchedule(ScheduleKind.valueOf(text("kind")), text("zone"), text("time"), optional("date"), text("weekday").toInt(),
                        weekdays = o["weekdays"]?.jsonArray?.map { it.jsonPrimitive.int }?.toSet() ?: setOf(text("weekday").toInt()),
                        intervalMinutes = optional("interval")?.toInt() ?: 60, cron = optional("cron") ?: WEEKDAY_CRON,
                        quiet = optional("quietStart")?.let {
                            QuietHours(java.time.LocalTime.parse(it), java.time.LocalTime.parse(text("quietEnd")))
                        }, catchUpMinutes = optional("catchUp")?.toInt(), exactWakeup = o["exactWakeup"] == JsonPrimitive(true)),
                    ModelRef(text("provider"), text("model")), optional("persona"),
                    o.getValue("enabled").jsonPrimitive.boolean, optional("nextAt")?.toLong(), optional("lastAt")?.toLong(),
                    decodeStatus(o), text("summary"), optional("session"), optional("active"), optional("lastToken"), optional("trial"),
                    runs = (o["runs"] as? JsonArray).orEmpty().take(TASK_RUN_LIMIT).mapNotNull(::decodeRun),
                    delivery = if (o["importantChanges"] == JsonPrimitive(true)) TaskDelivery.IMPORTANT
                        else optional("delivery")?.let(TaskDelivery::valueOf) ?: TaskDelivery.ALWAYS,
                    notebook = notebook, activeDispatch = decodeDispatch(o).takeIf { optional("active") != null },
                    stopRequested = optional("active") != null && o["stopping"] == JsonPrimitive(true),
                    followDefault = o["followDefault"] == JsonPrimitive(true),
                    channel = o["channel"] == JsonPrimitive(true),
                    groupId = optional("groupId")?.takeIf { it.isNotBlank() && it.length <= 64 },
                    reuseSession = o["reuseSession"] == JsonPrimitive(true),
                    persistentSessionId = optional("persistentSessionId")?.takeIf { it.isNotBlank() && it.length <= 512 },
                    retentionLimit = optional("retentionLimit")?.toIntOrNull()
                        ?.takeIf { it == 0 || it in MIN_TASK_RETENTION..MAX_TASK_RETENTION } ?: DEFAULT_TASK_RETENTION,
                    skipUnchangedArchive = o["skipUnchangedArchive"] != JsonPrimitive(false),
                    trigger = decodeEventTrigger(o),
                    triggerCount = optional("triggerCount")?.toIntOrNull()?.coerceAtLeast(0) ?: 0,
                    lastTriggeredAt = optional("lastTriggeredAt")?.toLongOrNull(),
                    pendingEventToken = optional("pendingEventToken"),
                    pendingEventContext = optional("pendingEventContext")?.take(MAX_EVENT_CONTEXT_CHARS),
                    reasoning = when (val effort = o["reasoning"]) {
                        JsonNull -> null
                        else -> (effort as? JsonPrimitive)?.takeIf { it.isString }?.content
                            ?.takeIf { it.matches(Regex("[A-Za-z0-9_-]{1,64}")) } ?: QuickModelChoice.CONFIGURED
                    }, toolScope = decodeScope(o), activeModel = decodeModel(o, (o["activeModel"] as? JsonPrimitive)?.contentOrNull)
                        .takeIf { optional("active") != null })
                // Older backups could retain RUNNING after removing the occurrence token.
                val restored = if (task.activeToken == null || review) task.withoutRunOwner() else task
                if (review) restored.copy(enabled = false, nextAt = null, activeToken = null, pendingTrial = null,
                    pendingEventToken = null, pendingEventContext = null,
                    notebookNeedsReview = true, activeDispatch = null, activeModel = null, stopRequested = false) else restored
            }
            require(tasks.size <= 100 && tasks.distinctBy { it.id }.size == tasks.size)
            return TaskBook(tasks, root["recovered"]?.jsonPrimitive?.boolean ?: false)
        } catch (error: Exception) { throw CorruptionException("Invalid scheduled tasks", error) }
    }
    // Keep the version-one representation readable by clients that only know INTERRUPTED.
    private fun JsonObjectBuilder.putStatus(status: ScheduledStatus) {
        if (status == ScheduledStatus.STOPPED) {
            put("status", ScheduledStatus.INTERRUPTED.name)
            put("stopped", true)
        } else if (status == ScheduledStatus.NO_MODEL) {
            put("status", ScheduledStatus.FAILED.name)
            put("missingModel", true)
        } else put("status", status.name)
    }

    private fun decodeStatus(row: JsonObject): ScheduledStatus {
        val value = ScheduledStatus.valueOf(row.getValue("status").jsonPrimitive.content)
        if (value == ScheduledStatus.FAILED && row["missingModel"] == JsonPrimitive(true)) return ScheduledStatus.NO_MODEL
        return if (value == ScheduledStatus.INTERRUPTED && row["stopped"] == JsonPrimitive(true)) ScheduledStatus.STOPPED else value
    }

    private fun decodeEventTrigger(row: JsonObject): TaskEventTrigger? {
        val obj = row["eventTrigger"] as? JsonObject ?: return null
        return runCatching {
            val kind = EventTriggerKind.valueOf(obj.getValue("kind").jsonPrimitive.content)
            val edge = obj["edge"]?.jsonPrimitive?.contentOrNull?.let(TriggerEdge::valueOf) ?: kind.defaultEdge()
            val battery = obj["batteryPercent"]?.jsonPrimitive?.intOrNull ?: 20
            val transport = obj["networkTransport"]?.jsonPrimitive?.contentOrNull?.let(NetworkTransportFilter::valueOf)
                ?: NetworkTransportFilter.WIFI
            val pkg = obj["packageFilter"]?.jsonPrimitive?.contentOrNull.orEmpty()
            val text = obj["textContains"]?.jsonPrimitive?.contentOrNull.orEmpty()
            val cooldown = obj["cooldownMinutes"]?.jsonPrimitive?.intOrNull ?: DEFAULT_TRIGGER_COOLDOWN_MINUTES
            val max = obj["maxTriggers"]?.jsonPrimitive?.intOrNull
            TaskEventTrigger(kind, edge, battery, transport, pkg, text, cooldown, max)
        }.getOrNull()
    }

    private fun decodeScope(row: JsonObject): TaskToolScope {
        val encoded = row["toolGroups"] ?: return TaskToolScope()
        // Missing is the legacy default. Invalid or unfamiliar entries must not expand access.
        val names = (encoded as? JsonArray).orEmpty().mapNotNull { (it as? JsonPrimitive)?.takeIf { p -> p.isString }?.content }
        return TaskToolScope.decode(names)
    }

    private fun decodeModel(row: JsonObject, model: String?): TaskRunModel? {
        val name = (row["providerName"] as? JsonPrimitive)?.takeIf { it.isString }?.content ?: return null
        if (model == null) return null
        return try { TaskRunModel(name, model, (row["effort"] as? JsonPrimitive)?.contentOrNull) }
        catch (_: IllegalArgumentException) { null }
    }

    private fun JsonObjectBuilder.putModel(requested: TaskRunModel) {
        put("providerName", requested.provider)
        requested.effort?.let { put("effort", it) }
    }

    // Timing is optional. Unknown or damaged diagnostics must never reset a schedule or discard its result.
    private fun decodeDispatch(row: JsonObject): TaskDispatch? {
        val planned = (row["plannedAt"] as? JsonPrimitive)?.longOrNull ?: return null
        val alarm = (row["viaAlarm"] as? JsonPrimitive)?.booleanOrNull ?: return null
        return TaskDispatch(planned, alarm)
    }

    private fun JsonObjectBuilder.putDispatch(dispatch: TaskDispatch?) {
        if (dispatch != null) {
            put("plannedAt", dispatch.plannedAt)
            put("viaAlarm", dispatch.viaAlarm)
        }
    }

    // Optional history must never make the scheduler lose its authoritative task definitions.
    private fun decodeRun(element: JsonElement): TaskRun? = try {
        val row = element.jsonObject
        fun value(key: String) = row[key]?.jsonPrimitive?.contentOrNull
        TaskRun(row.getValue("start").jsonPrimitive.long, value("end")?.toLong(), value("trial")?.toBooleanStrict(),
            decodeStatus(row), value("session"),
            value("model"), value("zone"), value("preview").orEmpty(),
            value("changed")?.toBooleanStrictOrNull()?.let { TaskReport(it, value("report").orEmpty()) },
            decodeDispatch(row).takeIf { row["trial"] == JsonPrimitive(false) }, decodeModel(row, value("model")), decodeScope(row))
    } catch (_: Exception) { null }

    // Trim the oldest rows evenly under the original file limit. Keep the same data in memory and on disk.
    fun fitHistory(book: TaskBook): TaskBook {
        var limit = book.tasks.maxOfOrNull { it.runs.size } ?: 0
        var result = book
        while (limit > 0 && encode(result).size > MAX_BYTES) {
            limit /= 2
            result = book.copy(tasks = book.tasks.map { it.copy(runs = it.runs.take(limit)) })
        }
        return result
    }

    // Never strand a completed claim when an automatic excerpt would exceed the file budget.
    fun fitCompletion(book: TaskBook, completed: ScheduledTask): TaskBook {
        val before = book.tasks.single { it.id == completed.id }
        fun replace(value: ScheduledTask) = fitHistory(book.copy(tasks = book.tasks.map {
            if (it.id == value.id) value else it
        }))
        val full = replace(completed)
        if (encode(full).size <= MAX_BYTES) return full
        val reduced = completed.copy(notebook = before.notebook)
        if (before.notebook != completed.notebook) {
            val withoutProgress = replace(reduced)
            if (encode(withoutProgress).size <= MAX_BYTES) return withoutProgress
        }
        return replace(reduced.copy(summary = ""))
    }

    private fun encode(t: TaskBook): ByteArray {
        require(t.tasks.size <= 100 && t.tasks.distinctBy { it.id }.size == t.tasks.size)
        return buildJsonObject {
            put("version", 1); put("recovered", t.recovered)
            putJsonArray("tasks") { t.tasks.forEach { task -> addJsonObject {
                put("id", task.id); put("revision", task.revision); put("name", task.name); put("prompt", task.prompt)
                put("kind", task.schedule.kind.name); put("zone", task.schedule.zone); put("time", task.schedule.time)
                put("date", task.schedule.date); put("weekday", task.schedule.weekday)
                if (task.schedule.weekdays.size > 1) putJsonArray("weekdays") { task.schedule.weekdays.sorted().forEach { add(it) } }
                if (task.schedule.intervalMinutes != 60) put("interval", task.schedule.intervalMinutes)
                if (task.schedule.cron != WEEKDAY_CRON) put("cron", task.schedule.cron)
                task.schedule.quiet?.let { put("quietStart", it.start.toString()); put("quietEnd", it.end.toString()) }
                task.schedule.catchUpMinutes?.let { put("catchUp", it) }
                if (task.schedule.exactWakeup) put("exactWakeup", true)
                put("provider", task.model.providerId); put("model", task.model.modelId); put("persona", task.personaId)
                if (task.followDefault) put("followDefault", true)
                if (task.channel) put("channel", true)
                task.groupId?.let { put("groupId", it) }
                if (task.reuseSession) put("reuseSession", true)
                task.persistentSessionId?.let { put("persistentSessionId", it) }
                if (task.retentionLimit != DEFAULT_TASK_RETENTION) put("retentionLimit", task.retentionLimit)
                if (!task.skipUnchangedArchive) put("skipUnchangedArchive", false)
                task.trigger?.let { tr ->
                    putJsonObject("eventTrigger") {
                        put("kind", tr.kind.name)
                        put("edge", tr.edge.name)
                        if (tr.kind == EventTriggerKind.BATTERY_LEVEL) put("batteryPercent", tr.batteryPercent)
                        if (tr.kind == EventTriggerKind.NETWORK) put("networkTransport", tr.networkTransport.name)
                        if (tr.packageFilter.isNotEmpty()) put("packageFilter", tr.packageFilter)
                        if (tr.textContains.isNotEmpty()) put("textContains", tr.textContains)
                        if (tr.cooldownMinutes != DEFAULT_TRIGGER_COOLDOWN_MINUTES) put("cooldownMinutes", tr.cooldownMinutes)
                        tr.maxTriggers?.let { put("maxTriggers", it) }
                    }
                }
                if (task.triggerCount > 0) put("triggerCount", task.triggerCount)
                task.lastTriggeredAt?.let { put("lastTriggeredAt", it) }
                task.pendingEventToken?.let { put("pendingEventToken", it) }
                task.pendingEventContext?.let { put("pendingEventContext", it) }
                task.toolScope.encoded()?.let { groups -> putJsonArray("toolGroups") { groups.forEach { add(it) } } }
                if (task.reasoning != QuickModelChoice.CONFIGURED) put("reasoning", task.reasoning)
                task.activeModel?.let { put("activeModel", it.model); putModel(it) }
                put("enabled", task.enabled); put("nextAt", task.nextAt); put("lastAt", task.lastAt)
                putStatus(task.status); put("summary", task.summary); put("session", task.sessionId)
                if (task.stopRequested) put("stopping", true)
                put("active", task.activeToken); put("lastToken", task.lastToken)
                putDispatch(task.activeDispatch)
                put("trial", task.pendingTrial)
                // Older clients can still decode the task using their summary comparison mode.
                if (task.delivery == TaskDelivery.IMPORTANT) {
                    put("delivery", TaskDelivery.CHANGED.name)
                    put("importantChanges", true)
                } else if (task.delivery != TaskDelivery.ALWAYS) put("delivery", task.delivery.name)
                if (task.notebookNeedsReview) put("notebookNeedsReview", true)
                with(task.notebook) {
                    if (note.isNotEmpty()) put("note", note)
                    if (carryResult) put("carryResult", true)
                    if (result.isNotEmpty()) {
                        put("previousResult", result)
                        put("resultTime", updatedAt)
                    }
                }
                if (task.runs.isNotEmpty()) putJsonArray("runs") {
                    task.runs.forEach { run -> addJsonObject {
                        put("start", run.startedAt); put("end", run.finishedAt); put("trial", run.trial)
                        putStatus(run.status); put("session", run.sessionId); put("model", run.modelId)
                        run.requested?.let { putModel(it) }
                        run.toolScope.encoded()?.let { groups -> putJsonArray("toolGroups") { groups.forEach { add(it) } } }
                        put("zone", run.zone); put("preview", run.preview)
                        putDispatch(run.dispatch)
                        run.report?.let { put("changed", it.changed); put("report", it.summary) }
                    } }
                }
            } } }
        }.toString().toByteArray(Charsets.UTF_8)
    }
    override suspend fun writeTo(t: TaskBook, output: OutputStream) {
        val bytes = encode(t)
        require(bytes.size <= MAX_BYTES)
        output.write(bytes)
    }
}
