package io.github.bytejuno.thetacore.automation

import androidx.activity.compose.LocalActivity
import androidx.compose.runtime.*
import androidx.compose.material3.Text
import io.github.bytejuno.thetacore.R
import io.github.bytejuno.thetacore.uiStrings

/** Open only when idle. A notification never interrupts an unrelated run. */
@Composable
internal fun AutomationSessionNavigation(owner: io.github.bytejuno.thetacore.chat.ChatSessionOwner) {
    val activity = LocalActivity.current ?: return
    val request = activity.intent
    val session = remember(request) { request.getStringExtra(AUTOMATION_SESSION) } ?: return
    var handled by remember(request) { mutableStateOf(false) }
    var failed by remember(request) { mutableStateOf(false) }
    val state by owner.state.collectAsState()
    LaunchedEffect(request, session, state.active, state.loading) {
        if (!handled && !state.active) {
            owner.open().join()
            owner.select(session).join()
            failed = owner.state.value.sessionId != session
            request.removeExtra(AUTOMATION_SESSION)
            handled = true
        }
    }
    if (!handled || failed) Text(uiStrings().get(if (failed) R.string.automation_open_failed else R.string.automation_wait_chat))
}
