package io.github.bytejuno.thetacore.usage

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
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
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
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
import io.github.bytejuno.thetacore.settings.SettingsStatusBadge
import io.github.bytejuno.thetacore.ui.theme.Corner
import io.github.bytejuno.thetacore.ui.theme.LocalThetaThemeTokens
import io.github.bytejuno.thetacore.ui.theme.ThetaConfirmDialog
import io.github.bytejuno.thetacore.ui.theme.ThetaLinearProgress
import io.github.bytejuno.thetacore.ui.theme.ThetaSecondaryButton
import io.github.bytejuno.thetacore.ui.theme.ThetaSegmentedTabs
import io.github.bytejuno.thetacore.ui.theme.ThetaTextButton
import io.github.bytejuno.thetacore.ui.theme.thetaShape
import io.github.bytejuno.thetacore.uiStrings
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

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
) {
    val strings = uiStrings()
    val tokens = LocalThetaThemeTokens.current
    val colors = MaterialTheme.colorScheme
    val scope = rememberCoroutineScope()

    val book by ledger.state.collectAsState()
    val pricingState by pricing.state.collectAsState()
    var range by rememberSaveable { mutableStateOf(UsageRange.DAYS_7) }
    var editingModel by remember { mutableStateOf<ModelUsageRow?>(null) }
    var syncing by remember { mutableStateOf(false) }
    var syncNotice by remember { mutableStateOf<Pair<Boolean, String>?>(null) }
    var confirmClear by remember { mutableStateOf(false) }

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
                                    style = MaterialTheme.typography.headlineSmall.copy(fontWeight = FontWeight.SemiBold),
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
                                        style = MaterialTheme.typography.headlineSmall.copy(fontWeight = FontWeight.SemiBold),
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

            if (report.trend.size > 1 && report.totals.totalTokens > 0L) {
                SettingsSectionTitle(strings.get(R.string.usage_trend_section))
                SettingsCard {
                    DailyTrendChart(report.trend, Modifier.fillMaxWidth().padding(tokens.pageInset))
                }
            }

            if (report.byModel.isNotEmpty()) {
                SettingsSectionTitle(strings.get(R.string.usage_by_model_section))
                SettingsCard {
                    report.byModel.forEachIndexed { index, row ->
                        if (index > 0) SettingsCardDivider()
                        ModelUsageRowItem(row) { editingModel = row }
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

            SettingsSectionTitle(strings.get(R.string.usage_pricing_section))
            SettingsCard {
                Column(
                    modifier = Modifier.fillMaxWidth().padding(tokens.pageInset),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Text(strings.get(R.string.usage_sync_title), style = MaterialTheme.typography.titleSmall)
                    val syncedAt = pricingState.syncedAtMs
                    Text(
                        if (syncedAt == null) strings.get(R.string.usage_sync_never)
                        else strings.get(
                            R.string.usage_sync_status,
                            pricingState.synced.size,
                            formatSyncTimestamp(syncedAt),
                        ),
                        style = MaterialTheme.typography.bodySmall,
                        color = colors.onSurfaceVariant,
                    )
                    syncNotice?.let { (ok, text) ->
                        SettingsStatusBadge(text, ok)
                    }
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        ThetaSecondaryButton(
                            enabled = !syncing,
                            modifier = Modifier.testTag(UsageUiKeys.SYNC_BUTTON),
                            onClick = {
                                syncing = true
                                syncNotice = null
                                scope.launch {
                                    try {
                                        val res = pricing.syncFromModelsDev()
                                        syncNotice = true to strings.get(R.string.usage_sync_success, res.modelCount)
                                    } catch (cancelled: CancellationException) {
                                        throw cancelled
                                    } catch (_: Exception) {
                                        syncNotice = false to strings.get(R.string.usage_sync_failed)
                                    } finally {
                                        syncing = false
                                    }
                                }
                            },
                        ) {
                            Text(strings.get(if (syncing) R.string.usage_syncing else R.string.usage_sync_action))
                        }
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
    }

    editingModel?.let { row ->
        ModelPriceEditSheet(
            modelId = row.modelId,
            resolved = pricing.resolve(row.providerId, row.modelId),
            hasCustomOverride = pricing.hasCustomOverride(row.providerId, row.modelId),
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

@Composable
private fun DailyTrendChart(points: List<DailyTrendPoint>, modifier: Modifier = Modifier) {
    val colors = MaterialTheme.colorScheme
    val maxTokens = remember(points) { points.maxOfOrNull { it.totalTokens }?.coerceAtLeast(1L) ?: 1L }
    val barShape = thetaShape(Corner.TAG)
    Column(modifier, verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Row(
            modifier = Modifier.fillMaxWidth().height(72.dp),
            horizontalArrangement = Arrangement.spacedBy(4.dp),
            verticalAlignment = Alignment.Bottom,
        ) {
            points.forEach { point ->
                val ratio = (point.totalTokens.toDouble() / maxTokens.toDouble()).toFloat().coerceIn(0f, 1f)
                val barFraction = if (point.totalTokens > 0L) maxOf(ratio, 0.08f) else 0.03f
                Box(
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxHeight(barFraction)
                        .clip(barShape)
                        .background(
                            if (point.totalTokens > 0L) colors.primary
                            else colors.outlineVariant.copy(alpha = 0.25f),
                        ),
                )
            }
        }
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Text(
                formatShortDayLabel(points.first().day),
                style = MaterialTheme.typography.labelSmall,
                color = colors.onSurfaceVariant,
            )
            Text(
                formatShortDayLabel(points.last().day),
                style = MaterialTheme.typography.labelSmall,
                color = colors.onSurfaceVariant,
            )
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
                style = MaterialTheme.typography.labelLarge,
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
                style = MaterialTheme.typography.bodySmall,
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
        Text(value, style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onSurface)
    }
}

private fun usageSourceLabelRes(source: UsageSource): Int = when (source) {
    UsageSource.CHAT -> R.string.usage_source_chat
    UsageSource.WAKEUP -> R.string.usage_source_wakeup
    UsageSource.AUTOMATION -> R.string.usage_source_automation
    UsageSource.SUBAGENT -> R.string.usage_source_subagent
    UsageSource.BACKGROUND -> R.string.usage_source_background
}
