package io.github.bytejuno.thetacore.chat

import io.github.bytejuno.thetacore.agent.ledger.*
import io.github.bytejuno.thetacore.agent.run.GoalPlan
import io.github.bytejuno.thetacore.sdk.*
import kotlinx.serialization.json.*

internal const val AGENT_PLAN_KEY = CHAT_PLAN_TOOL_KEY
internal enum class PlanStatus { PENDING, IN_PROGRESS, COMPLETED, SKIPPED, BLOCKED }
internal data class AgentPlanItem(val title: String, val status: PlanStatus, val note: String = "", val child: Boolean = false)
internal data class AgentPlan(val items: List<AgentPlanItem>)

/** Only a presentation of a successful host invocation. No separate mutable plan store,
 * no goal mutations, no execution or permission implied by an item or a note. */
internal class AgentPlanTool : Tool {
    override val id = "conversation_plan"
    override val spec = ToolSpec(id,
        "For complex multi-step chat work, publish a short plan before starting and update on status changes. " +
            "Send the full replacement list each time; add, split or reorder as needed. One in_progress leaf at most. " +
            "Set child=true under a pending parent (parent status is derived). Completed leaves need concise evidence " +
            "in note; blocked/skipped leaves need a reason. No secrets. This reports progress only, not user acceptance or authorization.",
        buildJsonObject {
            put("type", "object"); put("additionalProperties", false)
            putJsonArray("required") { add("items") }
            putJsonObject("properties") {
                putJsonObject("items") {
                    put("type", "array"); put("minItems", 1); put("maxItems", GoalPlan.MAX_ITEMS)
                    putJsonObject("items") {
                        put("type", "object"); put("additionalProperties", false)
                        putJsonArray("required") { add("title"); add("status") }
                        putJsonObject("properties") {
                            putJsonObject("title") { put("type", "string"); put("minLength", 1); put("maxLength", 120) }
                            putJsonObject("status") {
                                put("type", "string"); putJsonArray("enum") { PlanStatus.entries.forEach { add(it.name.lowercase()) } }
                            }
                            putJsonObject("note") { put("type", "string"); put("maxLength", 240) }
                            putJsonObject("child") { put("type", "boolean") }
                        }
                    }
                }
            }
        }, risk = ToolRisk.READ, parallelSafe = false)

    override suspend fun call(args: JsonObject, env: ToolEnv): ToolResult {
        if (env.unattended) return ToolResult("Only available in interactive chat.", isError = true, effect = ToolEffect.NONE)
        val plan = parseAgentPlan(args) ?: return ToolResult(
            "Invalid plan. Use 1–24 items, single-line titles, pending group headers, at most one in_progress leaf, " +
                "and a note for each completed, blocked or skipped leaf.", isError = true, effect = ToolEffect.NONE)
        return ToolResult("Progress reported (${plan.items.size} items). No actions executed.", effect = ToolEffect.NONE)
    }
}

private val invalidPlanText = Regex("[\\p{Cc}\u061c\u200b\u200e\u200f\u2028-\u202e\u2066-\u2069\ufeff]")
private fun JsonElement?.planText(limit: Int): String? {
    val value = (this as? JsonPrimitive)?.takeIf { it.isString }?.content ?: return null
    if (value.length > limit || invalidPlanText.containsMatchIn(value) || value.toByteArray().decodeToString() != value) return null
    return value.trim()
}

internal fun parseAgentPlan(args: JsonObject): AgentPlan? {
    val rows = args["items"] as? JsonArray ?: return null
    if (args.size != 1 || rows.size !in 1..GoalPlan.MAX_ITEMS) return null
    val items = rows.mapIndexed { index, element ->
        val row = element as? JsonObject ?: return null
        if (row.keys.any { it !in setOf("title", "status", "child", "note") }) return null
        val title = row["title"].planText(120)?.takeIf { it.isNotBlank() } ?: return null
        val rawStatus = (row["status"] as? JsonPrimitive)?.takeIf { it.isString }?.content ?: return null
        val status = PlanStatus.entries.find { it.name.lowercase() == rawStatus } ?: return null
        val child = if ("child" !in row) false else (row["child"] as? JsonPrimitive)?.takeUnless { it.isString }?.booleanOrNull ?: return null
        if (index == 0 && child) return null
        val note = if ("note" !in row) "" else row["note"].planText(240) ?: return null
        AgentPlanItem(title, status, note, child)
    }
    if (items.count { it.status == PlanStatus.IN_PROGRESS } > 1) return null
    return AgentPlan(items.mapIndexed { i, item ->
        if (!item.child && items.getOrNull(i + 1)?.child == true) {
            if (item.status != PlanStatus.PENDING) return null
            val children = items.drop(i + 1).takeWhile { it.child }
            item.copy(status = when {
                children.any { it.status == PlanStatus.IN_PROGRESS } -> PlanStatus.IN_PROGRESS
                children.any { it.status == PlanStatus.BLOCKED } -> PlanStatus.BLOCKED
                children.any { it.status == PlanStatus.PENDING } -> PlanStatus.PENDING
                children.any { it.status == PlanStatus.SKIPPED } -> PlanStatus.SKIPPED
                else -> PlanStatus.COMPLETED
            })
        } else {
            if (item.status !in setOf(PlanStatus.PENDING, PlanStatus.IN_PROGRESS) && item.note.isBlank()) return null
            item
        }
    })
}

internal fun InvocationRecord.agentPlan(session: String, chain: String): AgentPlan? {
    if (input.sessionId != session || input.taskChainId != chain || input.unattended ||
        input.definition?.builtinToolKey != AGENT_PLAN_KEY || state != Status.SUCCEEDED ||
        result?.effect != Effect.NONE || recoveryPending || restartRequired) return null
    val raw = executionArgs ?: return null
    return try { parseAgentPlan(Json.parseToJsonElement(raw) as? JsonObject ?: return null) }
    catch (_: IllegalArgumentException) { null }
}
