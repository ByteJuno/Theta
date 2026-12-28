package io.github.bytejuno.thetacore.chat

import android.content.ClipData
import android.widget.Toast
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.ClipEntry
import androidx.compose.ui.platform.LocalClipboard
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import io.github.bytejuno.thetacore.R
import io.github.bytejuno.thetacore.agent.run.CompactionStatus
import io.github.bytejuno.thetacore.agent.run.CompactionStatusRecord
import io.github.bytejuno.thetacore.agent.run.ContextSummary
import io.github.bytejuno.thetacore.agent.run.RequestUsage
import io.github.bytejuno.thetacore.agent.run.RequestUsagePage
import io.github.bytejuno.thetacore.settings.SettingsCard
import io.github.bytejuno.thetacore.ui.theme.*
import io.github.bytejuno.thetacore.uiStrings
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

internal val LocalUsagePricing = staticCompositionLocalOf<io.github.bytejuno.thetacore.usage.UsagePricingCatalog?> { null }

private enum class InsightTab(val title: Int) {
    OVERVIEW(R.string.insights_overview), REQUESTS(R.string.insights_requests), SUMMARY(R.string.insights_summary)
}

@Composable
internal fun ChatContextSheet(state: ChatState, actions: ChatUiActions, stats: ChatUsageStats,
    window: Long?, canCompact: Boolean, openSummary: Boolean = false, close: () -> Unit) {
    val strings = uiStrings()
    val hyper = LocalThetaThemeTokens.current.hyper
    val session = state.sessionId
    val pricing = LocalUsagePricing.current
    val pricingState = pricing?.state?.collectAsState()?.value
    var tab by rememberSaveable(session) { mutableStateOf(if (openSummary) InsightTab.SUMMARY else InsightTab.OVERVIEW) }
    var page by remember(session, state.requests) { mutableStateOf(state.requests) }
    var busy by remember(session, state.requests) { mutableStateOf(false) }
    var failed by remember(session, state.requests) { mutableStateOf(false) }
    val totals = remember(page, stats) { if (page.items.isEmpty()) stats else stats.withRequests(page.items) }
    val sessionRecord = state.sessionUsage
    val useFullSessionTotals = sessionRecord != null && sessionRecord.counters.requests >= page.items.size
    val estimatedCost = remember(sessionRecord, totals, pricingState) {
        if (pricing == null) return@remember null
        if (sessionRecord != null && useFullSessionTotals) {
            val resolved = pricing.resolve(sessionRecord.providerId, sessionRecord.modelId) ?: return@remember null
            io.github.bytejuno.thetacore.usage.formatCurrencyAmount(
                io.github.bytejuno.thetacore.usage.calculateUsageCost(sessionRecord.counters, sessionRecord.protocol, resolved.price),
            )
        } else null
    }
    val scope = rememberCoroutineScope()
    ThetaBottomSheet(onDismissRequest = close, skipPartiallyExpanded = true) {
        Column(Modifier.fillMaxWidth().fillMaxHeight(0.88f).navigationBarsPadding().padding(horizontal = if (hyper) 0.dp else 16.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(strings.get(R.string.chat_context_usage_title), Modifier.weight(1f), style = MaterialTheme.typography.titleLarge)
                ThetaTextButton(onClick = close) { Text(strings.get(R.string.chat_close)) }
            }
            ThetaSegmentedTabs(InsightTab.entries.map { strings.get(it.title) }, tab.ordinal,
                { tab = InsightTab.entries[it] }, contentPadding = PaddingValues(0.dp))
            val body = Modifier.fillMaxWidth().weight(1f)
            if (tab == InsightTab.SUMMARY) {
                SummaryDetails(state, actions.readSummary, body)
            } else key(tab) {
                LazyColumn(body, verticalArrangement = Arrangement.spacedBy(10.dp), contentPadding = PaddingValues(bottom = 12.dp)) {
                    if (tab == InsightTab.OVERVIEW) {
                        item { WindowDetails(totals, window) }
                        if (state.compacting || state.compactionStatus != null) item {
                            CompactionOverview(state) { tab = InsightTab.SUMMARY }
                        }
                        if (page.items.isNotEmpty() || totals.hasTokenUsage || useFullSessionTotals) item {
                            UsageTotals(page, totals, sessionRecord.takeIf { useFullSessionTotals }, estimatedCost)
                        }
                        if (stats.hasPerformanceStats) item {
                            InsightCard(strings.get(R.string.chat_context_perf_title)) {
                                if (stats.lastTurnRequests > 0) Metric(R.string.insights_model_calls, stats.lastTurnRequests.toString())
                                stats.lastTurnModelMs?.let { Metric(R.string.insights_model_time, formatCompactDuration(it)) }
                                stats.lastTurnTtftMs?.let { Metric(R.string.chat_context_ttft, formatCompactDuration(it)) }
                                stats.tokensPerSecond?.let { Metric(R.string.chat_context_speed, formatTurnSpeedValue(it)) }
                                stats.lastTurnDurationMs?.let { Metric(R.string.chat_context_duration, formatCompactDuration(it)) }
                            }
                        }
                    } else {
                        if (page.items.isEmpty()) item { Hint(R.string.insights_no_requests) }
                        else item { Hint(R.string.insights_note) }
                        items(page.items, key = { it.sequence }) { RequestDetails(it) }
                    }
                    val cursor = page.older
                    val read = actions.readUsage
                    if (cursor != null && session != null && read != null) item {
                        if (failed) Hint(R.string.insights_failed)
                        ThetaTextButton(modifier = Modifier.fillMaxWidth(), enabled = !busy, onClick = {
                            if (!busy) {
                                busy = true
                                failed = false
                                scope.launch {
                                    try {
                                        val older = read(session, cursor)
                                        page = RequestUsagePage(page.items + older.items, older.older)
                                    } catch (cancelled: CancellationException) { throw cancelled }
                                    catch (_: Exception) { failed = true }
                                    finally { busy = false }
                                }
                            }
                        }) { Text(strings.get(if (busy) R.string.insights_loading else R.string.insights_older)) }
                    }
                }
            }
            if (canCompact || state.compacting) ThetaTonalButton(
                onClick = { close(); actions.compactContext() }, enabled = canCompact && !state.compacting,
                modifier = Modifier.fillMaxWidth(),
            ) { Text(strings.get(if (state.compacting) R.string.chat_context_compacting else R.string.chat_context_compact_action)) }
        }
    }
}

