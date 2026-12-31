package io.github.bytejuno.thetacore.voice

import android.Manifest
import android.content.pm.PackageManager
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.focusable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.waitForUpOrCancellation
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.disabled
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import io.github.bytejuno.thetacore.R
import io.github.bytejuno.thetacore.ThetaApplication
import io.github.bytejuno.thetacore.memory.completeMemory
import io.github.bytejuno.thetacore.ui.theme.LocalThetaThemeTokens
import io.github.bytejuno.thetacore.ui.theme.thetaIconPainter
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
internal fun rememberDictation(
    append: (DictatedText) -> Unit,
    prepareAssistant: () -> ((String) -> Boolean)?,
): Dictation {
    val context = LocalContext.current
    val currentAppend by rememberUpdatedState(append)
    val prepare by rememberUpdatedState(prepareAssistant)
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val view = androidx.compose.ui.platform.LocalView.current
    val store = remember(context) { OpenAiVoiceConfigStore.forContext(context.applicationContext) }
    val config = remoteVoiceState()
    val ms = config.input.config.pauseSendMs
    val proofread = config.input.config.autoProofread && config.input.config.asrEngine != VoiceEngineMode.SYSTEM
    val scope = rememberCoroutineScope()
    val control = remember(context, lifecycle, view, config.loaded, config.error, config.input) {
        fun ready() = lifecycle.currentState == Lifecycle.State.RESUMED && view.hasWindowFocus() &&
            store.state.value.let { it.loaded && it.error == null && it.input == config.input }
        val reviewer = if (proofread) DictationProofreader(scope, ::ready, { currentAppend(it) }) {
            completeMemory(context.applicationContext as ThetaApplication, it)
        } else null
        Dictation({ voiceDictation(context, config) }, preparePause = {
            if (ms == 0 || !ready()) null else prepare()?.let { send ->
                AssistantPause(ms) { text -> ready() && send(text) }
            }
        }, proofreader = reviewer) { currentAppend(DictatedText(it)) }
    }
    ReleaseVoiceOnExit(control, control::close, onPause = ms > 0 || proofread)
    return control
}

@Composable
internal fun DictationFeedback(control: Dictation) {
    GeminiInlineVoiceBar(control)
}

@Composable
internal fun MicrophoneButton(control: Dictation, enabled: Boolean) {
    val context = LocalContext.current
    val strings = uiStrings()
    val colors = MaterialTheme.colorScheme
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
            granted() -> control.start(true, tapped = true)
            else -> permission.launch(Manifest.permission.RECORD_AUDIO)
        }
    }
    val listening = control.listening
    val cancelling = control.cancelling
    val activeBg by animateColorAsState(
        when {
            cancelling -> colors.errorContainer
            listening -> colors.primaryContainer
            else -> Color.Transparent
        },
        tween(150),
    )
    val tint by animateColorAsState(
        when {
            cancelling -> colors.onErrorContainer
            listening -> colors.onPrimaryContainer
            else -> colors.onSurfaceVariant
        },
        tween(150),
    )
    val borderBrush = if (listening) geminiAccentBrush(active = !cancelling, alert = cancelling, alpha = 0.85f) else null
    Box(
        contentAlignment = Alignment.Center,
        modifier = Modifier
            .size(40.dp)
            .graphicsLayer { scaleX = scale; scaleY = scale }
            .semantics(mergeDescendants = true) {
                role = Role.Button
                if (!enabled) disabled()
                onClick { toggle(); enabled }
            }
            .onKeyEvent {
                if (enabled && it.type == KeyEventType.KeyUp && (it.key == Key.Enter || it.key == Key.Spacebar)) {
                    toggle(); true
                } else false
            }
            .focusable(enabled)
            .pointerInput(control, enabled) {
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
            },
    ) {
        val hyper = LocalThetaThemeTokens.current.hyper
        val desc = strings.get(if (listening) R.string.voice_stop_input else R.string.voice_start_input)
        Box(
            modifier = Modifier
                .size(34.dp)
                .background(activeBg, CircleShape)
                .then(
                    if (borderBrush != null) Modifier.border(1.2.dp, borderBrush, CircleShape)
                    else Modifier,
                ),
            contentAlignment = Alignment.Center,
        ) {
            if (hyper) {
                Icon(
                    painter = rememberSymbolPainter(if (listening && !control.holding) MiuixIcons.Symbol.Close1 else MiuixIcons.Symbol.Microphone),
                    contentDescription = desc,
                    modifier = Modifier.size(if (listening) 19.dp else 21.dp),
                    tint = tint,
                )
            } else {
                Icon(
                    thetaIconPainter(if (listening && !control.holding) R.drawable.ic_chat_stop else R.drawable.ic_voice_mic),
                    desc,
                    modifier = Modifier.size(if (listening) 18.dp else 20.dp),
                    tint = tint,
                )
            }
        }
    }
}
