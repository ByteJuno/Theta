package io.github.bytejuno.thetacore.chat

import io.github.bytejuno.thetacore.provider.availableChatModel
import io.github.bytejuno.thetacore.provider.inferKnownContextWindow
import io.github.bytejuno.thetacore.agent.protocol.ModelEvent
import io.github.bytejuno.thetacore.agent.protocol.TokenUsage
import io.github.bytejuno.thetacore.agent.run.RequestUsage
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
    val lastTurnModelMs: Long? = null,
    val lastTurnRequests: Int = 0,
    val turns: Int = 0,
    val steps: Int = 0,
) {
    val contextTokens: Long?
        get() = lastInputTokens?.let { input ->
            input.plusTokens(lastOutputTokens)
        }

    val totalTokens: Long
        get() = totalInputTokens.plusTokens(totalOutputTokens)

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

    /** Keep the context tied to one request. Never mix a previous output with a new input. */
    fun withRequests(requests: List<RequestUsage>): ChatUsageStats {
        val latest = requests.firstOrNull { it.kept }?.usage
        val reported = requests.mapNotNull { it.usage }
        fun sum(field: (TokenUsage) -> Long?) = reported.fold(0L) { total, item -> total.plusTokens(field(item)) }
        return copy(
            lastInputTokens = latest?.inputTokens?.coerceAtLeast(0L),
            lastOutputTokens = latest?.outputTokens?.coerceAtLeast(0L),
            lastCacheReadTokens = latest?.cacheReadTokens?.coerceAtLeast(0L),
            lastCacheWriteTokens = latest?.cacheWriteTokens?.coerceAtLeast(0L),
            lastReasoningTokens = latest?.reasoningTokens?.coerceAtLeast(0L),
            totalInputTokens = sum { it.inputTokens },
            totalOutputTokens = sum { it.outputTokens },
            totalCacheReadTokens = sum { it.cacheReadTokens },
            totalCacheWriteTokens = sum { it.cacheWriteTokens },
            totalReasoningTokens = sum { it.reasoningTokens },
            steps = reported.size,
        )
    }

    fun recordTurnTiming(
        durationMs: Long?,
        ttftMs: Long?,
        decodeMs: Long?,
        turnOutputTokens: Long?,
    ): ChatUsageStats = copy(
        lastTurnDurationMs = durationMs?.takeIf { it > 0L },
        lastTurnTtftMs = ttftMs?.takeIf { it >= 0L },
        lastTurnDecodeMs = decodeMs?.takeIf { it > 0L },
        lastTurnOutputTokens = turnOutputTokens?.takeIf { it > 0L },
        turns = turns + 1,
    )
}

private fun Long.plusTokens(tokens: Long?) = this + (tokens ?: 0L).coerceIn(0L, Long.MAX_VALUE - this)

/** AgentRunLoop delivers requests serially. Only a terminal event commits a usage snapshot.
 * Time between calls (tools, approvals and prefill of the next call) never counts as decoding. */
internal class ChatModelTiming(private val turnStart: Long) {
    private var started: Long? = null
    private var first: Long? = null
    private var firstInTurn: Long? = null
    private var output: Long? = null
    private var decodeMs = 0L
    private var modelMs = 0L
    private var tokens = 0L
    private var requests = 0

    fun start(now: Long) {
        started = now
        first = null
        output = null
    }

    fun observe(event: ModelEvent, now: Long) {
        val start = started ?: return
        when (event) {
            is ModelEvent.Usage -> output = event.usage.outputTokens
            is ModelEvent.Finished, is ModelEvent.Failed -> {
                started = null
                requests++
                modelMs += (now - start).coerceAtLeast(0L)
                val count = output ?: return
                val began = first ?: return
                // Buffered responses can deliver every token and finish within one frame.
                // Keep the usage, but do not infer a generation rate from a network flush.
                if (count > 0 && now - began >= 50L) {
                    decodeMs += now - began
                    tokens = tokens.plusTokens(count)
                }
            }
            else -> if (first == null && (event is ModelEvent.TextDelta && event.text.isNotEmpty() ||
                event is ModelEvent.ReasoningDelta && event.text.isNotEmpty() || event is ModelEvent.ToolCallStart)) {
                first = now
                if (firstInTurn == null) firstInTurn = now
            }
        }
    }

