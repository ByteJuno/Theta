package io.github.bytejuno.thetacore.chat

import java.io.File
import java.io.FileOutputStream
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put

/** Durable JSON file store for session-scoped wakeup watches and queued events. */
internal class SessionWakeupStore(directory: File) {
    private val file = File(directory, "session-wakeups.json").canonicalFile
    private val lock = Any()

    fun read(): SessionWakeupBook = synchronized(lock) {
        if (!file.exists()) return SessionWakeupBook()
        return runCatching {
            val bytes = file.readBytes()
            if (bytes.size > MAX_BOOK_BYTES) return SessionWakeupBook()
            val root = Json.parseToJsonElement(bytes.toString(Charsets.UTF_8)).jsonObject
            if ((root["version"]?.jsonPrimitive?.intOrNull ?: 0) != BOOK_VERSION) return SessionWakeupBook()
            val watches = root["watches"]?.jsonArray.orEmpty().mapNotNull { el ->
                runCatching { decodeWatch(el.jsonObject) }.getOrNull()
            }
            val pendingEvents = root["pendingEvents"]?.jsonArray.orEmpty().mapNotNull { el ->
                runCatching { decodeEvent(el.jsonObject) }.getOrNull()
            }
            val autoWakeCounts = root["autoWakeCounts"]?.jsonObject?.entries?.mapNotNull { (k, v) ->
                val count = v.jsonPrimitive.intOrNull ?: return@mapNotNull null
                if (k.isBlank() || count < 0) null else k to count
            }?.toMap().orEmpty()
            SessionWakeupBook(
                version = BOOK_VERSION,
                watches = watches,
                pendingEvents = pendingEvents,
                autoWakeCounts = autoWakeCounts,
                heldSessions = root["heldSessions"]?.jsonArray.orEmpty().mapNotNull {
                    (it as? JsonPrimitive)?.contentOrNull
                }.toSet(),
                trail = root["trail"]?.jsonArray.orEmpty().takeLast(256).mapNotNull { item ->
                    runCatching {
                        val row = item.jsonObject
                        fun field(name: String) = row.getValue(name).jsonPrimitive.content
                        TaskCheckpoint(field("session"), field("watch"), field("group"), field(KEY_LABEL),
                            WakeupTaskPhase.valueOf(field("phase")), field("time").toLong())
                    }.getOrNull()
                },
            )
        }.getOrElse { SessionWakeupBook() }
    }

    fun write(book: SessionWakeupBook) = synchronized(lock) {
        val parent = file.parentFile
        if (parent != null && !parent.exists()) parent.mkdirs()
        val encoded = encodeBook(book).toString().toByteArray(Charsets.UTF_8)
        val tmp = File(parent, "${file.name}.tmp")
        FileOutputStream(tmp).use { out ->
            out.write(encoded)
            out.flush()
            runCatching { out.fd.sync() }
        }
        if (!tmp.renameTo(file)) {
            file.writeBytes(encoded)
            tmp.delete()
        }
    }

    private fun encodeBook(book: SessionWakeupBook): JsonObject = buildJsonObject {
        put("version", BOOK_VERSION)
        put("heldSessions", buildJsonArray { book.heldSessions.forEach { add(JsonPrimitive(it)) } })
        put("trail", buildJsonArray {
            book.trail.forEach { entry -> add(buildJsonObject {
                put("session", entry.session); put("watch", entry.watch); put("group", entry.group)
                put(KEY_LABEL, entry.label); put("phase", entry.phase.name); put("time", entry.time)
            }) }
        })
        put("watches", buildJsonArray { book.watches.forEach { add(encodeWatch(it)) } })
        put("pendingEvents", buildJsonArray { book.pendingEvents.forEach { add(encodeEvent(it)) } })
        put("autoWakeCounts", buildJsonObject {
            book.autoWakeCounts.forEach { (k, v) -> put(k, JsonPrimitive(v)) }
        })
    }

    private fun encodeWatch(watch: SessionWakeupWatch): JsonObject = buildJsonObject {
        put("id", watch.id)
        put("sessionId", watch.sessionId)
        put("kind", watch.kind.name)
        put("label", watch.label)
        put("prompt", watch.prompt)
        put("createdAtMs", watch.createdAtMs)
        watch.triggerAtMs?.let { put("triggerAtMs", it) }
        watch.intervalSeconds?.let { put("intervalSeconds", it) }
        put("remainingIterations", watch.remainingIterations)
        watch.terminalSessionId?.let { put("terminalSessionId", it) }
        put("cancelCondition", watch.cancelCondition.name)
        put("exactWakeup", watch.exactWakeup)
        watch.watchSpec?.let { put("watchSpec", encodeWatchSpec(it)) }
        watch.originCallId?.takeIf { it.isNotBlank() }?.let { put("originCallId", it) }
    }

    private fun decodeWatch(obj: JsonObject): SessionWakeupWatch = SessionWakeupWatch(
        id = obj["id"]!!.jsonPrimitive.content,
        sessionId = obj["sessionId"]!!.jsonPrimitive.content,
        kind = SessionWakeupKind.valueOf(obj["kind"]!!.jsonPrimitive.content),
        label = obj[KEY_LABEL]?.jsonPrimitive?.contentOrNull.orEmpty(),
        prompt = obj["prompt"]?.jsonPrimitive?.contentOrNull.orEmpty(),
        createdAtMs = obj["createdAtMs"]?.jsonPrimitive?.longOrNull ?: 0L,
        triggerAtMs = obj["triggerAtMs"]?.jsonPrimitive?.longOrNull,
        intervalSeconds = obj["intervalSeconds"]?.jsonPrimitive?.intOrNull,
        remainingIterations = obj["remainingIterations"]?.jsonPrimitive?.intOrNull ?: 1,
        terminalSessionId = obj["terminalSessionId"]?.jsonPrimitive?.contentOrNull,
        cancelCondition = obj["cancelCondition"]?.jsonPrimitive?.contentOrNull
            ?.let { WakeupCancelCondition.valueOf(it) } ?: WakeupCancelCondition.ANY_EVENT,
        exactWakeup = obj["exactWakeup"]?.jsonPrimitive?.booleanOrNull ?: true,
        watchSpec = (obj["watchSpec"] as? JsonObject)?.let { decodeWatchSpec(it) },
        originCallId = obj["originCallId"]?.jsonPrimitive?.contentOrNull?.takeIf { it.isNotBlank() },
    )

