package io.github.bytejuno.thetacore.overlay

import android.view.Display
import androidx.activity.compose.LocalActivity
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.heightIn
import androidx.compose.ui.semantics.Role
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
import io.github.bytejuno.thetacore.screen.virtualdisplay.ScreenPause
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

internal data class ControlNotice(
    val executionId: String,
    val target: ControlTarget,
    val overlayOwned: Boolean,
    val pause: ScreenPause? = null,
)

/** Prefer control of the physical screen even when a different conversation is selected. */
internal fun activeControl(
    executions: Set<String>, routes: ScreenControlTargets, display: VirtualDisplayState,
    waitingForUser: (String) -> Boolean = { false },
): Pair<String, ControlTarget>? {
    fun running(id: String) = id in executions && !waitingForUser(id)
    routes.pauses.keys.firstOrNull(::running)?.let { return it to ControlTarget.MAIN }
    routes.main.lastOrNull(::running)?.let { return it to ControlTarget.MAIN }
    val id = display.executionId ?: return null
    return if (running(id) && display.activeFor(routes)) {
        id to ControlTarget.VIRTUAL
    } else null
}

internal fun ControlTarget.statusLabel(pause: ScreenPause?): Int = when (pause) {
    ScreenPause.PAUSING -> R.string.main_screen_pausing
    ScreenPause.PAUSED -> R.string.main_screen_paused
    null -> label
}

internal fun ScreenPause?.actionLabel(): Int = when (this) {
    ScreenPause.PAUSED -> R.string.main_screen_resume
    ScreenPause.PAUSING -> R.string.main_screen_pausing
    null -> R.string.main_screen_pause
}

/** Keep a resume affordance when the overlay is disabled or its permission is withdrawn. */
@Composable
internal fun ForegroundControlHint(runtime: FloatingProgressRuntime) {
    val current by runtime.inAppTask.collectAsState()
    if (LocalActivity.current?.chatDisplayId() != Display.DEFAULT_DISPLAY) return
    val task = current ?: return
    ControlHint(task.control ?: return, task.pause, if (task.canPause) ({ runtime.changePause(task) }) else null)
}

@Composable
internal fun ControlHint(target: ControlTarget, pause: ScreenPause? = null, onToggle: (() -> Unit)? = null) {
    val strings = uiStrings()
    val label = strings.get(target.statusLabel(pause))
    val action = onToggle?.takeIf { pause != ScreenPause.PAUSING }
    val toggle = if (action == null) Modifier else Modifier
        .clickable(role = Role.Button, onClick = action).heightIn(min = 48.dp)
    val colors = MaterialTheme.colorScheme
    Box(Modifier.fillMaxWidth().statusBarsPadding(), contentAlignment = Alignment.TopCenter) {
        Box(Modifier.padding(top = 4.dp).then(toggle), contentAlignment = Alignment.Center) {
            Text(
                if (action == null) label else strings.get(R.string.main_screen_control_action, label, strings.get(pause.actionLabel())),
                Modifier.background(colors.inverseSurface, CircleShape)
                    .padding(horizontal = 12.dp, vertical = 5.dp)
                    .semantics { liveRegion = LiveRegionMode.Polite },
                color = colors.inverseOnSurface, style = MaterialTheme.typography.labelMedium,
            )
        }
    }
}
