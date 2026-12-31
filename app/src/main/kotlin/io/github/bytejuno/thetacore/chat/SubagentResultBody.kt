package io.github.bytejuno.thetacore.chat

import io.github.bytejuno.thetacore.ui.theme.ThetaTabContent
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import io.github.bytejuno.thetacore.R
import io.github.bytejuno.thetacore.chat.markdown.markdownOverflow
import io.github.bytejuno.thetacore.ui.theme.ThetaExpandChevron
import io.github.bytejuno.thetacore.uiStrings

/** Only the header toggles disclosure; a drag or text selection never collapses the result. */
@Composable
internal fun SubagentResultBody(output: String, truncated: Boolean) {
    val strings = uiStrings()
    val colors = MaterialTheme.colorScheme
    var expanded by rememberSaveable(output, truncated) { mutableStateOf(false) }
    var clipped by remember(output) { mutableStateOf(false) }
    val toggle = clipped || expanded
    if (toggle || truncated) {
        val header = if (toggle) Modifier.timelineToggle(expanded) { expanded = !expanded }
            .heightIn(min = 44.dp) else Modifier
        Row(Modifier.fillMaxWidth().then(header), verticalAlignment = Alignment.CenterVertically) {
            Text(strings.get(when {
                truncated -> R.string.subagent_result_preview
                expanded -> R.string.chat_result
                else -> R.string.subagents_expand_result
            }), Modifier.weight(1f), style = MaterialTheme.typography.labelMedium, color = colors.onSurfaceVariant)
            if (toggle) ThetaExpandChevron(expanded)
        }
    }
    if (truncated && output.isBlank()) return
    ThetaTabContent(expanded, Modifier.fillMaxWidth()) { showAll ->
        if (showAll) {
            val height = LocalWindowInfo.current.containerSize.height
            val limit = with(LocalDensity.current) { (height.toDp() * 0.28f).coerceIn(112.dp, 208.dp) }
            val scroll = rememberScrollState()
            Box(Modifier.fillMaxWidth().heightIn(max = limit)
                .markdownOverflow(scroll, colors.onSurfaceVariant.copy(alpha = 0.55f), vertical = true)
                .verticalScroll(scroll).padding(end = 10.dp)) {
                SelectionContainer { Text(output, style = MaterialTheme.typography.bodyMedium) }
            }
        } else SelectionContainer {
            Text(output, style = MaterialTheme.typography.bodyMedium, maxLines = 5, overflow = TextOverflow.Ellipsis,
                onTextLayout = { clipped = it.hasVisualOverflow })
        }
    }
}
