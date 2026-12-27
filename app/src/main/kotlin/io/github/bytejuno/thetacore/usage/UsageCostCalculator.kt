package io.github.bytejuno.thetacore.usage

import java.util.Locale

internal fun calculateUsageCost(
    counters: UsageCounters,
    protocol: String,
    price: ModelPrice,
): CurrencyAmount {
    // Anthropic reports inputTokens excluding cache read/write; OpenAI/Gemini include cacheRead in inputTokens.
    val nonCachedInput = if (protocol == "anthropic") {
        counters.inputTokens.coerceAtLeast(0L)
    } else {
        (counters.inputTokens - counters.cacheReadTokens).coerceAtLeast(0L)
    }
    val cacheReadRate = price.cacheReadPerMillion ?: price.inputPerMillion
    val cacheWriteRate = price.cacheWritePerMillion ?: price.inputPerMillion
    val amount = (
        nonCachedInput.toDouble() * price.inputPerMillion +
            counters.cacheReadTokens.coerceAtLeast(0L).toDouble() * cacheReadRate +
            counters.cacheWriteTokens.coerceAtLeast(0L).toDouble() * cacheWriteRate +
            counters.outputTokens.coerceAtLeast(0L).toDouble() * price.outputPerMillion
        ) / 1_000_000.0
    return CurrencyAmount(price.currency, amount.coerceAtLeast(0.0))
}

internal fun formatCurrencyAmount(amount: CurrencyAmount, locale: Locale = Locale.US): String {
    val value = amount.amount.coerceAtLeast(0.0)
    val sym = amount.currency.symbol
    return when {
        value == 0.0 -> "${sym}0.00"
        value < 0.005 -> "<${sym}0.01"
        value < 100.0 -> sym + String.format(locale, "%.2f", value)
        else -> sym + String.format(locale, "%,.2f", value)
    }
}

internal fun formatCurrencyList(costs: List<CurrencyAmount>, locale: Locale = Locale.US): String {
    if (costs.isEmpty()) return ""
    return costs
        .sortedBy { it.currency.ordinal }
        .joinToString(" + ") { formatCurrencyAmount(it, locale) }
}

internal fun formatPriceRateSummary(price: ModelPrice, locale: Locale = Locale.US): String {
    return "${formatSingleRate(price.inputPerMillion, price.currency, locale)} / ${formatSingleRate(price.outputPerMillion, price.currency, locale)}"
}

internal fun formatSingleRate(value: Double, currency: PriceCurrency, locale: Locale = Locale.US): String {
    val clean = if (value >= 10.0 && value == value.toLong().toDouble()) value.toLong().toString()
    else String.format(locale, "%.4f", value).trimEnd('0').trimEnd('.')
    val number = if (clean.isEmpty()) "0" else clean
    return "${currency.symbol}$number"
}

internal fun parseOptionalPriceInput(raw: String): Double? {
    val trimmed = raw.trim()
    if (trimmed.isEmpty()) return null
    val parsed = trimmed.toDoubleOrNull() ?: return null
    return parsed.takeIf { it.isFinite() && it >= 0.0 }
}

internal fun formatPriceDraft(value: Double?): String {
    if (value == null) return ""
    return if (value == value.toLong().toDouble()) value.toLong().toString()
    else String.format(Locale.US, "%.6f", value).trimEnd('0').trimEnd('.')
}

internal fun formatShortDayLabel(day: String): String {
    val parts = day.split('-')
    return if (parts.size == 3) "${parts[1]}-${parts[2]}" else day
}

internal fun formatTrendDetailDate(day: String, locale: Locale = Locale.getDefault()): String =
    runCatching {
        val date = java.time.LocalDate.parse(day)
        val pattern = if (locale.language == Locale.CHINESE.language) "M月d日 E" else "MMM d · EEE"
        date.format(java.time.format.DateTimeFormatter.ofPattern(pattern, locale))
    }.getOrDefault(day)

internal fun formatTrendAxisLabel(day: String, showMonth: Boolean): String =
    runCatching {
        val date = java.time.LocalDate.parse(day)
        if (showMonth) "${date.monthValue}/${date.dayOfMonth}" else "${date.dayOfMonth}"
    }.getOrDefault(formatShortDayLabel(day))

internal fun formatSourceSummary(tokens: String, cost: String): String =
    "$tokens · $cost"

internal fun formatSyncTimestamp(epochMs: Long): String =
    java.time.format.DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm")
        .withZone(java.time.ZoneId.systemDefault())
        .format(java.time.Instant.ofEpochMilli(epochMs))

internal fun formatCurrencyChipLabel(currency: PriceCurrency): String =
    "${currency.code} (${currency.symbol})"

internal const val DEFAULT_USD_TO_CNY_RATE = 7.2

internal val PRICE_MULTIPLIER_PRESETS: List<Double> = listOf(0.2, 0.5, 1.0, 1.5, 2.0)

internal fun parsePositiveDecimalInput(raw: String): Double? {
    val parsed = parseOptionalPriceInput(raw) ?: return null
    return parsed.takeIf { it > 0.0 }
}

internal fun formatMultiplierChipLabel(multiplier: Double): String =
    "${formatPriceDraft(multiplier)}×"

internal fun scaleModelPrice(
    base: ModelPrice,
    multiplier: Double,
    targetCurrency: PriceCurrency,
    usdToCnyRate: Double = DEFAULT_USD_TO_CNY_RATE,
): ModelPrice {
    require(multiplier.isFinite() && multiplier >= 0.0)
    require(usdToCnyRate.isFinite() && usdToCnyRate > 0.0)
    val fx = when {
        base.currency == targetCurrency -> 1.0
        base.currency == PriceCurrency.USD && targetCurrency == PriceCurrency.CNY -> usdToCnyRate
        base.currency == PriceCurrency.CNY && targetCurrency == PriceCurrency.USD -> 1.0 / usdToCnyRate
        else -> 1.0
    }
    val factor = multiplier * fx
    fun scaled(v: Double): Double {
        val safe = (v * factor).coerceAtLeast(0.0)
        return kotlin.math.round(safe * 1_000_000.0) / 1_000_000.0
    }
    return ModelPrice(
        inputPerMillion = scaled(base.inputPerMillion),
        outputPerMillion = scaled(base.outputPerMillion),
        cacheReadPerMillion = base.cacheReadPerMillion?.let(::scaled),
        cacheWritePerMillion = base.cacheWritePerMillion?.let(::scaled),
        currency = targetCurrency,
    )
}