    fun finish(previous: ChatUsageStats, now: Long) = previous.recordTurnTiming(
        (now - turnStart).coerceAtLeast(1L), firstInTurn?.let { (it - turnStart).coerceAtLeast(0L) },
        decodeMs, tokens,
    ).copy(lastTurnModelMs = modelMs.takeIf { it > 0L }, lastTurnRequests = requests)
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

internal const val CONTEXT_WARNING_RATIO = .75f

// The composer and inspector must use the same request, fallback window and compaction rules.
internal val ChatState.contextStats: ChatUsageStats
    get() = if (requests.items.isEmpty() && usageStats.lastInputTokens == null && lastInputTokens != null)
        usageStats.copy(lastInputTokens = lastInputTokens) else usageStats

internal val ChatUiSnapshot.contextWindow: Long?
    get() = chat.contextWindowTokens ?: models.catalog.availableChatModel()?.let {
        it.contextWindow?.toLong() ?: inferKnownContextWindow(it.modelId)?.toLong()
    }

internal val ChatState.canCompactContext: Boolean
    get() = !active && !pending && !loading && !compacting && messages.size >= 2

internal fun formatContextSummary(tokens: Long?, window: Long?): String? {
    if (tokens == null) return null
    val used = formatCompactTokens(tokens)
    if (window == null || window <= 0L) return "$used tok"
    val pct = ((tokens.toDouble() / window.toDouble()) * 100.0).roundToInt().coerceIn(0, 999)
    return "$used / ${formatCompactTokens(window)} · $pct%"
}

internal fun turnStatsLabels(stats: ChatUsageStats): List<String> {
    if (!stats.hasPerformanceStats) return emptyList()
    val elapsed = (stats.lastTurnDurationMs ?: stats.lastTurnTtftMs)?.let(::formatCompactDuration)
    val speed = stats.tokensPerSecond?.let { "${formatTokensPerSecond(it)} tok/s" }
    val output = stats.lastTurnOutputTokens?.takeIf { it > 0 }?.let { "${formatCompactTokens(it)} tok" }
    val fields = listOfNotNull(elapsed, speed, output)
    return (fields.size downTo 1).map { fields.take(it).joinToString(" · ") }
}

internal fun formatTurnStatsPill(stats: ChatUsageStats): String? = turnStatsLabels(stats).firstOrNull()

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

private val CANONICAL_REASONING_RANK = listOf("none", "minimal", "low", "medium", "high", "xhigh", "max")

internal fun canonicalSortReasoningLevels(levels: Collection<String>): List<String> {
    val distinct = levels.map { it.trim() }.filter { it.isNotEmpty() }.distinct()
    val known = CANONICAL_REASONING_RANK.filter { rank -> distinct.any { it.equals(rank, ignoreCase = true) } }
    val custom = distinct.filter { item -> CANONICAL_REASONING_RANK.none { it.equals(item, ignoreCase = true) } }
    return known + custom
}

internal fun defaultReasoningLevelsForProtocol(protocol: String, modelId: String, configured: List<String>?): List<String> {
    if (configured != null) return canonicalSortReasoningLevels(configured)
    val lower = modelId.substringAfterLast('/').lowercase(Locale.ROOT)
    return when {
        protocol == "anthropic" && (lower.contains("claude-3-7") || lower.contains("claude-3.7") ||
            lower.contains("claude-4") || lower.contains("sonnet-4") || lower.contains("opus-4") || lower.contains("haiku-4")) ->
            listOf("low", "medium", "high", "max")
        protocol == "gemini" && (lower.contains("2.5") || lower.contains("gemini-3") || lower.contains("gemini-4")) ->
            listOf("minimal", "low", "medium", "high")
        protocol in setOf("openai-responses", "openai-chat", PLUGIN_PROTOCOL_TAG) && (
            lower.startsWith("o1") || lower.startsWith("o3") || lower.startsWith("o4") ||
                lower.contains("gpt-5") || lower.contains("gpt-6") || lower.contains("codex")
            ) -> listOf("low", "medium", "high", "xhigh")
        protocol in setOf("openai-responses", "openai-chat", PLUGIN_PROTOCOL_TAG) && (
            lower.contains("claude-3-7") || lower.contains("claude-3.7") ||
                lower.contains("claude-4") || lower.contains("sonnet-4") || lower.contains("opus-4") ||
                lower.contains("gemini-2.5") || lower.contains("gemini-3") || lower.contains("gemini-4") ||
                lower.contains("deepseek-r1") || lower.contains("deepseek-reasoner") ||
                lower.contains("qwq") || lower.contains("qwen3") || lower.contains("qwen-3") ||
                lower.contains("grok-3") || lower.contains("grok-4") ||
                lower.contains("kimi-k2") || lower.contains("kimi-k3") ||
                lower.contains("glm-4.5") || lower.contains("glm-4.6") || lower.contains("glm-4.7") || lower.contains("glm-5") ||
                lower.contains("minimax-m1") || lower.contains("minimax-m2") ||
                lower.contains("mimo-v2") || lower.contains("doubao-seed")
            ) -> listOf("low", "medium", "high")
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
    val ordered = canonicalSortReasoningLevels(
        if (currentLevel != null && currentLevel !in levels) levels + currentLevel else levels,
    )
    val hasExplicitOff = ordered.any { it.equals("none", ignoreCase = true) }
    val merged = buildList<String?> {
        if (hasExplicitOff) {
            add("none")
            add(null) // model default
        } else {
            add(null) // off / model default
        }
        ordered.forEach { if (!it.equals("none", ignoreCase = true) && it !in this) add(it) }
    }
    return if (merged.size > 1) merged else emptyList()
}
