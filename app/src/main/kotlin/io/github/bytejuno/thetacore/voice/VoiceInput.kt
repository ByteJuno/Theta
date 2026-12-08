package io.github.bytejuno.thetacore.voice

import android.Manifest
import android.content.pm.PackageManager
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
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
import io.github.bytejuno.thetacore.uiStrings

@Composable
internal fun ReleaseVoiceOnExit(owner: Any, release: () -> Unit) {
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    DisposableEffect(lifecycle, owner) {
        val observer = LifecycleEventObserver { _, event -> if (event == Lifecycle.Event.ON_STOP) release() }
        lifecycle.addObserver(observer)
        onDispose { lifecycle.removeObserver(observer); release() }
    }
}

@Composable
internal fun rememberDictation(append: (String) -> Unit): Dictation {
    val context = LocalContext.current
    val currentAppend by rememberUpdatedState(append)
    val config = remoteVoiceState()
    val control = remember(context, config) { Dictation({ voiceDictation(context, config) }) { currentAppend(it) } }
    ReleaseVoiceOnExit(control, control::close)
    return control
}

@Composable
internal fun DictationFeedback(control: Dictation) {
    val strings = uiStrings()
    val feedback = control.error?.let { strings.get(it) } ?: control.preview.ifBlank { strings.get(R.string.voice_listening) }
    val showFeedback = control.error != null || control.listening
    if (showFeedback) Text(feedback, style = MaterialTheme.typography.bodySmall,
        modifier = Modifier.padding(horizontal = 14.dp, vertical = 4.dp),
        color = if (control.error != null) MaterialTheme.colorScheme.error else LocalContentColor.current,
        maxLines = 2, overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis)
}

@Composable
internal fun MicrophoneButton(control: Dictation, enabled: Boolean) {
    val context = LocalContext.current
    val strings = uiStrings()
    val permission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {
        if (enabled) control.start(it)
    }
    IconButton(enabled = enabled, modifier = androidx.compose.ui.Modifier.size(40.dp), onClick = {
        when {
            control.listening -> control.stop()
            context.checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED -> control.start(true)
            else -> permission.launch(Manifest.permission.RECORD_AUDIO)
        }
    }) {
        Icon(painterResource(if (control.listening) R.drawable.ic_chat_stop else R.drawable.ic_voice_mic),
            strings.get(if (control.listening) R.string.voice_stop_input else R.string.voice_start_input),
            modifier = androidx.compose.ui.Modifier.size(20.dp),
            tint = if (control.listening) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant)
    }
}
