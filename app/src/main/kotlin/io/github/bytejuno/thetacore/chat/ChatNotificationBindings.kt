package io.github.bytejuno.thetacore.chat

import android.Manifest
import android.view.Display
import io.github.bytejuno.thetacore.overlay.chatDisplayId
import androidx.activity.compose.LocalActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import io.github.bytejuno.thetacore.automation.AUTOMATION_SESSION
import io.github.bytejuno.thetacore.automation.AutomationSessionNavigation
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

@Composable
internal fun rememberChatNotificationRequest(): () -> Unit {
    val context = LocalContext.current
    LaunchedEffect(context) {
        withContext(Dispatchers.IO) {
            warmChatNotifications(context)
        }
    }
    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { }
    return { requestChatNotificationsOnce(context) { launcher.launch(Manifest.permission.POST_NOTIFICATIONS) } }
}

@Composable
internal fun ChatSessionNavigation(owner: ChatSessionOwner, session: String?, chatVisible: Boolean) {
    if (!AutomationSessionNavigation(owner) || !chatVisible) return
    val activity = LocalActivity.current
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val context = LocalContext.current
    DisposableEffect(lifecycle, context, activity, session) {
        val view = Any()
        val observer = LifecycleEventObserver { _, event ->
            when (event) {
                Lifecycle.Event.ON_RESUME -> {
                    // onNewIntent may precede recomposition of the old chat surface.
                    val target = activity?.intent?.getStringExtra(AUTOMATION_SESSION)
                    if ((activity == null || activity.chatDisplayId() == Display.DEFAULT_DISPLAY) &&
                        (target == null || target == session) && owner.state.value.sessionId == session)
                        ChatResultNotifications.viewing(context, view, session)
                }
                Lifecycle.Event.ON_PAUSE -> ChatResultNotifications.viewing(context, view, null)
                else -> Unit
            }
        }
        lifecycle.addObserver(observer)
        onDispose {
            lifecycle.removeObserver(observer)
            ChatResultNotifications.viewing(context, view, null)
        }
    }
}
