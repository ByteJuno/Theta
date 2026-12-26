package io.github.bytejuno.thetacore.agent.run

import io.github.bytejuno.thetacore.agent.protocol.*
import io.github.bytejuno.thetacore.agent.protocol.MediaKind as ProtocolMediaKind
import io.github.bytejuno.thetacore.agent.ledger.*
import io.github.bytejuno.thetacore.agent.ledger.BlobRef as LedgerBlobRef
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.io.InputStream
import java.io.OutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.security.MessageDigest

/** Bounded transport frames, not message boundaries. JSON strings may span any number of frames.
 * The end digest authenticates order and completeness; EOF without the end frame is corruption.
 * There is no transaction-size ceiling or allocation based on an untrusted file/frame length.
 */
internal const val HISTORY_FRAME_BYTES = 64 * 1024
internal val HISTORY_STREAM_MAGIC = byteArrayOf(0x54, 0x48, 0x53, 0x32)

internal class HistoryFrameOutput(output: OutputStream) : OutputStream() {
    private val out = DataOutputStream(output)
    private val buffer = ByteArray(HISTORY_FRAME_BYTES)
    private var used = 0
    private val digest = MessageDigest.getInstance("SHA-256")
    init { out.write(HISTORY_STREAM_MAGIC) }
    override fun write(b: Int) { buffer[used++] = b.toByte(); if (used == buffer.size) frame() }
    override fun write(b: ByteArray, off: Int, len: Int) {
        var start = off; var remaining = len
        while (remaining > 0) {
            val count = minOf(remaining, buffer.size - used)
            b.copyInto(buffer, used, start, start + count)
            used += count; start += count; remaining -= count
            if (used == buffer.size) frame()
        }
    }
    private fun frame() {
        if (used == 0) return
        out.writeInt(used); out.write(buffer, 0, used); digest.update(buffer, 0, used); used = 0
    }
    fun finish() { frame(); out.writeInt(0); out.write(digest.digest()); out.flush() }
}

internal class HistoryFrameInput(input: InputStream) : InputStream() {
    private val source = DataInputStream(input)
    private val buffer = ByteArray(HISTORY_FRAME_BYTES)
    private var size = 0
    private var position = 0
    private var ended = false
    private val digest = MessageDigest.getInstance("SHA-256")
    init {
        val magic = ByteArray(HISTORY_STREAM_MAGIC.size); source.readFully(magic)
        require(magic.contentEquals(HISTORY_STREAM_MAGIC)) { "Invalid history stream version" }
    }
    private fun availableFrame(): Boolean {
        if (position < size) return true
        if (ended) return false
        size = source.readInt(); position = 0
        require(size in 0..buffer.size) { "Invalid history frame size" }
        if (size == 0) {
            val expected = ByteArray(32); source.readFully(expected)
            require(MessageDigest.isEqual(expected, digest.digest())) { "History stream checksum mismatch" }
            require(source.read() == -1) { "Trailing history stream data" }
            ended = true; return false
        }
        source.readFully(buffer, 0, size); digest.update(buffer, 0, size)
        return true
    }
    override fun read(): Int = if (availableFrame()) buffer[position++].toInt() and 255 else -1
    override fun read(b: ByteArray, off: Int, len: Int): Int {
        if (len == 0) return 0
        if (!availableFrame()) return -1
        val count = minOf(len, size - position)
        buffer.copyInto(b, off, position, position + count); position += count
        return count
    }
}

/** Explicit versioned wire values, never Java object serialization or provider-specific parsing. */
@Serializable
internal data class StoredReplay(val protocol: String, val model: String, val payload: String)
@Serializable
internal data class StoredBinding(val provider: String, val requestId: String, val responseId: String?,
    val index: Int, val wireId: String?, val callId: String)
