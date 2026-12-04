package io.github.bytejuno.thetacore.provider

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import io.github.bytejuno.thetacore.R
import io.github.bytejuno.thetacore.ui.theme.ThetaFilterChip
import io.github.bytejuno.thetacore.ui.theme.ThetaTextField
import io.github.bytejuno.thetacore.uiStrings

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun GeminiModelOptions(model: EnabledModel, enabled: Boolean, change: (EnabledModel) -> Unit) {
    val strings = uiStrings()
    var tokens by remember(model.modelId, model.parameters.maxOutputTokens) {
        mutableStateOf(model.parameters.maxOutputTokens?.toString().orEmpty())
    }
    val invalid = tokens.isNotEmpty() && tokens.toIntOrNull()?.let { it > 0 } != true
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        ThetaTextField(tokens, { value ->
            tokens = value
            if (value.isEmpty() || value.toIntOrNull()?.let { it > 0 } == true)
                change(model.copy(parameters = anthropicParameters(model.parameters, maxTokens = value.toIntOrNull())))
        }, enabled = enabled, isError = invalid, modifier = Modifier.fillMaxWidth(),
            label = { Text(strings.get(R.string.gemini_max_tokens)) },
            supportingText = { Text(strings.get(if (invalid) R.string.gemini_tokens_invalid else R.string.gemini_tokens_hint)) })
        Text(strings.get(R.string.gemini_thinking))
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            GeminiEffort.entries.forEach { choice ->
                ThetaFilterChip(model.parameters.reasoningLevel == choice.wire,
                    { change(model.withSelectedReasoningLevel(choice.wire)) },
                    strings.get(choice.label), enabled = enabled)
            }
        }
        Text(strings.get(R.string.gemini_thinking_hint))
    }
}
