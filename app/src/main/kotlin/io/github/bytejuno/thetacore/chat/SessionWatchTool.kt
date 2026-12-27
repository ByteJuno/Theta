package io.github.bytejuno.thetacore.chat

import io.github.bytejuno.thetacore.agent.execution.Schema202012Validator
import io.github.bytejuno.thetacore.agent.ledger.Risk
import io.github.bytejuno.thetacore.automation.SCHEDULED_TASKS_KEY
import io.github.bytejuno.thetacore.plugin.HostToolExecutionService
import io.github.bytejuno.thetacore.sdk.Tool
import io.github.bytejuno.thetacore.sdk.ToolEffect
import io.github.bytejuno.thetacore.sdk.ToolEnv
import io.github.bytejuno.thetacore.sdk.ToolResult
import io.github.bytejuno.thetacore.sdk.ToolRisk
import io.github.bytejuno.thetacore.sdk.ToolSpec
import io.github.bytejuno.thetacore.web.WebHttp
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
 * Native zero-token condition watcher tool.
 * Polls an approved tool (including MCP tools) or public HTTPS endpoint in the background every ~20s
 * with zero LLM token consumption, waking the SAME chat session the instant the condition triggers or fails.
 */
internal class SessionWatchTool(
    private val coordinator: SessionWakeupCoordinator,
    private val hostTools: suspend () -> HostToolExecutionService,
    private val webHttp: WebHttp,
    private val toolProbe: suspend (String, String, String) -> WatchProbeResult = catalogToolWatchProbe(hostTools),
    private val httpProbe: suspend (String) -> WatchProbeResult = httpWatchProbe(webHttp),
    private val validator: Schema202012Validator = Schema202012Validator(),
    private val now: () -> Long = System::currentTimeMillis,
) : Tool {
    override val id = "session_watch"
    override val spec = ToolSpec(
        name = id,
        description = "Continuously monitor a remote tool/MCP call or public HTTPS URL in the background with ZERO LLM token usage (polling every 10-600s, default 20s), and wake the CURRENT chat session the instant status changes, matches, stops matching, or fails. Prefer this over session_schedule whenever watching PR/CI checks, remote builds, or web status. For local CLI watchers (e.g. 'gh pr checks --watch'), prefer terminal_bg_manage with notifyOnExit=true. Supports action='watch_tool', 'watch_http', 'list', and 'cancel'. End your turn after registering a watch.",
        inputSchema = buildJsonObject {
            put("type", "object")
            put("additionalProperties", false)
            putJsonObject("properties") {
                putJsonObject("action") {
                    put("type", "string")
                    putJsonArray("enum") {
                        listOf("watch_tool", "watch_http", "list", "cancel").forEach { add(JsonPrimitive(it)) }
                    }
                }
                putJsonObject("tool") { put("type", "string"); put("maxLength", 200) }
                putJsonObject("toolArgs") { put("type", "object") }
                putJsonObject("url") { put("type", "string"); put("maxLength", 8_192) }
                putJsonObject("intervalSeconds") {
                    put("type", "integer")
                    put("minimum", MIN_WATCH_INTERVAL_SECONDS)
                    put("maximum", MAX_WATCH_INTERVAL_SECONDS)
                }
                putJsonObject("timeoutSeconds") {
                    put("type", "integer")
                    put("minimum", MIN_WATCH_TIMEOUT_SECONDS)
                    put("maximum", MAX_WATCH_TIMEOUT_SECONDS)
                }
                putJsonObject("triggerWhen") {
                    put("type", "string")
                    putJsonArray("enum") {
                        listOf("changed", "matches", "not_matches", "error").forEach { add(JsonPrimitive(it)) }
                    }
                }
                putJsonObject("matchRegex") { put("type", "string"); put("maxLength", MAX_WATCH_REGEX_CHARS) }
                putJsonObject("alsoWakeOnRegex") { put("type", "string"); put("maxLength", MAX_WATCH_REGEX_CHARS) }
                putJsonObject("ignoreCase") { put("type", "boolean") }
                putJsonObject("label") { put("type", "string"); put("maxLength", 80) }
                putJsonObject("prompt") { put("type", "string"); put("minLength", 1); put("maxLength", 2_000) }
                putJsonObject("cancelCondition") {
                    put("type", "string")
                    putJsonArray("enum") { listOf("any_event", "user_message", "never").forEach { add(JsonPrimitive(it)) } }
                }
                putJsonObject("watchId") { put("type", "string"); put("maxLength", 64) }
                putJsonObject("all") { put("type", "boolean") }
            }
            putJsonArray("required") { add(JsonPrimitive("action")) }
        },
        risk = ToolRisk.READ,
        idempotent = false,
        parallelSafe = false,
        exclusiveResource = "session-wakeup",
        timeoutMs = 60_000L,
    )

    override suspend fun call(args: JsonObject, env: ToolEnv): ToolResult {
        if (env.unattended) {
            return ToolResult(
                text = "Continuous session watching is unavailable during unattended scheduled runs.",
                isError = true,
                effect = ToolEffect.NONE,
            )
        }
        val action = args["action"]?.jsonPrimitive?.contentOrNull?.trim()?.lowercase(Locale.ROOT)
            ?: return ToolResult("Missing required 'action' argument", isError = true, effect = ToolEffect.NONE)
        return try {
            when (action) {
                "watch_tool" -> handleWatchTool(args, env)
                "watch_http" -> handleWatchHttp(args, env)
                "list" -> handleList(env)
                "cancel" -> handleCancel(args, env)
                else -> ToolResult("Unsupported action: $action", isError = true, effect = ToolEffect.NONE)
            }
        } catch (error: IllegalArgumentException) {
            ToolResult(error.message ?: "Invalid session_watch arguments", isError = true, effect = ToolEffect.NONE)
        }
    }

    private suspend fun handleWatchTool(args: JsonObject, env: ToolEnv): ToolResult {
        val requestedTool = args["tool"]?.jsonPrimitive?.contentOrNull?.trim()?.takeIf { it.isNotEmpty() }
            ?: return ToolResult("Action 'watch_tool' requires 'tool'", isError = true, effect = ToolEffect.NONE)
        val prompt = args["prompt"]?.jsonPrimitive?.contentOrNull?.takeIf { it.isNotBlank() }
            ?: return ToolResult("Action 'watch_tool' requires 'prompt'", isError = true, effect = ToolEffect.NONE)
        val intervalSeconds = args["intervalSeconds"]?.jsonPrimitive?.intOrNull ?: DEFAULT_WATCH_INTERVAL_SECONDS
        val timeoutSeconds = args["timeoutSeconds"]?.jsonPrimitive?.intOrNull ?: DEFAULT_WATCH_TIMEOUT_SECONDS
        validateBounds(intervalSeconds, timeoutSeconds)

        val triggerMode = parseTriggerMode(args["triggerWhen"]?.jsonPrimitive?.contentOrNull)
            ?: return ToolResult("Unsupported triggerWhen value", isError = true, effect = ToolEffect.NONE)
        val matchRegex = args["matchRegex"]?.jsonPrimitive?.contentOrNull?.trim()?.takeIf { it.isNotEmpty() }
        val alsoWakeOnRegex = args["alsoWakeOnRegex"]?.jsonPrimitive?.contentOrNull?.trim()?.takeIf { it.isNotEmpty() }
        val ignoreCase = args["ignoreCase"]?.jsonPrimitive?.booleanOrNull ?: true
        if ((triggerMode == WatchTriggerMode.MATCHES || triggerMode == WatchTriggerMode.NOT_MATCHES) && matchRegex == null) {
            return ToolResult("triggerWhen='${triggerMode.name.lowercase(Locale.ROOT)}' requires 'matchRegex'", isError = true, effect = ToolEffect.NONE)
        }
        matchRegex?.let { compileWatchRegex(it, ignoreCase) }
        alsoWakeOnRegex?.let { compileWatchRegex(it, ignoreCase) }

        val cancelCondition = parseCancelCondition(args["cancelCondition"]?.jsonPrimitive?.contentOrNull)
            ?: return ToolResult("Unsupported cancelCondition", isError = true, effect = ToolEffect.NONE)

        val host = hostTools()
        val frozen = host.catalog.frozen(env.runId)
            ?: return ToolResult("Current run tool catalog is unavailable.", isError = true, effect = ToolEffect.NONE)
        val target = frozen.values.firstOrNull { it.modelName == requestedTool || it.toolKey == requestedTool }
            ?: return ToolResult("Tool '$requestedTool' is not available in this session.", isError = true, effect = ToolEffect.NONE)

        if (isDisallowedWatchTarget(target.toolKey, target.initialRisk)) {
            return ToolResult(
                "Tool '${target.toolKey}' (risk=${target.initialRisk}) cannot be polled by session_watch.",
                isError = true,
                effect = ToolEffect.NONE,
            )
        }

        val toolArgs = (args["toolArgs"] as? JsonObject) ?: JsonObject(emptyMap())
        val argsJson = toolArgs.toString()
        require(argsJson.length <= MAX_WATCH_ARGS_CHARS) {
            "toolArgs must be at most $MAX_WATCH_ARGS_CHARS characters"
        }
        if (!validator.valid(target.inputSchema, argsJson)) {
            return ToolResult(
                "Arguments in 'toolArgs' do not satisfy schema for '${target.toolKey}'.",
                isError = true,
                effect = ToolEffect.NONE,
            )
        }

        val cleanLabel = sanitizeWakeupLabel(args["label"]?.jsonPrimitive?.contentOrNull, prompt)
        if (target.initialRisk == Risk.WRITE) {
            val approved = env.requestApproval(
                "Monitor ${target.toolKey} every ${intervalSeconds}s: $cleanLabel",
                ToolRisk.WRITE,
            )
            if (!approved) {
                return ToolResult(
                    "User declined permission to poll tool '${target.toolKey}'.",
                    isError = true,
                    effect = ToolEffect.NONE,
                )
            }
        }

        val initial = toolProbe(env.sessionId, target.toolKey, argsJson)
        if (initial.isError && triggerMode != WatchTriggerMode.ERROR) {
            return ToolResult(
                "Initial probe of '${target.toolKey}' failed: ${initial.errorMessage ?: initial.outputText.take(400)}",
                isError = true,
                effect = ToolEffect.NONE,
            )
        }

        val expiresAtMs = now() + timeoutSeconds * 1_000L
        val probeSpec = SessionWatchSpec(
            probeKind = WatchProbeKind.TOOL,
            toolKey = target.toolKey,
            toolArgsJson = argsJson,
            triggerMode = triggerMode,
            matchRegex = matchRegex,
            alsoWakeOnRegex = alsoWakeOnRegex,
            ignoreCase = ignoreCase,
            baselineHash = null,
            expiresAtMs = expiresAtMs,
        )
        val immediateReason = evaluateWatchCondition(probeSpec, initial)
        if (immediateReason != null) {
            return buildAlreadyTriggeredResult(cleanLabel, immediateReason, initial.outputText)
        }

        val watch = coordinator.registerConditionWatch(
            sessionId = env.sessionId,
            label = cleanLabel,
            prompt = prompt,
            intervalSeconds = intervalSeconds,
            spec = probeSpec.copy(baselineHash = canonicalWatchHash(initial.outputText)),
            cancelCondition = cancelCondition,
            originCallId = env.callId,
        )
        return buildRegisteredWatchResult(watch, intervalSeconds, timeoutSeconds)
    }

    private suspend fun handleWatchHttp(args: JsonObject, env: ToolEnv): ToolResult {
        val url = args["url"]?.jsonPrimitive?.contentOrNull?.trim()?.takeIf { it.isNotEmpty() }
            ?: return ToolResult("Action 'watch_http' requires 'url'", isError = true, effect = ToolEffect.NONE)
        val prompt = args["prompt"]?.jsonPrimitive?.contentOrNull?.takeIf { it.isNotBlank() }
            ?: return ToolResult("Action 'watch_http' requires 'prompt'", isError = true, effect = ToolEffect.NONE)
        val intervalSeconds = args["intervalSeconds"]?.jsonPrimitive?.intOrNull ?: DEFAULT_WATCH_INTERVAL_SECONDS
        val timeoutSeconds = args["timeoutSeconds"]?.jsonPrimitive?.intOrNull ?: DEFAULT_WATCH_TIMEOUT_SECONDS
        validateBounds(intervalSeconds, timeoutSeconds)

        val triggerMode = parseTriggerMode(args["triggerWhen"]?.jsonPrimitive?.contentOrNull)
            ?: return ToolResult("Unsupported triggerWhen value", isError = true, effect = ToolEffect.NONE)
        val matchRegex = args["matchRegex"]?.jsonPrimitive?.contentOrNull?.trim()?.takeIf { it.isNotEmpty() }
        val alsoWakeOnRegex = args["alsoWakeOnRegex"]?.jsonPrimitive?.contentOrNull?.trim()?.takeIf { it.isNotEmpty() }
        val ignoreCase = args["ignoreCase"]?.jsonPrimitive?.booleanOrNull ?: true
        if ((triggerMode == WatchTriggerMode.MATCHES || triggerMode == WatchTriggerMode.NOT_MATCHES) && matchRegex == null) {
            return ToolResult("triggerWhen='${triggerMode.name.lowercase(Locale.ROOT)}' requires 'matchRegex'", isError = true, effect = ToolEffect.NONE)
        }
        matchRegex?.let { compileWatchRegex(it, ignoreCase) }
        alsoWakeOnRegex?.let { compileWatchRegex(it, ignoreCase) }

        val cancelCondition = parseCancelCondition(args["cancelCondition"]?.jsonPrimitive?.contentOrNull)
            ?: return ToolResult("Unsupported cancelCondition", isError = true, effect = ToolEffect.NONE)

        val cleanLabel = sanitizeWakeupLabel(args["label"]?.jsonPrimitive?.contentOrNull, prompt)
        val initial = httpProbe(url)
        if (initial.isError && triggerMode != WatchTriggerMode.ERROR) {
            return ToolResult(
                "Initial HTTP probe failed: ${initial.errorMessage ?: initial.outputText.take(400)}",
                isError = true,
                effect = ToolEffect.NONE,
            )
        }

        val expiresAtMs = now() + timeoutSeconds * 1_000L
        val probeSpec = SessionWatchSpec(
            probeKind = WatchProbeKind.HTTP,
            url = url,
            triggerMode = triggerMode,
            matchRegex = matchRegex,
            alsoWakeOnRegex = alsoWakeOnRegex,
            ignoreCase = ignoreCase,
            baselineHash = null,
            expiresAtMs = expiresAtMs,
        )
        val immediateReason = evaluateWatchCondition(probeSpec, initial)
        if (immediateReason != null) {
            return buildAlreadyTriggeredResult(cleanLabel, immediateReason, initial.outputText)
        }

        val watch = coordinator.registerConditionWatch(
            sessionId = env.sessionId,
            label = cleanLabel,
            prompt = prompt,
            intervalSeconds = intervalSeconds,
            spec = probeSpec.copy(baselineHash = canonicalWatchHash(initial.outputText)),
            cancelCondition = cancelCondition,
            originCallId = env.callId,
        )
        return buildRegisteredWatchResult(watch, intervalSeconds, timeoutSeconds)
    }

    private suspend fun handleList(env: ToolEnv): ToolResult {
        val watches = coordinator.listWatches(env.sessionId)
        val structured = buildJsonObject {
            put("watches", buildJsonArray {
                watches.forEach { w ->
                    add(buildJsonObject {
                        put("watchId", w.id)
                        put("kind", w.kind.name.lowercase(Locale.ROOT))
                        put("label", w.label)
                        w.intervalSeconds?.let { put("intervalSeconds", it) }
                        w.triggerAtMs?.let { put("triggerAtMs", it) }
                        w.terminalSessionId?.let { put("terminalSessionId", it) }
                        put("cancelCondition", w.cancelCondition.name.lowercase(Locale.ROOT))
                    })
                }
            })
        }
        val text = if (watches.isEmpty()) {
            "No active session watches."
        } else {
            buildString {
                append("Active session watches (${watches.size}):")
                watches.forEach { w ->
                    append('\n').append(w.id).append(" [").append(w.kind.name.lowercase(Locale.ROOT)).append("] ")
                    append(w.label)
                    w.intervalSeconds?.let { append(" every=").append(it).append('s') }
                }
            }
        }
        return ToolResult(text, structured = structured, effect = ToolEffect.NONE)
    }

    private suspend fun handleCancel(args: JsonObject, env: ToolEnv): ToolResult {
        val cancelAll = args["all"]?.jsonPrimitive?.booleanOrNull == true
        val watchId = args["watchId"]?.jsonPrimitive?.contentOrNull?.trim()?.takeIf { it.isNotEmpty() }
        return when {
            cancelAll -> {
                val count = coordinator.cancelAllForSession(env.sessionId)
                ToolResult("Cancelled $count session watch(es).", effect = ToolEffect.APPLIED)
            }
            watchId != null -> {
                val ok = coordinator.cancelWatch(env.sessionId, watchId)
                ToolResult(
                    if (ok) "Cancelled watch $watchId." else "Watch $watchId not found.",
                    isError = !ok,
                    effect = if (ok) ToolEffect.APPLIED else ToolEffect.NONE,
                )
            }
            else -> ToolResult("Action 'cancel' requires 'watchId' or all=true", isError = true, effect = ToolEffect.NONE)
        }
    }

    private fun buildAlreadyTriggeredResult(label: String, reason: String, outputText: String): ToolResult {
        val snippet = outputText.trim().takeLast(2_000)
        val structured = buildJsonObject {
            put("alreadyTriggered", true)
            put("label", label)
            put("reason", reason)
            if (snippet.isNotEmpty()) put("output", snippet)
        }
        val text = buildString {
            append("Condition already satisfied for '$label': $reason. Act on this result directly instead of sleeping.")
            if (snippet.isNotEmpty()) append("\nOutput:\n").append(snippet)
        }
        return ToolResult(text, structured = structured, effect = ToolEffect.NONE)
    }

    private fun buildRegisteredWatchResult(
        watch: SessionWakeupWatch,
        intervalSeconds: Int,
        timeoutSeconds: Int,
    ): ToolResult {
        val structured = buildJsonObject {
            put("watchId", watch.id)
            put("kind", watch.kind.name.lowercase(Locale.ROOT))
            put("label", watch.label)
            put("intervalSeconds", intervalSeconds)
            put("timeoutSeconds", timeoutSeconds)
            watch.triggerAtMs?.let { put("expiresAtMs", it) }
            put("cancelCondition", watch.cancelCondition.name.lowercase(Locale.ROOT))
        }
        val text = "Started continuous watch ${watch.id} ('${watch.label}') polling every ${intervalSeconds}s " +
            "(timeout=${timeoutSeconds}s, cancelOn=${watch.cancelCondition.name.lowercase(Locale.ROOT)}). " +
            "End your turn now to wait silently with zero LLM token usage until the condition triggers."
        return ToolResult(text, structured = structured, effect = ToolEffect.APPLIED)
    }

    private fun validateBounds(intervalSeconds: Int, timeoutSeconds: Int) {
        require(intervalSeconds in MIN_WATCH_INTERVAL_SECONDS..MAX_WATCH_INTERVAL_SECONDS) {
            "intervalSeconds must be within $MIN_WATCH_INTERVAL_SECONDS..$MAX_WATCH_INTERVAL_SECONDS"
        }
        require(timeoutSeconds in MIN_WATCH_TIMEOUT_SECONDS..MAX_WATCH_TIMEOUT_SECONDS) {
            "timeoutSeconds must be within $MIN_WATCH_TIMEOUT_SECONDS..$MAX_WATCH_TIMEOUT_SECONDS"
        }
    }

    private fun parseTriggerMode(raw: String?): WatchTriggerMode? = when (raw?.trim()?.lowercase(Locale.ROOT)) {
        null, "", "changed" -> WatchTriggerMode.CHANGED
        "matches" -> WatchTriggerMode.MATCHES
        "not_matches" -> WatchTriggerMode.NOT_MATCHES
        "error" -> WatchTriggerMode.ERROR
        else -> null
    }

    private fun parseCancelCondition(raw: String?): WakeupCancelCondition? = when (raw?.trim()?.lowercase(Locale.ROOT)) {
        null, "", "never" -> WakeupCancelCondition.NEVER
        "any_event" -> WakeupCancelCondition.ANY_EVENT
        "user_message" -> WakeupCancelCondition.USER_MESSAGE
        else -> null
    }

    private fun isDisallowedWatchTarget(toolKey: String, risk: Risk): Boolean {
        if (risk == Risk.DEVICE_CONTROL || risk == Risk.ROOT) return true
        if (toolKey in DISALLOWED_WATCH_KEYS) return true
        if (toolKey.startsWith("host/subagent")) return true
        return false
    }

    private companion object {
        val DISALLOWED_WATCH_KEYS = setOf(
            SESSION_WAKEUP_TOOL_KEY,
            SESSION_WATCH_TOOL_KEY,
            SCHEDULED_TASKS_KEY,
            "host/terminal_exec",
            "host/terminal_bg_manage",
        )
    }
}
