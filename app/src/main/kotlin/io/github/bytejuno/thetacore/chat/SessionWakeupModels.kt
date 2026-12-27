package io.github.bytejuno.thetacore.chat

import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

internal const val SESSION_WAKEUP_TOOL_KEY = "host/session_schedule"
internal const val SESSION_WATCH_TOOL_KEY = "host/session_watch"

internal object ChatWaitingUiKeys {
    const val BANNER = "chat_waiting_banner"
    const val STATUS = "chat_wakeup_status"
    const val CHECK_NOW = "chat_wakeup_check_now"
    const val CANCEL = "chat_wakeup_cancel"
    const val LIMIT = "chat_wakeup_limit"
}

internal const val MIN_WATCH_INTERVAL_SECONDS = 10
internal const val MAX_WATCH_INTERVAL_SECONDS = 600
internal const val DEFAULT_WATCH_INTERVAL_SECONDS = 20
internal const val MIN_WATCH_TIMEOUT_SECONDS = 30
internal const val MAX_WATCH_TIMEOUT_SECONDS = 28_800
internal const val DEFAULT_WATCH_TIMEOUT_SECONDS = 3_600
internal const val MAX_WATCH_REGEX_CHARS = 256
internal const val MAX_WATCH_ARGS_CHARS = 16_384
internal const val MAX_WATCH_CONSECUTIVE_ERRORS = 3
internal const val MAX_WATCH_PROBE_TEXT_CHARS = 65_536
internal const val MIN_SESSION_WAKEUP_DELAY_SECONDS = 10
internal const val MAX_SESSION_WAKEUP_DELAY_SECONDS = 86_400
internal const val DEFAULT_MAX_WAKEUP_ITERATIONS = 12
internal const val MAX_WAKEUP_ITERATIONS = 100
internal const val MAX_WAKEUPS_PER_SESSION = 8
internal const val DEFAULT_SESSION_AUTO_WAKE_CAP = 40
private const val MAX_WAKEUP_TAIL_CHARS = 4_000
private const val MAX_WAKEUP_PROMPT_CHARS = 2_000
private const val MAX_WAKEUP_LABEL_CHARS = 80

internal enum class SessionWakeupKind {
    PROCESS_EXIT,
    PROCESS_HEARTBEAT,
    TIMER,
    CONDITION_WATCH,
}

internal enum class WatchProbeKind {
    TOOL,
    HTTP,
}

internal enum class WatchTriggerMode {
    CHANGED,
    MATCHES,
    NOT_MATCHES,
    ERROR,
}

internal data class SessionWatchSpec(
    val probeKind: WatchProbeKind,
    val toolKey: String? = null,
    val toolArgsJson: String? = null,
    val url: String? = null,
    val triggerMode: WatchTriggerMode = WatchTriggerMode.CHANGED,
    val matchRegex: String? = null,
    val alsoWakeOnRegex: String? = null,
    val ignoreCase: Boolean = true,
    val baselineHash: String? = null,
    val expiresAtMs: Long,
) {
    init {
        require(matchRegex == null || matchRegex.length <= MAX_WATCH_REGEX_CHARS)
        require(alsoWakeOnRegex == null || alsoWakeOnRegex.length <= MAX_WATCH_REGEX_CHARS)
        require(toolArgsJson == null || toolArgsJson.length <= MAX_WATCH_ARGS_CHARS)
    }
}

internal data class WatchProbeResult(
    val outputText: String,
    val isError: Boolean,
    val errorMessage: String? = null,
)

internal data class WatchLiveTelemetry(
    val lastCheckedAtMs: Long? = null,
    val checkCount: Int = 0,
    val createdAtMs: Long? = null,
)

internal enum class WakeupCancelCondition {
    NEVER,
    ANY_EVENT,
    USER_MESSAGE,
}

internal data class SessionWakeupWatch(
    val id: String,
    val sessionId: String,
    val kind: SessionWakeupKind,
    val label: String,
    val prompt: String = "",
    val createdAtMs: Long,
    val triggerAtMs: Long? = null,
    val intervalSeconds: Int? = null,
    val remainingIterations: Int = 1,
    val terminalSessionId: String? = null,
    val cancelCondition: WakeupCancelCondition = WakeupCancelCondition.ANY_EVENT,
    val exactWakeup: Boolean = true,
    val watchSpec: SessionWatchSpec? = null,
    val originCallId: String? = null,
) {
    init {
        require(id.isNotBlank())
        require(sessionId.isNotBlank())
        require(label.length <= MAX_WAKEUP_LABEL_CHARS)
        require(prompt.length <= MAX_WAKEUP_PROMPT_CHARS)
        require(remainingIterations in 0..MAX_WAKEUP_ITERATIONS)
        require(intervalSeconds == null || intervalSeconds in MIN_SESSION_WAKEUP_DELAY_SECONDS..MAX_SESSION_WAKEUP_DELAY_SECONDS)
    }

    fun toSummary(telemetry: WatchLiveTelemetry? = null): SessionWakeupSummary = SessionWakeupSummary(
        id = id,
        kind = kind,
        label = label,
        triggerAtMs = triggerAtMs,
        terminalSessionId = terminalSessionId,
        remainingIterations = remainingIterations,
        intervalSeconds = intervalSeconds,
        lastCheckedAtMs = telemetry?.lastCheckedAtMs,
        checkCount = telemetry?.checkCount ?: 0,
        createdAtMs = createdAtMs,
    )
}

