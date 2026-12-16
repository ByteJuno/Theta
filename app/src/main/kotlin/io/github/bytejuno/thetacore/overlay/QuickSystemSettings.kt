package io.github.bytejuno.thetacore.overlay

import androidx.compose.runtime.*
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import io.github.bytejuno.thetacore.R
import io.github.bytejuno.thetacore.settings.*
import io.github.bytejuno.thetacore.uiStrings
import kotlinx.coroutines.delay

@Composable
internal fun QuickSystemSettings(countWidgets: () -> Int, addWidget: () -> Boolean, addTile: ((Int) -> Unit) -> Unit) {
    val strings = uiStrings()
    var widgetCount by remember { mutableIntStateOf(0) }
    var widgetHint by remember { mutableIntStateOf(R.string.quick_widget_description) }
    var pendingPin by remember { mutableStateOf<Any?>(null) }
    var tileHint by remember { mutableIntStateOf(R.string.quick_tile_hint) }
    var request by remember { mutableStateOf<Any?>(null) }
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) {
        widgetCount = countWidgets()
        if (widgetCount > 0) {
            widgetHint = R.string.quick_widget_description
            pendingPin = null
        }
    }
    // Some launchers add a widget without pausing the requesting activity.
    LaunchedEffect(pendingPin) {
        if (pendingPin == null) return@LaunchedEffect
        for (wait in listOf(600L, 1400L, 3000L, 5000L)) {
            delay(wait)
            val current = countWidgets()
            if (current > widgetCount) {
                widgetCount = current
                widgetHint = R.string.quick_widget_description
                break
            }
        }
        pendingPin = null
    }
    LaunchedEffect(request) {
        val token = request ?: return@LaunchedEffect
        delay(30_000)
        if (request === token) {
            request = null
            tileHint = R.string.quick_tile_manual
        }
    }
    SettingsSectionTitle(strings.get(R.string.quick_system_title))
    SettingsCard {
        SettingsLink(strings.get(R.string.quick_tile_add), strings.get(tileHint), enabled = request == null) {
            val token = Any()
            request = token
            tileHint = R.string.quick_tile_waiting
            addTile { outcome ->
                if (request === token) {
                    request = null
                    tileHint = outcome
                }
            }
        }
        SettingsCardDivider()
        SettingsLink(strings.get(R.string.quick_widget_add), if (widgetHint == R.string.quick_widget_description && widgetCount > 0)
            strings.get(R.string.quick_widget_count, widgetCount) else strings.get(widgetHint)) {
            pendingPin = if (addWidget()) Any() else null
            widgetHint = if (pendingPin != null) R.string.quick_widget_requested else R.string.quick_widget_manual
        }
    }
    SettingsHintText(strings.get(R.string.quick_selected_hint))
}
