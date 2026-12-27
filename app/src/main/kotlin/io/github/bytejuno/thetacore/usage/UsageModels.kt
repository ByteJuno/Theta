package io.github.bytejuno.thetacore.usage

internal object UsageUiKeys {
    const val SCREEN = "usage_settings_screen"
    const val CLEAR_BUTTON = "usage_clear_data"
    const val PRICE_SHEET = "usage_price_sheet"
    const val PRICE_REFERENCE_BUTTON = "usage_price_reference_button"
    const val PRICE_REFERENCE_SEARCH = "usage_price_reference_search"
    const val PRICE_REFERENCE_MULTIPLIER = "usage_price_reference_multiplier"
    const val PRICE_REFERENCE_FX = "usage_price_reference_fx"
    const val PRICE_REFERENCE_APPLY = "usage_price_reference_apply"
    const val COST_SUMMARY = "usage_cost_summary"
    const val TREND_DETAIL = "usage_trend_detail"
    fun trendBar(day: String): String = "usage_trend_bar_$day"
    fun priceReferenceRow(modelId: String): String = "usage_price_ref_$modelId"
}

internal enum class UsageSource {
    CHAT,
    WAKEUP,
    AUTOMATION,
    SUBAGENT,
    BACKGROUND,
}

internal enum class UsageRange(val days: Int?) {
    TODAY(1),
    DAYS_7(7),
    DAYS_30(30),
    ALL(null),
}

internal enum class PriceCurrency(val code: String, val symbol: String) {
    USD("USD", "$"),
    CNY("CNY", "¥"),
}

internal enum class PriceSource {
    CUSTOM,
    SYNCED,
    BUILTIN,
}

internal data class ModelPrice(
    val inputPerMillion: Double,
    val outputPerMillion: Double,
    val cacheReadPerMillion: Double? = null,
    val cacheWritePerMillion: Double? = null,
    val currency: PriceCurrency = PriceCurrency.USD,
) {
    init {
        require(inputPerMillion.isFinite() && inputPerMillion >= 0.0)
        require(outputPerMillion.isFinite() && outputPerMillion >= 0.0)
        require(cacheReadPerMillion == null || (cacheReadPerMillion.isFinite() && cacheReadPerMillion >= 0.0))
        require(cacheWritePerMillion == null || (cacheWritePerMillion.isFinite() && cacheWritePerMillion >= 0.0))
    }
}

internal data class ResolvedModelPrice(
    val price: ModelPrice,
    val source: PriceSource,
)

internal data class ReferencePriceCandidate(
    val modelId: String,
    val price: ModelPrice,
    val source: PriceSource,
)

internal data class UsageCounters(
    val requests: Long = 0L,
    val inputTokens: Long = 0L,
    val outputTokens: Long = 0L,
    val cacheReadTokens: Long = 0L,
    val cacheWriteTokens: Long = 0L,
    val reasoningTokens: Long = 0L,
) {
    val totalTokens: Long
        get() = inputTokens.saturatedPlus(outputTokens)

    val isEmpty: Boolean
        get() = requests <= 0L &&
            inputTokens <= 0L &&
            outputTokens <= 0L &&
            cacheReadTokens <= 0L &&
            cacheWriteTokens <= 0L &&
            reasoningTokens <= 0L

    operator fun plus(other: UsageCounters): UsageCounters = UsageCounters(
        requests = requests.saturatedPlus(other.requests),
        inputTokens = inputTokens.saturatedPlus(other.inputTokens),
        outputTokens = outputTokens.saturatedPlus(other.outputTokens),
        cacheReadTokens = cacheReadTokens.saturatedPlus(other.cacheReadTokens),
        cacheWriteTokens = cacheWriteTokens.saturatedPlus(other.cacheWriteTokens),
        reasoningTokens = reasoningTokens.saturatedPlus(other.reasoningTokens),
    )

    fun cacheHitPercent(protocol: String? = null): Int? {
        if (cacheReadTokens <= 0L) return null
        val denominator = if (protocol == "anthropic") {
            inputTokens.saturatedPlus(cacheReadTokens).saturatedPlus(cacheWriteTokens)
        } else {
            inputTokens
        }
        if (denominator <= 0L) return null
        return ((cacheReadTokens.toDouble() / denominator.toDouble()) * 100.0)
            .toInt()
            .coerceIn(0, 100)
    }
}

internal fun Long.saturatedPlus(other: Long): Long {
    val safeOther = other.coerceAtLeast(0L)
    return if (Long.MAX_VALUE - this < safeOther) Long.MAX_VALUE else this + safeOther
}

internal data class UsageDailyBucket(
    val day: String,
    val providerId: String,
    val modelId: String,
    val protocol: String,
    val source: UsageSource,
    val counters: UsageCounters,
)

internal data class SessionUsageRecord(
    val sessionId: String,
    val providerId: String,
    val modelId: String,
    val protocol: String,
    val counters: UsageCounters,
    val updatedAtMs: Long,
)

internal data class UsageBook(
    val version: Int = 1,
    val buckets: List<UsageDailyBucket> = emptyList(),
    val sessions: Map<String, SessionUsageRecord> = emptyMap(),
)

internal data class CurrencyAmount(
    val currency: PriceCurrency,
    val amount: Double,
)

internal data class DailyTrendPoint(
    val day: String,
    val totalTokens: Long,
    val requests: Long,
    val counters: UsageCounters = UsageCounters(requests = requests, inputTokens = totalTokens),
    val costs: List<CurrencyAmount> = emptyList(),
    val cacheHitPercent: Int? = null,
)

internal data class ModelUsageRow(
    val providerId: String,
    val modelId: String,
    val protocol: String,
    val counters: UsageCounters,
    val resolvedPrice: ResolvedModelPrice?,
    val estimatedCost: CurrencyAmount?,
)

internal data class SourceUsageRow(
    val source: UsageSource,
    val counters: UsageCounters,
    val costs: List<CurrencyAmount>,
)

internal data class UsageOverviewReport(
    val range: UsageRange,
    val totals: UsageCounters,
    val cacheHitPercent: Int?,
    val costsByCurrency: List<CurrencyAmount>,
    val unpricedModelCount: Int,
    val trend: List<DailyTrendPoint>,
    val byModel: List<ModelUsageRow>,
    val bySource: List<SourceUsageRow>,
)

internal data class SyncPricingResult(
    val modelCount: Int,
    val syncedAtMs: Long,
)
