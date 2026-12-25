package io.github.bytejuno.thetacore.provider

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import io.github.bytejuno.thetacore.R
import io.github.bytejuno.thetacore.agent.provider.CustomBodyFilter
import io.github.bytejuno.thetacore.settings.SettingsCard
import io.github.bytejuno.thetacore.ui.theme.ThetaExpandable
import io.github.bytejuno.thetacore.ui.theme.ThetaSecondaryButton
import io.github.bytejuno.thetacore.ui.theme.ThetaTextField
import io.github.bytejuno.thetacore.uiStrings

@Composable
internal fun CustomBodyEditorCard(
    value: String,
    protocol: String,
    reasoningField: String?,
    hintRes: Int,
    enabled: Boolean,
    initiallyExpanded: Boolean = false,
    onChange: (String) -> Unit,
) {
    val strings = uiStrings()
    var expanded by remember { mutableStateOf(initiallyExpanded || value.isNotBlank()) }
    val parsed = remember(value, protocol, reasoningField) {
        CustomBodyFilter.parseJsonObject(value, protocol, reasoningField)
    }
    val keyCount = (parsed as? CustomBodyFilter.ParseResult.Valid)?.value?.size ?: 0
    val hasThinking = (parsed as? CustomBodyFilter.ParseResult.Valid)?.hasThinkingKeys == true
    val errorText = when (val invalid = (parsed as? CustomBodyFilter.ParseResult.Invalid)?.reason) {
        null -> null
        CustomBodyFilter.InvalidReason.TooLarge -> strings.get(R.string.provider_extra_body_too_large)
        CustomBodyFilter.InvalidReason.InvalidJson -> strings.get(R.string.model_invalid_json)
        CustomBodyFilter.InvalidReason.NotJsonObject -> strings.get(R.string.provider_extra_body_not_object)
        CustomBodyFilter.InvalidReason.BlankKey -> strings.get(R.string.provider_extra_body_blank_key)
        is CustomBodyFilter.InvalidReason.ReservedKey -> strings.get(R.string.provider_extra_body_reserved_key, invalid.key)
    }
    SettingsCard {
        Column(Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 6.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            ProviderExpandRow(
                label = strings.get(R.string.provider_extra_body_title),
                expanded = expanded,
                enabled = enabled,
            ) { expanded = !expanded }
            if (keyCount > 0) {
                Text(
                    strings.get(R.string.provider_extra_body_count, keyCount),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            ThetaExpandable(expanded, spacing = 8.dp) {
                ThetaTextField(
                    value = value,
                    onValueChange = onChange,
                    enabled = enabled,
                    isError = errorText != null,
                    minLines = 3,
                    maxLines = 8,
                    monospace = true,
                    modifier = Modifier.fillMaxWidth(),
                    label = { Text(strings.get(R.string.model_extra_body_json)) },
                    supportingText = {
                        Text(
                            text = errorText ?: strings.get(hintRes),
                            color = if (errorText != null) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    },
                )
                if (hasThinking && errorText == null) {
                    Text(
                        strings.get(R.string.provider_extra_body_thinking_warning),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.primary,
                    )
                }
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.End,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    ThetaSecondaryButton(
                        enabled = enabled && value.isNotBlank() && parsed is CustomBodyFilter.ParseResult.Valid,
                        onClick = {
                            CustomBodyFilter.formatJsonObject(value)?.let(onChange)
                        },
                    ) { Text(strings.get(R.string.provider_extra_body_format)) }
                }
            }
        }
    }
}
