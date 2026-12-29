package io.github.bytejuno.thetacore.chat

import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.round
import androidx.compose.ui.window.Popup
import io.github.bytejuno.thetacore.R
import io.github.bytejuno.thetacore.ui.theme.*
import io.github.bytejuno.thetacore.uiStrings
import kotlinx.coroutines.delay

@Composable
internal fun MessageGestureTarget(
    index: Long,
    sentAt: Long?,
    timeSelection: MutableState<Long?>,
    menu: Boolean,
    setMenu: (Boolean) -> Unit,
    menuContent: @Composable ColumnScope.() -> Unit,
    body: @Composable (Modifier) -> Unit,
) {
    val strings = uiStrings()
    val source = remember { MutableInteractionSource() }
    val hyper = LocalThetaThemeTokens.current.hyper
    var anchor by remember(index) { mutableStateOf(IntOffset.Zero) }
    val showTime = timeSelection.value == index
    Box {
        // Observe the press without consuming it. Links, image previews and scrolling still win.
        body(Modifier.hyperPressScale(true, source).pointerInput(index) {
            awaitEachGesture { anchor = awaitFirstDown(requireUnconsumed = false).position.round() }
        }.combinedClickable(
            interactionSource = source, indication = if (hyper) null else ripple(),
            onClickLabel = strings.get(R.string.chat_controls_show_time),
            onLongClickLabel = strings.get(R.string.chat_message_actions),
            onClick = { timeSelection.value = if (showTime) null else index },
            onLongClick = { timeSelection.value = null; setMenu(true) },
        ))
        if (showTime || menu) Box(Modifier.absoluteOffset { anchor }) {
            if (showTime) ThetaPageWindow {
                DisposableEffect(index) {
                    onDispose { if (timeSelection.value == index) timeSelection.value = null }
                }
                LaunchedEffect(index) {
                    delay(3000)
                    if (timeSelection.value == index) timeSelection.value = null
                }
                val gap = with(LocalDensity.current) { 28.dp.roundToPx() }
                Popup(alignment = Alignment.BottomCenter, offset = IntOffset(0, -gap)) {
                    Surface(shape = thetaShape(Corner.CONTROL), color = MaterialTheme.colorScheme.inverseSurface,
                        contentColor = MaterialTheme.colorScheme.inverseOnSurface) {
                        Text(sentAt?.let(strings::dateTime) ?: strings.get(R.string.chat_controls_no_time),
                            Modifier.semantics { liveRegion = LiveRegionMode.Polite }.padding(horizontal = 10.dp, vertical = 5.dp),
                            style = MaterialTheme.typography.labelMedium)
                    }
                }
            }
            if (menu) ThetaDropdownMenu(expanded = true, onDismissRequest = { setMenu(false) }, content = menuContent)
        }
    }
}

@Composable
internal fun MessageMenuAction(label: String, enabled: Boolean = true, onClick: () -> Unit) {
    Text(label, Modifier.clip(thetaShape(Corner.CONTROL)).clickable(enabled = enabled, role = Role.Button, onClick = onClick)
        .sizeIn(minWidth = 44.dp, minHeight = 40.dp).wrapContentSize().padding(horizontal = 8.dp, vertical = 4.dp),
        style = MaterialTheme.typography.labelLarge,
        color = if (enabled) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.onSurface.copy(alpha = .38f))
}
