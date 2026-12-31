package io.github.bytejuno.thetacore.subagent

import io.github.bytejuno.thetacore.agent.protocol.ChatRequest
import io.github.bytejuno.thetacore.agent.protocol.ModelExecutionMode
import io.github.bytejuno.thetacore.agent.protocol.Role
import io.github.bytejuno.thetacore.agent.protocol.message
import io.github.bytejuno.thetacore.agent.protocol.textPart
import io.github.bytejuno.thetacore.agent.run.*
import io.github.bytejuno.thetacore.sdk.SubagentRunResult
import io.github.bytejuno.thetacore.sdk.SubagentStatus
import io.github.bytejuno.thetacore.sdk.SubagentTaskRequest
import kotlinx.coroutines.flow.*
import kotlinx.serialization.json.*

internal enum class TaskStage { QUEUED, RUNNING, COMPLETED, PAUSED, FAILED, CANCELLED }
internal enum class SupplementState { AVAILABLE, QUEUED, INCLUDED, DISCARDED }
internal enum class LiveNoteState { AVAILABLE, WAITING, SUBMITTED, DISCARDED }

internal const val LIVE_TASK_PROMPT_LIMIT = 2048

/** UI and receipt prefixes only. Never trim the request sent to a worker. */
internal fun String.taskPreview(limit: Int) = take(limit).dropLastWhile { it.isHighSurrogate() }

/** Only the scheduler can establish that a worker was skipped before admission. */
internal data class DependencyBlock(val number: Int, val status: SubagentStatus) {
    val reason get() = "DEPENDENCY_NOT_COMPLETED #$number: ${status.name}"
}

internal class SkippedChild(val block: DependencyBlock) : SubagentRunResult by
    io.github.bytejuno.thetacore.sdk.subagentRunResult("", "", SubagentStatus.FAILED, "", block.reason)

internal data class Subtask(
    val prompt: String,
    val model: String? = null,
    val stage: TaskStage = TaskStage.QUEUED,
    val steps: Int = 0,
    val limit: Int? = null,
    val tools: Int = 0,
    val currentTool: String? = null,
    val tokens: Long? = null,
    val output: String = "",
    val reason: String = "",
    val childId: String = "",
    val elapsedMs: Long = 0,
    val supplement: SupplementState? = null,
    val liveNote: LiveNoteState? = null,
    val readonly: Boolean? = null,
    val inheritedTurns: Int? = null,
    val outputTruncated: Boolean = false,
    val reasonTruncated: Boolean = false,
    val waitingForTask: Int? = null,
    val blockedBy: DependencyBlock? = null,
    val promptTruncated: Boolean = false,
    // Receipt display only; keep the original monitor prompt as the note editor identity.
    val receiptPrompt: String? = null,
) {
    val active get() = stage == TaskStage.RUNNING || stage == TaskStage.QUEUED
    val problem get() = !active && stage != TaskStage.COMPLETED
}

/** Only active batches are retained. Histories read the parent's own existing tool receipt. */
internal class SubagentMonitor {
    private val active = MutableStateFlow<Map<Pair<String, String>, List<Subtask>>>(emptyMap())

    fun observe(session: String, callId: String): Flow<List<Subtask>> = active
        .map { it[session to callId].orEmpty() }.distinctUntilChanged()

    fun observeSession(session: String) = active.map { it.forSession(session) }.distinctUntilChanged()

    fun start(session: String, callId: String, tasks: List<SubagentTaskRequest>): List<TaskProgress> {
        val key = session to callId
        val rows = tasks.map { task ->
            val prompt = task.prompt
            val preview = prompt.taskPreview(LIVE_TASK_PROMPT_LIMIT)
            Subtask(preview, task.modelId, limit = task.maxSteps, promptTruncated = preview.length < prompt.length)
        }
        active.update { it + (key to rows) }
        return rows.mapIndexed { index, initial ->
            TaskProgress(initial, index) { row ->
                active.update { all ->
                    val batch = all[key] ?: return@update all
                    all + (key to batch.toMutableList().apply { set(index, row) })
                }
            }
        }
    }