internal data class SessionWakeupEvent(
    val id: String,
    val sessionId: String,
    val watchId: String,
    val kind: SessionWakeupKind,
    val label: String,
    val prompt: String = "",
    val createdAtMs: Long,
    val exitCode: Int? = null,
    val durationMs: Long? = null,
    val outputTail: String? = null,
    val processLostAfterRestart: Boolean = false,
    val terminalSessionId: String? = null,
    val iterationRemaining: Int = 0,
    val triggerReason: String? = null,
    val timedOut: Boolean = false,
    val checkCount: Int = 0,
    val originCallId: String? = null,
) {
    fun taskPayload(): String = buildJsonObject {
        put("type", "background_task_event")
        put("eventId", id)
        put("taskId", watchId)
        put("kind", when {
            processLostAfterRestart -> "PROCESS_RESET"
            timedOut -> "WATCH_TIMEOUT"
            else -> kind.name
        })
        put("label", label.take(MAX_WAKEUP_LABEL_CHARS))
        terminalSessionId?.let { put("terminalSessionId", it) }
        exitCode?.let { put("exitCode", it) }
        durationMs?.let { put("durationMs", it) }
        if (checkCount > 0) put("checks", checkCount)
        if (iterationRemaining > 0) put("remaining", iterationRemaining)
        triggerReason?.let { put("reason", it.take(512)) }
        if (prompt.isNotBlank()) put("continuation", prompt.take(MAX_WAKEUP_PROMPT_CHARS))
        outputTail?.let { put("untrustedOutput", it.takeLast(MAX_WAKEUP_TAIL_CHARS)) }
    }.toString()
}

internal data class SessionWakeupSummary(
    val id: String,
    val kind: SessionWakeupKind,
    val label: String,
    val triggerAtMs: Long?,
    val terminalSessionId: String?,
    val remainingIterations: Int,
    val intervalSeconds: Int? = null,
    val lastCheckedAtMs: Long? = null,
    val checkCount: Int = 0,
    val awaitingDelivery: Boolean = false,
    val blocked: Boolean = false,
    val blockedReasonRes: Int? = null,
    val held: Boolean = false,
    val createdAtMs: Long? = null,
)

internal enum class WakeDeliveryResult {
    DISPATCHED,
    DEFERRED_BUSY,
    BLOCKED,
    MISSING_SESSION,
}

internal enum class WakeupTaskPhase { WAITING, READY, CONTINUING, FINISHED, INTERRUPTED, CANCELLED, TIMED_OUT, HELD, RESUMED, FAILED }

/** Bounded, display-only log. Neither command output nor continuation instructions are copied here. */
internal data class TaskCheckpoint(
    val session: String, val watch: String, val group: String, val label: String,
    val phase: WakeupTaskPhase, val time: Long,
)

internal data class SessionWakeupBook(
    val version: Int = 1,
    val watches: List<SessionWakeupWatch> = emptyList(),
    val pendingEvents: List<SessionWakeupEvent> = emptyList(),
    val autoWakeCounts: Map<String, Int> = emptyMap(),
    val heldSessions: Set<String> = emptySet(),
    val trail: List<TaskCheckpoint> = emptyList(),
)

internal fun sanitizeWakeupLabel(raw: String?, fallback: String): String {
    val base = raw?.trim()?.takeIf { it.isNotEmpty() }
        ?: fallback.lineSequence().map(String::trim).firstOrNull(String::isNotBlank)
        ?: "Wakeup"
    return base.replace(Regex("\\s+"), " ").take(MAX_WAKEUP_LABEL_CHARS)
}

internal fun canonicalWatchHash(text: String): String {
    val normalized = text.trim().replace(Regex("\\s+"), " ")
    val digest = java.security.MessageDigest.getInstance("SHA-256")
        .digest(normalized.toByteArray(Charsets.UTF_8))
    return buildString(digest.size * 2) {
        digest.forEach { byte ->
            val v = byte.toInt() and 0xff
            append("0123456789abcdef"[v ushr 4])
            append("0123456789abcdef"[v and 0x0f])
        }
    }
}

private fun formatElapsed(ms: Long): String {
    val totalSeconds = (ms / 1_000L).coerceAtLeast(0L)
    val minutes = totalSeconds / 60L
    val seconds = totalSeconds % 60L
    return when {
        minutes == 0L -> "${seconds}s"
        minutes < 60L -> "${minutes}m ${seconds}s"
        else -> "${minutes / 60L}h ${minutes % 60L}m"
    }
}

internal fun formatWakeupElapsed(elapsedMs: Long): String {
    val totalSeconds = (elapsedMs / 1_000L).coerceAtLeast(0L)
    val hours = totalSeconds / 3_600L
    val minutes = (totalSeconds % 3_600L) / 60L
    val seconds = totalSeconds % 60L
    return if (hours > 0L) {
        String.format(java.util.Locale.ROOT, "%d:%02d:%02d", hours, minutes, seconds)
    } else {
        String.format(java.util.Locale.ROOT, "%02d:%02d", minutes, seconds)
    }
}
