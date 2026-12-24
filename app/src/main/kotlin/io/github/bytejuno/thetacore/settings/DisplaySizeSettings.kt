package io.github.bytejuno.thetacore.settings

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import io.github.bytejuno.thetacore.R
import io.github.bytejuno.thetacore.ui.theme.*
import io.github.bytejuno.thetacore.uiStrings
import top.yukonga.miuix.kmp.squircle.squircleSurface
import kotlin.math.roundToInt

@Composable
internal fun DisplaySizeSettings(state: ThemePreferenceState, enabled: Boolean) {
    val strings = uiStrings()
    val sizes = state.preference.sizes
    var open by rememberSaveable { mutableStateOf(false) }
    SettingsCard {
        SettingsLink(strings.get(R.string.display_size_title),
            strings.get(R.string.display_size_summary, sizes.interfacePercent, sizes.messagePercent),
            enabled = enabled) { open = true }
    }
    if (open && !state.loading) {
        DisplaySizeDialog(sizes, enabled, dismiss = { open = false }) {
            state.setSizes(it)
            open = false
        }
    }
}

@Composable
private fun DisplaySizeDialog(saved: DisplaySizes, enabled: Boolean, dismiss: () -> Unit, apply: (DisplaySizes) -> Unit) {
    val strings = uiStrings()
    var ui by rememberSaveable(saved) { mutableIntStateOf(saved.interfacePercent) }
    var message by rememberSaveable(saved) { mutableIntStateOf(saved.messagePercent) }
    val draft = DisplaySizes(ui, message)
    ThetaDialog(title = strings.get(R.string.display_size_title), wide = true, onDismissRequest = dismiss,
        confirmLabel = strings.get(R.string.chat_save), confirmEnabled = enabled && draft != saved,
        onConfirm = { apply(draft) }, dismissLabel = strings.get(R.string.cancel)) {
        Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(8.dp)) {
            DisplayScaling(draft) { ThemeChatPreview() }
            SizeSlider(strings.get(R.string.display_size_ui), ui, DisplaySizes.INTERFACE_RANGE) { ui = it }
            SizeSlider(strings.get(R.string.display_size_message), message, DisplaySizes.MESSAGE_RANGE) { message = it }
            SettingsHintText(strings.get(R.string.display_size_hint))
            ThetaTextButton(modifier = Modifier.align(Alignment.CenterHorizontally), enabled = draft != DisplaySizes(),
                onClick = { ui = 100; message = 100 }) { Text(strings.get(R.string.subagents_reset)) }
        }
    }
}

@Composable
private fun SizeSlider(label: String, value: Int, bounds: IntRange, change: (Int) -> Unit) {
    val strings = uiStrings()
    Column {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically) {
            Text(label, Modifier.weight(1f), style = MaterialTheme.typography.titleMedium)
            Text(strings.get(R.string.chat_context_percent_value, value), style = MaterialTheme.typography.titleMedium,
                color = MaterialTheme.colorScheme.primary)
        }
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            SizeStep(false, strings.get(R.string.display_size_less, label), value > bounds.first) { change(value - 1) }
            ThetaSlider(value.toFloat(), { change(it.roundToInt().coerceIn(bounds)) },
                modifier = Modifier.weight(1f).semantics { contentDescription = label },
                valueRange = bounds.first.toFloat()..bounds.last.toFloat())
            SizeStep(true, strings.get(R.string.display_size_more, label), value < bounds.last) { change(value + 1) }
        }
    }
}

@Composable
private fun SizeStep(plus: Boolean, label: String, enabled: Boolean, click: () -> Unit) {
    val hyper = LocalThetaThemeTokens.current.hyper
    val colors = MaterialTheme.colorScheme
    ThetaIconButton(onClick = click, enabled = enabled, modifier = Modifier.size(48.dp).semantics { contentDescription = label }) {
        val color = if (enabled) colors.onSurface else colors.disabledContentColor
        val glyph: @Composable () -> Unit = {
            Canvas(Modifier.size(14.dp)) {
                drawLine(color, Offset(0f, center.y), Offset(size.width, center.y), 2.dp.toPx(), StrokeCap.Round)
                if (plus) drawLine(color, Offset(center.x, 0f), Offset(center.x, size.height), 2.dp.toPx(), StrokeCap.Round)
            }
        }
        if (hyper) {
            val stepCorner = thetaCorner(Corner.CONTROL)
            WithSafeSquircle {
                Box(
                    Modifier.size(34.dp).squircleSurface(
                        color = if (enabled) colors.surfaceContainerHigh else colors.surfaceContainerHigh.copy(alpha = 0.45f),
                        cornerRadius = stepCorner,
                    ),
                    contentAlignment = Alignment.Center,
                ) { glyph() }
            }
        } else glyph()
    }
}
