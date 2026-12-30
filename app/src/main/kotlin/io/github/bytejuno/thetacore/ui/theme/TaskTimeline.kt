package io.github.bytejuno.thetacore.ui.theme

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp

/** Keep the marker centered on the first line as the font scales and the entry expands. */
@Composable
internal fun TaskTimelineEntry(
    first: Boolean,
    last: Boolean,
    marker: Color,
    modifier: Modifier = Modifier,
    content: @Composable ColumnScope.() -> Unit,
) {
    val rail = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.16f)
    val lineHeight = MaterialTheme.typography.titleSmall.lineHeight
    Column(
        modifier.fillMaxWidth().drawBehind {
            val inset = 6.dp.toPx()
            val x = if (layoutDirection == LayoutDirection.Ltr) inset else size.width - inset
            val y = 8.dp.toPx() + lineHeight.toPx() / 2
            val gap = 7.dp.toPx()
            if (!first) drawLine(rail, Offset(x, 0f), Offset(x, y - gap), 1.dp.toPx())
            if (!last) drawLine(rail, Offset(x, y + gap), Offset(x, size.height), 1.dp.toPx())
            drawCircle(marker, 4.dp.toPx(), Offset(x, y))
        }.padding(start = 22.dp, top = 8.dp, bottom = 8.dp),
        content = content,
    )
}
