package io.github.bytejuno.thetacore.chat

import io.github.bytejuno.thetacore.agent.ledger.InvocationRecord
import io.github.bytejuno.thetacore.agent.ledger.Status
import io.github.bytejuno.thetacore.sdk.SubagentStatus
import io.github.bytejuno.thetacore.subagent.*
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.serialization.json.*

internal enum class BoardItemKey { BATCH, TASK, HISTORY, RECEIPT, SAVED }

private val childIdPattern = Regex("[A-Za-z0-9._-]{1,96}")

internal fun Subtask.canDraftContinuation() =
    (stage == TaskStage.COMPLETED || stage == TaskStage.PAUSED) && childId.matches(childIdPattern)

internal fun Subtask.canExtractLesson() = stage == TaskStage.COMPLETED && !outputTruncated &&
    blockedBy == null && childId.matches(childIdPattern) && output.isNotBlank()

internal val Subtask.hasResultPreview get() = !active && (outputTruncated || (problem && reasonTruncated))

internal val Subtask.hasReceiptPreview get() = hasResultPreview || (!active && promptTruncated && childId.isNotBlank())

private fun String.matchesPreview(preview: String, truncated: Boolean) =
    if (truncated) length > preview.length && startsWith(preview) else this == preview

// Never substitute the receipt's prompt for a complete monitor prompt. Only a matching,
// strictly longer prefix can extend a truncated one; counters still belong to the monitor.
internal fun Subtask.withReceiptOutput(saved: Subtask?): Subtask {
    if (!hasReceiptPreview || childId.isBlank() || saved == null || saved.outputTruncated ||
        saved.childId != childId || saved.stage != stage ||
        (promptTruncated && !saved.prompt.matchesPreview(prompt, true)) ||
        !saved.output.matchesPreview(output, outputTruncated) ||
        !saved.reason.matchesPreview(reason, reasonTruncated)) return this
    return copy(receiptPrompt = saved.prompt.takeIf { promptTruncated },
        promptTruncated = promptTruncated && saved.promptTruncated, output = saved.output, outputTruncated = false,
        reason = saved.reason, reasonTruncated = saved.reasonTruncated)
}

internal class SubagentReports(
    val live: (String, String) -> Flow<List<Subtask>>,
    val read: suspend (String, String) -> JsonObject?,
    val stop: ((String, String, Int) -> Boolean)? = null,
    val board: ((String) -> Flow<Map<String, List<Subtask>>>)? = null,
    val preferences: StateFlow<SubagentPreferences>? = null,
    val settings: (() -> Unit)? = null,
    val sendNote: ((String, String, Int, String) -> Boolean)? = null,
    val sendLiveNote: ((String, String, Int, String) -> Boolean)? = null,
)

internal fun InvocationRecord.hasSubagentReceipt(session: String) =
    input.sessionId == session && input.definition?.builtinToolKey == BUILTIN_SUBAGENT_KEY &&
        (state == Status.SUCCEEDED || state == Status.FAILED) && result?.inconsistentRead == false &&
        !recoveryPending && !restartRequired && result?.output?.warning == null

private fun String.asObject() = try { Json.parseToJsonElement(this) as? JsonObject }
    catch (_: IllegalArgumentException) { null }
private fun JsonObject.text(key: String) = (get(key) as? JsonPrimitive)?.takeIf { it.isString }?.content.orEmpty()
private fun JsonObject.count(key: String) = (get(key) as? JsonPrimitive)?.intOrNull?.takeIf { it >= 0 }

