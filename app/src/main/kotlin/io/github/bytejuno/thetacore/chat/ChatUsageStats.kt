package io.github.bytejuno.thetacore.chat

import io.github.bytejuno.thetacore.agent.protocol.TokenUsage
import java.text.NumberFormat
import java.util.Locale
import kotlin.math.roundToInt
import kotlin.math.roundToLong

internal data class ChatUsageStats(
    val lastInputTokens: Long? = null,
    val lastOutputTokens: Long? = null,
    val lastCacheReadTokens: Long? = null,
    val lastCacheWriteTokens: Long? = null,
    val lastReasoningTokens: Long? = null,
    val totalInputTokens: Long = 0L,
    val totalOutputTokens: Long = 0L,
    val totalCacheReadTokens: Long = 0L,
    val totalCacheWriteTokens: Long = 0L,
    val totalReasoningTokens: Long = 0L,
    val lastTurnDurationMs: Long? = null,
    val lastTurnTtftMs: Long? = null,
    val lastTurnDecodeMs: Long? = null,
    val lastTurnOutputTokens: Long? = null,
    val turns: Int = 0,
    val steps: Int = 0,
) {
    val contextTokens: Long?
        get() = lastInputTokens?.let { input ->
            input + (lastOutputTokens ?: 0L)
        }

    val totalTokens: Long
        get() = totalInputTokens + totalOutputTokens

    val hasTokenUsage: Boolean
        get() = lastInputTokens != null || totalTokens > 0L

    val hasPerformanceStats: Boolean
        get() = (lastTurnDurationMs ?: 0L) > 0L || lastTurnTtftMs != null || tokensPerSecond != null

    val tokensPerSecond: Double?
        get() {
            val decodeMs = lastTurnDecodeMs?.takeIf { it > 0L } ?: return null
            val out = lastTurnOutputTokens?.takeIf { it > 0L } ?: return null
            return out.toDouble() / (decodeMs.toDouble() / 1_000.0)
        }

    val cacheHitPercent: Int?
        get() {
            if (totalInputTokens <= 0L || totalCacheReadTokens <= 0L) return null
            val ratio = (totalCacheReadTokens.toDouble() / totalInputTokens.toDouble()) * 100.0
            return ratio.roundToInt().coerceIn(0, 100)
        }

    fun progress(contextWindow: Long?): Float? {
        val tokens = contextTokens ?: return null
        val window = contextWindow?.takeIf { it > 0L } ?: return null
        return (tokens.toDouble() / window.toDouble()).toFloat().coerceIn(0f, 1f)
    }

    fun recordStepUsage(usage: TokenUsage): ChatUsageStats {
        val input = usage.inputTokens?.coerceAtLeast(0L)
        val output = usage.outputTokens?.coerceAtLeast(0L)
        val cacheRead = usage.cacheReadTokens?.coerceAtLeast(0L)
        val cacheWrite = usage.cacheWriteTokens?.coerceAtLeast(0L)
        val reasoning = usage.reasoningTokens?.coerceAtLeast(0L)
        return copy(
            lastInputTokens = input ?: lastInputTokens,
            lastOutputTokens = output ?: lastOutputTokens,
            lastCacheReadTokens = cacheRead ?: lastCacheReadTokens,
            lastCacheWriteTokens = cacheWrite ?: lastCacheWriteTokens,
            lastReasoningTokens = reasoning ?: lastReasoningTokens,
            totalInputTokens = totalInputTokens + (input ?: 0L),
            totalOutputTokens = totalOutputTokens + (output ?: 0L),
            totalCacheReadTokens = totalCacheReadTokens + (cacheRead ?: 0L),
            totalCacheWriteTokens = totalCacheWriteTokens + (cacheWrite ?: 0L),
            totalReasoningTokens = totalReasoningTokens + (reasoning ?: 0L),
            steps = steps + 1,
        )
    }

    fun recordTurnTiming(
        durationMs: Long?,
        ttftMs: Long?,
        decodeMs: Long?,
        turnOutputTokens: Long?,
    ): ChatUsageStats = copy(
        lastTurnDurationMs = durationMs?.takeIf { it > 0L } ?: lastTurnDurationMs,
        lastTurnTtftMs = ttftMs?.takeIf { it > 0L } ?: lastTurnTtftMs,
        lastTurnDecodeMs = decodeMs?.takeIf { it > 0L } ?: lastTurnDecodeMs,
        lastTurnOutputTokens = turnOutputTokens?.takeIf { it > 0L } ?: lastTurnOutputTokens,
        turns = turns + 1,
    )
}

