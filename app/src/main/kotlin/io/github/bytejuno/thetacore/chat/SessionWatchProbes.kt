package io.github.bytejuno.thetacore.chat

import io.github.bytejuno.thetacore.plugin.HostToolExecutionService
import io.github.bytejuno.thetacore.sdk.ToolContent
import io.github.bytejuno.thetacore.sdk.ToolEnv
import io.github.bytejuno.thetacore.sdk.ToolResult
import io.github.bytejuno.thetacore.web.WebFailure
import io.github.bytejuno.thetacore.web.WebHttp
import io.github.bytejuno.thetacore.web.extractWebPage
import java.util.Locale
import java.util.UUID
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

internal fun compileWatchRegex(pattern: String, ignoreCase: Boolean): Regex {
    val trimmed = pattern.trim()
    require(trimmed.isNotEmpty() && trimmed.length <= MAX_WATCH_REGEX_CHARS) {
        "Regex pattern must be non-empty and at most $MAX_WATCH_REGEX_CHARS characters"
    }
    return try {
        if (ignoreCase) Regex(trimmed, setOf(RegexOption.IGNORE_CASE)) else Regex(trimmed)
    } catch (error: Exception) {
        throw IllegalArgumentException("Invalid regex pattern: ${error.message ?: trimmed}", error)
    }
}

/**
 * Evaluates whether a probe result should wake the waiting session immediately.
 * Returns a concise reason string on trigger, or null to keep watching silently.
 */
internal fun evaluateWatchCondition(spec: SessionWatchSpec, result: WatchProbeResult): String? {
    val alsoWake = spec.alsoWakeOnRegex?.takeIf { it.isNotBlank() }
    if (alsoWake != null) {
        val hay = buildString {
            append(result.outputText)
            result.errorMessage?.takeIf { it.isNotBlank() }?.let {
                if (isNotEmpty()) append('\n')
                append(it)
            }
        }
        val rx = compileWatchRegex(alsoWake, spec.ignoreCase)
        if (rx.containsMatchIn(hay)) {
            return "Fail-fast pattern matched ($alsoWake)"
        }
    }
    return when (spec.triggerMode) {
        WatchTriggerMode.ERROR -> {
            if (result.isError) {
                "Probe returned an error" + (result.errorMessage?.takeIf { it.isNotBlank() }?.let { ": $it" } ?: "")
            } else null
        }
        WatchTriggerMode.CHANGED -> {
            if (result.isError) null
            else if (spec.baselineHash != null && canonicalWatchHash(result.outputText) != spec.baselineHash) {
                "Watched output changed from baseline"
            } else if (!spec.matchRegex.isNullOrBlank() && compileWatchRegex(spec.matchRegex, spec.ignoreCase).containsMatchIn(result.outputText)) {
                "Output matched pattern (${spec.matchRegex})"
            } else null
        }
        WatchTriggerMode.MATCHES -> {
            if (result.isError) null
            else {
                val pattern = spec.matchRegex?.takeIf { it.isNotBlank() } ?: return null
                if (compileWatchRegex(pattern, spec.ignoreCase).containsMatchIn(result.outputText)) {
                    "Output matched pattern ($pattern)"
                } else null
            }
        }
        WatchTriggerMode.NOT_MATCHES -> {
            if (result.isError) null
            else {
                val pattern = spec.matchRegex?.takeIf { it.isNotBlank() } ?: return null
                if (!compileWatchRegex(pattern, spec.ignoreCase).containsMatchIn(result.outputText)) {
                    "Output no longer matches pattern ($pattern)"
                } else null
            }
        }
    }
}

internal fun extractWatchProbeText(result: ToolResult): String = buildList {
    result.text.trim().takeIf { it.isNotEmpty() }?.let(::add)
    result.structured?.toString()?.trim()?.takeIf { it.isNotEmpty() }?.let(::add)
    result.content.filterIsInstance<ToolContent.Text>().forEach { item ->
        item.text.trim().takeIf { it.isNotEmpty() }?.let(::add)
    }
}.joinToString("\n").take(MAX_WATCH_PROBE_TEXT_CHARS)

internal fun httpWatchProbe(webHttp: WebHttp): suspend (String) -> WatchProbeResult = { url ->
    try {
        val response = withTimeout(30_000L) { webHttp.get(url) }
        val mime = response.type.substringBefore(';').trim().lowercase(Locale.ROOT)
        val text = if (mime == "text/html" || mime == "application/xhtml+xml") {
            runCatching { extractWebPage(response)["text"]?.jsonPrimitive?.contentOrNull }
                .getOrNull()
                ?.takeIf { it.isNotBlank() }
                ?: response.bytes.toString(Charsets.UTF_8)
        } else {
            response.bytes.toString(Charsets.UTF_8)
        }
        WatchProbeResult(outputText = text.take(MAX_WATCH_PROBE_TEXT_CHARS), isError = false)
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (failure: WebFailure) {
        WatchProbeResult(
            outputText = "HTTP error: ${failure.reason.name}",
            isError = true,
            errorMessage = failure.reason.name,
        )
    } catch (error: Exception) {
        WatchProbeResult(
            outputText = "HTTP error: ${error.message ?: error.javaClass.simpleName}",
            isError = true,
            errorMessage = error.message ?: error.javaClass.simpleName,
        )
    }
}

internal fun catalogToolWatchProbe(
    hostTools: suspend () -> HostToolExecutionService,
): suspend (String, String, String) -> WatchProbeResult = { sessionId, toolKey, argsJson ->
    try {
        val tool = hostTools().catalog.toolForKey(toolKey)
        if (tool == null) {
            WatchProbeResult(outputText = "", isError = true, errorMessage = "Tool unavailable: $toolKey")
        } else {
            val argsObj = Json.parseToJsonElement(argsJson).jsonObject
            val probeEnv = ToolEnv(
                runId = "watch-probe",
                sessionId = sessionId,
                callId = "watch-" + UUID.randomUUID().toString().take(8),
                unattended = false,
                onProgress = { _, _ -> },
                onApproval = { _, _ -> false },
            )
            val result = withTimeout(30_000L) { tool.call(argsObj, probeEnv) }
            val text = extractWatchProbeText(result)
            WatchProbeResult(
                outputText = text,
                isError = result.isError,
                errorMessage = if (result.isError) text.take(400) else null,
            )
        }
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (error: Exception) {
        val msg = error.message ?: error.javaClass.simpleName
        WatchProbeResult(outputText = msg, isError = true, errorMessage = msg.take(400))
    }
}