@Composable
private fun WindowDetails(stats: ChatUsageStats, window: Long?) {
    val strings = uiStrings()
    InsightCard(strings.get(R.string.insights_context)) {
        Text(formatContextSummary(stats.contextTokens, window) ?: strings.get(R.string.insights_missing),
            style = MaterialTheme.typography.titleLarge, color = MaterialTheme.colorScheme.primary)
        stats.progress(window)?.let { fraction ->
            ThetaLinearProgress(modifier = Modifier.fillMaxWidth(), progress = { fraction })
        }
        if (window != null && window > 0) stats.contextTokens?.let {
            Count(R.string.insights_remaining, (window - it).coerceAtLeast(0L))
        }
        stats.lastInputTokens?.let { Count(R.string.chat_context_input_tokens, it) }
        stats.lastOutputTokens?.let { Count(R.string.chat_context_output_tokens, it) }
        if (stats.contextTokens != null) Hint(R.string.context_reported_note)
    }
}

/** A restored RUNNING record is not proof that a summarizer is still active. */
internal fun ChatState.compactionLabel(): Int? = when {
    compacting -> R.string.compaction_status_running
    compactionStatus?.status == CompactionStatus.RUNNING ->
        if (active) R.string.compaction_status_running else R.string.context_status_unconfirmed
    compactionStatus?.status == CompactionStatus.SUCCEEDED -> R.string.compaction_status_succeeded
    compactionStatus?.status == CompactionStatus.FAILED -> R.string.compaction_status_failed
    else -> null
}

internal fun CompactionStatusRecord.estimatedReduction(): Long? {
    if (status != CompactionStatus.SUCCEEDED) return null
    val before = beforeEstimatedTokens ?: return null
    val after = afterEstimatedTokens ?: return null
    return if (after >= 0 && before > after) before - after else null
}