internal fun formatCompactTokens(tokens: Long, locale: Locale = Locale.ROOT): String {
    val clamped = tokens.coerceAtLeast(0L)
    return when {
        clamped >= 1_000_000L -> String.format(locale, "%.1fM", clamped / 1_000_000.0)
        clamped >= 10_000L -> String.format(locale, "%.1fk", clamped / 1_000.0)
        clamped >= 1_000L -> String.format(locale, "%.2fk", clamped / 1_000.0)
        else -> clamped.toString()
    }
}

internal fun formatExactTokens(tokens: Long, locale: Locale = Locale.getDefault()): String =
    NumberFormat.getIntegerInstance(locale).format(tokens.coerceAtLeast(0L))

internal fun formatContextSummary(tokens: Long?, window: Long?): String? {
    if (tokens == null) return null
    val used = formatCompactTokens(tokens)
    if (window == null || window <= 0L) return "$used tok"
    val pct = ((tokens.toDouble() / window.toDouble()) * 100.0).roundToInt().coerceIn(0, 999)
    return "$used / ${formatCompactTokens(window)} · $pct%"
}

internal fun formatTurnStatsPill(stats: ChatUsageStats): String? {
    if (!stats.hasPerformanceStats) return null
    val ttft = stats.lastTurnTtftMs?.let(::formatCompactDuration)
    val speed = stats.tokensPerSecond?.let { "${formatTokensPerSecond(it)} tok/s" }
    val total = stats.lastTurnDurationMs?.let(::formatCompactDuration)
    return when {
        ttft != null && speed != null -> "$ttft · $speed"
        speed != null -> speed
        total != null -> total
        ttft != null -> ttft
        else -> null
    }
}

internal fun formatCompactDuration(ms: Long): String {
    val clamped = ms.coerceAtLeast(0L)
    val seconds = clamped / 1_000.0
    if (seconds < 60.0) {
        val tenths = (seconds * 10.0).roundToLong()
        val whole = tenths / 10L
        val dec = tenths % 10L
        return if (dec == 0L) "${whole}s" else "$whole.${dec}s"
    }
    val totalSec = seconds.roundToLong()
    val min = totalSec / 60L
    val rem = totalSec % 60L
    return "${min}m${rem}s"
}

internal fun formatTokensPerSecond(tps: Double): String {
    val clamped = tps.coerceAtLeast(0.0)
    if (clamped >= 10.0) return clamped.roundToInt().toString()
    val tenths = (clamped * 10.0).roundToInt()
    val whole = tenths / 10
    val dec = tenths % 10
    return if (dec == 0) whole.toString() else "$whole.$dec"
}

internal fun formatTurnSpeedValue(tps: Double): String = "${formatTokensPerSecond(tps)} tok/s"

internal fun formatReasoningEffortLabel(level: String): String = when (level.lowercase(Locale.ROOT)) {
    "none" -> "Off"
    "minimal" -> "Minimal"
    "low" -> "Low"
    "medium" -> "Medium"
    "high" -> "High"
    "xhigh" -> "XHigh"
    "max" -> "Max"
    else -> level
}

internal fun defaultReasoningLevelsForProtocol(protocol: String, modelId: String, configured: List<String>?): List<String> {
    if (!configured.isNullOrEmpty()) return configured
    val lower = modelId.lowercase(Locale.ROOT)
    return when {
        protocol == "openai-responses" && (lower.startsWith("o1") || lower.startsWith("o3") || lower.startsWith("o4") || lower.startsWith("gpt-5")) ->
            listOf("low", "medium", "high")
        protocol == "anthropic" && (lower.contains("claude-3-7") || lower.contains("claude-4") || lower.contains("sonnet-4") || lower.contains("opus-4")) ->
            listOf("low", "medium", "high")
        protocol == "gemini" && (lower.contains("2.5") || lower.contains("gemini-3")) ->
            listOf("low", "medium", "high")
        else -> emptyList()
    }
}

internal const val PLUGIN_PROTOCOL_TAG = "plugin"

internal fun availableReasoningChoices(
    protocol: String,
    modelId: String,
    configured: List<String>?,
    currentLevel: String?,
): List<String?> {
    val levels = defaultReasoningLevelsForProtocol(protocol, modelId, configured)
    if (levels.isEmpty() && currentLevel == null) return emptyList()
    val merged = buildList<String?> {
        add(null) // off / model default
        levels.forEach { if (it !in this) add(it) }
        if (currentLevel != null && currentLevel !in this) add(currentLevel)
    }
    return if (merged.size > 1) merged else emptyList()
}
