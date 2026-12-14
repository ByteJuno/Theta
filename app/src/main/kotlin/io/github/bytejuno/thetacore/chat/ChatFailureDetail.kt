package io.github.bytejuno.thetacore.chat

import io.github.bytejuno.thetacore.R
import io.github.bytejuno.thetacore.agent.protocol.ModelError
import io.github.bytejuno.thetacore.agent.protocol.ModelErrorCode
import io.github.bytejuno.thetacore.agent.run.CheckpointSettingsChangedException
import io.github.bytejuno.thetacore.agent.run.RunResult
import io.github.bytejuno.thetacore.agent.run.RunState
import io.github.bytejuno.thetacore.agent.run.UnchangedBudgetReadmissionException
import io.github.bytejuno.thetacore.provider.ProviderSettingsException

internal enum class FailureSource { MODEL, MEMORY, OPERATION }

internal data class ChatFailureDetail(
    val code: ModelErrorCode? = null,
    val httpStatus: Int? = null,
    val param: String? = null,
    val retryAfterMs: Long? = null,
    val detail: String? = null,
    val source: FailureSource = FailureSource.MODEL,
) {
    companion object {
        fun fromModelError(error: ModelError): ChatFailureDetail = ChatFailureDetail(
            code = error.code,
            httpStatus = error.httpStatus,
            param = error.param,
            retryAfterMs = error.retryAfterMs,
            detail = error.detail?.takeIf { it.isNotBlank() },
            source = FailureSource.MODEL,
        )

        fun fromMemoryRejection(rejection: io.github.bytejuno.thetacore.agent.run.RequestMemoryRejection): ChatFailureDetail =
            ChatFailureDetail(
                detail = rejection.summary(),
                source = FailureSource.MEMORY,
            )

        fun fromLocalException(error: Exception): ChatFailureDetail = when (error) {
            is ProviderSettingsException -> ChatFailureDetail(
                detail = when (error.failure) {
                    ProviderSettingsException.Failure.NOT_CONFIGURED -> "No active model provider configured"
                    ProviderSettingsException.Failure.DECRYPT_FAILED -> "Stored provider credentials could not be decrypted"
                    ProviderSettingsException.Failure.INVALID_DATA -> "Saved provider settings are invalid or corrupted"
                    ProviderSettingsException.Failure.READ_FAILED -> "Failed to read provider settings from storage"
                    ProviderSettingsException.Failure.WRITE_FAILED -> "Failed to save provider settings to storage"
                    ProviderSettingsException.Failure.ENDPOINT_CHANGED -> "Provider endpoint changed; re-enter API key to confirm"
                    ProviderSettingsException.Failure.RECOVERED -> "Provider settings were recovered from backup"
                },
                source = FailureSource.OPERATION,
            )
            is CheckpointSettingsChangedException -> ChatFailureDetail(
                detail = "Model or settings changed since the saved checkpoint was created",
                source = FailureSource.OPERATION,
            )
            is UnchangedBudgetReadmissionException -> ChatFailureDetail(
                detail = "Increase the context window or enable summary compaction before retrying",
                source = FailureSource.OPERATION,
            )
            is ChatTaskPresenceException -> ChatFailureDetail(
                detail = "Foreground background-task service did not start within timeout",
                source = FailureSource.OPERATION,
            )
            else -> ChatFailureDetail(
                detail = error.javaClass.simpleName,
                source = FailureSource.OPERATION,
            )
        }
    }
}

/**
 * Resolves a clear, actionable localized error title for the unified error/recovery card
 * without falsely blaming tool-calling for auth, quota, timeout, rate-limit or network failures.
 */