/** Decode the parent's result only. Never follow a session or blob ID supplied in a model reply. */
internal suspend fun subagentHistory(session: String, record: InvocationRecord,
    read: (suspend (String, String) -> JsonObject?)?): List<Subtask> = withContext(Dispatchers.Default) {
    if (!record.hasSubagentReceipt(session)) return@withContext emptyList()
    val normalized = record.result?.text.orEmpty()
    val inline = if (normalized.startsWith("[structured JSON]\n")) {
        normalized.substringAfter('\n').substringBefore('\n').asObject()
    } else null
    val data = inline ?: try {
        if (record.result?.output == null) null else read?.invoke(session, record.callId)
    } catch (cancelled: CancellationException) { throw cancelled }
    catch (_: Exception) { null }
    val results = data?.get("results") as? JsonArray ?: return@withContext emptyList()
    if (results.size !in 1..64) return@withContext emptyList()
    val args = (record.executionArgs ?: record.input.argsJson).asObject()
    val batch = args?.get("tasks") as? JsonArray
    results.mapIndexed { i, item ->
        val result = item as? JsonObject ?: return@withContext emptyList()
        val phase = TaskStage.entries.firstOrNull { it.name == result.text("status") }
            ?.takeUnless { it == TaskStage.RUNNING || it == TaskStage.QUEUED } ?: return@withContext emptyList()
        val task = if (batch.isNullOrEmpty()) args else batch.getOrNull(i) as? JsonObject
        val metrics = result["activity"] as? JsonObject
        // Match the worker's trimmed prompt rather than the wire formatting around it.
        val prompt = task?.text("prompt").orEmpty().trim()
        val promptPreview = prompt.taskPreview(8192)
        val reason = result.text("reason")
        val reasonPreview = reason.taskPreview(2048)
        // Do not infer a skipped task from model text or an old receipt with no host marker.
        val blocked = (metrics?.get("blockedByTask") as? JsonPrimitive)?.takeUnless { it.isString }
            ?.intOrNull?.takeIf { number ->
                number in 1..i && phase == TaskStage.FAILED && result["sessionId"] == JsonPrimitive("") &&
                    result["output"] == JsonPrimitive("") && result["steps"] == JsonPrimitive(0) &&
                    (task?.get("depends_on") as? JsonArray)?.contains(JsonPrimitive(number)) == true
            }?.let { number ->
                val upstream = (results[number - 1] as? JsonObject)?.text("status")
                SubagentStatus.entries.firstOrNull { it.name == upstream && it != SubagentStatus.COMPLETED }
                    ?.let { DependencyBlock(number, it) }?.takeIf { it.reason == reason }
            }
        Subtask(prompt = promptPreview, promptTruncated = promptPreview.length < prompt.length, stage = phase,
            blockedBy = blocked,
            readonly = (metrics?.get("readonly") as? JsonPrimitive)?.takeUnless { it.isString }?.booleanOrNull,
            inheritedTurns = (metrics?.get("inheritedTurns") as? JsonPrimitive)?.takeUnless { it.isString }
                ?.intOrNull?.takeIf { it in 0..40 },
            liveNote = when (metrics?.text("liveNote")) {
                "SUBMITTED" -> LiveNoteState.SUBMITTED
                "DISCARDED" -> LiveNoteState.DISCARDED
                else -> null
            },
            supplement = when (metrics?.text("supplement")) {
                "INCLUDED" -> SupplementState.INCLUDED
                "DISCARDED" -> SupplementState.DISCARDED
                else -> null
            },
            model = (metrics?.text("model") ?: task?.text("model_id"))?.taskPreview(160),
            steps = result.count("steps") ?: 0, limit = metrics?.count("stepLimit"),
            childId = result.text("sessionId").takeIf { it.length <= 96 }.orEmpty(),
            elapsedMs = (metrics?.get("elapsedMs") as? JsonPrimitive)?.longOrNull ?: 0,
            tools = metrics?.count("toolCalls") ?: 0,
            tokens = (metrics?.get("tokens") as? JsonPrimitive)?.longOrNull?.takeIf { it >= 0 },
            output = result.text("output"), outputTruncated = result["outputTruncated"]?.let { it != JsonPrimitive(false) } == true,
            reason = reasonPreview, reasonTruncated = reasonPreview.length < reason.length)
    }
}

internal fun InvocationRecord.isBackgroundDelegation(): Boolean =
    ((executionArgs ?: input.argsJson).asObject()?.get("background") as? JsonPrimitive)?.booleanOrNull == true

internal fun InvocationRecord.isTaskReceipt(session: String): Boolean {
    if (!hasSubagentReceipt(session)) return false
    val args = (executionArgs ?: input.argsJson).asObject() ?: return false
    // Management calls and background acceptance receipts do not contain final task results.
    return ("action" !in args || args.text("action") == "run") &&
        (args["background"] as? JsonPrimitive)?.booleanOrNull != true
}
