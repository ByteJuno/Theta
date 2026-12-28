package io.github.bytejuno.thetacore.provider

import io.github.bytejuno.thetacore.R
import io.github.bytejuno.thetacore.chat.canonicalSortReasoningLevels
import io.github.bytejuno.thetacore.plugin.ProviderTemplateProtocol
import java.util.Locale

internal const val REASONING_LEVEL_OFF_WIRE = "none"

internal val CANONICAL_REASONING_LEVELS: List<String> =
    listOf("none", "minimal", "low", "medium", "high", "xhigh", "max")

internal val DEFAULT_SEED_REASONING_LEVELS: List<String> =
    listOf("low", "medium", "high")

internal fun isExplicitOffReasoningLevel(level: String?): Boolean =
    level != null && (level.equals(REASONING_LEVEL_OFF_WIRE, ignoreCase = true) || level.equals("off", ignoreCase = true))

internal fun protocolReasoningLevelOptions(protocol: String): List<String> = when (protocol) {
    ProviderTemplateProtocol.ANTHROPIC.wire -> listOf("low", "medium", "high", "max")
    ProviderTemplateProtocol.GEMINI.wire -> listOf("minimal", "low", "medium", "high")
    else -> CANONICAL_REASONING_LEVELS
}

internal fun reasoningLevelLabelRes(level: String?): Int? = when (level?.lowercase(Locale.ROOT)) {
    null -> R.string.reasoning_level_default
    "none", "off" -> R.string.reasoning_level_none
    "minimal" -> R.string.reasoning_level_minimal
    "low" -> R.string.reasoning_level_low
    "medium" -> R.string.reasoning_level_medium
    "high" -> R.string.reasoning_level_high
    "xhigh" -> R.string.reasoning_level_xhigh
    "max" -> R.string.reasoning_level_max
    else -> null
}

internal fun toggleReasoningLevelSelection(current: List<String>, level: String): List<String> {
    val next = if (current.any { it.equals(level, ignoreCase = true) }) {
        current.filterNot { it.equals(level, ignoreCase = true) }
    } else {
        current + level
    }
    return canonicalSortReasoningLevels(next)
}