@Composable
private fun CompactionOverview(state: ChatState, showSummary: () -> Unit) {
    val strings = uiStrings()
    val label = state.compactionLabel() ?: return
    val record = state.compactionStatus
    InsightCard(strings.get(label)) {
        if (record != null && !state.compacting) {
            if (record.status == CompactionStatus.SUCCEEDED && record.summarizedMessages > 0) {
                Text(strings.get(R.string.context_covered, record.summarizedMessages), style = MaterialTheme.typography.bodySmall)
            }
            record.beforeEstimatedTokens?.let { Count(R.string.insights_before, it) }
            record.afterEstimatedTokens?.let { Count(R.string.insights_post, it) }
            record.estimatedReduction()?.let { Count(R.string.context_estimated_reduction, it) }
        }
        Hint(R.string.context_estimate_note)
        ThetaTextButton(onClick = showSummary) { Text(strings.get(R.string.context_view_summary)) }
    }
}

@Composable
private fun UsageTotals(
    page: RequestUsagePage,
    stats: ChatUsageStats,
    fullSession: io.github.bytejuno.thetacore.usage.SessionUsageRecord? = null,
    estimatedCost: String? = null,
) {
    val strings = uiStrings()
    if (fullSession != null) {
        val c = fullSession.counters
        InsightCard(strings.get(R.string.insights_all)) {
            Text(
                strings.get(R.string.chat_context_session_total_note, c.requests),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Text(
                strings.get(R.string.chat_context_token_unit, formatExactTokens(c.totalTokens)),
                style = MaterialTheme.typography.titleLarge,
            )
            estimatedCost?.let { cost ->
                Metric(R.string.chat_context_estimated_cost, cost)
            }
            Count(R.string.chat_context_input_tokens, c.inputTokens)
            Count(R.string.chat_context_output_tokens, c.outputTokens)
            if (c.cacheReadTokens > 0L) Count(R.string.chat_context_cache_read, c.cacheReadTokens)
            c.cacheHitPercent(fullSession.protocol)?.let { hit ->
                Metric(R.string.chat_context_cache_hit_pct, strings.get(R.string.chat_context_percent_value, hit))
            }
            if (c.cacheWriteTokens > 0L) Count(R.string.insights_write, c.cacheWriteTokens)
            if (c.reasoningTokens > 0L) Count(R.string.chat_context_reasoning_tokens, c.reasoningTokens)
        }
        return
    }
    InsightCard(strings.get(if (page.older == null) R.string.insights_all else R.string.insights_partial)) {
        if (page.items.isNotEmpty()) Text(strings.get(R.string.insights_reported, stats.steps, page.items.size),
            style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        if (stats.steps > 0 || page.items.isEmpty()) {
            if (page.items.isEmpty() || page.items.any { it.usage?.inputTokens != null || it.usage?.outputTokens != null }) {
                Text(strings.get(R.string.chat_context_token_unit, formatExactTokens(stats.totalTokens)), style = MaterialTheme.typography.titleLarge)
            }
            Count(R.string.chat_context_input_tokens, stats.totalInputTokens.takeIf { page.items.isEmpty() || page.items.any { it.usage?.inputTokens != null } })
            Count(R.string.chat_context_output_tokens, stats.totalOutputTokens.takeIf { page.items.isEmpty() || page.items.any { it.usage?.outputTokens != null } })
            if (stats.totalCacheReadTokens > 0) Count(R.string.chat_context_cache_read, stats.totalCacheReadTokens)
            stats.cacheHitPercent?.let { Metric(R.string.chat_context_cache_hit_pct, strings.get(R.string.chat_context_percent_value, it)) }
            if (stats.totalCacheWriteTokens > 0) Count(R.string.insights_write, stats.totalCacheWriteTokens)
            if (stats.totalReasoningTokens > 0) Count(R.string.chat_context_reasoning_tokens, stats.totalReasoningTokens)
        }
    }
}

@Composable
private fun RequestDetails(request: RequestUsage) {
    val strings = uiStrings()
    InsightCard(strings.get(if (request.kept) R.string.insights_request else R.string.insights_other, request.sequence)) {
        val usage = request.usage
        if (usage == null) Hint(R.string.insights_missing) else {
            Count(R.string.chat_context_input_tokens, usage.inputTokens)
            Count(R.string.chat_context_output_tokens, usage.outputTokens)
            usage.cacheReadTokens?.let { Count(R.string.chat_context_cache_read, it) }
            usage.cacheWriteTokens?.let { Count(R.string.insights_write, it) }
            usage.reasoningTokens?.let { Count(R.string.chat_context_reasoning_tokens, it) }
        }
    }
}

@Composable
private fun SummaryDetails(
    state: ChatState,
    read: (suspend (String) -> ContextSummary?)?,
    modifier: Modifier,
) {
    val session = state.sessionId
    val status = state.compactionStatus
    val titleRes = state.compactionLabel()
    val strings = uiStrings()
    val context = LocalContext.current
    val clipboard = LocalClipboard.current
    val scope = rememberCoroutineScope()
    var value by remember(session, status) { mutableStateOf<ContextSummary?>(null) }
    var failed by remember(session, status) { mutableStateOf(false) }
    var busy by remember(session, status) { mutableStateOf(true) }
    var retry by remember(session) { mutableIntStateOf(0) }
    LaunchedEffect(session, status, retry) {
        busy = true
        failed = false
        try { value = session?.let { read?.invoke(it) } }
        catch (cancelled: CancellationException) { throw cancelled }
        catch (_: Exception) { failed = true }
        finally { busy = false }
    }
    val summary = value
    LazyColumn(modifier, verticalArrangement = Arrangement.spacedBy(10.dp), contentPadding = PaddingValues(bottom = 12.dp)) {
        if (titleRes != null) {
            item {
                InsightCard(strings.get(titleRes)) {
                    val latest = status?.takeUnless { state.compacting && it.status != CompactionStatus.RUNNING }
                    latest?.beforeEstimatedTokens?.let { Count(R.string.insights_before, it) }
                    latest?.afterEstimatedTokens?.let { Count(R.string.insights_post, it) }
                    latest?.estimatedReduction()?.let { Count(R.string.context_estimated_reduction, it) }
                    latest?.reason?.takeIf { it.isNotBlank() }?.let { reason ->
                        Text(
                            strings.get(R.string.compaction_status_reason, reason),
                            style = MaterialTheme.typography.bodySmall,
                            color = if (latest.status == CompactionStatus.FAILED) {
                                MaterialTheme.colorScheme.error
                            } else {
                                MaterialTheme.colorScheme.onSurfaceVariant
                            },
                        )
                    }
                    Hint(R.string.context_estimate_note)
                }
            }
        }
        when {
            busy -> item { Hint(R.string.insights_loading) }
            failed -> item {
                Hint(R.string.insights_failed)
                ThetaTextButton({ retry++ }) { Text(strings.get(R.string.insights_retry)) }
            }
            summary == null -> item { Hint(R.string.insights_summary_empty) }
            else -> {
                item {
                    InsightCard(strings.get(R.string.insights_coverage, summary.coveredMessages, summary.remainingMessages)) {
                        Count(R.string.insights_before, summary.beforeEstimatedTokens)
                        Count(R.string.insights_post, summary.afterEstimatedTokens)
                        ThetaTextButton(onClick = {
                            scope.launch {
                                val result = try {
                                    clipboard.setClipEntry(ClipEntry(ClipData.newPlainText(String(), summary.text)))
                                    R.string.insights_copied
                                } catch (cancelled: CancellationException) { throw cancelled }
                                catch (_: Exception) { R.string.insights_copy_failed }
                                Toast.makeText(context, strings.get(result), Toast.LENGTH_SHORT).show()
                            }
                        }) { Text(strings.get(R.string.insights_copy)) }
                    }
                }
                item { SelectionContainer { Text(summary.text, style = MaterialTheme.typography.bodyMedium) } }
                item { Hint(R.string.insights_info) }
            }
        }
    }
}

@Composable
private fun InsightCard(title: String, content: @Composable ColumnScope.() -> Unit) {
    SettingsCard {
        Column(Modifier.fillMaxWidth().padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(title, style = MaterialTheme.typography.titleMedium)
            content()
        }
    }
}

@Composable
private fun Hint(label: Int) {
    Text(uiStrings().get(label), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
}

@Composable
private fun Count(label: Int, count: Long?) {
    Metric(label, count?.let(::formatExactTokens) ?: uiStrings().get(R.string.insights_unknown))
}

@Composable
private fun Metric(label: Int, value: String) {
    FlowRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
        Text(uiStrings().get(label), Modifier.padding(end = 12.dp), style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant)
        Text(value, style = MaterialTheme.typography.labelLarge)
    }
}
