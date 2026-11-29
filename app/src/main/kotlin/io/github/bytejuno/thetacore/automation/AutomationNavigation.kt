package io.github.bytejuno.thetacore.automation

import androidx.activity.compose.LocalActivity
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.material3.Text
import io.github.bytejuno.thetacore.R
import io.github.bytejuno.thetacore.ThetaApplication
import io.github.bytejuno.thetacore.uiStrings

/** Open only when idle. A notification never interrupts an unrelated run. */
@Composable
internal fun AutomationSessionNavigation(host: ThetaApplication) {
    val activity = LocalActivity.current ?: return
    val session = activity.intent.getStringExtra(AUTOMATION_SESSION) ?: return
    var handled by rememberSaveable(session) { mutableStateOf(false) }
    var failed by rememberSaveable(session) { mutableStateOf(false) }
    val state by host.chat.state.collectAsState()
    LaunchedEffect(session, state.active, state.loading) {
        if (!handled && !state.active) {
            host.chat.open().join()
            host.chat.select(session).join()
            failed = host.chat.state.value.sessionId != session
            handled = true
        }
    }
    if (!handled || failed) Text(uiStrings().get(if (failed) R.string.automation_open_failed else R.string.automation_wait_chat))
}
