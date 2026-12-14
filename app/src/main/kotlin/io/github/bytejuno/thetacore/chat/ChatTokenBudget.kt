package io.github.bytejuno.thetacore.chat

import io.github.bytejuno.thetacore.agent.protocol.ChatRequest
import io.github.bytejuno.thetacore.agent.protocol.ContentPart

/** Fallback summary chunking window when auto-compaction is enabled on a model with an unknown window. */
internal const val DEFAULT_AUTO_SUMMARY_WINDOW_TOKENS = 128_000L

/** A saved session limit can constrain a larger model, never expand a smaller one. */
internal fun effectiveChatWindow(saved: Long?, model: Long?): Long? = when {
    saved == null -> model
    model == null -> saved
    else -> minOf(saved, model)
}

private const val TOKEN_ESTIMATE_OVERHEAD = 256L
private const val BYTES_PER_TOKEN_ESTIMATE = 3L
private const val OPAQUE_REPLAY_WEIGHT_DIVISOR = 16L

/**
 * Monotonic token estimator derived from the provider's wire byte estimator.
 *
 * Raw UTF-8 JSON bytes overestimate real BPE tokens by ~3-4x, and opaque encrypted reasoning
 * replay payloads (such as OpenAI Responses `reasoning.encrypted_content`) can add hundreds of
 * kilobytes of ciphertext that are not billed 1:1 as input tokens. Discounting opaque reasoning
 * replay ciphertext and converting UTF-8 bytes at ~3 bytes/token keeps admission conservative
 * while preventing premature budget pauses on long multi-step runs.
 */
internal fun estimateChatRequestTokens(
    candidate: ChatRequest,
    estimateRequestBytes: (ChatRequest) -> Long,
): Long? {
    val rawBytes = try {
        estimateRequestBytes(candidate)
    } catch (_: IllegalArgumentException) {
        return null
    }
    var opaqueReplayBytes = 0L
    for (message in candidate.messages) {
        for (part in message.parts) {
            if (part is ContentPart.Reasoning) {
                val payload = part.replay?.payload ?: continue
                opaqueReplayBytes += payload.toByteArray(Charsets.UTF_8).size.toLong()
            }
        }
    }
    val nonReplayBytes = (rawBytes - opaqueReplayBytes).coerceAtLeast(0L)
    val weightedReplayBytes = if (opaqueReplayBytes == 0L) 0L else (opaqueReplayBytes + OPAQUE_REPLAY_WEIGHT_DIVISOR - 1L) / OPAQUE_REPLAY_WEIGHT_DIVISOR
    val effectiveBytes = nonReplayBytes + weightedReplayBytes
    return TOKEN_ESTIMATE_OVERHEAD + (effectiveBytes + BYTES_PER_TOKEN_ESTIMATE - 1L) / BYTES_PER_TOKEN_ESTIMATE
}

/** Cap the independent summary request by both the window and a user-selected output ceiling. */
internal fun summaryOutputLimit(window: Long, explicit: Int?): Int {
    val tier = when {
        window >= 512_000 -> 16_384
        window >= 128_000 -> 8_192
        window >= 32_000 -> 4_096
        else -> 2_048
    }
    return minOf(tier, explicit ?: tier, (window / 4).coerceIn(1L, Int.MAX_VALUE.toLong()).toInt())
}
