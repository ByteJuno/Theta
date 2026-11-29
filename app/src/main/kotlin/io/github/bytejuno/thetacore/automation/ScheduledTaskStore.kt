package io.github.bytejuno.thetacore.automation

import androidx.datastore.core.*
import androidx.datastore.core.handlers.ReplaceFileCorruptionHandler
import androidx.datastore.core.okio.OkioSerializer
import androidx.datastore.core.okio.OkioStorage
import java.io.*
import kotlinx.coroutines.flow.first
import kotlinx.serialization.json.*
import io.github.bytejuno.thetacore.provider.ModelRef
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
    suspend fun update(change: (TaskBook) -> TaskBook) = store.updateData(change)
    companion object { private val stores = mutableMapOf<String, DataStore<TaskBook>>() }
}

private object TaskBookOkioSerializer : OkioSerializer<TaskBook> {
    override val defaultValue = TaskBook()
    override suspend fun readFrom(source: BufferedSource) = TaskBookSerializer.readFrom(source.inputStream())
    override suspend fun writeTo(t: TaskBook, sink: BufferedSink) = TaskBookSerializer.writeTo(t, sink.outputStream())
}

internal object TaskBookSerializer : Serializer<TaskBook> {
    override val defaultValue = TaskBook()
    override suspend fun readFrom(input: InputStream): TaskBook {
        val bytes = input.readNBytes(2_000_001)
        try {
            require(bytes.size <= 2_000_000)
            val root = Json.parseToJsonElement(bytes.toString(Charsets.UTF_8)).jsonObject
            require(root.getValue("version").jsonPrimitive.int == 1)
            val tasks = root.getValue("tasks").jsonArray.map { element ->
                val o = element.jsonObject
                fun text(key: String) = o.getValue(key).jsonPrimitive.content
                fun optional(key: String) = o[key]?.takeUnless { it == JsonNull }?.jsonPrimitive?.content
                ScheduledTask(text("id"), text("revision"), text("name"), text("prompt"),
                    TaskSchedule(ScheduleKind.valueOf(text("kind")), text("zone"), text("time"), optional("date"), text("weekday").toInt()),
                    ModelRef(text("provider"), text("model")), optional("persona"),
                    o.getValue("enabled").jsonPrimitive.boolean, optional("nextAt")?.toLong(), optional("lastAt")?.toLong(),
                    ScheduledStatus.valueOf(text("status")), text("summary"), optional("session"), optional("active"), optional("lastToken"), optional("trial"))
            }
            require(tasks.size <= 100 && tasks.distinctBy { it.id }.size == tasks.size)
            return TaskBook(tasks, root["recovered"]?.jsonPrimitive?.boolean ?: false)
        } catch (error: Exception) { throw CorruptionException("Invalid scheduled tasks", error) }
    }
    override suspend fun writeTo(t: TaskBook, output: OutputStream) {
        require(t.tasks.size <= 100 && t.tasks.distinctBy { it.id }.size == t.tasks.size)
        val bytes = buildJsonObject {
            put("version", 1); put("recovered", t.recovered)
            putJsonArray("tasks") { t.tasks.forEach { task -> addJsonObject {
                put("id", task.id); put("revision", task.revision); put("name", task.name); put("prompt", task.prompt)
                put("kind", task.schedule.kind.name); put("zone", task.schedule.zone); put("time", task.schedule.time)
                put("date", task.schedule.date); put("weekday", task.schedule.weekday)
                put("provider", task.model.providerId); put("model", task.model.modelId); put("persona", task.personaId)
                put("enabled", task.enabled); put("nextAt", task.nextAt); put("lastAt", task.lastAt)
                put("status", task.status.name); put("summary", task.summary); put("session", task.sessionId)
                put("active", task.activeToken); put("lastToken", task.lastToken)
                put("trial", task.pendingTrial)
            } } }
        }.toString().toByteArray(Charsets.UTF_8)
        require(bytes.size <= 2_000_000)
        output.write(bytes)
    }
}
