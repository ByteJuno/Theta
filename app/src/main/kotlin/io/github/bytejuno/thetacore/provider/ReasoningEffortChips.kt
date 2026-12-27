package io.github.bytejuno.thetacore.provider

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.runtime.Composable
import androidx.compose.ui.unit.dp
import io.github.bytejuno.thetacore.R
import io.github.bytejuno.thetacore.ui.theme.ThetaFilterChip
import io.github.bytejuno.thetacore.uiStrings

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun ReasoningEffortMultiSelectChips(
    options: List<String>,
    selected: List<String>,
    enabled: Boolean,
    showAutoChip: Boolean = false,
    autoSelected: Boolean = false,
    onSelectAuto: (() -> Unit)? = null,
    onToggleLevel: (String) -> Unit,
) {
    val strings = uiStrings()
    FlowRow(
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        if (showAutoChip && onSelectAuto != null) {
            ThetaFilterChip(
                selected = autoSelected,
                onClick = onSelectAuto,
                label = strings.get(R.string.model_remote_reasoning_auto),
                enabled = enabled,
            )
        }
        options.forEach { level ->
            val isSelected = selected.any { it.equals(level, ignoreCase = true) }
            val label = reasoningLevelLabelRes(level)?.let(strings::get) ?: level
            ThetaFilterChip(
                selected = isSelected,
                onClick = { onToggleLevel(level) },
                label = label,
                enabled = enabled,
            )
        }
    }
}
