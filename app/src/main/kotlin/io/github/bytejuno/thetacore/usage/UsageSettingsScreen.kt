package io.github.bytejuno.thetacore.usage

import io.github.bytejuno.thetacore.settings.SettingsTabBody
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import io.github.bytejuno.thetacore.R
import io.github.bytejuno.thetacore.ThetaApplication
import io.github.bytejuno.thetacore.chat.formatCompactTokens
import io.github.bytejuno.thetacore.chat.formatExactTokens
import io.github.bytejuno.thetacore.provider.LlmBrandBadge
import io.github.bytejuno.thetacore.provider.resolveModelBrand
import io.github.bytejuno.thetacore.settings.SettingsCard
import io.github.bytejuno.thetacore.settings.SettingsCardDivider
import io.github.bytejuno.thetacore.settings.SettingsHintText
import io.github.bytejuno.thetacore.settings.SettingsPage
import io.github.bytejuno.thetacore.settings.SettingsSectionTitle
import io.github.bytejuno.thetacore.ui.theme.Corner
import io.github.bytejuno.thetacore.ui.theme.LocalThetaThemeTokens
import io.github.bytejuno.thetacore.ui.theme.ThetaCircularProgress
import io.github.bytejuno.thetacore.ui.theme.ThetaConfirmDialog
import io.github.bytejuno.thetacore.ui.theme.ThetaLinearProgress
import io.github.bytejuno.thetacore.ui.theme.ThetaSegmentedTabs
import io.github.bytejuno.thetacore.ui.theme.ThetaTextButton
import io.github.bytejuno.thetacore.ui.theme.tabularNums
import io.github.bytejuno.thetacore.ui.theme.thetaShape
import io.github.bytejuno.thetacore.uiStrings

