package io.github.bytejuno.thetacore.settings

import androidx.compose.foundation.layout.*
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import io.github.bytejuno.thetacore.ui.theme.ThetaFilterChip
import io.github.bytejuno.thetacore.ui.theme.ThetaSegmentedTabs

/** Use a single track only if every translated label fits in its equal-width slot. */
@Composable
internal fun <T> SettingsFilterBar(
    entries: List<T>, selected: T, label: @Composable (T) -> String, select: (T) -> Unit,
) {
    if (entries.isEmpty()) return
    val labels = entries.map { label(it) }
    val measurer = rememberTextMeasurer()
    val style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.SemiBold)
    val widest = labels.maxOf { measurer.measure(it, style, softWrap = false).size.width }
    val slot = with(LocalDensity.current) { maxOf(64.dp, widest.toDp() + 24.dp) }
    val active = entries.indexOf(selected)
    BoxWithConstraints(Modifier.fillMaxWidth()) {
        if (active >= 0 && maxWidth >= slot * entries.size + 6.dp) {
            ThetaSegmentedTabs(labels, active, { select(entries[it]) }, compact = true, contentPadding = PaddingValues(0.dp))
        } else {
            FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                entries.forEachIndexed { i, entry ->
                    ThetaFilterChip(entry == selected, { select(entry) }, labels[i])
                }
            }
        }
    }
}
