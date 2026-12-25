package io.github.bytejuno.thetacore.usage

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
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
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import io.github.bytejuno.thetacore.R
import io.github.bytejuno.thetacore.ui.theme.LocalThetaThemeTokens
import io.github.bytejuno.thetacore.ui.theme.ThetaBottomSheet
import io.github.bytejuno.thetacore.ui.theme.ThetaFilterChip
import io.github.bytejuno.thetacore.ui.theme.ThetaTextButton
import io.github.bytejuno.thetacore.ui.theme.ThetaTextField
import io.github.bytejuno.thetacore.ui.theme.ThetaTonalButton
import io.github.bytejuno.thetacore.uiStrings
import top.yukonga.miuix.kmp.utils.overScrollVertical

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun ModelPriceEditSheet(
    modelId: String,
    resolved: ResolvedModelPrice?,
    hasCustomOverride: Boolean,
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

internal fun priceSourceLabelRes(source: PriceSource): Int = when (source) {
    PriceSource.CUSTOM -> R.string.usage_price_custom
    PriceSource.SYNCED -> R.string.usage_price_synced
    PriceSource.BUILTIN -> R.string.usage_price_builtin
}
