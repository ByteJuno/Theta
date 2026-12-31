package io.github.bytejuno.thetacore.chat

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import io.github.bytejuno.thetacore.R
import io.github.bytejuno.thetacore.overlay.ControlTarget
import io.github.bytejuno.thetacore.overlay.actionLabel
import io.github.bytejuno.thetacore.overlay.statusLabel
import io.github.bytejuno.thetacore.screen.virtualdisplay.ScreenControlRoutes
import io.github.bytejuno.thetacore.screen.virtualdisplay.ScreenControlTargets
import io.github.bytejuno.thetacore.screen.virtualdisplay.ScreenPause
import io.github.bytejuno.thetacore.ui.theme.*
import io.github.bytejuno.thetacore.uiStrings

internal enum class ScreenTaskAction { PAUSE, RESUME, STOP }

/** Bind a click to the conversation, run and phase that were actually shown. */
internal data class ComposerScreenTask(val sessionId: String, val executionId: String, val phase: ScreenPause?) {
    fun perform(action: ScreenTaskAction, live: ChatState, routes: ScreenControlRoutes, stop: (String) -> Unit) {
        if (live.screenTask(routes.active.value) != this) return
        when (action) {
            ScreenTaskAction.PAUSE -> if (phase == null) routes.pause(executionId)
            ScreenTaskAction.RESUME -> if (phase == ScreenPause.PAUSED) routes.resume(executionId)
            ScreenTaskAction.STOP -> stop(executionId)
        }
    }
}

internal fun ChatState.screenTask(targets: ScreenControlTargets): ComposerScreenTask? {
    val session = sessionId ?: return null
    val execution = executionId ?: return null
    if (!active || loading || activeExecutionIds[session] != execution || execution !in targets.main ||
        (targets.pauses.isNotEmpty() && execution !in targets.pauses) || recovery != null ||
        recoveries.isNotEmpty() || records.values.any { it.pending != null || it.recoveryPending }) return null
    return ComposerScreenTask(session, execution, targets.pauses[execution])
}

@Composable
internal fun ComposerScreenProgress(task: ComposerScreenTask, actions: ChatUiActions, boundary: Int) = key(task) {
    val strings = uiStrings()
    val colors = MaterialTheme.colorScheme
    val haptics = LocalHapticFeedback.current
    val paused = task.phase == ScreenPause.PAUSED
    val settling = task.phase == ScreenPause.PAUSING
    val accent = if (paused) colors.tertiary else colors.primary
    val status = strings.get(ControlTarget.MAIN.statusLabel(task.phase))
    val action = strings.get(task.phase.actionLabel())
    var expanded by remember { mutableStateOf(false) }
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.weight(1f)) {
            Row(Modifier.clip(thetaShape(Corner.CONTROL)).clickable(role = Role.Button) { expanded = true }
                .heightIn(min = 48.dp).padding(horizontal = 8.dp),
                verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Box(Modifier.size(7.dp).background(accent, CircleShape))
                Text(status, Modifier.weight(1f, fill = false), style = MaterialTheme.typography.labelLarge,
                    color = colors.onSurface, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Icon(painterResource(R.drawable.ic_chat_chevron_down), null, Modifier.size(14.dp), tint = colors.onSurfaceVariant)
            }
            ThetaAbovePopupMenu(expanded, { expanded = false }, boundary) {
                ThetaMenuItem(
                    text = { Text(strings.get(R.string.chat_stop), color = colors.error) },
                    leadingIcon = { Icon(painterResource(R.drawable.ic_chat_stop), null, Modifier.size(16.dp), tint = colors.error) },
                    onClick = { expanded = false; actions.screenAction(task, ScreenTaskAction.STOP) },
                )
            }
        }
        ThetaIconButton(
            onClick = {
                haptics.performHapticFeedback(HapticFeedbackType.Confirm)
                actions.screenAction(task, if (paused) ScreenTaskAction.RESUME else ScreenTaskAction.PAUSE)
            },
            modifier = Modifier.size(48.dp).semantics { contentDescription = action },
            enabled = !settling, contentColor = accent,
        ) {
            if (settling) ThetaCircularProgress(size = 18.dp)
            else Icon(painterResource(if (paused) R.drawable.ic_floating_resume else R.drawable.ic_floating_pause),
                null, Modifier.size(21.dp))
        }
    }
    ThetaDivider(color = colors.outlineVariant.copy(alpha = 0.55f), thickness = 1.dp)
}
