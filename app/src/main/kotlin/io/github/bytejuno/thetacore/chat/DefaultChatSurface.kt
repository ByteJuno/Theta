package io.github.bytejuno.thetacore.chat

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.unit.dp
import io.github.bytejuno.thetacore.R
import io.github.bytejuno.thetacore.uiStrings
import io.github.bytejuno.thetacore.ui.theme.LocalThetaThemeTokens
import io.github.bytejuno.thetacore.ui.theme.ThetaConfirmDialog
import kotlinx.coroutines.launch

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun DefaultChatSurface(snapshot: ChatUiSnapshot, actions: ChatUiActions, autoStartVoiceToken: Int = 0) {
    when (LocalThetaThemeTokens.current.uiStyle) {
        io.github.bytejuno.thetacore.ui.theme.UiStyle.HYPER -> MiuixChatShell(snapshot, actions, autoStartVoiceToken)
        io.github.bytejuno.thetacore.ui.theme.UiStyle.MATERIAL3 -> Md3ChatShell(snapshot, actions, autoStartVoiceToken)
    }
}

@Composable
internal fun ChatNavigationHost(snapshot: ChatUiSnapshot, actions: ChatUiActions,
    content: @Composable (openDrawer: () -> Unit, openModel: () -> Unit) -> Unit) {
    val state = snapshot.chat
    val strings = uiStrings()
    val tokens = LocalThetaThemeTokens.current
    val drawer = rememberDrawerState(DrawerValue.Closed)
    val scope = rememberCoroutineScope()
    val focus = LocalFocusManager.current
    LaunchedEffect(drawer.targetValue) {
        if (drawer.targetValue == DrawerValue.Open) focus.clearFocus()
    }
    LaunchedEffect(state.error) {
        if (state.error != null && drawer.isOpen) drawer.close()
    }
    var modelSheet by rememberSaveable { mutableStateOf(false) }
    var deleting by rememberSaveable { mutableStateOf<String?>(null) }
    val navEnabled = !state.loading && !snapshot.models.saving && !snapshot.persona.busy
    fun closeDrawer(action: () -> Unit) { scope.launch { drawer.close(); action() } }
    BackHandler(drawer.isOpen && io.github.bytejuno.thetacore.ui.theme.LocalThetaPageActive.current) { scope.launch { drawer.close() } }
    ModalNavigationDrawer(drawerState = drawer, drawerContent = {
        val content: @Composable ColumnScope.() -> Unit = {
            ChatSessionDrawer(snapshot, actions, drawer.isOpen, ::closeDrawer, delete = { deleting = it })
        }
        when (tokens.uiStyle) {
            io.github.bytejuno.thetacore.ui.theme.UiStyle.HYPER -> MiuixSessionDrawer(content)
            io.github.bytejuno.thetacore.ui.theme.UiStyle.MATERIAL3 -> Md3SessionDrawer(content)
        }
    }) {
        content({ scope.launch { drawer.open() } }, { modelSheet = true })
    }
    if (modelSheet) ChatModelSheet(snapshot, actions) { modelSheet = false }
    deleting?.let { id ->
        val deleteEnabled = navEnabled && id !in state.activeSessionIds && !(id == state.sessionId && (state.active || state.pending))
        ThetaConfirmDialog(
            title = strings.get(R.string.chat_delete_session),
            message = strings.get(R.string.chat_delete_session_confirm),
            confirmLabel = strings.get(R.string.chat_delete_session),
            dismissLabel = strings.get(R.string.chat_close),
            confirmEnabled = deleteEnabled,
            destructive = true,
            onConfirm = { deleting = null; actions.deleteSession(id) },
            onDismiss = { deleting = null },
        )
    }
}

