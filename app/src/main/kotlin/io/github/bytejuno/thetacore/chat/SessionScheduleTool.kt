package io.github.bytejuno.thetacore.chat

import io.github.bytejuno.thetacore.sdk.Tool
import io.github.bytejuno.thetacore.sdk.ToolEffect
import io.github.bytejuno.thetacore.sdk.ToolEnv
import io.github.bytejuno.thetacore.sdk.ToolResult
import io.github.bytejuno.thetacore.sdk.ToolRisk
import io.github.bytejuno.thetacore.sdk.ToolSpec
import java.util.Locale
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject

/**
 * Interactive session-scoped wakeup timer tool.
 * Lets the current chat session suspend while waiting for remote CI, MCP jobs, builds, or external checks,
 * then automatically wakes the SAME session instead of creating an isolated automation task.
 */
internal class SessionScheduleTool(
    private val coordinator: SessionWakeupCoordinator,
) : Tool {
    override val id = "session_schedule"
    override val spec = ToolSpec(
        name = id,
        description = "Schedule an automatic wakeup on the CURRENT chat session instead of polling in a loop or sleeping. Supports action='set', 'list', and 'cancel'. Works for both remote waits (GitHub CI, remote MCP/SSH jobs, web status checks) and local fallbacks. After setting a wakeup, end your turn so the session can sleep until the event fires.",
        inputSchema = buildJsonObject {
            put("type", "object")
            put("additionalProperties", false)
            putJsonObject("properties") {
                putJsonObject("action") {
                    put("type", "string")
                    putJsonArray("enum") { listOf("set", "list", "cancel").forEach { add(JsonPrimitive(it)) } }
                }
                putJsonObject("delaySeconds") {
                    put("type", "integer")
                    put("minimum", MIN_SESSION_WAKEUP_DELAY_SECONDS)
                    put("maximum", MAX_SESSION_WAKEUP_DELAY_SECONDS)
                }
                putJsonObject("intervalSeconds") {
                    put("type", "integer")
                    put("minimum", MIN_SESSION_WAKEUP_DELAY_SECONDS)
                    put("maximum", MAX_SESSION_WAKEUP_DELAY_SECONDS)
                }
                putJsonObject("maxIterations") {
                    put("type", "integer")
                    put("minimum", 1)
                    put("maximum", MAX_WAKEUP_ITERATIONS)
                }
                putJsonObject("prompt") {
                    put("type", "string")
                    put("minLength", 1)
                    put("maxLength", 2_000)
                }
                putJsonObject("label") {
                    put("type", "string")
                    put("maxLength", 80)
                }
                putJsonObject("cancelCondition") {
                    put("type", "string")
                    putJsonArray("enum") { listOf("any_event", "user_message", "never").forEach { add(JsonPrimitive(it)) } }
                }
                putJsonObject("exactWakeup") { put("type", "boolean") }
                putJsonObject("watchId") { put("type", "string"); put("maxLength", 64) }
                putJsonObject("all") { put("type", "boolean") }
            }
            putJsonArray("required") { add(JsonPrimitive("action")) }
        },
        risk = ToolRisk.READ,
        idempotent = false,
        parallelSafe = false,
        exclusiveResource = "session-wakeup",
        timeoutMs = 30_000L,
    )

    override suspend fun call(args: JsonObject, env: ToolEnv): ToolResult {
        if (env.unattended) {
            return ToolResult(
                text = "Session wakeup scheduling is unavailable during unattended scheduled runs.",
                isError = true,
                effect = ToolEffect.NONE,
            )
        }
        val action = args["action"]?.jsonPrimitive?.contentOrNull?.trim()?.lowercase(Locale.ROOT)
            ?: return ToolResult("Missing required 'action' argument", isError = true, effect = ToolEffect.NONE)
        return try {
            when (action) {
                "set" -> {
                    val delaySeconds = args["delaySeconds"]?.jsonPrimitive?.intOrNull
                        ?: return ToolResult("Action 'set' requires 'delaySeconds'", isError = true, effect = ToolEffect.NONE)
                    val prompt = args["prompt"]?.jsonPrimitive?.contentOrNull?.takeIf { it.isNotBlank() }
                        ?: return ToolResult("Action 'set' requires 'prompt'", isError = true, effect = ToolEffect.NONE)
                    val intervalSeconds = args["intervalSeconds"]?.jsonPrimitive?.intOrNull
                    val maxIterations = args["maxIterations"]?.jsonPrimitive?.intOrNull
                    val label = args["label"]?.jsonPrimitive?.contentOrNull
                    val exactWakeup = args["exactWakeup"]?.jsonPrimitive?.booleanOrNull ?: true
                    val cancelCondition = when (args["cancelCondition"]?.jsonPrimitive?.contentOrNull?.trim()?.lowercase(Locale.ROOT)) {
                        null, "", "any_event" -> WakeupCancelCondition.ANY_EVENT
                        "user_message" -> WakeupCancelCondition.USER_MESSAGE
                        "never" -> WakeupCancelCondition.NEVER
                        else -> return ToolResult("Unsupported cancelCondition", isError = true, effect = ToolEffect.NONE)
                    }
                    val watch = coordinator.registerTimerWatch(
                        sessionId = env.sessionId,
                        delaySeconds = delaySeconds,
                        prompt = prompt,
                        label = label,
                        intervalSeconds = intervalSeconds,
                        maxIterations = maxIterations,
                        cancelCondition = cancelCondition,
                        exactWakeup = exactWakeup,
                        originCallId = env.callId,
                    )
                    val structured = buildJsonObject {
                        put("watchId", watch.id)
                        put("kind", watch.kind.name.lowercase(Locale.ROOT))
                        put("label", watch.label)
                        watch.triggerAtMs?.let { put("triggerAtMs", it) }
                        watch.intervalSeconds?.let { put("intervalSeconds", it) }
                        put("remainingIterations", watch.remainingIterations)
                        put("cancelCondition", watch.cancelCondition.name.lowercase(Locale.ROOT))
                    }
                    val text = "Scheduled session wakeup ${watch.id} ('${watch.label}') in ${delaySeconds}s " +
                        "(iterations=${watch.remainingIterations}, cancelOn=${watch.cancelCondition.name.lowercase(Locale.ROOT)}). " +
                        "End your turn now to sleep until it fires."
                    ToolResult(text, structured = structured, effect = ToolEffect.APPLIED)
                }
                "list" -> {
                    val watches = coordinator.listWatches(env.sessionId)
                    val structured = buildJsonObject {
                        put("watches", buildJsonArray {
                            watches.forEach { w ->
                                add(buildJsonObject {
                                    put("watchId", w.id)
                                    put("kind", w.kind.name.lowercase(Locale.ROOT))
                                    put("label", w.label)
                                    w.triggerAtMs?.let { put("triggerAtMs", it) }
                                    w.terminalSessionId?.let { put("terminalSessionId", it) }
                                    w.intervalSeconds?.let { put("intervalSeconds", it) }
                                    put("remainingIterations", w.remainingIterations)
                                    put("cancelCondition", w.cancelCondition.name.lowercase(Locale.ROOT))
                                })
                            }
                        })
                    }
                    val text = if (watches.isEmpty()) {
                        "No pending session wakeups."
                    } else {
                        buildString {
                            append("Pending session wakeups (${watches.size}):")
                            watches.forEach { w ->
                                append('\n').append(w.id).append(" [").append(w.kind.name.lowercase(Locale.ROOT)).append("] ")
                                append(w.label)
                                w.terminalSessionId?.let { append(" terminal=").append(it) }
                                if (w.remainingIterations > 1) append(" remaining=").append(w.remainingIterations)
                            }
                        }
                    }
                    ToolResult(text, structured = structured, effect = ToolEffect.NONE)
                }
                "cancel" -> {
                    val cancelAll = args["all"]?.jsonPrimitive?.booleanOrNull == true
                    val watchId = args["watchId"]?.jsonPrimitive?.contentOrNull?.trim()?.takeIf { it.isNotEmpty() }
                    when {
                        cancelAll -> {
                            val count = coordinator.cancelAllForSession(env.sessionId)
                            ToolResult("Cancelled $count pending session wakeup(s).", effect = ToolEffect.APPLIED)
                        }
                        watchId != null -> {
                            val ok = coordinator.cancelWatch(env.sessionId, watchId)
                            ToolResult(
                                if (ok) "Cancelled wakeup $watchId." else "Wakeup $watchId not found.",
                                isError = !ok,
                                effect = if (ok) ToolEffect.APPLIED else ToolEffect.NONE,
                            )
                        }
                        else -> ToolResult("Action 'cancel' requires 'watchId' or all=true", isError = true, effect = ToolEffect.NONE)
                    }
                }
                else -> ToolResult("Unsupported action: $action", isError = true, effect = ToolEffect.NONE)
            }
        } catch (error: IllegalArgumentException) {
            ToolResult(error.message ?: "Invalid session_schedule arguments", isError = true, effect = ToolEffect.NONE)
        }
    }
}