@Composable
internal fun UsageSettingsScreen(host: ThetaApplication, back: () -> Unit) {
    UsageSettingsContent(
        ledger = host.usageLedger,
        pricing = host.usagePricing,
        back = back,
    )
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun UsageSettingsContent(
    ledger: UsageLedger,
    pricing: UsagePricingCatalog,
    back: () -> Unit,
    autoSyncPricing: Boolean = true,
) {
    val strings = uiStrings()
    val tokens = LocalThetaThemeTokens.current
    val colors = MaterialTheme.colorScheme

    val book by ledger.state.collectAsState()
    val pricingState by pricing.state.collectAsState()
    val syncing by pricing.syncing.collectAsState()
    var range by rememberSaveable { mutableStateOf(UsageRange.DAYS_7) }
    var editingModel by rememberSaveable { mutableStateOf<Pair<String, String>?>(null) }
    var confirmClear by remember { mutableStateOf(false) }

    LaunchedEffect(pricing, autoSyncPricing) {
        if (autoSyncPricing) pricing.ensureAutoSynced()
    }

    val report = remember(book, pricingState, range) {
        ledger.report(range, pricing, book)
    }

    SettingsPage(strings.get(R.string.usage_title), back) {
        Column(
            modifier = Modifier.fillMaxWidth().testTag(UsageUiKeys.SCREEN),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            ThetaSegmentedTabs(
                labels = listOf(
                    strings.get(R.string.usage_range_today),
                    strings.get(R.string.usage_range_7d),
                    strings.get(R.string.usage_range_30d),
                    strings.get(R.string.usage_range_all),
                ),
                selectedIndex = range.ordinal,
                onSelect = { range = UsageRange.entries[it] },
                contentPadding = PaddingValues(0.dp),
            )

            SettingsTabBody(range, spacing = 10.dp) {
                SettingsSectionTitle(strings.get(R.string.usage_overview_section))
                SettingsCard {
                    Column(
                        modifier = Modifier.fillMaxWidth().padding(tokens.pageInset),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        if (report.totals.isEmpty) {
                            Text(
                                strings.get(R.string.usage_empty_state),
                                style = MaterialTheme.typography.bodyMedium,
                                color = colors.onSurfaceVariant,
                            )
                        } else {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.Top,
                            ) {
                                Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                                    Text(
                                        strings.get(R.string.usage_total_tokens),
                                        style = MaterialTheme.typography.labelMedium,
                                        color = colors.onSurfaceVariant,
                                    )
                                    Text(
                                        formatCompactTokens(report.totals.totalTokens),
                                        style = MaterialTheme.typography.headlineSmall.copy(
                                            fontWeight = FontWeight.SemiBold,
                                        ).tabularNums(),
                                        color = colors.onSurface,
                                    )
                                }
                                if (report.costsByCurrency.isNotEmpty()) {
                                    Column(
                                        horizontalAlignment = Alignment.End,
                                        verticalArrangement = Arrangement.spacedBy(2.dp),
                                        modifier = Modifier.testTag(UsageUiKeys.COST_SUMMARY),
                                    ) {
                                        Text(
                                            strings.get(R.string.usage_estimated_cost),
                                            style = MaterialTheme.typography.labelMedium,
                                            color = colors.onSurfaceVariant,
                                        )
                                        Text(
                                            formatCurrencyList(report.costsByCurrency),
                                            style = MaterialTheme.typography.headlineSmall.copy(
                                                fontWeight = FontWeight.SemiBold,
                                            ).tabularNums(),
                                            color = colors.primary,
                                        )
                                    }
                                }
                            }
                            if (report.unpricedModelCount > 0) {
                                Text(
                                    strings.get(R.string.usage_cost_unpriced_hint, report.unpricedModelCount),
                                    style = MaterialTheme.typography.bodySmall,
                                    color = colors.onSurfaceVariant,
                                )
                            }
                            SettingsCardDivider()
                            UsageMetricRow(R.string.usage_requests, formatExactTokens(report.totals.requests))
                            UsageMetricRow(R.string.usage_input_tokens, formatExactTokens(report.totals.inputTokens))
                            UsageMetricRow(R.string.usage_output_tokens, formatExactTokens(report.totals.outputTokens))
                            if (report.totals.cacheReadTokens > 0L) {
                                UsageMetricRow(R.string.usage_cache_read, formatExactTokens(report.totals.cacheReadTokens))
                            }
                            report.cacheHitPercent?.let { hit ->
                                UsageMetricRow(
                                    R.string.usage_cache_hit,
                                    strings.get(R.string.chat_context_percent_value, hit),
                                )
                            }
                            if (report.totals.cacheWriteTokens > 0L) {
                                UsageMetricRow(R.string.usage_cache_write, formatExactTokens(report.totals.cacheWriteTokens))
                            }
                            if (report.totals.reasoningTokens > 0L) {
                                UsageMetricRow(R.string.usage_reasoning_tokens, formatExactTokens(report.totals.reasoningTokens))
                            }
                        }
                    }
                }

                if (range != UsageRange.TODAY && report.trend.isNotEmpty() && report.totals.totalTokens > 0L) {
                    SettingsSectionTitle(strings.get(R.string.usage_trend_section))
                    SettingsCard {
                        DailyTrendChart(
                            range = range,
                            points = report.trend,
                            modifier = Modifier.fillMaxWidth().padding(tokens.pageInset),
                        )
                    }
                }

                if (report.byModel.isNotEmpty()) {
                    SettingsSectionTitle(strings.get(R.string.usage_by_model_section))
                    SettingsCard {
                        report.byModel.forEachIndexed { index, row ->
                            if (index > 0) SettingsCardDivider()
                            ModelUsageRowItem(row) { editingModel = row.providerId to row.modelId }
                        }
                    }
                    SettingsHintText(strings.get(R.string.usage_model_tap_hint))
                }

                if (report.bySource.isNotEmpty()) {
                    SettingsSectionTitle(strings.get(R.string.usage_by_source_section))
                    SettingsCard {
                        val total = report.totals.totalTokens.coerceAtLeast(1L)
                        report.bySource.forEachIndexed { index, row ->
                            if (index > 0) SettingsCardDivider()
                            SourceUsageRowItem(row, total)
                        }
                    }
                }
            }

            SettingsSectionTitle(strings.get(R.string.usage_pricing_section))
            SettingsCard {
                Column(
                    modifier = Modifier.fillMaxWidth().padding(tokens.pageInset),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Text(strings.get(R.string.usage_sync_title), style = MaterialTheme.typography.titleSmall)
                    val syncedAt = pricingState.syncedAtMs
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        if (syncing) {
                            ThetaCircularProgress(size = 12.dp, strokeWidth = 1.5.dp)
                            Text(
                                strings.get(R.string.usage_sync_auto_updating),
                                style = MaterialTheme.typography.bodySmall,
                                color = colors.onSurfaceVariant,
                            )
                        } else {
                            Text(
                                if (syncedAt == null) strings.get(R.string.usage_sync_auto_pending)
                                else strings.get(
                                    R.string.usage_sync_status,
                                    pricingState.synced.size,
                                    formatSyncTimestamp(syncedAt),
                                ),
                                style = MaterialTheme.typography.bodySmall,
                                color = colors.onSurfaceVariant,
                            )
                        }
                    }
                    SettingsCardDivider()
                    ThetaTextButton(
                        enabled = !report.totals.isEmpty || book.buckets.isNotEmpty(),
                        contentColor = colors.error,
                        modifier = Modifier.testTag(UsageUiKeys.CLEAR_BUTTON),
                        onClick = { confirmClear = true },
                    ) {
                        Text(strings.get(R.string.usage_clear_action))
                    }
                }
            }
        }
    }

    editingModel?.let { (provider, model) ->
        report.byModel.firstOrNull { it.providerId == provider && it.modelId == model }
    }?.let { row ->
        val referenceCatalog = remember(pricingState) { pricing.referenceCatalog(pricingState) }
        ModelPriceEditSheet(
            modelId = row.modelId,
            resolved = pricing.resolve(row.providerId, row.modelId),
            hasCustomOverride = pricing.hasCustomOverride(row.providerId, row.modelId),
            referenceCatalog = referenceCatalog,
            onSave = { price -> pricing.saveCustomPrice(row.providerId, row.modelId, price) },
            onReset = { pricing.clearCustomPrice(row.providerId, row.modelId) },
            onDismiss = { editingModel = null },
        )
    }

    if (confirmClear) {
        ThetaConfirmDialog(
            title = strings.get(R.string.usage_clear_title),
            message = strings.get(R.string.usage_clear_message),
            confirmLabel = strings.get(R.string.usage_clear_confirm),
            dismissLabel = strings.get(R.string.chat_close),
            destructive = true,
            onConfirm = {
                confirmClear = false
                ledger.clearAll()
            },
            onDismiss = { confirmClear = false },
        )
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun DailyTrendChart(
    range: UsageRange,
    points: List<DailyTrendPoint>,
    modifier: Modifier = Modifier,
) {
    val strings = uiStrings()
    val colors = MaterialTheme.colorScheme
    val isDark = colors.surface.luminance() < 0.5f
    val maxTokens = remember(points) { points.maxOfOrNull { it.totalTokens }?.coerceAtLeast(1L) ?: 1L }
    val defaultDay = remember(range, points) {
        points.lastOrNull { it.totalTokens > 0L }?.day ?: points.lastOrNull()?.day
    }
    var selectedDay by remember(range, defaultDay) { mutableStateOf(defaultDay) }
    val selectedPoint = remember(points, selectedDay) {
        points.firstOrNull { it.day == selectedDay } ?: points.last()
    }
    val barShape = thetaShape(Corner.TAG)
    val columnShape = thetaShape(Corner.TAG)
    val gridColor = colors.outlineVariant.copy(alpha = if (isDark) 0.25f else 0.35f)
    val scrollable = points.size > 7
    val scrollState = rememberScrollState()

    LaunchedEffect(range, points.size, scrollable) {
        if (scrollable) scrollState.scrollTo(scrollState.maxValue)
    }

    Column(modifier, verticalArrangement = Arrangement.spacedBy(10.dp)) {
        // Selected-day inspector header
        Column(
            modifier = Modifier.fillMaxWidth().testTag(UsageUiKeys.TREND_DETAIL),
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.Top,
            ) {
                Column(verticalArrangement = Arrangement.spacedBy(1.dp)) {
                    Text(
                        text = formatTrendDetailDate(selectedPoint.day),
                        style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold),
                        color = colors.onSurface,
                    )
                    Text(
                        text = if (selectedPoint.requests > 0L) {
                            strings.get(R.string.usage_trend_requests, formatExactTokens(selectedPoint.requests))
                        } else {
                            strings.get(R.string.usage_trend_no_usage)
                        },
                        style = MaterialTheme.typography.bodySmall,
                        color = colors.onSurfaceVariant,
                    )
                }
                Column(horizontalAlignment = Alignment.End, verticalArrangement = Arrangement.spacedBy(1.dp)) {
                    Text(
                        text = formatCompactTokens(selectedPoint.totalTokens),
                        style = MaterialTheme.typography.titleMedium.copy(
                            fontWeight = FontWeight.SemiBold,
                        ).tabularNums(),
                        color = colors.onSurface,
                    )
                    if (selectedPoint.costs.isNotEmpty()) {
                        Text(
                            text = formatCurrencyList(selectedPoint.costs),
                            style = MaterialTheme.typography.labelMedium.tabularNums(),
                            color = colors.primary,
                        )
                    }
                }
            }
            if (selectedPoint.totalTokens > 0L) {
                val c = selectedPoint.counters
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                    verticalArrangement = Arrangement.spacedBy(2.dp),
                ) {
                    Text(
                        text = strings.get(R.string.usage_trend_input_short, formatCompactTokens(c.inputTokens)),
                        style = MaterialTheme.typography.labelSmall.tabularNums(),
                        color = colors.onSurfaceVariant,
                    )
                    Text(
                        text = strings.get(R.string.usage_trend_output_short, formatCompactTokens(c.outputTokens)),
                        style = MaterialTheme.typography.labelSmall.tabularNums(),
                        color = colors.onSurfaceVariant,
                    )
                    if (c.cacheReadTokens > 0L) {
                        Text(
                            text = strings.get(R.string.usage_trend_cache_short, formatCompactTokens(c.cacheReadTokens)),
                            style = MaterialTheme.typography.labelSmall.tabularNums(),
                            color = colors.onSurfaceVariant,
                        )
                    }
                    if (c.reasoningTokens > 0L) {
                        Text(
                            text = strings.get(R.string.usage_trend_reasoning_short, formatCompactTokens(c.reasoningTokens)),
                            style = MaterialTheme.typography.labelSmall.tabularNums(),
                            color = colors.onSurfaceVariant,
                        )
                    }
                }
            }
        }

        SettingsCardDivider()

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.End,
        ) {
            Text(
                text = strings.get(R.string.usage_trend_peak, formatCompactTokens(maxTokens)),
                style = MaterialTheme.typography.labelSmall.tabularNums(),
                color = colors.onSurfaceVariant,
            )
        }

        val renderColumns: @Composable (Modifier, Dp, Boolean) -> Unit = { colModifier, barWidth, fixedWidth ->
            points.forEachIndexed { index, point ->
                val isSelected = point.day == selectedPoint.day
                val showMonth = index == 0 || point.day.take(7) != points[index - 1].day.take(7)
                val detailDate = formatTrendDetailDate(point.day)
                val cd = strings.get(R.string.usage_trend_bar_cd, detailDate, formatCompactTokens(point.totalTokens))
                val ratio = (point.totalTokens.toDouble() / maxTokens.toDouble()).toFloat().coerceIn(0f, 1f)
                val barColor = when {
                    point.totalTokens > 0L && isSelected -> colors.primary
                    point.totalTokens > 0L -> colors.primary.copy(alpha = if (isDark) 0.42f else 0.34f)
                    isSelected -> colors.onSurfaceVariant.copy(alpha = 0.45f)
                    else -> colors.outlineVariant.copy(alpha = 0.35f)
                }
                val itemModifier = (if (fixedWidth) colModifier.width(36.dp) else colModifier)
                    .clip(columnShape)
                    .background(if (isSelected) colors.primary.copy(alpha = if (isDark) 0.12f else 0.07f) else androidx.compose.ui.graphics.Color.Transparent)
                    .clickable(role = Role.Button) { selectedDay = point.day }
                    .semantics {
                        selected = isSelected
                        contentDescription = cd
                    }
                    .testTag(UsageUiKeys.trendBar(point.day))
                    .padding(vertical = 4.dp)

                Column(
                    modifier = itemModifier,
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    Box(
                        modifier = Modifier.fillMaxWidth().height(104.dp),
                        contentAlignment = Alignment.BottomCenter,
                    ) {
                        if (point.totalTokens > 0L) {
                            Box(
                                modifier = Modifier
                                    .width(barWidth)
                                    .fillMaxHeight(maxOf(ratio, 0.06f))
                                    .clip(barShape)
                                    .background(barColor),
                            )
                        } else {
                            Box(
                                modifier = Modifier
                                    .width(barWidth)
                                    .height(3.dp)
                                    .clip(barShape)
                                    .background(barColor),
                            )
                        }
                    }
                    Text(
                        text = formatTrendAxisLabel(point.day, showMonth),
                        style = MaterialTheme.typography.labelSmall.copy(
                            fontWeight = if (isSelected) FontWeight.SemiBold else FontWeight.Normal,
                        ).tabularNums(),
                        color = if (isSelected) colors.primary else colors.onSurfaceVariant,
                        maxLines = 1,
                    )
                }
            }
        }

        val gridModifier = Modifier.drawBehind {
            val topY = 4.dp.toPx()
            val bottomY = topY + 104.dp.toPx()
            val midY = (topY + bottomY) / 2f
            val stroke = 0.75.dp.toPx()
            drawLine(gridColor, Offset(0f, topY), Offset(size.width, topY), strokeWidth = stroke)
            drawLine(gridColor, Offset(0f, midY), Offset(size.width, midY), strokeWidth = stroke)
            drawLine(gridColor, Offset(0f, bottomY), Offset(size.width, bottomY), strokeWidth = stroke)
        }

        if (scrollable) {
            Row(
                modifier = Modifier.fillMaxWidth().then(gridModifier).horizontalScroll(scrollState),
                horizontalArrangement = Arrangement.spacedBy(2.dp),
                verticalAlignment = Alignment.Bottom,
            ) {
                renderColumns(Modifier, 14.dp, true)
            }
        } else {
            Row(
                modifier = Modifier.fillMaxWidth().then(gridModifier),
                horizontalArrangement = Arrangement.spacedBy(2.dp),
                verticalAlignment = Alignment.Bottom,
            ) {
                renderColumns(Modifier.weight(1f), 20.dp, false)
            }
        }
    }
}

