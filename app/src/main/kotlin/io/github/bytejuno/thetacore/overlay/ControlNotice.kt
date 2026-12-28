package io.github.bytejuno.thetacore.overlay

import android.view.Display
import androidx.activity.compose.LocalActivity
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import io.github.bytejuno.thetacore.R
import io.github.bytejuno.thetacore.uiStrings
import io.github.bytejuno.thetacore.screen.virtualdisplay.ScreenControlTargets
import io.github.bytejuno.thetacore.screen.virtualdisplay.VirtualDisplayState
import io.github.bytejuno.thetacore.screen.virtualdisplay.activeFor

internal enum class ControlTarget(val label: Int, val shortLabel: Int) {
    MAIN(R.string.control_main, R.string.control_main_short),
    SELF(R.string.control_self, R.string.control_self_short),
    VIRTUAL(R.string.control_virtual, R.string.control_virtual_short);

    fun forForeground(visible: Boolean) = when {
        this == VIRTUAL -> VIRTUAL
        visible -> SELF
        else -> MAIN
    }
}

internal data class ControlNotice(val executionId: String, val target: ControlTarget, val overlayOwned: Boolean)

/** Prefer control of the physical screen even when a different conversation is selected. */
internal fun activeControl(
    executions: Set<String>, routes: ScreenControlTargets, display: VirtualDisplayState,
    waitingForUser: (String) -> Boolean = { false },
): Pair<String, ControlTarget>? {
    fun running(id: String) = id in executions && !waitingForUser(id)
    routes.main.lastOrNull(::running)?.let { return it to ControlTarget.MAIN }
    val id = display.executionId ?: return null
    return if (running(id) && display.activeFor(routes)) {
        id to ControlTarget.VIRTUAL
    } else null
}

/** Draw over existing content without shifting the controls or intercepting gestures. */
@Composable
internal fun ForegroundControlHint(runtime: FloatingProgressRuntime) {
    val target by runtime.inAppControl.collectAsState()
    if (LocalActivity.current?.chatDisplayId() != Display.DEFAULT_DISPLAY) return
    ControlHint(target ?: return)
}

@Composable
internal fun ControlHint(target: ControlTarget) {
    val colors = MaterialTheme.colorScheme
    Box(Modifier.fillMaxWidth().statusBarsPadding(), contentAlignment = Alignment.TopCenter) {
        Text(
            uiStrings().get(target.label),
            Modifier.padding(top = 4.dp).background(colors.inverseSurface, CircleShape)
                .padding(horizontal = 12.dp, vertical = 5.dp)
                .semantics { liveRegion = LiveRegionMode.Polite },
            color = colors.inverseOnSurface, style = MaterialTheme.typography.labelMedium,
        )
    }
}
