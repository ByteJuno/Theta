package io.github.bytejuno.thetacore.chat

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import io.github.bytejuno.thetacore.R
import io.github.bytejuno.thetacore.UiStrings
import io.github.bytejuno.thetacore.provider.availableChatModel
import io.github.bytejuno.thetacore.provider.isExplicitOffReasoningLevel
import io.github.bytejuno.thetacore.provider.reasoningOptions
import io.github.bytejuno.thetacore.ui.theme.ThetaFilterChip
import io.github.bytejuno.thetacore.ui.theme.ThetaMascot
import io.github.bytejuno.thetacore.uiStrings

private fun effortLabel(strings: UiStrings, level: String?): String = when {
    level == null -> strings.get(R.string.reasoning_level_default)
    isExplicitOffReasoningLevel(level) -> strings.get(R.string.reasoning_level_none)
    else -> formatReasoningEffortLabel(strings, level)
}

@Composable
internal fun ComposerModelButton(
    snapshot: ChatUiSnapshot, enabled: Boolean, quick: Boolean = false, onClick: () -> Unit,
) {
    val strings = uiStrings()
    val colors = MaterialTheme.colorScheme
    val catalog = snapshot.models.catalog
    val model = catalog.availableChatModel()
    val name = snapshot.remote?.state?.model?.ifBlank { strings.get(R.string.remote_settings) }
        ?: model?.label ?: strings.get(R.string.quick_model_choose)
    val adjustable = snapshot.remote == null && remember(catalog) { catalog.reasoningOptions().isNotEmpty() }
    val effort = if (adjustable) effortLabel(strings, model?.parameters?.reasoningLevel) else null
    val title = if (quick) strings.get(R.string.quick_model_title) else strings.get(R.string.chat_composer_model, name)
    val description = effort?.let { strings.get(R.string.chat_reasoning_chip_cd, it) }
    val style = if (quick) MaterialTheme.typography.labelLarge else MaterialTheme.typography.labelMedium
    val paper = if (colors.surface.luminance() < 0.5f) colors.surfaceContainerHigh else colors.surfaceContainerLowest
    Box(Modifier.widthIn(max = if (quick) 280.dp else 164.dp).heightIn(min = 48.dp).clip(CircleShape)
        .clickable(enabled = enabled, role = Role.Button, onClick = onClick)
        .semantics {
            contentDescription = title
            if (description != null) stateDescription = description
        }, contentAlignment = Alignment.CenterStart) {
        Row(Modifier.then(if (quick) Modifier.background(paper, CircleShape) else Modifier)
            .padding(horizontal = if (quick) 10.dp else 6.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
            if (quick) ThetaMascot(Modifier.size(22.dp), active = snapshot.chat.active)
            Text(name, Modifier.weight(1f, fill = false).then(if (quick) Modifier else Modifier.clearAndSetSemantics {}),
                color = if (quick) colors.onSurface else colors.onSurfaceVariant, style = style,
                maxLines = 1, overflow = TextOverflow.Ellipsis)
            if (effort != null) {
                Text(strings.get(R.string.chat_model_effort_suffix, effort), Modifier.widthIn(max = 76.dp).clearAndSetSemantics {},
                    color = colors.primary, style = style, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
            Icon(painterResource(R.drawable.ic_chat_chevron_down), null,
                Modifier.size(14.dp), tint = colors.onSurfaceVariant)
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun ModelEffortOptions(
    model: String, current: String?, choices: List<String?>, enabled: Boolean, select: (String?) -> Unit,
) {
    val strings = uiStrings()
    Column(Modifier.fillMaxWidth().padding(vertical = 4.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(strings.get(R.string.chat_model_effort), Modifier.semantics { heading() },
                style = MaterialTheme.typography.titleSmall)
            Text(model, Modifier.weight(1f), style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            choices.forEach { level ->
                ThetaFilterChip(level.equals(current, ignoreCase = true), { select(level) },
                    effortLabel(strings, level), enabled = enabled)
            }
        }
    }
}
