package io.github.bytejuno.thetacore.voice

import io.github.bytejuno.thetacore.ui.theme.ThetaDialog
import androidx.compose.foundation.layout.size
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.unit.dp
import io.github.bytejuno.thetacore.R
import io.github.bytejuno.thetacore.agent.protocol.ContentPart
import io.github.bytejuno.thetacore.agent.protocol.Message
import io.github.bytejuno.thetacore.chat.ChatState
import io.github.bytejuno.thetacore.uiStrings

private data class Playback(val reader: ReplyReader, val rate: Float)
private val LocalPlayback = compositionLocalOf<Playback?> { null }

@Composable
internal fun ChatVoicePlayback(state: ChatState, visible: Boolean,
    createOutput: (() -> SpeechOutput)? = null, content: @Composable () -> Unit) {
    val context = LocalContext.current.applicationContext
    val preference = voicePreference(voiceStore())
    val config = remoteVoiceState()
    val playback = if (visible && preference?.enabled == true && (createOutput != null || config.loaded) &&
        !state.active && !state.loading && state.sessionId != null) {
        key(context, if (createOutput == null) config else null, state.sessionId, state.executionId, state.acceptedMessages) {
            val reader = remember { ReplyReader(createOutput ?: { voiceSpeechOutput(context, config) }) }
            ReleaseVoiceOnExit(reader, reader::close)
            Playback(reader, preference.ratePercent / 100f)
        }
    } else null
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
internal fun ReadAloudAction(message: Message) {
    val playback = LocalPlayback.current ?: return
    if (message.parts.none { it is ContentPart.Text && it.text.isNotBlank() }) return
    val strings = uiStrings()
    val active = playback.reader.current === message
    IconButton(onClick = {
        val spoken = if (active) strings.get(R.string.voice_empty_value) else spokenReply(message, strings.get(R.string.voice_code))
        playback.reader.toggle(message, spoken, playback.rate)
    }, modifier = androidx.compose.ui.Modifier.size(40.dp)) {
        Icon(painterResource(if (active) R.drawable.ic_chat_stop else R.drawable.ic_chat_speaker),
            strings.get(if (active) R.string.voice_stop_read else R.string.voice_read),
            modifier = androidx.compose.ui.Modifier.size(18.dp),
            tint = if (active) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.72f))
    }
}
