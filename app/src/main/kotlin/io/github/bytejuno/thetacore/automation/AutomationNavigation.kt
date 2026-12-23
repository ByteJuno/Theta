package io.github.bytejuno.thetacore.automation

import androidx.activity.compose.LocalActivity
import androidx.compose.runtime.*
import androidx.compose.material3.Text
import io.github.bytejuno.thetacore.R
import io.github.bytejuno.thetacore.uiStrings

/** Open once session storage is ready. Returns true once the displayed session can be marked as viewed. */
@Composable
internal fun AutomationSessionNavigation(owner: io.github.bytejuno.thetacore.chat.ChatSessionOwner): Boolean {
    val activity = LocalActivity.current ?: return true
    val request = activity.intent
    val session = remember(request) { request.getStringExtra(AUTOMATION_SESSION) } ?: return true
    var handled by remember(request) { mutableStateOf(false) }
    var failed by remember(request) { mutableStateOf(false) }
    LaunchedEffect(request, session) {
        if (!handled) {
            owner.open().join()
            owner.select(session).join()
            kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Main.immediate) {
                failed = owner.state.value.sessionId != session
                request.removeExtra(AUTOMATION_SESSION)
                handled = true
            }
        }
    }
    if (!handled || failed) Text(uiStrings().get(if (failed) R.string.automation_open_failed else R.string.automation_wait_chat))
    return handled
}
