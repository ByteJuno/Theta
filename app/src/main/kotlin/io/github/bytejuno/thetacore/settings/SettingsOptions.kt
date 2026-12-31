package io.github.bytejuno.thetacore.settings

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.unit.dp
import io.github.bytejuno.thetacore.R
import io.github.bytejuno.thetacore.ui.theme.LocalThetaThemeTokens
import io.github.bytejuno.thetacore.ui.theme.ThetaDropdownMenu
import io.github.bytejuno.thetacore.ui.theme.ThetaMenuItem
import io.github.bytejuno.thetacore.ui.theme.ThetaPageWindow
import io.github.bytejuno.thetacore.ui.theme.disabledContentColor
import io.github.bytejuno.thetacore.ui.theme.thetaIconPainter
import io.github.bytejuno.thetacore.ui.theme.thetaPopupSurfaceColors
import top.yukonga.miuix.kmp.basic.DropdownDefaults
import top.yukonga.miuix.kmp.preference.WindowDropdownPreference

/** Display one current value. Open the complete set of choices only on demand. */
@Composable
internal fun <T> SettingsOptions(title: String, choices: List<T>, selected: T, enabled: Boolean,
    label: @Composable (T) -> String, select: (T) -> Unit) {
    if (choices.isEmpty()) return
    val index = choices.indexOf(selected).coerceAtLeast(0)
    val labels = choices.map { label(it) }
    // Keep the title and value stacked when the system font is larger.
    if (LocalThetaThemeTokens.current.hyper && LocalDensity.current.fontScale < 1.3f) {
        val colors = MaterialTheme.colorScheme
        val isDark = colors.surface.luminance() < 0.5f
        val popupColors = thetaPopupSurfaceColors(colors, isDark)
        ThetaPageWindow {
            WindowDropdownPreference(
                title = title,
                items = labels,
                selectedIndex = index,
                enabled = enabled,
                dropdownColors = DropdownDefaults.dropdownColors(
                    contentColor = colors.onSurface,
                    summaryColor = colors.onSurfaceVariant,
                    containerColor = popupColors.container,
                    selectedContentColor = colors.primary,
                    selectedSummaryColor = colors.primary,
                    selectedContainerColor = colors.primaryContainer.copy(alpha = if (isDark) 0.28f else 0.45f),
                    selectedIndicatorColor = colors.primary,
                ),
                onSelectedIndexChange = { next ->
                    if (enabled && next in choices.indices && next != index) select(choices[next])
                },
            )
        }
    } else {
        var expanded by remember { mutableStateOf(false) }
        LaunchedEffect(enabled) { if (!enabled) expanded = false }
        Box(Modifier.fillMaxWidth()) {
            val trailing: @Composable () -> Unit = {
                Icon(thetaIconPainter(R.drawable.ic_chat_chevron_down), null, Modifier.size(18.dp),
                    tint = if (enabled) MaterialTheme.colorScheme.onSurfaceVariant
                        else MaterialTheme.colorScheme.disabledContentColor)
            }
            if (LocalThetaThemeTokens.current.hyper) {
                MiuixLink(title, labels[index], null, enabled, trailingContent = trailing) { expanded = true }
            } else {
                Md3Link(title, labels[index], enabled = enabled, trailingContent = trailing) { expanded = true }
            }
            ThetaDropdownMenu(expanded && enabled, { expanded = false }) {
                labels.forEachIndexed { i, text ->
                    ThetaMenuItem(text = { Text(text) },
                        modifier = Modifier.semantics { this.selected = i == index },
                        leadingIcon = {
                            if (i == index) Icon(thetaIconPainter(R.drawable.ic_chat_check), null)
                        }, onClick = {
                            expanded = false
                            if (enabled && i != index) select(choices[i])
                        },
                    )
                }
            }
        }
    }
}
