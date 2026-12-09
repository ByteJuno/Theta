package io.github.bytejuno.thetacore.provider

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.Text
import androidx.compose.material3.MaterialTheme
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import io.github.bytejuno.thetacore.R
import io.github.bytejuno.thetacore.ui.theme.ThetaFilterChip
import io.github.bytejuno.thetacore.ui.theme.ThetaTextField
import io.github.bytejuno.thetacore.uiStrings

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun AnthropicModelOptions(model: EnabledModel, enabled: Boolean, change: (EnabledModel) -> Unit, validity: (Boolean) -> Unit) {
    val strings = uiStrings()
    var tokens by remember(model.modelId, model.parameters.maxOutputTokens) {
        mutableStateOf(model.parameters.maxOutputTokens?.toString().orEmpty())
    }
    val invalid = tokens.isNotEmpty() && tokens.toIntOrNull()?.let { it > 0 } != true
    LaunchedEffect(invalid) { validity(!invalid) }
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        ThetaTextField(tokens, { input ->
            tokens = input
            validity(input.isEmpty() || input.toIntOrNull()?.let { it > 0 } == true)
            if (input.isEmpty() || input.toIntOrNull()?.let { it > 0 } == true)
                change(model.copy(parameters = anthropicParameters(model.parameters, maxTokens = input.toIntOrNull())))
        }, enabled = enabled, isError = invalid, modifier = Modifier.fillMaxWidth(),
            singleLine = true, keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
            label = { Text(strings.get(R.string.anthropic_max_tokens)) },
            supportingText = { Text(strings.get(if (invalid) R.string.anthropic_tokens_invalid else R.string.anthropic_tokens_hint),
                style = MaterialTheme.typography.bodySmall,
                color = if (invalid) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant) })
        Text(strings.get(R.string.anthropic_effort), style = MaterialTheme.typography.titleSmall)
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            AnthropicEffort.entries.forEach { choice ->
                val effort = choice.wire; val label = choice.label
                ThetaFilterChip(model.parameters.reasoningLevel == effort,
                    { change(model.withSelectedReasoningLevel(effort)) },
                    strings.get(label), enabled = enabled)
            }
        }
        Text(strings.get(R.string.anthropic_effort_hint), style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

@Composable
internal fun AnthropicModelOptions(model: EnabledModel, enabled: Boolean, change: (EnabledModel) -> Unit) =
    AnthropicModelOptions(model, enabled, change, {})
