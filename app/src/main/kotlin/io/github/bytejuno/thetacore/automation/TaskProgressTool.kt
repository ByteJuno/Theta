package io.github.bytejuno.thetacore.automation

import io.github.bytejuno.thetacore.agent.ledger.InvocationRecord
import io.github.bytejuno.thetacore.agent.ledger.Source
import io.github.bytejuno.thetacore.agent.ledger.Status
import io.github.bytejuno.thetacore.sdk.*
import kotlinx.serialization.json.*

internal const val TASK_PROGRESS_KEY = "host/task_progress"
internal const val TASK_REPORT_KEY = "host/task_report"

internal data class TaskReport(val changed: Boolean, val summary: String)

internal class TaskReportTool : Tool {
    override val id = "task_report"
    override val spec = ToolSpec(id,
        "Report whether there is an important change for the user. Call once before the final answer. " +
            "Use changed=false only when nothing needs attention. Summarize in one sentence without private details.",
        buildJsonObject {
            put("type", "object")
            putJsonObject("properties") {
                putJsonObject("changed") { put("type", "boolean") }
                putJsonObject("summary") { put("type", "string"); put("minLength", 1); put("maxLength", 300) }
            }
            putJsonArray("required") { add("changed"); add("summary") }
            put("additionalProperties", false)
        }, risk = ToolRisk.READ)

    override suspend fun call(args: JsonObject, env: ToolEnv): ToolResult =
        if (env.unattended && report(args) != null) ToolResult("Report recorded for this run.", effect = ToolEffect.NONE)
        else ToolResult("Invalid change report.", isError = true, effect = ToolEffect.NONE)
}

private fun report(args: JsonObject): TaskReport? {
    if (args.size != 2) return null
    val changed = args["changed"] as? JsonPrimitive ?: return null
    val summary = args["summary"] as? JsonPrimitive ?: return null
    if (changed.isString || !summary.isString || summary.content.length > 300 || summary.content.isBlank()) return null
    return TaskReport(changed.booleanOrNull ?: return null, summary.content.trim())
}

/** No storage handle and no task ID. The scheduler alone can commit an accepted suggestion,
 * after the run has completed and the occurrence still owns the task. */
internal class TaskProgressTool : Tool {
    override val id = "task_progress"
    override val spec = ToolSpec(id,
        "Propose a short progress marker for the next run of this scheduled task. " +
            "Include only the latest completed item or cursor. Never include secrets. " +
            "Only the last valid marker of a successful run is saved. User notes stay unchanged.",
        buildJsonObject {
            put("type", "object")
            putJsonObject("properties") {
                putJsonObject("progress") {
                    put("type", "string")
                    put("minLength", 1)
                    put("maxLength", TASK_NOTE_LIMIT)
                }
            }
            putJsonArray("required") { add("progress") }
            put("additionalProperties", false)
        }, risk = ToolRisk.WRITE)

    override suspend fun call(args: JsonObject, env: ToolEnv): ToolResult =
        if (env.unattended && marker(args) != null) {
            ToolResult("Progress staged. It will be saved only on successful completion.", effect = ToolEffect.NONE)
        } else ToolResult("Expected a nonempty scheduled progress marker.", isError = true, effect = ToolEffect.NONE)
}

private fun marker(args: JsonObject): String? {
    if (args.size != 1) return null
    val value = args["progress"] as? JsonPrimitive ?: return null
    if (!value.isString || value.content.length > TASK_NOTE_LIMIT) return null
    return value.content.trim().takeIf { it.isNotBlank() && !it.last().isHighSurrogate() }
}

/** Records are supplied in durable invocation order, already scoped to this run and task chain. */
internal fun List<InvocationRecord>.lastTaskProgress(): String? = accepted(TASK_PROGRESS_KEY, ::marker)
internal fun List<InvocationRecord>.lastTaskReport(): TaskReport? = accepted(TASK_REPORT_KEY, ::report)

private fun <T : Any> List<InvocationRecord>.accepted(tool: String, decode: (JsonObject) -> T?): T? =
    asReversed().firstNotNullOfOrNull { record ->
        val input = record.input
        if (!input.unattended || input.definition?.source != Source.FIRST_PARTY ||
            input.definition?.toolKey != tool || record.state != Status.SUCCEEDED) null
        else try {
            decode(Json.parseToJsonElement(record.executionArgs ?: input.argsJson).jsonObject)
        } catch (_: IllegalArgumentException) { null }
    }
