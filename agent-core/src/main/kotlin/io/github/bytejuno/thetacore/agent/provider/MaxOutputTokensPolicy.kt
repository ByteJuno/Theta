package io.github.bytejuno.thetacore.agent.provider

import kotlin.math.ceil
import kotlin.math.max
import kotlin.math.min

/**
 * Computes a safe outbound `maxOutputTokens` without mutating `ChatRequest` settings baked into
 * `ContextCheckpoint.settingsKey`.
 *
 * Applies:
 * 1. Half-window guard when requested output >= context window (`window / 2`).
 * 2. Context-room clamping against estimated input tokens with safety margin (`max(4096, ceil(input * 0.15))`),
 *    while preserving a reasonable output floor (`min(1024, capped)`).
 */
object MaxOutputTokensPolicy {
    private const val MIN_MARGIN_TOKENS = 4_096L
    private const val MARGIN_RATIO = 0.15
    private const val DEFAULT_OUTPUT_FLOOR = 1_024L
    private const val CHARS_PER_TOKEN_ESTIMATE = 4L

    fun resolveOutboundMaxOutputTokens(
        requestedMaxTokens: Int?,
        contextWindow: Long?,
        estimatedInputChars: Long,
        minFloor: Int = 1,
    ): Int? {
        val raw = requestedMaxTokens ?: return null
        val safeFloor = minFloor.coerceAtLeast(1)
        val clampedRaw = raw.coerceAtLeast(safeFloor)
        val window = contextWindow?.takeIf { it > 0L } ?: return clampedRaw
        val capped = if (clampedRaw.toLong() >= window) {
            max(safeFloor.toLong(), window / 2L)
        } else {
            clampedRaw.toLong()
        }
        val estimatedInputTokens = max(0L, estimatedInputChars / CHARS_PER_TOKEN_ESTIMATE)
        val ratioMargin = max(MIN_MARGIN_TOKENS, ceil(estimatedInputTokens * MARGIN_RATIO).toLong())
        var room = window - estimatedInputTokens - ratioMargin
        if (room < 32_768L) {
            room = max(room, window - estimatedInputTokens - MIN_MARGIN_TOKENS)
        }
        val floor = min(DEFAULT_OUTPUT_FLOOR, capped)
        val resolved = min(capped, max(floor, room)).coerceAtLeast(safeFloor.toLong())
        return resolved.coerceAtMost(Int.MAX_VALUE.toLong()).toInt()
    }
}