@Composable
private fun ModelUsageRowItem(row: ModelUsageRow, onClick: () -> Unit) {
    val strings = uiStrings()
    val tokens = LocalThetaThemeTokens.current
    val colors = MaterialTheme.colorScheme
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(role = Role.Button, onClick = onClick)
            .padding(tokens.pageInset),
        horizontalArrangement = Arrangement.spacedBy(10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        LlmBrandBadge(
            resolveModelBrand(row.modelId, row.modelId, row.providerId, "", row.protocol),
            size = 28.dp,
        )
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(
                row.modelId,
                style = MaterialTheme.typography.titleSmall,
                color = colors.onSurface,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                strings.get(R.string.usage_model_meta, formatCompactTokens(row.counters.totalTokens), row.counters.requests),
                style = MaterialTheme.typography.bodySmall,
                color = colors.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            val resolved = row.resolvedPrice
            Text(
                if (resolved == null) strings.get(R.string.usage_price_unset)
                else strings.get(
                    R.string.usage_model_rate_line,
                    strings.get(priceSourceLabelRes(resolved.source)),
                    formatPriceRateSummary(resolved.price),
                ),
                style = MaterialTheme.typography.labelSmall,
                color = if (resolved == null) colors.error else colors.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
        row.estimatedCost?.let { cost ->
            Text(
                formatCurrencyAmount(cost),
                style = MaterialTheme.typography.labelLarge.tabularNums(),
                color = colors.primary,
            )
        }
    }
}

@Composable
private fun SourceUsageRowItem(row: SourceUsageRow, totalTokens: Long) {
    val strings = uiStrings()
    val tokens = LocalThetaThemeTokens.current
    val colors = MaterialTheme.colorScheme
    val fraction = (row.counters.totalTokens.toDouble() / totalTokens.toDouble()).toFloat().coerceIn(0f, 1f)
    Column(
        modifier = Modifier.fillMaxWidth().padding(tokens.pageInset),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(strings.get(usageSourceLabelRes(row.source)), style = MaterialTheme.typography.titleSmall)
            Text(
                if (row.costs.isEmpty()) formatCompactTokens(row.counters.totalTokens)
                else formatSourceSummary(formatCompactTokens(row.counters.totalTokens), formatCurrencyList(row.costs)),
                style = MaterialTheme.typography.bodySmall.tabularNums(),
                color = colors.onSurfaceVariant,
            )
        }
        ThetaLinearProgress(modifier = Modifier.fillMaxWidth(), progress = { fraction })
    }
}

@Composable
private fun UsageMetricRow(titleRes: Int, value: String) {
    val strings = uiStrings()
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            strings.get(titleRes),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Text(
            value,
            style = MaterialTheme.typography.labelLarge.tabularNums(),
            color = MaterialTheme.colorScheme.onSurface,
        )
    }
}

private fun usageSourceLabelRes(source: UsageSource): Int = when (source) {
    UsageSource.CHAT -> R.string.usage_source_chat
    UsageSource.WAKEUP -> R.string.usage_source_wakeup
    UsageSource.AUTOMATION -> R.string.usage_source_automation
    UsageSource.SUBAGENT -> R.string.usage_source_subagent
    UsageSource.BACKGROUND -> R.string.usage_source_background
}