internal fun failureTitleRes(
    result: RunResult?,
    detail: ChatFailureDetail?,
    errorRes: Int?,
): Int {
    if (errorRes != null && (result == null || result.state == RunState.COMPLETED || detail?.source == FailureSource.OPERATION)) {
        return errorRes
    }
    if (result?.serverExecutionUnknown == true) return R.string.chat_pause_reconcile
    if (result != null && result.state != RunState.COMPLETED &&
        result.reason.startsWith("Request memory budget exceeded")) {
        return R.string.chat_err_memory_budget
    }
    val outcome = result?.let(::chatOutcome)
    if (outcome == R.string.chat_protocol_call || outcome == R.string.chat_protocol_end || outcome == R.string.chat_protocol_generic) {
        return outcome
    }
    val code = detail?.code ?: result?.reason?.let(::parseModelErrorCodeFromReason)
    if (code != null && result?.state != RunState.COMPLETED) {
        return when (code) {
            ModelErrorCode.AUTH -> R.string.chat_err_auth
            ModelErrorCode.QUOTA -> R.string.chat_err_quota
            ModelErrorCode.RATE_LIMIT -> R.string.chat_err_rate_limit
            ModelErrorCode.OVERLOADED -> R.string.chat_err_overloaded
            ModelErrorCode.SERVER -> R.string.chat_err_server
            ModelErrorCode.NETWORK -> R.string.chat_err_network
            ModelErrorCode.TIMEOUT -> R.string.chat_err_timeout
            ModelErrorCode.CONTEXT_TOO_LONG -> R.string.chat_context_exceeded_short
            ModelErrorCode.UNSUPPORTED_PARAMETER -> R.string.chat_err_unsupported_param
            ModelErrorCode.INVALID_REQUEST -> R.string.chat_err_invalid_request
            ModelErrorCode.MODEL_NOT_FOUND -> R.string.chat_err_model_not_found
            ModelErrorCode.CONTENT_BLOCKED -> R.string.chat_err_content_blocked
            ModelErrorCode.PROTOCOL -> R.string.chat_protocol_generic
            ModelErrorCode.UNKNOWN -> R.string.chat_request_failed_short
        }
    }
    if (outcome != null) {
        return when (outcome) {
            R.string.chat_model_failed -> R.string.chat_request_failed_short
            R.string.chat_pause_context -> R.string.chat_context_exceeded_short
            else -> outcome
        }
    }
    return errorRes ?: R.string.checkpoint_title
}

internal fun parseModelErrorCodeFromReason(reason: String): ModelErrorCode? {
    if (!reason.startsWith("Model error: ")) return null
    val raw = reason.removePrefix("Model error: ").substringBefore(':').substringBefore(';').trim()
    return ModelErrorCode.entries.firstOrNull { it.name == raw }
}

internal fun failureBadgeText(detail: ChatFailureDetail?, result: RunResult?): String? {
    val parts = buildList {
        detail?.httpStatus?.let { add("HTTP $it") }
        val code = detail?.code ?: result?.reason?.let(::parseModelErrorCodeFromReason)
        code?.let { add(it.name) }
        if (code == null && detail?.httpStatus == null &&
            result?.reason?.startsWith("Request memory budget exceeded") == true) {
            add("MEMORY_BUDGET")
        }
        detail?.param?.takeIf { it.isNotBlank() }?.let { add("param=$it") }
        detail?.retryAfterMs?.takeIf { it >= 1000L }?.let { ms ->
            val secs = (ms + 999L) / 1000L
            add("retry ${secs}s")
        }
    }
    return parts.takeIf { it.isNotEmpty() }?.joinToString(" · ")
}

internal fun shouldOfferModelSwitch(result: RunResult?, detail: ChatFailureDetail?): Boolean {
    val code = detail?.code ?: result?.reason?.let(::parseModelErrorCodeFromReason)
    if (code in setOf(
            ModelErrorCode.AUTH,
            ModelErrorCode.QUOTA,
            ModelErrorCode.MODEL_NOT_FOUND,
            ModelErrorCode.UNSUPPORTED_PARAMETER,
            ModelErrorCode.PROTOCOL,
            ModelErrorCode.CONTEXT_TOO_LONG,
            ModelErrorCode.OVERLOADED,
        )
    ) return true
    val outcome = result?.let(::chatOutcome)
    return outcome in setOf(
        R.string.chat_protocol_generic,
        R.string.chat_protocol_call,
        R.string.chat_protocol_end,
        R.string.chat_pause_context,
        R.string.chat_model_failed,
    )
}

internal fun shouldOfferCompaction(result: RunResult?, detail: ChatFailureDetail?): Boolean {
    val code = detail?.code ?: result?.reason?.let(::parseModelErrorCodeFromReason)
    if (code == ModelErrorCode.CONTEXT_TOO_LONG) return true
    return result?.let(::chatOutcome) == R.string.chat_pause_context
}

internal fun formatCopyableErrorReport(
    title: String,
    badge: String?,
    detail: String?,
    diagnostic: String?,
): String = buildString {
    append(title)
    if (!badge.isNullOrBlank()) {
        append("\n")
        append(badge)
    }
    if (!detail.isNullOrBlank()) {
        append("\n")
        append(detail)
    }
    if (!diagnostic.isNullOrBlank()) {
        append("\n")
        append(diagnostic)
    }
}
