package io.github.bytejuno.thetacore.usage

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import io.github.bytejuno.thetacore.R
import io.github.bytejuno.thetacore.settings.SettingsCard
import io.github.bytejuno.thetacore.settings.SettingsCardDivider
import io.github.bytejuno.thetacore.settings.SettingsLink
import io.github.bytejuno.thetacore.ui.theme.Corner
import io.github.bytejuno.thetacore.ui.theme.LocalThetaThemeTokens
import io.github.bytejuno.thetacore.ui.theme.ThetaBottomSheet
import io.github.bytejuno.thetacore.ui.theme.ThetaFilterChip
import io.github.bytejuno.thetacore.ui.theme.ThetaSearchField
import io.github.bytejuno.thetacore.ui.theme.ThetaTextButton
import io.github.bytejuno.thetacore.ui.theme.ThetaTextField
import io.github.bytejuno.thetacore.ui.theme.ThetaTonalButton
import io.github.bytejuno.thetacore.ui.theme.tabularNums
import io.github.bytejuno.thetacore.ui.theme.thetaShape
import io.github.bytejuno.thetacore.uiStrings
import top.yukonga.miuix.kmp.utils.overScrollVertical

private const val MAX_REFERENCE_ROWS = 12

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun ModelPriceEditSheet(
    modelId: String,
    resolved: ResolvedModelPrice?,
    hasCustomOverride: Boolean,
    referenceCatalog: List<ReferencePriceCandidate> = emptyList(),
    onSave: (ModelPrice) -> Unit,
    onReset: () -> Unit,
    onDismiss: () -> Unit,
) {
    val strings = uiStrings()
    val hyper = LocalThetaThemeTokens.current.hyper
    val initial = resolved?.price
    var currency by remember(modelId) { mutableStateOf(initial?.currency ?: PriceCurrency.USD) }
    var inputText by remember(modelId) { mutableStateOf(formatPriceDraft(initial?.inputPerMillion)) }
    var outputText by remember(modelId) { mutableStateOf(formatPriceDraft(initial?.outputPerMillion)) }
    var cacheReadText by remember(modelId) { mutableStateOf(formatPriceDraft(initial?.cacheReadPerMillion)) }
    var cacheWriteText by remember(modelId) { mutableStateOf(formatPriceDraft(initial?.cacheWritePerMillion)) }
    var pickingReference by remember(modelId) { mutableStateOf(false) }
    var appliedReferenceLabel by remember(modelId) { mutableStateOf<String?>(null) }

    val inputVal = parseOptionalPriceInput(inputText)
    val outputVal = parseOptionalPriceInput(outputText)
    val cacheReadValid = cacheReadText.isBlank() || parseOptionalPriceInput(cacheReadText) != null
    val cacheWriteValid = cacheWriteText.isBlank() || parseOptionalPriceInput(cacheWriteText) != null
    val candidate = if (inputVal != null && outputVal != null && cacheReadValid && cacheWriteValid) {
        ModelPrice(
            inputPerMillion = inputVal,
            outputPerMillion = outputVal,
            cacheReadPerMillion = parseOptionalPriceInput(cacheReadText),
            cacheWritePerMillion = parseOptionalPriceInput(cacheWriteText),
            currency = currency,
        )
    } else null

    ThetaBottomSheet(onDismissRequest = onDismiss, skipPartiallyExpanded = true) {
        if (pickingReference) {
            ReferencePricePickerContent(
                targetModelId = modelId,
                initialCurrency = currency,
                referenceCatalog = referenceCatalog,
                hyper = hyper,
                onBack = { pickingReference = false },
                onApply = { ref, scaled ->
                    currency = scaled.currency
                    inputText = formatPriceDraft(scaled.inputPerMillion)
                    outputText = formatPriceDraft(scaled.outputPerMillion)
                    cacheReadText = formatPriceDraft(scaled.cacheReadPerMillion)
                    cacheWriteText = formatPriceDraft(scaled.cacheWritePerMillion)
                    appliedReferenceLabel = strings.get(
                        R.string.usage_price_ref_row_applied,
                        ref.modelId,
                        formatPriceRateSummary(scaled),
                    )
                    pickingReference = false
                },
            )
            return@ThetaBottomSheet
        }
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .navigationBarsPadding()
                .padding(horizontal = if (hyper) 0.dp else 16.dp)
                .testTag(UsageUiKeys.PRICE_SHEET),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Column(
                modifier = Modifier
                    .weight(1f, fill = false)
                    .then(if (hyper) Modifier.overScrollVertical() else Modifier)
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    Text(strings.get(R.string.usage_price_edit_title), style = MaterialTheme.typography.titleLarge)
                    Text(modelId, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                if (resolved != null) {
                    Text(
                        strings.get(
                            R.string.usage_price_active_hint,
                            strings.get(priceSourceLabelRes(resolved.source)),
                            formatPriceRateSummary(resolved.price),
                        ),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                if (referenceCatalog.isNotEmpty()) {
                    SettingsCard(Modifier.testTag(UsageUiKeys.PRICE_REFERENCE_BUTTON)) {
                        SettingsLink(
                            title = strings.get(R.string.usage_price_ref_row_title),
                            summary = appliedReferenceLabel ?: strings.get(R.string.usage_price_ref_row_summary),
                            onClick = { pickingReference = true },
                        )
                    }
                }
                Text(strings.get(R.string.usage_price_currency), style = MaterialTheme.typography.titleSmall)
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    PriceCurrency.entries.forEach { item ->
                        ThetaFilterChip(
                            selected = currency == item,
                            onClick = { currency = item },
                            label = formatCurrencyChipLabel(item),
                        )
                    }
                }
                ThetaTextField(
                    value = inputText,
                    onValueChange = { inputText = it },
                    singleLine = true,
                    isError = inputText.isNotBlank() && inputVal == null,
                    modifier = Modifier.fillMaxWidth(),
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                    label = { Text(strings.get(R.string.usage_price_input)) },
                )
                ThetaTextField(
                    value = outputText,
                    onValueChange = { outputText = it },
                    singleLine = true,
                    isError = outputText.isNotBlank() && outputVal == null,
                    modifier = Modifier.fillMaxWidth(),
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                    label = { Text(strings.get(R.string.usage_price_output)) },
                )
                ThetaTextField(
                    value = cacheReadText,
                    onValueChange = { cacheReadText = it },
                    singleLine = true,
                    isError = !cacheReadValid,
                    modifier = Modifier.fillMaxWidth(),
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                    label = { Text(strings.get(R.string.usage_price_cache_read)) },
                )
                ThetaTextField(
                    value = cacheWriteText,
                    onValueChange = { cacheWriteText = it },
                    singleLine = true,
                    isError = !cacheWriteValid,
                    modifier = Modifier.fillMaxWidth(),
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                    label = { Text(strings.get(R.string.usage_price_cache_write)) },
                )
                Text(
                    strings.get(
                        if (inputText.isNotBlank() && outputText.isNotBlank() && candidate == null) {
                            R.string.usage_price_invalid
                        } else {
                            R.string.usage_price_per_million_hint
                        },
                    ),
                    style = MaterialTheme.typography.bodySmall,
                    color = if (inputText.isNotBlank() && outputText.isNotBlank() && candidate == null) {
                        MaterialTheme.colorScheme.error
                    } else {
                        MaterialTheme.colorScheme.onSurfaceVariant
                    },
                )
                if (hasCustomOverride) {
                    ThetaTextButton(
                        onClick = { onReset(); onDismiss() },
                        modifier = Modifier.heightIn(min = 48.dp),
                        contentColor = MaterialTheme.colorScheme.error,
                    ) {
                        Text(strings.get(R.string.usage_price_reset))
                    }
                }
            }
            ThetaTonalButton(
                enabled = candidate != null,
                onClick = { candidate?.let { onSave(it); onDismiss() } },
                modifier = Modifier.fillMaxWidth().padding(bottom = 8.dp),
            ) {
                Text(strings.get(R.string.chat_save))
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ReferencePricePickerContent(
    targetModelId: String,
    initialCurrency: PriceCurrency,
    referenceCatalog: List<ReferencePriceCandidate>,
    hyper: Boolean,
    onBack: () -> Unit,
    onApply: (ReferencePriceCandidate, ModelPrice) -> Unit,
) {
    val strings = uiStrings()
    val colors = MaterialTheme.colorScheme
    val tokens = LocalThetaThemeTokens.current
    var query by remember(targetModelId) { mutableStateOf(String()) }
    var selected by remember(targetModelId) { mutableStateOf<ReferencePriceCandidate?>(null) }
    var multiplierText by remember(targetModelId) { mutableStateOf(formatPriceDraft(1.0)) }
    var targetCurrency by remember(targetModelId) { mutableStateOf(initialCurrency) }
    var fxText by remember(targetModelId) { mutableStateOf(formatPriceDraft(DEFAULT_USD_TO_CNY_RATE)) }

    val matches = remember(referenceCatalog, query, targetModelId) {
        UsagePricingCatalog.searchReferencePrices(
            catalog = referenceCatalog,
            query = query,
            targetModelId = targetModelId,
            limit = MAX_REFERENCE_ROWS,
        )
    }
    val multiplier = parseOptionalPriceInput(multiplierText)
    val fxRate = if (targetCurrency == PriceCurrency.CNY) parsePositiveDecimalInput(fxText) else DEFAULT_USD_TO_CNY_RATE
    val preview = remember(selected, multiplier, targetCurrency, fxRate) {
        val ref = selected ?: return@remember null
        val mult = multiplier ?: return@remember null
        val fx = fxRate ?: return@remember null
        scaleModelPrice(ref.price, mult, targetCurrency, fx)
    }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .navigationBarsPadding()
            .padding(horizontal = if (hyper) 0.dp else 16.dp)
            .testTag(UsageUiKeys.PRICE_SHEET),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(strings.get(R.string.usage_price_ref_picker_title), style = MaterialTheme.typography.titleLarge)
                Text(
                    targetModelId,
                    style = MaterialTheme.typography.bodySmall,
                    color = colors.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            ThetaTextButton(onClick = onBack) {
                Text(strings.get(R.string.usage_price_ref_back))
            }
        }
        Column(
            modifier = Modifier
                .weight(1f, fill = false)
                .then(if (hyper) Modifier.overScrollVertical() else Modifier)
                .verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            ThetaSearchField(
                query = query,
                onQueryChange = { query = it },
                placeholder = strings.get(R.string.usage_price_ref_search_hint),
                modifier = Modifier.fillMaxWidth().testTag(UsageUiKeys.PRICE_REFERENCE_SEARCH),
                onClear = { query = String() },
            )
            SettingsCard {
                if (matches.isEmpty()) {
                    Text(
                        strings.get(R.string.usage_price_ref_empty),
                        modifier = Modifier.fillMaxWidth().padding(tokens.pageInset),
                        style = MaterialTheme.typography.bodySmall,
                        color = colors.onSurfaceVariant,
                    )
                } else {
                    matches.forEachIndexed { index, item ->
                        if (index > 0) SettingsCardDivider()
                        val isSelected = selected?.modelId == item.modelId
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(thetaShape(Corner.TILE))
                                .background(if (isSelected) colors.primaryContainer.copy(alpha = 0.45f) else Color.Transparent)
                                .clickable(role = Role.Button) { selected = item }
                                .testTag(UsageUiKeys.priceReferenceRow(item.modelId))
                                .padding(horizontal = tokens.pageInset, vertical = 10.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(10.dp),
                        ) {
                            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                                Text(
                                    item.modelId,
                                    style = MaterialTheme.typography.bodyMedium,
                                    fontWeight = if (isSelected) FontWeight.SemiBold else FontWeight.Normal,
                                    color = if (isSelected) colors.primary else colors.onSurface,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                                Text(
                                    strings.get(priceSourceLabelRes(item.source)),
                                    style = MaterialTheme.typography.labelSmall,
                                    color = colors.onSurfaceVariant,
                                )
                            }
                            Text(
                                formatPriceRateSummary(item.price),
                                style = MaterialTheme.typography.labelMedium.tabularNums(),
                                color = if (isSelected) colors.primary else colors.onSurfaceVariant,
                            )
                        }
                    }
                }
            }
            if (selected != null) {
                Text(strings.get(R.string.usage_price_ref_multiplier_title), style = MaterialTheme.typography.titleSmall)
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    PRICE_MULTIPLIER_PRESETS.forEach { preset ->
                        ThetaFilterChip(
                            selected = multiplier == preset,
                            onClick = { multiplierText = formatPriceDraft(preset) },
                            label = formatMultiplierChipLabel(preset),
                        )
                    }
                }
                ThetaTextField(
                    value = multiplierText,
                    onValueChange = { multiplierText = it },
                    singleLine = true,
                    isError = multiplier == null,
                    modifier = Modifier.fillMaxWidth().testTag(UsageUiKeys.PRICE_REFERENCE_MULTIPLIER),
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                    label = { Text(strings.get(R.string.usage_price_ref_multiplier_label)) },
                )
                Text(strings.get(R.string.usage_price_currency), style = MaterialTheme.typography.titleSmall)
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    PriceCurrency.entries.forEach { item ->
                        ThetaFilterChip(
                            selected = targetCurrency == item,
                            onClick = { targetCurrency = item },
                            label = formatCurrencyChipLabel(item),
                        )
                    }
                }
                if (targetCurrency == PriceCurrency.CNY) {
                    ThetaTextField(
                        value = fxText,
                        onValueChange = { fxText = it },
                        singleLine = true,
                        isError = fxRate == null,
                        modifier = Modifier.fillMaxWidth().testTag(UsageUiKeys.PRICE_REFERENCE_FX),
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                        label = { Text(strings.get(R.string.usage_price_ref_fx_label)) },
                    )
                }
                preview?.let { converted ->
                    SettingsCard {
                        Column(
                            modifier = Modifier.fillMaxWidth().padding(tokens.pageInset),
                            verticalArrangement = Arrangement.spacedBy(4.dp),
                        ) {
                            Text(
                                strings.get(R.string.usage_price_ref_preview_title),
                                style = MaterialTheme.typography.labelMedium,
                                color = colors.onSurfaceVariant,
                            )
                            Text(
                                formatPriceRateSummary(converted),
                                style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.SemiBold).tabularNums(),
                                color = colors.primary,
                            )
                            val cr = converted.cacheReadPerMillion
                            val cw = converted.cacheWritePerMillion
                            if (cr != null && cw != null) {
                                Text(
                                    strings.get(
                                        R.string.usage_price_ref_preview_cache,
                                        formatSingleRate(cr, converted.currency),
                                        formatSingleRate(cw, converted.currency),
                                    ),
                                    style = MaterialTheme.typography.labelSmall.tabularNums(),
                                    color = colors.onSurfaceVariant,
                                )
                            } else if (cr != null) {
                                Text(
                                    strings.get(
                                        R.string.usage_price_ref_preview_cache_read,
                                        formatSingleRate(cr, converted.currency),
                                    ),
                                    style = MaterialTheme.typography.labelSmall.tabularNums(),
                                    color = colors.onSurfaceVariant,
                                )
                            }
                        }
                    }
                }
            }
        }
        ThetaTonalButton(
            enabled = selected != null && preview != null,
            onClick = {
                val ref = selected ?: return@ThetaTonalButton
                val scaled = preview ?: return@ThetaTonalButton
                onApply(ref, scaled)
            },
            modifier = Modifier
                .fillMaxWidth()
                .padding(bottom = 8.dp)
                .testTag(UsageUiKeys.PRICE_REFERENCE_APPLY),
        ) {
            Text(strings.get(R.string.usage_price_ref_apply))
        }
    }
}

internal fun priceSourceLabelRes(source: PriceSource): Int = when (source) {
    PriceSource.CUSTOM -> R.string.usage_price_custom
    PriceSource.SYNCED -> R.string.usage_price_synced
    PriceSource.BUILTIN -> R.string.usage_price_builtin
}
