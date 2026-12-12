package io.github.bytejuno.thetacore.screen.virtualdisplay

import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import io.github.bytejuno.thetacore.R
import io.github.bytejuno.thetacore.uiStrings
import kotlinx.coroutines.launch

@Composable
internal fun VirtualDisplayChatStatus(runId: String?) {
    if (runId == null) return
    val context = LocalContext.current
    val runtime = remember { VirtualDisplayRuntime.get(context) }
    val state by runtime.session.state.collectAsState()
    val scope = rememberCoroutineScope()
    var failed by remember(state.generation) { mutableStateOf(false) }
    var busy by remember { mutableStateOf(false) }
    if (failed) Text(uiStrings().get(R.string.virtual_takeover_failed), color = MaterialTheme.colorScheme.error)
    if (state.displayId == null || state.executionId != runId) return
    val actions = remember { virtualDisplayTakeover(context, runtime.session) }
    val strings = uiStrings()
    // The composer already stops the execution; its finally block releases the display.
    Row(Modifier.fillMaxWidth().padding(horizontal = 8.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(
            strings.get(R.string.virtual_display_running, requireNotNull(state.displayId)),
            Modifier.weight(1f), style = MaterialTheme.typography.labelLarge,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        TextButton(enabled = !busy && !state.closing && state.activePackageName != null, onClick = {
            val expected = state
            busy = true
            scope.launch { try { failed = !actions.act(expected, true) } finally { busy = false } }
        }) { Text(strings.get(R.string.virtual_takeover)) }
    }
}
