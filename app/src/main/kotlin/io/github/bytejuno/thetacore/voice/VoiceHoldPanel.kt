package io.github.bytejuno.thetacore.voice

import android.os.SystemClock
import androidx.activity.compose.BackHandler
import androidx.compose.animation.*
import androidx.compose.animation.core.*
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import io.github.bytejuno.thetacore.R
import io.github.bytejuno.thetacore.ui.theme.*
import io.github.bytejuno.thetacore.uiStrings
import kotlinx.coroutines.delay
import kotlin.math.sin

// Stay in the chat window: a focusable sheet would steal the microphone's pointer stream.
private val LocalHoldInput = staticCompositionLocalOf<MutableState<Dictation?>?> { null }

@Composable
internal fun VoiceHoldHost(content: @Composable () -> Unit) {
    val active = remember { mutableStateOf<Dictation?>(null) }
    Box(Modifier.fillMaxSize()) {
        CompositionLocalProvider(LocalHoldInput provides active) { content() }
        active.value?.let { control ->
            BackHandler(control.holding) { control.release(aborted = true) }
            AnimatedVisibility(
                visible = control.holding,
                enter = fadeIn(tween(180)) + slideInVertically(tween(200)) { it / 20 },
                exit = fadeOut(tween(130)),
            ) { HoldPanel(control) }
        }
    }
}

@Composable
internal fun ChatVoiceFeedback(control: Dictation) {
    val active = LocalHoldInput.current
    if (active != null) DisposableEffect(active, control) {
        active.value = control
        onDispose { if (active.value === control) active.value = null }
    }
    if (active == null || !control.holding) DictationFeedback(control)
}

@Composable
private fun HoldPanel(control: Dictation) {
    val colors = MaterialTheme.colorScheme
    val strings = uiStrings()
    val cancel = control.cancelling
    val tone by animateColorAsState(if (cancel) colors.error else colors.primary, tween(100), label = "holdTint")
    val hint = strings.get(if (cancel) R.string.voice_hold_cancel else R.string.voice_hold_release)
    val started = remember { SystemClock.elapsedRealtime() }
    var seconds by remember { mutableLongStateOf(0L) }
    LaunchedEffect(control) {
        while (control.holding) {
            delay(1000)
            seconds = (SystemClock.elapsedRealtime() - started) / 1000
        }
    }
    Box(Modifier.fillMaxSize().background(colors.scrim.copy(alpha = .38f))
        .pointerInput(Unit) { awaitPointerEventScope { while (true) awaitPointerEvent().changes.forEach { it.consume() } } }
        .safeDrawingPadding().imePadding().padding(horizontal = 16.dp, vertical = 12.dp),
        contentAlignment = Alignment.BottomCenter) {
        Column(Modifier.widthIn(max = 480.dp).fillMaxWidth().padding(bottom = 56.dp)
            .background(colors.surfaceContainerHigh, thetaShape(Corner.CARD)).padding(20.dp),
            horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(14.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Icon(painterResource(R.drawable.ic_voice_mic), null, Modifier.size(22.dp), tint = tone)
                Text("%02d:%02d".format(seconds / 60, seconds % 60), color = tone, style = MaterialTheme.typography.titleMedium)
            }
            ListeningPulse(tone, cancel)
            Text(control.preview.takeLast(120).ifBlank { strings.get(R.string.voice_listening) },
                Modifier.weight(1f, fill = false), style = MaterialTheme.typography.titleMedium,
                textAlign = TextAlign.Center, color = colors.onSurface, maxLines = 5)
            Text(hint, color = if (cancel) colors.error else colors.onSurfaceVariant,
                textAlign = TextAlign.Center, style = MaterialTheme.typography.bodyMedium)
        }
    }
}

/** Listening animation, not an audio level measurement. */
@Composable
private fun ListeningPulse(tint: Color, paused: Boolean) {
    val phase by rememberInfiniteTransition(label = "listening").animateFloat(
        0f, 6.283185f, infiniteRepeatable(tween(1350, easing = LinearEasing)), label = "phase")
    Canvas(Modifier.width(154.dp).height(32.dp)) {
        repeat(23) { i ->
            val x = size.width * (i + .5f) / 23f
            val height = if (paused) 1.dp.toPx() else size.height * (.23f + .17f * sin(phase + i * .68f))
            drawLine(tint, Offset(x, center.y - height), Offset(x, center.y + height), 3.dp.toPx(), StrokeCap.Round)
        }
    }
}