    private fun encodeWatchSpec(spec: SessionWatchSpec): JsonObject = buildJsonObject {
        put("probeKind", spec.probeKind.name)
        spec.toolKey?.let { put("toolKey", it) }
        spec.toolArgsJson?.let { put("toolArgsJson", it) }
        spec.url?.let { put("url", it) }
        put("triggerMode", spec.triggerMode.name)
        spec.matchRegex?.let { put("matchRegex", it) }
        spec.alsoWakeOnRegex?.let { put("alsoWakeOnRegex", it) }
        put("ignoreCase", spec.ignoreCase)
        spec.baselineHash?.let { put("baselineHash", it) }
        put("expiresAtMs", spec.expiresAtMs)
    }

    private fun decodeWatchSpec(obj: JsonObject): SessionWatchSpec = SessionWatchSpec(
        probeKind = WatchProbeKind.valueOf(obj["probeKind"]!!.jsonPrimitive.content),
        toolKey = obj["toolKey"]?.jsonPrimitive?.contentOrNull,
        toolArgsJson = obj["toolArgsJson"]?.jsonPrimitive?.contentOrNull,
        url = obj["url"]?.jsonPrimitive?.contentOrNull,
        triggerMode = obj["triggerMode"]?.jsonPrimitive?.contentOrNull
            ?.let { WatchTriggerMode.valueOf(it) } ?: WatchTriggerMode.CHANGED,
        matchRegex = obj["matchRegex"]?.jsonPrimitive?.contentOrNull,
        alsoWakeOnRegex = obj["alsoWakeOnRegex"]?.jsonPrimitive?.contentOrNull,
        ignoreCase = obj["ignoreCase"]?.jsonPrimitive?.booleanOrNull ?: true,
        baselineHash = obj["baselineHash"]?.jsonPrimitive?.contentOrNull,
        expiresAtMs = obj["expiresAtMs"]!!.jsonPrimitive.longOrNull ?: 0L,
    )

    private fun encodeEvent(event: SessionWakeupEvent): JsonObject = buildJsonObject {
        put("id", event.id)
        put("sessionId", event.sessionId)
        put("watchId", event.watchId)
        put("kind", event.kind.name)
        put("label", event.label)
        put("prompt", event.prompt)
        put("createdAtMs", event.createdAtMs)
        event.exitCode?.let { put("exitCode", it) }
        event.durationMs?.let { put("durationMs", it) }
        event.outputTail?.let { put("outputTail", it) }
        put("processLostAfterRestart", event.processLostAfterRestart)
        event.terminalSessionId?.let { put("terminalSessionId", it) }
        put("iterationRemaining", event.iterationRemaining)
        event.triggerReason?.let { put("triggerReason", it) }
        put("timedOut", event.timedOut)
        put("checkCount", event.checkCount)
        event.originCallId?.takeIf { it.isNotBlank() }?.let { put("originCallId", it) }
    }

    private fun decodeEvent(obj: JsonObject): SessionWakeupEvent = SessionWakeupEvent(
        id = obj["id"]!!.jsonPrimitive.content,
        sessionId = obj["sessionId"]!!.jsonPrimitive.content,
        watchId = obj["watchId"]!!.jsonPrimitive.content,
        kind = SessionWakeupKind.valueOf(obj["kind"]!!.jsonPrimitive.content),
        label = obj[KEY_LABEL]?.jsonPrimitive?.contentOrNull.orEmpty(),
        prompt = obj["prompt"]?.jsonPrimitive?.contentOrNull.orEmpty(),
        createdAtMs = obj["createdAtMs"]?.jsonPrimitive?.longOrNull ?: 0L,
        exitCode = obj["exitCode"]?.jsonPrimitive?.intOrNull,
        durationMs = obj["durationMs"]?.jsonPrimitive?.longOrNull,
        outputTail = obj["outputTail"]?.jsonPrimitive?.contentOrNull,
        processLostAfterRestart = obj["processLostAfterRestart"]?.jsonPrimitive?.booleanOrNull ?: false,
        terminalSessionId = obj["terminalSessionId"]?.jsonPrimitive?.contentOrNull,
        iterationRemaining = obj["iterationRemaining"]?.jsonPrimitive?.intOrNull ?: 0,
        triggerReason = obj["triggerReason"]?.jsonPrimitive?.contentOrNull,
        timedOut = obj["timedOut"]?.jsonPrimitive?.booleanOrNull ?: false,
        checkCount = obj["checkCount"]?.jsonPrimitive?.intOrNull ?: 0,
        originCallId = obj["originCallId"]?.jsonPrimitive?.contentOrNull?.takeIf { it.isNotBlank() },
    )

    private companion object {
        const val BOOK_VERSION = 1
        const val MAX_BOOK_BYTES = 2_000_000
        const val KEY_LABEL = "label"
    }
}