@Serializable
internal data class StoredMediaBlob(val id: String, val mimeType: String, val sizeBytes: Long)
@Serializable
internal data class StoredPart(val kind: String, val text: String? = null, val name: String? = null,
    val args: String? = null, val binding: StoredBinding? = null, val callId: String? = null,
    val error: Boolean? = null, val replay: StoredReplay? = null,
    @OptIn(kotlinx.serialization.ExperimentalSerializationApi::class)
    @kotlinx.serialization.EncodeDefault(kotlinx.serialization.EncodeDefault.Mode.NEVER)
    val mediaKind: ProtocolMediaKind? = null,
    @OptIn(kotlinx.serialization.ExperimentalSerializationApi::class)
    @kotlinx.serialization.EncodeDefault(kotlinx.serialization.EncodeDefault.Mode.NEVER)
    val mediaBlob: StoredMediaBlob? = null,
    @OptIn(kotlinx.serialization.ExperimentalSerializationApi::class)
    @kotlinx.serialization.EncodeDefault(kotlinx.serialization.EncodeDefault.Mode.NEVER)
    val content: List<StoredPart>? = null)
@Serializable
internal data class StoredMessage(val role: Role, val parts: List<StoredPart>,
    @OptIn(kotlinx.serialization.ExperimentalSerializationApi::class)
    @kotlinx.serialization.EncodeDefault(kotlinx.serialization.EncodeDefault.Mode.NEVER)
    val taskEventId: String? = null)
@Serializable
internal data class HistoryHead(val version: Int = 1, val sessionId: String, val revision: Long,
    val messageCount: Long, val hash: String)
@Serializable
internal data class HistoryBatch(val version: Int = 1, val sessionId: String, val revision: Long,
    val previousHash: String, val previousCount: Long, val messages: List<StoredMessage>)
@Serializable
internal data class StoredPending(val version: Int = 1, val revision: Long, val taskChainId: String,
    val sessionId: String, val runId: String, val unattended: Boolean, val stepId: String,
    val assistant: StoredMessage, val resultReader: FrozenDefinition? = null)
@Serializable
internal data class CallLocation(val callId: String, val revision: Long, val batchHash: String)
/** Accounting is independent of context admission and remains writable with pending tool intent. */
@Serializable
internal data class RunAccounting(val sessionId: String, val taskChainId: String, val runId: String,
    val steps: Int, val retries: Int, val unattended: Boolean? = null)
@Serializable
internal data class CheckedHistoryValue(val payload: String, val sha256: String)

internal object HistoryCodec {
    val json = Json { encodeDefaults = true; ignoreUnknownKeys = false; explicitNulls = true }

    /** kotlinx JSON's encodeToStream still buffers an entire escaped string token. Emit this
     * small, closed storage schema directly so even a huge result needs only writer/frame buffers.
     * Field order and escaping match the v1 serializer, preserving existing chain digests. */
    fun writeValue(value: Any, output: OutputStream) = writeValue(value,
        java.io.OutputStreamWriter(output, Charsets.UTF_8).buffered(8192))