    fun finish(session: String, callId: String) { active.update { it - (session to callId) } }
}

internal fun Map<Pair<String, String>, List<Subtask>>.forSession(session: String) =
    filterKeys { it.first == session }.mapKeys { it.key.second }

/** Receives only counters, public model/tool names and the final reply. No reasoning or tool arguments. */
internal class TaskProgress(private var state: Subtask, val taskIndex: Int = 0, private val publish: (Subtask) -> Unit) {
    private val created = System.nanoTime()
    @Volatile var lastActivity = created
        private set
    @Volatile var notifyParent: () -> Unit = {}
    private var runId = ""
    @Synchronized fun bind(session: String, run: String) {
        runId = run
        update { it.copy(childId = session) }
    }
    fun contextApplied(readonly: Boolean, inheritedTurns: Int) {
        update { it.copy(readonly = readonly, inheritedTurns = inheritedTurns) }
    }
    @Synchronized fun pulse() {
        if (System.nanoTime() - lastActivity >= 1_000_000_000L) update { it }
    }
    @Synchronized fun snapshot(): Subtask = state
    @Synchronized fun interrupted(reason: String, failed: Boolean): SubagentRunResult =
        finish(io.github.bytejuno.thetacore.sdk.subagentRunResult(state.childId, runId,
            if (failed) SubagentStatus.FAILED else SubagentStatus.CANCELLED, "", reason, state.steps))

    @Synchronized private fun update(change: (Subtask) -> Subtask): Subtask {
        lastActivity = System.nanoTime()
        state = change(state).copy(elapsedMs = (lastActivity - created) / 1_000_000L)
        publish(state)
        notifyParent()
        return state
    }

    // This is the one direct receipt currently being awaited, not the whole dependency graph.
    // Updating a queue label must not refresh the idle clock or emit a parent tool event.
    @Synchronized fun awaitingTask(number: Int?) {
        if (state.stage != TaskStage.QUEUED || state.waitingForTask == number) return
        state = state.copy(waitingForTask = number)
        publish(state)
    }

    // A queue note is not worker activity and must never extend a deadline. No parent
    // callbacks here: offer() and worker admission can race with cancellation.
    @Synchronized fun noteAvailable() {
        if (state.stage != TaskStage.QUEUED || state.supplement != null) return
        state = state.copy(supplement = SupplementState.AVAILABLE)
        publish(state)
    }
    @Synchronized fun noteAccepted() {
        if (state.supplement == SupplementState.INCLUDED) return
        state = state.copy(supplement = if (state.active) SupplementState.QUEUED else SupplementState.DISCARDED)
        publish(state)
    }
    fun running(included: Boolean = false) { update { it.copy(stage = TaskStage.RUNNING, waitingForTask = null,
        supplement = if (included) SupplementState.INCLUDED else null) } }

    private var liveText: String? = null
    private var preparedId: String? = null
    private var allowLive = false
    @Synchronized fun enableLiveNote() { allowLive = true }

    @Synchronized fun offerLiveNote(text: String): Boolean {
        if (!allowLive || state.stage != TaskStage.RUNNING || state.liveNote != LiveNoteState.AVAILABLE) return false
        liveText = text
        state = state.copy(liveNote = LiveNoteState.WAITING)
        publish(state) // not worker activity: do not extend the idle deadline
        return true
    }

    // Only a user action in the parent board can enqueue this ephemeral instruction.
    // Rebuilds before submission retain it. Never persist it as a synthetic history turn.
    @Synchronized private fun prepareNote(identity: RunIdentity, request: ChatRequest): ChatRequest {
        if (!allowLive || state.stage != TaskStage.RUNNING || state.childId.isBlank() ||
            state.childId != identity.sessionId || runId != identity.runId) return request
        if (state.liveNote == null) {
            state = state.copy(liveNote = LiveNoteState.AVAILABLE)
            publish(state)
        }
        val note = liveText ?: return request
        val extra = message(Role.USER, textPart("Task clarification from the parent board (no new permissions or approvals):\n$note"))
        val decorated = object : ChatRequest by request {
            override val messages = request.messages + extra
        }
        preparedId = request.requestId
        return decorated
    }

