package io.github.bytejuno.thetacore.ui.theme

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.constrainHeight
import androidx.compose.ui.unit.constrainWidth
import androidx.compose.ui.unit.dp
import io.github.bytejuno.thetacore.R
import io.github.bytejuno.thetacore.uiStrings

/** Close belongs to the sheet. Back belongs to the current step inside it. */
@Composable
internal fun ThetaSheetHeader(
    title: String,
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier,
    back: Boolean = false,
    enabled: Boolean = true,
    navigationLabel: String = uiStrings().get(if (back) R.string.back else R.string.close),
    actions: @Composable RowScope.() -> Unit = {},
) {
    Row(modifier.fillMaxWidth().heightIn(min = 48.dp), verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        if (back) ThetaSheetNavigation(onDismiss, back = true, enabled = enabled, label = navigationLabel)
        Text(title, Modifier.weight(1f).semantics { heading() }, style = MaterialTheme.typography.titleLarge,
            maxLines = 2, overflow = TextOverflow.Ellipsis)
        actions()
        if (!back) ThetaSheetNavigation(onDismiss, enabled = enabled, label = navigationLabel)
    }
}

@Composable
internal fun ThetaSheetNavigation(
    onClick: () -> Unit,
    back: Boolean = false,
    enabled: Boolean = true,
    label: String = uiStrings().get(if (back) R.string.back else R.string.close),
) {
    val colors = MaterialTheme.colorScheme
    ThetaIconButton(onClick = onClick, enabled = enabled, modifier = Modifier.size(48.dp),
        contentColor = colors.onSurfaceVariant) {
        Box(Modifier.size(34.dp).background(colors.onSurface.copy(alpha = 0.07f), CircleShape),
            contentAlignment = Alignment.Center) {
            Icon(painterResource(if (back) R.drawable.ic_settings_back else R.drawable.ic_floating_close),
                label, Modifier.size(if (back) 20.dp else 18.dp))
        }
    }
}

@Composable
internal fun ThetaSheetAction(label: String, icon: Int, enabled: Boolean = true, onClick: () -> Unit) {
    ThetaIconButton(onClick, enabled = enabled, modifier = Modifier.size(48.dp),
        contentColor = MaterialTheme.colorScheme.primary) {
        Icon(painterResource(icon), label, Modifier.size(22.dp))
    }
}

@Composable
internal fun ThetaActionLabel(label: String, icon: Int) {
    Icon(painterResource(icon), null, Modifier.size(20.dp))
    Spacer(Modifier.width(6.dp))
    Text(label, textAlign = TextAlign.Center)
}

@Composable
internal fun ThetaDisclosureRow(label: String, expanded: Boolean, onClick: () -> Unit) {
    ThetaTextButton(onClick, Modifier.fillMaxWidth(), contentColor = MaterialTheme.colorScheme.onSurface) {
        Text(label, Modifier.weight(1f))
        ThetaExpandChevron(expanded)
    }
}

/** A small set of peer commands. Only use with buttons that support intrinsic measurement. */
@Composable
internal fun ThetaActionGroup(modifier: Modifier = Modifier, content: @Composable () -> Unit) {
    Layout(content = content, modifier = modifier.fillMaxWidth()) { actions, constraints ->
        if (actions.isEmpty()) return@Layout layout(constraints.minWidth, constraints.minHeight) {}
        val gap = 8.dp.roundToPx()
        val widest = actions.maxOf { it.maxIntrinsicWidth(Constraints.Infinity) }.coerceAtLeast(48.dp.roundToPx())
        val width = constraints.constrainWidth((widest + gap) * actions.size - gap)
        val capacity = ((width + gap) / (widest + gap)).coerceIn(1, 3)
        val lines = (actions.size + capacity - 1) / capacity
        val columns = (actions.size + lines - 1) / lines
        val rows = actions.chunked(columns).map { row ->
            val cell = (width - gap * (row.size - 1)) / row.size
            row.map { it.measure(Constraints.fixedWidth(cell)) }
        }
        val heights = rows.map { row -> row.maxOf { it.height } }
        val lineGap = 4.dp.roundToPx()
        layout(width, constraints.constrainHeight(heights.sum() + lineGap * (rows.size - 1))) {
            var y = 0
            rows.forEachIndexed { index, row ->
                var x = 0
                row.forEach { action ->
                    action.placeRelative(x, y + (heights[index] - action.height) / 2)
                    x += action.width + gap
                }
                y += heights[index] + lineGap
            }
        }
    }
}
