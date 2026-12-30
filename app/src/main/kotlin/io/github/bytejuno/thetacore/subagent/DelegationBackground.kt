package io.github.bytejuno.thetacore.subagent

import io.github.bytejuno.thetacore.agent.run.ToolCallAncestry
import io.github.bytejuno.thetacore.chat.SessionWakeupCoordinator
import io.github.bytejuno.thetacore.chat.WakeupCancelCondition
import io.github.bytejuno.thetacore.sdk.ToolEffect
import io.github.bytejuno.thetacore.sdk.ToolResult
import kotlinx.coroutines.*
import kotlinx.serialization.json.*
import java.util.concurrent.ConcurrentHashMap

/** The app owns background jobs, never the returning plugin invocation or its execution lease. */
internal class DelegationBackground(
    private val scope: CoroutineScope,
    private val coordinator: () -> SessionWakeupCoordinator,
) {
    private val jobs = ConcurrentHashMap<Pair<String, String>, Job>()
    fun stopSession(session: String) {
        jobs.forEach { (key, job) -> if (key.first == session) job.cancel() }
    }

    suspend fun submit(session: String, call: String, minutes: Int, ancestry: ToolCallAncestry,
        run: suspend () -> Unit): ToolResult {
        val key = session to call
        val wake = coordinator()
        val job = scope.launch(ancestry, start = CoroutineStart.LAZY) {
            try {
                wake.runWithDelegationPresence(session, run)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                // The wakeup still fires if setup failed, but never repeat a possibly applied task.
            }
        }
        check(jobs.putIfAbsent(key, job) == null) { job.cancel(); "Duplicate delegation" }
        try {
            val watch = wake.registerTimerWatch(session, minutes * 60 + 60,
                "Check host_subagent_run action=result batch_id=${JsonPrimitive(call)}. If unavailable, verify effects before retrying.",
                cancelCondition = WakeupCancelCondition.NEVER, exactWakeup = false, originCallId = call)
            job.invokeOnCompletion { cause ->
                jobs.remove(key, job)
                scope.launch {
                    try {
                        if (cause == null) wake.triggerNow(session, watch.id) else wake.cancelWatch(session, watch.id)
                    } catch (cancelled: CancellationException) { throw cancelled }
                    catch (_: Exception) { /* The scheduled deadline is the fallback. */ }
                }
            }
            currentCoroutineContext().ensureActive()
            check(job.start()) { "Delegation cancelled before start" }
            return ToolResult(text = "Background batch accepted. End this turn; completion will wake this chat.",
                structured = buildJsonObject { put("batch_id", call); put("watch_id", watch.id) }, effect = ToolEffect.APPLIED)
        } catch (failure: Throwable) {
            jobs.remove(key, job)
            job.cancel()
            throw failure
        }
    }
}

/** Do not follow caller-supplied child session IDs. Only the parent's own bounded receipts are visible. */
internal fun BuiltinSubagents.manage(session: String, action: String, id: String?, number: Int?): ToolResult {
    require(action in setOf("list", "status", "result", "cancel"))
    val available = batches(session)
    if (action == "list") return ToolResult(text = "Active and recent batches", effect = ToolEffect.NONE,
        structured = buildJsonObject { putJsonArray("batches") {
            available.forEach { (key, rows) -> add(buildJsonObject {
                val active = rows.count { it.active }
                val completed = rows.count { it.stage == TaskStage.COMPLETED }
                put("batch_id", key); put("tasks", rows.size); put("active", active)
                put("completed", completed)
                // Report only numbers: the parent can request details for one task at a time.
                if (active + completed < rows.size) putJsonArray("issueTasks") {
                    rows.forEachIndexed { index, row -> if (row.problem) add(index + 1) }
                }
            }) }
        } })
    val call = requireNotNull(id) { "batch_id is required" }
    val rows = available[call] ?: return ToolResult(text = "No such batch in this conversation or receipt expired. Check effects before retrying.",
        isError = true, effect = ToolEffect.NONE)
    require(number == null || number in 1..rows.size)
    val indices = rows.indices.filter { number == null || it + 1 == number }
    if (action == "cancel") {
        val count = indices.count { stop(session, call, it) }
        return ToolResult(text = "Cancellation requested for $count tasks. Check status before retrying.",
            effect = if (count == 0) ToolEffect.NONE else ToolEffect.APPLIED)
    }
    return ToolResult(text = "Batch $call", effect = ToolEffect.NONE, structured = buildJsonObject {
        put("batch_id", call)
        putJsonArray("tasks") {
            indices.forEach { index ->
                val row = rows[index]
                add(buildJsonObject {
                    put("task_number", index + 1); put("status", row.stage.name); put("steps", row.steps)
                    row.waitingForTask?.let { put("waitingForTask", it) }
                    row.blockedBy?.let { put("blockedByTask", it.number) }
                    // Only report the context the host actually applied, not requested options.
                    row.readonly?.let { put("readonly", it) }
                    row.inheritedTurns?.let { put("inheritedTurns", it) }
                    put("tools", row.tools)
                    if (row.reasonTruncated) put("reasonTruncated", true)
                    put("reason", row.reason)
                    row.supplement?.let { put("supplement", it.name) }
                    row.liveNote?.let { put("liveNote", it.name) }
                    if (row.childId.isNotBlank()) put("sessionId", row.childId)
                    if (action == "result") {
                        // Put the flag first: the enclosing tool response has its own byte budget.
                        put("outputTruncated", row.outputTruncated)
                        put("outputPreview", row.output)
                    }
                })
            }
        }
    })
}
