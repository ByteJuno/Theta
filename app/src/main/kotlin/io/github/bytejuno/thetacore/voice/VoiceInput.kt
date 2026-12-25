package io.github.bytejuno.thetacore.voice

import android.Manifest
import android.content.pm.PackageManager
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.waitForUpOrCancellation
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.focusable
import androidx.compose.ui.Alignment
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.key.*
import androidx.compose.ui.input.pointer.*
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.semantics.*
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import io.github.bytejuno.thetacore.R
import io.github.bytejuno.thetacore.ui.theme.LocalThetaThemeTokens
import io.github.bytejuno.thetacore.uiStrings
import top.yukonga.miuix.kmp.icon.MiuixIcons
import top.yukonga.miuix.kmp.icon.symbol.Close1
import top.yukonga.miuix.kmp.icon.symbol.Microphone
import top.yukonga.miuix.kmp.symbol.rememberSymbolPainter

@Composable
internal fun ReleaseVoiceOnExit(owner: Any, release: () -> Unit, onPause: Boolean = false) {
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    DisposableEffect(lifecycle, owner, onPause) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == if (onPause) Lifecycle.Event.ON_PAUSE else Lifecycle.Event.ON_STOP) release()
        }
        lifecycle.addObserver(observer)
        onDispose { lifecycle.removeObserver(observer); release() }
    }
}

@Composable
internal fun rememberDictation(append: (String) -> Unit): Dictation {
    val context = LocalContext.current
    val currentAppend by rememberUpdatedState(append)
    val config = remoteVoiceState()
    val control = remember(context, config.loaded, config.error, config.input) {
        Dictation({ voiceDictation(context, config) }) { currentAppend(it) }
    }
    ReleaseVoiceOnExit(control, control::close)
    return control
}

@Composable
internal fun DictationFeedback(control: Dictation) {
    val strings = uiStrings()
    val feedback = control.error?.let { strings.get(it) } ?: when {
        control.cancelling -> strings.get(R.string.voice_hold_cancel)
        control.holding -> strings.get(R.string.voice_hold_release)
        control.processing -> strings.get(R.string.voice_processing)
        else -> control.preview.ifBlank { strings.get(R.string.voice_listening) }
    }
    val showFeedback = control.error != null || control.listening
    if (showFeedback) Text(feedback, style = MaterialTheme.typography.bodySmall,
        modifier = Modifier.padding(horizontal = 14.dp, vertical = 4.dp),
        color = if (control.error != null || control.cancelling) MaterialTheme.colorScheme.error else LocalContentColor.current,
        maxLines = 2, overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis)
}

@Composable
internal fun MicrophoneButton(control: Dictation, enabled: Boolean) {
    val context = LocalContext.current
    val strings = uiStrings()
    val haptic = LocalHapticFeedback.current
    var pressed by remember { mutableStateOf(false) }
    val scale by animateFloatAsState(if (pressed) 0.90f else 1f, tween(120))
    val permission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {
        if (enabled) control.start(it)
    }
    fun granted() = context.checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED
    fun toggle() {
        if (!enabled) return
        haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
        when {
            control.processing -> control.close()
            control.listening -> control.stop()
            granted() -> control.start(true)
            else -> permission.launch(Manifest.permission.RECORD_AUDIO)
        }
    }
    Box(contentAlignment = Alignment.Center, modifier = Modifier.size(40.dp)
        .graphicsLayer { scaleX = scale; scaleY = scale }
        .semantics(mergeDescendants = true) {
        role = Role.Button
        if (!enabled) disabled()
        onClick { toggle(); enabled }
    }.onKeyEvent {
        if (enabled && it.type == KeyEventType.KeyUp && (it.key == Key.Enter || it.key == Key.Spacebar)) {
            toggle(); true
        } else false
    }.focusable(enabled).pointerInput(control, enabled) {
        if (!enabled) return@pointerInput
        val cancelDistance = 54.dp.toPx()
        awaitEachGesture {
            val down = awaitFirstDown()
            down.consume()
            pressed = true
            try {
                val alreadyListening = control.listening
                val tap = withTimeoutOrNull(viewConfiguration.longPressTimeoutMillis) {
                    val up = waitForUpOrCancellation()
                    up?.consume()
                    up != null
                }
                if (tap != null) {
                    if (tap && alreadyListening == control.listening) toggle()
                    return@awaitEachGesture
                }
                if (alreadyListening || control.listening) return@awaitEachGesture
                if (!granted()) {
                    if (waitForUpOrCancellation() != null) permission.launch(Manifest.permission.RECORD_AUDIO)
                    return@awaitEachGesture
                }
                haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                control.start(true, hold = true)
                try {
                    while (control.holding) {
                        val event = awaitPointerEvent()
                        val change = event.changes.singleOrNull()?.takeIf { it.id == down.id && !it.isConsumed } ?: break
                        change.consume()
                        control.slide(down.position.y - change.position.y >= cancelDistance)
                        if (!change.pressed) { control.release(); break }
                    }
                } finally { control.release(aborted = true) }
            } finally {
                pressed = false
            }
        }
    }) {
        val hyper = LocalThetaThemeTokens.current.hyper
        val tint = if (control.listening) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant
        val desc = strings.get(if (control.listening) R.string.voice_stop_input else R.string.voice_start_input)
        if (hyper) {
            Icon(
                painter = rememberSymbolPainter(if (control.listening) MiuixIcons.Symbol.Close1 else MiuixIcons.Symbol.Microphone),
                contentDescription = desc,
                modifier = Modifier.size(21.dp),
                tint = tint,
            )
        } else {
            Icon(
                painterResource(if (control.listening) R.drawable.ic_chat_stop else R.drawable.ic_voice_mic),
                desc,
                modifier = Modifier.size(20.dp),
                tint = tint,
            )
        }
    }
}
