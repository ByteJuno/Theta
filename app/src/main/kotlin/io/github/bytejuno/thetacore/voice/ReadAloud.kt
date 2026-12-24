package io.github.bytejuno.thetacore.voice

import io.github.bytejuno.thetacore.ui.theme.ThetaDialog
import androidx.compose.foundation.layout.size
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.currentStateAsState
import io.github.bytejuno.thetacore.ui.theme.ThetaIconButton
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import io.github.bytejuno.thetacore.R
import io.github.bytejuno.thetacore.agent.protocol.ContentPart
import io.github.bytejuno.thetacore.agent.protocol.Message
import io.github.bytejuno.thetacore.chat.ChatState
import io.github.bytejuno.thetacore.ui.theme.LocalThetaThemeTokens
import io.github.bytejuno.thetacore.uiStrings
import top.yukonga.miuix.kmp.icon.MiuixIcons
import top.yukonga.miuix.kmp.icon.symbol.Close1
import top.yukonga.miuix.kmp.icon.symbol.Speaker
import top.yukonga.miuix.kmp.symbol.rememberSymbolPainter
import androidx.compose.ui.graphics.luminance

private data class Playback(val reader: ReplyReader, val rate: Float)
private val LocalPlayback = compositionLocalOf<Playback?> { null }

@Composable
internal fun ChatVoicePlayback(state: ChatState, visible: Boolean,
    createOutput: (() -> SpeechOutput)? = null, allowAutomatic: Boolean = true, content: @Composable () -> Unit) {
    val context = LocalContext.current.applicationContext
    val preference = voicePreference(voiceStore())
    val config = remoteVoiceState()
    val playback = if (visible && preference?.enabled == true && (createOutput != null || config.loaded) &&
        !state.active && !state.loading && state.sessionId != null) {
        key(context, if (createOutput == null) config.reading else null, config.error, state.sessionId, state.executionId, state.acceptedMessages) {
            val reader = remember { ReplyReader(createOutput ?: { voiceSpeechOutput(context, config) }) }
            ReleaseVoiceOnExit(reader, reader::close, onPause = true)
            Playback(reader, preference.ratePercent / 100f)
        }
    } else null
    AutoReadNewReply(state, playback, allowAutomatic && visible && preference?.autoSpeak == true &&
        (createOutput != null || config.loaded && config.error == null))
    CompositionLocalProvider(LocalPlayback provides playback, content = content)
    if (playback?.reader?.failed == true) {
        val strings = uiStrings()
        ThetaDialog(
            onDismissRequest = playback.reader::close,
            confirmLabel = strings.get(R.string.chat_close),
            onConfirm = playback.reader::close,
            dismissLabel = null,
            onDismiss = null,
        ) { Text(strings.get(playback.reader.error ?: R.string.voice_read_failed)) }
    }
}

@Composable
private fun AutoReadNewReply(state: ChatState, playback: Playback?, enabled: Boolean) {
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val lifecycleState by lifecycle.currentStateAsState()
    val eligible = enabled && lifecycleState == Lifecycle.State.RESUMED && !state.loading && !state.showingOlder
    val auto = remember { AutoReplySpeech() }
    val codeLabel = uiStrings().get(R.string.voice_code)
    LaunchedEffect(eligible, state.sessionId, state.active, state.executionId, state.completedSpeechExecution, playback) {
        val reply = auto.next(state, eligible) ?: return@LaunchedEffect
        val reader = playback?.reader ?: return@LaunchedEffect
        if (reader.current != null) return@LaunchedEffect
        val text = withContext(Dispatchers.Default) { spokenReply(reply, codeLabel) }
        if (text.isNotBlank() && reader.current == null && lifecycle.currentState == Lifecycle.State.RESUMED)
            reader.toggle(reply, text, playback.rate)
    }
}

@Composable
internal fun ReadAloudAction(message: Message) {
    val playback = LocalPlayback.current ?: return
    if (message.parts.none { it is ContentPart.Text && it.text.isNotBlank() }) return
    val strings = uiStrings()
    val hyper = LocalThetaThemeTokens.current.hyper
    val colors = MaterialTheme.colorScheme
    val isDark = colors.surface.luminance() < 0.5f
    val active = playback.reader.current === message
    val desc = strings.get(if (active) R.string.voice_stop_read else R.string.voice_read)
    val tint = if (active) colors.primary else colors.onSurface.copy(alpha = if (isDark) 0.48f else 0.44f)
    ThetaIconButton(onClick = {
        val spoken = if (active) strings.get(R.string.voice_empty_value) else spokenReply(message, strings.get(R.string.voice_code))
        playback.reader.toggle(message, spoken, playback.rate)
    }, modifier = androidx.compose.ui.Modifier.size(width = 32.dp, height = 40.dp)) {
        if (hyper) {
            Icon(
                painter = rememberSymbolPainter(if (active) MiuixIcons.Symbol.Close1 else MiuixIcons.Symbol.Speaker),
                contentDescription = desc,
                modifier = androidx.compose.ui.Modifier.size(16.dp),
                tint = tint,
            )
        } else {
            Icon(
                painterResource(if (active) R.drawable.ic_chat_stop else R.drawable.ic_chat_speaker),
                desc,
                modifier = androidx.compose.ui.Modifier.size(16.dp),
                tint = tint,
            )
        }
    }
}