    @Synchronized private fun submittedNote(id: String) {
        if (preparedId != id || liveText == null) return
        preparedId = null
        liveText = null
        state = state.copy(liveNote = LiveNoteState.SUBMITTED)
        publish(state)
    }

    fun hooks(delegate: AgentRunHooks): AgentRunHooks = object : AgentRunHooks by delegate {
        override suspend fun beforeModelRequest(identity: RunIdentity, step: Int, request: ChatRequest): ChatRequest {
            val next = delegate.beforeModelRequest(identity, step, request)
            update { it.copy(steps = step + 1, model = next.model, currentTool = null) }
            return prepareNote(identity, next)
        }

        override suspend fun beforeToolCall(identity: RunIdentity, callId: String, toolKey: String,
            modelToolName: String, argsJson: String): ToolHookDecision {
            update { it.copy(tools = it.tools + 1, currentTool = toolKey.taskPreview(128)) }
            return delegate.beforeToolCall(identity, callId, toolKey, modelToolName, argsJson)
        }
    }

    fun journal(delegate: RunJournal): RunJournal = object : RunJournal by delegate {
        override fun submitted(requestId: String, targetId: String, mode: ModelExecutionMode) {
            delegate.submitted(requestId, targetId, mode)
            submittedNote(requestId)
        }
        override fun finished(attempt: ModelAttempt) {
            delegate.finished(attempt)
            val usage = attempt.usage ?: return
            val counts = listOfNotNull(usage.inputTokens, usage.outputTokens)
            if (counts.isEmpty()) return
            update { row -> row.copy(tokens = counts.fold(row.tokens ?: 0L) { sum, n ->
                sum + n.coerceIn(0L, Long.MAX_VALUE - sum)
            }) }
        }
    }

    @Synchronized fun finish(result: SubagentRunResult): SubagentRunResult {
        liveText = null
        preparedId = null
        allowLive = false
        // Bound only the monitor copy. The parent's durable receipt still owns the original.
        val output = result.outputText
        val preview = output.taskPreview(4096)
        val reason = result.reason.taskPreview(512)
        val completed = update { it.copy(stage = when (result.status) {
            SubagentStatus.COMPLETED -> TaskStage.COMPLETED
            SubagentStatus.CANCELLED -> TaskStage.CANCELLED
            SubagentStatus.FAILED -> TaskStage.FAILED
            SubagentStatus.PAUSED -> TaskStage.PAUSED
        }, liveNote = when (it.liveNote) {
            LiveNoteState.AVAILABLE -> null
            LiveNoteState.WAITING -> LiveNoteState.DISCARDED
            else -> it.liveNote
        }, supplement = when (it.supplement) {
            SupplementState.AVAILABLE -> null
            SupplementState.QUEUED -> SupplementState.DISCARDED
            else -> it.supplement
        }, childId = result.sessionId.ifBlank { it.childId }, steps = result.steps, currentTool = null, waitingForTask = null,
            blockedBy = (result as? SkippedChild)?.block,
            output = preview, outputTruncated = preview.length < output.length,
            reason = reason, reasonTruncated = reason.length < result.reason.length) }
        return TrackedResult(result, completed)
    }
}

/** Added only to built-in results, never to plugin template or SDK calls. */
internal class TrackedResult(result: SubagentRunResult, private val row: Subtask) : SubagentRunResult by result {
    fun metrics() = buildJsonObject {
        row.model?.let { put("model", it.taskPreview(160)) }
        row.limit?.let { put("stepLimit", it) }
        row.tokens?.let { put("tokens", it) }
        put("toolCalls", row.tools)
        put("elapsedMs", row.elapsedMs)
        row.supplement?.let { put("supplement", it.name) }
        row.liveNote?.let { put("liveNote", it.name) }
        row.readonly?.let { put("readonly", it) }
        row.inheritedTurns?.let { put("inheritedTurns", it) }
        row.blockedBy?.let { put("blockedByTask", it.number) }
    }
}
