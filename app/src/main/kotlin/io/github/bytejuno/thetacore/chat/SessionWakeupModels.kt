package io.github.bytejuno.thetacore.chat

internal const val SESSION_WAKEUP_TOOL_KEY = "host/session_schedule"

internal object ChatWaitingUiKeys {
    const val BANNER = "chat_waiting_banner"
    const val CHECK_NOW = "chat_wakeup_check_now"
    const val CANCEL = "chat_wakeup_cancel"
    const val LIMIT = "chat_wakeup_limit"
}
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
}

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
) {
    init {
        require(id.isNotBlank())
        require(sessionId.isNotBlank())
        require(label.length <= MAX_WAKEUP_LABEL_CHARS)
        require(prompt.length <= MAX_WAKEUP_PROMPT_CHARS)
        require(remainingIterations in 0..MAX_WAKEUP_ITERATIONS)
        require(intervalSeconds == null || intervalSeconds in MIN_SESSION_WAKEUP_DELAY_SECONDS..MAX_SESSION_WAKEUP_DELAY_SECONDS)
    }

    fun toSummary(): SessionWakeupSummary = SessionWakeupSummary(
        id = id,
        kind = kind,
        label = label,
        triggerAtMs = triggerAtMs,
        terminalSessionId = terminalSessionId,
        remainingIterations = remainingIterations,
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
) {
    fun formatAsWakeupMessage(): String = buildString {
        append("[Session Wakeup · ")
        append(
            when {
                processLostAfterRestart -> "PROCESS_RESET"
                else -> kind.name
            },
        )
        append("] ")
        append(label)
        append('\n')
        when {
            processLostAfterRestart -> {
                append("The app restarted while waiting on background terminal session ")
                append(terminalSessionId ?: "unknown")
                append(". Verify the live status of any external PR, CI run, or build before continuing.")
            }
            kind == SessionWakeupKind.PROCESS_EXIT -> {
                append("Background terminal session ")
                append(terminalSessionId ?: "unknown")
                append(" exited with code ")
                append(exitCode ?: "unknown")
                durationMs?.let { ms ->
                    append(" after ")
                    append(formatElapsed(ms))
                }
                append('.')
            }
            kind == SessionWakeupKind.PROCESS_HEARTBEAT -> {
                append("Background terminal session ")
                append(terminalSessionId ?: "unknown")
                append(" is still running.")
            }
            kind == SessionWakeupKind.TIMER -> {
                append("Scheduled session wakeup triggered.")
                if (iterationRemaining > 0) {
                    append(" Remaining scheduled checks: ")
                    append(iterationRemaining)
                    append('.')
                }
            }
        }
        val trimmedPrompt = prompt.trim()
        if (trimmedPrompt.isNotEmpty()) {
            append("\nNote: ").append(trimmedPrompt.take(MAX_WAKEUP_PROMPT_CHARS))
        }
        val tail = outputTail?.trim()?.takeIf { it.isNotEmpty() }?.takeLast(MAX_WAKEUP_TAIL_CHARS)
        if (tail != null) {
            append("\nRecent output:\n```\n").append(tail).append("\n```")
        }
    }
}

internal data class SessionWakeupSummary(
    val id: String,
    val kind: SessionWakeupKind,
    val label: String,
    val triggerAtMs: Long?,
    val terminalSessionId: String?,
    val remainingIterations: Int,
)

internal enum class WakeDeliveryResult {
    DISPATCHED,
    DEFERRED_BUSY,
    BLOCKED,
    MISSING_SESSION,
}

internal data class SessionWakeupBook(
    val version: Int = 1,
    val watches: List<SessionWakeupWatch> = emptyList(),
    val pendingEvents: List<SessionWakeupEvent> = emptyList(),
    val autoWakeCounts: Map<String, Int> = emptyMap(),
)

internal fun sanitizeWakeupLabel(raw: String?, fallback: String): String {
    val base = raw?.trim()?.takeIf { it.isNotEmpty() }
        ?: fallback.lineSequence().map(String::trim).firstOrNull(String::isNotBlank)
        ?: "Wakeup"
    return base.replace(Regex("\\s+"), " ").take(MAX_WAKEUP_LABEL_CHARS)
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
