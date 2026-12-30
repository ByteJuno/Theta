package io.github.bytejuno.thetacore.memory

import io.github.bytejuno.thetacore.agent.memory.MemoryStore
import io.github.bytejuno.thetacore.sdk.*
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.*
import kotlinx.serialization.json.*

internal const val MEMORY_FORGET_KEY = "host/memory_forget_related"

internal enum class ForgetOutcome { REMOVED, CHANGED, PARTIAL }

/** Both the settings page and chat commit exactly the snapshot displayed to the user. */
internal class RelatedRecords(
    private val memories: MemoryStore,
    private val briefs: BriefStore,
    private val notices: MemoryNotices,
    private val reschedule: suspend () -> Unit,
) {
    suspend fun preview(query: String, preferences: Boolean): MemoryForgetPreview = withContext(Dispatchers.IO) {
        val memory = memories.previewForget(query, preferences)
        MemoryForgetPreview(memory, briefs.read().previewForget(memory.query, preferences))
    }

    suspend fun remove(preview: MemoryForgetPreview, requireEnabled: Boolean): ForgetOutcome = withContext(Dispatchers.IO) {
        if (!preview.hasMatches) return@withContext ForgetOutcome.CHANGED
        var erased = false
        val removed = try {
            briefs.forgetMatches(preview.briefs) {
                ensureActive()
                memories.forget(preview.memory, preview.briefTexts(), requireEnabled).also { erased = it }
            }
        } catch (cancel: CancellationException) { throw cancel }
        catch (error: Exception) {
            if (!erased) throw error
            notices.dropForgotten(memories)
            return@withContext ForgetOutcome.PARTIAL
        }
        if (!removed) return@withContext ForgetOutcome.CHANGED
        notices.dropForgotten(memories)
        reschedule()
        ForgetOutcome.REMOVED
    }
}

/** Receipts are bound to a single displayed scope. Neither the input schema nor the model gets them. */
internal class ForgetReview(
    override val session: String, override val run: String,
    private val normal: MemoryForgetPreview, private val extended: MemoryForgetPreview,
) : MemoryReview {
    private val basicReceipt = UUID.randomUUID().toString()
    private val extendedReceipt = UUID.randomUUID().toString()
    fun preview(preferences: Boolean) = if (preferences) extended else normal
    fun confirm(preferences: Boolean) = buildJsonObject {
        require(preview(preferences).hasMatches)
        put("receipt", if (preferences) extendedReceipt else basicReceipt)
    }
    fun confirmed(answer: JsonObject?): MemoryForgetPreview? = when (answer?.get("receipt")) {
        JsonPrimitive(basicReceipt) -> normal
        JsonPrimitive(extendedReceipt) -> extended
        else -> null
    }?.takeIf { it.hasMatches }
}

internal interface MemoryReview {
    val session: String
    val run: String
}

internal typealias ForgetReviews = MemoryReviews<ForgetReview>

internal class MemoryReviews<T : MemoryReview> {
    private val pending = ConcurrentHashMap<String, T>()
    fun find(call: String, session: String, run: String) =
        pending[call]?.takeIf { it.session == session && it.run == run }

    suspend fun request(env: ToolEnv, review: T, prompt: String): JsonObject? {
        check(review.session == env.sessionId && review.run == env.runId)
        check(pending.putIfAbsent(env.callId, review) == null)
        try {
            return env.requestInput(prompt, schema)
        } finally {
            pending.remove(env.callId, review)
        }
    }
    private val schema = Json.parseToJsonElement("""{"type":"object","properties":{"receipt":{"type":"string"}},
        "required":["receipt"],"additionalProperties":false}""").jsonObject
}

internal class MemoryForgetTool(
    private val records: RelatedRecords, private val reviews: ForgetReviews, private val prompt: String,
    private val allowed: suspend (ToolEnv) -> Boolean,
) : Tool {
    override val id = MEMORY_FORGET_KEY.removePrefix("host/")
    override val spec = ToolSpec(id,
        "Only when the user explicitly asks to forget a topic, open a local review of matching personal memories, " +
            "profile lines, focus topics, briefings and research notes. Supply a literal keyword. Only the user can include " +
            "preferences and confirm removal. Chat history and external data remain. Do not retry a declined review.",
        Json.parseToJsonElement("""{"type":"object","properties":{"query":{"type":"string","minLength":2,"maxLength":200}},
            "required":["query"],"additionalProperties":false}""").jsonObject,
        risk = ToolRisk.WRITE, exclusiveResource = "host/memory", timeoutMs = 300_000)

    override suspend fun call(args: JsonObject, env: ToolEnv): ToolResult = withContext(Dispatchers.IO) {
        fun failed(code: String, effect: ToolEffect = ToolEffect.NONE) = ToolResult(code, isError = true, effect = effect)
        val query = (args["query"] as? JsonPrimitive)?.takeIf { it.isString }?.content
        if (args.size != 1 || query == null || query.trim().length !in 2..200 || query.any(Char::isISOControl))
            return@withContext failed("invalid_keyword")
        var committing = false
        try {
            if (env.unattended || !allowed(env)) return@withContext failed("interactive_memory_required")
            val review = ForgetReview(env.sessionId, env.runId, records.preview(query, false), records.preview(query, true))
            val selected = review.confirmed(reviews.request(env, review, prompt))
                ?: return@withContext ToolResult("review_cancelled", effect = ToolEffect.NONE)
            ensureActive()
            if (!allowed(env)) return@withContext failed("interactive_memory_required")
            committing = true
            when (records.remove(selected, requireEnabled = true)) {
                ForgetOutcome.CHANGED -> failed("records_changed_review_again")
                ForgetOutcome.PARTIAL -> failed("memories_removed_check_briefings", ToolEffect.UNKNOWN)
                ForgetOutcome.REMOVED -> ToolResult("confirmed_records_removed", effect = ToolEffect.APPLIED)
            }
        } catch (cancel: CancellationException) { throw cancel }
        catch (_: Exception) {
            if (committing) failed("check_local_records_before_retry", ToolEffect.UNKNOWN)
            else failed("review_unavailable")
        }
    }
}