    internal fun writeValue(value: Any, writer: java.io.Writer) {
        fun span(s: String, start: Int, length: Int) {
            var offset = start
            while (offset < start + length) {
                val count = minOf(8192, start + length - offset)
                writer.write(s, offset, count); offset += count
            }
        }
        fun quoted(s: String) {
            writer.write("\"")
            var start = 0
            for (i in s.indices) {
                val c = s[i]
                val escape = when (c) {
                    '"' -> "\\\""; '\\' -> "\\\\"; '\n' -> "\\n"; '\r' -> "\\r"
                    '\t' -> "\\t"; '\b' -> "\\b"; '\u000C' -> "\\f"
                    else -> if (c < ' ' ||
                        Character.isHighSurrogate(c) && (i + 1 == s.length || !Character.isLowSurrogate(s[i + 1])) ||
                        Character.isLowSurrogate(c) && (i == 0 || !Character.isHighSurrogate(s[i - 1])))
                        "\\u" + c.code.toString(16).padStart(4, '0') else null
                }
                if (escape != null) {
                    if (i > start) span(s, start, i - start)
                    writer.write(escape); start = i + 1
                }
            }
            if (start < s.length) span(s, start, s.length - start)
            writer.write("\"")
        }
        lateinit var emit: (Any?) -> Unit
        fun fields(vararg values: Pair<String, Any?>) {
            writer.write("{")
            values.forEachIndexed { i, (key, v) ->
                if (i > 0) writer.write(",")
                quoted(key); writer.write(":"); emit(v)
            }
            writer.write("}")
        }
        emit = { v -> when (v) {
            null -> writer.write("null")
            is String -> quoted(v)
            is Number, is Boolean -> writer.write(v.toString())
            is Role -> quoted(v.name)
            is Iterable<*> -> {
                writer.write("["); v.forEachIndexed { i, item -> if (i > 0) writer.write(","); emit(item) }; writer.write("]")
            }
            is HistoryHead -> fields("version" to v.version, "sessionId" to v.sessionId, "revision" to v.revision,
                "messageCount" to v.messageCount, "hash" to v.hash)
            is HistoryBatch -> fields("version" to v.version, "sessionId" to v.sessionId, "revision" to v.revision,
                "previousHash" to v.previousHash, "previousCount" to v.previousCount, "messages" to v.messages)
            is StoredPending -> fields("version" to v.version, "revision" to v.revision, "taskChainId" to v.taskChainId,
                "sessionId" to v.sessionId, "runId" to v.runId, "unattended" to v.unattended,
                "stepId" to v.stepId, "assistant" to v.assistant, "resultReader" to v.resultReader)
            is CallLocation -> fields("callId" to v.callId, "revision" to v.revision, "batchHash" to v.batchHash)
            is StoredMessage -> if (v.taskEventId == null) fields("role" to v.role, "parts" to v.parts)
                else fields("role" to v.role, "parts" to v.parts, "taskEventId" to v.taskEventId)
            is StoredPart -> {
                val base = mutableListOf<Pair<String, Any?>>(
                    "kind" to v.kind, "text" to v.text, "name" to v.name, "args" to v.args,
                    "binding" to v.binding, "callId" to v.callId, "error" to v.error, "replay" to v.replay,
                )
                if (v.mediaKind != null) base += "mediaKind" to v.mediaKind
                if (v.mediaBlob != null) base += "mediaBlob" to v.mediaBlob
                if (v.content != null) base += "content" to v.content
                fields(*base.toTypedArray())
            }
            is StoredMediaBlob -> fields("id" to v.id, "mimeType" to v.mimeType, "sizeBytes" to v.sizeBytes)
            is StoredBinding -> fields("provider" to v.provider, "requestId" to v.requestId, "responseId" to v.responseId,
                "index" to v.index, "wireId" to v.wireId, "callId" to v.callId)
            is StoredReplay -> fields("protocol" to v.protocol, "model" to v.model, "payload" to v.payload)
            is Enum<*> -> quoted(v.name)
            is RunAccounting -> fields("sessionId" to v.sessionId, "taskChainId" to v.taskChainId,
                "runId" to v.runId, "steps" to v.steps, "retries" to v.retries, "unattended" to v.unattended)
            is ExecutionBarrier -> fields("sessionId" to v.sessionId, "taskChainId" to v.taskChainId,
                "runId" to v.runId, "reason" to v.reason, "steps" to v.steps, "retries" to v.retries, "id" to v.id)
            is RetryReceipt -> fields("id" to v.id, "sessionId" to v.sessionId, "callerRunId" to v.callerRunId,
                "note" to v.note, "barrier" to v.barrier, "checkpoint" to v.checkpoint)
            is ContextCheckpoint -> fields("version" to v.version, "id" to v.id, "sessionId" to v.sessionId,
                "taskChainId" to v.taskChainId, "runId" to v.runId, "nextRunId" to v.nextRunId,
                "unattended" to v.unattended, "sourceRevision" to v.sourceRevision, "sourceCount" to v.sourceCount,
                "sourceDigest" to v.sourceDigest, "settingsKey" to v.settingsKey, "goal" to v.goal,
                "steps" to v.steps, "retries" to v.retries, "kind" to v.kind, "summary" to v.summary,
                "reason" to v.reason, "serverUnresolved" to v.serverUnresolved, "ledger" to v.ledger,
                "catalog" to v.catalog, "pauseClass" to v.pauseClass, "budgetKey" to v.budgetKey)
            is InvocationRecord -> fields("formatVersion" to v.formatVersion, "revision" to v.revision,
                "input" to v.input, "definitionDigest" to v.definitionDigest, "state" to v.state,
                "effectiveRisk" to v.effectiveRisk, "executionArgs" to v.executionArgs, "pending" to v.pending,
                "receipts" to v.receipts, "instance" to v.instance, "result" to v.result, "evidence" to v.evidence,
                "isolation" to v.isolation, "restartRequired" to v.restartRequired,
                "recoveryPending" to v.recoveryPending, "restartRequiredUntilExit" to v.restartRequiredUntilExit,
                "acknowledgedUnknownDenial" to v.acknowledgedUnknownDenial)
            is InvocationInput -> {
                val input = arrayOf("binding" to v.binding, "taskChainId" to v.taskChainId,
                    "sessionId" to v.sessionId, "runId" to v.runId, "stepId" to v.stepId, "callOrder" to v.callOrder,
                    "argsJson" to v.argsJson, "definition" to v.definition, "unattended" to v.unattended,
                    "initialRisk" to v.initialRisk, "cancelledBeforeExecution" to v.cancelledBeforeExecution, "modelName" to v.modelName)
                val optional = buildList<Pair<String, Any?>> {
                    v.nonExecutionReason?.let { add("nonExecutionReason" to it) }
                    if (v.toolAdmissionRejected) add("toolAdmissionRejected" to true)
                }
                fields(*input, *optional.toTypedArray())
            }
            is BindingValue -> fields("provider" to v.provider, "requestId" to v.requestId, "responseId" to v.responseId,
                "index" to v.index, "wireId" to v.wireId, "callId" to v.callId)
            is FrozenDefinition -> fields("toolKey" to v.toolKey, "modelName" to v.modelName, "name" to v.name,
                "description" to v.description, "inputSchema" to v.inputSchema, "declaredRisk" to v.declaredRisk,
                "source" to v.source, "owner" to v.owner, "version" to v.version, "generation" to v.generation,
                "parallelSafe" to v.parallelSafe, "exclusiveResource" to v.exclusiveResource, "idempotent" to v.idempotent,
                "outputSchema" to v.outputSchema, "timeoutMillis" to v.timeoutMillis,
                *if (v.userRisk == null) emptyArray() else arrayOf("userRisk" to v.userRisk))
            is ApprovalRequest -> fields("id" to v.id, "callId" to v.callId, "digest" to v.digest,
                "version" to v.version, "generation" to v.generation, "risk" to v.risk,
                "unknownCalls" to v.unknownCalls, "internal" to v.internal, "summary" to v.summary)
            is ApprovalReceipt -> fields("request" to v.request, "decision" to v.decision, "reason" to v.reason)
            is ExecutionInstance -> {
                val instance = arrayOf("attemptId" to v.attemptId, "processEpoch" to v.processEpoch, "state" to v.state)
                if (v.builtinToolKey == null) fields(*instance) else fields(*instance, "builtinToolKey" to v.builtinToolKey)
            }
            is LogicalResult -> fields("status" to v.status, "effect" to v.effect, "text" to v.text,
                "inconsistentRead" to v.inconsistentRead, "output" to v.output)
            is ExitEvidence -> fields("attemptId" to v.attemptId, "text" to v.text, "outcome" to v.outcome)
            is Isolation -> fields("reason" to v.reason, "resource" to v.resource, "resolution" to v.resolution)
            is StoredToolOutput -> fields("raw" to v.raw, "media" to v.media, "warning" to v.warning)
            is LedgerBlobRef -> fields("id" to v.id, "mimeType" to v.mimeType, "sizeBytes" to v.sizeBytes,
                "contentHash" to v.contentHash, "chunksHash" to v.chunksHash)
            else -> error("Unsupported history value")
        } }
        emit(value); writer.flush() // caller owns channel, force, frame footer, and commit
    }
    fun encodeMessage(m: Message): StoredMessage = StoredMessage(m.role, m.parts.map { p ->
        val replay = p.replay?.let { StoredReplay(it.protocol, it.model, it.payload) }
        when (p) {
            is ContentPart.Text -> StoredPart("text", text = p.text, replay = replay)
            is ContentPart.Media -> {
                // Validate before publication too: SDK providers may supply media directly.
                requireMediaSize(p.kind, p.blob.sizeBytes)
                StoredPart("media", replay = replay, mediaKind = p.kind,
                    mediaBlob = StoredMediaBlob(p.blob.id, p.blob.mimeType, p.blob.sizeBytes))
            }
            is ContentPart.Opaque -> StoredPart("opaque", replay = replay)
            is ContentPart.Reasoning -> StoredPart("reasoning", text = p.summary, replay = replay)
            is ContentPart.ToolCall -> StoredPart("call", name = p.name, args = p.argsJson, replay = replay,
                binding = with(p.binding) { StoredBinding(provider, requestId, responseId, index, wireId, callId) })
            is ContentPart.ToolResult -> StoredPart("result", text = p.text, callId = p.callId, error = p.isError, replay = replay,
                content = if (p.content == listOf(textPart(p.text))) null else {
                    require(p.content.all { it is ContentPart.Text || it is ContentPart.Media })
                    encodeMessage(message(Role.USER, *p.content.toTypedArray())).parts
                })
        }
    }, m.taskEventId)
    /** Keep the tool admission boundary strict even when a storage codec can escape code units. */
    fun isUtf8(value: String): Boolean {
        var i = 0
        while (i < value.length) {
            val c = value[i++]
            if (Character.isHighSurrogate(c)) {
                if (i == value.length || !Character.isLowSurrogate(value[i])) return false
                i++
            } else if (Character.isLowSurrogate(c)) return false
        }
        return true
    }
    fun requireUtf8(value: String) {
        require(isUtf8(value)) { "Unpaired surrogate in history input" }
    }
    /** InvocationRecordCodec stores text as UTF-8, turning a lone surrogate into '?' after a restart.
     * History keeps the original, so comparing the two needs this same reduction on both sides. */
    fun atLedgerPrecision(m: StoredMessage) = m.copy(parts = m.parts.map { p ->
        if (p.kind == "result") p.copy(text = p.text?.atLedgerPrecision(), content = p.content?.map { it.copy(text = it.text?.atLedgerPrecision()) }) else p
    })
    /** Legacy text-only results stay valid after media support is introduced. Never ignore
     * a stored attachment, changed text, call identity, error, or replay metadata. */
    fun agreesWithLedger(stored: StoredMessage, current: StoredMessage): Boolean {
        val expected = current.copy(parts = current.parts.mapIndexed { i, part ->
            if (part.kind == "result" && stored.parts.getOrNull(i)?.content == null) part.copy(content = null) else part
        })
        return atLedgerPrecision(stored) == atLedgerPrecision(expected)
    }
    /** Text, reasoning and opaque replay are history-only and the framed writer escapes them
     * losslessly. Validate only the source fields used for invocation identity/admission. */
    fun toolInputsAreUtf8(m: StoredMessage): Boolean = m.parts.filter { it.kind == "call" }.all { p ->
        listOfNotNull(p.name, p.args).all(::isUtf8) && p.binding?.let { b ->
            listOfNotNull(b.provider, b.requestId, b.responseId, b.wireId, b.callId).all(::isUtf8)
        } != false
    }
    fun decodeMessage(m: StoredMessage): Message = message(m.role, *m.parts.map { p ->
        val replay = p.replay?.let { replayData(it.protocol, it.model, it.payload) }
        val part = when (p.kind) {
            "text" -> textPart(requireNotNull(p.text), replay)
            "media" -> {
                val mediaKind = requireNotNull(p.mediaKind)
                val blob = requireNotNull(p.mediaBlob)
                requireMediaSize(mediaKind, blob.sizeBytes)
                mediaPart(mediaKind, blobRef(blob.id, blob.mimeType, blob.sizeBytes), replay)
            }
            "opaque" -> opaquePart(replay)
            "reasoning" -> reasoningPart(p.text, replay)
            "call" -> with(requireNotNull(p.binding)) {
                toolCallPart(callBinding(provider, requestId, responseId, index, wireId, callId),
                    requireNotNull(p.name), requireNotNull(p.args), replay)
            }
            "result" -> object : ContentPart.ToolResult {
                override val callId = requireNotNull(p.callId)
                override val text = requireNotNull(p.text)
                override val isError = requireNotNull(p.error)
                override val replay = replay
                override val content = p.content?.let {
                    require(it.all { child -> child.kind in setOf("text", "media") })
                    decodeMessage(StoredMessage(Role.USER, it)).parts
                } ?: listOf(textPart(text))
            }
            else -> error("Unknown history part: ${p.kind}")
        }
        // Reject contradictory/unused fields rather than silently dropping persisted information.
        require(encodeMessage(message(m.role, part)).parts.single() == p) { "Invalid history part fields" }
        part
    }.toTypedArray(), taskEventId = m.taskEventId)
}
